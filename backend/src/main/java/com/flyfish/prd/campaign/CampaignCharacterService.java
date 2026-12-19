package com.flyfish.prd.campaign;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterProgressService;
import com.flyfish.prd.character.CharacterRepository;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.character.CharacterStatuses;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.operationlog.OperationLogActions;
import com.flyfish.prd.operationlog.OperationLogService;
import com.flyfish.prd.scenario.forbidden.ScenarioForbiddenService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 战役角色卡（契约 {@code docs/接口契约.md} §18）：**"把某张卡放进战役"这一步**，
 * 也就是（契约 §16）的战斗要用的 `campaign_character_id` 唯一的来源。
 *
 * **最容易做错的五条，这里是明确落地的口径**：
 *
 * 1. **可见性只有一份实现**（R1）：读写全部先过 {@link CampaignService#requireVisibleCampaign}
 *    （契约 §18 起放宽为包内可见）——不可见一律 **40411**，不承认它存在。这里刻意**不再写一遍**
 *    "是不是归属方 / 是不是在团成员"，两份实现迟早漂移。
 * 2. **谁能拉卡**（用户 2026-12-19 改口径）：只有**该战役的店家**能拉卡；玩家不能自助放卡。
 *    店家拉自己的 NPC / 固定物建筑卡；拉玩家卡时，该玩家必须已是本战役在团成员。
 *    玩家调用加卡端点由控制器挡成 40300；别店店家 40302；拉不在团成员的玩家卡 40411。
 * 3. **加卡不报错、只降级**（R6 / 校验 19）：同战役已有一张在用玩家卡、或这张卡在别的未结束战役里
 *    已在用 → 落 `INACTIVE` 并把 `status` 如实回给客户端。拒绝会让玩家没法预先登记换用的卡。
 *    判定顺序**固定 19 → 14**（两条同时命中都是 `INACTIVE`，但顺序写死，测试按它取码）。
 * 4. **校验 14 只管玩家卡**（R7）：`NPC` 可以被多个未结束战役共用，**必须两次都成功且都是 `ACTIVE`**。
 * 5. **启停幂等**（R9）：目标状态等于当前状态 → `200` 返回当前值，**不写库**
 *    （与 §16.5「先手重算不报错」同一取法）。
 *
 * **加的第 83 条**（契约 §69.5 / 业务规则 §27）：加卡要过剧本的禁用清单，命中 → `40955`。
 * 它只落在 {@link #add} 的判序 ⑦（在 40920 之后、落库之前），判定实现整体在
 * {@link ScenarioForbiddenService#assertCardAllowedInScenario}——本类只负责"什么时候问"，
 * 不负责"怎么判"。`activate` 不判（用户拍板「只拦加卡 POST」）。
 *
 * **派生字段一律批量取**（§18.2 明写前端不许多请求一次）：先取行 → 收集 `character_id` 做一次
 * `findAllById` → 再收集卡主做一次 `findAllById`。**没有逐行查库**。
 *
 * ⚠️ 依赖方向是单向的：本服务 → {@link CampaignService}（借可见性）；
 * `CampaignService` **不注入本服务**，退团停用（R10）走
 * {@link CampaignCharacterRepository#deactivatePlayerCardsOf} 一条批量 update——没有循环依赖。
 */
@Service
public class CampaignCharacterService {

    private final CampaignCharacterRepository repository;
    private final CampaignRepository campaignRepository;
    private final CampaignService campaignService;
    private final CharacterService characterService;
    private final CharacterRepository characterRepository;
    private final UserRepository userRepository;
    private final OperationLogService operationLogService;
    /**
     * **经验到账 → 两轨升级 → 重算上限**的唯一实现（D65，契约 §45.2）。
     * 手动补发与战斗结算共用它，本类只负责权限、目标与日志。
     */
    private final CharacterProgressService characterProgressService;
    /**
     * **应用层校验第 83 条的唯一实现**（契约 §69.5）：剧本禁用清单的拉卡拦截。
     *
     * 为什么本类只调它、不自己读那四张表：判定涉及 `T_SCENARIO_FORBIDDEN` + 角色卡三类生效行
     * （天赋 / 技能 / 物品各一张），散在本类会让「加卡」这个 30 行的判序里插进一段跨五张表的查询；
     * 而「候选范围（第 82 条）」也要读同一份清单，两处合成一个服务才不会出现两份清单语义。
     */
    private final ScenarioForbiddenService scenarioForbiddenService;
    /**
     * **战役镜像的唯一写入口**（契约 §72，D95）：拉卡落库后（判序 ⑧ 之后）调
     * {@code snapshotCharacterIfNeeded}。只调用，不改镜像包；依赖方向单向，没有回边。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager;

    public CampaignCharacterService(CampaignCharacterRepository repository,
                                    CampaignRepository campaignRepository,
                                    CampaignService campaignService,
                                    CharacterService characterService,
                                    CharacterRepository characterRepository,
                                    UserRepository userRepository,
                                    OperationLogService operationLogService,
                                    CharacterProgressService characterProgressService,
                                    ScenarioForbiddenService scenarioForbiddenService,
                                    com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager) {
        this.repository = repository;
        this.campaignRepository = campaignRepository;
        this.campaignService = campaignService;
        this.characterService = characterService;
        this.characterRepository = characterRepository;
        this.userRepository = userRepository;
        this.operationLogService = operationLogService;
        this.characterProgressService = characterProgressService;
        this.scenarioForbiddenService = scenarioForbiddenService;
        this.campaignSnapshotManager = campaignSnapshotManager;
    }

    // ---------- 加卡 ----------

    /**
     * 把一张角色卡放进战役（§18.1 第 1 行）。**判定顺序是契约钉死的**（§18.3 R1–R6），
     * 因为测试按顺序取码：
     *
     * <ol>
     *   <li>只有本战役店家：不存在 40411 / 别店店家 40302（玩家由控制器 40300 拦下）；</li>
     *   <li>终态战役（已完结 / 已取消）→ {@code 40902}；</li>
     *   <li>取卡：卡不存在 / 类别未知 → {@code 40406}；</li>
     *   <li>类别分流：NPC / 固定物建筑必须是店家自己的（否则 40302）；玩家卡的主人必须在本战役在团（否则 40411）；</li>
     *   <li>卡自身必须是「启用」→ {@code 40902}（R4）；</li>
     *   <li>同战役同卡已存在（`uq`）→ {@code 40920}（R5）；</li>
     *   <li>【】剧本禁用清单命中 → {@code 40955}（应用层校验第 83 条，契约 §69.5）；</li>
     *   <li>定状态落库（R6）——**不报错**。</li>
     * </ol>
     *
     * **禁用清单这一判为什么排在 ⑥ 之后**（契约 §69.5）：重复加卡这类更早的错先报，
     * 避免「已经告诉我们这卡在战役里了，却又报另一条」。它**只在加卡这一刻判**——
     * `activate` 不判、战斗与桌面动作不判、改清单不回溯存量行（用户 2026-11-03 拍板）。
     */
    @Transactional
    public CampaignCharacterDtos.CampaignCharacterView add(
            String campaignId, String userId, CampaignCharacterDtos.CreateCampaignCharacterRequest request) {
        // ① 只有本战役店家能拉卡（管理员不特殊，必须是该战役 shop_id）
        CampaignEntity campaign = requireCampaignForShopWrite(campaignId, userId);            // 40411 / 40302
        requireOpen(campaign, "把角色卡放进战役");                                               // ② 40902
        // ③ 取卡：拉玩家卡时卡主可以不是店家本人，所以这里按 id 读并逐个校验类别 / 归属
        CharacterEntity character = request.characterId() == null ? null
                : characterRepository.findById(request.characterId()).orElse(null);
        if (character == null || !(CharacterKinds.NPC.equals(character.getCharacterKind())
                || CharacterKinds.PLAYER.equals(character.getCharacterKind())
                || CharacterKinds.FIXED_BUILDING.equals(character.getCharacterKind()))) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);                               // 40406
        }
        requireShopMayPull(campaign, character, userId);                                         // ④ 40302 / 40411
        requireCharacterActive(character, "放进战役");                                            // ⑤ 40902
        // ⑤-2（D164 追加 / 契约 §137）：**固定物建筑每次引入都新建一个实例**——
        // 用户口径「同一个固定物建筑在同场战役中可以被多次引入」。实例有独立 character_id，
        // 位置 / 生命值 / 战斗状态各自独立；模板留在卡池里可再次引入。
        if (CharacterKinds.FIXED_BUILDING.equals(character.getCharacterKind())) {
            character = characterService.createFixedBuildingInstance(character, userId);
        }
        if (repository.existsByCampaignIdAndCharacterId(campaignId, character.getCharacterId())) { // ⑥ 40920
            throw new BizException(ErrorCode.CARD_ALREADY_IN_CAMPAIGN);
        }
        // ⑦ 40955（应用层校验第 83 条，契约 §69.5）：卡上**当前生效**的技能 / 天赋 / 物品
        // 与**该战役所属剧本**的禁用清单求交，命中就拒（message 带卡名与被命中的三个类别名）。
        // 判定材料只读生效行（EFFECTIVE / EQUIPPED / HELD）——已拆下 / 失效 / 已移除的不算命中。
        scenarioForbiddenService.assertCardAllowedInScenario(
                campaign.getScenarioId(), character.getCharacterId(), character.getCharacterName());
        String status = initialStatus(campaign, character);                                      // ⑧ R6

        LocalDateTime now = LocalDateTime.now();
        CampaignCharacterEntity row = new CampaignCharacterEntity();
        row.setCampaignCharacterId(UserService.newId());
        row.setCampaignId(campaignId);
        row.setCharacterId(character.getCharacterId());
        row.setStatus(status);
        // 「可战斗」是参战前的默认值（字典 CAMPAIGN_COMBAT_STATUS 的语义，见 CombatStatuses）；
        // 「不可战斗」只由战斗结算写，本批一个码值都不动。
        row.setCombatStatus(CombatStatuses.FIGHTABLE);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        try {
            repository.saveAndFlush(row);
        } catch (DataIntegrityViolationException ex) {
            // 并发下"先查后插"可能双双通过：唯一约束 uq_t_campaign_character 才是最终防线
            throw new BizException(ErrorCode.CARD_ALREADY_IN_CAMPAIGN);
        }
        // （契约 §72 / 业务规则 §29 R2，D95）：判序 ⑧ 落库**之后**拉卡即镜像。
        // 只有 NPC 卡复制（玩家卡在 Manager 里跳过）；幂等（唯一键命中即跳过，不刷新）；
        // 镜像失败随事务回滚——镜像不成功不能算「拉卡成功」。
        campaignSnapshotManager.snapshotCharacterIfNeeded(
                campaignId, row.getCampaignCharacterId(), character.getCharacterId());
        // （批次 86，契约 §83.2）：拉卡即把行动点初始化为上限——NPC 落刚建好的副本行，
        // 玩家卡落实际卡（写入真源与镜像同一分流点，调用方不自己判 character_kind）。
        campaignSnapshotManager.refillActionPoint(row.getCampaignCharacterId(), now);
        return toView(row);
    }

    // ---------- 拉人时可选的玩家角色卡（契约 §147） ----------

    /**
     * **店家搜到玩家后，列出他名下可被拉进本战役的角色卡**（批次 157 / 契约 §147）。
     *
     * <p>范围（用户 2026-12-08 更正）：「可被拉进战役」= **拉进来会在用**（`ACTIVE`）。所以候选只留：
     * 该玩家**已启用**的 `PLAYER` 卡、**还没有**在本战役里、**未命中校验 14**（在别的未结束战役里在用）、
     * 且该玩家在本战役**还没有**在用玩家卡（校验 19）。命中的卡一律不列，不能靠「拉进来先停用」凑数。
     *
     * <p>权限：本战役店家 / 管理员（`40411` / `40302`）；目标必须是玩家账号（否则 `40000`）。
     */
    @Transactional(readOnly = true)
    public List<CampaignCharacterDtos.PlayerCardCandidateView> playerCardCandidates(
            String campaignId, String operatorId, String userId) {
        requireCampaignForShopWrite(campaignId, operatorId);                                  // 40411 / 40302
        UserEntity target = userRepository.findById(userId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "用户不存在"));      // 40400
        if (!Roles.PLAYER.equals(target.getUserType())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "只能拉玩家账号进战役");        // 40000
        }
        // 校验 19：他在本战役已有一张在用玩家卡 → 再拉哪张都只会落 INACTIVE，候选为空。
        if (hasActivePlayerCardInCampaign(campaignId, userId, null)) {
            return List.of();
        }
        List<CampaignCharacterDtos.PlayerCardCandidateView> views = new ArrayList<>();
        for (CharacterEntity card : characterRepository
                .findByUserIdAndCharacterKindOrderByCreatedAtDesc(userId, CharacterKinds.PLAYER)) {
            if (!CharacterStatuses.CHARACTER_ACTIVE.equals(card.getStatus())) {
                continue;   // 未启用的卡放不进战役（§18.3 R4）
            }
            if (repository.existsByCampaignIdAndCharacterId(campaignId, card.getCharacterId())) {
                continue;   // 已经在本战役里：不出现在候选里
            }
            if (hasActiveInOtherOpenCampaign(card.getCharacterId(), campaignId)) {
                continue;   // 校验 14：这张卡在别的未结束战役里在用 → 拉进来只会停用，不算「可拉」
            }
            views.add(new CampaignCharacterDtos.PlayerCardCandidateView(
                    card.getCharacterId(), card.getCharacterName(), card.getLevel(),
                    card.getPortraitUrl()));
        }
        return views;
    }

    // ---------- 成员回归（R10 的反向） ----------

    /**
     * **拉人进战役 + 把这个人此前的玩家卡恢复在用**（批次 153 / 契约 §144.6）。
     *
     * <p>用户报告（2026-12-07 第 8 条）：「店家对玩家移出战役，再将玩家拉回战役，发现战役中角色栏
     * 不存在玩家。」原因是移出时 §18.3 R10 把他的玩家卡批量置了 `INACTIVE`，而拉回只改成员行状态，
     * 没有任何一步把卡恢复——桌面 `/board.characters[]` 只返回 `ACTIVE` 行，于是人回来了、卡不见了。
     *
     * <p>本方法是「拉人」的唯一入口：先走 {@link CampaignService#addMember}（原判序一字不改：
     * 权限 / 终态 / 玩家类型 / 同组 / 重复拉 40912），再按**同一套校验 19 → 14** 恢复该成员的玩家卡。
     * 恢复不了（他在本战役已有另一张在用玩家卡 / 这张卡在别的未结束战役里在用）就保持 `INACTIVE`——
     * 那是校验 14 / 19 的正常结果，不是错误，玩家回到战役后可以自己再启用。
     */
    @Transactional
    public CampaignDtos.CampaignMemberView rejoinMember(String campaignId, String shopId, String targetUserId) {
        CampaignDtos.CampaignMemberView view = campaignService.addMember(campaignId, shopId, targetUserId);
        reactivateReturningMemberCards(campaignId, targetUserId);
        return view;
    }

    /**
     * 把**刚回归的成员**在本战役里的玩家卡恢复为 `ACTIVE`（R10 的反向；只恢复一张）。
     *
     * <p>判定复用本类已有的两个私有方法（校验 19 / 14），不另写一份：
     * <ul>
     *   <li>19：他在本战役**已经有**一张在用玩家卡 → 不再恢复第二张（只认第一张）；</li>
     *   <li>14：这张卡在别的未结束战役里在用 → 保持停用（它被另一场战役占着）。</li>
     * </ul>
     * 顺序按 §18.2 的同一口径（`created_at` → `campaign_character_id`），所以「哪一张被恢复」是确定的。
     */
    private void reactivateReturningMemberCards(String campaignId, String userId) {
        List<CampaignCharacterEntity> rows = new ArrayList<>(repository.findByCampaignIdAndStatus(
                campaignId, CampaignCharacterStatuses.INACTIVE));
        if (rows.isEmpty()) {
            return;
        }
        rows.sort(Comparator
                .comparing(CampaignCharacterEntity::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(CampaignCharacterEntity::getCampaignCharacterId,
                        Comparator.nullsLast(Comparator.naturalOrder())));
        Map<String, CharacterEntity> cards = new HashMap<>();
        for (CharacterEntity card : characterRepository.findAllById(rows.stream()
                .map(CampaignCharacterEntity::getCharacterId)
                .filter(Objects::nonNull)
                .distinct()
                .toList())) {
            cards.put(card.getCharacterId(), card);
        }
        LocalDateTime now = LocalDateTime.now();
        boolean restored = false;
        for (CampaignCharacterEntity row : rows) {
            CharacterEntity card = cards.get(row.getCharacterId());
            if (card == null || !CharacterKinds.PLAYER.equals(card.getCharacterKind())
                    || !userId.equals(card.getUserId())) {
                continue;
            }
            if (restored) {
                continue;   // 校验 19：一个玩家在本战役只恢复一张在用玩家卡
            }
            if (hasActiveInOtherOpenCampaign(card.getCharacterId(), campaignId)) {
                continue;   // 校验 14：这张卡在别的未结束战役里还在用
            }
            row.setStatus(CampaignCharacterStatuses.ACTIVE);
            row.setUpdatedAt(now);
            repository.save(row);
            restored = true;
        }
    }

    // ---------- 读 ----------

    /** 该战役的**全部**角色卡行（含已停用，§18.1）。店家或在团成员可见。 */
    @Transactional(readOnly = true)
    public List<CampaignCharacterDtos.CampaignCharacterView> list(String campaignId, String viewerId) {
        campaignService.requireVisibleCampaign(campaignId, viewerId);
        return assemble(repository.findByCampaignId(campaignId), null);
    }

    /**
     * **我自己**放进这个战役的卡（§18.2 冻结的筛选口径）：按 `T_CHARACTER.user_id = 当前登录用户` 筛
     * ——**不是**"我战役里的所有卡"。店家在此只看得到自己的 NPC 卡，看得到玩家的卡请走上面那个读口子。
     */
    @Transactional(readOnly = true)
    public List<CampaignCharacterDtos.CampaignCharacterView> listMine(String campaignId, String viewerId) {
        campaignService.requireVisibleCampaign(campaignId, viewerId);
        return assemble(repository.findByCampaignId(campaignId), viewerId);
    }

    // ---------- 启停 ----------

    /**
     * 停用自己放进去的一张卡（在用 → 已停用）。判定顺序同 §18.3 R9：
     * 可见性 → 行存在且属于本战役（{@code 40414}）→ **卡主是调用者**（{@code 40302}，
     * 店家对自己的玩家的卡也一样拒）→ 终态战役（{@code 40902}）→ 已经是这个状态就**幂等返回**。
     */
    @Transactional
    public CampaignCharacterDtos.CampaignCharacterView deactivate(
            String campaignId, String campaignCharacterId, String userId) {
        CampaignEntity campaign = campaignService.requireVisibleCampaign(campaignId, userId);   // 40411
        CampaignCharacterEntity row = requireRowOfCampaign(campaignId, campaignCharacterId);   // 40414
        requireCardOwner(row, userId);                                                         // 40302
        requireOpen(campaign, "停用角色卡");                                                     // 40902
        if (CampaignCharacterStatuses.INACTIVE.equals(row.getStatus())) {
            return toView(row);                                                                // 幂等：不写库
        }
        row.setStatus(CampaignCharacterStatuses.INACTIVE);
        row.setUpdatedAt(LocalDateTime.now());
        return toView(row);
    }

    /**
     * 启用自己放进去的一张卡（已停用 → 在用）。判定顺序同 §18.3 R9：
     * 可见性 → 行存在且属于本战役（{@code 40414}）→ 卡主是调用者（{@code 40302}）→
     * 终态战役（{@code 40902}）→ R4 卡必须已启用（{@code 40902}）→
     * **校验 19 先判**（同战役同卡主已有在用玩家卡 → {@code 40921}）→
     * **校验 14 后判**（这张卡在其它未结束战役里已在用 → {@code 40919}）→ 幂等。
     *
     * `NPC` 卡跳过 14 / 19（§18.3 R7 的例外：NPC 可被多个战役共用）。
     */
    @Transactional
    public CampaignCharacterDtos.CampaignCharacterView activate(
            String campaignId, String campaignCharacterId, String userId) {
        CampaignEntity campaign = campaignService.requireVisibleCampaign(campaignId, userId);   // 40411
        CampaignCharacterEntity row = requireRowOfCampaign(campaignId, campaignCharacterId);   // 40414
        CharacterEntity character = requireCardOwner(row, userId);                             // 40302
        requireOpen(campaign, "启用角色卡");                                                     // 40902
        requireCharacterActive(character, "启用");                                              // 40902（R4：加与 activate 都判）
        if (CampaignCharacterStatuses.ACTIVE.equals(row.getStatus())) {
            return toView(row);                                                                // 幂等：不写库
        }
        if (CharacterKinds.PLAYER.equals(character.getCharacterKind())) {
            if (hasActivePlayerCardInCampaign(campaignId, character.getUserId(), row.getCampaignCharacterId())) {
                throw new BizException(ErrorCode.CARD_ALREADY_ACTIVE_IN_CAMPAIGN);              // 40921（校验 19）
            }
            if (hasActiveInOtherOpenCampaign(character.getCharacterId(), campaignId)) {
                throw new BizException(ErrorCode.CARD_IN_OTHER_OPEN_CAMPAIGN);                  // 40919（校验 14）
            }
        }
        row.setStatus(CampaignCharacterStatuses.ACTIVE);
        LocalDateTime now = LocalDateTime.now();
        row.setUpdatedAt(now);
        // （批次 86，契约 §83.2）：启用与「入战役初始化」一致——行动点回满到生效卡面的上限
        // （NPC 写副本行、玩家卡写实际卡；等级 / 职业等级取生效卡面）。
        campaignSnapshotManager.refillActionPoint(campaignCharacterId, now);
        return toView(row);
    }

    // ---------- 恢复可战斗 / 经验补发（D42，契约 §38.3） ----------

    /**
     * **恢复可战斗**（店家 / 管理员）：置 `combat_status = FIGHTABLE`，且当前生命值
     * `≤ 0`（或未初始化 `NULL`——读作 0）时置 1，避免「刚恢复又被判不可战斗」。
     *
     * 判定顺序：战役存在 → `40411`；不是该战役店家 / 管理员 → `40302`；
     * 目标必须是本战役角色卡 → `40414`（契约 §38.3 只要求「属于本战役」，
     * **不额外要求行是「在用」**——Lead 裁定）。
     *
     * **幂等**：已经是可战斗再调仍 `200`（状态与血量不再变），但每次成功调用都写一行
     * `BATTLE_COMBAT_RESTORE` 操作日志（Lead 裁定：重复调用也留痕）。
     * 返回既有形状 `CampaignCharacterView`。
     *
     * ## 效力边界：本方法**不**受「复活效果」闸门约束（契约 §75.6 / 业务规则 §32.5 末段）
     *
     * 生命值归 0 的复活规则（契约 §75.4 第 4 条）只收「**技能 / 物品**」这两类来源；
     * 本方法是**主持人的数据修正手段**（把倒下的卡扶起来继续跑团），不是游戏内道具，
     * 所以这里**保持原行为**：生命 ≤ 0（或 NULL——读作 0）时置 1、状态置 `FIGHTABLE`。
     *
     * 由此有两个刻意的后果，不要当成缺陷来「修」：
     * 1. 它**不删除**也不再生成增减益（清空只发生在生命值归 0 的那个时点，见
     *    {@code CampaignBuffService#clearCharacterBuffs}）；
     * 2. 它把生命值补到 1 之后，鬼魂态与鬼魂立绘**自然消失**（鬼魂态由生命值派生，不另存标记），
     *    但这条恢复路径不经过技能 / 物品，因此不受 `revive_effect` 限制——
     *    是否也要收紧**待用户确认**（契约 §75.6 已登记该疑问）。
     */
    @Transactional
    public CampaignCharacterDtos.CampaignCharacterView restoreCombat(
            String campaignId, String campaignCharacterId, String operatorId) {
        requireCampaignForShopWrite(campaignId, operatorId);                                 // 40411 / 40302
        CampaignCharacterEntity row = requireRowOfCampaign(campaignId, campaignCharacterId); // 40414

        String combatStatusBefore = row.getCombatStatus();
        // （D95 双轨）：恢复可战斗的「生命值 ≤ 0 时置 1」要按卡面所在侧读写——
        // NPC 读 / 写副本行，玩家卡读写实际卡（应用层校验第 86 条的唯一分流点）。
        Integer healthBefore = campaignSnapshotManager.healthOf(campaignCharacterId);

        LocalDateTime now = LocalDateTime.now();
        row.setCombatStatus(CombatStatuses.FIGHTABLE);
        row.setUpdatedAt(now);
        Integer healthAfter = healthBefore;
        if (healthBefore == null || healthBefore <= 0) {
            campaignSnapshotManager.writeHealth(campaignCharacterId, 1, now);
            healthAfter = 1;
        }

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("campaignId", campaignId);
        detail.put("characterId", row.getCharacterId());
        detail.put("combatStatusBefore", combatStatusBefore);
        detail.put("healthBefore", healthBefore);
        detail.put("healthAfter", healthAfter);
        operationLogService.record(operatorId, OperationLogActions.BATTLE_COMBAT_RESTORE,
                OperationLogActions.TARGET_CAMPAIGN_CHARACTER, campaignCharacterId, detail);

        return toView(row);
    }

    /**
     * **手动补发经验**（店家 / 管理员，契约 §38.3 第 5 行；§45.6 收紧）：
     * `amount` 必须是 **> 0 的整数**（`≤ 0` → `40000`，不再允许扣经验）；目标必须是本战役角色卡
     * → `40414`；经验累加走 {@link CharacterProgressService#applyExperience}（唯一实现点）。
     *
     * **批次 84 起经验到账不再升级**（契约 §81.1）：`levelAfter` / `levelsGained` 恒为「不变」；
     * 升级改由 {@code CharacterGrowthService#levelUp} 手动触发。
     *
     * 写 `CHAR_EXP_ADJUST` 日志（`amount` / `reason` / `expBefore` / `expAfter`，契约 §45 追加
     * `levelBefore` / `levelAfter` / `professionLevelBefore` / `professionLevelAfter`——批次 84 起
     * 前后等级恒相同，字段保留给历史日志与回执形状）；
     * 返回 `ExpAdjustView`，其中 `expAwarded` **恒等于 `amount`**、`expNow = expBefore + amount`。
     */
    @Transactional
    public CampaignCharacterDtos.ExpAdjustView adjustExp(
            String campaignId, String campaignCharacterId, String operatorId,
            CampaignCharacterDtos.ExpAdjustRequest request) {
        requireCampaignForShopWrite(campaignId, operatorId);                                 // 40411 / 40302
        CampaignCharacterEntity row = requireRowOfCampaign(campaignId, campaignCharacterId); // 40414
        int amount = requireExpAmount(request == null ? null : request.amount());            // 40000
        String reason = request == null ? null : request.reason();
        CharacterEntity character = characterRepository.findById(row.getCharacterId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "这一行的角色卡已经不存在了"));

        // （D95 双轨）经验到账分流：NPC → 副本（CampaignSnapshotManager#applyExperience）；
        // 玩家卡 → 原路径（§45.2 唯一实现点）。批次 84 起两侧都只累加经验、不再自动升级。
        int expAfter;
        int levelAfter;
        int levelsGained;
        Integer professionLevelAfter;
        Integer professionLevelsGained;
        Integer expBeforeForLog;
        Integer levelBeforeForLog;
        Integer professionLevelBeforeForLog;
        LocalDateTime now = LocalDateTime.now();
        com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager.SnapshotProgress snapshotProgress =
                campaignSnapshotManager.applyExperience(campaignCharacterId, amount, now);
        if (snapshotProgress.expAfter() != null) {
            // NPC：副本侧到账（expAfter 非 null 是「走了副本」的标记）
            expAfter = snapshotProgress.expAfter();
            levelAfter = snapshotProgress.levelAfter();
            levelsGained = snapshotProgress.levelsGained();
            professionLevelAfter = snapshotProgress.professionLevelAfter();
            professionLevelsGained = snapshotProgress.professionLevelsGained();
            expBeforeForLog = snapshotProgress.expBefore();
            levelBeforeForLog = snapshotProgress.levelBefore();
            professionLevelBeforeForLog = snapshotProgress.professionLevelBefore();
        } else {
            // 玩家卡（含**没有镜像行的历史 NPC 行**，走实际卡兜底）：原路径（唯一实现点 §45.2），
            // 四个「前后值」全部取自 ProgressResult——兜底路径的回执形状必须与镜像前完全一致。
            CharacterProgressService.ProgressResult progress =
                    characterProgressService.applyExperience(character.getCharacterId(), amount);
            expAfter = progress.expAfter();
            levelAfter = progress.levelAfter();
            levelsGained = progress.levelsGained();
            professionLevelAfter = progress.professionLevelAfter();
            professionLevelsGained = progress.professionLevelsGained();
            expBeforeForLog = progress.expBefore();
            levelBeforeForLog = progress.levelBefore();
            professionLevelBeforeForLog = progress.professionLevelBefore();
        }

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("campaignId", campaignId);
        detail.put("characterId", character.getCharacterId());
        detail.put("amount", amount);
        detail.put("reason", reason);
        detail.put("expBefore", expBeforeForLog != null ? expBeforeForLog : expAfter - amount);
        detail.put("expAfter", expAfter);
        // （契约 §45.2）：日志追加两轨升级前后等级（无职业时职业两项为 null；
        // D95 起 NPC 副本侧职业轨同样落副本列，所以两类卡的回执形状一致）
        detail.put("levelBefore", levelBeforeForLog != null ? levelBeforeForLog : levelAfter - levelsGained);
        detail.put("levelAfter", levelAfter);
        detail.put("professionLevelBefore", professionLevelBeforeForLog);
        detail.put("professionLevelAfter", professionLevelAfter);
        operationLogService.record(operatorId, OperationLogActions.CHAR_EXP_ADJUST,
                OperationLogActions.TARGET_CAMPAIGN_CHARACTER, campaignCharacterId, detail);

        return new CampaignCharacterDtos.ExpAdjustView(
                campaignCharacterId, character.getCharacterId(), character.getCharacterName(),
                amount, expAfter,
                levelAfter, levelsGained,
                professionLevelAfter, professionLevelsGained);
    }

    // ---------- 规则 ----------

    /**
     * 战役写权限（契约 §38 的两个新端点）：**该战役的店家 / 管理员**。
     *
     * 三段判定与 `BattleService#requireBattleWritable` 同形：战役不存在 → `40411`；
     * 是店家 / 管理员但不是这个战役的 → `40302`；其余（控制器已挡玩家，理论上到不了）→ `40411`。
     * 管理员**不特殊**：只有当他本身就是该战役的 `shop_id` 时才放行（与既有 `requireOwned`、
     * §18.3 R3 的注一致）。
     */
    private CampaignEntity requireCampaignForShopWrite(String campaignId, String userId) {
        CampaignEntity campaign = campaignRepository.findById(campaignId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_NOT_FOUND));       // 40411
        if (campaign.getShopId().equals(userId)) {
            return campaign;
        }
        if (isShopOrAdmin(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能操作自己开的战役下的角色卡");  // 40302
        }
        throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);                             // 40411
    }

    private boolean isShopOrAdmin(String userId) {
        return userRepository.findById(userId)
                .map(UserEntity::getUserType)
                .map(type -> Roles.SHOP.equals(type) || Roles.ADMIN.equals(type))
                .orElse(false);
    }

    /**
     * 补发经验的 `amount`：必填整数、**必须 > 0**、不超整型 → 否则 `40000`
     * （契约 §45.6：不再允许负数扣经验）。
     */
    private int requireExpAmount(Object raw) {
        if (raw == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "amount 必填");
        }
        int amount;
        if (raw instanceof Integer value) {
            amount = value;
        } else if (raw instanceof Long value) {
            if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                throw new BizException(ErrorCode.PARAM_INVALID, "amount 超出整型范围");
            }
            amount = value.intValue();
        } else if (raw instanceof Short value) {
            amount = value.intValue();
        } else if (raw instanceof Byte value) {
            amount = value.intValue();
        } else {
            throw new BizException(ErrorCode.PARAM_INVALID, "amount 必须是整数");
        }
        if (amount <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "amount 必须大于 0");
        }
        return amount;
    }

    /** 终态战役只读（§18.3 R2）：两个写口子都先过它。 */
    private void requireOpen(CampaignEntity campaign, String action) {
        if (CampaignStatuses.isTerminal(campaign.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已经是 " + campaign.getStatus() + "，不能" + action);
        }
    }

    /**
     * **校验 18 的类别分流**（§18.3 R3）。两张表都按"不可见即 404"处理：
     * 调用方无从分辨"这个战役不存在"与"这个战役不归我 / 我不在团"。
     */
    private void requireShopMayPull(CampaignEntity campaign, CharacterEntity character, String userId) {
        // （D162，契约 §132）：固定物建筑与 NPC 同一条归属口径——只能由本战役店家拉自己名下的卡。
        if (CharacterKinds.NPC.equals(character.getCharacterKind())
                || CharacterKinds.FIXED_BUILDING.equals(character.getCharacterKind())) {
            if (!userId.equals(character.getUserId())) {
                throw new BizException(ErrorCode.NOT_OWNER, "只能拉自己名下的 NPC 角色卡 / 固定物建筑卡");
            }
            return;
        }
        // 玩家卡：店家只能拉本战役在团成员名下的玩家卡（先拉人、再拉卡；店家页面已经按这个顺序调用）。
        if (!campaignService.isActiveMember(campaign.getCampaignId(), character.getUserId())) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND,
                    "该玩家不在这个战役里，不能把他的角色卡拉进战役");
        }
    }

    /**
     * **R4**：卡自身必须已启用（建卡时是 `DRAFT`，要先 `POST /api/characters/{id}/enable`）。
     * **加卡与 `activate` 都判**（§18.6 的钉子之一）。
     */
    private void requireCharacterActive(CharacterEntity character, String action) {
        if (!CharacterStatuses.CHARACTER_ACTIVE.equals(character.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "角色卡当前状态是 " + character.getStatus() + "，不能" + action + "（请先启用角色卡）");
        }
    }

    /**
     * **R6（校验 19 → 校验 14）**：加卡时由服务端定状态，**不报错**。
     *
     * `NPC` 直接 `ACTIVE`（校验 14 / 19 都只约束玩家卡）；玩家卡则"已经在用一张"或"这张卡在别的
     * 未结束战役里在用"→ `INACTIVE`（登记进来了，但先不在用），客户端可以从 `status` 看出这件事。
     */
    private String initialStatus(CampaignEntity campaign, CharacterEntity character) {
        // （D162，契约 §132）：固定物建筑与 NPC 一样直接「在用」——校验 14 / 19 只约束玩家卡。
        if (CharacterKinds.NPC.equals(character.getCharacterKind())
                || CharacterKinds.FIXED_BUILDING.equals(character.getCharacterKind())) {
            return CampaignCharacterStatuses.ACTIVE;
        }
        if (hasActivePlayerCardInCampaign(campaign.getCampaignId(), character.getUserId(), null)) {
            return CampaignCharacterStatuses.INACTIVE;                                          // 校验 19 先判
        }
        if (hasActiveInOtherOpenCampaign(character.getCharacterId(), campaign.getCampaignId())) {
            return CampaignCharacterStatuses.INACTIVE;                                          // 校验 14 后判
        }
        return CampaignCharacterStatuses.ACTIVE;
    }

    /**
     * **校验 19**：这个战役里，这个卡主是不是**已经有一张在用的玩家卡**。
     *
     * 只统计 `character_kind = PLAYER` 的卡——店家名下的 NPC 卡不占玩家的"在用位"。
     * `excludeCampaignCharacterId` 供 `activate` 排除自己那一行（加卡时为 `null`）。
     */
    private boolean hasActivePlayerCardInCampaign(String campaignId, String userId,
                                                  String excludeCampaignCharacterId) {
        List<String> characterIds = repository
                .findByCampaignIdAndStatus(campaignId, CampaignCharacterStatuses.ACTIVE).stream()
                .filter(row -> !Objects.equals(row.getCampaignCharacterId(), excludeCampaignCharacterId))
                .map(CampaignCharacterEntity::getCharacterId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (characterIds.isEmpty()) {
            return false;
        }
        for (CharacterEntity character : characterRepository.findAllById(characterIds)) {
            if (userId.equals(character.getUserId())
                    && CharacterKinds.PLAYER.equals(character.getCharacterKind())) {
                return true;
            }
        }
        return false;
    }

    /**
     * **校验 14**：这张卡在**其它未结束战役**（`CAMPAIGN_STATUS ∈ {PREPARING, ONGOING}`）里
     * 是不是已有在用行。**已完结 / 已取消的战役不算占用**，所以这里必须跨表看 `T_CAMPAIGN.status`
     * ——`T_CAMPAIGN_CHARACTER` 上没有战役状态。
     */
    private boolean hasActiveInOtherOpenCampaign(String characterId, String currentCampaignId) {
        List<String> otherCampaignIds = repository
                .findByCharacterIdAndStatus(characterId, CampaignCharacterStatuses.ACTIVE).stream()
                .map(CampaignCharacterEntity::getCampaignId)
                .filter(Objects::nonNull)
                .filter(id -> !id.equals(currentCampaignId))
                .distinct()
                .toList();
        if (otherCampaignIds.isEmpty()) {
            return false;
        }
        return campaignRepository.findByCampaignIdIn(otherCampaignIds).stream()
                .anyMatch(campaign -> CampaignStatuses.OPEN.contains(campaign.getStatus()));
    }

    /**
     * 取一行并断言属于本战役（不属于 → {@code 40414}）。
     *
     * <p>包内可见：{@link FixedBuildingService}（D162，契约 §132）要复用它来做移除前的类别判定，
     * 不再写第二份「行属不属于这个战役」的实现。
     */
    CampaignCharacterEntity requireRowOfCampaign(String campaignId, String campaignCharacterId) {
        return repository.findInCampaign(campaignId, campaignCharacterId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND));
    }

    /** **不是卡主 → `40302`**（§18.3 R9 第 ③步）——**店家身份不是通行证**：他不能替玩家启停。 */
    private CharacterEntity requireCardOwner(CampaignCharacterEntity row, String userId) {
        CharacterEntity character = characterRepository.findById(row.getCharacterId())
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND,
                        "这一行的角色卡已经不存在了"));
        if (!userId.equals(character.getUserId())) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能启停自己名下的角色卡");
        }
        return character;
    }

    // ---------- 装配（批量取卡与昵称，绝不 N+1） ----------

    private CampaignCharacterDtos.CampaignCharacterView toView(CampaignCharacterEntity row) {
        return assemble(List.of(row), null).get(0);
    }

    /**
     * 单行视图（D167 / 契约 §140.4 的 `vision-share` 回执用）：先过战役可见性，再装配。
     */
    public CampaignCharacterDtos.CampaignCharacterView viewOf(String campaignId, String campaignCharacterId,
                                                              String viewerId) {
        campaignService.requireVisibleCampaign(campaignId, viewerId);
        return toView(requireRowOfCampaign(campaignId, campaignCharacterId));
    }

    /**
     * 主持人指定 / 取消指定 NPC 参与行动排序（用户 2026-12-19）。
     *
     * <p>只有本战役店家能改（别店店家 40302、战役不存在 40411；玩家由控制器 40300 拦下）。
     * 只能指定本战役里的普通 NPC（玩家卡 / 固定物建筑 → 40000）；终态战役 → 40902。
     * 只是记下指定标记：参与范围由回合引擎读侧动态判定，不在这里改 `turn_order`。
     */
    @Transactional
    public CampaignCharacterDtos.CampaignCharacterView setTurnDesignation(
            String campaignId, String campaignCharacterId, String operatorId, boolean designated) {
        CampaignEntity campaign = requireCampaignForShopWrite(campaignId, operatorId);            // 40411 / 40302
        CampaignCharacterEntity row = requireRowOfCampaign(campaignId, campaignCharacterId);       // 40414
        CharacterEntity character = characterRepository.findById(row.getCharacterId())
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND));    // 40414
        if (!CharacterKinds.NPC.equals(character.getCharacterKind())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "只能指定 NPC 角色是否参与行动排序");    // 40000
        }
        if (CampaignStatuses.isTerminal(campaign.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已经是 " + campaign.getStatus() + "，不能改行动排序指定");               // 40902
        }
        row.setTurnDesignated(designated ? 1 : 0);
        row.setUpdatedAt(LocalDateTime.now());
        repository.saveAndFlush(row);
        return toView(row);
    }

    /**
     * 把行装配成视图，**派生字段全部批量取**：
     * 行 → 一次 `findAllById` 取卡（名字 / 类别 / 卡主）→ 一次 `findAllById` 取昵称。
     *
     * 排序在这里做，且只在这里（§18.2 冻结）：`createdAt` 升序、同值按 `campaignCharacterId` 升序；
     * `createdAt` 为 `NULL` 的行排最后（`NULL` 在 SQL 里排前还是排后是方言问题，不能交给数据库）。
     *
     * `onlyOwnerUserId != null` 时只保留卡主是他的行——这就是 `/characters/mine` 的口径
     * （**不是**"我战役里的所有卡"）。
     */
    private List<CampaignCharacterDtos.CampaignCharacterView> assemble(List<CampaignCharacterEntity> rows,
                                                                       String onlyOwnerUserId) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<CampaignCharacterEntity> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator
                .comparing(CampaignCharacterEntity::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(CampaignCharacterEntity::getCampaignCharacterId,
                        Comparator.nullsLast(Comparator.naturalOrder())));

        Map<String, CharacterEntity> characters = new HashMap<>();
        for (CharacterEntity character : characterRepository.findAllById(sorted.stream()
                .map(CampaignCharacterEntity::getCharacterId)
                .filter(Objects::nonNull)
                .distinct()
                .toList())) {
            characters.put(character.getCharacterId(), character);
        }
        Map<String, UserEntity> owners = new HashMap<>();
        for (UserEntity user : userRepository.findAllById(characters.values().stream()
                .map(CharacterEntity::getUserId)
                .filter(Objects::nonNull)
                .distinct()
                .toList())) {
            owners.put(user.getUserId(), user);
        }

        List<CampaignCharacterDtos.CampaignCharacterView> views = new ArrayList<>(sorted.size());
        for (CampaignCharacterEntity row : sorted) {
            CharacterEntity character = characters.get(row.getCharacterId());
            String ownerUserId = character == null ? null : character.getUserId();
            if (onlyOwnerUserId != null && !onlyOwnerUserId.equals(ownerUserId)) {
                continue;
            }
            UserEntity owner = ownerUserId == null ? null : owners.get(ownerUserId);
            views.add(CampaignCharacterDtos.CampaignCharacterView.of(row,
                    character == null ? null : character.getCharacterName(),
                    character == null ? null : character.getCharacterKind(),
                    ownerUserId,
                    owner == null ? null : owner.getNickname()));
        }
        return views;
    }
}

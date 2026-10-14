package com.flyfish.prd.campaign;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterRepository;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.character.CharacterStatuses;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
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
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 战役角色卡（契约 {@code docs/接口契约.md} §18）：**"把某张卡放进战役"这一步**，
 * 也就是批次 8 的战斗要用的 `campaign_character_id` 唯一的来源。
 *
 * **最容易做错的五条，这里是明确落地的口径**：
 *
 * 1. **可见性只有一份实现**（R1）：读写全部先过 {@link CampaignService#requireVisibleCampaign}
 *    （批次 10 起放宽为包内可见）——不可见一律 **40411**，不承认它存在。这里刻意**不再写一遍**
 *    "是不是归属方 / 是不是在团成员"，两份实现迟早漂移。
 * 2. **谁放哪类卡**（R3 / 校验 18）：`NPC` 只许**该战役归属方**（`T_CAMPAIGN.shop_id = 调用者`），
 *    `PLAYER` 只许**卡主本人且是该战役在团成员**——违反都按 §18.3 给 **40411**
 *    （对调用方来说"这个战役对我不存在"）。**管理员不特殊**：他得自己就是 `shop_id`。
 * 3. **加卡不报错、只降级**（R6 / 校验 19）：同战役已有一张在用玩家卡、或这张卡在别的未结束战役里
 *    已在用 → 落 `INACTIVE` 并把 `status` 如实回给客户端。拒绝会让玩家没法预先登记换用的卡。
 *    判定顺序**固定 19 → 14**（两条同时命中都是 `INACTIVE`，但顺序写死，测试按它取码）。
 * 4. **校验 14 只管玩家卡**（R7）：`NPC` 可以被多个未结束战役共用，**必须两次都成功且都是 `ACTIVE`**。
 * 5. **启停幂等**（R9）：目标状态等于当前状态 → `200` 返回当前值，**不写库**
 *    （与 §16.5「先手重算不报错」同一取法）。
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

    public CampaignCharacterService(CampaignCharacterRepository repository,
                                    CampaignRepository campaignRepository,
                                    CampaignService campaignService,
                                    CharacterService characterService,
                                    CharacterRepository characterRepository,
                                    UserRepository userRepository) {
        this.repository = repository;
        this.campaignRepository = campaignRepository;
        this.campaignService = campaignService;
        this.characterService = characterService;
        this.characterRepository = characterRepository;
        this.userRepository = userRepository;
    }

    // ---------- 加卡 ----------

    /**
     * 把一张角色卡放进战役（§18.1 第 1 行）。**判定顺序是契约钉死的**（§18.3 R1–R6），
     * 因为测试按顺序取码：
     *
     * <ol>
     *   <li>战役可见性 → {@code 40411}；</li>
     *   <li>终态战役（已完结 / 已取消）→ {@code 40902}；</li>
     *   <li>取卡 {@link CharacterService#requireOwnedByAnyKind} → {@code 40406} / {@code 40302}；</li>
     *   <li>类别分流（校验 18）：`NPC` 要归属方、`PLAYER` 要在团成员 → 否则 {@code 40411}；</li>
     *   <li>卡自身必须是「启用」→ {@code 40902}（R4）；</li>
     *   <li>同战役同卡已存在（`uq`）→ {@code 40920}（R5）；</li>
     *   <li>定状态落库（R6）——**不报错**。</li>
     * </ol>
     */
    @Transactional
    public CampaignCharacterDtos.CampaignCharacterView add(
            String campaignId, String userId, CampaignCharacterDtos.CreateCampaignCharacterRequest request) {
        CampaignEntity campaign = campaignService.requireVisibleCampaign(campaignId, userId);   // ① 40411
        requireOpen(campaign, "把角色卡放进战役");                                               // ② 40902
        CharacterEntity character = characterService.requireOwnedByAnyKind(                      // ③ 40406 / 40302
                request.characterId(), userId);
        requireCallerMayPlace(campaign, character, userId);                                      // ④ 40411
        requireCharacterActive(character, "放进战役");                                            // ⑤ 40902
        if (repository.existsByCampaignIdAndCharacterId(campaignId, character.getCharacterId())) { // ⑥ 40920
            throw new BizException(ErrorCode.CARD_ALREADY_IN_CAMPAIGN);
        }
        String status = initialStatus(campaign, character);                                      // ⑦ R6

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
        return toView(row);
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
        row.setUpdatedAt(LocalDateTime.now());
        return toView(row);
    }

    // ---------- 规则 ----------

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
    private void requireCallerMayPlace(CampaignEntity campaign, CharacterEntity character, String userId) {
        if (CharacterKinds.NPC.equals(character.getCharacterKind())) {
            if (!userId.equals(campaign.getShopId())) {
                throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND, "这个战役不是你的战役，不能往里放 NPC 卡");
            }
            return;
        }
        if (!campaignService.isActiveMember(campaign.getCampaignId(), userId)) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND, "你不在这个战役里，不能往里放卡");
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
        if (CharacterKinds.NPC.equals(character.getCharacterKind())) {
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

    private CampaignCharacterEntity requireRowOfCampaign(String campaignId, String campaignCharacterId) {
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

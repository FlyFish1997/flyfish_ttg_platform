package com.flyfish.prd.ability;

import com.flyfish.prd.character.CharacterCampaignLockService;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.characterability.CharacterAbilityDtos;
import com.flyfish.prd.characterability.CharacterAbilityService;
import com.flyfish.prd.characterability.SkillHoldStatuses;
import com.flyfish.prd.characterability.TalentHoldStatuses;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.skill.SkillDtos;
import com.flyfish.prd.skill.SkillService;
import com.flyfish.prd.skill.SkillStatuses;
import com.flyfish.prd.talent.TalentDtos;
import com.flyfish.prd.talent.TalentService;
import com.flyfish.prd.talent.TalentStatuses;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserService;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 我已拥有（原「我的待授予」清单，接口契约 §98.2 / §68.7 后两行、业务规则 §26 R6）。
 *
 * ## 这是什么
 *
 * 玩家在商城买到技能 / 天赋之后，能力**不会自动落到任何一张卡上**——它先是一张「凭据」
 * （`T_ABILITY_GRANT` 的一行）。玩家再自己选一张自己的卡把它授予上去（业务规则 §26 R6 原文）。
 *
 * 为什么要多这一步而不是直接落到卡上：买的时候玩家还没决定给哪张卡；而且**组闸的判定基准是卡主的组**
 * （§68.5），只有选定卡之后才谈得上合不合法。所以购买不判组闸、授予才判——凭据本身不带组。
 *
 * ## 一份凭据可授予多张卡（批次 106，契约 §98.2）
 *
 * 旧口径「一行凭据只能用一次」**已废止**（用户当轮拍板 q3 = A）：
 *
 * - `PENDING` = 还没授予过任何卡；`GRANTED` = **已至少授予过一张卡，仍可继续授予别的卡**；
 * - `granted_character_id` / `granted_at` 只记**最近一次**授予的卡与时间；
 * - 存量 `GRANTED` 行一律视为仍可继续授予，**不做数据迁移**（拍板 q4 = A）；
 * - `40954`（`ABILITY_GRANT_ALREADY_USED`）**枚举保留、批次 106 起不再抛出**，仅为历史兼容。
 *
 * 「同一张卡不能重复」不靠凭据的状态机，而靠**角色能力行**本身的口径：技能看 `EQUIPPED`、
 * 天赋看 `EFFECTIVE`，已经有 → `40934`（契约 §94.2）。所以解除授予之后可以重新授予同一张卡。
 *
 * ## 授予判序（顺序本身是判据，§98.2）
 *
 * ① 行存在且属于自己（`40430`，不暴露别人的凭据存不存在）
 * → ② 目标卡是自己名下（`40406` / `40302`，复用 {@code CharacterService#requireOwnedByAnyKind}）
 * → ③ **战役锁**（`40960`，批次 109 / 业务规则 §43 R2 / 契约 §91.9 / §101）：这张卡在未结束战役里
 *    `ACTIVE` 时，战役外不得调整技能 / 天赋；本端点没有战役上下文（商城页就是战役外的管理界面），
 *    所以直接判。判序与 §98.2 的升级 / 加点一致：卡归属之后、内容判定之前。
 * → ④ 定义仍启用（`40000`）→ ⑤ **组闸 `40308`**（判定用**卡主的组**）
 * → ⑥ 这张卡已拥有该能力（`40934`）→ ⑦ 复用它把行落到卡上
 * → ⑧ 本行置 `GRANTED` 并记**最近一次** `granted_character_id` / `granted_at`。
 *
 * 第 ⑥ 步**复用** {@code CharacterAbilityService#grantTalent} / `#grantSkill`，不自己写角色能力行：
 * 那张表的来源列（`MANUAL`）、初始状态（**契约 §94 起：授予即装配**——天赋 `EFFECTIVE`、
 * 技能 `EQUIPPED`，技能还**当场判职业技能槽**，超上限 `40933`）、唯一索引前置拦截全在那边，
 * 两处各写一份迟早会分叉。
 *
 * ⑥ 与 ⑦ 在**同一个事务**里：能力行落了、凭据却没置 `GRANTED` 的话，清单上会显出一条
 * 「一次都没授予过」的假状态（`grantedCards` 里已经有卡，与 `status` 自相矛盾）。
 */
@Service
public class AbilityGrantService {

    /** 状态码值，取字典 {@code ABILITY_GRANT_STATUS}（沿 {@link AbilityGrantStatuses}）。 */
    private static final String STATUS_PENDING = AbilityGrantStatuses.PENDING;
    private static final String STATUS_GRANTED = AbilityGrantStatuses.GRANTED;

    /** 一次发放的目标上限（接口契约 §100.2：`playerIds` 去重后 1~200 个）。 */
    private static final int MAX_GRANT_PLAYERS = 200;

    /** `skipped` 的唯一 `reason`（接口契约 §100.2 / 业务规则 §52 R4）。 */
    private static final String REASON_ALREADY_OWNED = "ALREADY_OWNED";

    /**
     * 「这个玩家名下、**现在仍拥有**该技能」的卡（一次批量读，不做 N+1）。
     *
     * 直接 join `T_CHARACTER` 而不是分两次查 `PLAYER` / `NPC` 两种卡的 id 再回查行表：
     * 本接口的 `owner` 是玩家账号，能力行只可能落在**他名下**的任意一张卡上，两种 kind 都要算；
     * 一次 join 同时给出「卡 id / 卡名 / 能力 id」，省掉一次 id 列表往返与一次名字回查。
     */
    private static final String GRANTED_SKILL_SQL =
            "select cs.character_id, c.character_name, cs.skill_id as ability_id"
                    + " from public.t_character_skill cs"
                    + " join public.t_character c on c.character_id = cs.character_id"
                    + " where c.user_id = ? and cs.status = ?";

    /** 同 {@link #GRANTED_SKILL_SQL}，天赋侧（「现在仍有」= `EFFECTIVE`）。 */
    private static final String GRANTED_TALENT_SQL =
            "select ct.character_id, c.character_name, ct.talent_id as ability_id"
                    + " from public.t_character_talent ct"
                    + " join public.t_character c on c.character_id = ct.character_id"
                    + " where c.user_id = ? and ct.status = ?";

    private final AbilityGrantRepository grantRepository;
    private final CharacterService characterService;
    private final CharacterAbilityService characterAbilityService;
    private final SkillService skillService;
    private final TalentService talentService;
    private final AbilityGroupGate groupGate;
    /** 发放的目标账号校验（存在 / 是玩家 / 组）需要读账号行。 */
    private final UserService userService;
    /** 调用者与目标玩家的组：只借它取 `group_id`，同组判定仍是 {@link AbilityGroupGate#sameGroup}。 */
    private final AbilityVisibility visibility;
    /** `grantedCards` 的批量读（只读两条 join），理由见 {@link #GRANTED_SKILL_SQL}。 */
    private final JdbcTemplate jdbc;
    /** 战役锁唯一判定实现（批次 109：授予到卡也是「战役外不得调整」的锁项之一，§43 R2 / §91.9）。 */
    private final CharacterCampaignLockService campaignLockService;
    /**
     * 授予成功后 `grantedCards` 要能看见**本事务刚落的角色能力行**：那几行在 JPA 持久化上下文里，
     * 而 `grantedCards` 的批量读走 {@link JdbcTemplate} 直接读表，看不到未 flush 的行
     * （与 {@code CharacterAbilityService#recomputeCaps} / {@code CampaignBuffService} 同一条理由）。
     */
    private final EntityManager entityManager;

    public AbilityGrantService(AbilityGrantRepository grantRepository,
                               CharacterService characterService,
                               CharacterAbilityService characterAbilityService,
                               SkillService skillService,
                               TalentService talentService,
                               AbilityGroupGate groupGate,
                               UserService userService,
                               AbilityVisibility visibility,
                               JdbcTemplate jdbc,
                               EntityManager entityManager,
                               CharacterCampaignLockService campaignLockService) {
        this.grantRepository = grantRepository;
        this.characterService = characterService;
        this.characterAbilityService = characterAbilityService;
        this.skillService = skillService;
        this.talentService = talentService;
        this.groupGate = groupGate;
        this.userService = userService;
        this.visibility = visibility;
        this.jdbc = jdbc;
        this.entityManager = entityManager;
        this.campaignLockService = campaignLockService;
    }

    // ---------- 我已拥有（§68.7 第三行，标题按 §98.2 改为「我已拥有」） ----------

    /**
     * 我的凭据清单：`status` 缺省返回全部，`PENDING` / `GRANTED` 按状态筛；其它值 → `40000`。
     *
     * 定义字段（名称 / 图标 / 等级 / 类型）批量摊平，不做 N+1；定义物理缺失时那几项出 `null`
     * 而不是 500（§68.7 明文：那是一条历史凭据，不该让整张表打不开）。
     *
     * `grantedCards`（§98.2 追加的第 13 项）同样**一次批量装配**：整个清单只多两条 join 查询，
     * 与本清单的行数、卡数都无关。
     */
    @Transactional(readOnly = true)
    public List<AbilityShopDtos.GrantView> listMine(String playerUserId, String status) {
        String filter = resolveStatusFilter(status);
        List<AbilityGrantEntity> rows = filter == null
                ? grantRepository.findByOwnerUserIdOrderByCreatedAtDescGrantIdAsc(playerUserId)
                : grantRepository.findByOwnerUserIdAndStatusOrderByCreatedAtDescGrantIdAsc(
                        playerUserId, filter);
        Map<String, DefinitionBrief> definitions = definitionsOf(rows);
        Map<String, List<AbilityShopDtos.GrantedCardView>> grantedCards = grantedCardsOf(playerUserId);
        return rows.stream()
                .map(row -> toView(row,
                        definitions.get(keyOf(row.getAbilityType(), row.getAbilityId())),
                        grantedCards.getOrDefault(
                                keyOf(row.getAbilityType(), row.getAbilityId()), List.of())))
                .toList();
    }

    // ---------- 授予到卡（§98.2 / §68.7 第四行） ----------

    /**
     * 把一条凭据授予到一张自己的卡上。判序见类注释；**不再因为行已 `GRANTED` 而拒绝**
     * （批次 106 起一份凭据可授予多张卡）。
     *
     * `grantTalent` / `grantSkill` 会在内部再判一次「定义启用」与「已拥有」——那是**幂等**的重判，
     * 不是第二份口径：本方法要先把组闸插在两者之间（§98.2 的顺序），所以必须先自己拿到定义。
     */
    @Transactional
    public AbilityShopDtos.GrantView grantToCard(String playerUserId,
                                                 String grantId,
                                                 AbilityShopDtos.GrantAbilityRequest request) {
        // ① 行存在且属于本人（40430：不暴露别人的凭据存不存在）
        AbilityGrantEntity row = grantRepository.findByGrantIdAndOwnerUserId(grantId, playerUserId)
                .orElseThrow(() -> new BizException(ErrorCode.ABILITY_GRANT_NOT_FOUND));

        // ② 目标卡是自己名下（40406 / 40302）——卡的归属先于组闸与「已拥有」判
        String characterId = request == null ? null : request.characterId();
        if (characterId == null || characterId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "characterId 必填");
        }
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, playerUserId);

        // ③ 战役锁（批次 109 / 业务规则 §43 R2 / 契约 §91.9 + §101）：玩家本人的卡在未结束战役里 ACTIVE 时，
        //    战役外不得调整技能 / 天赋。本端点没有战役上下文（商城页是战役外的管理界面），按「不带上下文」判；
        //    店家 / 管理员仍走同一实现的豁免（本端点只有 PLAYER 角色，豁免不会在这里命中，但口径不另写一份）。
        campaignLockService.assertAdjustable(characterId, null);

        // ④ 定义仍启用（40422 / 40423 / 40000）——停用的定义不能再授予
        DefinitionBrief definition = requireEnabledDefinition(row.getAbilityType(), row.getAbilityId());

        // ⑤ 组闸：判定基准是**卡主的组**（§68.5），不是操作者的组
        groupGate.assertGrantable(definition.creatorId(), character.getUserId());

        // ⑥ + ⑦ 这张卡已拥有 → 40934 / 落角色能力行（复用角色能力模块，不自己写那张表）。
        // **同一张卡**由角色能力行的状态判定（技能 EQUIPPED / 天赋 EFFECTIVE），与凭据状态无关——
        // 所以同一份凭据可以继续授予**别的**卡。
        LocalDateTime now = LocalDateTime.now();
        if (AbilityTypes.SKILL.equals(row.getAbilityType())) {
            characterAbilityService.grantSkill(characterId, playerUserId,
                    new CharacterAbilityDtos.GrantSkillRequest(row.getAbilityId()));
        } else {
            characterAbilityService.grantTalent(characterId, playerUserId,
                    new CharacterAbilityDtos.GrantTalentRequest(row.getAbilityId()));
        }

        // ⑧ 凭据置 GRANTED + 记**最近一次**是哪张卡、什么时候（§98.2：不是「唯一一次」）
        row.setStatus(STATUS_GRANTED);
        row.setGrantedCharacterId(characterId);
        row.setGrantedAt(now);
        row.setUpdatedAt(now);
        row = grantRepository.save(row);

        // 回执要带上「已经授予到哪些卡」：刚落的角色能力行还在持久化上下文里，先 flush 再批量读
        entityManager.flush();
        String key = keyOf(row.getAbilityType(), row.getAbilityId());
        return toView(row, definitionsOf(List.of(row)).get(key),
                grantedCardsOf(playerUserId).getOrDefault(key, List.of()));
    }

    // ---------- 发放给玩家（接口契约 §100.2 / §100.3、业务规则 §52 R1~R4） ----------

    /**
     * 店家 / 管理员把一件技能或天赋**发到玩家的「我已拥有」清单**：只为每个目标建一条
     * `PENDING` 凭据（`trade_id` 空），**不落角色卡**（§100.1 q1 = A、业务规则 §52 R1）。
     *
     * 判序严格照 §100.3（顺序本身是判据）：
     *
     * ① 定义在调用者**可见范围**内：走 {@code skillService#detail} / {@code talentService#detail}
     *    （不可见与不存在同一个码 `40423` / `40422`，§68.4 同一口径）→
     * ② 定义**启用**（SkillStatuses / TalentStatuses，否则 `40000`「技能 / 天赋未启用，不能授予」）→
     * ③ `playerIds` 去重后 1~200（否则 `40000`）→
     * ④ 逐个目标：账号存在（`40400`）且 `user_type = PLAYER`（否则 `40000`「目标账号必须是玩家」）→
     * ⑤ **店家**：目标玩家的组 = 调用者组（两侧 NULL 视为同组，只一侧 NULL 是不同组）否则 `40308`；
     *    **管理员**跳过 ⑤ 与 ⑥（「管理员可以授予所有玩家」，业务规则 §52 R2）→
     * ⑥ **店家**：组闸 {@link AbilityGroupGate#assertGrantable} 逐目标判，判定基准是**目标玩家的组**；
     *    唯一实现仍在该类，本方法不复制同组比较（业务规则 §52 R3）→
     * ⑦ 目标已有该能力的凭据（`PENDING` / `GRANTED` 任意状态）→ **跳过**（`ALREADY_OWNED`）→
     * ⑧ 其余目标在**同一事务**内各建一行 `PENDING` 凭据（`trade_id` 空、`granted_*` 空）。
     *
     * ④ / ⑤ / ⑥ 任一目标不合法 → **整批拒绝**（一行都不落）；⑦ 只是跳过，不回滚整批（§100.3）。
     * 发放**不扣货币、不写交易、不写操作日志**（业务规则 §52 R1 / R5、接口契约 §100.8）。
     *
     * @param callerId    调用者账号（控制器已用 `Roles.SHOP_OR_ADMIN` 保证是店家或管理员）
     * @param isAdmin     是否管理员（true 时跳过组相关的 ⑤⑥ 两步）
     * @param abilityType {@link AbilityTypes#SKILL} 或 {@link AbilityTypes#TALENT}
     * @param abilityId   技能 / 天赋定义 id
     * @param playerIds   目标玩家账号 id（去重后保留首次出现的位置）
     */
    @Transactional
    public AbilityShopDtos.GrantToPlayersView grantToPlayers(String callerId, boolean isAdmin,
                                                             String abilityType, String abilityId,
                                                             List<String> playerIds) {
        // ① + ②：定义必须「对调用者可见」且「启用」——可见性走对外读口，与列表页同一口径
        DefinitionBrief definition = requireVisibleEnabledDefinition(callerId, isAdmin, abilityType, abilityId);

        // ③ 请求形状：去重后 1~200 个（§100.2）
        List<String> targets = distinctPlayerIds(playerIds);

        // ④ → ⑤ → ⑥ 逐个目标判（顺序本身是判据，§100.3）：账号存在 → 是玩家 → 店家同组 → 组闸。
        // 管理员跳过 ⑤⑥ 两步（「管理员可以授予所有玩家」，业务规则 §52 R2）。
        String callerGroup = isAdmin ? null : visibility.groupIdOf(callerId);
        List<TargetPlayer> players = new ArrayList<>(targets.size());
        for (String playerId : targets) {
            // ④ 账号存在（40400）→ 必须是玩家（40000）
            UserEntity user = userService.findByIdOrNull(playerId);
            if (user == null) {
                throw new BizException(ErrorCode.NOT_FOUND, "账号不存在");
            }
            if (!Roles.PLAYER.equals(user.getUserType())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "目标账号必须是玩家");
            }
            if (!isAdmin) {
                // ⑤ 店家：目标玩家必须与调用者同组（业务规则 §52 R2）——同组判定复用组闸的
                // 同一条口径：两侧 NULL 视为同组，只一侧 NULL 是不同组（NULL 不是通配符）
                if (!AbilityGroupGate.sameGroup(callerGroup, user.getGroupId())) {
                    throw new BizException(ErrorCode.ABILITY_GROUP_MISMATCH);
                }
                // ⑥ 组闸：判定基准是**目标玩家的组**，唯一实现是 AbilityGroupGate（不复制同组比较）
                groupGate.assertGrantable(definition.creatorId(), playerId);
            }
            players.add(new TargetPlayer(user.getUserId(), playerNameOf(user)));
        }

        // ⑦ 一次批量查「已有这件能力的凭据」（任意状态），命中的玩家进 skipped 而不是失败
        Set<String> owned = new HashSet<>();
        for (AbilityGrantEntity row : grantRepository.findByOwnerUserIdInAndAbilityTypeAndAbilityId(
                players.stream().map(TargetPlayer::playerId).toList(), abilityType, abilityId)) {
            owned.add(row.getOwnerUserId());
        }

        // ⑧ 未拥有者各建一行 PENDING 凭据（trade_id 空 = 非购买来源），同一事务
        LocalDateTime now = LocalDateTime.now();
        List<AbilityShopDtos.GrantedPlayerView> granted = new ArrayList<>(players.size());
        List<AbilityShopDtos.SkippedPlayerView> skipped = new ArrayList<>();
        for (TargetPlayer player : players) {
            if (owned.contains(player.playerId())) {
                skipped.add(new AbilityShopDtos.SkippedPlayerView(
                        player.playerId(), player.playerName(), REASON_ALREADY_OWNED));
                continue;
            }
            String grantId = UserService.newId();
            grantRepository.save(AbilityGrantEntity.create(
                    grantId, player.playerId(), abilityType, abilityId, null, now));
            granted.add(new AbilityShopDtos.GrantedPlayerView(
                    grantId, player.playerId(), player.playerName()));
        }
        return new AbilityShopDtos.GrantToPlayersView(abilityType, abilityId,
                granted.size(), skipped.size(), List.copyOf(granted), List.copyOf(skipped));
    }

    /**
     * ① + ②：取**对调用者可见且仍启用**的定义。
     *
     * 可见性刻意走 {@code detail(id, callerId, admin)} 这个对外读口（§68.4：范围外与不存在同码），
     * 而不是 {@link #requireEnabledDefinition} 用的内部 `viewsByIds`——发放的可发范围就是
     * 「页面可见范围」（§100.1 q3 = A、业务规则 §52 R3），必须与定义列表同一口径。
     */
    private DefinitionBrief requireVisibleEnabledDefinition(String callerId, boolean isAdmin,
                                                            String abilityType, String abilityId) {
        if (AbilityTypes.SKILL.equals(abilityType)) {
            SkillDtos.SkillView skill = skillService.detail(abilityId, callerId, isAdmin);
            assertEnabled(AbilityTypes.SKILL, skill.status());
            return new DefinitionBrief(skill.skillName(), skill.iconUrl(), skill.skillLevel(),
                    skill.skillType(), skill.creatorId(), skill.status());
        }
        if (AbilityTypes.TALENT.equals(abilityType)) {
            TalentDtos.TalentView talent = talentService.detail(abilityId, callerId, isAdmin);
            assertEnabled(AbilityTypes.TALENT, talent.status());
            return new DefinitionBrief(talent.talentName(), talent.iconUrl(), talent.talentLevel(),
                    talent.talentType(), talent.creatorId(), talent.status());
        }
        // 两个控制器只会传上面两个码值；这里只是防内部误用（复用既有错误码，不新增枚举）
        throw new BizException(ErrorCode.PARAM_INVALID, "abilityType 只能是 SKILL 或 TALENT");
    }

    /**
     * ③ `playerIds` 的形状（§100.2 / §100.3 第 ③ 步）：**先去重、保留首次出现的位置**，
     * 再要求 1~200 个。数组缺失 / 空 / 元素为空 / 去重后超过 200 → `40000`。
     */
    private static List<String> distinctPlayerIds(List<String> playerIds) {
        if (playerIds == null || playerIds.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "playerIds 必填，去重后需为 1~" + MAX_GRANT_PLAYERS + " 个");
        }
        Set<String> distinct = new LinkedHashSet<>();
        for (String playerId : playerIds) {
            if (playerId == null || playerId.isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "playerIds 不能含空值");
            }
            distinct.add(playerId);
        }
        if (distinct.size() > MAX_GRANT_PLAYERS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "playerIds 去重后不能超过 " + MAX_GRANT_PLAYERS + " 个");
        }
        return List.copyOf(distinct);
    }

    /** 回执里的 `playerName`：**昵称非空白用昵称，否则登录名**（§100.2）。 */
    private static String playerNameOf(UserEntity user) {
        String nickname = user.getNickname();
        return nickname == null || nickname.isBlank() ? user.getLoginName() : nickname;
    }

    /** 一名已通过 ④⑤⑥ 的目标玩家：账号 id + 回执要用的显示名。 */
    private record TargetPlayer(String playerId, String playerName) {
    }

    // ---------- grantedCards 批量装配（§98.2） ----------

    /**
     * 该玩家**每份能力已经授予到哪些卡**：一次批量读，按 `abilityType|abilityId` 归组。
     *
     * 口径（§98.2 明文）：
     *
     * 1. 只列**本人名下**的卡（join `T_CHARACTER.user_id`，玩家卡与 NPC 卡都算）；
     * 2. 只列**现在仍拥有**这条能力行的卡——技能看 `EQUIPPED`、天赋看 `EFFECTIVE`。
     *    「现在仍有」是刻意的：解除授予之后这张卡就不再算「已授予到」，可以重新授予（§94.2）；
     * 3. 每张卡按 `characterId` **升序**（{@link TreeMap} 的自然序），两条 SQL 各按能力类型合并。
     *
     * 「已经授予到哪些卡」是**按能力现算**的，不是按凭据记的——契约 §98.5 明确「不做一条凭据授予历史的
     * 独立表」（零 schema 改动），能力行本来就按 `(character_id, ability_id)` 唯一。直接后果：
     * 同一个玩家**买了两份同一件能力**时，两条凭据的 `grantedCards` 会显示同一批卡。
     * 这是口径的必然结果，不是缺陷——对本视图要回答的问题（「这件能力现在在哪些卡上」）它是准确的。
     */
    private Map<String, List<AbilityShopDtos.GrantedCardView>> grantedCardsOf(String ownerUserId) {
        Map<String, Map<String, String>> grouped = new LinkedHashMap<>();
        collectGrantedCards(grouped, AbilityTypes.SKILL, GRANTED_SKILL_SQL,
                SkillHoldStatuses.EQUIPPED, ownerUserId);
        collectGrantedCards(grouped, AbilityTypes.TALENT, GRANTED_TALENT_SQL,
                TalentHoldStatuses.EFFECTIVE, ownerUserId);

        Map<String, List<AbilityShopDtos.GrantedCardView>> views = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, String>> entry : grouped.entrySet()) {
            List<AbilityShopDtos.GrantedCardView> cards = new ArrayList<>(entry.getValue().size());
            for (Map.Entry<String, String> card : entry.getValue().entrySet()) {
                cards.add(new AbilityShopDtos.GrantedCardView(card.getKey(), card.getValue()));
            }
            views.put(entry.getKey(), List.copyOf(cards));
        }
        return views;
    }

    /** 跑一条 `grantedCards` 查询并并进 `grouped`（值是有序的 `characterId → characterName`）。 */
    private void collectGrantedCards(Map<String, Map<String, String>> grouped, String abilityType,
                                     String sql, String activeStatus, String ownerUserId) {
        // 用 RowMapper 而不是 `queryForList` 取 `Map`：列名按 JDBC 的标签口径读（大小写不敏感），
        // 不必依赖底库把未加引号的别名折成什么形态。
        for (GrantedCardRow row : jdbc.query(sql,
                (rs, rowNum) -> new GrantedCardRow(
                        rs.getString("character_id"),
                        rs.getString("character_name"),
                        rs.getString("ability_id")),
                ownerUserId, activeStatus)) {
            if (row.abilityId() == null || row.characterId() == null) {
                continue;
            }
            grouped.computeIfAbsent(keyOf(abilityType, row.abilityId()), key -> new TreeMap<>())
                    .put(row.characterId(), row.characterName());
        }
    }

    /** 一条「某卡拥有某能力」的批量读结果：卡 id / 卡名 / 能力 id。 */
    private record GrantedCardRow(String characterId, String characterName, String abilityId) {
    }

    // ---------- 定义批量读取 ----------

    /**
     * 一批待授予行所引用的定义（技能 / 天赋各一次批量读）。
     *
     * 走 `viewsByIds` 这个内部入口（**不过滤状态与可见范围**）：清单要能回显历史凭据，
     * 哪怕那条定义已经停用或已不在调用者可见范围内——那行本来就属于这个玩家
     * （与 §68.12「内部入口不过滤」同一条）。
     */
    private Map<String, DefinitionBrief> definitionsOf(List<AbilityGrantEntity> rows) {
        Set<String> skillIds = new LinkedHashSet<>();
        Set<String> talentIds = new LinkedHashSet<>();
        for (AbilityGrantEntity row : rows) {
            collectId(row.getAbilityType(), row.getAbilityId(), skillIds, talentIds);
        }
        return briefsOf(skillIds, talentIds);
    }

    private void collectId(String abilityType, String abilityId,
                           Set<String> skillIds, Set<String> talentIds) {
        if (abilityId == null || abilityId.isBlank()) {
            return;
        }
        if (AbilityTypes.SKILL.equals(abilityType)) {
            skillIds.add(abilityId);
        } else if (AbilityTypes.TALENT.equals(abilityType)) {
            talentIds.add(abilityId);
        }
    }

    private Map<String, DefinitionBrief> briefsOf(Set<String> skillIds, Set<String> talentIds) {
        Map<String, DefinitionBrief> briefs = new LinkedHashMap<>();
        for (Map.Entry<String, SkillDtos.SkillView> entry : skillService.viewsByIds(skillIds).entrySet()) {
            SkillDtos.SkillView view = entry.getValue();
            briefs.put(keyOf(AbilityTypes.SKILL, entry.getKey()), new DefinitionBrief(
                    view.skillName(), view.iconUrl(), view.skillLevel(), view.skillType(),
                    view.creatorId(), view.status()));
        }
        for (Map.Entry<String, TalentDtos.TalentView> entry
                : talentService.viewsByIds(talentIds).entrySet()) {
            TalentDtos.TalentView view = entry.getValue();
            briefs.put(keyOf(AbilityTypes.TALENT, entry.getKey()), new DefinitionBrief(
                    view.talentName(), view.iconUrl(), view.talentLevel(), view.talentType(),
                    view.creatorId(), view.status()));
        }
        return briefs;
    }

    /** ③ 取**仍启用**的定义：不存在 → `40422` / `40423`；停用 → `40000`。 */
    private DefinitionBrief requireEnabledDefinition(String abilityType, String abilityId) {
        Set<String> skillIds = new LinkedHashSet<>();
        Set<String> talentIds = new LinkedHashSet<>();
        collectId(abilityType, abilityId, skillIds, talentIds);
        DefinitionBrief definition = briefsOf(skillIds, talentIds).get(keyOf(abilityType, abilityId));
        if (definition == null) {
            throw new BizException(AbilityTypes.SKILL.equals(abilityType)
                    ? ErrorCode.SKILL_NOT_FOUND : ErrorCode.TALENT_NOT_FOUND);
        }
        assertEnabled(abilityType, definition.status());
        return definition;
    }

    /**
     * ② 定义启用判定（§100.3 第 ② 步）：停用 → `40000`，文案按契约原文。
     *
     * 两处调用（发放给玩家、凭据授予到卡）共用这一份，避免「技能 / 天赋」文案与码值分叉。
     */
    private static void assertEnabled(String abilityType, String status) {
        boolean enabled = AbilityTypes.SKILL.equals(abilityType)
                ? SkillStatuses.ENABLED.equals(status)
                : TalentStatuses.ENABLED.equals(status);
        if (!enabled) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    (AbilityTypes.SKILL.equals(abilityType) ? "技能" : "天赋") + "未启用，不能授予");
        }
    }

    // ---------- 视图 ----------

    private static AbilityShopDtos.GrantView toView(AbilityGrantEntity row, DefinitionBrief definition,
                                                    List<AbilityShopDtos.GrantedCardView> grantedCards) {
        return new AbilityShopDtos.GrantView(
                row.getGrantId(), row.getAbilityType(), row.getAbilityId(),
                definition == null ? null : definition.name(),
                definition == null ? null : definition.iconUrl(),
                definition == null ? null : definition.level(),
                definition == null ? null : definition.typeCode(),
                row.getStatus(), row.getGrantedCharacterId(), row.getGrantedAt(),
                row.getTradeId(), row.getCreatedAt(), grantedCards);
    }

    /** `?status=` 的过滤口径：缺省 = 全部；只接受两个码值，其它 → `40000`。 */
    private static String resolveStatusFilter(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String requested = status.trim();
        if (!STATUS_PENDING.equals(requested) && !STATUS_GRANTED.equals(requested)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "status 只接受 " + STATUS_PENDING + " 或 " + STATUS_GRANTED);
        }
        return requested;
    }

    /** 定义在清单里摊平后的字段子集（比商城少 `iconIsDefault`：清单不提供"恢复默认"操作）。 */
    private record DefinitionBrief(
            String name,
            String iconUrl,
            Integer level,
            String typeCode,
            String creatorId,
            String status) {
    }

    private static String keyOf(String abilityType, String abilityId) {
        return abilityType + "|" + abilityId;
    }
}

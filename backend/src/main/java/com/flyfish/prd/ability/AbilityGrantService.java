package com.flyfish.prd.ability;

import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.characterability.CharacterAbilityDtos;
import com.flyfish.prd.characterability.CharacterAbilityService;
import com.flyfish.prd.characterability.SkillHoldStatuses;
import com.flyfish.prd.characterability.TalentHoldStatuses;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.skill.SkillDtos;
import com.flyfish.prd.skill.SkillService;
import com.flyfish.prd.skill.SkillStatuses;
import com.flyfish.prd.talent.TalentDtos;
import com.flyfish.prd.talent.TalentService;
import com.flyfish.prd.talent.TalentStatuses;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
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
 * → ③ 定义仍启用（`40000`）→ ④ **组闸 `40308`**（判定用**卡主的组**）
 * → ⑤ 这张卡已拥有该能力（`40934`）→ ⑥ 复用它把行落到卡上
 * → ⑦ 本行置 `GRANTED` 并记**最近一次** `granted_character_id` / `granted_at`。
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
    /** `grantedCards` 的批量读（只读两条 join），理由见 {@link #GRANTED_SKILL_SQL}。 */
    private final JdbcTemplate jdbc;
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
                               JdbcTemplate jdbc,
                               EntityManager entityManager) {
        this.grantRepository = grantRepository;
        this.characterService = characterService;
        this.characterAbilityService = characterAbilityService;
        this.skillService = skillService;
        this.talentService = talentService;
        this.groupGate = groupGate;
        this.jdbc = jdbc;
        this.entityManager = entityManager;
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

        // ③ 定义仍启用（40422 / 40423 / 40000）——停用的定义不能再授予
        DefinitionBrief definition = requireEnabledDefinition(row.getAbilityType(), row.getAbilityId());

        // ④ 组闸：判定基准是**卡主的组**（§68.5），不是操作者的组
        groupGate.assertGrantable(definition.creatorId(), character.getUserId());

        // ⑤ + ⑥ 这张卡已拥有 → 40934 / 落角色能力行（复用角色能力模块，不自己写那张表）。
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

        // ⑦ 凭据置 GRANTED + 记**最近一次**是哪张卡、什么时候（§98.2：不是「唯一一次」）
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
        boolean enabled = AbilityTypes.SKILL.equals(abilityType)
                ? SkillStatuses.ENABLED.equals(definition.status())
                : TalentStatuses.ENABLED.equals(definition.status());
        if (!enabled) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    (AbilityTypes.SKILL.equals(abilityType) ? "技能" : "天赋") + "未启用，不能授予");
        }
        return definition;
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

package com.flyfish.prd.ability;

import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.characterability.CharacterAbilityDtos;
import com.flyfish.prd.characterability.CharacterAbilityService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.skill.SkillDtos;
import com.flyfish.prd.skill.SkillService;
import com.flyfish.prd.skill.SkillStatuses;
import com.flyfish.prd.talent.TalentDtos;
import com.flyfish.prd.talent.TalentService;
import com.flyfish.prd.talent.TalentStatuses;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 我的待授予清单（接口契约 §68.7 后两行 / 业务规则 §26 R6）。
 *
 * ## 这是什么
 *
 * 玩家在商城买到技能 / 天赋之后，能力**不会自动落到任何一张卡上**——它先是一张「待授予凭据」
 * （`PENDING`）。玩家再自己选一张自己的卡把它授予上去（业务规则 §26 R6 原文）。
 *
 * 为什么要多这一步而不是直接落到卡上：买的时候玩家还没决定给哪张卡；而且**组闸的判定基准是卡主的组**
 * （§68.5），只有选定卡之后才谈得上合不合法。所以购买不判组闸、授予才判——凭据本身不带组。
 *
 * ## 授予判序（顺序本身是判据，§68.7）
 *
 * ① 行存在且属于自己（`40430`）→ ② 行 `status = PENDING`（否则 `40954`）
 * → ③ 目标卡是自己名下（`40406` / `40302`，复用 {@code CharacterService#requireOwnedByAnyKind}）
 * → ④ 定义仍启用（`40000`）→ ⑤ **组闸 `40308`**（判定用**卡主的组**）
 * → ⑥ 已拥有该能力（`40934`）→ ⑦ 复用它把行落到卡上 → ⑧ 本行置 `GRANTED`。
 *
 * 第 ⑦ 步**复用** {@code CharacterAbilityService#grantTalent} / `#grantSkill`，不自己写角色能力行：
 * 那张表的来源列（`MANUAL`）、初始状态（**契约 §94 起：授予即装配**——天赋 `EFFECTIVE`、技能 `EQUIPPED`，
 * 技能还**当场判职业技能槽**，超上限 `40933`）、唯一索引前置拦截全在那边，两处各写一份迟早会分叉。
 *
 * ⑧ 与 ⑦ 在**同一个事务**里：能力行落了、凭据还是 `PENDING` 的话，同一条凭据能被授予两次
 * （第二次会被 ⑥ 的 `40934` 挡住，但那说明数据已经不一致了）。
 */
@Service
public class AbilityGrantService {

    /** 状态码值，取字典 {@code ABILITY_GRANT_STATUS}（沿 {@link AbilityGrantStatuses}）。 */
    private static final String STATUS_PENDING = AbilityGrantStatuses.PENDING;
    private static final String STATUS_GRANTED = AbilityGrantStatuses.GRANTED;

    private final AbilityGrantRepository grantRepository;
    private final CharacterService characterService;
    private final CharacterAbilityService characterAbilityService;
    private final SkillService skillService;
    private final TalentService talentService;
    private final AbilityGroupGate groupGate;

    public AbilityGrantService(AbilityGrantRepository grantRepository,
                               CharacterService characterService,
                               CharacterAbilityService characterAbilityService,
                               SkillService skillService,
                               TalentService talentService,
                               AbilityGroupGate groupGate) {
        this.grantRepository = grantRepository;
        this.characterService = characterService;
        this.characterAbilityService = characterAbilityService;
        this.skillService = skillService;
        this.talentService = talentService;
        this.groupGate = groupGate;
    }

    // ---------- 我的清单（§68.7 第三行） ----------

    /**
     * 我的待授予清单：`status` 缺省返回全部，`PENDING` / `GRANTED` 按状态筛；其它值 → `40000`。
     *
     * 定义字段（名称 / 图标 / 等级 / 类型）批量摊平，不做 N+1；定义物理缺失时那几项出 `null`
     * 而不是 500（§68.7 明文：那是一条历史凭据，不该让整张表打不开）。
     */
    @Transactional(readOnly = true)
    public List<AbilityShopDtos.GrantView> listMine(String playerUserId, String status) {
        String filter = resolveStatusFilter(status);
        List<AbilityGrantEntity> rows = filter == null
                ? grantRepository.findByOwnerUserIdOrderByCreatedAtDescGrantIdAsc(playerUserId)
                : grantRepository.findByOwnerUserIdAndStatusOrderByCreatedAtDescGrantIdAsc(
                        playerUserId, filter);
        Map<String, DefinitionBrief> definitions = definitionsOf(rows);
        return rows.stream()
                .map(row -> toView(row, definitions.get(keyOf(row.getAbilityType(), row.getAbilityId()))))
                .toList();
    }

    // ---------- 授予到卡（§68.7 第四行） ----------

    /**
     * 把一条待授予凭据授予到一张自己的卡上。判序见类注释。
     *
     * `grantTalent` / `grantSkill` 会在内部再判一次「定义启用」与「已拥有」——那是**幂等**的重判，
     * 不是第二份口径：本方法要先把组闸插在两者之间（§68.7 的顺序），所以必须先自己拿到定义。
     */
    @Transactional
    public AbilityShopDtos.GrantView grantToCard(String playerUserId,
                                                 String grantId,
                                                 AbilityShopDtos.GrantAbilityRequest request) {
        // ① 行存在且属于本人（40430：不暴露别人的凭据存不存在）
        AbilityGrantEntity row = grantRepository.findByGrantIdAndOwnerUserId(grantId, playerUserId)
                .orElseThrow(() -> new BizException(ErrorCode.ABILITY_GRANT_NOT_FOUND));

        // ② 行必须是 PENDING（已经用掉 → 40954）
        if (!STATUS_PENDING.equals(row.getStatus())) {
            throw new BizException(ErrorCode.ABILITY_GRANT_ALREADY_USED);
        }

        // ③ 目标卡是自己名下（40406 / 40302）
        String characterId = request == null ? null : request.characterId();
        if (characterId == null || characterId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "characterId 必填");
        }
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, playerUserId);

        // ④ 定义仍启用（40422 / 40423 / 40000）——停用的定义不能再授予
        DefinitionBrief definition = requireEnabledDefinition(row.getAbilityType(), row.getAbilityId());

        // ⑤ 组闸：判定基准是**卡主的组**（§68.5），不是操作者的组
        groupGate.assertGrantable(definition.creatorId(), character.getUserId());

        // ⑥ + ⑦ 已拥有 → 40934 / 落角色能力行（复用角色能力模块，不自己写那张表）
        LocalDateTime now = LocalDateTime.now();
        if (AbilityTypes.SKILL.equals(row.getAbilityType())) {
            characterAbilityService.grantSkill(characterId, playerUserId,
                    new CharacterAbilityDtos.GrantSkillRequest(row.getAbilityId()));
        } else {
            characterAbilityService.grantTalent(characterId, playerUserId,
                    new CharacterAbilityDtos.GrantTalentRequest(row.getAbilityId()));
        }

        // ⑧ 凭据置 GRANTED + 落到哪张卡 + 时间
        row.setStatus(STATUS_GRANTED);
        row.setGrantedCharacterId(characterId);
        row.setGrantedAt(now);
        row.setUpdatedAt(now);
        row = grantRepository.save(row);

        return toView(row, definitionsOf(List.of(row))
                .get(keyOf(row.getAbilityType(), row.getAbilityId())));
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
        for (Map.Entry<String, TalentDtos.TalentView> entry : talentService.viewsByIds(talentIds).entrySet()) {
            TalentDtos.TalentView view = entry.getValue();
            briefs.put(keyOf(AbilityTypes.TALENT, entry.getKey()), new DefinitionBrief(
                    view.talentName(), view.iconUrl(), view.talentLevel(), view.talentType(),
                    view.creatorId(), view.status()));
        }
        return briefs;
    }

    /** ④ 取**仍启用**的定义：不存在 → `40422` / `40423`；停用 → `40000`。 */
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

    private static AbilityShopDtos.GrantView toView(AbilityGrantEntity row, DefinitionBrief definition) {
        return new AbilityShopDtos.GrantView(
                row.getGrantId(), row.getAbilityType(), row.getAbilityId(),
                definition == null ? null : definition.name(),
                definition == null ? null : definition.iconUrl(),
                definition == null ? null : definition.level(),
                definition == null ? null : definition.typeCode(),
                row.getStatus(), row.getGrantedCharacterId(), row.getGrantedAt(),
                row.getTradeId(), row.getCreatedAt());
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

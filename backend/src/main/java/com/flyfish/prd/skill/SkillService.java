package com.flyfish.prd.skill;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.dict.DictDtos;
import com.flyfish.prd.dict.DictService;
import com.flyfish.prd.item.AttrOwnerTypes;
import com.flyfish.prd.item.CharAttrs;
import com.flyfish.prd.user.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 技能定义（`T_SKILL`，契约 §36）。**全局库**：管理员维护，登录用户可读。
 *
 * 与 {@link com.flyfish.prd.talent.TalentService} 是**并行的一对**（§36.3 的 6 个端点同形）：
 * 字段约束、等级上限、列表口径、启停幂等全部一样，只有表、字段名、错误码（`40423`）
 * 与两个消耗字段不同。刻意各写一份而不抽公共基类：技能多出消耗规则、将来还会分叉
 * （施放扣点是 D44-b 之后的事），现在抽出来的「共性」很快会变成要加开关的抽象
 * （与 {@code RaceService} / {@code ProfessionService} 同一条理由）。
 *
 * ## 字段约束（契约 §36.4，顺序本身是判据）
 *
 * 1. `skillName` 必填、≤ 200；
 * 2. `skillDesc` 可选、≤ 2000；
 * 3. `effectDesc` 可选、≤ 2000；
 * 4. `costDesc` 可选、≤ 500；
 * 5. `skillType` 必填，且必须是字典 {@code SKILL_TYPE} 的**启用**码值；
 * 6. `skillLevel` 必填、≥ 1，上限取该类型字典项的 `num_value`（为空 = 不限，校验第 51 条）；
 * 7. `effects`：`attrCode` 取字典 {@code CHAR_ATTR}、`numValue` 必填、同一 `attrCode` 不许重复；
 * 8. 消耗两字段联动：`costPointType` 空 → `costAmount` 必须为 0（或空）；
 *    非空 → 必须是字典 {@code POINT_TYPE} 启用码值且 `costAmount` 1~999；
 * 9. 批次 32（D53，契约 §39.2 / 校验第 58 条）：`buffDurationRounds` 0~99（缺省按 0 读；
 *    0 = 不产生增益）。只影响战斗内施放，战斗外施放不读它（§39.5 第 6 条）；
 * 10. 批次 47（契约 §52.2 / 应用层校验第 68 条）：`firstStrike` **可选、缺省 0**，只收 0 / 1，
 *    非 0 / 1 → `40000`；
 * 11. 批次 55（契约 §59 / 应用层校验第 70 条）：`useRange` **可选、缺省 / 空 = 1**，范围 1~99，
 *    越界 → `40000`。只服务技能行动的距离判定（对自身施放恒合法）；
 * 12. 批次 67（契约 §2 第 4 条）：`iconUrl` **可选、≤ 500**，超长 → `40000`。
 *    **不做**"必填校验"：「必须上传图标或使用默认图标」由前端控件保证（契约 §2 第 5 条），
 *    后端把空白当成"用默认图标"——在这里强制非空会把默认图标这条兜底路直接堵死。
 *    也**不做** URL 形态校验：它和三类封面的 `coverUrl` 是同一个自由文本字段，
 *    本批新增的只有"默认图怎么解析"。
 *
 * ## `effects` 写 `T_ATTR_VALUE`（`owner_type = SKILL`）
 *
 * 照 {@code ItemService#replaceEffects} 的做法用 {@link JdbcTemplate} **先删后插**，
 * 避开 `(owner_type, owner_id, attr_code)` 唯一索引在 JPA flush 顺序下的冲突。
 */
@Service
public class SkillService {

    /** 文本上限：契约 §36.4。 */
    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_TEXT_LENGTH = 2000;
    private static final int MAX_COST_DESC_LENGTH = 500;

    /** 技能图标地址上限（批次 67，契约 §2 第 4 条：`iconUrl` ≤ 500，与列宽同源）。 */
    private static final int MAX_ICON_URL_LENGTH = 500;

    /** 消耗点数上限：契约 §36.2 / §36.4。 */
    private static final int MIN_COST_AMOUNT = 1;
    private static final int MAX_COST_AMOUNT = 999;

    /** 增益持续回合上限（批次 32，契约 §39.2：`buff_duration_rounds` 0~99）。 */
    private static final int MAX_BUFF_DURATION_ROUNDS = 99;

    /** 技能释放距离（批次 55，契约 §59：`use_range` 1~99，空 = 1）。 */
    private static final int MIN_USE_RANGE = 1;
    private static final int MAX_USE_RANGE = 99;
    private static final int DEFAULT_USE_RANGE = 1;

    /** 技能类型的字典编码：类型项 `num_value` 就是该类型允许的最高等级（§36.2）。 */
    private static final String DICT_TYPE_SKILL_TYPE = "SKILL_TYPE";

    /** 消耗点数类型的字典编码：`costPointType` 非空时必须取它的启用码值（§36.2）。 */
    private static final String DICT_TYPE_POINT_TYPE = "POINT_TYPE";

    private final SkillRepository skillRepository;
    private final DictService dictService;
    private final JdbcTemplate jdbc;

    public SkillService(SkillRepository skillRepository, DictService dictService,
                        JdbcTemplate jdbc) {
        this.skillRepository = skillRepository;
        this.dictService = dictService;
        this.jdbc = jdbc;
    }

    // ---------- 读 ----------

    /**
     * 列表：**默认只出启用项**；管理员可显式查停用项（契约 §36.3）。
     * 非管理员传 `status=DISABLED` → `40300`；每条都带 `effects`（批量读，不做 N+1）。
     */
    @Transactional(readOnly = true)
    public List<SkillDtos.SkillView> list(String status, boolean admin) {
        String statusFilter = resolveListStatus(status, admin);
        List<SkillEntity> skills = skillRepository
                .findByStatusOrderByCreatedAtDescSkillIdAsc(statusFilter);
        Map<String, List<SkillDtos.EffectView>> effects = effectsOf(
                skills.stream().map(SkillEntity::getSkillId).toList());
        return skills.stream()
                .map(skill -> SkillDtos.SkillView.of(skill,
                        effects.getOrDefault(skill.getSkillId(), List.of())))
                .toList();
    }

    /** 详情（**任意状态**都可读，契约 §36.3）；不存在 → `40423`。 */
    @Transactional(readOnly = true)
    public SkillDtos.SkillView detail(String skillId) {
        return viewOf(requireSkill(skillId));
    }

    /**
     * 供「自带能力清单」读侧用：按 id 批量取视图（**不过滤状态**）。
     *
     * 定义停用后清单行仍可能处于 `ENABLED`（历史来源），维护页要能按原状态回显（§36.3）。
     * 返回 `Map`：调用方按清单行顺序回填，顺序由清单行决定。
     */
    @Transactional(readOnly = true)
    public Map<String, SkillDtos.SkillView> viewsByIds(Collection<String> skillIds) {
        if (skillIds.isEmpty()) {
            return Map.of();
        }
        List<SkillEntity> skills = skillRepository.findAllById(skillIds);
        Map<String, List<SkillDtos.EffectView>> effects = effectsOf(
                skills.stream().map(SkillEntity::getSkillId).toList());
        Map<String, SkillDtos.SkillView> views = new HashMap<>();
        for (SkillEntity skill : skills) {
            views.put(skill.getSkillId(), SkillDtos.SkillView.of(skill,
                    effects.getOrDefault(skill.getSkillId(), List.of())));
        }
        return views;
    }

    // ---------- 写 ----------

    /** 建技能定义（管理员）。新建恒 `status = ENABLED`；主键由服务端生成。 */
    @Transactional
    public SkillDtos.SkillView create(SkillDtos.SaveSkillRequest request) {
        ValidSkill valid = validate(request);
        LocalDateTime now = LocalDateTime.now();

        SkillEntity skill = SkillEntity.create(UserService.newId(), now);
        apply(skill, valid);
        // 新定义从「启用」起步：停用是管理员显式动作（/disable），不是默认值
        skill.setStatus(SkillStatuses.ENABLED);
        skillRepository.save(skill);

        replaceEffects(skill.getSkillId(), valid.effects(), now);
        return detail(skill.getSkillId());
    }

    /**
     * 改技能定义（管理员）。**不含 status**；不存在 → `40423`。
     * PUT 是**整体替换**（可空字段 / `effects` 不传即清空）。
     */
    @Transactional
    public SkillDtos.SkillView update(String skillId, SkillDtos.SaveSkillRequest request) {
        SkillEntity skill = requireSkill(skillId);
        ValidSkill valid = validate(request);

        apply(skill, valid);
        skill.setUpdatedAt(LocalDateTime.now());
        skillRepository.save(skill);

        replaceEffects(skillId, valid.effects(), skill.getUpdatedAt());
        return detail(skillId);
    }

    /** 启用（管理员，幂等）。 */
    @Transactional
    public SkillDtos.SkillView enable(String skillId) {
        return setStatus(skillId, SkillStatuses.ENABLED);
    }

    /** 停用（管理员，幂等）：停用 = 不再是新授予 / 新装配的来源，不是删除（§36.1）。 */
    @Transactional
    public SkillDtos.SkillView disable(String skillId) {
        return setStatus(skillId, SkillStatuses.DISABLED);
    }

    private SkillDtos.SkillView setStatus(String skillId, String status) {
        SkillEntity skill = requireSkill(skillId);
        skill.setStatus(status);
        skill.setUpdatedAt(LocalDateTime.now());
        skillRepository.save(skill);
        return viewOf(skill);
    }

    /** 单条视图（带 effects）：详情 / 写接口回显 / 启停回显都走它，保证形状只有一处定义。 */
    private SkillDtos.SkillView viewOf(SkillEntity skill) {
        List<SkillDtos.EffectView> effects = effectsOf(List.of(skill.getSkillId()))
                .getOrDefault(skill.getSkillId(), List.of());
        return SkillDtos.SkillView.of(skill, effects);
    }

    // ---------- 给别的模块用的入口 ----------

    /** 取技能定义，不存在 → `40423`。 */
    @Transactional(readOnly = true)
    public SkillEntity requireSkill(String skillId) {
        return skillRepository.findById(skillId)
                .orElseThrow(() -> new BizException(ErrorCode.SKILL_NOT_FOUND));
    }

    /**
     * 供「自带能力清单」写侧用：这些 id 必须**都存在**（否则 `40423`）且定义**启用**（否则 `40000`）。
     * 先存在后启用：两个错误码提示的下一步动作不同（§36.4）。
     */
    @Transactional(readOnly = true)
    public void requireEnabled(Collection<String> skillIds) {
        for (String skillId : skillIds) {
            SkillEntity skill = requireSkill(skillId);
            if (!SkillStatuses.ENABLED.equals(skill.getStatus())) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "技能未启用，不能加入自带能力清单：" + skillId);
            }
        }
    }

    // ---------- 校验 ----------

    /** 校验并按契约顺序整理成值对象（**只判不改**）；顺序见类注释第 1–12 条。 */
    private ValidSkill validate(SkillDtos.SaveSkillRequest request) {
        // 1. 名称
        String skillName = request.skillName();
        if (skillName == null || skillName.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "skillName 必填");
        }
        assertTextWithinLimit(skillName, MAX_NAME_LENGTH, "skillName");

        // 2 / 3 / 4. 描述 / 效果说明 / 消耗说明
        assertTextWithinLimit(request.skillDesc(), MAX_TEXT_LENGTH, "skillDesc");
        assertTextWithinLimit(request.effectDesc(), MAX_TEXT_LENGTH, "effectDesc");
        assertTextWithinLimit(request.costDesc(), MAX_COST_DESC_LENGTH, "costDesc");

        // 5. 类型：必须是 SKILL_TYPE 的启用码值
        String skillType = blankToNull(request.skillType());
        if (skillType == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "skillType 必填");
        }
        DictDtos.DictItemView typeItem =
                requireDictItem(DICT_TYPE_SKILL_TYPE, skillType, "skillType");

        // 6. 等级：≥ 1，且不超过该类型字典项的 num_value（null = 不限）
        Integer skillLevel = request.skillLevel();
        if (skillLevel == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "skillLevel 必填");
        }
        if (skillLevel < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "skillLevel 必须 ≥ 1");
        }
        if (typeItem.numValue() != null
                && BigDecimal.valueOf(skillLevel).compareTo(typeItem.numValue()) > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "skillLevel 超过类型 " + skillType + " 允许的最高等级 "
                            + plain(typeItem.numValue()));
        }

        // 7. effects
        List<SkillDtos.EffectInput> effects = validateEffects(request.effects());

        // 8. 消耗两字段联动
        Cost cost = validateCost(request.costPointType(), request.costAmount());

        // 9. 批次 32（D53，契约 §39.2 / 校验第 58 条）：增益持续回合 0~99，缺省按 0 读
        Integer buffDurationRounds = request.buffDurationRounds() == null
                ? 0 : request.buffDurationRounds();
        if (buffDurationRounds < 0 || buffDurationRounds > MAX_BUFF_DURATION_ROUNDS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "buffDurationRounds 必须在 0 ~ " + MAX_BUFF_DURATION_ROUNDS
                            + " 之间，当前 " + buffDurationRounds);
        }

        // 11. 批次 55（契约 §59 / 校验第 70 条）：技能释放距离，缺省 / 空 → 1，范围 1~99
        Integer useRange = request.useRange() == null ? DEFAULT_USE_RANGE : request.useRange();
        if (useRange < MIN_USE_RANGE || useRange > MAX_USE_RANGE) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "useRange 必须在 " + MIN_USE_RANGE + " ~ " + MAX_USE_RANGE
                            + " 之间，当前 " + useRange);
        }

        // 12. 批次 67（契约 §2 第 4 条）：技能图标可选、≤ 500，超长 → 40000
        assertTextWithinLimit(request.iconUrl(), MAX_ICON_URL_LENGTH, "iconUrl");

        return new ValidSkill(skillName, request.skillDesc(), skillType, skillLevel,
                request.effectDesc(), request.costDesc(), cost.costPointType(),
                cost.costAmount(), buffDurationRounds,
                // 10. 批次 47（契约 §52.2 / 校验第 68 条）：必然先手，缺省按 0 读，只收 0 / 1
                validateFirstStrike(request.firstStrike()), useRange,
                // 12. 批次 67：图标地址原样落库（空白也原样留着，等读侧解析成默认图标）。
                // 这里**不**把空白归一成 null：`T_SKILL.icon_url` 存的就是"用户填了什么"，
                // 空串与 null 在读侧同义（DefaultAssets.skillIconUrl 的 hasText 一并覆盖），
                // 多一次归一化只是让"库里到底是什么"多一种形态。
                request.iconUrl(), effects);
    }

    /**
     * `firstStrike` 的归一化 + 范围校验（批次 47 / 契约 §52.2 / 应用层校验第 68 条）：
     * **缺省（`null`）= 0**（不声明必然先手），只收 0 / 1；其它值 → `40000`。
     */
    private static int validateFirstStrike(Integer firstStrike) {
        int value = firstStrike == null ? 0 : firstStrike;
        if (value != 0 && value != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "firstStrike 只接受 0 或 1");
        }
        return value;
    }

    /**
     * 消耗两字段的联动校验（契约 §36.4）。
     *
     * 归一化的一条：`costPointType` 为空时把 `costAmount` 落成 **0**（DB 注释写明
     * "cost_point_type 为空时必须为 0"）；这样读响应里 `costAmount` 恒是数字，
     * 前端不需要把 null 与 0 当两种"不消耗"。
     */
    private Cost validateCost(String costPointType, Integer costAmount) {
        String pointType = blankToNull(costPointType);
        if (pointType == null) {
            int amount = costAmount == null ? 0 : costAmount;
            if (amount != 0) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "costPointType 为空时 costAmount 必须为 0（当前 " + amount + "）");
            }
            return new Cost(null, 0);
        }

        requireDictItem(DICT_TYPE_POINT_TYPE, pointType, "costPointType");
        if (costAmount == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "costPointType 非空时 costAmount 必填");
        }
        if (costAmount < MIN_COST_AMOUNT || costAmount > MAX_COST_AMOUNT) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "costAmount 必须在 " + MIN_COST_AMOUNT + ".." + MAX_COST_AMOUNT + " 之间");
        }
        return new Cost(pointType, costAmount);
    }

    /** `effects` 的统一校验（与物品 / 天赋定义同一套）。 */
    private List<SkillDtos.EffectInput> validateEffects(List<SkillDtos.EffectInput> effects) {
        if (effects == null) {
            return List.of();
        }
        List<SkillDtos.EffectInput> checked = new ArrayList<>(effects.size());
        Set<String> seen = new HashSet<>();
        for (SkillDtos.EffectInput effect : effects) {
            if (effect == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "effects 里不能有 null 项");
            }
            String attrCode = blankToNull(effect.attrCode());
            if (attrCode == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "effects[].attrCode 必填");
            }
            dictService.requireCode(CharAttrs.DICT_TYPE, attrCode, "effects[].attrCode");
            if (effect.numValue() == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "effects[].numValue 必填");
            }
            if (!seen.add(attrCode)) {
                // 属性子表对 (owner_type, owner_id, attr_code) 有唯一索引，重复会变成 500
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "effects 里同一个 attrCode 不能出现两次：" + attrCode);
            }
            checked.add(new SkillDtos.EffectInput(attrCode, effect.numValue()));
        }
        return checked;
    }

    /** 查一个字典项（**只要启用项**）：不是该字典的启用码值 → `40000`。 */
    private DictDtos.DictItemView requireDictItem(String dictType, String code, String fieldLabel) {
        return dictService.listByType(dictType).stream()
                .filter(item -> code.equals(item.itemCode()))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID,
                        fieldLabel + " 必须取字典 " + dictType + " 的启用码值"));
    }

    // ---------- 效果子表 ----------

    /** 把校验过的值写到实体上（调用前 {@link #validate} 已全部通过）。 */
    private static void apply(SkillEntity skill, ValidSkill valid) {
        skill.setSkillName(valid.skillName());
        skill.setSkillDesc(valid.skillDesc());
        skill.setSkillType(valid.skillType());
        skill.setSkillLevel(valid.skillLevel());
        skill.setEffectDesc(valid.effectDesc());
        skill.setCostDesc(valid.costDesc());
        skill.setCostPointType(valid.costPointType());
        skill.setCostAmount(valid.costAmount());
        skill.setBuffDurationRounds(valid.buffDurationRounds());
        skill.setFirstStrike(valid.firstStrike());
        skill.setUseRange(valid.useRange());
        skill.setIconUrl(valid.iconUrl());
    }

    /**
     * 整体替换一个技能的数值修正（写 `T_ATTR_VALUE`，`owner_type = SKILL`）。
     * 先删后插的立即执行 JDBC，理由见 {@code ItemService#replaceEffects}。
     */
    private void replaceEffects(String skillId, List<SkillDtos.EffectInput> effects,
                                LocalDateTime now) {
        jdbc.update("delete from public.t_attr_value where owner_type = ? and owner_id = ?",
                AttrOwnerTypes.SKILL, skillId);
        for (SkillDtos.EffectInput effect : effects) {
            jdbc.update("insert into public.t_attr_value "
                            + "(attr_value_id, owner_type, owner_id, attr_code, num_value, status,"
                            + " created_at, updated_at) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?)",
                    UserService.newId(), AttrOwnerTypes.SKILL, skillId, effect.attrCode(),
                    BigDecimal.valueOf(effect.numValue()),
                    // 行自身启用（与定义启停无关），同 ItemService / TalentService 口径
                    SkillStatuses.ENABLED, now, now);
        }
    }

    /** 一次读出若干技能的数值修正（按 `attr_code` 升序，顺序确定；不做 N+1）。 */
    private Map<String, List<SkillDtos.EffectView>> effectsOf(Collection<String> skillIds) {
        if (skillIds.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(skillIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(AttrOwnerTypes.SKILL);
        args.add(SkillStatuses.ENABLED);
        args.addAll(skillIds);

        Map<String, List<SkillDtos.EffectView>> byOwner = new HashMap<>();
        for (EffectRow row : jdbc.query(
                "select owner_id, attr_code, num_value from public.t_attr_value "
                        + "where owner_type = ? and status = ? and owner_id in (" + placeholders + ") "
                        + "order by owner_id, attr_code",
                (rs, rowNum) -> new EffectRow(
                        rs.getString("owner_id"),
                        rs.getString("attr_code"),
                        rs.getInt("num_value")),
                args.toArray())) {
            byOwner.computeIfAbsent(row.ownerId(), key -> new ArrayList<>())
                    .add(new SkillDtos.EffectView(row.attrCode(), row.numValue()));
        }
        return byOwner;
    }

    // ---------- 小工具 ----------

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static void assertTextWithinLimit(String value, int max, String field) {
        if (value != null && value.length() > max) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    field + " 最长 " + max + " 字，当前 " + value.length() + " 字");
        }
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    /** 列表的 `status` 过滤口径（见 {@link #list}）。 */
    private static String resolveListStatus(String status, boolean admin) {
        String requested = blankToNull(status);
        if (requested == null) {
            return SkillStatuses.ENABLED;
        }
        if (!SkillStatuses.ENABLED.equals(requested)
                && !SkillStatuses.DISABLED.equals(requested)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "status 只接受 " + SkillStatuses.ENABLED
                            + " 或 " + SkillStatuses.DISABLED);
        }
        if (SkillStatuses.DISABLED.equals(requested) && !admin) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有管理员能查看停用的技能定义");
        }
        return requested;
    }

    /** 校验通过的技能字段（不可变）。 */
    private record ValidSkill(
            String skillName,
            String skillDesc,
            String skillType,
            Integer skillLevel,
            String effectDesc,
            String costDesc,
            String costPointType,
            Integer costAmount,
            Integer buffDurationRounds,
            int firstStrike,
            Integer useRange,
            String iconUrl,
            List<SkillDtos.EffectInput> effects) {
    }

    /** 归一化后的消耗两字段（`costPointType` 为 null 时 `costAmount` 恒 0）。 */
    private record Cost(String costPointType, Integer costAmount) {
    }

    /** 属性子表的一行（只取读响应要用的三列）。 */
    private record EffectRow(String ownerId, String attrCode, Integer numValue) {
    }
}

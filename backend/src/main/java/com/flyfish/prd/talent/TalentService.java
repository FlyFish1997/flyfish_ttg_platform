package com.flyfish.prd.talent;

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
 * 天赋定义（`T_TALENT`，契约 §36）。**全局库**：管理员维护，登录用户可读。
 *
 * 权限不在本类：写入口的「仅管理员」由 {@code TalentController} 的 {@code @PreAuthorize} 判
 * （天赋定义**没有归属列**，写权限只按角色判）。注意批 48 起 {@code ItemService} 已不是这条口径——
 * 物品定义加了归属列 `creator_id`、写权限是「角色 + 归属」两层（契约 §53）；天赋 / 技能没有跟进，
 * 不要拿它当「物品也是这样」的参照。
 * 本类只做**字段、等级上限、状态与效果**的规则。
 *
 * ## 字段约束（契约 §36.4，顺序本身是判据）
 *
 * 1. `talentName` 必填（`null` / 空白 → `40000`）、≤ 200；
 * 2. `talentDesc` 可选、≤ 2000；
 * 3. `effectDesc` 可选、≤ 2000；
 * 4. `talentType` 必填，且必须是字典 {@code TALENT_TYPE} 的**启用**码值（否则 `40000`）；
 * 5. `talentLevel` 必填、≥ 1；**上限取该类型字典项的 `num_value`**（应用层校验第 51 条，
 *    `num_value` 为空 = 不限）——超上限 → `40000`；
 * 6. `effects`：`attrCode` 取字典 {@code CHAR_ATTR} 启用码值、`numValue` 必填、同一 `attrCode`
 *    不许重复（重复会撞 `uq_t_attr_value` 的唯一索引），全部 `40000`；
 * 7. 批次 47（契约 §52.2 / 应用层校验第 68 条）：`firstStrike` **可选、缺省 0**，只收 0 / 1，
 *    非 0 / 1 → `40000`。
 * 8. `iconUrl` **可选、≤ 500**，超长 → `40000`（默认素材通用规则 §25 R5）。它**不做必填、
 *    也不做 URL 形态校验**：'必须上传图标或使用默认图标'由界面保证（§25 R5），
 *    后端一旦强制非空就把「使用默认天赋图标」这条兜底路堵死了。
 *
 * ## 等级上限为什么查字典而不是加列
 *
 * 决策 38 / §36.2：上限是「类型」的属性（战斗天赋最高 3 级、通用天赋最高 5 级），
 * 类型又是字典码值；把上限做成字典项的 `num_value`，改规则只改字典、不动表、不迁移数据。
 *
 * ## `effects` 写 `T_ATTR_VALUE`（`owner_type = TALENT`）
 *
 * 照 {@code ItemService#replaceEffects} 的做法用 {@link JdbcTemplate}：**先删后插**，
 * 因为这张表有 `(owner_type, owner_id, attr_code)` 唯一索引，用 JPA 的"提交时先插后删"
 * 会在同一个 `attrCode` 上撞索引；JdbcTemplate 的 SQL 立刻执行，就没这个坑。
 * 效果行自身 `status = ENABLED`（这一行是"这个天赋有这条修正"，与天赋定义启停无关）。
 */
@Service
public class TalentService {

    /** 文本上限：契约 §36.4。 */
    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_TEXT_LENGTH = 2000;

    /** 天赋图标地址上限（默认素材通用规则 §25 R5：`iconUrl` ≤ 500，与列宽同源）。 */
    private static final int MAX_ICON_URL_LENGTH = 500;

    /** 天赋类型的字典编码：类型项 `num_value` 就是该类型允许的最高等级（§36.2）。 */
    private static final String DICT_TYPE_TALENT_TYPE = "TALENT_TYPE";

    private final TalentRepository talentRepository;
    private final DictService dictService;
    private final JdbcTemplate jdbc;

    public TalentService(TalentRepository talentRepository, DictService dictService, JdbcTemplate jdbc) {
        this.talentRepository = talentRepository;
        this.dictService = dictService;
        this.jdbc = jdbc;
    }

    // ---------- 读 ----------

    /**
     * 列表：**默认只出启用项**；管理员可显式查停用项（契约 §36.3）。
     *
     * `status = DISABLED` 是**管理员专属**：非管理员传它 → `40300`（不静默忽略——
     * 静默忽略会把权限问题伪装成数据问题，与物品 / 种族 / 职业定义同一条口径）。
     * 每条都带 `effects`（一次性批量读，不做 N+1）。
     */
    @Transactional(readOnly = true)
    public List<TalentDtos.TalentView> list(String status, boolean admin) {
        String statusFilter = resolveListStatus(status, admin);
        List<TalentEntity> talents = talentRepository
                .findByStatusOrderByCreatedAtDescTalentIdAsc(statusFilter);
        Map<String, List<TalentDtos.EffectView>> effects = effectsOf(
                talents.stream().map(TalentEntity::getTalentId).toList());
        return talents.stream()
                .map(talent -> TalentDtos.TalentView.of(talent,
                        effects.getOrDefault(talent.getTalentId(), List.of())))
                .toList();
    }

    /** 详情（**任意状态**都可读，契约 §36.3）；不存在 → `40422`。 */
    @Transactional(readOnly = true)
    public TalentDtos.TalentView detail(String talentId) {
        return viewOf(requireTalent(talentId));
    }

    /**
     * 供「自带能力清单」读侧用：按 id 批量取视图（**不过滤状态**）。
     *
     * 为什么不能复用 {@link #list}：自带清单回显要的是「这个 id 现在长什么样」，
     * 定义停用后清单行仍是 `ENABLED` 来源（§36.3：按定义原状态返回），
     * 过滤掉停用定义会让维护页的勾选项凭空消失。
     *
     * 返回 `Map` 而不是 `List`：调用方（{@code AbilityService}）按自带清单行的顺序回填，
     * 顺序由清单行决定，不由定义表决定。
     */
    @Transactional(readOnly = true)
    public Map<String, TalentDtos.TalentView> viewsByIds(Collection<String> talentIds) {
        if (talentIds.isEmpty()) {
            return Map.of();
        }
        List<TalentEntity> talents = talentRepository.findAllById(talentIds);
        Map<String, List<TalentDtos.EffectView>> effects = effectsOf(
                talents.stream().map(TalentEntity::getTalentId).toList());
        Map<String, TalentDtos.TalentView> views = new HashMap<>();
        for (TalentEntity talent : talents) {
            views.put(talent.getTalentId(), TalentDtos.TalentView.of(talent,
                    effects.getOrDefault(talent.getTalentId(), List.of())));
        }
        return views;
    }

    // ---------- 写 ----------

    /** 建天赋定义（管理员）。新建恒 `status = ENABLED`；主键由服务端生成。 */
    @Transactional
    public TalentDtos.TalentView create(TalentDtos.SaveTalentRequest request) {
        ValidTalent valid = validate(request);
        LocalDateTime now = LocalDateTime.now();

        TalentEntity talent = TalentEntity.create(UserService.newId(), now);
        apply(talent, valid);
        // 新定义从「启用」起步：停用是管理员显式动作（/disable），不是默认值
        talent.setStatus(TalentStatuses.ENABLED);
        talentRepository.save(talent);

        replaceEffects(talent.getTalentId(), valid.effects(), now);
        return detail(talent.getTalentId());
    }

    /**
     * 改天赋定义（管理员）。**不含 status**（启停是独立端点）；不存在 → `40422`。
     *
     * PUT 是**整体替换**（契约 §36.3）：可空字段不传即清空，`effects` 不传即清空。
     * 先定位再校验：404 优先于 400——"这条已经不在了"比"名称不合法"更该先报。
     */
    @Transactional
    public TalentDtos.TalentView update(String talentId, TalentDtos.SaveTalentRequest request) {
        TalentEntity talent = requireTalent(talentId);
        ValidTalent valid = validate(request);

        apply(talent, valid);
        talent.setUpdatedAt(LocalDateTime.now());
        talentRepository.save(talent);

        replaceEffects(talentId, valid.effects(), talent.getUpdatedAt());
        return detail(talentId);
    }

    /** 启用（管理员，幂等）：重复启用不报错，只把状态写回 `ENABLED`。 */
    @Transactional
    public TalentDtos.TalentView enable(String talentId) {
        return setStatus(talentId, TalentStatuses.ENABLED);
    }

    /** 停用（管理员，幂等）：停用 = 不再是新授予的来源，不是删除（§36.1 不提供删除）。 */
    @Transactional
    public TalentDtos.TalentView disable(String talentId) {
        return setStatus(talentId, TalentStatuses.DISABLED);
    }

    private TalentDtos.TalentView setStatus(String talentId, String status) {
        TalentEntity talent = requireTalent(talentId);
        talent.setStatus(status);
        talent.setUpdatedAt(LocalDateTime.now());
        talentRepository.save(talent);
        return viewOf(talent);
    }

    /** 单条视图（带 effects）：详情 / 写接口回显 / 启停回显都走它，保证形状只有一处定义。 */
    private TalentDtos.TalentView viewOf(TalentEntity talent) {
        List<TalentDtos.EffectView> effects = effectsOf(List.of(talent.getTalentId()))
                .getOrDefault(talent.getTalentId(), List.of());
        return TalentDtos.TalentView.of(talent, effects);
    }

    // ---------- 给别的模块用的入口 ----------

    /** 取天赋定义，不存在 → `40422`（自带清单引用了它，或详情 / 改 / 启停）。 */
    @Transactional(readOnly = true)
    public TalentEntity requireTalent(String talentId) {
        return talentRepository.findById(talentId)
                .orElseThrow(() -> new BizException(ErrorCode.TALENT_NOT_FOUND));
    }

    /**
     * 供「自带能力清单」写侧用：这些 id 必须**都存在**（否则 `40422`）且定义**启用**（否则 `40000`）。
     *
     * 校验顺序：先存在后启用——"这个天赋不存在"与"它存在但不能作为自带来源"是两件事，
     * 前端提示不一样（§36.4 把前者给 `40422`、后者给 `40000`）。
     */
    @Transactional(readOnly = true)
    public void requireEnabled(Collection<String> talentIds) {
        for (String talentId : talentIds) {
            TalentEntity talent = requireTalent(talentId);
            if (!TalentStatuses.ENABLED.equals(talent.getStatus())) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "天赋未启用，不能加入自带能力清单：" + talentId);
            }
        }
    }

    // ---------- 校验 ----------

    /**
     * 校验并按契约顺序整理成一个值对象（**只判不改**：失败时实体上一个字段都没动）。
     *
     * 顺序见类注释的第 1–8 条。`effects` 已保证 `attrCode` 合法且不重复。
     */
    private ValidTalent validate(TalentDtos.SaveTalentRequest request) {
        // 1. 名称
        String talentName = request.talentName();
        if (talentName == null || talentName.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "talentName 必填");
        }
        assertTextWithinLimit(talentName, MAX_NAME_LENGTH, "talentName");

        // 2 / 3. 描述与效果说明
        assertTextWithinLimit(request.talentDesc(), MAX_TEXT_LENGTH, "talentDesc");
        assertTextWithinLimit(request.effectDesc(), MAX_TEXT_LENGTH, "effectDesc");

        // 4. 类型：必须是 TALENT_TYPE 的启用码值
        String talentType = blankToNull(request.talentType());
        if (talentType == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "talentType 必填");
        }
        DictDtos.DictItemView typeItem =
                requireDictItem(DICT_TYPE_TALENT_TYPE, talentType, "talentType");

        // 5. 等级：≥ 1，且不超过该类型字典项的 num_value（null = 不限）
        Integer talentLevel = request.talentLevel();
        if (talentLevel == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "talentLevel 必填");
        }
        if (talentLevel < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "talentLevel 必须 ≥ 1");
        }
        if (typeItem.numValue() != null
                && BigDecimal.valueOf(talentLevel).compareTo(typeItem.numValue()) > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "talentLevel 超过类型 " + talentType + " 允许的最高等级 "
                            + plain(typeItem.numValue()));
        }

        // 6. effects
        List<TalentDtos.EffectInput> effects = validateEffects(request.effects());

        // 7. 批次 47（契约 §52.2 / 校验第 68 条）：必然先手，缺省按 0 读，只收 0 / 1
        int firstStrike = validateFirstStrike(request.firstStrike());

        // 8. 天赋图标可选、≤ 500，超长 → 40000（默认素材通用规则 §25 R5）
        assertTextWithinLimit(request.iconUrl(), MAX_ICON_URL_LENGTH, "iconUrl");

        return new ValidTalent(talentName, request.talentDesc(), talentType, talentLevel,
                request.effectDesc(), firstStrike,
                // 图标地址原样落库（空白也原样留着，等读侧解析成默认图标，§25 R3）。
                // 这里**不**把空白归一成 null：`T_TALENT.icon_url` 存的就是"用户填了什么"，
                // 空串与 null 在读侧同义（DefaultAssets.talentIconUrl 的 hasText 一并覆盖），
                // 多一次归一化只是让"库里到底是什么"多一种形态。
                request.iconUrl(), effects);
    }

    /**
     * `firstStrike` 的归一化 + 范围校验（批次 47 / 契约 §52.2 / 应用层校验第 68 条）：
     * **缺省（`null`）= 0**（不声明必然先手），只收 0 / 1；其它值 → `40000`。
     *
     * 与 `isCurrency` 同一种写法（缺省归一成一个值，前端不必区分 `null` 与 0）。
     */
    private static int validateFirstStrike(Integer firstStrike) {
        int value = firstStrike == null ? 0 : firstStrike;
        if (value != 0 && value != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "firstStrike 只接受 0 或 1");
        }
        return value;
    }

    /**
     * `effects` 的统一校验（与物品定义 §26.2 第 8 条同一套）：
     * 属性码必须取字典 {@code CHAR_ATTR} 启用码值、数值必填、同一属性码不许重复。
     */
    private List<TalentDtos.EffectInput> validateEffects(List<TalentDtos.EffectInput> effects) {
        if (effects == null) {
            return List.of();
        }
        List<TalentDtos.EffectInput> checked = new ArrayList<>(effects.size());
        Set<String> seen = new HashSet<>();
        for (TalentDtos.EffectInput effect : effects) {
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
            checked.add(new TalentDtos.EffectInput(attrCode, effect.numValue()));
        }
        return checked;
    }

    /**
     * 查一个字典项（**只要启用项**）：类型码不是该字典的启用码值 → `40000`。
     *
     * 走 {@link DictService#listByType} 而不是直接查字典表：字典是独立模块，
     * 定义表只消费它对外暴露的读口径（与 {@code ItemService#requireCode} 同一条边界）。
     */
    private DictDtos.DictItemView requireDictItem(String dictType, String code, String fieldLabel) {
        return dictService.listByType(dictType).stream()
                .filter(item -> code.equals(item.itemCode()))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID,
                        fieldLabel + " 必须取字典 " + dictType + " 的启用码值"));
    }

    // ---------- 效果子表 ----------

    /** 把校验过的值写到实体上（调用前 {@link #validate} 已全部通过）。 */
    private static void apply(TalentEntity talent, ValidTalent valid) {
        talent.setTalentName(valid.talentName());
        talent.setTalentDesc(valid.talentDesc());
        talent.setTalentType(valid.talentType());
        talent.setTalentLevel(valid.talentLevel());
        talent.setEffectDesc(valid.effectDesc());
        talent.setFirstStrike(valid.firstStrike());
        talent.setIconUrl(valid.iconUrl());
    }

    /**
     * 整体替换一个天赋的数值修正（写 `T_ATTR_VALUE`，`owner_type = TALENT`）。
     *
     * 先删后插都是**立即执行**的 JDBC：JPA 在提交时的 flush 顺序是"先插后删"，
     * 若用实体做替换，同一个 `attrCode` 会先撞唯一索引——用 JdbcTemplate 就没这个坑
     * （照 {@code ItemService#replaceEffects} 的做法）。
     */
    private void replaceEffects(String talentId, List<TalentDtos.EffectInput> effects,
                                LocalDateTime now) {
        jdbc.update("delete from public.t_attr_value where owner_type = ? and owner_id = ?",
                AttrOwnerTypes.TALENT, talentId);
        for (TalentDtos.EffectInput effect : effects) {
            jdbc.update("insert into public.t_attr_value "
                            + "(attr_value_id, owner_type, owner_id, attr_code, num_value, status,"
                            + " created_at, updated_at) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?)",
                    UserService.newId(), AttrOwnerTypes.TALENT, talentId, effect.attrCode(),
                    BigDecimal.valueOf(effect.numValue()),
                    // 与天赋自身状态无关：这一行是"这个天赋有这条修正"，启用状态走字典
                    // ENABLE_STATUS 的同一组码值（写入口只产生启用项）
                    TalentStatuses.ENABLED, now, now);
        }
    }

    /**
     * 一次读出若干天赋的数值修正（按 `attr_code` 升序，保证响应顺序确定）。
     *
     * 用 `in (...)` 一次查完，不做逐天赋查询（列表页 N+1）。
     */
    private Map<String, List<TalentDtos.EffectView>> effectsOf(Collection<String> talentIds) {
        if (talentIds.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(talentIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(AttrOwnerTypes.TALENT);
        args.add(TalentStatuses.ENABLED);
        args.addAll(talentIds);

        Map<String, List<TalentDtos.EffectView>> byOwner = new HashMap<>();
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
                    .add(new TalentDtos.EffectView(row.attrCode(), row.numValue()));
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

    /** `num_value` 是 `numeric(18,2)`，提示里去掉多余的 `.00`（`5.00` → `5`）。 */
    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    /** 列表的 `status` 过滤口径（见 {@link #list}）。 */
    private static String resolveListStatus(String status, boolean admin) {
        String requested = blankToNull(status);
        if (requested == null) {
            return TalentStatuses.ENABLED;
        }
        if (!TalentStatuses.ENABLED.equals(requested)
                && !TalentStatuses.DISABLED.equals(requested)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "status 只接受 " + TalentStatuses.ENABLED
                            + " 或 " + TalentStatuses.DISABLED);
        }
        if (TalentStatuses.DISABLED.equals(requested) && !admin) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有管理员能查看停用的天赋定义");
        }
        return requested;
    }

    /** 校验通过的天赋字段（不可变），让「先判后写」在结构上成立。 */
    private record ValidTalent(
            String talentName,
            String talentDesc,
            String talentType,
            Integer talentLevel,
            String effectDesc,
            int firstStrike,
            String iconUrl,
            List<TalentDtos.EffectInput> effects) {
    }

    /** 属性子表的一行（只取读响应要用的三列）。 */
    private record EffectRow(String ownerId, String attrCode, Integer numValue) {
    }
}

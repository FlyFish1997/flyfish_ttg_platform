package com.flyfish.prd.skill;

import com.flyfish.prd.buff.BuffDtos;
import com.flyfish.prd.buff.BuffEffectEntity;
import com.flyfish.prd.buff.BuffEffectRepository;
import com.flyfish.prd.buff.BuffEntity;
import com.flyfish.prd.buff.BuffRepository;
import com.flyfish.prd.buff.BuffStatuses;
import com.flyfish.prd.buff.BuffVisibility;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.dict.DictDtos;
import com.flyfish.prd.dict.DictService;
import com.flyfish.prd.item.AttrOwnerTypes;
import com.flyfish.prd.item.CharAttrs;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 技能定义（`T_SKILL`，契约 §36）。**全局库**：登录用户可读，写入口是店家 / 管理员。
 *
 * 与 {@link com.flyfish.prd.talent.TalentService} 是**并行的一对**（§36.3 的 6 个端点同形）：
 * 字段约束、等级上限、列表口径、启停幂等全部一样，只有表、字段名、错误码（`40423`）
 * 与两个消耗字段不同。刻意各写一份而不抽公共基类：技能多出消耗规则、将来还会分叉
 * （施放扣点是 D44-b 之后的事），现在抽出来的「共性」很快会变成要加开关的抽象
 * （与 {@code RaceService} / {@code ProfessionService} 同一条理由）。
 *
 * ## 归属与写权限（接口契约 §68.3 / 业务规则契约 §26 R1、R2）
 *
 * `T_SKILL.creator_id` 只决定**谁能维护**，不决定「谁能用」——后者看组（§26 R3 / R4，
 * 判定在 {@link com.flyfish.prd.ability.AbilityGroupGate}）。两者不互相推导（§26 R2）。
 *
 * - 新建（{@link #create}）：`creator_id` = 调用者 `user_id`，由控制器从令牌取、按参数传入；
 *   请求体里没有这一项，所以库里这一列永远来自服务端（§68.3）。
 * - 改 / 启停（{@link #update} / {@link #enable} / {@link #disable}）的判序是
 *   **定义不存在 `40423` → 归属 `40302` → 字段校验 `40000`**（「改别人的东西不该先报参数错」）；
 *   管理员放行全部，店家只能动自己创建的；`creator_id` 为空的历史技能对店家一律 `40302`
 *   （空**不是**「公共技能」，只有管理员能维护）。
 * - 列表 / 详情的**可见范围**按组过滤（{@link #list} / {@link #detail}，§68.4）；
 *   `?status=DISABLED` 由「仅管理员」放宽到 `SHOP_OR_ADMIN`（玩家仍 `40300`）。
 * - **内部入口不过滤**：{@link #viewsByIds} / {@link #requireSkill} / {@link #requireEnabled}
 *   保持原样——角色卡能力面板、自带清单、施放校验都要能回显与引用历史定义（§68.4 末条）。
 *
 * ## 字段约束（契约 §36.4，顺序本身是判据）
 *
 * 1. `skillName` 必填、≤ 200；
 * 2. `skillDesc` 可选、≤ 2000；
 * 3. `effectDesc` 可选、≤ 2000；
 * 4. `costDesc` 可选、≤ 500；
 * 5. `skillType` 必填，且必须是字典 {@code SKILL_TYPE} 的**启用**码值；
 * 6. `damageValue` **可选、缺省 0**、0~999（契约 §107：技能基础伤害，只在「技能伤害」行动生效；技能已无等级）；
 * 7. `effects`：`attrCode` 取字典 {@code CHAR_ATTR}、`numValue` 必填、同一 `attrCode` 不许重复；
 * 8. 消耗明细（契约 §39.6）：`costs` 可空；≤ 20 行，每行 `costType` 取字典
 *    {@code SKILL_COST_TYPE} 启用码值、`costAmount` 1~999，`ITEM` 行的
 *    `itemId` / `itemType` 二选一；
 * 9. （D53，契约 §39.2 / 校验第 58 条）：`buffDurationRounds` 0~99（缺省按 0 读；
 *    0 = 不产生增益）。只影响战斗内施放，战斗外施放不读它（§39.5 第 6 条）；
 * 10. （契约 §52.2 / 应用层校验第 68 条）：`firstStrike` **可选、缺省 0**，只收 0 / 1，
 *    非 0 / 1 → `40000`；
 * 10.5 （契约 §75.3 / 业务规则 §32 R4）：`reviveEffect` **可选、缺省 0**，只收 0 / 1，
 *    非 0 / 1 → `40000`。语义只有一条：**生命值归 0 的角色只可被拥有复活效果的技能与物品
 *    增加生命值**——本列不参与有效属性、不参与先手排序，也不改任何「能不能施放」的判定（§75.6）；
 * 11. （契约 §59 / 应用层校验第 70 条；下界变更见契约 §77 / 业务规则 §34）：
 *    `useRange` **可选、缺省 / 空 = 1**，范围 **0~99**，越界 → `40000`。
 *    **`0 = 只可以作用于自身`**：释放点只能是施放者所在格（距离 0），
 *    任何距离 ≥ 1 的目标 / 释放点 → `40949`。只服务技能行动的距离判定（对自身施放恒合法）；
 * 11.5 （契约 §76.2 / 业务规则 §33 R1）：`effectRange`（作用距离）**可选、缺省 / 空 = 0**，
 *    范围 **0~99**，越界 → `40000`。0 = 只作用释放点那一格（旧单目标行为）；
 *    **PUT 不传即回到 0**（整体替换，与 `useRange` 不传即回到 1 同源）。它只决定作用集合的大小，
 *    不作「能不能施放」的判定——那是 `useRange`；
 * 12. `iconUrl` **可选、≤ 500**，超长 → `40000`（默认素材通用规则 §25 R5）。
 *    **不做**"必填校验"：「必须上传图标或使用默认图标」由前端控件保证（§25 R5），
 *    后端把空白当成"用默认图标"——在这里强制非空会把默认图标这条兜底路直接堵死。
 *    也**不做** URL 形态校验：它和三类封面的 `coverUrl` 是同一个自由文本字段，
 *    本模块新增的只有"默认图怎么解析"（§25 R3）。
 *
 * ## 增减益行（批次 81，契约 §78.2 / 业务规则 §35 R1）
 *
 * `buffs` 是技能定义的**整体替换子表**（`T_SKILL_BUFF`）：每次保存先删旧行再按新列表插入，
 * 同一事务；不传 / `null` = 清空全部行。判序严格照契约 §78.2 的判序表 1~10，逐档优先：
 *
 * 1. 行数 ≤ **50** → `40000`；
 * 2. 行内 `buffId` 必填、同一 `(buffId, targetType)` 不能重复（唯一键 `uq_t_skill_buff`）→ `40000`；
 * 3. 增减益定义不存在 → **`40432`**；
 * 4. 增减益定义停用 → `40000`；
 * 5. `targetType` 取字典 `SKILL_BUFF_TARGET` → `40000`（缺省 `SELF`）；
 * 6. `durationRounds` 缺省取 `T_BUFF.duration_rounds`（再空按 1），主动技能 1~99 → `40000`；
 * 7. **被动技能**（`skill_type = PASSIVE`）的行只允许 `SELF`（否则 `40000`），
 *    `durationRounds` **归一为 `-1`（无限回合）且不报错**（前端不给输入框，契约 §78.2 第 7 条）；
 * 8. **主动技能**的行 1~99，不允许 `-1` → `40000`。
 *
 * 读侧 `buffs` 按 **`buffId` 升序**（契约 §78.2），`buffName` / `buffCategory` / `effects` 按定义批量展开
 * （一次取一批，不做 N+1）；标签取字典（`BUFF_CATEGORY` / `SKILL_BUFF_TARGET`），取不到回落成码值。
 *
 * ## `effects` 写 `T_ATTR_VALUE`（`owner_type = SKILL`）
 *
 * 照 {@code ItemService#replaceEffects} 的做法用 {@link JdbcTemplate} **先删后插**，
 * 避开 `(owner_type,owner_id,attr_code)` 唯一索引在 JPA flush 顺序下的冲突。
 */
@Service
public class SkillService {

    /** 文本上限：契约 §36.4。 */
    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_TEXT_LENGTH = 2000;
    private static final int MAX_COST_DESC_LENGTH = 500;

    /** 技能图标地址上限（默认素材通用规则 §25 R5：`iconUrl` ≤ 500，与列宽同源）。 */
    private static final int MAX_ICON_URL_LENGTH = 500;

    /** 单条消耗的数量上限：契约 §39.6（1~999）。 */
    private static final int MIN_COST_AMOUNT = 1;
    private static final int MAX_COST_AMOUNT = 999;

    /** 一个技能最多挂多少条消耗（契约 §39.6）。 */
    private static final int MAX_COST_ROWS = 20;

    /** 消耗类型的字典编码（生命值 / 精神值 / 职业点 / 心灵点 / 体力点 / 物品）。 */
    private static final String DICT_TYPE_SKILL_COST = "SKILL_COST_TYPE";

    /** 消耗类型「物品」：只有它允许 `itemId` / `itemType`。 */
    private static final String COST_TYPE_ITEM = "ITEM";

    /** 消耗类型「生命值 / 精神值」：只有这两种允许按上限比例消耗（契约 §107）。 */
    private static final String COST_TYPE_HEALTH = "HEALTH";
    private static final String COST_TYPE_SPIRIT = "SPIRIT";

    /** 消耗数量口径的字典编码与两个码值（契约 §107）。 */
    private static final String DICT_TYPE_SKILL_COST_MODE = "SKILL_COST_MODE";
    private static final String COST_MODE_FIXED = "FIXED";
    private static final String COST_MODE_PERCENT = "PERCENT";

    /** 技能基础伤害上限（契约 §107：0~999）。 */
    private static final int MAX_DAMAGE_VALUE = 999;

    /** 增益持续回合上限（契约 §39.2：`buff_duration_rounds` 0~99）。 */
    private static final int MAX_BUFF_DURATION_ROUNDS = 99;

    /** 冷却时长上限（契约 §128.2 / 业务规则 §75：`cooldown_rounds` 0~99，缺省 0 = 不冷却）。 */
    private static final int MAX_COOLDOWN_ROUNDS = 99;

    /**
     * 技能释放距离（契约 §59 / §77：`use_range` **0~99**，空 = 1；0 = 只可以作用于自身）。
     *
     * 下界在批次 80（D101）从 1 放开到 **0**：起点仍然是「没填 = 1」，
     * 但 `0` 是另一个**合法值**，不能被当成"没填"归一成 1。
     */
    private static final int MIN_USE_RANGE = 0;
    private static final int MAX_USE_RANGE = 99;
    private static final int DEFAULT_USE_RANGE = 1;

    /** 技能作用距离（契约 §76.2 / 业务规则 §33 R1：`effect_range` 0~99，空 = 0）。 */
    private static final int MIN_EFFECT_RANGE = 0;
    private static final int MAX_EFFECT_RANGE = 99;
    private static final int DEFAULT_EFFECT_RANGE = 0;

    /** 技能类型的字典编码：类型项 `num_value` 就是该类型允许的最高等级（§36.2）。 */
    private static final String DICT_TYPE_SKILL_TYPE = "SKILL_TYPE";

    /** 增减益行上限（契约 §78.2 判序第 1 条）。 */
    private static final int MAX_BUFF_ROWS = 50;

    /** 增减益行的作用回合数范围（契约 §78.2 判序第 6 / 8 条：主动技能 1~99）。 */
    private static final int MIN_BUFF_ROUNDS = 1;
    private static final int MAX_BUFF_ROUNDS = 99;

    /** 增减益定义没填 `duration_rounds` 时的缺省（契约 §78.2 判序第 6 条「空按 1」）。 */
    private static final int DEFAULT_BUFF_ROUNDS = 1;

    /**
     * 无限回合哨兵：被动技能作用于自身的行（契约 §78.1 / 业务规则 §35 R8）。
     *
     * 与运行时 `CampaignBuffManager.PERMANENT_ROUNDS` 是**同一个值、同一个语义**：
     * 定义层把它写进 `T_SKILL_BUFF.duration_rounds`，挂载时原样成为实例行的 `remaining_rounds`。
     */
    private static final int PERMANENT_ROUNDS = -1;

    /** 技能类型「被动」（字典 `SKILL_TYPE`）：被动技能的增减益行只允许作用对象 = 自身。 */
    private static final String SKILL_TYPE_PASSIVE = "PASSIVE";

    /** 范围类型字典与两个码值（契约 §109 / 业务规则 §61）。 */
    private static final String DICT_TYPE_SKILL_RANGE = "SKILL_RANGE_TYPE";
    private static final String RANGE_SINGLE = "SINGLE";
    private static final String RANGE_AREA = "AREA";

    private final SkillRepository skillRepository;
    private final DictService dictService;
    private final JdbcTemplate jdbc;
    private final UserService userService;
    private final UserRepository userRepository;
    private final SkillBuffRepository skillBuffRepository;
    private final SkillCostRepository skillCostRepository;
    private final BuffRepository buffRepository;
    private final BuffEffectRepository buffEffectRepository;
    private final BuffVisibility buffVisibility;

    public SkillService(SkillRepository skillRepository, DictService dictService,
                        JdbcTemplate jdbc, UserService userService,
                        UserRepository userRepository, SkillBuffRepository skillBuffRepository,
                        SkillCostRepository skillCostRepository,
                        BuffRepository buffRepository, BuffEffectRepository buffEffectRepository,
                        BuffVisibility buffVisibility) {
        this.skillRepository = skillRepository;
        this.dictService = dictService;
        this.jdbc = jdbc;
        this.userService = userService;
        this.userRepository = userRepository;
        this.skillBuffRepository = skillBuffRepository;
        this.skillCostRepository = skillCostRepository;
        this.buffRepository = buffRepository;
        this.buffEffectRepository = buffEffectRepository;
        this.buffVisibility = buffVisibility;
    }

    // ---------- 读 ----------

    /**
     * 列表：**默认只出启用项**；店家 / 管理员可显式查停用项（接口契约 §68.3）。
     * 玩家传 `status=DISABLED` → `40300`；可见范围见 {@link #visibleCreators}。
     *
     * 每条都带 `effects`（批量读，不做 N+1）。
     */
    @Transactional(readOnly = true)
    public List<SkillDtos.SkillView> list(String status, String callerId, boolean admin) {
        VisibleCreators visible = visibleCreators(callerId, admin);
        String statusFilter = resolveListStatus(status, visible.canManage());
        List<SkillEntity> skills = skillRepository
                .findByStatusOrderByCreatedAtDescSkillIdAsc(statusFilter).stream()
                .filter(skill -> visible.covers(skill.getCreatorId()))
                .toList();
        List<String> skillIds = skills.stream().map(SkillEntity::getSkillId).toList();
        Map<String, List<SkillDtos.EffectView>> effects = effectsOf(skillIds);
        Map<String, List<SkillDtos.SkillBuffView>> buffs = buffsOf(skillIds);
        Map<String, List<SkillDtos.SkillCostView>> costs = costsOf(skillIds);
        return skills.stream()
                .map(skill -> SkillDtos.SkillView.of(skill,
                        costs.getOrDefault(skill.getSkillId(), List.of()),
                        effects.getOrDefault(skill.getSkillId(), List.of()),
                        buffs.getOrDefault(skill.getSkillId(), List.of())))
                .toList();
    }

    /**
     * 不指定调用者的列表（**不过滤可见范围**，`status=DISABLED` 仍按 `admin` 判）：
     * 只给演示种子 / 验收夹具这类「服务端自己读全量」的场景用（它们传 `admin = true`）。
     *
     * 保留这个重载而不是去改那些调用点：它们不在定义层的职责里，而且语义上要的正是
     * 「管理员视角的全量」。**不要**把它当成 `list(status, null, admin)` 的简写——
     * 那样会落进「无组调用者」那一支，把管理员与别组的定义全过滤掉。
     */
    @Transactional(readOnly = true)
    public List<SkillDtos.SkillView> list(String status, boolean admin) {
        String statusFilter = resolveListStatus(status, admin);
        List<SkillEntity> skills = skillRepository
                .findByStatusOrderByCreatedAtDescSkillIdAsc(statusFilter);
        List<String> skillIds = skills.stream().map(SkillEntity::getSkillId).toList();
        Map<String, List<SkillDtos.EffectView>> effects = effectsOf(skillIds);
        Map<String, List<SkillDtos.SkillBuffView>> buffs = buffsOf(skillIds);
        Map<String, List<SkillDtos.SkillCostView>> costs = costsOf(skillIds);
        return skills.stream()
                .map(skill -> SkillDtos.SkillView.of(skill,
                        costs.getOrDefault(skill.getSkillId(), List.of()),
                        effects.getOrDefault(skill.getSkillId(), List.of()),
                        buffs.getOrDefault(skill.getSkillId(), List.of())))
                .toList();
    }

    /**
     * 详情（**任意状态**都可读，契约 §36.3）；不存在 → `40423`。
     *
     * 这个无调用者版本**不过滤可见范围**：它是定义层的内部入口（写接口回显、角色卡能力面板、
     * 自带清单、施放校验），历史行必须能按 id 取到（接口契约 §68.4 末条）。
     * 对外的 `GET /api/skills/{id}` 走 {@link #detail(String, String, boolean)}。
     */
    @Transactional(readOnly = true)
    public SkillDtos.SkillView detail(String skillId) {
        return viewOf(requireSkill(skillId));
    }

    /**
     * 对外详情：**不存在或不在可见范围内都是 `40423`**（接口契约 §68.4：不区分「不存在」与「不可见」，
     * 沿全项目「不可见即 404」判法）。
     */
    @Transactional(readOnly = true)
    public SkillDtos.SkillView detail(String skillId, String callerId, boolean admin) {
        SkillEntity skill = requireSkill(skillId);
        if (!visibleCreators(callerId, admin).covers(skill.getCreatorId())) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND);
        }
        return viewOf(skill);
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
        List<String> ids = skills.stream().map(SkillEntity::getSkillId).toList();
        Map<String, List<SkillDtos.EffectView>> effects = effectsOf(ids);
        Map<String, List<SkillDtos.SkillBuffView>> buffs = buffsOf(ids);
        Map<String, List<SkillDtos.SkillCostView>> costs = costsOf(ids);
        Map<String, SkillDtos.SkillView> views = new HashMap<>();
        for (SkillEntity skill : skills) {
            views.put(skill.getSkillId(), SkillDtos.SkillView.of(skill,
                    costs.getOrDefault(skill.getSkillId(), List.of()),
                    effects.getOrDefault(skill.getSkillId(), List.of()),
                    buffs.getOrDefault(skill.getSkillId(), List.of())));
        }
        return views;
    }

    // ---------- 写 ----------

    /**
     * 建技能定义（`SHOP_OR_ADMIN`）。新建恒 `status = ENABLED`；主键由服务端生成；
     * **创建者归属 = 调用者**（接口契约 §68.3）。
     *
     * `creatorId` 只由控制器从令牌取（{@code CurrentUser.id()}）；请求体 `SaveSkillRequest` 里没有
     * 这一项，所以库里这一列永远来自服务端。
     */
    @Transactional
    public SkillDtos.SkillView create(String creatorId, SkillDtos.SaveSkillRequest request) {
        ValidSkill valid = validate(request);
        LocalDateTime now = LocalDateTime.now();

        SkillEntity skill = SkillEntity.create(UserService.newId(), creatorId, now);
        apply(skill, valid);
        // 新定义从「启用」起步：停用是管理员显式动作（/disable），不是默认值
        skill.setStatus(SkillStatuses.ENABLED);
        skillRepository.save(skill);

        replaceEffects(skill.getSkillId(), valid.effects(), now);
        replaceBuffs(skill.getSkillId(), valid.buffs(), now);
        replaceCosts(skill.getSkillId(), valid.costs(), now);
        return viewOf(skill);
    }

    /**
     * 不指定创建者的建定义签名：`creator_id` 落 **`null`**。
     *
     * 只给**服务端自己的种子 / 夹具**用（`DemoDataSeeder` 建的验收技能就是这种）：
     * 它们建出来的是「平台官方内容」，语义上正是 `creator_id` 为空那一类——
     * 对所有人的卡都能授予（{@code AbilityGroupGate} 对空归属放行），只有管理员能维护。
     * **对外端点一律走 {@link #create(String, SkillDtos.SaveSkillRequest)}**，
     * 那里 `creator_id` 来自令牌；不要拿这个重载当"服务端代建"的入口。
     */
    @Transactional
    public SkillDtos.SkillView create(SkillDtos.SaveSkillRequest request) {
        return create(null, request);
    }

    /**
     * 改技能定义（`SHOP_OR_ADMIN`）。**不含 status**；不存在 → `40423`。
     * PUT 是**整体替换**（可空字段 / `effects` 不传即清空）。
     *
     * 判序（接口契约 §68.3）：不存在 → `40423`；**归属判在字段校验之前**
     * （改别人的东西不该先报参数错）——管理员放行，店家只能改自己创建的，否则 `40302`。
     */
    @Transactional
    public SkillDtos.SkillView update(String skillId, String callerId, boolean admin,
                                      SkillDtos.SaveSkillRequest request) {
        SkillEntity skill = requireOwnedSkill(skillId, callerId, admin);
        ValidSkill valid = validate(request);

        apply(skill, valid);
        skill.setUpdatedAt(LocalDateTime.now());
        skillRepository.save(skill);

        replaceEffects(skillId, valid.effects(), skill.getUpdatedAt());
        replaceBuffs(skillId, valid.buffs(), skill.getUpdatedAt());
        replaceCosts(skillId, valid.costs(), skill.getUpdatedAt());
        return viewOf(skill);
    }

    /** 启用（`SHOP_OR_ADMIN`，幂等）。归属判定同 {@link #update}。 */
    @Transactional
    public SkillDtos.SkillView enable(String skillId, String callerId, boolean admin) {
        return setStatus(skillId, callerId, admin, SkillStatuses.ENABLED);
    }

    /** 停用（`SHOP_OR_ADMIN`，幂等）：停用 = 不再是新授予 / 新装配的来源，不是删除（§36.1）。 */
    @Transactional
    public SkillDtos.SkillView disable(String skillId, String callerId, boolean admin) {
        return setStatus(skillId, callerId, admin, SkillStatuses.DISABLED);
    }

    private SkillDtos.SkillView setStatus(String skillId, String callerId, boolean admin,
                                          String status) {
        SkillEntity skill = requireOwnedSkill(skillId, callerId, admin);
        skill.setStatus(status);
        skill.setUpdatedAt(LocalDateTime.now());
        skillRepository.save(skill);
        return viewOf(skill);
    }

    /**
     * 取技能并断言**当前调用者能维护它**（接口契约 §68.3 / 业务规则契约 §26 R1）：
     * 管理员放行；店家要求 `creator_id` 非空且等于调用者，否则 `40302`。
     *
     * `creator_id` 为空的历史技能对店家一律 `40302`——空**不是**「公共技能」，只有管理员能维护。
     * 判序：先 {@link #requireSkill}（`40423`），再判归属，所以「不存在」永远报 `40423`。
     */
    private SkillEntity requireOwnedSkill(String skillId, String callerId, boolean admin) {
        SkillEntity skill = requireSkill(skillId);
        if (admin) {
            return skill;
        }
        if (skill.getCreatorId() == null || !skill.getCreatorId().equals(callerId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return skill;
    }

    /**
     * 算出「调用者可见的创建者 id 集合」（接口契约 §68.4 的表，逐条都是判据）：
     *
     * | 调用者 | 可见 |
     * |---|---|
     * | 管理员 | 全部（`null` 表示不过滤） |
     * | 店家（`group_id` 非空） | 自己 ∪ `creator_id is null` ∪ 同组店家创建的 |
     * | 店家（`group_id` 为空） | 自己 ∪ `creator_id is null` ∪ 无组店家创建的 |
     * | 玩家（`group_id` 非空） | `creator_id is null` ∪ 本组店家创建的 |
     * | 玩家（`group_id` 为空） | `creator_id is null` ∪ 无组店家创建的 |
     *
     * **表外的一条必要补充**：表里只写了 `creator_id is null`，但管理员**现在**新建的定义
     * 归属是本管理员自己的 `user_id`（§68.3：新建时 `creator_id` = 调用者，管理员也照此），
     * 只有历史行才是空。而「管理员建的内容是平台官方内容、对所有人可用」是
     * 业务规则契约 §26 R3 的明文口径（判组闸时管理员建的定义对任何卡都放行）——
     * 读侧若不把管理员账号的 id 算进可见集合，店家 / 玩家就会**看不到**刚由管理员建的定义，
     * 与「官方内容」自相矛盾。所以这里额外并上**全部管理员账号**的 id。
     *
     * 组判定沿项目口径（与 {@code AbilityGroupGate} 同一条）：**两侧都 NULL 视为同组**，
     * 只有一侧 NULL 是不同组（NULL 不是通配符）。账号物理缺失按「无组」处理——那是脏数据，
     * 不该把一条**存在**的定义打成 500。
     *
     * 为什么一次取出全量店家 / 管理员账号再内存过滤：账号规模小，`group_id` 上没有组合索引，
     * 这样比逐定义 join 用户表直白（与 {@code ItemPriceService#activeShopIdsOfPlayer} 同一条理由）。
     */
    private VisibleCreators visibleCreators(String callerId, boolean admin) {
        if (admin) {
            return new VisibleCreators(true, null);
        }
        UserEntity caller = userService.findByIdOrNull(callerId);
        String callerGroup = caller == null ? null : blankToNull(caller.getGroupId());
        // 「能查处停用项」= 店家或管理员（接口契约 §68.3）；管理员上面已经返回了
        boolean canManage = caller != null && Roles.SHOP.equals(caller.getUserType());

        Set<String> creatorIds = new HashSet<>();
        // `null` 恒可见：历史定义 / 平台官方内容
        creatorIds.add(null);
        // 管理员建的定义（`creator_id` = 管理员自己的 id）同样是平台官方内容，对所有人可见
        for (UserEntity owner : userRepository.findByUserTypeInOrderByCreatedAtDesc(
                List.of(Roles.ADMIN))) {
            creatorIds.add(owner.getUserId());
        }
        // 本组店家创建的；店家自己恒在 SHOP 列表里且「自己与自己同组」，
        // 所以「自己创建的」由同一份集合覆盖——多写一支会让人以为那是另一条规则。
        for (UserEntity shop : userRepository.findByUserTypeInOrderByCreatedAtDesc(
                List.of(Roles.SHOP))) {
            if (sameGroup(callerGroup, blankToNull(shop.getGroupId()))) {
                creatorIds.add(shop.getUserId());
            }
        }
        return new VisibleCreators(canManage, creatorIds);
    }

    /** 同组判定：**两侧都 NULL 视为同组**，只有一侧 NULL 是不同组（沿项目口径）。 */
    private static boolean sameGroup(String groupA, String groupB) {
        if (groupA == null && groupB == null) {
            return true;
        }
        return groupA != null && groupA.equals(groupB);
    }

    /** 单条视图（带 effects 与 buffs）：详情 / 写接口回显 / 启停回显都走它，保证形状只有一处定义。 */
    private SkillDtos.SkillView viewOf(SkillEntity skill) {
        List<String> ids = List.of(skill.getSkillId());
        List<SkillDtos.EffectView> effects = effectsOf(ids)
                .getOrDefault(skill.getSkillId(), List.of());
        List<SkillDtos.SkillBuffView> buffs = buffsOf(ids)
                .getOrDefault(skill.getSkillId(), List.of());
        List<SkillDtos.SkillCostView> costs = costsOf(ids)
                .getOrDefault(skill.getSkillId(), List.of());
        return SkillDtos.SkillView.of(skill, costs, effects, buffs);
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

    /** 校验并按契约顺序整理成值对象（**只判不改**）；顺序见类注释第 1–12 条、第 10.5 条与第 11.5 条。 */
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
        requireDictItem(DICT_TYPE_SKILL_TYPE, skillType, "skillType");

        // 6. 技能基础伤害（契约 §107）：可选、缺省 0、0~999
        Integer damageValue = request.damageValue() == null ? 0 : request.damageValue();
        if (damageValue < 0 || damageValue > MAX_DAMAGE_VALUE) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "damageValue 必须在 0 ~ " + MAX_DAMAGE_VALUE + " 之间，当前 " + damageValue);
        }

        // 7. effects
        List<SkillDtos.EffectInput> effects = validateEffects(request.effects());

        // 8. 消耗明细（契约 §39.6）：每条的类型 / 数量 / 物品定位逐条校验
        List<ValidSkillCost> costs = validateCosts(request.costs());

        // 8.5 类型与消耗联动（契约 §107）：被动技能不需要消耗；主动技能必须有至少一条消耗
        if (SKILL_TYPE_PASSIVE.equals(skillType) && !costs.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "被动技能不需要消耗：costs 必须为空（当前 " + costs.size() + " 条）");
        }
        if (!SKILL_TYPE_PASSIVE.equals(skillType) && costs.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "主动技能必须有至少一条消耗（costs 不能为空）");
        }

        // 9. （D53，契约 §39.2 / 校验第 58 条）：增益持续回合 0~99，缺省按 0 读
        Integer buffDurationRounds = request.buffDurationRounds() == null
                ? 0 : request.buffDurationRounds();
        if (buffDurationRounds < 0 || buffDurationRounds > MAX_BUFF_DURATION_ROUNDS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "buffDurationRounds 必须在 0 ~ " + MAX_BUFF_DURATION_ROUNDS
                            + " 之间，当前 " + buffDurationRounds);
        }

        // 9.5 （契约 §128.2 / 业务规则 §75）：冷却时长 0~99，缺省按 0 读（0 = 不冷却、可连续施放）
        Integer cooldownRounds = request.cooldownRounds() == null ? 0 : request.cooldownRounds();
        if (cooldownRounds < 0 || cooldownRounds > MAX_COOLDOWN_ROUNDS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "cooldownRounds 必须在 0 ~ " + MAX_COOLDOWN_ROUNDS
                            + " 之间，当前 " + cooldownRounds);
        }

        // 11. （契约 §59 / 校验第 70 条；契约 §77 / 业务规则 §34）：技能释放距离，
        //     缺省 / 空 → 1，范围 0~99（0 = 只可以作用于自身）
        Integer useRange = request.useRange() == null ? DEFAULT_USE_RANGE : request.useRange();
        if (useRange < MIN_USE_RANGE || useRange > MAX_USE_RANGE) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "useRange 必须在 " + MIN_USE_RANGE + " ~ " + MAX_USE_RANGE
                            + " 之间，当前 " + useRange);
        }

        // 11.5 （契约 §76.2 / 业务规则 §33 R1）：作用距离，缺省 / 空 → 0，范围 0~99
        Integer effectRange = request.effectRange() == null
                ? DEFAULT_EFFECT_RANGE : request.effectRange();
        if (effectRange < MIN_EFFECT_RANGE || effectRange > MAX_EFFECT_RANGE) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "effectRange 必须在 " + MIN_EFFECT_RANGE + " ~ " + MAX_EFFECT_RANGE
                            + " 之间，当前 " + effectRange);
        }

        // 11.6 （契约 §109 / 业务规则 §61）：技能范围类型。可选；不传 = 按作用距离推断
        // （0 → 单体、> 0 → 范围），这样契约 §109 之前的调用方与历史夹具不必逐处改。
        // 单体技能的作用距离只能为 0——这是单体与范围的第一条硬约束。
        String rangeType = blankToNull(request.rangeType());
        if (rangeType == null) {
            rangeType = effectRange > 0 ? RANGE_AREA : RANGE_SINGLE;
        } else {
            requireDictItem(DICT_TYPE_SKILL_RANGE, rangeType, "rangeType");
            if (RANGE_SINGLE.equals(rangeType) && effectRange > 0) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "单体技能的作用距离只能为 0，当前 " + effectRange
                                + "（要范围效果请把范围类型改为 AREA）");
            }
        }

        // 12. 技能图标可选、≤ 500，超长 → 40000（默认素材通用规则 §25 R5）
        assertTextWithinLimit(request.iconUrl(), MAX_ICON_URL_LENGTH, "iconUrl");

        // 13. 增减益行（批次 81，契约 §78.2 判序表 1~10）
        List<ValidSkillBuff> buffs = validateBuffRows(request.buffs(), skillType);

        return new ValidSkill(skillName, request.skillDesc(), skillType, damageValue,
                request.effectDesc(), request.costDesc(), costs, buffDurationRounds, cooldownRounds,
                // 10. （契约 §52.2 / 校验第 68 条）：必然先手，缺省按 0 读，只收 0 / 1
                validateFirstStrike(request.firstStrike()),
                // 10.5 （契约 §75.3 / 业务规则 §32 R4）：复活效果，缺省按 0 读，只收 0 / 1
                validateReviveEffect(request.reviveEffect()),
                useRange,
                effectRange,
                rangeType,
                // 12. 图标地址原样落库（空白也原样留着，等读侧解析成默认图标，§25 R3）。
                // 这里**不**把空白归一成 null：`T_SKILL.icon_url` 存的就是"用户填了什么"，
                // 空串与 null 在读侧同义（DefaultAssets.skillIconUrl 的 hasText 一并覆盖），
                // 多一次归一化只是让"库里到底是什么"多一种形态。
                request.iconUrl(), effects, buffs);
    }

    /**
     * `firstStrike` 的归一化 + 范围校验（契约 §52.2 / 应用层校验第 68 条）：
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
     * `reviveEffect` 的归一化 + 范围校验（契约 §75.3 / 业务规则 §32 R4）：
     * **缺省（`null`）= 0**（不拥有复活效果），只收 0 / 1；其它值 → `40000`。
     *
     * 与 {@link #validateFirstStrike} 同形：这是「布尔语义的属性列」，缺省按 0 读，
     * 落库也归一成 0 / 1，前端不必把 `null` 与 0 当两种「没有复活效果」。
     */
    private static int validateReviveEffect(Integer reviveEffect) {
        int value = reviveEffect == null ? 0 : reviveEffect;
        if (value != 0 && value != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "reviveEffect 只接受 0 或 1");
        }
        return value;
    }

    /**
     * 消耗明细的统一校验（契约 §39.6；顺序本身是判据）：
     *
     * 1. 行数 ≤ 20 → `40000`；`null` / 空数组 = 不消耗（合法）；
     * 2. `costType` 必填且取字典 {@code SKILL_COST_TYPE} 的启用码值；
     * 3. `costAmount` 必填：`FIXED` 1~999；`PERCENT` 1~100，且只有生命值 / 精神值允许；
     * 4. `ITEM` 类型：`itemId` / `itemType` **二选一**——`itemId` 必须是存在的物品，
     *    `itemType` 必须是字典 {@code ITEM_TYPE} 的启用码值；其它类型**不得**带这两项；
     * 5. 同一 `(costType, itemId, itemType)` 不能出现两次；
     * 6. **不允许只消耗物品**（契约 §112 / 批次 119）：出现 `ITEM` 行时，必须同时有至少一条非 `ITEM` 消耗。
     */
    private List<ValidSkillCost> validateCosts(List<SkillDtos.SaveSkillCostItem> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        if (rows.size() > MAX_COST_ROWS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "costs 行数不能超过 " + MAX_COST_ROWS + "，当前 " + rows.size());
        }
        List<ValidSkillCost> checked = new ArrayList<>(rows.size());
        Set<String> seen = new HashSet<>();
        for (SkillDtos.SaveSkillCostItem row : rows) {
            if (row == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "costs 里不能有 null 项");
            }
            String costType = blankToNull(row.costType());
            if (costType == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "costs[].costType 必填");
            }
            requireDictItem(DICT_TYPE_SKILL_COST, costType, "costs[].costType");

            Integer amount = row.costAmount();
            if (amount == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "costs[].costAmount 必填");
            }
            String amountMode = blankToNull(row.amountMode());
            if (amountMode == null) {
                amountMode = COST_MODE_FIXED;
            }
            dictService.requireCode(DICT_TYPE_SKILL_COST_MODE, amountMode, "costs[].amountMode");
            boolean percent = COST_MODE_PERCENT.equals(amountMode);
            if (percent && !COST_TYPE_HEALTH.equals(costType) && !COST_TYPE_SPIRIT.equals(costType)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "只有生命值 / 精神值允许按上限比例消耗，当前类型 " + costType);
            }
            int maxAmount = percent ? 100 : MAX_COST_AMOUNT;
            if (amount < MIN_COST_AMOUNT || amount > maxAmount) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "costs[].costAmount 必须在 " + MIN_COST_AMOUNT + ".." + maxAmount
                                + " 之间（" + amountMode + "），当前 " + amount);
            }

            String itemId = blankToNull(row.itemId());
            String itemType = blankToNull(row.itemType());
            if (COST_TYPE_ITEM.equals(costType)) {
                if ((itemId == null) == (itemType == null)) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "物品消耗必须且只能指定「具体物品（itemId）」或「物品类型（itemType）」之一");
                }
                if (itemId != null && !itemExists(itemId)) {
                    throw new BizException(ErrorCode.PARAM_INVALID, "物品不存在：" + itemId);
                }
                if (itemType != null) {
                    dictService.requireCode(com.flyfish.prd.item.ItemTypes.DICT_TYPE,
                            itemType, "costs[].itemType");
                }
            } else if (itemId != null || itemType != null) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "只有物品消耗（ITEM）才能指定 itemId / itemType，当前类型 " + costType);
            }

            String key = costType + "|" + (itemId == null ? "" : itemId)
                    + "|" + (itemType == null ? "" : itemType);
            if (!seen.add(key)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "costs 里同一消耗类型 + 同一物品不能出现两次：" + costType);
            }
            checked.add(new ValidSkillCost(costType, amount, amountMode, itemId, itemType));
        }
        // （契约 §112 / 批次 119）不允许「只消耗物品」：物品消耗必须伴随至少一条其它类型消耗。
        // 判在逐行校验之后：形状 / 字典 / 数量 / 物品存在性先报，最后才报这条组合规则。
        boolean hasItem = checked.stream().anyMatch(cost -> COST_TYPE_ITEM.equals(cost.costType()));
        boolean hasNonItem = checked.stream().anyMatch(cost -> !COST_TYPE_ITEM.equals(cost.costType()));
        if (hasItem && !hasNonItem) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "技能消耗不能只有物品：有物品消耗时必须同时有至少一条其它类型消耗（生命值 / 精神值 / 职业点 / 心灵点 / 体力点）");
        }
        return checked;
    }

    /** 物品定义是否存在（只用于保存时拦下打错的 itemId）。 */
    private boolean itemExists(String itemId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_item where item_id = ?", Integer.class, itemId);
        return count != null && count > 0;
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

    /**
     * 增减益行的统一校验（批次 81，契约 §78.2 判序表 1~10；**判序即优先级**）。
     *
     * 分档而不是逐行判：同一档的规则对**所有行**都过一遍才进下一档，这样
     * 「第 3 行定义停用、第 5 行定义不存在」报的是「不存在」（档 3 先于档 4），
     * 与契约表里的先后一致；行内字段（buffId / 重复行）在档 2 就判掉。
     */
    private List<ValidSkillBuff> validateBuffRows(List<SkillDtos.SaveSkillBuffItem> rows,
                                                  String skillType) {
        // 1. 行数 ≤ 50（契约 §78.2 判序第 1 条）
        if (rows != null && rows.size() > MAX_BUFF_ROWS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "buffs 行数不能超过 " + MAX_BUFF_ROWS + "，当前 " + rows.size());
        }
        if (rows == null || rows.isEmpty()) {
            // 不传 / null = 空数组 = 清空全部行（契约 §78.2：PUT 整体替换）
            return List.of();
        }

        // 2. 行内 buffId 必填；targetType 缺省 SELF；同一 (buffId,targetType) 不能重复
        //    （唯一键 uq_t_skill_buff 的服务层前置拦截，落库时撞约束会变成 500）
        List<NormalizedSkillBuff> normalized = new ArrayList<>(rows.size());
        Set<String> seen = new HashSet<>();
        for (SkillDtos.SaveSkillBuffItem row : rows) {
            if (row == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "buffs 里不能有 null 项");
            }
            String buffId = blankToNull(row.buffId());
            if (buffId == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "buffs[].buffId 必填");
            }
            String targetType = blankToNull(row.targetType());
            if (targetType == null) {
                targetType = SkillBuffTargets.SELF;
            }
            if (!seen.add(buffId + "\u0000" + targetType)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "buffs 里同一个增减益 + 作用对象不能出现两次："
                                + buffId + " / " + targetType);
            }
            normalized.add(new NormalizedSkillBuff(buffId, row.durationRounds(), targetType));
        }

        // 3. 增减益定义存在 → 40432（批量取；逐行按输入顺序报第一个不存在的）
        List<String> buffIds = normalized.stream().map(NormalizedSkillBuff::buffId).toList();
        Map<String, BuffEntity> definitions = buffDefinitions(buffIds);
        for (NormalizedSkillBuff row : normalized) {
            if (!definitions.containsKey(row.buffId())) {
                // 写入口只要求「定义存在」，不看调用者可见性（契约 §78.6：技能 / 物品是公共内容）
                throw new BizException(ErrorCode.BUFF_NOT_FOUND, "增减益不存在：" + row.buffId());
            }
        }

        // 4. 增减益定义启用 → 40000（停用的定义不能新挂到技能上，§70.4 第 6 条同一口径）
        for (NormalizedSkillBuff row : normalized) {
            if (!BuffStatuses.ENABLED.equals(definitions.get(row.buffId()).getStatus())) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "增减益未启用，不能挂到技能上：" + row.buffId());
            }
        }

        // 5. targetType 取字典 SKILL_BUFF_TARGET 的启用码值 → 40000
        for (NormalizedSkillBuff row : normalized) {
            dictService.requireCode(SkillBuffTargets.DICT_TYPE, row.targetType(),
                    "buffs[].targetType");
        }

        // 6~8. 作用回合数 + 技能类型联动
        List<ValidSkillBuff> checked = new ArrayList<>(normalized.size());
        for (NormalizedSkillBuff row : normalized) {
            if (SKILL_TYPE_PASSIVE.equals(skillType)) {
                // 7. 被动技能：只允许 SELF；回合数归一为 -1（无限），前端不给输入框，后端不报错
                if (!SkillBuffTargets.SELF.equals(row.targetType())) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "被动技能的增减益行只允许作用对象 = SELF（当前 "
                                    + row.targetType() + "）");
                }
                checked.add(new ValidSkillBuff(row.buffId(), PERMANENT_ROUNDS, row.targetType()));
                continue;
            }
            // 6 / 8. 主动技能：缺省取增减益定义 duration_rounds（空按 1），必须 1~99（-1 不合法）
            int rounds = row.durationRounds() == null
                    ? defaultBuffRounds(definitions.get(row.buffId()))
                    : row.durationRounds();
            if (rounds < MIN_BUFF_ROUNDS || rounds > MAX_BUFF_ROUNDS) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "buffs[].durationRounds 必须在 " + MIN_BUFF_ROUNDS + " ~ "
                                + MAX_BUFF_ROUNDS + " 之间（当前 " + rounds
                                + "）；主动技能不允许无限回合");
            }
            checked.add(new ValidSkillBuff(row.buffId(), rounds, row.targetType()));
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
        skill.setEffectDesc(valid.effectDesc());
        skill.setCostDesc(valid.costDesc());
        skill.setDamageValue(valid.damageValue());
        skill.setBuffDurationRounds(valid.buffDurationRounds());
        skill.setCooldownRounds(valid.cooldownRounds());
        skill.setFirstStrike(valid.firstStrike());
        skill.setReviveEffect(valid.reviveEffect());
        skill.setUseRange(valid.useRange());
        skill.setEffectRange(valid.effectRange());
        skill.setRangeType(valid.rangeType());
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

    /**
     * 整体替换一个技能的增减益行（写 `T_SKILL_BUFF`，契约 §78.2 / 业务规则 §35 R1）。
     *
     * 先删后插：批量 `delete` 是**立即执行**的 DML（`flushAutomatically` 先把事务里未落库的
     * 改动刷出去），不会出现 Hibernate「先插后删」撞 `uq_t_skill_buff` 的顺序问题
     * （与 {@link #replaceEffects} 的 JdbcTemplate 先删后插同一条理由）。
     */
    private void replaceBuffs(String skillId, List<ValidSkillBuff> buffs, LocalDateTime now) {
        skillBuffRepository.deleteAllOfSkill(skillId);
        List<SkillBuffEntity> rows = new ArrayList<>(buffs.size());
        for (ValidSkillBuff buff : buffs) {
            rows.add(SkillBuffEntity.create(UserService.newId(), skillId, buff.buffId(),
                    buff.durationRounds(), buff.targetType(), now));
        }
        skillBuffRepository.saveAll(rows);
    }

    /**
     * 整体替换一个技能的消耗明细（写 `T_SKILL_COST`，契约 §39.6）。
     *
     * 先删后插、同事务；行顺序 = 提交顺序（`sort_no` 从 0 起），读侧按它升序回显。
     */
    private void replaceCosts(String skillId, List<ValidSkillCost> costs, LocalDateTime now) {
        skillCostRepository.deleteAllOfSkill(skillId);
        List<SkillCostEntity> rows = new ArrayList<>(costs.size());
        for (int index = 0; index < costs.size(); index++) {
            ValidSkillCost cost = costs.get(index);
            rows.add(SkillCostEntity.create(UserService.newId(), skillId, cost.costType(),
                    cost.costAmount(), cost.amountMode(), cost.itemId(), cost.itemType(), index, now));
        }
        skillCostRepository.saveAll(rows);
    }

    /**
     * 一次读出若干技能的消耗明细（契约 §39.6：按 `(skill_id, sort_no)` 升序）。
     *
     * 物品名称与消耗行**一次 join 取回**，不做逐行查物品（列表页可能几十个技能）。
     */
    private Map<String, List<SkillDtos.SkillCostView>> costsOf(Collection<String> skillIds) {
        if (skillIds.isEmpty()) {
            return Map.of();
        }
        List<SkillCostEntity> rows = skillCostRepository
                .findBySkillIdInOrderBySkillIdAscSortNoAscSkillCostIdAsc(skillIds);
        if (rows.isEmpty()) {
            return Map.of();
        }
        Set<String> itemIds = new HashSet<>();
        for (SkillCostEntity row : rows) {
            if (row.getItemId() != null) {
                itemIds.add(row.getItemId());
            }
        }
        Map<String, String> itemNames = itemNames(itemIds);
        Map<String, List<SkillDtos.SkillCostView>> bySkill = new HashMap<>();
        for (SkillCostEntity row : rows) {
            bySkill.computeIfAbsent(row.getSkillId(), key -> new ArrayList<>())
                    .add(new SkillDtos.SkillCostView(
                            row.getSkillCostId(), row.getCostType(), row.getCostAmount(),
                            row.getAmountMode(),
                            row.getItemId(),
                            row.getItemId() == null ? null : itemNames.get(row.getItemId()),
                            row.getItemType(), row.getSortNo()));
        }
        return bySkill;
    }

    /** 一批物品 id 的名称（物品被外力删除时缺省回落成 `null`，不把列表打成 500）。 */
    private Map<String, String> itemNames(Collection<String> itemIds) {
        if (itemIds.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(itemIds.size(), "?"));
        Map<String, String> names = new HashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "select item_id, item_name from public.t_item where item_id in ("
                        + placeholders + ")",
                itemIds.toArray())) {
            names.put((String) row.get("item_id"), (String) row.get("item_name"));
        }
        return names;
    }

    /**
     * 一次读出若干技能的增减益行视图（契约 §78.2：按 **`buffId` 升序**）。
     *
     * 定义 / 效果行 / 字典标签各取一批（**不做 N+1**）：列表页可能几十个技能，逐行查定义就是
     * 几十次往返。定义被外力删除（无外键，脏数据）时回显 `null` 名称与空效果，不把整张列表打成 500
     * （与 `BuffDtos.BuffView` 对历史定义的处理方向一致）。
     */
    private Map<String, List<SkillDtos.SkillBuffView>> buffsOf(Collection<String> skillIds) {
        if (skillIds.isEmpty()) {
            return Map.of();
        }
        List<SkillBuffEntity> rows = skillBuffRepository
                .findBySkillIdInOrderBySkillIdAscBuffIdAscTargetTypeAsc(skillIds);
        if (rows.isEmpty()) {
            return Map.of();
        }
        Map<String, BuffEntity> definitions = buffDefinitions(rows.stream()
                .map(SkillBuffEntity::getBuffId)
                .filter(buffId -> buffId != null)
                .toList());
        Map<String, List<BuffDtos.BuffEffectView>> effects = effectsByBuff(definitions.keySet());
        Map<String, String> categoryLabels = buffVisibility.categoryLabels();
        Map<String, String> targetLabels = dictLabels(SkillBuffTargets.DICT_TYPE);

        Map<String, List<SkillDtos.SkillBuffView>> bySkill = new HashMap<>();
        for (SkillBuffEntity row : rows) {
            BuffEntity definition = row.getBuffId() == null
                    ? null : definitions.get(row.getBuffId());
            String category = definition == null ? null : definition.getBuffCategory();
            bySkill.computeIfAbsent(row.getSkillId(), key -> new ArrayList<>())
                    .add(new SkillDtos.SkillBuffView(
                            row.getBuffId(),
                            definition == null ? null : definition.getBuffName(),
                            category,
                            labelOf(categoryLabels, category),
                            row.getDurationRounds(),
                            row.getTargetType(),
                            labelOf(targetLabels, row.getTargetType()),
                            row.getBuffId() == null
                                    ? List.of()
                                    : effects.getOrDefault(row.getBuffId(), List.of())));
        }
        return bySkill;
    }

    /** 一次取一批增减益定义（校验判序 3 / 4 与读侧共用；批量读，不做 N+1）。 */
    private Map<String, BuffEntity> buffDefinitions(Collection<String> buffIds) {
        Map<String, BuffEntity> definitions = new HashMap<>();
        if (!buffIds.isEmpty()) {
            buffRepository.findAllById(new LinkedHashSet<>(buffIds))
                    .forEach(buff -> definitions.put(buff.getBuffId(), buff));
        }
        return definitions;
    }

    /** 一批增减益定义的效果行（按 `(effectTarget, attrCode)` 升序；调用方按 `buffId` 分组）。 */
    private Map<String, List<BuffDtos.BuffEffectView>> effectsByBuff(Collection<String> buffIds) {
        if (buffIds.isEmpty()) {
            return Map.of();
        }
        Map<String, List<BuffDtos.BuffEffectView>> byBuff = new HashMap<>();
        for (BuffEffectEntity effect : buffEffectRepository
                .findByBuffIdInOrderByBuffIdAscEffectTargetAscAttrCodeAsc(buffIds)) {
            byBuff.computeIfAbsent(effect.getBuffId(), key -> new ArrayList<>())
                    .add(new BuffDtos.BuffEffectView(effect.getEffectTarget(),
                            effect.getAttrCode(), effect.getEffectValue()));
        }
        return byBuff;
    }

    /**
     * 行的 `durationRounds` 缺省值：取增减益定义的 `T_BUFF.duration_rounds`
     * （**空按 1 读**，契约 §78.2 判序第 6 条）。
     */
    private static int defaultBuffRounds(BuffEntity definition) {
        Integer rounds = definition == null ? null : definition.getDurationRounds();
        return rounds == null ? DEFAULT_BUFF_ROUNDS : rounds;
    }

    /** 字典码值 → 中文标签（只出启用项；一次取全类型，不逐行查）。 */
    private Map<String, String> dictLabels(String dictType) {
        Map<String, String> labels = new HashMap<>();
        for (DictDtos.DictItemView item : dictService.listByType(dictType)) {
            if (item.itemCode() != null) {
                labels.put(item.itemCode(), item.itemLabel());
            }
        }
        return labels;
    }

    /** 取标签；取不到回落成码值本身（历史定义不该因为字典改动而变成空白标签）。 */
    private static String labelOf(Map<String, String> labels, String code) {
        if (code == null) {
            return null;
        }
        String label = labels.get(code);
        return label == null ? code : label;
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

    /**
     * 列表的 `status` 过滤口径（见 {@link #list}）。
     *
     * @param canManage 能不能查停用项（店家 / 管理员），不是「是不是管理员」——
     *                  接口契约 §68.3 把 `?status=DISABLED` 由「仅管理员」放宽到 `SHOP_OR_ADMIN`，
     *                  玩家仍 `40300`
     */
    private static String resolveListStatus(String status, boolean canManage) {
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
        if (SkillStatuses.DISABLED.equals(requested) && !canManage) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "只有店家或管理员能查看停用的技能定义");
        }
        return requested;
    }

    /**
     * 一次调用者能看到的定义集合（接口契约 §68.4）。
     *
     * @param canManage 能不能查停用项（店家 / 管理员）；玩家传 `status=DISABLED` → `40300`
     * @param creatorIds 可见的创建者 id 集合，`null` 元素代表「历史行 / 平台官方内容」；
     *                   **`null` 整个字段 = 不过滤**（管理员看全部）
     */
    private record VisibleCreators(boolean canManage, Set<String> creatorIds) {

        /** 这条定义（按 `creator_id`）在不在可见范围内。 */
        boolean covers(String creatorId) {
            return creatorIds == null || creatorIds.contains(creatorId);
        }
    }

    /** 校验通过的技能字段（不可变）。 */
    private record ValidSkill(
            String skillName,
            String skillDesc,
            String skillType,
            Integer damageValue,
            String effectDesc,
            String costDesc,
            List<ValidSkillCost> costs,
            Integer buffDurationRounds,
            Integer cooldownRounds,
            int firstStrike,
            int reviveEffect,
            Integer useRange,
            Integer effectRange,
            String rangeType,
            String iconUrl,
            List<SkillDtos.EffectInput> effects,
            List<ValidSkillBuff> buffs) {
    }

    /** 校验通过的增减益行（`durationRounds` 已按技能类型归一：被动行恒 `-1`）。 */
    private record ValidSkillBuff(String buffId, int durationRounds, String targetType) {
    }

    /** 增减益行校验的中间态：缺省值（targetType 等）已补齐、取值尚未校验。 */
    private record NormalizedSkillBuff(String buffId, Integer durationRounds, String targetType) {
    }

    /** 校验通过的一条消耗（`itemId` / `itemType` 已按类型归一为 null 或值）。 */
    private record ValidSkillCost(String costType, Integer costAmount, String amountMode,
                                  String itemId, String itemType) {
    }

    /** 属性子表的一行（只取读响应要用的三列）。 */
    private record EffectRow(String ownerId, String attrCode, Integer numValue) {
    }
}

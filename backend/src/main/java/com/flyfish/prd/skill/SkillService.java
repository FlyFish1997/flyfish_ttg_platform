package com.flyfish.prd.skill;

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
 * 6. `skillLevel` 必填、≥ 1，上限取该类型字典项的 `num_value`（为空 = 不限，校验第 51 条）；
 * 7. `effects`：`attrCode` 取字典 {@code CHAR_ATTR}、`numValue` 必填、同一 `attrCode` 不许重复；
 * 8. 消耗两字段联动：`costPointType` 空 → `costAmount` 必须为 0（或空）；
 *    非空 → 必须是字典 {@code POINT_TYPE} 启用码值且 `costAmount` 1~999；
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

    /** 消耗点数上限：契约 §36.2 / §36.4。 */
    private static final int MIN_COST_AMOUNT = 1;
    private static final int MAX_COST_AMOUNT = 999;

    /** 增益持续回合上限（契约 §39.2：`buff_duration_rounds` 0~99）。 */
    private static final int MAX_BUFF_DURATION_ROUNDS = 99;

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

    /** 消耗点数类型的字典编码：`costPointType` 非空时必须取它的启用码值（§36.2）。 */
    private static final String DICT_TYPE_POINT_TYPE = "POINT_TYPE";

    private final SkillRepository skillRepository;
    private final DictService dictService;
    private final JdbcTemplate jdbc;
    private final UserService userService;
    private final UserRepository userRepository;

    public SkillService(SkillRepository skillRepository, DictService dictService,
                        JdbcTemplate jdbc, UserService userService,
                        UserRepository userRepository) {
        this.skillRepository = skillRepository;
        this.dictService = dictService;
        this.jdbc = jdbc;
        this.userService = userService;
        this.userRepository = userRepository;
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
        Map<String, List<SkillDtos.EffectView>> effects = effectsOf(
                skills.stream().map(SkillEntity::getSkillId).toList());
        return skills.stream()
                .map(skill -> SkillDtos.SkillView.of(skill,
                        effects.getOrDefault(skill.getSkillId(), List.of())))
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
        Map<String, List<SkillDtos.EffectView>> effects = effectsOf(
                skills.stream().map(SkillEntity::getSkillId).toList());
        return skills.stream()
                .map(skill -> SkillDtos.SkillView.of(skill,
                        effects.getOrDefault(skill.getSkillId(), List.of())))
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

        // 9. （D53，契约 §39.2 / 校验第 58 条）：增益持续回合 0~99，缺省按 0 读
        Integer buffDurationRounds = request.buffDurationRounds() == null
                ? 0 : request.buffDurationRounds();
        if (buffDurationRounds < 0 || buffDurationRounds > MAX_BUFF_DURATION_ROUNDS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "buffDurationRounds 必须在 0 ~ " + MAX_BUFF_DURATION_ROUNDS
                            + " 之间，当前 " + buffDurationRounds);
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

        // 12. 技能图标可选、≤ 500，超长 → 40000（默认素材通用规则 §25 R5）
        assertTextWithinLimit(request.iconUrl(), MAX_ICON_URL_LENGTH, "iconUrl");

        return new ValidSkill(skillName, request.skillDesc(), skillType, skillLevel,
                request.effectDesc(), request.costDesc(), cost.costPointType(),
                cost.costAmount(), buffDurationRounds,
                // 10. （契约 §52.2 / 校验第 68 条）：必然先手，缺省按 0 读，只收 0 / 1
                validateFirstStrike(request.firstStrike()),
                // 10.5 （契约 §75.3 / 业务规则 §32 R4）：复活效果，缺省按 0 读，只收 0 / 1
                validateReviveEffect(request.reviveEffect()),
                useRange,
                effectRange,
                // 12. 图标地址原样落库（空白也原样留着，等读侧解析成默认图标，§25 R3）。
                // 这里**不**把空白归一成 null：`T_SKILL.icon_url` 存的就是"用户填了什么"，
                // 空串与 null 在读侧同义（DefaultAssets.skillIconUrl 的 hasText 一并覆盖），
                // 多一次归一化只是让"库里到底是什么"多一种形态。
                request.iconUrl(), effects);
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
        skill.setReviveEffect(valid.reviveEffect());
        skill.setUseRange(valid.useRange());
        skill.setEffectRange(valid.effectRange());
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
            Integer skillLevel,
            String effectDesc,
            String costDesc,
            String costPointType,
            Integer costAmount,
            Integer buffDurationRounds,
            int firstStrike,
            int reviveEffect,
            Integer useRange,
            Integer effectRange,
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

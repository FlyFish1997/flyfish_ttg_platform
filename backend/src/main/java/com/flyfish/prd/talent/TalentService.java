package com.flyfish.prd.talent;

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
 * 天赋定义（`T_TALENT`，契约 §36）。**全局库**：登录用户可读，写入口是店家 / 管理员。
 *
 * ## 归属与写权限（接口契约 §68.3 / 业务规则契约 §26 R1、R2）
 *
 * 权限分两层：角色由 {@code TalentController} 的 {@code @PreAuthorize} 判（`SHOP_OR_ADMIN`），
 * 归属（`T_TALENT.creator_id`）由本类判（{@link #update} / {@link #enable} / {@link #disable}
 * 走 {@link #requireOwnedTalent}）。口径与物品定义（§53.3）同形，差别只有一处：
 * 物品的 `POST` 也判「创建者 = 调用者」，而新建时没有归属可判，所以这里只做「服务端填归属」。
 *
 * `creator_id` 只决定**谁能维护**，不决定「谁能用」——后者看组（§26 R3 / R4，判定在
 * {@link com.flyfish.prd.ability.AbilityGroupGate}）。两者不互相推导（§26 R2）。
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
    private final UserService userService;
    private final UserRepository userRepository;

    public TalentService(TalentRepository talentRepository, DictService dictService,
                         JdbcTemplate jdbc, UserService userService,
                         UserRepository userRepository) {
        this.talentRepository = talentRepository;
        this.dictService = dictService;
        this.jdbc = jdbc;
        this.userService = userService;
        this.userRepository = userRepository;
    }

    // ---------- 读 ----------

    /**
     * 列表：**默认只出启用项**；店家 / 管理员可显式查停用项（接口契约 §68.3）。
     *
     * `status = DISABLED` 是**店家 / 管理员专属**：玩家传它 → `40300`（不静默忽略——
     * 静默忽略会把权限问题伪装成数据问题，与物品 / 种族 / 职业定义同一条口径）。
     * 可见范围按组过滤，口径见 {@link #visibleCreators}。每条都带 `effects`（批量读，不做 N+1）。
     */
    @Transactional(readOnly = true)
    public List<TalentDtos.TalentView> list(String status, String callerId, boolean admin) {
        VisibleCreators visible = visibleCreators(callerId, admin);
        String statusFilter = resolveListStatus(status, visible.canManage());
        List<TalentEntity> talents = talentRepository
                .findByStatusOrderByCreatedAtDescTalentIdAsc(statusFilter).stream()
                .filter(talent -> visible.covers(talent.getCreatorId()))
                .toList();
        Map<String, List<TalentDtos.EffectView>> effects = effectsOf(
                talents.stream().map(TalentEntity::getTalentId).toList());
        return talents.stream()
                .map(talent -> TalentDtos.TalentView.of(talent,
                        effects.getOrDefault(talent.getTalentId(), List.of())))
                .toList();
    }

    /**
     * 不指定调用者的列表（**不过滤可见范围**，`status=DISABLED` 仍按 `admin` 判）：
     * 只给演示种子 / 验收夹具这类「服务端自己读全量」的场景用（它们传 `admin = true`）。
     *
     * 保留这个重载而不是去改那些调用点：语义上要的正是「管理员视角的全量」。
     * **不要**把它当成 `list(status, null, admin)` 的简写——那样会落进「无组调用者」那一支，
     * 把管理员与别组的定义全过滤掉。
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

    /**
     * 详情（**任意状态**都可读，契约 §36.3）；不存在 → `40422`。
     *
     * 这个无调用者版本**不过滤可见范围**：它是定义层的内部入口（写接口回显、角色卡能力面板、
     * 自带清单、施放校验），历史行必须能按 id 取到（接口契约 §68.4 末条）。
     * 对外的 `GET /api/talents/{id}` 走 {@link #detail(String, String, boolean)}。
     */
    @Transactional(readOnly = true)
    public TalentDtos.TalentView detail(String talentId) {
        return viewOf(requireTalent(talentId));
    }

    /**
     * 对外详情：**不存在或不在可见范围内都是 `40422`**（接口契约 §68.4：不区分「不存在」与「不可见」，
     * 沿全项目「不可见即 404」判法）。
     */
    @Transactional(readOnly = true)
    public TalentDtos.TalentView detail(String talentId, String callerId, boolean admin) {
        TalentEntity talent = requireTalent(talentId);
        if (!visibleCreators(callerId, admin).covers(talent.getCreatorId())) {
            throw new BizException(ErrorCode.TALENT_NOT_FOUND);
        }
        return viewOf(talent);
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

    /**
     * 建天赋定义（`SHOP_OR_ADMIN`）。新建恒 `status = ENABLED`；主键由服务端生成；
     * **创建者归属 = 调用者**（接口契约 §68.3）。
     *
     * `creatorId` 只由控制器从令牌取（{@code CurrentUser.id()}）；请求体 `SaveTalentRequest` 里没有
     * 这一项，所以库里这一列永远来自服务端。
     */
    @Transactional
    public TalentDtos.TalentView create(String creatorId, TalentDtos.SaveTalentRequest request) {
        ValidTalent valid = validate(request);
        LocalDateTime now = LocalDateTime.now();

        TalentEntity talent = TalentEntity.create(UserService.newId(), creatorId, now);
        apply(talent, valid);
        // 新定义从「启用」起步：停用是管理员显式动作（/disable），不是默认值
        talent.setStatus(TalentStatuses.ENABLED);
        talentRepository.save(talent);

        replaceEffects(talent.getTalentId(), valid.effects(), now);
        return viewOf(talent);
    }

    /**
     * 不指定创建者的建定义签名：`creator_id` 落 **`null`**。
     *
     * 只给**服务端自己的种子 / 夹具**用（`DemoDataSeeder` 建的验收天赋就是这种）：
     * 它们建出来的是「平台官方内容」，语义上正是 `creator_id` 为空那一类——
     * 对所有人的卡都能授予（{@code AbilityGroupGate} 对空归属放行），只有管理员能维护。
     * **对外端点一律走 {@link #create(String, TalentDtos.SaveTalentRequest)}**，
     * 那里 `creator_id` 来自令牌；不要拿这个重载当"服务端代建"的入口。
     */
    @Transactional
    public TalentDtos.TalentView create(TalentDtos.SaveTalentRequest request) {
        return create(null, request);
    }

    /**
     * 改天赋定义（`SHOP_OR_ADMIN`）。**不含 status**（启停是独立端点）；不存在 → `40422`。
     *
     * PUT 是**整体替换**（契约 §36.3）：可空字段不传即清空，`effects` 不传即清空。
     * 判序：先定位 + 判归属，再校验字段——404 优先于 400（「这条已经不在了」比「名称不合法」
     * 更该先报），归属（`40302`）也优先于字段校验（「改别人的东西不该先报参数错」）。
     */
    @Transactional
    public TalentDtos.TalentView update(String talentId, String callerId, boolean admin,
                                        TalentDtos.SaveTalentRequest request) {
        TalentEntity talent = requireOwnedTalent(talentId, callerId, admin);
        ValidTalent valid = validate(request);

        apply(talent, valid);
        talent.setUpdatedAt(LocalDateTime.now());
        talentRepository.save(talent);

        replaceEffects(talentId, valid.effects(), talent.getUpdatedAt());
        return viewOf(talent);
    }

    /** 启用（`SHOP_OR_ADMIN`，幂等）：重复启用不报错，只把状态写回 `ENABLED`。归属判定同 {@link #update}。 */
    @Transactional
    public TalentDtos.TalentView enable(String talentId, String callerId, boolean admin) {
        return setStatus(talentId, callerId, admin, TalentStatuses.ENABLED);
    }

    /** 停用（`SHOP_OR_ADMIN`，幂等）：停用 = 不再是新授予的来源，不是删除（§36.1 不提供删除）。 */
    @Transactional
    public TalentDtos.TalentView disable(String talentId, String callerId, boolean admin) {
        return setStatus(talentId, callerId, admin, TalentStatuses.DISABLED);
    }

    private TalentDtos.TalentView setStatus(String talentId, String callerId, boolean admin,
                                            String status) {
        TalentEntity talent = requireOwnedTalent(talentId, callerId, admin);
        talent.setStatus(status);
        talent.setUpdatedAt(LocalDateTime.now());
        talentRepository.save(talent);
        return viewOf(talent);
    }

    /**
     * 取天赋并断言**当前调用者能维护它**（接口契约 §68.3 / 业务规则契约 §26 R1）：
     * 管理员放行；店家要求 `creator_id` 非空且等于调用者，否则 `40302`。
     *
     * `creator_id` 为空的历史天赋对店家一律 `40302`——空**不是**「公共天赋」，只有管理员能维护。
     * 判序：先 {@link #requireTalent}（`40422`），再判归属，所以「不存在」永远报 `40422`。
     */
    private TalentEntity requireOwnedTalent(String talentId, String callerId, boolean admin) {
        TalentEntity talent = requireTalent(talentId);
        if (admin) {
            return talent;
        }
        if (talent.getCreatorId() == null || !talent.getCreatorId().equals(callerId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return talent;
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
     * 组判定沿项目口径（与 {@code AbilityGroupGate} 同一条）：**两侧都 NULL 视为同组**，
     * 只有一侧 NULL 是不同组（NULL 不是通配符）。账号物理缺失按「无组」处理——那是脏数据，
     * 不该把一条**存在**的定义打成 500。
     *
     * **表外的一条必要补充**：表里只写了 `creator_id is null`，但管理员**现在**新建的定义
     * 归属是本管理员自己的 `user_id`（§68.3：新建时 `creator_id` = 调用者，管理员也照此），
     * 只有历史行才是空。而「管理员建的内容是平台官方内容、对所有人可用」是
     * 业务规则契约 §26 R3 的明文口径（判组闸时管理员建的定义对任何卡都放行）——
     * 读侧若不把管理员账号的 id 算进可见集合，店家 / 玩家就会**看不到**刚由管理员建的定义，
     * 与「官方内容」自相矛盾。所以这里额外并上**全部管理员账号**的 id。
     *
     * 一次取出全量店家 / 管理员账号再内存过滤：账号规模小，`group_id` 上没有组合索引，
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
            return TalentStatuses.ENABLED;
        }
        if (!TalentStatuses.ENABLED.equals(requested)
                && !TalentStatuses.DISABLED.equals(requested)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "status 只接受 " + TalentStatuses.ENABLED
                            + " 或 " + TalentStatuses.DISABLED);
        }
        if (TalentStatuses.DISABLED.equals(requested) && !canManage) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "只有店家或管理员能查看停用的天赋定义");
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

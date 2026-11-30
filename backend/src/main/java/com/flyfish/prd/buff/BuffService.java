package com.flyfish.prd.buff;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.dict.DictService;
import com.flyfish.prd.item.CharAttrs;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 增减益定义（`T_BUFF` + `T_BUFF_EFFECT`，D74，契约 §70.3 / §70.4 / §70.5；
 * 业务规则契约 §28 R1–R3）。
 *
 * ## 三层结构里本类只管最上面一层
 *
 * 定义层（本类）→ 模板层（`T_MAP_CELL_BUFF`，地图编辑里挂靠，归 map 模块）→ 实例层
 * （`T_CAMPAIGN_BUFF`，按战役隔离的副本，归 campaignbuff 模块）。本类**不碰**后两张表：
 * 它们的效果行读的是本类的定义（实例行只存 `buff_id` 与剩余回合，效果在读取时展开，§70.7 第 3 条）。
 *
 * ## 归属与写权限（契约 §70.3 / 业务规则契约 §28 R1）
 *
 * `T_BUFF.creator_id` 只决定**谁能维护**，不决定「谁能用」（后者看组，见 {@link BuffGroupGate}）。
 *
 * - 新建（{@link #create}）：`creator_id` = 调用者 `user_id`，由控制器从令牌取、按参数传入；
 *   请求体里没有这一项，所以库里这一列永远来自服务端。
 * - 改 / 启停（{@link #update} / {@link #enable} / {@link #disable}）的判序是
 *   **定义不存在 `40432` → 归属 `40302` → 字段校验 `40000`**（改别人的东西不该先报参数错）；
 *   管理员放行全部，店家只能动自己创建的；`creator_id` 为空的历史定义对店家一律 `40302`
 *   （空**不是**「公共增减益」，只有管理员能维护）。
 * - 列表 / 详情的**可见范围**按组过滤（§70.5，实现在 {@link BuffVisibility}）；
 *   `?status=DISABLED` 由「仅管理员」放宽到 `SHOP_OR_ADMIN`（玩家仍 `40300`）。
 * - **内部入口不过滤**：{@link #findOrNull} / {@link #requireExists} / {@link #requireEnabled} /
 *   {@link #effectsOf} 保持不过滤——地图挂靠、战役施加、桌面回显都要能引用历史定义（§70.5 末条）。
 *
 * ## 定义层校验（应用层校验第 84 条，契约 §70.4，顺序本身是判据）
 *
 * 1. `buffName` trim 后 1..200；`buffDesc` / `effectDesc` ≤ 2000，**空白串归一为 `null`**；
 * 2. `buffCategory` 必须是字典 {@code BUFF_CATEGORY} 的**启用项**，否则 `40000`；
 * 3. `durationRounds` **可选、缺省 1**；给值必须 1..99，否则 `40000`；
 * 4. `effects` **至少 1 条**，且每条：
 *    - `effectTarget` 必须是字典 {@code BUFF_EFFECT_TARGET} 的启用项；
 *    - `effectValue` **非 0 且绝对值 ≤ 999**；
 *    - `effectTarget = ATTR` → `attrCode` 必填且是字典 {@code CHAR_ATTR} 的启用项；
 *      **其它目标 → `attrCode` 必须为空**（`null` / 空白串归一为 `null` 不算错误，
 *      但**给了一个真属性码是 `40000`**——「必须为空」是校验不是建议，见 {@code validateEffects}）；
 *    - **同一增减益内 `(effectTarget,attrCode)` 不得重复**；
 * 5. `PUT` 是**整体替换**：`effects` 先删后插（同一事务）。改动**不回溯**已施加的战役行；
 * 6. 停用后不能新施加 / 新挂靠（`40000`），**已存在的行照原回合数走完**——所以“启用”判定只在
 *    写入口与 {@link #requireEnabled} 里，读侧一律不看状态。
 *
 * ## 效果行读写绕开 JPA 语义的直接原因
 *
 * 「先删后插」用仓储的批量 `delete` 而不是派生删除：派生删除会把 insert 排在 delete 之前，
 * 撞 `uq_t_buff_effect` 变成 500（详见 {@link BuffEffectRepository#deleteAllOfBuff}）。
 */
@Service
public class BuffService {

    /** 文本上限：契约 §70.2 列宽 / §70.4 第 1 条。 */
    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_TEXT_LENGTH = 2000;

    /** 默认持续回合：契约 §70.4 第 3 条「可选、缺省 1」。 */
    static final int DEFAULT_DURATION_ROUNDS = 1;

    /** 持续回合范围（契约 §70.4 第 3 条：1..99）。 */
    private static final int MIN_DURATION_ROUNDS = 1;
    private static final int MAX_DURATION_ROUNDS = 99;

    /** 效果数值上限（契约 §70.4 第 4 条：非 0 且 |值| ≤ 999）。 */
    private static final int MAX_EFFECT_VALUE = 999;

    private final BuffRepository buffRepository;
    private final BuffEffectRepository effectRepository;
    private final BuffVisibility visibility;
    private final DictService dictService;

    public BuffService(BuffRepository buffRepository, BuffEffectRepository effectRepository,
                       BuffVisibility visibility, DictService dictService) {
        this.buffRepository = buffRepository;
        this.effectRepository = effectRepository;
        this.visibility = visibility;
        this.dictService = dictService;
    }

    // ---------- 读 ----------

    /**
     * 列表：**默认只出启用项**；店家 / 管理员可显式查停用项（契约 §70.3）。
     * 玩家传 `status=DISABLED` → `40300`；可见范围见 {@link BuffVisibility}。
     *
     * 每条都带 `effects`（批量读，不做 N+1）。
     */
    @Transactional(readOnly = true)
    public List<BuffDtos.BuffView> list(String status, String callerId, boolean admin) {
        BuffVisibility.VisibleCreators visible = visibility.visibleCreators(callerId, admin);
        String statusFilter = resolveListStatus(status, visible.canManage());
        List<BuffEntity> buffs = buffRepository
                .findByStatusOrderByCreatedAtDescBuffIdAsc(statusFilter).stream()
                .filter(buff -> visible.covers(buff.getCreatorId()))
                .toList();
        Map<String, List<BuffDtos.BuffEffectView>> effects = effectsOf(
                buffs.stream().map(BuffEntity::getBuffId).toList());
        // 类别标签：**一次**取全类型再逐行查表（字典是小表；逐行读就是 N+1）
        Map<String, String> categoryLabels = visibility.categoryLabels();
        return buffs.stream()
                .map(buff -> BuffDtos.BuffView.of(buff,
                        effects.getOrDefault(buff.getBuffId(), List.of()),
                        categoryLabels.get(buff.getBuffCategory())))
                .toList();
    }

    /**
     * 对外详情：**不存在或不在可见范围内都是 `40432`**（契约 §70.3 / §70.5：不区分「不存在」与
     * 「不可见」，沿全项目「不可见即 404」判法）。
     */
    @Transactional(readOnly = true)
    public BuffDtos.BuffView detail(String buffId, String callerId, boolean admin) {
        BuffEntity buff = requireExists(buffId);
        if (!visibility.covers(buff.getCreatorId(), callerId, admin)) {
            throw new BizException(ErrorCode.BUFF_NOT_FOUND);
        }
        return viewOf(buff);
    }

    // ---------- 写 ----------

    /**
     * 建增减益定义（`SHOP_OR_ADMIN`）。新建恒 `status = ENABLED`；主键由服务端生成；
     * **创建者归属 = 调用者**（契约 §70.3，请求体里没有 `creatorId`）。
     */
    @Transactional
    public BuffDtos.BuffView create(String creatorId, BuffDtos.SaveBuffRequest request) {
        ValidBuff valid = validate(request);
        LocalDateTime now = LocalDateTime.now();

        BuffEntity buff = BuffEntity.create(UserService.newId(), creatorId, now);
        apply(buff, valid);
        // 新定义从「启用」起步：停用是店家 / 管理员的显式动作（/disable），不是默认值
        buff.setStatus(BuffStatuses.ENABLED);
        buffRepository.save(buff);

        replaceEffects(buff.getBuffId(), valid.effects(), now);
        return viewOf(buff);
    }

    /**
     * 不指定创建者的建定义签名：`creator_id` 落 **`null`**。
     *
     * 只给**服务端自己的种子 / 夹具**用：建出来的是「平台官方内容」，语义上正是 `creator_id` 为空
     * 那一类——对所有人的可见范围恒可见（{@link BuffVisibility} 把 `null` 恒放进集合）、
     * 组闸放行（{@link BuffGroupGate} 对空归属放行）、只有管理员能维护。
     * **对外端点一律走 {@link #create(String, BuffDtos.SaveBuffRequest)}**。
     */
    @Transactional
    public BuffDtos.BuffView create(BuffDtos.SaveBuffRequest request) {
        return create(null, request);
    }

    /**
     * 改增减益定义（`SHOP_OR_ADMIN`）。**不含 status**；不存在 → `40432`。
     * PUT 是**整体替换**：`effects` 先删后插（可空字段不传即清空）。
     *
     * 判序（契约 §70.4）：不存在 → `40432`；**归属判在字段校验之前**
     * （改别人的东西不该先报参数错）——管理员放行，店家只能改自己创建的，否则 `40302`。
     */
    @Transactional
    public BuffDtos.BuffView update(String buffId, String callerId, boolean admin,
                                    BuffDtos.SaveBuffRequest request) {
        BuffEntity buff = requireOwnedBuff(buffId, callerId, admin);
        ValidBuff valid = validate(request);

        apply(buff, valid);
        buff.setUpdatedAt(LocalDateTime.now());
        buffRepository.save(buff);

        replaceEffects(buffId, valid.effects(), buff.getUpdatedAt());
        return viewOf(buff);
    }

    /** 启用（`SHOP_OR_ADMIN`，幂等）。归属判定同 {@link #update}。 */
    @Transactional
    public BuffDtos.BuffView enable(String buffId, String callerId, boolean admin) {
        return setStatus(buffId, callerId, admin, BuffStatuses.ENABLED);
    }

    /**
     * 停用（`SHOP_OR_ADMIN`，幂等）：停用 = 不能新施加 / 新挂靠，**不是删除**；
     * 已存在的模板行与实例行照原回合数走完（契约 §70.4 第 6 条）。
     */
    @Transactional
    public BuffDtos.BuffView disable(String buffId, String callerId, boolean admin) {
        return setStatus(buffId, callerId, admin, BuffStatuses.DISABLED);
    }

    private BuffDtos.BuffView setStatus(String buffId, String callerId, boolean admin, String status) {
        BuffEntity buff = requireOwnedBuff(buffId, callerId, admin);
        buff.setStatus(status);
        buff.setUpdatedAt(LocalDateTime.now());
        buffRepository.save(buff);
        return viewOf(buff);
    }

    /**
     * 取定义并断言**当前调用者能维护它**（契约 §70.3 / 业务规则契约 §28 R1）：
     * 管理员放行；店家要求 `creator_id` 非空且等于调用者，否则 `40302`。
     *
     * `creator_id` 为空的历史定义对店家一律 `40302`——空**不是**「公共增减益」，只有管理员能维护。
     * 判序：先 {@link #requireExists}（`40432`），再判归属，所以「不存在」永远报 `40432`。
     */
    private BuffEntity requireOwnedBuff(String buffId, String callerId, boolean admin) {
        BuffEntity buff = requireExists(buffId);
        if (admin) {
            return buff;
        }
        if (buff.getCreatorId() == null || !buff.getCreatorId().equals(callerId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return buff;
    }

    // ---------- 给别的模块用的内部入口（契约 §70.5 末条：一律不过滤可见范围） ----------

    /**
     * 按 id 取定义，**不过滤可见范围、不判状态**；查不到返回 `null`。
     *
     * **这是内部入口，不是对外读口**：给地图挂靠 / 战役实例的**视图装配**回显
     * `buffName` / `buffCategory` / `buffStatus`，以及组闸取 `creatorId` 用。
     * 已存在的模板行 / 实例行即使定义已停用也必须读得回来（契约 §70.4 第 6 条：
     * 「已存在的行照原回合数走完」），所以**不能**改成 `requireEnabled`。
     *
     * 返回 `null` 而不是抛错：定义行可能已被外力删除（无外键，脏数据），
     * 而「模板 / 实例行还指着一条不存在的定义」不该让整张列表读不出来——
     * 调用方自己决定回显什么（本项目既有做法是 `targetName` 永不为 null，
     * 见 {@code ScenarioForbiddenService#entriesOf}）。
     */
    @Transactional(readOnly = true)
    public BuffEntity findOrNull(String buffId) {
        if (buffId == null || buffId.isBlank()) {
            return null;
        }
        return buffRepository.findById(buffId).orElse(null);
    }

    /** 取增减益定义，不存在 → `40432`。**不过滤可见范围、不判状态**（内部入口）。 */
    @Transactional(readOnly = true)
    public BuffEntity requireExists(String buffId) {
        if (buffId == null || buffId.isBlank()) {
            // 引用一个空 ID 不是「这条增减益不存在」而是「你没说要哪条」——参数错误
            throw new BizException(ErrorCode.PARAM_INVALID, "buffId 必填");
        }
        return buffRepository.findById(buffId)
                .orElseThrow(() -> new BizException(ErrorCode.BUFF_NOT_FOUND));
    }

    /**
     * 取**启用**的增减益定义：不存在 → `40432`；已停用 → `40000`。
     *
     * 只给「**新**施加 / **新**挂靠」这类写入口用（契约 §70.4 第 6 条）。
     * 两个码分开是有意的：前者是「引用的东西不存在」，后者是「它存在但不能再用」。
     *
     * **不要**用它装配已存在行的视图——停用的定义在那边必须读得回来，用 {@link #findOrNull}。
     */
    @Transactional(readOnly = true)
    public BuffEntity requireEnabled(String buffId) {
        BuffEntity buff = requireExists(buffId);
        if (!BuffStatuses.ENABLED.equals(buff.getStatus())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "增减益未启用，不能新施加或新挂靠：" + buffId);
        }
        return buff;
    }

    /**
     * 一条定义的全部效果行（按 `(effectTarget, attrCode)` 升序，顺序确定可重放）。
     *
     * **不过滤可见范围、不判状态**（内部入口）：战役实例的有效属性并入要按定义展开效果，
     * 哪怕定义后来被停用，已存在的实例行仍继续生效（契约 §70.9：所以那边**不 join 状态列**）。
     *
     * ## ⚠️ 本方法**不做存在性校验**
     *
     * `buffId` 为空串 / `null`，或指向一条**不存在的**定义时，一律返回**空列表**，不抛错。
     * 语义是「这条不贡献任何效果」——与「定义已被删除」同一个处理方向，所以调用方
     * （有效属性并入、即时结算）不会被一条脏实例行打成 500。
     *
     * **要 `40432` 请显式先调 {@link #requireExists}**（施加 / 挂靠这类写入口本来就该先认领对象）；
     * 不要指望这里替你报「不存在」，也不要为了拿 40432 而改用 `requireEnabled`
     * ——那会把「定义停用但实例仍要跑完回合」的情况一起拒掉（契约 §70.4 第 6 条）。
     *
     * 返回的是视图类型而不是实体：调用方（战役 / 战斗）只要「目标 + 属性码 + 数值」三项，
     * 给它实体等于把一张表的可写句柄递出去。
     */
    @Transactional(readOnly = true)
    public List<BuffDtos.BuffEffectView> effectsOf(String buffId) {
        if (buffId == null || buffId.isBlank()) {
            // 空 id 没有定义可展开：返回空列表而不是抛错。调用方（战役 / 战斗的有效属性并入）
            // 拿到的是「这条不贡献任何效果」，与「定义已被删除」同一个处理方向。
            return List.of();
        }
        return effectRepository.findByBuffIdOrderByEffectTargetAscAttrCodeAsc(buffId).stream()
                .map(BuffService::effectViewOf)
                .toList();
    }

    // ---------- 校验 ----------

    /** 校验并按契约顺序整理成值对象（**只判不改**）；顺序见类注释第 1–4 条。 */
    private ValidBuff validate(BuffDtos.SaveBuffRequest request) {
        if (request == null) {
            // 整个 body 缺失时框架会先抛 HttpMessageNotReadableException → 40000，
            // 所以走到这里只可能是显式传了 null（测试夹具 / 内部调用），一并按参数错处理
            throw new BizException(ErrorCode.PARAM_INVALID, "请求体必填");
        }

        // 1. 名称：trim 后 1..200
        String buffName = request.buffName() == null ? null : request.buffName().trim();
        if (buffName == null || buffName.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "buffName 必填");
        }
        assertTextWithinLimit(buffName, MAX_NAME_LENGTH, "buffName");

        // 1. 描述 / 效果说明：≤ 2000，空白串归一为 null
        String buffDesc = blankToNull(request.buffDesc());
        String effectDesc = blankToNull(request.effectDesc());
        assertTextWithinLimit(buffDesc, MAX_TEXT_LENGTH, "buffDesc");
        assertTextWithinLimit(effectDesc, MAX_TEXT_LENGTH, "effectDesc");

        // 2. 类别：必须是 BUFF_CATEGORY 的启用码值
        String buffCategory = blankToNull(request.buffCategory());
        if (buffCategory == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "buffCategory 必填");
        }
        dictService.requireCode(BuffCategories.DICT_TYPE, buffCategory, "buffCategory");

        // 3. 持续回合：可选、缺省 1；给值必须 1..99
        int durationRounds = request.durationRounds() == null
                ? DEFAULT_DURATION_ROUNDS : request.durationRounds();
        if (durationRounds < MIN_DURATION_ROUNDS || durationRounds > MAX_DURATION_ROUNDS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "durationRounds 必须在 " + MIN_DURATION_ROUNDS + " ~ " + MAX_DURATION_ROUNDS
                            + " 之间，当前 " + durationRounds);
        }

        // 4. effects：至少 1 条，逐条判目标 / 数值 / 属性码，再判 (目标, 属性码) 不重复
        List<BuffDtos.BuffEffectInput> effects = validateEffects(request.effects());

        // 5. 能否对固定物建筑生效（D162，契约 §132）：可选、缺省 0（用户 2026-11-30 拍板）；只收 0 / 1
        int affectBuilding = request.affectBuilding() == null ? 0 : request.affectBuilding();
        if (affectBuilding != 0 && affectBuilding != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "affectBuilding 只接受 0 或 1");
        }

        return new ValidBuff(buffName, buffDesc, buffCategory, durationRounds, effectDesc,
                affectBuilding, effects);
    }

    /**
     * `effects` 的统一校验（契约 §70.4 第 4 条，四条判据的顺序也是判据）：
     *
     * 1. 至少 1 条（缺失 / 空数组都算 0 条）；
     * 2. `effectTarget` 必须是字典 {@code BUFF_EFFECT_TARGET} 的启用码值；
     * 3. `effectValue` 非 0、|值| ≤ 999；
     * 4. `ATTR` → `attrCode` 必填且是字典 {@code CHAR_ATTR} 的启用码值；
     *    非 `ATTR` → `attrCode` **必须为空**（给了一个真属性码 → `40000`，见下条）；
     * 5. `(effectTarget, attrCode)` 在同一增减益内不得重复——**应用层必须判**，
     *    因为 H2 的唯一键把 NULL 视为互不相同，非 ATTR 行兜不住（见 {@link BuffEffectEntity}）。
     *
     * ## 「空白归一」≠「允许给值」（第 4 条的分界，别写混）
     *
     * 契约 §70.4 第 4 条原文是「其它目标 → `attrCode` **必须为空**」，括号里那句
     * 「`null` / 空白串都归一为 `null`，不算错误」只豁免**空白**，**不豁免「给了一个真属性码」**：
     * 空白是"没填"（表单切目标时下拉没刷新，同一件事的两种写法），归一即可；
     * 而一个真属性码是"填了另一个维度"——静默丢弃会让调用方以为自己配了
     * 「生命值 +5 且力量 +2」，实际只有生命值，**没有任何反馈**。所以这里报 `40000`，
     * 让他当场在表单上看到，而不是等到某次战斗里发现少算了一项。
     */
    private List<BuffDtos.BuffEffectInput> validateEffects(List<BuffDtos.BuffEffectInput> effects) {
        if (effects == null || effects.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "effects 至少要有 1 条");
        }
        List<BuffDtos.BuffEffectInput> checked = new ArrayList<>(effects.size());
        Set<String> seen = new HashSet<>();
        for (BuffDtos.BuffEffectInput effect : effects) {
            if (effect == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "effects 里不能有 null 项");
            }
            String effectTarget = blankToNull(effect.effectTarget());
            if (effectTarget == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "effects[].effectTarget 必填");
            }
            dictService.requireCode(BuffEffectTargets.DICT_TYPE, effectTarget,
                    "effects[].effectTarget");

            Integer effectValue = effect.effectValue();
            if (effectValue == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "effects[].effectValue 必填");
            }
            if (effectValue == 0) {
                throw new BizException(ErrorCode.PARAM_INVALID, "effects[].effectValue 不能为 0");
            }
            // 用两侧比较而不是 Math.abs：`Integer.MIN_VALUE` 的 abs 仍是负数，
            // 那一格会从 `abs > 999` 这个写法下面漏过去
            if (effectValue > MAX_EFFECT_VALUE || effectValue < -MAX_EFFECT_VALUE) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "effects[].effectValue 绝对值不能超过 " + MAX_EFFECT_VALUE
                                + "，当前 " + effectValue);
            }

            // 属性码：ATTR 必填且取字典；其它目标**必须为空**（给真码值 → 40000）。
            // 「空白归一为 null」在这里只豁免空白串，不豁免真属性码——理由见方法注释末段。
            String attrCode = blankToNull(effect.attrCode());
            if (BuffEffectTargets.ATTR.equals(effectTarget)) {
                if (attrCode == null) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "effects[].effectTarget = ATTR 时 attrCode 必填");
                }
                dictService.requireCode(CharAttrs.DICT_TYPE, attrCode, "effects[].attrCode");
            } else if (attrCode != null) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "effects[].effectTarget = " + effectTarget + " 时 attrCode 必须为空"
                                + "（只有 ATTR 目标才带属性码），当前 " + attrCode);
            }

            // (目标, 属性码) 去重：拼一个稳定的键，null 用固定串代替（不能直接用 null 拼）
            String key = effectTarget + "|" + (attrCode == null ? "" : attrCode);
            if (!seen.add(key)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "effects 里同一个（作用目标, 属性码）不能出现两次："
                                + effectTarget + (attrCode == null ? "" : "/" + attrCode));
            }
            checked.add(new BuffDtos.BuffEffectInput(effectTarget, attrCode, effectValue));
        }
        return checked;
    }

    /** 把校验过的值写到实体上（调用前 {@link #validate} 已全部通过）。 */
    private static void apply(BuffEntity buff, ValidBuff valid) {
        buff.setBuffName(valid.buffName());
        buff.setBuffDesc(valid.buffDesc());
        buff.setBuffCategory(valid.buffCategory());
        buff.setDurationRounds(valid.durationRounds());
        buff.setEffectDesc(valid.effectDesc());
        buff.setAffectBuilding(valid.affectBuilding());
    }

    // ---------- 效果子表 ----------

    /**
     * 整体替换一条定义的效果行（`PUT` / 新建都走它）。
     *
     * 「先删后插」必须用仓储的批量 `delete`：派生删除会让 Hibernate 把 insert 排在 delete 之前，
     * 撞 `uq_t_buff_effect`（同一条定义同一目标 / 属性码）变成 500——`PUT` 只改数值、不改目标时
     * 必然踩到。批量 DML 在语句执行时立即生效，配合 `flushAutomatically` 把先前改动先落库。
     */
    private void replaceEffects(String buffId, List<BuffDtos.BuffEffectInput> effects,
                                LocalDateTime now) {
        effectRepository.deleteAllOfBuff(buffId);
        List<BuffEffectEntity> rows = new ArrayList<>(effects.size());
        for (BuffDtos.BuffEffectInput effect : effects) {
            rows.add(BuffEffectEntity.create(UserService.newId(), buffId,
                    effect.effectTarget(), effect.attrCode(), effect.effectValue(), now));
        }
        effectRepository.saveAll(rows);
    }

    /** 一次读出若干定义的效果行（按 `(effect_target, attr_code)` 升序；不做 N+1）。 */
    private Map<String, List<BuffDtos.BuffEffectView>> effectsOf(Collection<String> buffIds) {
        if (buffIds.isEmpty()) {
            return Map.of();
        }
        Map<String, List<BuffDtos.BuffEffectView>> byBuff = new HashMap<>();
        for (BuffEffectEntity row : effectRepository
                .findByBuffIdInOrderByBuffIdAscEffectTargetAscAttrCodeAsc(buffIds)) {
            byBuff.computeIfAbsent(row.getBuffId(), key -> new ArrayList<>())
                    .add(effectViewOf(row));
        }
        return byBuff;
    }

    /** 效果行 → 视图（单条与批量共用，形状只有一处定义）。 */
    private static BuffDtos.BuffEffectView effectViewOf(BuffEffectEntity row) {
        return new BuffDtos.BuffEffectView(
                row.getEffectTarget(), row.getAttrCode(), row.getEffectValue());
    }

    /** 单条视图（带 effects）：详情 / 写接口回显 / 启停回显都走它，保证形状只有一处定义。 */
    private BuffDtos.BuffView viewOf(BuffEntity buff) {
        return BuffDtos.BuffView.of(buff,
                effectsOf(List.of(buff.getBuffId())).getOrDefault(buff.getBuffId(), List.of()),
                visibility.categoryLabel(buff.getBuffCategory()));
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

    /**
     * 列表的 `status` 过滤口径（契约 §70.3：默认只出启用项）。
     *
     * @param canManage 能不能查停用项（店家 / 管理员），不是「是不是管理员」——
     *                  契约把 `?status=DISABLED` 由「仅管理员」放宽到 `SHOP_OR_ADMIN`，玩家仍 `40300`
     */
    private static String resolveListStatus(String status, boolean canManage) {
        String requested = blankToNull(status);
        if (requested == null) {
            return BuffStatuses.ENABLED;
        }
        if (!BuffStatuses.ENABLED.equals(requested) && !BuffStatuses.DISABLED.equals(requested)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "status 只接受 " + BuffStatuses.ENABLED + " 或 " + BuffStatuses.DISABLED);
        }
        if (BuffStatuses.DISABLED.equals(requested) && !canManage) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有店家或管理员能查看停用的增减益定义");
        }
        return requested;
    }

    /** 校验通过的增减益字段（不可变）。 */
    private record ValidBuff(
            String buffName,
            String buffDesc,
            String buffCategory,
            Integer durationRounds,
            String effectDesc,
            /** 能否对固定物建筑生效（0 / 1；缺省 0，D162 / 契约 §132）。 */
            Integer affectBuilding,
            List<BuffDtos.BuffEffectInput> effects) {
    }
}

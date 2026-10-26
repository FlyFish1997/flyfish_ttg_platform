package com.flyfish.prd.profession;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 职业定义（`T_PROFESSION`，契约 §27）。**全局库**：管理员维护，登录用户可读。
 *
 * 与 {@link com.flyfish.prd.race.RaceService} 是**并行的一对**（§27.2 的两张定义表同形）：
 * 字段约束、列表口径、启停幂等全部一样，只有表、字段名与错误码（`40418`）不同。
 * 刻意各写一份而不抽公共基类：两张表将来会分叉（职业要挂等级经验曲线，§27.8），
 * 现在抽出来的「共性」很快会变成要加开关的抽象。
 *
 * 字段约束（§27.3 + 批次 29 的 §36.3）：`professionName` 必填（空白串 → `40000`）、≤ 200；
 * `professionDesc` 可选、≤ 2000；`skillSlotLimit` 可选、0~99（缺省 3，越界 → `40000`）；
 * 状态只走 `enable` / `disable`。
 *
 * # 批次 44：职业等级经验曲线（契约 §50）
 *
 * 本类从批次 44 起**同时维护**职业的等级经验曲线（`T_PROFESSION_LEVEL_EXP`，接口挂在
 * `/api/professions/{professionId}/level-exp`）。曲线操作并入本类、不另开一个服务，理由有两条：
 * 1. 曲线的每一次写都要先过「职业存在」这道前置（不存在 → `40418`），与职业维护共用同一个
 *    {@link #requireProfession}，拆开只会让同一道校验出现两个入口；
 * 2. `DemoDataSeeder` 已经持有本服务（契约 §50.5 要按职业名补种子）——再注入一个服务会让
 *    "只用公开的服务接口造数据"那条纪律多绕一层。
 *
 * 曲线的对外口径见 {@link #listCurve} / {@link #createCurve} / {@link #updateCurve} /
 * {@link #enableCurve} / {@link #disableCurve}；**不提供删除**（§50.1 第 3 条：删除一律用停用表达）。
 */
@Service
public class ProfessionService {

    /** 文本上限：契约 §27.3。 */
    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_DESC_LENGTH = 2000;

    /** 技能装配数量上限的范围：契约 §36.2（0~99；0 = 不能装配技能；缺省 3）。 */
    private static final int MIN_SKILL_SLOT_LIMIT = 0;
    private static final int MAX_SKILL_SLOT_LIMIT = 99;

    /** 曲线等级的范围：契约 §50.3（1..999）。 */
    private static final int MIN_PROFESSION_LEVEL = 1;
    private static final int MAX_PROFESSION_LEVEL = 999;

    /** 单级所需经验的范围：契约 §50.3（1..999999；0 / 负会让该级永远升不上去）。 */
    private static final int MIN_REQUIRED_EXP = 1;
    private static final int MAX_REQUIRED_EXP = 999_999;

    private final ProfessionRepository professionRepository;
    private final ProfessionLevelExpRepository professionLevelExpRepository;

    public ProfessionService(ProfessionRepository professionRepository,
                             ProfessionLevelExpRepository professionLevelExpRepository) {
        this.professionRepository = professionRepository;
        this.professionLevelExpRepository = professionLevelExpRepository;
    }

    // ---------- 读 ----------

    /**
     * 列表：**默认只出启用项**；管理员可显式查停用项。
     *
     * 非管理员传 `status=DISABLED` → `40300`（不静默忽略，理由见 `RaceService#list`）。
     */
    @Transactional(readOnly = true)
    public List<ProfessionDtos.ProfessionView> list(String status, boolean admin) {
        String statusFilter = resolveStatusFilter(status, admin, "职业定义");
        return professionRepository.findByStatusOrderByCreatedAtDescProfessionIdAsc(statusFilter)
                .stream()
                .map(ProfessionDtos.ProfessionView::of)
                .toList();
    }

    /** 详情（**任意状态**都可读）；不存在 → `40418`。 */
    @Transactional(readOnly = true)
    public ProfessionDtos.ProfessionView detail(String professionId) {
        return ProfessionDtos.ProfessionView.of(requireProfession(professionId));
    }

    // ---------- 读：职业等级经验曲线（批次 44，契约 §50.2） ----------

    /**
     * 某职业的曲线行，**按 `professionLevel` 升序**（契约 §50.2 第一行）。
     *
     * 默认只出启用项；管理员可带 `status=DISABLED` 看停用项，非管理员带 `DISABLED` → `40300`
     * （不静默忽略：与职业定义列表同一条口径，理由见 {@code RaceService#list}）。
     * 职业不存在 → `40418`（先判职业，再判 status——路径里的职业本身就是这条路的前置）。
     */
    @Transactional(readOnly = true)
    public List<ProfessionCurveDtos.ProfessionCurveView> listCurve(String professionId, String status,
                                                                   boolean admin) {
        requireProfession(professionId);
        String statusFilter = resolveStatusFilter(status, admin, "职业曲线");
        return professionLevelExpRepository
                .findByProfessionIdAndStatusOrderByProfessionLevelAsc(professionId, statusFilter)
                .stream()
                .map(ProfessionCurveDtos.ProfessionCurveView::of)
                .toList();
    }

    // ---------- 写 ----------

    /** 建职业定义（管理员）。新定义一律**启用**起步；主键由服务端生成。 */
    @Transactional
    public ProfessionDtos.ProfessionView create(ProfessionDtos.SaveProfessionRequest request) {
        ValidProfession valid = validate(request);
        LocalDateTime now = LocalDateTime.now();

        ProfessionEntity profession = ProfessionEntity.create(UserService.newId(), now);
        profession.setProfessionName(valid.professionName());
        profession.setProfessionDesc(valid.professionDesc());
        // 批次 29：装配上限落库（缺省 3）；0 是合法值（不能装配技能），不是"没填"
        profession.setSkillSlotLimit(valid.skillSlotLimit());
        profession.setStatus(ProfessionStatuses.ENABLED);
        professionRepository.save(profession);

        return ProfessionDtos.ProfessionView.of(profession);
    }

    /** 改名称 / 说明（管理员）。**不含 status**；不存在 → `40418`。PUT 是整体替换。 */
    @Transactional
    public ProfessionDtos.ProfessionView update(String professionId,
                                                ProfessionDtos.SaveProfessionRequest request) {
        ProfessionEntity profession = requireProfession(professionId);
        ValidProfession valid = validate(request);

        profession.setProfessionName(valid.professionName());
        profession.setProfessionDesc(valid.professionDesc());
        // 整体替换：不传 skillSlotLimit 就是缺省 3，不是"保留旧值"（§36.3）
        profession.setSkillSlotLimit(valid.skillSlotLimit());
        profession.setUpdatedAt(LocalDateTime.now());
        professionRepository.save(profession);

        return ProfessionDtos.ProfessionView.of(profession);
    }

    /** 启用（管理员，幂等）。 */
    @Transactional
    public ProfessionDtos.ProfessionView enable(String professionId) {
        return setStatus(professionId, ProfessionStatuses.ENABLED);
    }

    /** 停用（管理员，幂等）：停用是「下拉里不再出现」，不是删除。 */
    @Transactional
    public ProfessionDtos.ProfessionView disable(String professionId) {
        return setStatus(professionId, ProfessionStatuses.DISABLED);
    }

    private ProfessionDtos.ProfessionView setStatus(String professionId, String status) {
        ProfessionEntity profession = requireProfession(professionId);
        profession.setStatus(status);
        profession.setUpdatedAt(LocalDateTime.now());
        professionRepository.save(profession);
        return ProfessionDtos.ProfessionView.of(profession);
    }

    // ---------- 写：职业等级经验曲线（批次 44，契约 §50.2 / §50.3） ----------

    /**
     * 新增一行曲线（管理员）。新行**一律启用**起步，`levelExpId` 由服务端生成（§50.2 第 2 行）。
     *
     * 判定顺序（§50.3）：职业不存在 → `40418`；`professionLevel` / `requiredExp` 不合法 → `40000`；
     * 同职业同等级已有行（**停用行也占等级**）→ `40947`。**先判后写**：前三步任一失败都不落库。
     */
    @Transactional
    public ProfessionCurveDtos.ProfessionCurveView createCurve(
            String professionId, ProfessionCurveDtos.SaveProfessionCurveRequest request) {
        requireProfession(professionId);
        int professionLevel = requireProfessionLevel(request.professionLevel());
        int requiredExp = requireRequiredExp(request.requiredExp());
        if (professionLevelExpRepository.existsByProfessionIdAndProfessionLevel(
                professionId, professionLevel)) {
            // 前置判重给业务码；库内唯一索引仍是并发下的最终防线（§50.10 末行：极端窗口落 500 兜底）
            throw new BizException(ErrorCode.PROFESSION_LEVEL_EXP_LEVEL_TAKEN);
        }

        LocalDateTime now = LocalDateTime.now();
        ProfessionLevelExpEntity row = ProfessionLevelExpEntity.create(UserService.newId(), now);
        row.setProfessionId(professionId);
        row.setProfessionLevel(professionLevel);
        row.setRequiredExp(requiredExp);
        row.setStatus(ProfessionStatuses.ENABLED);
        professionLevelExpRepository.save(row);

        return ProfessionCurveDtos.ProfessionCurveView.of(row);
    }

    /**
     * 改一行曲线的 `requiredExp`（管理员，§50.2 第 3 行「只改 `requiredExp`」）。
     *
     * 请求里**没有** `professionLevel` / `status`（形状见 {@link ProfessionCurveDtos.UpdateProfessionCurveRequest}），
     * 所以 PUT 既不会改等级、也不会动状态——想改等级只有「停用旧行 + 新建」一条路（§50.1 第 3 条）。
     * 行不存在**或不属于路径里的职业** → `40429`；`requiredExp` 越界 → `40000`。
     */
    @Transactional
    public ProfessionCurveDtos.ProfessionCurveView updateCurve(
            String professionId, String levelExpId,
            ProfessionCurveDtos.UpdateProfessionCurveRequest request) {
        requireProfession(professionId);
        int requiredExp = requireRequiredExp(request.requiredExp());
        ProfessionLevelExpEntity row = requireCurveRow(professionId, levelExpId);

        row.setRequiredExp(requiredExp);
        row.setUpdatedAt(LocalDateTime.now());
        professionLevelExpRepository.save(row);

        return ProfessionCurveDtos.ProfessionCurveView.of(row);
    }

    /** 启用一行曲线（管理员，幂等）。行不存在或不属于该职业 → `40429`。 */
    @Transactional
    public ProfessionCurveDtos.ProfessionCurveView enableCurve(String professionId, String levelExpId) {
        return setCurveStatus(professionId, levelExpId, ProfessionStatuses.ENABLED);
    }

    /** 停用一行曲线（管理员，幂等）：停用是「该级门槛消失」，**不是删除**（§50.1 第 3 条）。 */
    @Transactional
    public ProfessionCurveDtos.ProfessionCurveView disableCurve(String professionId, String levelExpId) {
        return setCurveStatus(professionId, levelExpId, ProfessionStatuses.DISABLED);
    }

    private ProfessionCurveDtos.ProfessionCurveView setCurveStatus(String professionId, String levelExpId,
                                                                   String status) {
        requireProfession(professionId);
        ProfessionLevelExpEntity row = requireCurveRow(professionId, levelExpId);
        row.setStatus(status);
        row.setUpdatedAt(LocalDateTime.now());
        professionLevelExpRepository.save(row);
        return ProfessionCurveDtos.ProfessionCurveView.of(row);
    }

    // ---------- 给别的模块用的入口 ----------

    /** 取职业定义，不存在 → `40418`。 */
    @Transactional(readOnly = true)
    public ProfessionEntity requireProfession(String professionId) {
        return professionRepository.findById(professionId)
                .orElseThrow(() -> new BizException(ErrorCode.PROFESSION_NOT_FOUND));
    }

    /** 演示数据用：按职业名判断是否已存在（`T_PROFESSION` 没有唯一约束）。 */
    @Transactional(readOnly = true)
    public boolean existsByName(String professionName) {
        return professionRepository.existsByProfessionName(professionName);
    }

    /**
     * 演示数据用（批次 44，契约 §50.5）：按职业名取 id，不存在 → `null`。
     *
     * 重名时取创建最早的一条（名称唯一性未定口径，见
     * {@link ProfessionRepository#findFirstByProfessionNameOrderByCreatedAtAscProfessionIdAsc}）；
     * 演示种子只给**演示职业**配曲线（§50.5 末行），所以找不到就跳过，不报错。
     */
    @Transactional(readOnly = true)
    public String professionIdByName(String professionName) {
        if (professionName == null || professionName.isBlank()) {
            return null;
        }
        return professionRepository
                .findFirstByProfessionNameOrderByCreatedAtAscProfessionIdAsc(professionName)
                .map(ProfessionEntity::getProfessionId)
                .orElse(null);
    }

    /**
     * 演示数据用（批次 44，契约 §50.5「按职业 + 等级幂等」）：某职业的某个等级是否已有曲线行。
     *
     * **停用行也算已有**——种子不覆盖管理员改过的值，也不把停用的行重新插一遍。
     */
    @Transactional(readOnly = true)
    public boolean curveLevelExists(String professionId, int professionLevel) {
        return professionLevelExpRepository.existsByProfessionIdAndProfessionLevel(
                professionId, professionLevel);
    }

    // ---------- 校验 ----------

    /** 校验并整理成值对象（**只判不改**）；顺序见类注释。空白名称按缺失算（§27.3）。 */
    private ValidProfession validate(ProfessionDtos.SaveProfessionRequest request) {
        String professionName = request.professionName();
        if (professionName == null || professionName.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "professionName 必填");
        }
        assertTextWithinLimit(professionName, MAX_NAME_LENGTH, "professionName");
        assertTextWithinLimit(request.professionDesc(), MAX_DESC_LENGTH, "professionDesc");

        Integer skillSlotLimit = request.skillSlotLimit() == null
                // 缺省 3（§36.3）：不传与库内空值读法一致，前端不用区分"没填"与"3"
                ? ProfessionDtos.DEFAULT_SKILL_SLOT_LIMIT
                : request.skillSlotLimit();
        if (skillSlotLimit < MIN_SKILL_SLOT_LIMIT || skillSlotLimit > MAX_SKILL_SLOT_LIMIT) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "skillSlotLimit 必须在 " + MIN_SKILL_SLOT_LIMIT + ".."
                            + MAX_SKILL_SLOT_LIMIT + " 之间");
        }

        return new ValidProfession(professionName, request.professionDesc(), skillSlotLimit);
    }

    /**
     * 曲线的 `professionLevel`：**必填、1..999**（契约 §50.3），违规 → `40000`。
     *
     * 返回拆箱后的 `int`：校验通过之后服务层只面对合法值，后面的记录字段可以是原始类型语义。
     */
    private static int requireProfessionLevel(Integer professionLevel) {
        if (professionLevel == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "professionLevel 必填");
        }
        if (professionLevel < MIN_PROFESSION_LEVEL || professionLevel > MAX_PROFESSION_LEVEL) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "professionLevel 必须在 " + MIN_PROFESSION_LEVEL + ".."
                            + MAX_PROFESSION_LEVEL + " 之间");
        }
        return professionLevel;
    }

    /**
     * 曲线的 `requiredExp`：**必填、1..999999**（契约 §50.3），违规 → `40000`。
     *
     * 0 与负数不是「没有经验」而是「这一级永远升不上去」，所以拒绝而不是归一成 1。
     */
    private static int requireRequiredExp(Integer requiredExp) {
        if (requiredExp == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "requiredExp 必填");
        }
        if (requiredExp < MIN_REQUIRED_EXP || requiredExp > MAX_REQUIRED_EXP) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "requiredExp 必须在 " + MIN_REQUIRED_EXP + ".."
                            + MAX_REQUIRED_EXP + " 之间");
        }
        return requiredExp;
    }

    /**
     * 按「行 id + 职业 id」取曲线行：查不到 → `40429`（契约 §50.2 / §50.4）。
     *
     * 同时带两个条件查询是刻意的：「行不属于这个职业」与「行不存在」给同一个答案，
     * 不提供"这个 levelExpId 存不存在"的探测通道（与角色物品行 `40416` 同一条做法）。
     */
    private ProfessionLevelExpEntity requireCurveRow(String professionId, String levelExpId) {
        return professionLevelExpRepository
                .findByProfessionLevelExpIdAndProfessionId(levelExpId, professionId)
                .orElseThrow(() -> new BizException(ErrorCode.PROFESSION_LEVEL_EXP_NOT_FOUND));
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
     * 列表的 `status` 过滤口径（见 {@link #list} / {@link #listCurve}）。
     *
     * 缺省 = 启用；显式 `DISABLED` 是管理员专属（非管理员 → `40300`）；其它值 → `40000`。
     * `subject` 只影响报错文案（"职业定义" / "职业曲线"），口径本身两张列表共用一份。
     */
    private static String resolveStatusFilter(String status, boolean admin, String subject) {
        String requested = blankToNull(status);
        if (requested == null) {
            return ProfessionStatuses.ENABLED;
        }
        if (!ProfessionStatuses.ENABLED.equals(requested)
                && !ProfessionStatuses.DISABLED.equals(requested)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "status 只接受 " + ProfessionStatuses.ENABLED
                            + " 或 " + ProfessionStatuses.DISABLED);
        }
        if (ProfessionStatuses.DISABLED.equals(requested) && !admin) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有管理员能查看停用的" + subject);
        }
        return requested;
    }

    /** 校验通过的职业字段（不可变）。 */
    private record ValidProfession(String professionName, String professionDesc,
                                   Integer skillSlotLimit) {
    }
}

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
 */
@Service
public class ProfessionService {

    /** 文本上限：契约 §27.3。 */
    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_DESC_LENGTH = 2000;

    /** 技能装配数量上限的范围：契约 §36.2（0~99；0 = 不能装配技能；缺省 3）。 */
    private static final int MIN_SKILL_SLOT_LIMIT = 0;
    private static final int MAX_SKILL_SLOT_LIMIT = 99;

    private final ProfessionRepository professionRepository;

    public ProfessionService(ProfessionRepository professionRepository) {
        this.professionRepository = professionRepository;
    }

    // ---------- 读 ----------

    /**
     * 列表：**默认只出启用项**；管理员可显式查停用项。
     *
     * 非管理员传 `status=DISABLED` → `40300`（不静默忽略，理由见 `RaceService#list`）。
     */
    @Transactional(readOnly = true)
    public List<ProfessionDtos.ProfessionView> list(String status, boolean admin) {
        String statusFilter = resolveListStatus(status, admin);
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

    /** 列表的 `status` 过滤口径（见 {@link #list}）。 */
    private static String resolveListStatus(String status, boolean admin) {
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
            throw new BizException(ErrorCode.FORBIDDEN, "只有管理员能查看停用的职业定义");
        }
        return requested;
    }

    /** 校验通过的职业字段（不可变）。 */
    private record ValidProfession(String professionName, String professionDesc,
                                   Integer skillSlotLimit) {
    }
}

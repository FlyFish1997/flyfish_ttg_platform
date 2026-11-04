package com.flyfish.prd.race;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 种族定义（`T_RACE`，契约 §27）。**全局库**：管理员维护，登录用户可读。
 *
 * 权限不在本类：写入口的「仅管理员」由 {@code RaceController} 的 {@code @PreAuthorize} 判
 * （种族定义是全局数据、没有归属列，所以写权限只按角色判，不存在「只能改自己创建的」这一层）。
 * 本类只做**字段与状态**的规则。
 *
 * ## 字段约束（§27.3，顺序本身是判据）
 *
 * 1. `raceName` 必填（`null` / 空白 → `40000`）、≤ 200；
 * 2. `raceDesc` 可选、≤ 2000；
 * 3. 状态只走 `enable` / `disable`；`PUT` 不收 `status`。
 *
 * ## 与（契约 §25）的种族值（`T_RACE_ATTR`）的关系
 *
 * **本类不写 `T_RACE_ATTR`，也不读它**：种族值由 {@code RaceAttrService} 单独维护。
 * 契约 §27.5 明说「种族值仍留空：没配 = 五项按 0 读」，所以这里新建种族后**不会**顺手
 * 补一行数值（那样会把「没配」变成「配成全 0」，两种读法看起来一样、语义不同）。
 */
@Service
public class RaceService {

    /** 文本上限：契约 §27.3。 */
    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_DESC_LENGTH = 2000;

    private final RaceRepository raceRepository;

    public RaceService(RaceRepository raceRepository) {
        this.raceRepository = raceRepository;
    }

    // ---------- 读 ----------

    /**
     * 列表：**默认只出启用项**；管理员可显式查停用项（契约 §27.1 / §27.2）。
     *
     * `status = DISABLED` 是**管理员专属**：非管理员传它 → `40300`，而不是静默忽略——
     * 静默忽略会把权限问题伪装成数据问题（与物品定义 §26.2 同一条口径）。
     */
    @Transactional(readOnly = true)
    public List<RaceDtos.RaceView> list(String status, boolean admin) {
        String statusFilter = resolveListStatus(status, admin);
        return raceRepository.findByStatusOrderByCreatedAtDescRaceIdAsc(statusFilter).stream()
                .map(RaceDtos.RaceView::of)
                .toList();
    }

    /** 详情（**任意状态**都可读，契约 §27.2）；不存在 → `40417`。 */
    @Transactional(readOnly = true)
    public RaceDtos.RaceView detail(String raceId) {
        return RaceDtos.RaceView.of(requireRace(raceId));
    }

    // ---------- 写 ----------

    /** 建种族定义（管理员）。新生效定义一律**启用**起步；主键由服务端生成。 */
    @Transactional
    public RaceDtos.RaceView create(RaceDtos.SaveRaceRequest request) {
        ValidRace valid = validate(request);
        LocalDateTime now = LocalDateTime.now();

        RaceEntity race = RaceEntity.create(UserService.newId(), now);
        race.setRaceName(valid.raceName());
        race.setRaceDesc(valid.raceDesc());
        // 新定义从「启用」起步：停用是管理员显式动作（/disable），不是默认值
        race.setStatus(RaceStatuses.ENABLED);
        raceRepository.save(race);

        return RaceDtos.RaceView.of(race);
    }

    /**
     * 改名称 / 说明（管理员）。**不含 status**（启停是独立端点）；不存在 → `40417`。
     *
     * PUT 是**整体替换**：名称必填，说明不传即清空（见 {@link RaceDtos.SaveRaceRequest}）。
     */
    @Transactional
    public RaceDtos.RaceView update(String raceId, RaceDtos.SaveRaceRequest request) {
        RaceEntity race = requireRace(raceId);
        ValidRace valid = validate(request);

        race.setRaceName(valid.raceName());
        race.setRaceDesc(valid.raceDesc());
        race.setUpdatedAt(LocalDateTime.now());
        raceRepository.save(race);

        return RaceDtos.RaceView.of(race);
    }

    /** 启用（管理员，幂等）：重复启用不报错，只把状态写回 `ENABLED`。 */
    @Transactional
    public RaceDtos.RaceView enable(String raceId) {
        return setStatus(raceId, RaceStatuses.ENABLED);
    }

    /** 停用（管理员，幂等）：停用是「新建卡时下拉里不再出现」，不是删除。 */
    @Transactional
    public RaceDtos.RaceView disable(String raceId) {
        return setStatus(raceId, RaceStatuses.DISABLED);
    }

    private RaceDtos.RaceView setStatus(String raceId, String status) {
        RaceEntity race = requireRace(raceId);
        race.setStatus(status);
        race.setUpdatedAt(LocalDateTime.now());
        raceRepository.save(race);
        return RaceDtos.RaceView.of(race);
    }

    // ---------- 给别的模块用的入口 ----------

    /** 取种族定义，不存在 → `40417`。 */
    @Transactional(readOnly = true)
    public RaceEntity requireRace(String raceId) {
        return raceRepository.findById(raceId)
                .orElseThrow(() -> new BizException(ErrorCode.RACE_NOT_FOUND));
    }

    /** 演示数据用：按种族名判断是否已存在（`T_RACE` 没有唯一约束，见 {@link RaceRepository}）。 */
    @Transactional(readOnly = true)
    public boolean existsByName(String raceName) {
        return raceRepository.existsByRaceName(raceName);
    }

    // ---------- 校验 ----------

    /**
     * 校验并按契约顺序整理成一个值对象（**只判不改**：失败时实体上一个字段都没动）。
     *
     * 顺序见类注释的第 1–2 条。空白串按「缺失」算（§27.3 原文「空白串 → 40000」）。
     */
    private ValidRace validate(RaceDtos.SaveRaceRequest request) {
        String raceName = request.raceName();
        if (raceName == null || raceName.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "raceName 必填");
        }
        assertTextWithinLimit(raceName, MAX_NAME_LENGTH, "raceName");
        assertTextWithinLimit(request.raceDesc(), MAX_DESC_LENGTH, "raceDesc");

        return new ValidRace(raceName, request.raceDesc());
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
            return RaceStatuses.ENABLED;
        }
        if (!RaceStatuses.ENABLED.equals(requested) && !RaceStatuses.DISABLED.equals(requested)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "status 只接受 " + RaceStatuses.ENABLED + " 或 " + RaceStatuses.DISABLED);
        }
        if (RaceStatuses.DISABLED.equals(requested) && !admin) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有管理员能查看停用的种族定义");
        }
        return requested;
    }

    /** 校验通过的种族字段（不可变），让「先判后写」在结构上成立。 */
    private record ValidRace(String raceName, String raceDesc) {
    }
}

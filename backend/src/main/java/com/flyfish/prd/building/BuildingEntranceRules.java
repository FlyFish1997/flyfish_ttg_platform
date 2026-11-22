package com.flyfish.prd.building;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;

/**
 * **进出建筑规则的唯一实现**（批次 121 收口）。
 *
 * <h2>为什么要有这个类</h2>
 *
 * 「进出建筑必须经过入口」这条规则原来只写在 {@code PositionService}（站位端点）里；
 * 本批把它接到战役桌面的 {@code MOVE} 行动（{@code MovementManager}）上。如果两边各写一份，
 * 迟早会出现「站位端点 40909、移动行动却放行」这种两套口径。所以判据收在这里：
 * 站位端点与移动行动都调用本类，**规则只有这一份**。
 *
 * <h2>判定表（与 PositionService 原有行为逐字一致）</h2>
 *
 * <pre>
 * 当前（from）                  目标（to）                     结果
 * 建筑外                       建筑外                          允许
 * 建筑外                       建筑 A 的**入口**格            允许（进楼）
 * 建筑外                       建筑 A 的**非入口**格          OUTSIDE_CANNOT_WALK_BUILDING（40909）
 * 建筑 A 内（任意格）          建筑 A 内（任意格）            允许（同楼内部自由走）
 * 建筑 A 内（**入口**格）      建筑外                          允许（出楼）
 * 建筑 A 内（非入口格）        建筑外                          INSIDE_CANNOT_LEAVE_BUILDING（40910）
 * 建筑 A 内                     建筑 B 内且 A、B 都是入口格     允许（门口对门口）
 * 建筑 A 内                     建筑 B 内且不是双入口          MUST_USE_ENTRANCE（40911）
 * </pre>
 *
 * <p>「建筑格」的识别口径不在这里：调用方传 {@code buildingId}，只有**完好落位**（INTACT）的
 * **非废墟**物化格才应传非空 id——{@code PositionService} / {@code MovementManager} /
 * {@code BattleService} 的换章判定都按这一条读，本类只做转移合法性判断。
 */
public final class BuildingEntranceRules {

    private BuildingEntranceRules() {
    }

    /**
     * 一步（相邻两格）的进出建筑判定。
     *
     * @param fromBuildingId 出发格所属建筑 id；建筑外传 {@code null}
     * @param fromEntrance   出发格是否为该建筑出入口
     * @param toBuildingId   目标格所属建筑 id；建筑外传 {@code null}
     * @param toEntrance     目标格是否为该建筑出入口
     * @return 这一步是否合法
     */
    public static boolean allowed(String fromBuildingId, boolean fromEntrance,
                                  String toBuildingId, boolean toEntrance) {
        boolean fromInside = fromBuildingId != null;
        boolean toInside = toBuildingId != null;
        if (!fromInside && !toInside) {
            return true;                       // 建筑外 → 建筑外：允许
        }
        if (!fromInside) {
            return toEntrance;                 // 建筑外 → 建筑格：必须是入口
        }
        if (!toInside) {
            return fromEntrance;               // 建筑内 → 建筑外：必须从入口出去
        }
        if (fromBuildingId.equals(toBuildingId)) {
            return true;                       // 同一栋楼内部自由走
        }
        return fromEntrance && toEntrance;     // 楼与楼之间：两边的门对得上
    }

    /**
     * 同 {@link #allowed}，非法转移直接抛业务异常（错误码 / 文案与
     * {@code PositionService#applyRules} 的既有实现逐字一致，不改变站位端点既有行为）。
     *
     * @throws BizException 40909 / 40910 / 40911
     */
    public static void requireAllowed(String fromBuildingId, boolean fromEntrance,
                                      String toBuildingId, boolean toEntrance) {
        if (allowed(fromBuildingId, fromEntrance, toBuildingId, toEntrance)) {
            return;
        }
        if (fromBuildingId == null) {
            // 规则 1：还没进门就想踩在建筑格上
            throw new BizException(ErrorCode.OUTSIDE_CANNOT_WALK_BUILDING,
                    "目标格属于一栋完好的建筑，而角色不在建筑内（要从出入口格进入）");      // 40909
        }
        if (toBuildingId == null) {
            // 规则 3：不在出入口格上，不能直接走到建筑外
            throw new BizException(ErrorCode.INSIDE_CANNOT_LEAVE_BUILDING,
                    "角色在建筑内且不在出入口格上，不能直接走到建筑外");                  // 40910
        }
        // 规则 5：楼与楼之间——两边的门对着门才让走
        throw new BizException(ErrorCode.MUST_USE_ENTRANCE,
                "从建筑内换到另一栋建筑，必须两边的出入口格都对得上");                    // 40911
    }
}

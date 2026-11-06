package com.flyfish.prd.movement;

import java.util.List;

/**
 * 移动管理器的传输对象（批次 77 / D97，契约 §1.3）。
 *
 * 三个 record 的字段名与项数都是**契约原文钉死的**（前端照它写 `types.ts`），不要合并或改名：
 *
 * - {@link PathCell}：`POST /campaigns/{id}/actions` 的 `pathCells[]` 元素（**不含起点、含目标格**）；
 * - {@link TriggeredBuffView}：移动回执 `triggeredBuffs[]` 的元素——只回答「这一趟踩到了什么、还剩几回合」，
 *   不含效果数值：效果在施加时已结算 / 已并入有效属性，回执再带一遍会让前端误以为要自己再算；
 * - {@link MoveResolution}：解析后的**实际路径 + 体力总消耗**（`BattleService` 只消费这两个值）。
 */
public final class MovementDtos {

    private MovementDtos() {
    }

    /**
     * 途经的一格（契约 §2）：`rowNo` / `colNo` **从 0 起**，与 `T_MAP_CELL.row_no/col_no` 同一口径。
     */
    public record PathCell(Integer rowNo, Integer colNo) {
    }

    /**
     * 本趟移动触发的一条增减益（契约 §1.3 / §2）。
     *
     * `remainingRounds` 是**这次挂到角色身上的剩余回合**（同次移动同 buffId 取路径上的**最大值**，§1 第 2 小条）；
     * `buffName` / `buffCategory` 从定义读（与 `/campaigns/{id}/buffs` 同一份定义数据）。
     */
    public record TriggeredBuffView(
            String buffId,
            String buffName,
            String buffCategory,
            Integer remainingRounds) {
    }

    /**
     * 一次移动的解析结果（契约 §1 第 1 小条）。
     *
     * `path` = **途经格序列**（不含起点、含终点；原地移动是空列表，不是 `null`）；
     * `staminaCost` = 进入这些格的 `move_cost` 之和（前端上送的路径经校验后以此为准，允许比最短路径更长）。
     */
    public record MoveResolution(List<PathCell> path, int staminaCost) {
    }
}

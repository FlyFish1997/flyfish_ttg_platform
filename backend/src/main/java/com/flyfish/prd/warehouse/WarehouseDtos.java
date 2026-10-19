package com.flyfish.prd.warehouse;

import com.flyfish.prd.item.ItemEntity;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 仓库接口的传输对象（契约 §31.4）。
 *
 * 两条与其它模块一致的纪律：
 *
 * 1. **入参不做 Bean Validation**：字段错误统一报 `40000`，而「哪一条先判」是契约 §31.4 /
 *    §31.3 的**顺序**要求（组闸 → 字段 → 业务冲突），交给 `@Min` / `@NotNull` 会把顺序交给框架
 *    （与 `ItemDtos` / `CharacterDtos` 同一条理由）。
 * 2. **出参字段顺序按契约原文**，`usedVolume` 用 `Long`：它是 `Σ(volume × quantity)` 的实时值，
 *    写死 `int` 会留一个默默溢出的角落（与 `CharacterItemsView.looseVolume` 同一条）。
 */
public final class WarehouseDtos {

    private WarehouseDtos() {
    }

    // ---------- 请求体 ----------

    /** 调整容量 `{capacity}`：整数、`0 ≤ capacity ≤ 999`（§31.4 第三行）。 */
    public record AdjustCapacityRequest(Integer capacity) {
    }

    /** 发放 `{itemId, quantity}`：`quantity` 可缺省（服务层按 1 读）。 */
    public record GrantItemRequest(String itemId, Integer quantity) {
    }

    // ---------- 响应 ----------

    /**
     * 仓库明细里的一行（**只含 HELD 行**，§31.4 第一行）。
     *
     * 物品定义的展示字段（名称 / 类型 / 部位 / 体积 / 容量 / 可堆叠）摊进来，前端仓库页一次请求
     * 就能渲染，不必逐行再查 `GET /api/items/{itemId}`（与 `CharacterItemView` 同一条做法）。
     */
    public record WarehouseItemView(
            String warehouseItemId,
            String itemId,
            String itemName,
            String itemType,
            String armorPart,
            Integer volume,
            Integer capacity,
            Integer stackable,
            Integer quantity,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        static WarehouseItemView of(WarehouseItemEntity row, ItemEntity item) {
            return new WarehouseItemView(
                    row.getWarehouseItemId(), row.getItemId(),
                    item == null ? null : item.getItemName(),
                    item == null ? null : item.getItemType(),
                    item == null ? null : item.getArmorPart(),
                    item == null ? null : item.getVolume(),
                    item == null ? null : item.getCapacity(),
                    item == null ? null : item.getStackable(),
                    row.getQuantity(), row.getCreatedAt(), row.getUpdatedAt());
        }
    }

    /**
     * 玩家本人仓库明细（`GET /api/warehouse`）。
     *
     * `usedVolume` 是**实时计算值**（`Σ(T_ITEM.volume × quantity)`，只算 HELD）——
     * 不落库，所以库里没有「已占体积」这一列，也就没有两处对齐的问题（§31.2）。
     */
    public record WarehouseView(
            String warehouseId,
            String userId,
            Integer capacity,
            Long usedVolume,
            List<WarehouseItemView> items) {
    }

    /**
     * 仓库摘要（`GET /api/warehouse/{userId}` 与容量调整 / 发放的响应）。
     *
     * **不含明细**（§31.4 第二行）：店家 / 管理员的仓库弹窗只要容量与已占，明细是玩家自己的事。
     */
    public record WarehouseSummary(
            String userId,
            Integer capacity,
            Long usedVolume) {
    }

    /**
     * `takeOut` 的返回：**已扣减**的仓库行对应的物品 id。
     *
     * 调用方（`WarehouseTransferService`）据此在同一事务里把物品加到角色卡——
     * 这是「扣源 + 加目标」守恒（校验第 44 条）的源一侧，本类只带 id，不带数量：
     * 数量由调用方自己传进来，返回一份只会引入第二个真源。
     */
    public record TakenItem(String itemId) {
    }
}

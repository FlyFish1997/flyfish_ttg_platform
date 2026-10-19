package com.flyfish.prd.warehouse;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.item.CharacterItemService;
import com.flyfish.prd.item.ItemDtos;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 仓库 ↔ 角色卡搬运（契约 §31.4 第 5 行、§31.5，批次 24 D34）。
 *
 * 本批只有**一个方向**：仓库 → 角色卡（「取货到卡」）。反向（卸下 / 移除回仓库）不是端点，
 * 而是既有角色物品端点的新语义，落在 {@link CharacterItemService} 里。
 *
 * ## 守恒：扣源 + 加目标（应用层校验第 44 条）
 *
 * 一次搬运 = `WarehouseService#takeOut`（校验仓库行属本人且 HELD、数量，扣数量 / 归零置
 * `REMOVED`）+ `CharacterItemService#addFromWarehouse`（按批次 18 加物品那一套校验并落卡）。
 * 两步在**同一个事务**里：后者抛错（无背包 `40013`、超背包容量 `40014`、物品停用 `40000` 等）
 * 时，前一步的扣减整笔回滚——**不许凭空增减**。
 *
 * ## 判序
 *
 * 1. `characterId` 必填（`40000`）；
 * 2. 仓库行属本人且 HELD、`1 ≤ quantity ≤ 行数量` → 交给 `takeOut`（`40420` / `40000`）；
 * 3. 角色卡属于本人（`40406` / `40302`）、物品启用等 → 交给 `addFromWarehouse`。
 *
 * 这样排的理由：仓库行归属是**调用者自己的东西**，先判它不涉及探测别人的数据；
 * 角色卡归属在扣减之后判也安全——整笔回滚，不会留下「扣了仓库没加卡」。
 */
@Service
public class WarehouseTransferService {

    /** `quantity` 缺省按 1 读（与加物品同一口径，契约 §26.3）。 */
    private static final int DEFAULT_QUANTITY = 1;

    private final WarehouseService warehouseService;
    private final CharacterItemService characterItemService;

    public WarehouseTransferService(WarehouseService warehouseService,
                                    CharacterItemService characterItemService) {
        this.warehouseService = warehouseService;
        this.characterItemService = characterItemService;
    }

    /**
     * 取货到卡：`POST /api/warehouse/items/{warehouseItemId}/to-character`（仅玩家本人）。
     *
     * 返回与 `GET /api/characters/{id}/items` 同形状的 {@link ItemDtos.CharacterItemsView}
     * （契约 §31.4 明文）。
     */
    @Transactional
    public ItemDtos.CharacterItemsView toCharacter(String playerUserId,
                                                  String warehouseItemId,
                                                  ItemDtos.TakeOutToCharacterRequest request) {
        String characterId = request == null ? null : request.characterId();
        if (characterId == null || characterId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "characterId 必填");
        }
        int quantity = request.quantity() == null ? DEFAULT_QUANTITY : request.quantity();

        // 1. 扣源：校验仓库行属本人且 HELD、数量在 1..行数量；归零 → REMOVED
        WarehouseDtos.TakenItem taken =
                warehouseService.takeOut(playerUserId, warehouseItemId, quantity);

        // 2. 加目标：批次 18 加物品那套校验（背包前置 / 体积 / 堆叠合并 / 物品启用）+ 卡归属。
        //    失败 → 异常上抛，本事务连第 1 步的扣减一起回滚
        return characterItemService.addFromWarehouse(
                characterId, playerUserId, taken.itemId(), quantity);
    }
}

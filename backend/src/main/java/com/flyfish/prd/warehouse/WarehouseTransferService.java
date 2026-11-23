package com.flyfish.prd.warehouse;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.character.CharacterCampaignLockService;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.item.CharacterItemService;
import com.flyfish.prd.item.ItemDtos;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 仓库 ↔ 角色卡搬运（契约 §31.4 第 5 行、§31.5D34）。
 *
 * 本批只有**一个方向**：仓库 → 角色卡（「取货到卡」）。反向（卸下 / 移除回仓库）不是端点，
 * 而是既有角色物品端点的新语义，落在 {@link CharacterItemService} 里。
 *
 * ## 守恒：扣源 + 加目标（应用层校验第 44 条）
 *
 * 一次搬运 = `WarehouseService#takeOut`（校验仓库行属本人且 HELD、数量，扣数量 / 归零置
 * `REMOVED`）+ `CharacterItemService#addFromWarehouse`（按契约 §26 加物品那一套校验并落卡）。
 * 两步在**同一个事务**里：后者抛错（无背包 `40013`、超背包容量 `40014`、物品停用 `40000` 等）
 * 时，前一步的扣减整笔回滚——**不许凭空增减**。
 *
 * ## 判序
 *
 * 0. `characterId` 必填（`40000`）→ 卡属于本人（`40406` / `40302`）→ **战役锁**（`40960`，D122）；
 * 1. 仓库行属本人且 HELD、`1 ≤ quantity ≤ 行数量` → 交给 `takeOut`（`40420` / `40000`）；
 * 2. 角色卡属于本人（已在上一步判过）、物品启用等 → 交给 `addFromWarehouse`。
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
    private final CharacterService characterService;
    private final CharacterCampaignLockService campaignLockService;

    public WarehouseTransferService(WarehouseService warehouseService,
                                    CharacterItemService characterItemService,
                                    CharacterService characterService,
                                    CharacterCampaignLockService campaignLockService) {
        this.warehouseService = warehouseService;
        this.characterItemService = characterItemService;
        this.characterService = characterService;
        this.campaignLockService = campaignLockService;
    }

    /**
     * 取货到卡：`POST /api/warehouse/items/{warehouseItemId}/to-character`（仅玩家本人）。
     *
     * <p>批次 99 第二部分（D122 / 契约 §91.9）：这也是**往卡上加物品**，所以同样受战役锁约束。
     *
     * <p><b>批次 123（2026-11-23 用户口径）</b>：「角色处于战役中时，不允许从仓库取物品」——
     * 卡在未结束战役里 ACTIVE 时**一律拒绝**（`40960`），**不再看带没带 `campaignId`**。
     * 旧口径（带匹配上下文就放行）**已废止**：战役内要添物品，只能用卡上已有的；
     * `campaignId` 查询参数仍被接收（不改已经冻结的接口形状），但只用于生成更准确的话术。
     * 判序放在**扣仓库之前**：被拒时仓库一行都没动，事务里不必依赖回滚。
     *
     * <p>返回与 `GET /api/characters/{id}/items` 同形状的 {@link ItemDtos.CharacterItemsView}
     * （契约 §31.4 明文）。
     */
    @Transactional
    public ItemDtos.CharacterItemsView toCharacter(String playerUserId,
                                                  String warehouseItemId,
                                                  ItemDtos.TakeOutToCharacterRequest request,
                                                  String campaignId) {
        String characterId = request == null ? null : request.characterId();
        if (characterId == null || characterId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "characterId 必填");
        }
        int quantity = request.quantity() == null ? DEFAULT_QUANTITY : request.quantity();

        // 0. 先判卡归属再判锁：否则「这张卡在战役里」这个 40960 会对别人的卡也生效，等于泄露
        //    一张不可见卡的战役状态（既有读口对不可见卡的答复是 40406，不泄露存在性）。
        characterService.requireOwnedByAnyKind(characterId, playerUserId);
        // 1. 战役中的卡**一律不能从仓库取物品**（批次 123；带不带 campaignId 都一样）。
        if (campaignLockService.isLocked(characterId)) {
            throw new BizException(ErrorCode.CAMPAIGN_WAREHOUSE_TAKEOUT_FORBIDDEN);
        }

        // 2. 扣源：校验仓库行属本人且 HELD、数量在 1..行数量；归零 → REMOVED
        WarehouseDtos.TakenItem taken =
                warehouseService.takeOut(playerUserId, warehouseItemId, quantity);

        // 2. 加目标：契约 §26 加物品那套校验（背包前置 / 体积 / 堆叠合并 / 物品启用）+ 卡归属。
        //    失败 → 异常上抛，本事务连第 1 步的扣减一起回滚
        return characterItemService.addFromWarehouse(
                characterId, playerUserId, taken.itemId(), quantity);
    }
}

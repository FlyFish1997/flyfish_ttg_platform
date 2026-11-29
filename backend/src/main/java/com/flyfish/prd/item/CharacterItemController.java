package com.flyfish.prd.item;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 角色物品接口（契约 §26.3）。5 个端点，前缀 **`/api/characters`**：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/characters/{characterId}/items` | 卡主，或该角色未结束战役的店家 / 管理员（只读） |
 * | POST | `/api/characters/{characterId}/items` | 卡主 |
 * | POST | `/api/characters/{characterId}/items/{characterItemId}/equip` | 卡主 |
 * | POST | `/api/characters/{characterId}/items/{characterItemId}/unequip` | 卡主 |
 * | POST | `/api/characters/{characterId}/items/{characterItemId}/remove` | 卡主 |
 * | POST | `/api/characters/{characterId}/items/{characterItemId}/use` | **卡主**，或该角色进行中战役的店家 / 管理员（契约 §39，§39.3） |
 *
 * **前 5 个端点一个 `@PreAuthorize` 都没有**：权限轴只有一条——**归属**（角色卡只能被卡主操作）。
 * 那是服务层判的（{@code CharacterItemService} 走 {@code CharacterService} 的
 * `requireOwnedByAnyKind` / `requireVisibleToAnyKind`），与 `/api/characters` 那条线同一做法。
 *
 * 契约 §39 的 `use` 多出第二条权限轴（该角色进行中战役的店家 / 管理员），判定收在
 * {@code CharacterUseAccess}（`40406` / `40302`），所以这里仍不挂角色注解——
 * 这个端点本来就允许**非店家**的卡主调用，挂 `SHOP_OR_ADMIN` 会把玩家卡主挡在外面。
 *
 * 前缀为什么与玩家卡控制器共用 `/api/characters`：契约 §26.3 的路径字面就写在这里，
 * 而且这是**卡主自己的东西**——NPC 卡主是店家、玩家卡主是玩家，两类卡共用同一套规则
 * （§5.4 第 4 条）。路径末段不同（`/{characterId}/items` vs `/{characterId}`），路由不冲突。
 *
 * 玩家卡本批**没有界面**，但接口已可用（§26.5 / §26.7）——所以这里不区分卡类别。
 *
 * <p><b>D161 续：战役内展示读镜像。</b>读取列表多一个**可选**查询参数
 * `campaignCharacterId`（战役角色卡 id）：传了且该战役角色卡是**启用中的 NPC 镜像副本**时，
 * 列表改读 `T_CAMPAIGN_CHARACTER_ITEM_SNAPSHOT`（镜像副本，实际卡不动）；
 * 不传 / 玩家卡 / 未镜像 / 副本不属于这张卡 → 行为与以前完全一致。
 * 只加查询参数，不新增端点，404 / 403 口径不变。
 */
@RestController
@RequestMapping("/api/characters")
public class CharacterItemController {

    private final CharacterItemService characterItemService;
    private final ItemUseService itemUseService;

    public CharacterItemController(CharacterItemService characterItemService,
                                   ItemUseService itemUseService) {
        this.characterItemService = characterItemService;
        this.itemUseService = itemUseService;
    }

    /**
     * 持有列表 + 汇总 `{ backpackCapacity, looseVolume }`。非卡主 → `40406`（不可见）。
     *
     * <p>**D161 续：战役内展示读镜像**——可选 `campaignCharacterId`（战役角色卡 id）：
     * 传了且该战役角色卡是启用中的 NPC 镜像副本 → 读物品副本表（`characterItemId` 返回
     * 副本的 `source_character_item_id`，前端后续动作按它映射）；否则走实际卡，行为不变。
     */
    @GetMapping("/{characterId}/items")
    public ApiResponse<ItemDtos.CharacterItemsView> list(
            @PathVariable String characterId,
            @RequestParam(value = "campaignCharacterId", required = false) String campaignCharacterId) {
        return ApiResponse.ok(characterItemService.list(
                characterId, CurrentUser.id(), campaignCharacterId));
    }

    /** 加物品 `{ itemId, quantity }`：新行一律散放，装备是另一个动作。 */
    @PostMapping("/{characterId}/items")
    public ApiResponse<ItemDtos.CharacterItemView> add(
            @PathVariable String characterId,
            @RequestBody ItemDtos.AddItemRequest request) {
        return ApiResponse.ok(characterItemService.add(
                characterId, CurrentUser.id(), request));
    }

    /** 装备到六槽之一 `{ equipSlot }`。 */
    @PostMapping("/{characterId}/items/{characterItemId}/equip")
    public ApiResponse<ItemDtos.CharacterItemView> equip(
            @PathVariable String characterId,
            @PathVariable String characterItemId,
            @RequestBody ItemDtos.EquipItemRequest request) {
        return ApiResponse.ok(characterItemService.equip(
                characterId, CurrentUser.id(), characterItemId, request));
    }

    /**
     * 卸下：`equip_slot` 清空，回到散放。
     *
     * <p>卸下的若是**已装备背包**、且卡上还有散放物品，这个动作会把那些物品一并搬走
     * （玩家卡回仓库 / NPC 卡移除），所以必须**人工确认**：请求体 `{ "confirm": true }`，
     * 缺省 / `false` → `40012`（契约 §95.3）。没有散放物品时不需要确认，行为与以前一致。
     */
    @PostMapping("/{characterId}/items/{characterItemId}/unequip")
    public ApiResponse<ItemDtos.CharacterItemView> unequip(
            @PathVariable String characterId,
            @PathVariable String characterItemId,
            @RequestBody(required = false) ItemDtos.ConfirmRequest request) {
        return ApiResponse.ok(characterItemService.unequip(
                characterId, CurrentUser.id(), characterItemId, confirmOf(request)));
    }

    /**
     * 移除（丢弃 / 回仓库）：`status = REMOVED` 且同时清空 `equip_slot`（校验第 12 条）。
     *
     * <p>确认口径与 {@link #unequip} 完全相同（契约 §95.3）：移除已装备背包且卡上有散放物品 → 需 `confirm`。
     */
    @PostMapping("/{characterId}/items/{characterItemId}/remove")
    public ApiResponse<ItemDtos.CharacterItemView> remove(
            @PathVariable String characterId,
            @PathVariable String characterItemId,
            @RequestBody(required = false) ItemDtos.ConfirmRequest request) {
        return ApiResponse.ok(characterItemService.remove(
                characterId, CurrentUser.id(), characterItemId, confirmOf(request)));
    }

    /** `confirm` 缺省按 `false` 读（两个端点都没有历史请求体，老调用方不会因此改变行为）。 */
    private static boolean confirmOf(ItemDtos.ConfirmRequest request) {
        return request != null && Boolean.TRUE.equals(request.confirm());
    }

    /**
     * **战斗外使用消耗品**（D53，契约 §39.3 第 2 行）：目标 = 该角色本人。
     *
     * 谁：卡主（NPC 卡主 = 店家），或该角色进行中战役的店家 / 管理员（否则 `40302`；
     * 角色不可见 → `40406`）。返回 `ItemUseView`（含治疗前后生命值与剩余数量）。
     */
    @PostMapping("/{characterId}/items/{characterItemId}/use")
    public ApiResponse<ItemDtos.ItemUseView> use(
            @PathVariable String characterId,
            @PathVariable String characterItemId) {
        return ApiResponse.ok(itemUseService.use(characterId, characterItemId, CurrentUser.id()));
    }
}

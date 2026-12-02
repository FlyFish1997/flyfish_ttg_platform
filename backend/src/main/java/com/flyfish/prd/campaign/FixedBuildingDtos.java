package com.flyfish.prd.campaign;

/**
 * 固定物建筑的请求对象（D164，契约 §134）。
 *
 * <p>建卡不再走战役端点：固定物建筑与 NPC 一样在「NPC 角色卡」页新建（`POST /api/npc-characters`
 * 带 `characterKind = FIXED_BUILDING`），战役里只从**卡池**引入、再**放置**到地图上。
 * 卡本身保留在店家名下（项目约定 2：不物理删除）。
 */
public final class FixedBuildingDtos {

    private FixedBuildingDtos() {
    }

    /**
     * 把一张固定物建筑放到地图上：地图 + 行列号。
     *
     * <p>行列号用 {@link Integer} 而不挂 `@Min`：越界与缺参的判据在服务层（与位置端点同一套
     * `40000` / `40003` 文案），交给框架会把顺序与文案拆成两处。
     */
    public record PlaceFixedBuildingRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 32) String mapId,
            Integer rowNo,
            Integer colNo) {
    }
}

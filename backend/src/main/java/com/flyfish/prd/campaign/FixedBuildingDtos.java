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

    /**
     * 调整固定物建筑的生命值（D164 追加 / 契约 §136）：店家手动修正场景物件的耐久。
     *
     * <p>只收当前生命值；上限由服务端按**生效卡面**（副本）读，超过上限 → `40000`。
     * 生命值归 0 时同事务把本战役行置「不可战斗」（与伤害致死的落点一致）。
     */
    public record AdjustFixedBuildingHealthRequest(Integer healthPoint) {
    }

    /**
     * 地图编辑里**放置固定物建筑**（D164 追加 / 契约 §137）：每次放置都新建一个实例。
     *
     * <p>`characterId` 是**模板**卡；`rowNo` / `colNo` 是目标格。
     */
    public record MapPlaceFixedBuildingRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 32) String characterId,
            Integer rowNo,
            Integer colNo) {
    }

    /** 调整生命值后的回执（合同一句：改了谁、改成多少、上限多少、战斗状态变成什么）。 */
    public record FixedBuildingHealthView(
            String campaignCharacterId,
            int healthPoint,
            int maxHealthPoint,
            String combatStatus) {
    }
}

package com.flyfish.prd.position;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 角色位置接口（契约 §12.4）。三个端点，路径全部挂在角色卡下面：
 *
 * | 方法 | 路径 | 说明 |
 * |---|---|---|
 * | GET | `/api/characters/{characterId}/position?mapId=` | 查位置（含 `insideBuilding` / `mapBuildingId`）；无记录 → 40410 |
 * | PUT | `/api/characters/{characterId}/position` | 放置 / 移动；**自动判定进出建筑** |
 * | POST | `/api/characters/{characterId}/position/leave` | 离场（`status → OFF_MAP`，行保留） |
 *
 * **权限只有一条轴：角色归属方**（规则 7）。这里刻意**不挂 `@PreAuthorize(SHOP_OR_ADMIN)`**——
 * §12.4 的错误码表里没有给这个模块的 40300，权限判定全在服务层：
 * 读接口不可见 → **40406**、写接口非归属方 → **40302**（沿用「不可见即 404、可见不可写即 403」）。
 * 依据是 Lead 的裁定："位置是**玩法动作**，而玩家本来就是自己角色卡的归属方"（契约 §12.5）。
 *
 * **玩家卡与 NPC 卡同规则**（契约 §15 起，契约 §15.1）：服务层按「角色归属方即可」判定，不要求卡是 NPC。
 * 能在哪些图上用位置（§15.2）：**店家 / 管理员 = 自己的图**；**玩家 = 在团且未结束战役所挂剧本的章节下的地图**
 * （三种否定统一 `40407`）。契约 §33 起本控制器另补两个**只读**端点（可选地图列表 / 定位面板地图详情），
 * 供前端「站位」界面使用；**写接口与既有判定一行未改**（契约 §33）。
 *
 * 两个 `mapId` 都写成**可选**再自己判 40000：缺参数 / 空串 / 指向不存在的图，三个分支走同一个
 * 出口、同一句给人看的文案；也免得为了它给控制器加 `@Validated` 与参数注解。
 */
@RestController
@RequestMapping("/api/characters/{characterId}/position")
public class CharacterPositionController {

    private final PositionService positionService;

    public CharacterPositionController(PositionService positionService) {
        this.positionService = positionService;
    }

    @GetMapping
    public ApiResponse<PositionDtos.PositionView> get(@PathVariable String characterId,
                                                      @RequestParam(required = false) String mapId) {
        return ApiResponse.ok(positionService.view(characterId, CurrentUser.id(), mapId));
    }

    /** 放置 / 移动。请求体里没有"进入/离开"、没有 `mapBuildingId`——进退建筑由服务端判定。 */
    @PutMapping
    public ApiResponse<PositionDtos.PositionView> place(
            @PathVariable String characterId,
            @Valid @RequestBody PositionDtos.PlaceCharacterRequest request) {
        return ApiResponse.ok(positionService.place(
                characterId, CurrentUser.id(), request.mapId(), request.rowNo(), request.colNo()));
    }

    /**
     * 离场。`mapId` 可选：不传 = 该角色在所有地图上离场（契约的路径里没有这个参数，
     * 而位置是按 `(角色, 地图)` 存的）。返回被置为离场的那些行。
     */
    @PostMapping("/leave")
    public ApiResponse<List<PositionDtos.PositionView>> leave(@PathVariable String characterId,
                                                              @RequestParam(required = false) String mapId) {
        return ApiResponse.ok(positionService.leave(characterId, CurrentUser.id(), mapId));
    }

    // ---------- 契约 §33（D16）：只读的「站位界面」数据 ----------
    //
    // 两个都是**只读**端点，权限与错误码全部复用既有判定（§33.2）：
    // 卡不存在 / 不可见 → 40406；地图不在允许范围 → 40407；mapId 空白 → 40000。
    // 与上面三个端点同一个控制器前缀（`/api/characters/{characterId}/position`）。

    /** 可选地图列表（给「站到地图上」的下拉）。卡主可见即可读，按调用者类型分派（§15.2 同一张表）。 */
    @GetMapping("/maps")
    public ApiResponse<List<PositionDtos.AvailableMapView>> maps(@PathVariable String characterId) {
        return ApiResponse.ok(positionService.availableMaps(characterId, CurrentUser.id()));
    }

    /**
     * 定位面板数据（地图 + 地形格 + 生效落位 + 当前位置行）。
     *
     * `/maps/`（空末段）也映到这里：`mapId` 缺失 → `40000`，与既有「查位置」的缺参口径一致；
     * 其余否定答案由服务层复用移动判定给出（`40406` / `40407`）。
     */
    @GetMapping({"/maps/{mapId}", "/maps/"})
    public ApiResponse<PositionDtos.PositionMapView> map(
            @PathVariable String characterId,
            @PathVariable(required = false) String mapId) {
        return ApiResponse.ok(positionService.positionMap(characterId, CurrentUser.id(), mapId));
    }
}

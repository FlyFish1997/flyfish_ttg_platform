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
 * 玩家账号没有 NPC 卡（建卡就要店家），所以走到这两个码上就是它的答案；
 * ❓「玩家调写接口要不要给 40300」已报给 Lead 待确认。
 *
 * 两个 `mapId` 都写成**可选**再自己判 40000，而不是 `@RequestParam` 必填：
 * 缺参数在 Spring 里是 `MissingServletRequestParameterException`，落到
 * {@code GlobalExceptionHandler} 的兜底分支会变成 **50000**——那是"参数不合法"被报成"服务器坏了"，
 * 而 50000 不属于我这个模块能改的出口。所以这里自己翻成 40000。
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
}

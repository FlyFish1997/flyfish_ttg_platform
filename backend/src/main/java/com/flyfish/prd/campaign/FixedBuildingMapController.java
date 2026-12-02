package com.flyfish.prd.campaign;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.position.PositionDtos;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 地图编辑里的固定物建筑放置（D164 追加 / 契约 §137）。
 *
 * <p>为什么单独一个控制器：这条动线是**地图级**的（没有战役上下文），
 * 而战役内放置走 {@code /api/campaigns/{id}/characters/{ccid}/fixed-building-place}。
 * 两者共用同一份位置规则，区别只在「地图归属怎么判」。
 *
 * <p>每次调用都从模板**新建一个实例**——所以同一张模板可以被反复放置（用户口径
 * 「地图编辑时也是同样道理，可以多次放置」）。
 */
@RestController
@RequestMapping("/api/maps/{mapId}")
public class FixedBuildingMapController {

    private final FixedBuildingService fixedBuildingService;

    public FixedBuildingMapController(FixedBuildingService fixedBuildingService) {
        this.fixedBuildingService = fixedBuildingService;
    }

    @PostMapping("/fixed-building-place")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<PositionDtos.PositionView> place(
            @PathVariable String mapId,
            @Valid @RequestBody FixedBuildingDtos.MapPlaceFixedBuildingRequest request) {
        return ApiResponse.ok(fixedBuildingService.placeOnMapAsInstance(
                mapId, CurrentUser.id(), request.characterId(), request.rowNo(), request.colNo()));
    }
}

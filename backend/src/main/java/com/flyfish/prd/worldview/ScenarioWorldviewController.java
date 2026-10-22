package com.flyfish.prd.worldview;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.scenario.ScenarioDtos;
import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 剧本侧的世界观接口（批次 35 / D31，契约 §42.3 最后两行）。
 *
 * - `PUT /api/scenarios/{scenarioId}/worldview`：挂载 / 换挂 / 解挂，**仅剧本作者**；
 *   已冻结 → `40940`；同值幂等。返回更新后的 {@link ScenarioDtos.ScenarioView}
 *   （`worldviewId` 是剧本视图的一部分，前端据此刷新整张卡）。
 * - `GET /api/scenarios/{scenarioId}/worldview`：能看该剧本者（沿用 {@code requireVisibleBy}），
 *   返回 {@link WorldviewDtos.ScenarioWorldviewView}（`source = NONE / LIVE / SNAPSHOT`）。
 *
 * 玩家 → `40300`（与剧本模块同一口径：剧本内容对玩家不可读）。
 */
@RestController
@RequestMapping("/api")
public class ScenarioWorldviewController {

    private final ScenarioWorldviewService scenarioWorldviewService;

    public ScenarioWorldviewController(ScenarioWorldviewService scenarioWorldviewService) {
        this.scenarioWorldviewService = scenarioWorldviewService;
    }

    @PutMapping("/scenarios/{scenarioId}/worldview")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioDtos.ScenarioView> setWorldview(
            @PathVariable String scenarioId,
            @RequestBody WorldviewDtos.SetScenarioWorldviewRequest request) {
        ScenarioEntity scenario = scenarioWorldviewService.setWorldview(
                scenarioId, CurrentUser.id(), request.worldviewId());
        return ApiResponse.ok(ScenarioDtos.ScenarioView.of(scenario));
    }

    @GetMapping("/scenarios/{scenarioId}/worldview")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<WorldviewDtos.ScenarioWorldviewView> getWorldview(
            @PathVariable String scenarioId) {
        return ApiResponse.ok(scenarioWorldviewService.get(scenarioId, CurrentUser.id()));
    }
}

package com.flyfish.prd.shelf;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 剧本分享。
 *
 * 按路径前缀分工：`/api/scenarios/{id}/shares/**` 与 `/api/shares/**` 都在这里。
 * （`/api/scenarios/**` 的其余部分归 {@code ScenarioController}。）
 *
 * 分享是**单向授权、即刻生效**：作者给出即可，接收方不需要同意；
 * 撤回也只能由**剧本当前的作者**发起。
 */
@RestController
@RequestMapping("/api")
public class ScenarioShareController {

    private final ScenarioShareService shareService;

    public ScenarioShareController(ScenarioShareService shareService) {
        this.shareService = shareService;
    }

    /** 把剧本分享给另一个店家（应用层校验第 4 条：分享者必须是剧本作者）。 */
    @PostMapping("/scenarios/{scenarioId}/shares")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ShelfDtos.ShareView> share(@PathVariable String scenarioId,
                                                  @Valid @RequestBody ShelfDtos.ShareRequest request) {
        return ApiResponse.ok(ShelfDtos.ShareView.of(
                shareService.share(scenarioId, CurrentUser.id(), request.toUserId())));
    }

    /** 某个剧本的分享列表，只有作者能看。 */
    @GetMapping("/scenarios/{scenarioId}/shares")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<ShelfDtos.ShareView>> listByScenario(@PathVariable String scenarioId) {
        return ApiResponse.ok(shareService.listByScenario(scenarioId, CurrentUser.id()).stream()
                .map(ShelfDtos.ShareView::of)
                .toList());
    }

    /** 撤回分享。 */
    @PostMapping("/scenarios/{scenarioId}/shares/{shareId}/revoke")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ShelfDtos.ShareView> revoke(@PathVariable String scenarioId,
                                                   @PathVariable String shareId) {
        return ApiResponse.ok(ShelfDtos.ShareView.of(
                shareService.revoke(scenarioId, shareId, CurrentUser.id())));
    }

    /** 别人分享给我的、**且分享者仍是当前作者**的那些。 */
    @GetMapping("/shares/mine")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<ShelfDtos.SharedToMeView>> mine() {
        return ApiResponse.ok(shareService.listSharedToMeViews(CurrentUser.id()));
    }
}

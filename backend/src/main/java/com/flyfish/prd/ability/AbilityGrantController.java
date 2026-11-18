package com.flyfish.prd.ability;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 我已拥有（原「我的待授予」清单，接口契约 §68.7 后两行 / §98.2 / 业务规则 §26 R6）。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/ability-grants` | `hasRole('PLAYER')`（`?status=PENDING\|GRANTED`，缺省全部） |
 * | POST | `/api/ability-grants/{grantId}/grant` | `hasRole('PLAYER')`（授予到自己名下**任意一张**卡，body `{characterId}`） |
 *
 * **一份凭据可授予多张卡**（批次 106 / 契约 §98.2）：`POST .../grant` 可以反复调用，
 * 每次换一张自己的卡；同一张卡重复授予 → `40934`，旧口径的 `40954` 不再抛出。
 *
 * ## 权限轴：只有"是不是玩家" + 服务层的归属
 *
 * 路径里没有玩家 id，`grantId` 的归属由服务层按调用者判（`40430`：「不存在」与「是别人的」
 * 给同一个答案，不提供探测通道）。授予到哪张卡由 body 给，卡的归属由服务层再判（`40302`）——
 * 两道归属都不能省：前者防"用别人的凭据"，后者防"把凭据塞进别人的卡"。
 *
 * ## 为什么不在 `/api/characters/{id}/...` 下
 *
 * 授予动作的主语是**凭据**（一份凭据可授予多张卡，但授权这件事发生在凭据上），不是角色卡。
 * 挂在卡下会让人以为"给这张卡加能力"是主操作，而实际上卡只是凭据的落点。
 * 角色卡侧已有的「授予天赋 / 授予技能」是另一条路（直接授予，不经过凭据），两回事。
 */
@RestController
@RequestMapping("/api/ability-grants")
public class AbilityGrantController {

    private final AbilityGrantService abilityGrantService;

    public AbilityGrantController(AbilityGrantService abilityGrantService) {
        this.abilityGrantService = abilityGrantService;
    }

    /** 我的清单（`created_at` 倒序）；`status` 缺省全部，只接受两个字典码值。 */
    @GetMapping
    @PreAuthorize("hasRole('PLAYER')")
    public ApiResponse<List<AbilityShopDtos.GrantView>> list(
            @RequestParam(required = false) String status) {
        return ApiResponse.ok(abilityGrantService.listMine(CurrentUser.id(), status));
    }

    /** 授予到卡 `{characterId}`：判序见 {@link AbilityGrantService}（组闸用**卡主的组**）。 */
    @PostMapping("/{grantId}/grant")
    @PreAuthorize("hasRole('PLAYER')")
    public ApiResponse<AbilityShopDtos.GrantView> grant(
            @PathVariable String grantId,
            @RequestBody(required = false) AbilityShopDtos.GrantAbilityRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请求体必填");
        }
        return ApiResponse.ok(abilityGrantService.grantToCard(CurrentUser.id(), grantId, request));
    }
}

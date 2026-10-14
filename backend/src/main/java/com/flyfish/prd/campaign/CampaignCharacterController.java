package com.flyfish.prd.campaign;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 战役角色卡接口（§18.1 的 5 个）。
 *
 * **权限刻意不挂 {@code Roles.SHOP_OR_ADMIN}**：两个写口子对**店家与玩家都开放**
 * ——玩家放自己的玩家卡、店家放自己的 NPC 卡，判定在
 * {@link CampaignCharacterService}（§18.3 R3 / 校验 18）。
 * 挂上角色注解会把玩家的那条路直接堵死（40300），那正是本批要补上的那条路。
 *
 * 三个读口子**只要求登录**：由 {@code SecurityConfig} 的
 * `anyRequest().authenticated()` 兜住（**不加 `permitAll`**），
 * "能看什么"由战役可见性决定（不可见 → **40411**，§18.3 R1）。
 *
 * ⚠️ `/characters/mine` 与 `/{campaignCharacterId}` **不在同一层**：本类没有
 * `GET /{campaignCharacterId}`（§18.1 只有两个 `POST`），所以不存在字面量与模板变量的先后问题；
 * 将来的读口子要加在这里的话，记住 Spring 是**字面量优先**——与
 * {@link CampaignController} 的注释同一条口径。
 */
@RestController
@RequestMapping("/api/campaigns/{campaignId}/characters")
public class CampaignCharacterController {

    private final CampaignCharacterService campaignCharacterService;

    public CampaignCharacterController(CampaignCharacterService campaignCharacterService) {
        this.campaignCharacterService = campaignCharacterService;
    }

    /** 把一张卡放进战役：body `{ characterId }`；**状态由服务端定**（R6，违反校验 19/14 只降级不报错）。 */
    @PostMapping
    public ApiResponse<CampaignCharacterDtos.CampaignCharacterView> add(
            @PathVariable String campaignId,
            @Valid @RequestBody CampaignCharacterDtos.CreateCampaignCharacterRequest request) {
        return ApiResponse.ok(campaignCharacterService.add(campaignId, CurrentUser.id(), request));
    }

    /** 该战役的**全部**角色卡（含已停用）。店家或在团成员可见。 */
    @GetMapping
    public ApiResponse<List<CampaignCharacterDtos.CampaignCharacterView>> list(@PathVariable String campaignId) {
        return ApiResponse.ok(campaignCharacterService.list(campaignId, CurrentUser.id()));
    }

    /** **我自己**放进这个战役的卡（店家 = 自己的 NPC 卡；玩家 = 自己的玩家卡）。 */
    @GetMapping("/mine")
    public ApiResponse<List<CampaignCharacterDtos.CampaignCharacterView>> mine(@PathVariable String campaignId) {
        return ApiResponse.ok(campaignCharacterService.listMine(campaignId, CurrentUser.id()));
    }

    /** 停用自己放进去的卡（**幂等**）。 */
    @PostMapping("/{campaignCharacterId}/deactivate")
    public ApiResponse<CampaignCharacterDtos.CampaignCharacterView> deactivate(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId) {
        return ApiResponse.ok(campaignCharacterService.deactivate(
                campaignId, campaignCharacterId, CurrentUser.id()));
    }

    /** 启用自己放进去的卡（**幂等**）；违反校验 19 / 14 → `40921` / `40919`。 */
    @PostMapping("/{campaignCharacterId}/activate")
    public ApiResponse<CampaignCharacterDtos.CampaignCharacterView> activate(
            @PathVariable String campaignId,
            @PathVariable String campaignCharacterId) {
        return ApiResponse.ok(campaignCharacterService.activate(
                campaignId, campaignCharacterId, CurrentUser.id()));
    }
}

package com.flyfish.prd.ai;

import com.flyfish.prd.ai.decision.AiDecisionCallLogService;
import com.flyfish.prd.ai.decision.AiHostingDtos;
import com.flyfish.prd.ai.decision.AiHostingService;
import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.persona.CharacterPersonaBindingService;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 决策协议 v2.0 的 AI 托管接口（PRD-09 / PRD-11）。
 *
 * <p>保留：战役级托管开关、角色级托管指定、AI 调用留痕只读列表、NPC 人格绑定。
 * 旧手动触发 / 审核 / 打回 / 改判 / 恢复 / 异议 / 回滚 / 旧叙事读取接口全部下线。
 */
@RestController
@RequestMapping("/api")
public class AiController {

    private final AiHostingService hostingService;
    private final CharacterPersonaBindingService personaBindingService;

    public AiController(AiHostingService hostingService,
                        CharacterPersonaBindingService personaBindingService) {
        this.hostingService = hostingService;
        this.personaBindingService = personaBindingService;
    }

    @GetMapping("/campaigns/{campaignId}/ai/config")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiHostingDtos.ConfigView> getConfig(@PathVariable String campaignId) {
        return ApiResponse.ok(hostingService.getConfig(campaignId, CurrentUser.id()));
    }

    @PutMapping("/campaigns/{campaignId}/ai/config")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiHostingDtos.ConfigView> putConfig(@PathVariable String campaignId,
                                                          @RequestBody(required = false) AiHostingDtos.SaveConfigRequest request) {
        return ApiResponse.ok(hostingService.putConfig(campaignId, CurrentUser.id(), request));
    }

    @PutMapping("/campaigns/{campaignId}/characters/{campaignCharacterId}/ai-hosting")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiHostingDtos.HostingView> setHosting(@PathVariable String campaignId,
                                                             @PathVariable String campaignCharacterId,
                                                             @RequestBody(required = false) AiHostingDtos.HostingRequest request) {
        return ApiResponse.ok(hostingService.setHosting(campaignId, campaignCharacterId, CurrentUser.id(), request));
    }

    @GetMapping("/campaigns/{campaignId}/ai/calls")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<AiDecisionCallLogService.CallLogView>> calls(@PathVariable String campaignId) {
        return ApiResponse.ok(hostingService.listCalls(campaignId, CurrentUser.id()));
    }

    @GetMapping("/characters/{characterId}/persona")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CharacterPersonaBindingService.PersonaBindingView> getPersona(@PathVariable String characterId) {
        return ApiResponse.ok(personaBindingService.persona(characterId, CurrentUser.id()));
    }

    @PutMapping("/characters/{characterId}/persona")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CharacterPersonaBindingService.PersonaBindingView> bindPersona(
            @PathVariable String characterId,
            @RequestBody(required = false) PersonaRequest request) {
        return ApiResponse.ok(personaBindingService.bindPersona(characterId, CurrentUser.id(),
                request == null ? null : request.personaId()));
    }

    /** 人格绑定请求体（与原 REST 字段名保持一致）。 */
    public record PersonaRequest(String personaId) {
    }
}

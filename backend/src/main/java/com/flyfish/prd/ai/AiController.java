package com.flyfish.prd.ai;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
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
 * AI 托管与人工审核接口（批次 39 / D28，契约 §46.4）。整组 13 个端点。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/campaigns/{campaignId}/ai/config` | 战役归属店家 / 管理员 |
 * | PUT | `/api/campaigns/{campaignId}/ai/config` | 同上 |
 * | POST | `/api/campaigns/{campaignId}/ai/decisions` | 同上（发起一次 AI 决策） |
 * | GET | `/api/campaigns/{campaignId}/ai/decisions` | 同上（待审队列 / 过滤） |
 * | GET | `/api/campaigns/{campaignId}/ai/decisions/{decisionId}` | 同上（三段式详情） |
 * | POST | `…/decisions/{decisionId}/approve` | 同上 |
 * | POST | `…/decisions/{decisionId}/reject` | 同上（带反馈） |
 * | POST | `…/decisions/{decisionId}/override` | 同上（主持人代打） |
 * | POST | `…/decisions/{decisionId}/resume` | 同上（超时暂停后恢复） |
 * | POST | `…/decisions/{decisionId}/objection` | **本战役成员玩家**（提异议） |
 * | POST | `…/decisions/{decisionId}/rollback` | 战役归属店家 / 管理员（逻辑回滚） |
 * | GET | `/api/campaigns/{campaignId}/ai/narrative` | 成员可读可见；店家 / 管理员可带已撤回 |
 * | GET / PUT | `/api/characters/{characterId}/persona` | NPC 卡主 / 同组店家 / 管理员 |
 *
 * 玩家访问「店家专属」端点 → `40300`；不是归属方 → `40302`；战役不可见 → `40411`。
 */
@RestController
@RequestMapping("/api")
public class AiController {

    private final AiDecisionService aiDecisionService;

    public AiController(AiDecisionService aiDecisionService) {
        this.aiDecisionService = aiDecisionService;
    }

    // ---------- 托管配置 ----------

    @GetMapping("/campaigns/{campaignId}/ai/config")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiDtos.ConfigView> getConfig(@PathVariable String campaignId) {
        return ApiResponse.ok(aiDecisionService.getConfig(campaignId, CurrentUser.id()));
    }

    @PutMapping("/campaigns/{campaignId}/ai/config")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiDtos.ConfigView> putConfig(@PathVariable String campaignId,
                                                    @Valid @RequestBody AiDtos.SaveConfigRequest request) {
        return ApiResponse.ok(aiDecisionService.putConfig(campaignId, CurrentUser.id(), request));
    }

    // ---------- 决策 ----------

    @PostMapping("/campaigns/{campaignId}/ai/decisions")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiDtos.DecisionDetailView> trigger(@PathVariable String campaignId,
                                                          @RequestBody AiDtos.TriggerRequest request) {
        return ApiResponse.ok(aiDecisionService.trigger(campaignId, CurrentUser.id(), request));
    }

    @GetMapping("/campaigns/{campaignId}/ai/decisions")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<AiDtos.DecisionView>> list(@PathVariable String campaignId,
                                                       @RequestParam(required = false) String status,
                                                       @RequestParam(required = false) String characterId,
                                                       @RequestParam(required = false) String battleId) {
        return ApiResponse.ok(aiDecisionService.list(campaignId, CurrentUser.id(), status, characterId, battleId));
    }

    @GetMapping("/campaigns/{campaignId}/ai/decisions/{decisionId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiDtos.DecisionDetailView> detail(@PathVariable String campaignId,
                                                         @PathVariable String decisionId) {
        return ApiResponse.ok(aiDecisionService.detail(campaignId, decisionId, CurrentUser.id()));
    }

    @PostMapping("/campaigns/{campaignId}/ai/decisions/{decisionId}/approve")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiDtos.DecisionView> approve(@PathVariable String campaignId,
                                                    @PathVariable String decisionId) {
        return ApiResponse.ok(aiDecisionService.approve(campaignId, decisionId, CurrentUser.id()));
    }

    @PostMapping("/campaigns/{campaignId}/ai/decisions/{decisionId}/reject")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiDtos.DecisionView> reject(@PathVariable String campaignId,
                                                   @PathVariable String decisionId,
                                                   @RequestBody(required = false) AiDtos.ReviewRequest request) {
        return ApiResponse.ok(aiDecisionService.reject(campaignId, decisionId, CurrentUser.id(),
                request == null ? null : request.feedback()));
    }

    @PostMapping("/campaigns/{campaignId}/ai/decisions/{decisionId}/override")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiDtos.DecisionView> override(@PathVariable String campaignId,
                                                     @PathVariable String decisionId,
                                                     @RequestBody AiDtos.OverrideRequest request) {
        return ApiResponse.ok(aiDecisionService.override(campaignId, decisionId, CurrentUser.id(), request));
    }

    @PostMapping("/campaigns/{campaignId}/ai/decisions/{decisionId}/resume")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiDtos.DecisionView> resume(@PathVariable String campaignId,
                                                   @PathVariable String decisionId) {
        return ApiResponse.ok(aiDecisionService.resume(campaignId, decisionId, CurrentUser.id()));
    }

    /** 玩家提异议：**不加 `@PreAuthorize`**，默认「已登录」即可，成员资格在服务层判。 */
    @PostMapping("/campaigns/{campaignId}/ai/decisions/{decisionId}/objection")
    public ApiResponse<AiDtos.DecisionView> objection(@PathVariable String campaignId,
                                                      @PathVariable String decisionId,
                                                      @RequestBody(required = false) AiDtos.ReasonRequest request) {
        return ApiResponse.ok(aiDecisionService.object(campaignId, decisionId, CurrentUser.id(),
                request == null ? null : request.reason()));
    }

    @PostMapping("/campaigns/{campaignId}/ai/decisions/{decisionId}/rollback")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiDtos.DecisionView> rollback(@PathVariable String campaignId,
                                                     @PathVariable String decisionId,
                                                     @RequestBody(required = false) AiDtos.ReasonRequest request) {
        return ApiResponse.ok(aiDecisionService.rollback(campaignId, decisionId, CurrentUser.id(),
                request == null ? null : request.reason()));
    }

    // ---------- 叙事消息 ----------

    @GetMapping("/campaigns/{campaignId}/ai/narrative")
    public ApiResponse<List<AiDtos.NarrativeView>> narrative(@PathVariable String campaignId,
                                                             @RequestParam(defaultValue = "false")
                                                             boolean includeRolledBack) {
        return ApiResponse.ok(aiDecisionService.narrative(campaignId, CurrentUser.id(), includeRolledBack));
    }

    // ---------- 人格绑定 ----------

    @GetMapping("/characters/{characterId}/persona")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiDtos.PersonaView> getPersona(@PathVariable String characterId) {
        return ApiResponse.ok(aiDecisionService.persona(characterId, CurrentUser.id()));
    }

    @PutMapping("/characters/{characterId}/persona")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiDtos.PersonaView> bindPersona(@PathVariable String characterId,
                                                       @RequestBody AiDtos.PersonaRequest request) {
        return ApiResponse.ok(aiDecisionService.bindPersona(characterId, CurrentUser.id(),
                request == null ? null : request.personaId()));
    }
}

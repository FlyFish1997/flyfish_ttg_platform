package com.flyfish.prd.persona;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.aicenter.AiCenterPersonaSyncService;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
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
 * 内容创作 · 人格接口（仅店家 / 管理员；玩家 40300）。归属只看创建者本人，列表只看自己的。
 */
@RestController
@RequestMapping("/api/personas")
public class PersonaController {

    private final PersonaService personaService;
    private final AiCenterPersonaSyncService aiCenterPersonaSyncService;

    public PersonaController(PersonaService personaService,
                             AiCenterPersonaSyncService aiCenterPersonaSyncService) {
        this.personaService = personaService;
        this.aiCenterPersonaSyncService = aiCenterPersonaSyncService;
    }

    @PostMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<PersonaDtos.PersonaView> create(
            @Valid @RequestBody PersonaDtos.CreatePersonaRequest request) {
        return ApiResponse.ok(personaService.viewOf(personaService.create(CurrentUser.id(), request)));
    }

    /** 我创建的、未删除的人格；可选 keyword（名称 / 身份 / 标签 / 简介 / 提示词，多词 AND）与 status 过滤。 */
    @GetMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<PersonaDtos.PersonaView>> mine(
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "status", required = false) String status) {
        return ApiResponse.ok(personaService.listMineViews(CurrentUser.id(), keyword, status));
    }

    @GetMapping("/{personaId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<PersonaDtos.PersonaView> get(@PathVariable String personaId) {
        return ApiResponse.ok(personaService.viewOf(
                personaService.requireOwned(personaId, CurrentUser.id())));
    }

    @PutMapping("/{personaId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<PersonaDtos.PersonaView> update(
            @PathVariable String personaId,
            @Valid @RequestBody PersonaDtos.UpdatePersonaRequest request) {
        return ApiResponse.ok(personaService.viewOf(
                personaService.update(personaId, CurrentUser.id(), request)));
    }

    /** 软删除（置 DELETED 留痕）；之后列表不可见，详情 / 启停 / 再删除均 40435。 */
    @DeleteMapping("/{personaId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<PersonaDtos.PersonaView> delete(@PathVariable String personaId) {
        return ApiResponse.ok(personaService.viewOf(
                personaService.delete(personaId, CurrentUser.id())));
    }

    @PostMapping("/{personaId}/enable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<PersonaDtos.PersonaView> enable(@PathVariable String personaId) {
        return ApiResponse.ok(personaService.viewOf(
                personaService.enable(personaId, CurrentUser.id())));
    }

    @PostMapping("/{personaId}/disable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<PersonaDtos.PersonaView> disable(@PathVariable String personaId) {
        return ApiResponse.ok(personaService.viewOf(
                personaService.disable(personaId, CurrentUser.id())));
    }

    /**
     * 把人格同步到平台级 AI 中心连接：创建者本人（店家或管理员）或管理员（可同步任意人格）可调；
     * 店家账号没有 AI 中心配置 → 40000；所属世界观尚未同步 → 40000 且不出站；失败不改旧 aiCenterPersonaId。
     */
    @PostMapping("/{personaId}/sync-ai-center")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<PersonaDtos.PersonaView> syncAiCenter(@PathVariable String personaId) {
        return ApiResponse.ok(personaService.viewOf(
                aiCenterPersonaSyncService.sync(personaId, CurrentUser.id())));
    }
}

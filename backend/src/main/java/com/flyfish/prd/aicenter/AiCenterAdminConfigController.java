package com.flyfish.prd.aicenter;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 运营管理 · AI 中心配置（平台级单行连接）。
 *
 * <p>GET 对店家 / 管理员开放（只返回四项非敏感视图，供世界观 / 人格页判断平台是否已配置）；
 * PUT 仍仅 ADMIN（任一管理员保存到同一条平台行，全平台共用）。Token 永不回显。
 */
@RestController
@RequestMapping("/api/admin/ai-center-config")
public class AiCenterAdminConfigController {

    private final AiCenterAdminConfigService service;

    public AiCenterAdminConfigController(AiCenterAdminConfigService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<AiCenterAdminConfigDtos.AiCenterConfigView> get() {
        return ApiResponse.ok(service.get());
    }

    @PutMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<AiCenterAdminConfigDtos.AiCenterConfigView> update(
            @Valid @RequestBody AiCenterAdminConfigDtos.UpdateAiCenterConfigRequest request) {
        return ApiResponse.ok(service.update(request));
    }
}

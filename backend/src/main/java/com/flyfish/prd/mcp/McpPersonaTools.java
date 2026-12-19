package com.flyfish.prd.mcp;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.persona.PersonaDtos;
import com.flyfish.prd.persona.PersonaService;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * MCP 适配层：「内容创作 · 人格」域（7 个工具）。
 *
 * <p>只做 {@link PersonaService} 的薄包装：归属、可见性、状态机与长度校验都在既有 Service，
 * 身份只取当前调用者令牌；每个工具第一行都过 {@link #assertShopRole()}（玩家 → 40300）。
 * 返回值为 {@link PersonaDtos.PersonaView} 序列化后的 JSON，与 REST 响应的 data 同形。
 */
@Component
public class McpPersonaTools {

    private final PersonaService personaService;
    private final ObjectMapper objectMapper;

    public McpPersonaTools(PersonaService personaService, ObjectMapper objectMapper) {
        this.personaService = personaService;
        this.objectMapper = objectMapper;
    }

    @McpTool(name = "list_personas",
            description = "列出当前身份创建的、未删除的人格，按更新时间倒序。"
                    + "keyword 可选：在名称 / 身份 / 标签 / 简介 / 提示词中做不区分大小写的多词 AND 子串搜索；"
                    + "status 可选：ENABLED / DISABLED，不传则两种状态都返回。返回 PersonaView 数组。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listPersonas(
            @McpToolParam(description = "搜索关键词（可选，最长 200 字符；空白分隔多词为 AND）",
                    required = false) String keyword,
            @McpToolParam(description = "状态过滤（可选）：ENABLED / DISABLED；不传返回全部未删除人格",
                    required = false) String status) {
        assertShopRole();
        List<PersonaDtos.PersonaView> views = personaService.listMineViews(CurrentUser.id(), keyword, status);
        return toJson(views);
    }

    @McpTool(name = "get_persona",
            description = "读取一个自己创建的人格详情（名称 / 身份 / 简介 / 系统提示词 / 标签 / 状态等）。"
                    + "只有创建者本人可读；他人 40302，不存在或已删除 40435。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getPersona(
            @McpToolParam(description = "人格ID（必填）", required = true) String personaId) {
        assertShopRole();
        return toJson(personaService.viewOf(personaService.requireOwned(personaId, CurrentUser.id())));
    }

    @McpTool(name = "create_persona",
            description = "新建一个人格：固定以 ENABLED 状态起步，创建者 = 当前身份。personaName、worldviewId 必填"
                    + "（worldviewId 必须存在且当前身份可见，挂靠 PRD 世界观），title / description / systemPrompt / tags 可选。"
                    + "返回 PersonaView（含 personaId / worldviewId / worldviewName / aiCenterPersonaId）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String createPersona(
            @McpToolParam(description = "新人格内容（一个对象）：personaName 必填；其余可选", required = true)
            McpPersonaInputs.CreatePersonaInput input) {
        assertShopRole();
        PersonaDtos.CreatePersonaRequest request = new PersonaDtos.CreatePersonaRequest(
                input.personaName(), input.worldviewId(), input.title(), input.description(),
                input.systemPrompt(), input.tags());
        return toJson(personaService.viewOf(personaService.create(CurrentUser.id(), request)));
    }

    @McpTool(name = "update_persona",
            description = "部分更新自己创建的人格：字段 null / 不传 = 不改；title / description / systemPrompt / tags "
                    + "传空串 = 清空；personaName 或 worldviewId 传空白会报 40000；worldviewId 非 null 时必须存在且当前身份可见。"
                    + "停用状态也可编辑，已删除 40435，非创建者 40302。"
                    + "返回更新后的 PersonaView。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String updatePersona(
            @McpToolParam(description = "人格部分更新内容（一个对象）：personaId 必填；其余可选", required = true)
            McpPersonaInputs.UpdatePersonaInput input) {
        assertShopRole();
        PersonaDtos.UpdatePersonaRequest request = new PersonaDtos.UpdatePersonaRequest(
                input.personaName(), input.worldviewId(), input.title(), input.description(),
                input.systemPrompt(), input.tags());
        return toJson(personaService.viewOf(
                personaService.update(input.personaId(), CurrentUser.id(), request)));
    }

    @McpTool(name = "delete_persona",
            description = "软删除自己创建的人格：状态置为 DELETED 留痕，不物理删行；之后列表与详情不可见、不能启停。"
                    + "返回 PersonaView（status = DELETED）。重复删除或已删除 → 40435；非创建者 40302。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String deletePersona(
            @McpToolParam(description = "人格ID（必填，必须是当前身份创建的未删除人格）", required = true)
            String personaId) {
        assertShopRole();
        return toJson(personaService.viewOf(personaService.delete(personaId, CurrentUser.id())));
    }

    @McpTool(name = "enable_persona",
            description = "启用人格（状态置为 ENABLED，重复启用幂等）。只有创建者本人可操作。"
                    + "返回更新后的 PersonaView。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String enablePersona(
            @McpToolParam(description = "人格ID（必填，必须是当前身份创建的未删除人格）", required = true)
            String personaId) {
        assertShopRole();
        return toJson(personaService.viewOf(personaService.enable(personaId, CurrentUser.id())));
    }

    @McpTool(name = "disable_persona",
            description = "停用人格（状态置为 DISABLED，重复停用幂等；停用后仍可编辑与重新启用）。"
                    + "只有创建者本人可操作。返回更新后的 PersonaView。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String disablePersona(
            @McpToolParam(description = "人格ID（必填，必须是当前身份创建的未删除人格）", required = true)
            String personaId) {
        assertShopRole();
        return toJson(personaService.viewOf(personaService.disable(personaId, CurrentUser.id())));
    }

    private void assertShopRole() {
        if (!CurrentUser.isShop()) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "没有权限（" + ErrorCode.FORBIDDEN.code() + "）：MCP 工具与 REST 同源，"
                            + "只对店家/管理员开放");
        }
    }

    private String toJson(Object value) {
        return objectMapper.writeValueAsString(value);
    }
}

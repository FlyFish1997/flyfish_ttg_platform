package com.flyfish.prd.mcp;

import org.springframework.ai.mcp.annotation.McpToolParam;

/**
 * MCP「NPC 角色卡」域工具专用入参形状。
 *
 * <p>只有改卡需要一次提交多个可选字段，所以单独写一份 record；其余工具参数均为标量，
 * 直接以扁平参数暴露。这里只负责「形状 + 必填标注」，不承载任何业务规则——
 * 校验、归属、状态机与派生字段全部交给既有 Service。
 */
public final class McpNpcInputs {

    private McpNpcInputs() {
    }

    /**
     * {@code update_npc_character} 的入参（与 {@code CharacterDtos.UpdateNpcCharacterRequest} 同口径）。
     *
     * <p>所有可选字段未传 / {@code null} = 不改这一项；三态立绘中
     * {@code portraitLowUrl}/{@code portraitDeadUrl} 传空串 = 清空回默认（{@code portraitUrl}
     * 空串同样回到默认立绘）。七项数值全部用包装类型，缺省表示「不改」而不是 0。
     */
    public record UpdateNpcCharacterInput(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 线角色卡）",
                    required = true) String characterId,
            @McpToolParam(description = "角色名称（可选）；未传 / null = 不改（空白名称由服务层忽略）",
                    required = false) String characterName,
            @McpToolParam(description = "性别码（可选）；未传 / null = 不改", required = false)
            String gender,
            @McpToolParam(description = "种族ID（可选，可先用 list_races 获取）；未传 / null = 不改",
                    required = false) String raceId,
            @McpToolParam(description = "职业ID（可选）；未传 / null = 不改；空串 = 清空职业（服务层会同步清空职业等级）",
                    required = false) String professionId,
            @McpToolParam(description = "主立绘地址（可选）；未传 / null = 不改；空串 = 清空自定义立绘、回到默认立绘",
                    required = false) String portraitUrl,
            @McpToolParam(description = "残血立绘地址（可选）；未传 / null = 不改；空串 = 清空回默认残血立绘",
                    required = false) String portraitLowUrl,
            @McpToolParam(description = "死亡立绘地址（可选）；未传 / null = 不改；空串 = 清空回默认死亡立绘",
                    required = false) String portraitDeadUrl,
            @McpToolParam(description = "角色背景故事（可选）；未传 / null = 不改；空串 = 清空",
                    required = false) String background,
            @McpToolParam(description = "等级（可选，整数 ≥ 0）；未传 / null = 不改；由服务层校验",
                    required = false) Integer level,
            @McpToolParam(description = "职业等级（可选，整数 ≥ 0）；未传 / null = 不改；"
                    + "本次请求后无职业时不得给出，由服务层校验", required = false) Integer professionLevel,
            @McpToolParam(description = "力量（可选，最终值含种族值）；五项属性须同给同省，"
                    + "未传 / null = 不改；由服务层校验", required = false) Integer strength,
            @McpToolParam(description = "体质（可选，最终值含种族值）；五项属性须同给同省，"
                    + "未传 / null = 不改；由服务层校验", required = false) Integer constitution,
            @McpToolParam(description = "精神（可选，最终值含种族值）；五项属性须同给同省，"
                    + "未传 / null = 不改；由服务层校验", required = false) Integer spirit,
            @McpToolParam(description = "敏捷（可选，最终值含种族值）；五项属性须同给同省，"
                    + "未传 / null = 不改；由服务层校验", required = false) Integer agility,
            @McpToolParam(description = "魅力（可选，最终值含种族值）；五项属性须同给同省，"
                    + "未传 / null = 不改；由服务层校验", required = false) Integer charm) {
    }
}

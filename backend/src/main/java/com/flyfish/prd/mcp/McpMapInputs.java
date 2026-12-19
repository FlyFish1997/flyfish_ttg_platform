package com.flyfish.prd.mcp;

import org.springframework.ai.mcp.annotation.McpToolParam;

import java.util.List;

/**
 * MCP **地图域**工具的专用入参形状（契约见 `docs/MCP适配层.md`）。
 *
 * <p>与 {@link McpToolInputs} 同一条纪律：只描述「形状 + 必填标注」，不含业务规则；
 * 每个组件逐个标 {@link McpToolParam#required()}，因为 Spring AI 的 schema 生成器在
 * 没有注解时会回落成「必填」，直接把业务 DTO 当入参会把可选项也标成必填。
 *
 * <p>凡是「没传」有意义的数值一律用包装类型（{@code Integer}），不用原始类型：
 * 「没传」不能被静默变成 {@code 0}。身份（{@code userId} / {@code ownerId}）一律来自
 * {@code CurrentUser}，请求体里不存在这些字段。
 */
public final class McpMapInputs {

    private McpMapInputs() {
    }

    /** `update_map`：改名称 / 类型 / 效果说明；`null` = 这一项不改，尺寸不可改。 */
    public record UpdateMapInput(
            @McpToolParam(description = "地图ID（必填，必须是当前身份名下的地图）", required = true)
            String mapId,
            @McpToolParam(description = "新的地图名称（可选）；不传 = 不改，显式空白串会被服务端拒绝",
                    required = false)
            String mapName,
            @McpToolParam(description = "新的地图类型码（可选）；不传 = 不改", required = false)
            String mapType,
            @McpToolParam(description = "新的地图效果说明（可选）；不传 = 不改", required = false)
            String effectDesc) {
    }

    /** `upsert_map_cells`：批量 upsert 格子（存在则改、不存在则建）。 */
    public record UpsertMapCellsInput(
            @McpToolParam(description = "地图ID（必填，必须是当前身份名下的地图）", required = true)
            String mapId,
            @McpToolParam(description = "要写入的格子数组（必填）；每格只改给出的字段，"
                    + "未给出的字段对既有格保持不变", required = true)
            List<CellUpsertInput> cells) {
    }

    /**
     * 批量 upsert 中的一格。除行列号外都可选：`null` = 这一项不改
     * （新建的格子由服务端补默认值）。
     */
    public record CellUpsertInput(
            @McpToolParam(description = "行号（必填，0 起，须在地图行数范围内）", required = true)
            Integer rowNo,
            @McpToolParam(description = "列号（必填，0 起，须在地图列数范围内）", required = true)
            Integer colNo,
            @McpToolParam(description = "格子类型码（可选，如 GRASS / STONE / WATER / OBSTACLE）；"
                    + "不传 = 这一项不改", required = false)
            String cellType,
            @McpToolParam(description = "是否可通行：0 / 1（可选）；不传 = 这一项不改", required = false)
            Integer passable,
            @McpToolParam(description = "移动消耗（可选，整数）；不传 = 这一项不改", required = false)
            Integer moveCost,
            @McpToolParam(description = "格子效果说明（可选）；不传 = 这一项不改", required = false)
            String effectDesc) {
    }

    /** `attach_map_cell_buff`：给地图格挂靠一个增减益（upsert：已有则只改持续回合）。 */
    public record AttachMapCellBuffInput(
            @McpToolParam(description = "地图ID（必填，必须是当前身份名下的地图）", required = true)
            String mapId,
            @McpToolParam(description = "地图格ID（必填，必须属于该地图）", required = true)
            String mapCellId,
            @McpToolParam(description = "增减益定义ID（必填，必须是存在且启用的定义，且与地图归属方同组）",
                    required = true)
            String buffId,
            @McpToolParam(description = "持续回合（可选，1~99）；不传 = 取增减益定义上的默认持续回合",
                    required = false)
            Integer durationRounds) {
    }

    /** `place_map_building`：把建筑落到地图上（格子由服务端按模板物化）。 */
    public record PlaceMapBuildingInput(
            @McpToolParam(description = "地图ID（必填，必须是当前身份名下的地图）", required = true)
            String mapId,
            @McpToolParam(description = "建筑ID（必填，必须是自己的或持有有效复制授权的建筑）", required = true)
            String buildingId,
            @McpToolParam(description = "落位原点行号（必填，整数，建筑左上角所在行）", required = true)
            Integer originRow,
            @McpToolParam(description = "落位原点列号（必填，整数，建筑左上角所在列）", required = true)
            Integer originCol) {
    }

    /** `ruin_map_building_cell`：把落位建筑的某一格变成废墟。 */
    public record RuinMapBuildingCellInput(
            @McpToolParam(description = "地图ID（必填）", required = true) String mapId,
            @McpToolParam(description = "建筑落位ID（必填，必须属于该地图）", required = true)
            String mapBuildingId,
            @McpToolParam(description = "要变成废墟的格子行号（必填，整数，地图绝对坐标）", required = true)
            Integer rowNo,
            @McpToolParam(description = "要变成废墟的格子列号（必填，整数，地图绝对坐标）", required = true)
            Integer colNo,
            @McpToolParam(description = "废墟格是否可通行：0 / 1（可选）；不传 = 缺省 0（不可通行）",
                    required = false)
            Integer passable) {
    }

    /** `restore_map_building_cell`：把落位建筑的某一格按模板恢复原状。 */
    public record RestoreMapBuildingCellInput(
            @McpToolParam(description = "地图ID（必填）", required = true) String mapId,
            @McpToolParam(description = "建筑落位ID（必填，必须属于该地图）", required = true)
            String mapBuildingId,
            @McpToolParam(description = "要恢复的格子行号（必填，整数，地图绝对坐标）", required = true)
            Integer rowNo,
            @McpToolParam(description = "要恢复的格子列号（必填，整数，地图绝对坐标）", required = true)
            Integer colNo) {
    }

    /** `place_fixed_building`：地图编辑里放置固定物建筑（每次调用新建一个实例）。 */
    public record PlaceFixedBuildingInput(
            @McpToolParam(description = "地图ID（必填，必须是当前身份名下的地图）", required = true)
            String mapId,
            @McpToolParam(description = "固定物建筑模板的角色卡ID（必填，必须是自己的 FIXED_BUILDING 类角色卡）",
                    required = true)
            String characterId,
            @McpToolParam(description = "放置目标格行号（必填，整数）", required = true) Integer rowNo,
            @McpToolParam(description = "放置目标格列号（必填，整数）", required = true) Integer colNo) {
    }

    /** `place_character_on_map`：把角色放到地图上（或移动到另一格）。 */
    public record PlaceCharacterOnMapInput(
            @McpToolParam(description = "角色ID（必填，必须是当前身份名下的角色卡）", required = true)
            String characterId,
            @McpToolParam(description = "地图ID（必填，店家/管理员为自己的图）", required = true)
            String mapId,
            @McpToolParam(description = "目标格行号（必填，整数）", required = true) Integer rowNo,
            @McpToolParam(description = "目标格列号（必填，整数）", required = true) Integer colNo) {
    }
}

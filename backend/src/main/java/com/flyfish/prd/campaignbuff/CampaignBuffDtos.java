package com.flyfish.prd.campaignbuff;

import com.flyfish.prd.buff.BuffDtos;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 战役增减益 + 地图格挂靠的传输对象（契约 §70.6 / §70.7）。
 *
 * 三个出参视图的字段名与项数是**契约原文钉死的**（前端表格直接按这些名字取），
 * 不要为了「复用」去改字段或合并形状。
 *
 * 入参里没有归属 / 状态 / 剩余回合的「当前值」：主键、状态由服务端定；
 * 剩余回合只有**施加那一刻**可以由调用方给，之后由回合推进统一递减。
 */
public final class CampaignBuffDtos {

    private CampaignBuffDtos() {
    }

    // ---------- 入参 ----------

    /**
     * 施加增减益到角色（契约 §70.7 `POST /api/campaigns/{campaignId}/buffs`）。
     *
     * `durationRounds` **可选**：缺省取 `T_BUFF.duration_rounds`（定义上的默认值），
     * 给了就必须在 1..99（校验在服务层，因为越界要的是 40000 而不是 `@Valid` 的统一翻译）。
     */
    public record ApplyBuffRequest(
            String campaignCharacterId,
            String buffId,
            Integer durationRounds) {
    }

    /**
     * 地图格挂靠（契约 §70.6 `PUT /api/maps/{mapId}/cells/{mapCellId}/buffs/{buffId}`）。
     *
     * `mapId` / `mapCellId` / `buffId` 全在路径上，所以请求体只有一项：
     * `durationRounds` 缺省取定义值，给了就必须 1..99。
     */
    public record AttachCellBuffRequest(Integer durationRounds) {
    }

    // ---------- 出参 ----------

    /**
     * 一条战役增减益实例（契约 §70.7，**12 项**）。
     *
     * - `targetLabel` 是**派生展示字段**：`MAP_CELL` → `"第 {row+1} 行第 {col+1} 列"`，
     *   `CHARACTER` → 角色名，取不到时回落 `campaignCharacterId`。前端按它分组显示，不该自己再算。
     * - `effects` 按定义**读取时展开**（契约 §70.7 第 3 条）：实例行不存效果数值，
     *   所以定义改了效果，未到期的实例立刻跟着变——这是「只向前生效」纪律的落点。
     * - `remainingRounds` = **`-1` 原样返回**（契约 §78.1 / 业务规则 §35 R8：无限回合，
     *   永不递减、永不删除；前端据此显示「无限」，服务端不做归一）。
     * - 定义已被物理删掉（脏数据）时 `buffName` / `buffCategory` 为 `null`、`effects` 为空数组：
     *   宁可显示成空，也不让一个读端点因为历史脏数据整页 500。
     */
    public record CampaignBuffView(
            String campaignBuffId,
            String campaignId,
            String targetType,
            String targetId,
            String targetLabel,
            String buffId,
            String buffName,
            String buffCategory,
            Integer remainingRounds,
            List<BuffDtos.BuffEffectView> effects,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }

    /**
     * 一条地图格挂靠（契约 §70.6，**12 项**）。
     *
     * `rowNo` / `colNo` 来自 `T_MAP_CELL`（本表不存坐标），所以装配时要按 `map_cell_id` 回查地图格；
     * `buffStatus` 是**定义自身**的启停（只用来标「已停用」角标——已挂着的行照原回合数走完，§70.4 第 6 条）。
     */
    public record MapCellBuffView(
            String mapCellBuffId,
            String mapId,
            String mapCellId,
            Integer rowNo,
            Integer colNo,
            String buffId,
            String buffName,
            String buffCategory,
            Integer durationRounds,
            String buffStatus,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {
    }
}

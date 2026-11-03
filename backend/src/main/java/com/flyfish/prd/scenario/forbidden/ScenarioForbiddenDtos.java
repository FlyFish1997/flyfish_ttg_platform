package com.flyfish.prd.scenario.forbidden;

import java.util.List;

/**
 * 剧本禁用清单的传输对象（批次 70 / 契约 §69.3）。
 *
 * 三个 record 的形状是**契约原文钉死的**（前端下拉与表格直接复用同一份），不要为了"复用"去合并：
 *
 * - {@link ForbiddenEntryView} 同时服务「读清单」与「候选下拉」——两处的展示字段完全一样，
 *   合并成两种形状只会让前端多一个分支；
 * - {@link ForbiddenView} 把三份清单一次给全（列表页要在三段里各显示名字，不许前端再打一次）；
 * - {@link SaveForbiddenRequest} 是**整体替换**语义的输入：三个列表都是"这个剧本最终应该有哪些"，
 *   不是"这次要增加哪些"（前端不攒增量，契约 §69.7）。
 *
 * 入参里没有 `scenarioId`：它来自路径。也没有任何归属 / 状态字段——剧本归属由
 * {@code ScenarioService#requireOwnedBy} 判，清单行本身没有状态（见 {@link ScenarioForbiddenEntity}）。
 */
public final class ScenarioForbiddenDtos {

    private ScenarioForbiddenDtos() {
    }

    /**
     * 清单里的一条 = 被禁用的定义 + 它的展示字段。
     *
     * - `targetName` 取定义表的 `name` 列，**永不为 `null`**：定义已被物理删除的条目根本不会被返回
     *   （`view` 与 `candidates` 都跳过它，脏数据不抛错）；命中拦截的消息里才按 id 兜底；
     * - `creatorId` 是定义自身的归属，前端据此提示"这条是谁建的"（可空 = 历史定义 / 官方内容）；
     * - `definitionStatus` 是**定义自身**的 `status`（`ENABLED` / `DISABLED`），只用来标「已停用」角标——
     *   **停用的定义仍留在清单里**：清单是剧本口径，不因定义停用而自动清掉（契约 §69.3 / §69.10）。
     */
    public record ForbiddenEntryView(
            String targetId,
            String targetName,
            String creatorId,
            String definitionStatus) {
    }

    /**
     * 三份清单。字段顺序按契约 §69.3 的响应示例（`scenarioId` → `talents` → `skills` → `items`）。
     *
     * 顺序口径：每份内部按 `created_at` 升序、同值按 `scenario_forbidden_id` 升序
     * （服务层显式排序，不交给数据库方言）。
     */
    public record ForbiddenView(
            String scenarioId,
            List<ForbiddenEntryView> talents,
            List<ForbiddenEntryView> skills,
            List<ForbiddenEntryView> items) {
    }

    /**
     * `PUT` 的请求体：三份清单的**最终内容**。
     *
     * `null` 与空数组都按「清空」处理（与种族 / 职业自带清单的整体替换同一取法，契约 §69.3）；
     * 列表里出现 `null` / 空串 id → `40000`，重复 id → `40000`（服务层判，判序见 §69.3）。
     */
    public record SaveForbiddenRequest(
            List<String> talentIds,
            List<String> skillIds,
            List<String> itemIds) {
    }
}

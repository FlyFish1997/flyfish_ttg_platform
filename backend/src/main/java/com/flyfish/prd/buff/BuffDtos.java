package com.flyfish.prd.buff;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 增减益定义接口的传输对象（批次 71 / D74，契约 §70.3）。
 *
 * 三个 record 的形状是**契约原文钉死的**，不要为了"复用"去合并或改名：
 *
 * - {@link BuffView} 12 项、{@link BuffEffectView} 3 项——`CampaignBuffView.effects` 直接复用
 *   {@link BuffEffectView}（契约 §70.7 原文），所以它必须留在本文件里、名字不能变；
 * - {@link SaveBuffRequest} 是 POST 与 PUT 的**同一套字段**：没有 `buffId`、没有 `creatorId`、
 *   没有 `status`。归属只由服务端按令牌填（§70.3），启停是独立端点。
 *
 * 不挂 Bean Validation：判序（`40432` → `40302` → `40000`）与逐条 message 由服务层掌握，
 * 交给 `@NotBlank` / `@Min` 会把顺序与文案交给框架（与 {@code ItemDtos} 同一条理由）。
 *
 * **PUT 是整体替换**：`effects` 不传即清空——但清空本身不合法（至少 1 条），所以实际表现是
 * 「不传 `effects` → `40000`」，不是静默清空。
 */
public final class BuffDtos {

    private BuffDtos() {
    }

    /**
     * 出参里的一行效果（契约 §70.3，3 项）。
     *
     * `attrCode` 只有 `effectTarget = ATTR` 时有值；其余目标恒为 `null`
     * （写入口已归一，读侧不再区分 null 与空串）。
     *
     * 这个类型**同时是**战役增减益视图（`CampaignBuffView.effects`）的元素类型：
     * 实例行只存 `buff_id` 与剩余回合，效果在读取时按定义展开，展开结果正是这三项。
     */
    public record BuffEffectView(String effectTarget, String attrCode, Integer effectValue) {
    }

    /** `effects` 的一项入参（与出参同形；数值可为负）。 */
    public record BuffEffectInput(String effectTarget, String attrCode, Integer effectValue) {
    }

    /**
     * 建 / 改增减益定义（**POST 与 PUT 同一套字段**，契约 §70.3）。
     *
     * `durationRounds` **可选、缺省 1**（§70.4 第 3 条）：给值必须 1..99。
     * `effects` **必须至少 1 条**（§70.4 第 4 条）。
     */
    public record SaveBuffRequest(
            String buffName,
            String buffDesc,
            String buffCategory,
            Integer durationRounds,
            String effectDesc,
            List<BuffEffectInput> effects) {
    }

    /**
     * 增减益定义视图（契约 §70.3，**12 项**，顺序与契约原文一致）。
     *
     * `buffCategoryLabel` 是**字典标签**而非库里的值：`buffCategory` 是码值（`BUFF` / `DEBUFF`，
     * 前端按它分组配色），`buffCategoryLabel` 是给人看的中文。取不到（类别项目已被停用 / 脏码值）时
     * 回落成码值本身——历史定义不该因为字典改动而变成空白标签。
     *
     * `creatorId` 可空：`null` = 归属列引入之前的历史增减益 / 平台官方内容，只有管理员能维护；
     * 前端据此决定是否显示「编辑 / 停用 / 启用」（`isAdmin || creatorId === 当前 userId`，§70.10）。
     *
     * `effects` 顺序按 `(effectTarget, attrCode)` 排序（服务层保证，结果确定可重放）。
     */
    public record BuffView(
            String buffId,
            String creatorId,
            String buffName,
            String buffDesc,
            String buffCategory,
            String buffCategoryLabel,
            Integer durationRounds,
            String effectDesc,
            String status,
            List<BuffEffectView> effects,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        /**
         * 单条视图的唯一装配点（详情 / 写接口回显 / 启停回显 / 列表都走它，形状只有一处定义）。
         *
         * @param categoryLabel 该类别码值的字典中文标签；`null` 时回落成码值本身
         */
        static BuffView of(BuffEntity buff, List<BuffEffectView> effects, String categoryLabel) {
            String category = buff.getBuffCategory();
            return new BuffView(
                    buff.getBuffId(), buff.getCreatorId(),
                    buff.getBuffName(), buff.getBuffDesc(),
                    category,
                    categoryLabel == null ? category : categoryLabel,
                    // 视图口径：历史行 / 未填按 1 读（§70.4 第 3 条「缺省 1」）。
                    // 定义层不存在 0——0 只可能出现在实例行的倒计时里。
                    buff.getDurationRounds() == null ? BuffService.DEFAULT_DURATION_ROUNDS
                            : buff.getDurationRounds(),
                    buff.getEffectDesc(), buff.getStatus(), effects,
                    buff.getCreatedAt(), buff.getUpdatedAt());
        }
    }
}

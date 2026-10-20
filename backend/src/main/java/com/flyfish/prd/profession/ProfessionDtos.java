package com.flyfish.prd.profession;

import java.time.LocalDateTime;

/**
 * 职业定义接口的传输对象（契约 §27.2 / §27.3，批次 20；批次 29 追加 `skillSlotLimit`）。
 *
 * 与 {@code RaceDtos} 同形：入参没有 `status`（启停走独立端点）、没有 `professionId`
 * （主键服务端生成），字段错误统一报 `40000` 且判定顺序由服务层掌握，
 * 所以不挂 Bean Validation（理由见 {@code ItemDtos}）。
 */
public final class ProfessionDtos {

    /**
     * 技能装配数量上限的缺省值：契约 §36.2 原文「库内为空时**按 3 读**」。
     *
     * 两个落点共用这一个数：读侧（视图把 null 读成 3）与写侧（请求不传时存 3）——
     * 否则"没传"与"历史空值"会读出两个不同的数。
     */
    public static final int DEFAULT_SKILL_SLOT_LIMIT = 3;

    private ProfessionDtos() {
    }

    /**
     * 建 / 改职业定义（**POST 与 PUT 同一套字段**）。
     *
     * PUT 是**整体替换**：名称必填、说明不传即清空，与种族定义同一条口径。
     * 批次 29 追加可选 `skillSlotLimit`（0~99）：**不传 = 3**（不是"保留旧值"）——
     * 整体替换语义的必然结果，与 §36.3「缺省 = 3」一致。
     */
    public record SaveProfessionRequest(
            String professionName,
            String professionDesc,
            Integer skillSlotLimit) {

        /**
         * 兼容只给两个字段的既有调用方（演示数据）：`skillSlotLimit` 取缺省 3。
         *
         * record 的紧凑构造之外再开一个两参构造，是为了不把"新增可选字段"变成
         * 对演示数据播种代码的强制改动——那属于批次 29 的写入范围之外。
         */
        public SaveProfessionRequest(String professionName, String professionDesc) {
            this(professionName, professionDesc, null);
        }
    }

    /**
     * 职业定义视图：既有 6 字段 + 批次 29 追加的 `skillSlotLimit`（契约 §36.3）。
     *
     * `skillSlotLimit` 放在 `professionDesc` 之后、`status` 之前：与字典 / 天赋 / 技能视图
     * "可变业务字段在前、状态与时间在后"的排法一致。库内为空时 `of` 把它读成 3。
     */
    public record ProfessionView(
            String professionId,
            String professionName,
            String professionDesc,
            Integer skillSlotLimit,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        static ProfessionView of(ProfessionEntity profession) {
            Integer skillSlotLimit = profession.getSkillSlotLimit() == null
                    ? DEFAULT_SKILL_SLOT_LIMIT
                    // 库内为空按 3 读；有值就原样出（0 是合法且有意义的值：不能装配技能）
                    : profession.getSkillSlotLimit();
            return new ProfessionView(
                    profession.getProfessionId(), profession.getProfessionName(),
                    profession.getProfessionDesc(), skillSlotLimit, profession.getStatus(),
                    profession.getCreatedAt(), profession.getUpdatedAt());
        }
    }
}

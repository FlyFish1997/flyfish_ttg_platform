package com.flyfish.prd.profession;

import java.time.LocalDateTime;

/**
 * 职业等级经验曲线接口的传输对象（契约 §50.2 / §50.3，批次 44）。
 *
 * 三个刻意的口径，与职业定义（{@link ProfessionDtos}）的写法一致：
 * 1. 入参**没有** `levelExpId`（主键服务端生成）、**没有** `status`（启停走独立端点）；
 * 2. 新增与修改是**两套请求**：新增收 `professionLevel` + `requiredExp`，修改**只收** `requiredExp`
 *    （§50.2 第 3 行「整体替换」——PUT 改不了等级，也改不了状态）；
 * 3. 不挂 Bean Validation：字段错误统一报 `40000`，判定顺序归服务层掌握（理由见 {@link ProfessionDtos}）。
 */
public final class ProfessionCurveDtos {

    private ProfessionCurveDtos() {
    }

    /**
     * 新增一行曲线：`professionLevel` 1..999、`requiredExp` 1..999999（契约 §50.3）。
     *
     * 新行**一律启用起步**（§50.2 第 2 行），所以请求里没有 `status`。
     */
    public record SaveProfessionCurveRequest(
            Integer professionLevel,
            Integer requiredExp) {
    }

    /**
     * 修改一行曲线：**只收** `requiredExp`（契约 §50.2 第 3 行）。
     *
     * 刻意只有一个字段——「改不了等级」不是靠服务层忽略多余字段实现的，而是**请求形状里就没有**，
     * 调用方想改等级只能停用旧行 + 新建（§50.1 第 3 条不提供删除）。
     */
    public record UpdateProfessionCurveRequest(
            Integer requiredExp) {
    }

    /**
     * 曲线行视图（契约 §50.2 末行）：7 个字段，字段名与契约正文逐一对应。
     *
     * 排法是「标识 → 业务字段 → 状态与时间」，与 {@link ProfessionDtos.ProfessionView} 同序。
     */
    public record ProfessionCurveView(
            String levelExpId,
            String professionId,
            Integer professionLevel,
            Integer requiredExp,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        static ProfessionCurveView of(ProfessionLevelExpEntity row) {
            return new ProfessionCurveView(
                    row.getProfessionLevelExpId(), row.getProfessionId(), row.getProfessionLevel(),
                    row.getRequiredExp(), row.getStatus(), row.getCreatedAt(), row.getUpdatedAt());
        }
    }
}

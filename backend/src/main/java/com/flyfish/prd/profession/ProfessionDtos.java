package com.flyfish.prd.profession;

import java.time.LocalDateTime;

/**
 * 职业定义接口的传输对象（契约 §27.2 / §27.3，批次 20）。
 *
 * 与 {@code RaceDtos} 同形：入参没有 `status`（启停走独立端点）、没有 `professionId`
 * （主键服务端生成），字段错误统一报 `40000` 且判定顺序由服务层掌握，
 * 所以不挂 Bean Validation（理由见 {@code ItemDtos}）。
 */
public final class ProfessionDtos {

    private ProfessionDtos() {
    }

    /**
     * 建 / 改职业定义（**POST 与 PUT 同一套字段**）。
     *
     * PUT 是**整体替换**：名称必填、说明不传即清空，与种族定义同一条口径。
     */
    public record SaveProfessionRequest(String professionName, String professionDesc) {
    }

    /** 职业定义视图：字段顺序与契约 §27.3 的响应列表一致。 */
    public record ProfessionView(
            String professionId,
            String professionName,
            String professionDesc,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        static ProfessionView of(ProfessionEntity profession) {
            return new ProfessionView(
                    profession.getProfessionId(), profession.getProfessionName(),
                    profession.getProfessionDesc(), profession.getStatus(),
                    profession.getCreatedAt(), profession.getUpdatedAt());
        }
    }
}

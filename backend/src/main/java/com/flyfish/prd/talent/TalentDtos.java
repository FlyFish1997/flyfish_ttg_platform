package com.flyfish.prd.talent;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 天赋定义接口的传输对象（批次 29，契约 §36.3）。
 *
 * 与其它定义表一致的纪律：
 *
 * 1. **入参里没有 `status`**：新建恒启用，启停是独立的 `enable` / `disable` 端点；
 *    也没有 `talentId`（主键服务端生成），没有 `effects` 之外的推导字段。
 * 2. **不挂 Bean Validation**：字段错误统一报 `40000`，而「名称 → 描述 → 效果说明 → 类型 →
 *    等级 → 效果」是契约 §36.4 的顺序；交给 {@code @NotBlank} / {@code @Size} 会把顺序交给框架
 *    （与 {@code ItemDtos} / {@code RaceDtos} 同一条理由）。
 *
 * `effects` 的形状与物品定义同形（`{attrCode, numValue}`）：属性码取字典 {@code CHAR_ATTR}，
 * 数值可为负；落库在 {@code T_ATTR_VALUE}（{@code owner_type = TALENT}）。
 */
public final class TalentDtos {

    private TalentDtos() {
    }

    /** `effects` 的一项：属性码 + 数值（与物品定义 §26.2 同形）。 */
    public record EffectInput(String attrCode, Integer numValue) {
    }

    /** 出参里的一项效果（与入参同形）。 */
    public record EffectView(String attrCode, Integer numValue) {
    }

    /**
     * 建 / 改天赋定义（**POST 与 PUT 同一套字段**，契约 §36.3）。
     *
     * 因此 PUT 是**整体替换**：名称 / 类型 / 等级必填，描述 / 效果说明不传即清空，
     * `effects` 不传 = 这件天赋没有固有修正（清空），不是"这一项不改"。
     * 不收 `status`（启停走独立端点）。
     *
     * 批次 47（契约 §52.5）加 `firstStrike`：**可选、缺省 0**、只收 0 / 1（否则 `40000`，
     * 应用层校验第 68 条）；同一条「整体替换」语义——PUT 不传即回到 0（不声明必然先手）。
     */
    public record SaveTalentRequest(
            String talentName,
            String talentDesc,
            String talentType,
            Integer talentLevel,
            String effectDesc,
            Integer firstStrike,
            List<EffectInput> effects) {
    }

    /**
     * 天赋定义视图：字段顺序与契约 §36.3 的 `TalentView` 一致（10 项，`effects` 在其间）；
     * 批次 47（契约 §52.5）加 `firstStrike`（按列顺序落在 `effects` 与 `status` 之间），共 11 项。
     */
    public record TalentView(
            String talentId,
            String talentName,
            String talentDesc,
            String talentType,
            Integer talentLevel,
            String effectDesc,
            List<EffectView> effects,
            Integer firstStrike,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        static TalentView of(TalentEntity talent, List<EffectView> effects) {
            return new TalentView(
                    talent.getTalentId(), talent.getTalentName(), talent.getTalentDesc(),
                    talent.getTalentType(), talent.getTalentLevel(), talent.getEffectDesc(), effects,
                    // 视图口径：NULL（历史行 / 未填）→ 0，前端不必区分 null 与 0（契约 §52.5）
                    talent.getFirstStrike() == null ? 0 : talent.getFirstStrike(),
                    talent.getStatus(), talent.getCreatedAt(), talent.getUpdatedAt());
        }
    }
}

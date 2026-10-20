package com.flyfish.prd.skill;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 技能定义接口的传输对象（批次 29，契约 §36.3）。
 *
 * 与 {@code TalentDtos} 同形，多两个消耗字段与 `costDesc`；同样的纪律：
 * 入参没有 `status` / `skillId`，不挂 Bean Validation（判定顺序由服务层掌握，
 * 理由见 {@code ItemDtos}），PUT 是整体替换（不传即清空）。
 *
 * `costPointType` / `costAmount` 是**成对的**（§36.4）：类型为空时不消耗点数、数量必须为 0；
 * 类型非空时数量 1~999。读响应里 `costAmount` 恒有值（不消耗时为 0，不是 null）。
 */
public final class SkillDtos {

    private SkillDtos() {
    }

    /** `effects` 的一项：属性码 + 数值（与物品 / 天赋定义同形）。 */
    public record EffectInput(String attrCode, Integer numValue) {
    }

    /** 出参里的一项效果（与入参同形）。 */
    public record EffectView(String attrCode, Integer numValue) {
    }

    /** 建 / 改技能定义（**POST 与 PUT 同一套字段**，契约 §36.3）。 */
    public record SaveSkillRequest(
            String skillName,
            String skillDesc,
            String skillType,
            Integer skillLevel,
            String effectDesc,
            String costDesc,
            String costPointType,
            Integer costAmount,
            List<EffectInput> effects) {
    }

    /** 技能定义视图：字段顺序与契约 §36.3 的 `SkillView` 一致（13 项，`effects` 在其间）。 */
    public record SkillView(
            String skillId,
            String skillName,
            String skillDesc,
            String skillType,
            Integer skillLevel,
            String effectDesc,
            String costDesc,
            String costPointType,
            Integer costAmount,
            List<EffectView> effects,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        static SkillView of(SkillEntity skill, List<EffectView> effects) {
            return new SkillView(
                    skill.getSkillId(), skill.getSkillName(), skill.getSkillDesc(),
                    skill.getSkillType(), skill.getSkillLevel(), skill.getEffectDesc(),
                    skill.getCostDesc(), skill.getCostPointType(), skill.getCostAmount(),
                    effects, skill.getStatus(), skill.getCreatedAt(), skill.getUpdatedAt());
        }
    }
}

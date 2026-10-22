package com.flyfish.prd.characterability;

import com.flyfish.prd.skill.SkillDtos;
import com.flyfish.prd.talent.TalentDtos;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 角色卡能力接口的传输对象（批次 30，契约 §37.3）。
 *
 * 三个刻意的形状选择：
 *
 * 1. **行视图把定义字段摊进来**（名称 / 类型 / 等级 / 效果 / 消耗）：卡面板要显示
 *    「这是哪个天赋、什么效果」，一次请求就够了；定义本身另有自己的 GET 接口
 *    （与角色持有物品列表摊物品字段同一条口径）。
 * 2. **`sourceType` / `sourceId` 是行自己的字段**，不是定义的：同一天赋可以从种族自带，
 *    也可以是商家手动授予，前端「来源」列读这两个字段（§37.2）。
 * 3. **`effects` 复用定义层的元素形状**（{@code {attrCode, numValue}}）：天赋 / 技能的效果
 *    都来自 `T_ATTR_VALUE`（`owner_type = TALENT / SKILL`），没必要再造一种元素形状。
 *
 * 定义行理论上不会被删（本批不提供删除），但「引用的定义物理缺失」时视图字段出 `null`
 * 而不是抛 500——那是数据问题，不该让整个面板打不开。
 */
public final class CharacterAbilityDtos {

    private CharacterAbilityDtos() {
    }

    /** 授予天赋：body `{talentId}`。 */
    public record GrantTalentRequest(String talentId) {
    }

    /** 授予技能：body `{skillId}`。 */
    public record GrantSkillRequest(String skillId) {
    }

    /**
     * 角色卡能力面板视图（GET / refresh 同一形状）：
     * `{characterId, skillSlotLimit, equippedSkillCount, talents, skills}`。
     *
     * `skillSlotLimit` = 卡**当前职业**的 `skill_slot_limit`（库内空 / 无职业 → 3）；
     * `equippedSkillCount` = 当前 `EQUIPPED` 的技能行数。两个一起给，前端才能直接显示「2 / 3」。
     */
    public record CharacterAbilitiesView(
            String characterId,
            Integer skillSlotLimit,
            Integer equippedSkillCount,
            List<CharacterTalentView> talents,
            List<CharacterSkillView> skills) {
    }

    /** 角色天赋行视图：契约 §37.3 的 12 项。 */
    public record CharacterTalentView(
            String characterTalentId,
            String talentId,
            String talentName,
            String talentType,
            Integer talentLevel,
            String effectDesc,
            List<TalentDtos.EffectView> effects,
            String sourceType,
            String sourceId,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        static CharacterTalentView of(CharacterTalentEntity row, TalentDtos.TalentView definition) {
            return new CharacterTalentView(
                    row.getCharacterTalentId(), row.getTalentId(),
                    definition == null ? null : definition.talentName(),
                    definition == null ? null : definition.talentType(),
                    definition == null ? null : definition.talentLevel(),
                    definition == null ? null : definition.effectDesc(),
                    definition == null ? List.of() : definition.effects(),
                    row.getSourceType(), row.getSourceId(), row.getStatus(),
                    row.getCreatedAt(), row.getUpdatedAt());
        }
    }

    /**
     * 角色技能行视图：契约 §37.3 的 14 项 + 批次 32 的 `buffDurationRounds`（15 项，
     * 按定义字段顺序落在 `costAmount` 与 `effects` 之间）。
     */
    public record CharacterSkillView(
            String characterSkillId,
            String skillId,
            String skillName,
            String skillType,
            Integer skillLevel,
            String effectDesc,
            String costPointType,
            Integer costAmount,
            Integer buffDurationRounds,
            List<SkillDtos.EffectView> effects,
            String sourceType,
            String sourceId,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        static CharacterSkillView of(CharacterSkillEntity row, SkillDtos.SkillView definition) {
            return new CharacterSkillView(
                    row.getCharacterSkillId(), row.getSkillId(),
                    definition == null ? null : definition.skillName(),
                    definition == null ? null : definition.skillType(),
                    definition == null ? null : definition.skillLevel(),
                    definition == null ? null : definition.effectDesc(),
                    definition == null ? null : definition.costPointType(),
                    definition == null ? null : definition.costAmount(),
                    definition == null ? null : definition.buffDurationRounds(),
                    definition == null ? List.of() : definition.effects(),
                    row.getSourceType(), row.getSourceId(), row.getStatus(),
                    row.getCreatedAt(), row.getUpdatedAt());
        }
    }

    /**
     * 战斗外施放技能的响应（批次 32 / §39.3 的 `SkillCastView`；批次 34 / §41.3 加 `states`）。
     *
     * `characterId` / `characterSkillId` 是**施放者**（`characterSkillId` 与扣点都落在它身上）；
     * `states` 是本次施放**新生成的角色状态**——战斗外目标就是施放者本人，
     * 战役内端点（§41.3 第 3 行）目标可以是本战役任意角色卡，此时每条状态的 `characterId` 是**目标**。
     *
     * 点数字段：`pointType` / `costAmount` 来自技能定义；不消耗点数（类型为空或数量 0）时
     * `pointType` / `pointBefore` / `pointAfter` 三者为 `null`（没有被动用的点数池）。
     */
    public record SkillCastView(
            String characterId,
            String characterSkillId,
            String skillId,
            String skillName,
            String pointType,
            Integer costAmount,
            Integer pointBefore,
            Integer pointAfter,
            List<CharacterStateDtos.CharacterStateView> states) {
    }
}

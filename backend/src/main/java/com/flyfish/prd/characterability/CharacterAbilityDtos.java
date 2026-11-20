package com.flyfish.prd.characterability;

import com.flyfish.prd.skill.SkillDtos;
import com.flyfish.prd.talent.TalentDtos;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 角色卡能力接口的传输对象（契约 §37.3）。
 *
 * 三个刻意的形状选择：
 *
 * 1. **行视图把定义字段摊进来**（名称 / 类型 / 等级 / 效果 / 消耗）：卡面板要显示
 *    「这是哪个天赋、什么效果」，一次请求就够了；定义本身另有自己的 GET 接口
 *    （与角色持有物品列表摊物品字段同一条口径）。
 * 2. **`sourceType` / `sourceId` 是行自己的字段**，不是定义的：同一天赋可以从种族自带，
 *    也可以是商家手动授予，前端「来源」列读这两个字段（§37.2）。
 * 3. **`effects` 复用定义层的元素形状**（{@code {attrCode,numValue}}）：天赋 / 技能的效果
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
     * 施放请求里的一条「物品消耗选哪件」（契约 §39.6）：`skillCostId` = 技能消耗行 id
     * （来自 `SkillView.costs[].skillCostId`），`characterItemId` = 要扣的持有行 id。
     *
     * 只在技能有「物品」消耗且候选**多于一件**时必须给；只有一件时候选自动选中。
     */
    public record CostItemChoice(String skillCostId, String characterItemId) {
    }

    /** 施放请求体（三个施放入口共用；`costItems` 可空 = 物品消耗都只有一件候选）。 */
    public record SkillCastRequest(List<CostItemChoice> costItems) {
    }

    /**
     * 一条消耗的结算结果（契约 §39.6 / `SkillCastView.costs`）：
     * `before` / `after` 是本次扣减前后的当前值（物品则是件数）；物品消耗另带物品与持有行 id。
     */
    public record SkillCostResult(
            String costType,
            /** 数量口径（契约 §107）：FIXED / PERCENT。 */
            String amountMode,
            /** 定义里填的数量：FIXED 是件数、PERCENT 是百分比。 */
            Integer costAmount,
            /** 本次实际扣减的数量（PERCENT 已按上限折算并至少 1）。 */
            Integer amount,
            Integer before,
            Integer after,
            String itemId,
            String itemName,
            String characterItemId) {
    }

    /**
     * 角色卡能力面板视图（GET / refresh 同一形状）：
     * `{characterId, skillSlotLimit, equippedSkillCount, talents, skills, skippedSkills}`。
     *
     * `skillSlotLimit` = 卡**当前职业**的 `skill_slot_limit`（库内空 / 无职业 → 3）；
     * `equippedSkillCount` = 当前**已授予**的技能行数（契约 §94：授予即装配，行在 = 已授予）。
     * 两个一起给，前端才能直接显示「2 / 3」。
     *
     * `skippedSkills`：**只有 refresh 会填**（GET 恒空数组）。刷新同步时自带技能超过剩余槽位、
     * 因而不授予的那些，点名返回给界面提示（契约 §94.3 第 4 条）。
     */
    public record CharacterAbilitiesView(
            String characterId,
            Integer skillSlotLimit,
            Integer equippedSkillCount,
            List<CharacterTalentView> talents,
            List<CharacterSkillView> skills,
            List<SkippedSkillView> skippedSkills) {
    }

    /** 刷新同步时因**槽位不足**没有授予的自带技能（契约 §94.3）：`{skillId, skillName}`。 */
    public record SkippedSkillView(String skillId, String skillName) {
    }

    /** 角色天赋行视图：契约 §37.3 的 12 项 + 图标两项 + 描述（契约 §94.2）。 */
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
            LocalDateTime updatedAt,
            /** 图标**生效值**（默认素材通用规则 §25 R4：没自定义就是默认天赋图标，永不为 `null`）。 */
            String iconUrl,
            /** `true` = 这个天赋没有自定义图标，`iconUrl` 是默认图（§25 R4）。 */
            boolean iconIsDefault,
            /** 天赋描述（详情抽屉用；定义物理缺失时为 `null`）。 */
            String description) {

        static CharacterTalentView of(CharacterTalentEntity row, TalentDtos.TalentView definition) {
            return new CharacterTalentView(
                    row.getCharacterTalentId(), row.getTalentId(),
                    definition == null ? null : definition.talentName(),
                    definition == null ? null : definition.talentType(),
                    definition == null ? null : definition.talentLevel(),
                    definition == null ? null : definition.effectDesc(),
                    definition == null ? List.of() : definition.effects(),
                    row.getSourceType(), row.getSourceId(), row.getStatus(),
                    row.getCreatedAt(), row.getUpdatedAt(),
                    // 生效值 + 是否默认（§25 R3 / R4）。解析只走 DefaultAssets，不在这里重写「空白补默认图」
                    definition == null
                            ? com.flyfish.prd.asset.DefaultAssets.defaultTalentIconUrl()
                            : definition.iconUrl(),
                    definition == null || definition.iconIsDefault(),
                    definition == null ? null : definition.talentDesc());
        }
    }

    /**
     * 角色技能行视图：契约 §37.3 的 14 项 + 的 `buffDurationRounds`（15 项，
     * 按定义字段顺序落在 `costAmount` 与 `effects` 之间）
     * + 界面展示用的定义字段（契约 §94.2：图标两项 + 描述 + 释放距离 / 作用距离 / 必然先手）。
     */
    public record CharacterSkillView(
            String characterSkillId,
            String skillId,
            String skillName,
            String skillType,
            /** 技能基础伤害（契约 §107）：0~999；历史 NULL → 0。 */
            Integer damageValue,
            String effectDesc,
            /** 消耗明细（契约 §39.6）：无行 = 空数组，按 `sortNo` 升序。 */
            List<SkillDtos.SkillCostView> costs,
            Integer buffDurationRounds,
            List<SkillDtos.EffectView> effects,
            String sourceType,
            String sourceId,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            /** 图标**生效值**（默认素材通用规则 §25 R4：没自定义就是默认技能图标，永不为 `null`）。 */
            String iconUrl,
            /** `true` = 这个技能没有自定义图标，`iconUrl` 是默认图（§25 R4）。 */
            boolean iconIsDefault,
            /** 技能描述（详情抽屉用；定义物理缺失时为 `null`）。 */
            String description,
            /** 释放距离（契约 §59 / §77：0 = 只作用于自身；契约 §94.2 加进视图）。 */
            Integer useRange,
            /** 作用距离（契约 §76.2：0 = 只作用释放点那一格）。 */
            Integer effectRange,
            /** 必然先手（契约 §52.5：0/1）。 */
            Integer firstStrike) {

        static CharacterSkillView of(CharacterSkillEntity row, SkillDtos.SkillView definition) {
            return new CharacterSkillView(
                    row.getCharacterSkillId(), row.getSkillId(),
                    definition == null ? null : definition.skillName(),
                    definition == null ? null : definition.skillType(),
                    definition == null ? null : definition.damageValue(),
                    definition == null ? null : definition.effectDesc(),
                    definition == null ? List.of() : definition.costs(),
                    definition == null ? null : definition.buffDurationRounds(),
                    definition == null ? List.of() : definition.effects(),
                    row.getSourceType(), row.getSourceId(), row.getStatus(),
                    row.getCreatedAt(), row.getUpdatedAt(),
                    definition == null
                            ? com.flyfish.prd.asset.DefaultAssets.defaultSkillIconUrl()
                            : definition.iconUrl(),
                    definition == null || definition.iconIsDefault(),
                    definition == null ? null : definition.skillDesc(),
                    definition == null ? null : definition.useRange(),
                    definition == null ? null : definition.effectRange(),
                    definition == null ? null : definition.firstStrike());
        }
    }

    /**
     * 战斗外施放技能的响应（§39.3 的 `SkillCastView`；§41.3 加 `states`）。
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
            /** 本次实际扣减的消耗（契约 §39.6）：没消耗 = 空数组，不是 `null`。 */
            List<SkillCostResult> costs,
            List<CharacterStateDtos.CharacterStateView> states) {
    }
}

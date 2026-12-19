package com.flyfish.prd.mcp;

import org.springframework.ai.mcp.annotation.McpToolParam;

import java.util.List;

/**
 * MCP 适配层「定义与价格」写工具的专用入参形状。
 *
 * <p>与 {@link McpToolInputs} 同一条纪律：逐个组件显式标 {@code required}，可选数值一律用包装类型，
 * 列表 {@code null} 原样交给 Service 归一；这些 record 只负责「形状 + 必填标注」，不含任何业务规则。
 *
 * <p>物品 / 技能 / 天赋的 update 入参与对应 create 入参的字段集**完全一致**，只是多一个主键，
 * 因为 PUT 是整体替换（缺省即清空 / 回默认）。
 */
public final class McpDefinitionInputs {

    private McpDefinitionInputs() {
    }

    // ---------- 物品 ----------

    /** `update_item` 的入参：主键 + 与 `create_item` 完全相同的 20 个字段。 */
    public record UpdateItemInput(
            @McpToolParam(description = "要修改的物品定义ID（必填）", required = true) String itemId,
            @McpToolParam(description = "物品名称（必填）", required = true) String itemName,
            @McpToolParam(description = "物品类型码（必填，取字典 ITEM_TYPE，如 WEAPON / CONSUMABLE）",
                    required = true) String itemType,
            @McpToolParam(description = "体积（必填，整数）", required = true) Integer volume,
            @McpToolParam(description = "装备部位（可选；仅装备类可填，其它类型必须不填）", required = false)
            String armorPart,
            @McpToolParam(description = "背包容量（可选；仅背包类可填，其它类型必须不填）", required = false)
            Integer capacity,
            @McpToolParam(description = "物品说明（可选）", required = false) String itemDesc,
            @McpToolParam(description = "效果说明（可选）", required = false) String effectDesc,
            @McpToolParam(description = "治疗量（可选；仅消耗品可 > 0，缺省 0 = 不治疗）", required = false)
            Integer healAmount,
            @McpToolParam(description = "武器伤害（可选；仅武器可 > 0，缺省 0）", required = false)
            Integer weaponDamage,
            @McpToolParam(description = "持握方式（可选；仅武器可填，缺省 ONE_HAND）", required = false)
            String handHoldMode,
            @McpToolParam(description = "是否可堆叠：0 / 1（可选）", required = false) Integer stackable,
            @McpToolParam(description = "是否货币：0 / 1（可选；与 itemType = CURRENCY 必须一致）",
                    required = false) Integer isCurrency,
            @McpToolParam(description = "是否必然先手：0 / 1（可选，缺省 0）", required = false)
            Integer firstStrike,
            @McpToolParam(description = "是否拥有复活效果：0 / 1（可选，缺省 0）", required = false)
            Integer reviveEffect,
            @McpToolParam(description = "攻击距离（可选；仅武器可填，缺省 1，1~99）", required = false)
            Integer attackRange,
            @McpToolParam(description = "使用距离（可选，缺省 1，0~99；0 = 只可作用于自身）", required = false)
            Integer useRange,
            @McpToolParam(description = "作用距离（可选，缺省 0，0~99；作用范围半径）", required = false)
            Integer effectRange,
            @McpToolParam(description = "图标地址（可选）；不传 = 用默认物品图标", required = false) String iconUrl,
            @McpToolParam(description = "固有属性修正数组（可选）；不传 = 没有固有修正（整体替换会清空）",
                    required = false) List<McpToolInputs.EffectInput> effects,
            @McpToolParam(description = "增减益数组（可选）；不传 = 清空全部增减益行", required = false)
            List<McpToolInputs.ItemBuffInput> buffs) {
    }

    // ---------- 技能 ----------

    /** `update_skill` 的入参：主键 + 与 `create_skill` 完全相同的字段。 */
    public record UpdateSkillInput(
            @McpToolParam(description = "要修改的技能定义ID（必填）", required = true) String skillId,
            @McpToolParam(description = "技能名称（必填）", required = true) String skillName,
            @McpToolParam(description = "技能类型码（必填，如 ACTIVE / PASSIVE）", required = true)
            String skillType,
            @McpToolParam(description = "技能基础伤害（可选，0~999，缺省 0；只在「技能伤害」行动生效）",
                    required = false) Integer damageValue,
            @McpToolParam(description = "技能说明（可选）", required = false) String skillDesc,
            @McpToolParam(description = "效果说明（可选）", required = false) String effectDesc,
            @McpToolParam(description = "消耗说明（可选）", required = false) String costDesc,
            @McpToolParam(description = "消耗明细数组（可选）；每条 {costType, costAmount, amountMode, itemId, itemType}；"
                    + "不传 = 清空全部消耗", required = false)
            List<McpToolInputs.SkillCostInput> costs,
            @McpToolParam(description = "增减益持续回合（可选；被动技能由服务端归一为无限回合）",
                    required = false) Integer buffDurationRounds,
            @McpToolParam(description = "是否必然先手：0 / 1（可选，缺省 0）", required = false)
            Integer firstStrike,
            @McpToolParam(description = "是否拥有复活效果：0 / 1（可选，缺省 0）", required = false)
            Integer reviveEffect,
            @McpToolParam(description = "使用距离（可选，缺省 1，0~99；0 = 只可作用于自身）", required = false)
            Integer useRange,
            @McpToolParam(description = "作用距离（可选，缺省 0，0~99；作用范围半径）", required = false)
            Integer effectRange,
            @McpToolParam(description = "图标地址（可选）；不传 = 用默认技能图标", required = false) String iconUrl,
            @McpToolParam(description = "固有属性修正数组（可选）；不传 = 清空固有修正", required = false)
            List<McpToolInputs.EffectInput> effects,
            @McpToolParam(description = "增减益数组（可选）；不传 = 清空全部增减益行", required = false)
            List<McpToolInputs.SkillBuffInput> buffs,
            @McpToolParam(description = "范围类型（可选）：SINGLE 单体 / AREA 范围；不传按 effectRange 推断"
                    + "（0 → 单体、> 0 → 范围）；单体且 effectRange > 0 → 40000", required = false)
            String rangeType,
            @McpToolParam(description = "冷却回合（可选，0~99，缺省 0 = 不冷却）", required = false)
            Integer cooldownRounds) {
    }

    // ---------- 天赋 ----------

    /** `update_talent` 的入参：主键 + 与 `create_talent` 完全相同的 6 个字段。 */
    public record UpdateTalentInput(
            @McpToolParam(description = "要修改的天赋定义ID（必填）", required = true) String talentId,
            @McpToolParam(description = "天赋名称（必填）", required = true) String talentName,
            @McpToolParam(description = "天赋说明（可选）", required = false) String talentDesc,
            @McpToolParam(description = "效果说明（可选）", required = false) String effectDesc,
            @McpToolParam(description = "是否必然先手：0 / 1（可选，缺省 0）", required = false)
            Integer firstStrike,
            @McpToolParam(description = "图标地址（可选）；不传 = 用默认天赋图标", required = false) String iconUrl,
            @McpToolParam(description = "固有属性修正数组（可选）；不传 = 清空固有修正", required = false)
            List<McpToolInputs.EffectInput> effects) {
    }

    // ---------- 增减益 ----------

    /** 增减益效果行：目标 + 属性码 + 数值。取值约束由 BuffService 校验。 */
    public record BuffEffectInput(
            @McpToolParam(description = "效果目标（必填，取字典 BUFF_EFFECT_TARGET，如 ATTR）",
                    required = true) String effectTarget,
            @McpToolParam(description = "属性码（可选；仅 effectTarget = ATTR 时必填，取字典 CHAR_ATTR；"
                    + "其它目标必须为空）", required = false) String attrCode,
            @McpToolParam(description = "效果数值（必填，非 0 且绝对值 ≤ 999，可为负）",
                    required = true) Integer effectValue) {
    }

    /** `create_buff` 的入参：与 BuffDtos.SaveBuffRequest 同形的 7 个字段。 */
    public record CreateBuffInput(
            @McpToolParam(description = "增减益名称（必填）", required = true) String buffName,
            @McpToolParam(description = "增减益说明（可选）", required = false) String buffDesc,
            @McpToolParam(description = "增减益类别（必填，取字典 BUFF_CATEGORY 的启用码值）",
                    required = true) String buffCategory,
            @McpToolParam(description = "持续回合（可选，1~99，缺省 1）", required = false)
            Integer durationRounds,
            @McpToolParam(description = "效果说明（可选）", required = false) String effectDesc,
            @McpToolParam(description = "能否对固定物建筑生效：0 / 1（可选，缺省 0）", required = false)
            Integer affectBuilding,
            @McpToolParam(description = "效果行数组（必填，至少 1 条）", required = true)
            List<BuffEffectInput> effects) {
    }

    /** `update_buff` 的入参：主键 + 与 `create_buff` 完全相同的 7 个字段。 */
    public record UpdateBuffInput(
            @McpToolParam(description = "要修改的增减益定义ID（必填）", required = true) String buffId,
            @McpToolParam(description = "增减益名称（必填）", required = true) String buffName,
            @McpToolParam(description = "增减益说明（可选）", required = false) String buffDesc,
            @McpToolParam(description = "增减益类别（必填，取字典 BUFF_CATEGORY 的启用码值）",
                    required = true) String buffCategory,
            @McpToolParam(description = "持续回合（可选，1~99，缺省 1）", required = false)
            Integer durationRounds,
            @McpToolParam(description = "效果说明（可选）", required = false) String effectDesc,
            @McpToolParam(description = "能否对固定物建筑生效：0 / 1（可选，缺省 0）", required = false)
            Integer affectBuilding,
            @McpToolParam(description = "效果行数组（必填，至少 1 条；整体替换）", required = true)
            List<BuffEffectInput> effects) {
    }

    // ---------- 定价 ----------

    /** `set_skill_price` 的入参：设价 / 改价（upsert，同时置 ENABLED）。 */
    public record SetSkillPriceInput(
            @McpToolParam(description = "技能定义ID（必填）", required = true) String skillId,
            @McpToolParam(description = "计价货币物品ID（必填，必须存在、启用且 isCurrency = 1）",
                    required = true) String currencyItemId,
            @McpToolParam(description = "价格（必填，整数 1~999999）", required = true) Integer price) {
    }

    /** `set_talent_price` 的入参：设价 / 改价（upsert，同时置 ENABLED）。 */
    public record SetTalentPriceInput(
            @McpToolParam(description = "天赋定义ID（必填）", required = true) String talentId,
            @McpToolParam(description = "计价货币物品ID（必填，必须存在、启用且 isCurrency = 1）",
                    required = true) String currencyItemId,
            @McpToolParam(description = "价格（必填，整数 1~999999）", required = true) Integer price) {
    }
}

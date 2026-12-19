package com.flyfish.prd.mcp;

import org.springframework.ai.mcp.annotation.McpToolParam;

import java.util.List;

/**
 * MCP **新建类写工具**的专用入参形状（契约见 `docs/MCP适配层.md` §3.3 与 §10）。
 *
 * ## 为什么不直接复用业务 DTO
 *
 * 这是**实测出来的硬约束**，不是风格选择。
 *
 * Spring AI 2.0.1 生成工具入参 schema 时走的是
 * {@code McpJsonSchemaGenerator} + {@code McpSpringAiSchemaModule} 这一套：
 * 字段的 `required` 先问 {@link McpToolParam#required()}，**annotation 不在就回落成"必填"**
 * （那个抽象基类的 `PROPERTY_REQUIRED_FALSE_BY_DEFAULT` 选项本模块**没有传**，
 * 于是一路落到 `requiredByDefault = true`）。
 *
 * 后果很具体：直接拿 {@code ItemDtos.SaveItemRequest} 当入参，**全部 20 项都会进 `required`**，
 * AI 客户端会以为 `armorPart` / `effects` / `buffs` 这些也该填——而它们的业务口径恰恰是
 * 「缺省 = 不填」（例如 `armorPart` 在非装备类型上**必须为空**）。
 * 于是这里给每个工具单独写一份 record，**逐个组件标 {@code required}**：
 * 标 true 的与接口契约的必填项一一对应，其它一律 false。
 *
 * ## 三条保持不变的约束
 *
 * - **凡是「没传」有意义的数值一律用 `Integer`，不用 `int`**：`int` 会把「没传」变成 `0`，
 *   而 `0` 在多数列上是**合法值**（如 `moveCost` / `stackable`），静默改语义比报错难查得多。
 * - **列表字段 `null` 就是「没给」**：交给 Service 归一（它们已经区分 `null` 与空数组）。
 *   这里**不塞空数组**顶替 `null`。
 * - **不含身份与状态**：没有 `creatorId` / `userId` / `ownerId` / `status` / `characterKind`。
 *   这些都来自服务端（{@code CurrentUser} 与 Service 的初始状态口径），请求体里根本不存在这一项。
 *
 * ## 与业务 DTO 的关系
 *
 * 这些 record 只负责「形状 + 必填标注」，**不含任何规则**。真正的映射发生在
 * {@link McpCreateTools} 里：逐项 `new XxxDtos.SaveXxxRequest(...)` 之后直接交给既有 Service。
 */
public final class McpToolInputs {

    private McpToolInputs() {
    }

    // ---------- 剧本 / 章节 / 地图 / 建筑 ----------

    /**
     * `create_scenario` 的入参：只有剧本名必填（契约 §2.2）。
     *
     * `worldviewId` / `coverUrl` 为空都合法：不挂世界观、用默认封面——
     * 默认封面的补全是**读侧**行为，这里不填任何默认值。
     */
    public record CreateScenarioInput(
            @McpToolParam(description = "剧本名称（必填）", required = true) String scenarioName,
            @McpToolParam(description = "剧本简介（可选）", required = false) String scenarioSummary,
            @McpToolParam(description = "要挂载的世界观ID（可选）；不传 = 不挂世界观。"
                    + "可先用 list_* / 世界观相关接口拿到 id", required = false) String worldviewId,
            @McpToolParam(description = "封面图地址（可选）；不传 / 空 = 用默认封面", required = false)
            String coverUrl) {
    }

    /**
     * `create_scenario_chapter` 的入参：剧本归属、章节序号、章节名必填。
     *
     * `chapterNo` 用 `Integer` 而不是 `int`：缺省是「没填」，不是「第 0 章」。
     * 这一项服务层入参恰好是原始类型 `int`，所以由 {@link McpCreateTools} 显式拦一条必填提示（见那里的注释）。
     */
    public record CreateScenarioChapterInput(
            @McpToolParam(description = "所属剧本ID（必填，必须是当前身份创建的剧本）", required = true)
            String scenarioId,
            @McpToolParam(description = "章节序号（必填，整数，在同一剧本内唯一）", required = true) Integer chapterNo,
            @McpToolParam(description = "章节名称（必填）", required = true) String chapterName,
            @McpToolParam(description = "章节正文（可选）", required = false) String chapterContent) {
    }

    /**
     * `create_map` 的入参：章节归属、地图名、行/列数、地图类型必填。
     *
     * 行/列数在服务层有 1..200 与 n×m ≤ 40000 的上限（越界 `40005`），
     * **不在这里重复一遍**——那正是「第二套真源」。
     */
    public record CreateMapInput(
            @McpToolParam(description = "所属章节ID（必填，必须是当前身份的章节；一章只能有一张图）",
                    required = true) String chapterId,
            @McpToolParam(description = "地图名称（必填）", required = true) String mapName,
            @McpToolParam(description = "行数（必填，整数）", required = true) Integer rowCount,
            @McpToolParam(description = "列数（必填，整数）", required = true) Integer colCount,
            @McpToolParam(description = "地图类型码（必填）", required = true) String mapType,
            @McpToolParam(description = "地图效果说明（可选）", required = false) String effectDesc) {
    }

    /**
     * `create_building` 的入参：建筑名 + **非空**的格子数组。
     *
     * 形状规则（每格必须有 `cellType`、至少一个出入口、出入口须在边缘且可通行……）
     * 全在 `BuildingService#assertShapeValid` 里，这里只描述字段。
     */
    public record CreateBuildingInput(
            @McpToolParam(description = "建筑名称（必填）", required = true) String buildingName,
            @McpToolParam(description = "建筑说明（可选）", required = false) String buildingDesc,
            @McpToolParam(description = "是否可摧毁：0 / 1（可选，缺省由服务端补）", required = false)
            Integer destructible,
            @McpToolParam(description = "建筑形状：格子数组（必填，至少一格，且至少一个出入口）",
                    required = true) List<CellInput> cells) {
    }

    /**
     * 建筑的一格（局部坐标）。
     *
     * `rowNo` / `colNo` / `cellType` 必填：坐标缺了无法定位，类型缺了既没法渲染也没法判通行
     * （契约 §12：格子不许无类型）。`passable` / `moveCost` 有天然默认值（1 / 1），可省。
     */
    public record CellInput(
            @McpToolParam(description = "行号（必填，0 起的局部坐标）", required = true) Integer rowNo,
            @McpToolParam(description = "列号（必填，0 起的局部坐标）", required = true) Integer colNo,
            @McpToolParam(description = "格子类型（必填，如 GRASS / STONE / WATER）", required = true) String cellType,
            @McpToolParam(description = "是否可通行：0 / 1（可选，缺省 1）", required = false) Integer passable,
            @McpToolParam(description = "移动消耗（可选，缺省 1）", required = false) Integer moveCost,
            @McpToolParam(description = "格子效果说明（可选）", required = false) String effectDesc,
            @McpToolParam(description = "是否出入口：0 / 1（可选）", required = false) Integer isEntrance) {
    }

    // ---------- 角色 ----------

    /**
     * `create_npc_character` 的入参：**只建 NPC 卡**（玩家卡不开放，见 `docs/MCP适配层.md` §6）。
     *
     * 七项数值全可空：全空时行为与引入数值输入之前**一字不变**（契约 §25.2 第 6 条；`professionLevel`
     * 是批次 97 / §90.4 新增的可选字段）——所以这里也全是 `Integer` + `required = false`，
     * 缺省就是「不写数值」。「五项属性给了几项算不算合法」「职业等级能不能填」
     * 由 `CharacterService#applyNumbers` 判，不在这里预判（顺序是契约 §90.1 的判据）。
     */
    public record CreateNpcCharacterInput(
            @McpToolParam(description = "角色名称（必填）", required = true) String characterName,
            @McpToolParam(description = "性别：NPC 必填（M / F / U）；固定物建筑卡（FIXED_BUILDING）可不填",
                    required = false) String gender,
            @McpToolParam(description = "种族ID：NPC 必填（可先用 list_races 拿到）；固定物建筑卡可不填",
                    required = false) String raceId,
            @McpToolParam(description = "职业ID（可选，可先用 list_professions 拿到）", required = false)
            String professionId,
            @McpToolParam(description = "立绘地址（可选）；不传 = 用默认立绘", required = false) String portraitUrl,
            @McpToolParam(description = "背景故事（可选）", required = false) String background,
            @McpToolParam(description = "等级（可选，必须 ≥ 0；不传 = 不写）", required = false) Integer level,
            @McpToolParam(description = "职业等级（可选，整数 ≥ 0；不传 = 不写；"
                    + "**无职业（不传 professionId）时不得传**，否则 400/40000）", required = false)
            Integer professionLevel,
            @McpToolParam(description = "力量（可选）", required = false) Integer strength,
            @McpToolParam(description = "体质（可选）", required = false) Integer constitution,
            @McpToolParam(description = "精神（可选）", required = false) Integer spirit,
            @McpToolParam(description = "敏捷（可选）", required = false) Integer agility,
            @McpToolParam(description = "魅力（可选）", required = false) Integer charm,
            @McpToolParam(description = "残血立绘地址（可选）；不传 = 用默认残血立绘", required = false)
            String portraitLowUrl,
            @McpToolParam(description = "死亡立绘地址（可选）；不传 = 用默认死亡立绘", required = false)
            String portraitDeadUrl,
            @McpToolParam(description = "角色种类（可选，缺省 NPC）：NPC / FIXED_BUILDING（固定物建筑卡）",
                    required = false) String characterKind) {
    }

    // ---------- 定义类：物品 / 技能 / 天赋 ----------

    /**
     * `create_item` 的入参：只有名称 / 类型 / 体积必填，其余 16 项全可空。
     *
     * 这一份最需要专用 record：`ItemDtos.SaveItemRequest` 有 20 个组件，
     * 直接当入参会把 `armorPart`（非装备类型**必须为空**）、`weaponDamage`（仅武器可 > 0）、
     * `capacity`（非背包类型必须为空）等全部标成必填——正好与业务口径相反。
     *
     * 类型之间的联动（如 `isCurrency = 1` ⟺ `itemType = CURRENCY`）由 `ItemService` 判，这里不写。
     */
    public record CreateItemInput(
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
            @McpToolParam(description = "固有属性修正数组（可选）；不传 = 没有固有修正", required = false)
            List<EffectInput> effects,
            @McpToolParam(description = "增减益数组（可选）；不传 = 没有增减益行", required = false)
            List<ItemBuffInput> buffs) {
    }

    /**
     * `create_skill` 的入参：技能名 / 类型 / 等级必填，其余 13 项可空。
     *
     * 技能增减益行**只有 3 项**（契约 §78.2 的 `SaveSkillBuffItem`）：它的 `timingType`
     * 是服务端按技能主动/被动推出来的，不是入参——所以这里也**不暴露**，
     * 免得 AI 客户端以为能指定一个会被忽略的字段。
     */
    public record CreateSkillInput(
            @McpToolParam(description = "技能名称（必填）", required = true) String skillName,
            @McpToolParam(description = "技能类型码（必填，如 ACTIVE / PASSIVE）", required = true)
            String skillType,
            @McpToolParam(description = "技能基础伤害（可选，0~999，缺省 0；只在「技能伤害」行动生效）",
                    required = false) Integer damageValue,
            @McpToolParam(description = "技能说明（可选）", required = false) String skillDesc,
            @McpToolParam(description = "效果说明（可选）", required = false) String effectDesc,
            @McpToolParam(description = "消耗说明（可选）", required = false) String costDesc,
            @McpToolParam(description = "消耗明细数组（可选）；每条 {costType, costAmount, itemId, itemType}",
                    required = false)
            List<SkillCostInput> costs,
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
            @McpToolParam(description = "固有属性修正数组（可选）；不传 = 没有固有修正", required = false)
            List<EffectInput> effects,
            @McpToolParam(description = "增减益数组（可选）；不传 = 没有增减益行", required = false)
            List<SkillBuffInput> buffs,
            @McpToolParam(description = "范围类型（可选）：SINGLE 单体 / AREA 范围；不传按 effectRange 推断"
                    + "（0 → 单体、> 0 → 范围）；单体且 effectRange > 0 → 40000", required = false)
            String rangeType,
            @McpToolParam(description = "冷却回合（可选，0~99，缺省 0 = 不冷却）", required = false)
            Integer cooldownRounds) {
    }

    /**
     * `create_talent` 的入参：天赋名 / 类型 / 等级必填，其余 5 项可空。
     *
     * 天赋**没有增减益**（契约 §36.3 的 `SaveTalentRequest` 只有 `effects`），
     * 所以这份 record 里也**不存在** `buffs` 字段。
     */
    public record CreateTalentInput(
            @McpToolParam(description = "天赋名称（必填）", required = true) String talentName,
            @McpToolParam(description = "天赋说明（可选）", required = false) String talentDesc,
            @McpToolParam(description = "效果说明（可选）", required = false) String effectDesc,
            @McpToolParam(description = "是否必然先手：0 / 1（可选，缺省 0）", required = false)
            Integer firstStrike,
            @McpToolParam(description = "图标地址（可选）；不传 = 用默认天赋图标", required = false) String iconUrl,
            @McpToolParam(description = "固有属性修正数组（可选）；不传 = 没有固有修正", required = false)
            List<EffectInput> effects) {
    }

    // ---------- 三种共用的小结构 ----------

    /**
     * 属性修正一行：属性码 + 数值。
     *
     * 物品 / 技能 / 天赋三处的 `EffectInput` 是**三个不同的类**（`ItemDtos.ItemEffectInput`、
     * `SkillDtos.EffectInput`、`TalentDtos.EffectInput`），形状相同但类型不同；
     * MCP 侧只保留一种形状，映射成哪一种由 {@link McpCreateTools} 决定——避免客户端看到三份一样的 schema。
     *
     * `numValue` 可为负（规则可能给负修正）；`attrCode` 必须取字典 `CHAR_ATTR`，由 Service 校验。
     */
    public record EffectInput(
            @McpToolParam(description = "属性码（必填，取字典 CHAR_ATTR）", required = true) String attrCode,
            @McpToolParam(description = "数值（必填，可为负）", required = true) Integer numValue) {
    }

    /**
     * 物品增减益一行（契约 §78.2 的 `SaveItemBuffItem`，**4 项**）。
     *
     * `timingType` 是物品特有的：取 `USE_TARGET` 时服务端会把 `timingType` 归一为 `USE`（不报错）。
     */
    public record ItemBuffInput(
            @McpToolParam(description = "增减益定义ID（必填，必须是存在且启用的定义）", required = true)
            String buffId,
            @McpToolParam(description = "持续回合（可选，1~99；不传 = 取定义的默认值）", required = false)
            Integer durationRounds,
            @McpToolParam(description = "作用目标类型（可选，缺省 SELF）", required = false) String targetType,
            @McpToolParam(description = "生效时机（可选，缺省 HOLD；取 USE_TARGET 时服务端归一为 USE）",
                    required = false) String timingType) {
    }

    /**
     * 技能消耗一行（契约 §39.6 的 `SaveSkillCostItem`，**4 项**）。
     *
     * 一个技能可以挂多条；`itemId` / `itemType` 只在 `costType = ITEM` 时二选一。
     */
    public record SkillCostInput(
            @McpToolParam(description = "消耗类型（必填）：HEALTH / SPIRIT / PROFESSION / MIND / ITEM",
                    required = true) String costType,
            @McpToolParam(description = "消耗数量（必填；FIXED 1~999、PERCENT 1~100）", required = true)
            Integer costAmount,
            @McpToolParam(description = "数量口径（可选，缺省 FIXED；PERCENT 只允许生命值 / 精神值）",
                    required = false) String amountMode,
            @McpToolParam(description = "物品消耗：具体物品 id（可选，与 itemType 二选一）",
                    required = false) String itemId,
            @McpToolParam(description = "物品消耗：物品类型码（可选，与 itemId 二选一）",
                    required = false) String itemType) {
    }

    /**
     * 技能增减益一行（契约 §78.2 的 `SaveSkillBuffItem`，**3 项**）。
     *
     * 与 {@link ItemBuffInput} 的差别只有 `timingType`：技能的时机由服务端按主动/被动推出，不收。
     */
    public record SkillBuffInput(
            @McpToolParam(description = "增减益定义ID（必填，必须是存在且启用的定义）", required = true)
            String buffId,
            @McpToolParam(description = "持续回合（可选；不传 = 取定义的默认值；被动技能由服务端归一）",
                    required = false) Integer durationRounds,
            @McpToolParam(description = "作用目标类型（可选，缺省 SELF；被动技能只允许 SELF）",
                    required = false) String targetType) {
    }
}

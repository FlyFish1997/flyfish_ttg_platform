package com.flyfish.prd.mcp;

import com.flyfish.prd.building.BuildingDtos;
import com.flyfish.prd.building.BuildingService;
import com.flyfish.prd.character.CharacterDtos;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.item.ItemDtos;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.map.MapDtos;
import com.flyfish.prd.map.MapService;
import com.flyfish.prd.scenario.ChapterService;
import com.flyfish.prd.scenario.ScenarioDtos;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.skill.SkillDtos;
import com.flyfish.prd.skill.SkillService;
import com.flyfish.prd.talent.TalentDtos;
import com.flyfish.prd.talent.TalentService;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * MCP 适配层：**新建类**写工具（8 个）。
 *
 * ## 这一批开的是「只新建」
 *
 * 用户 2026-11-09 拍板开放的是「新建章节、剧本、地图、建筑、角色、物品、技能、天赋」8 项
 * （口径正本见 `docs/MCP适配层.md` §6）。**改 / 删 / 启停 / 转让 / 发布 / 上架仍然不开放**——
 * 理由不在技术侧：新建是追加语义，最坏结果是多一条垃圾数据；而「改」走全量替换，
 * AI 漏传一个字段就等于清空既有内容。
 *
 * 所以本类的每一个方法**都只造一条新记录**，没有任何一个方法碰既有数据的字段。
 * 这也正是 `destructiveHint = false` 的含义：**新建不毁既有数据**，
 * 不是"忘了标"。`readOnlyHint = false`（它确实写库）与 `idempotentHint = false`
 * （建两次就是两条）同样是事实描述。
 *
 * ## 身份与权限：与 REST 同源，不在这里重写
 *
 * - 每个工具**第一行**都调 {@link #assertShopRole()}，与 {@link McpTools} 用的是同一句判据与同一段文案。
 * - 身份一律取 {@link CurrentUser#id()}，**请求体里没有 `creatorId` / `userId` / `ownerId`**
 *   （见 {@link McpToolInputs}）；也没有 `status` / `characterKind`——初始状态与类别由 Service 定。
 * - 归属判定（"这个剧本是不是你的"）在 Service 里，**这里一条都不重复**。
 *
 * 这样做的理由和 {@link McpTools} 是同一个：那些规则已经有整套测试盯着，
 * 在这里再实现一遍就是第二套真源，早晚漂移。
 *
 * ## 异常：**一律往外抛**
 *
 * 这里**没有一处 try/catch**。{@link BizException}（`40300` / `40302` / `40000` …）直接冒到 MCP 层，
 * 由它转成 `isError=true` 的可读结果——这是既有的机制，也正是「MCP 层没有绕开业务校验」的证据。
 * 吞成空结果或默认值会让权限问题伪装成"确实没数据"，那比报错难查得多。
 *
 * ## 返回：既有 View 的 JSON 字符串
 *
 * 每个工具都返回既有出参（`ScenarioView` / `ChapterView` / `MapView` / `BuildingDetailView` /
 * `NpcCharacterView` / `ItemView` / `SkillView` / `TalentView`）序列化后的字符串。
 * **MCP 层不定义新的响应形状**——形状只有一处定义，客户端拿到的就是 REST 拿到的。
 */
@Component
public class McpCreateTools {

    private final ScenarioService scenarioService;
    private final ChapterService chapterService;
    private final MapService mapService;
    private final BuildingService buildingService;
    private final CharacterService characterService;
    private final ItemService itemService;
    private final SkillService skillService;
    private final TalentService talentService;
    private final ObjectMapper objectMapper;

    public McpCreateTools(ScenarioService scenarioService,
                          ChapterService chapterService,
                          MapService mapService,
                          BuildingService buildingService,
                          CharacterService characterService,
                          ItemService itemService,
                          SkillService skillService,
                          TalentService talentService,
                          ObjectMapper objectMapper) {
        this.scenarioService = scenarioService;
        this.chapterService = chapterService;
        this.mapService = mapService;
        this.buildingService = buildingService;
        this.characterService = characterService;
        this.itemService = itemService;
        this.skillService = skillService;
        this.talentService = talentService;
        this.objectMapper = objectMapper;
    }

    // ---------- 剧本 / 章节 ----------

    @McpTool(name = "create_scenario",
            description = "新建一个剧本（草稿态）。返回新建的剧本视图（含 scenarioId，后续建章节要用它）。"
                    + "创建者/归属由令牌决定，请求体里没有这一项。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String createScenario(McpToolInputs.CreateScenarioInput input) {
        assertShopRole();
        ScenarioDtos.ScenarioView view = ScenarioDtos.ScenarioView.of(
                scenarioService.create(input.scenarioName(), input.scenarioSummary(),
                        CurrentUser.id(), input.worldviewId(), input.coverUrl()));
        return toJson(view);
    }

    @McpTool(name = "create_scenario_chapter",
            description = "在**自己创建的**剧本下新建一个章节。返回章节视图（含 chapterId，后续建地图要用它）。"
                    + "chapterNo 在同一剧本内必须唯一。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String createScenarioChapter(McpToolInputs.CreateScenarioChapterInput input) {
        assertShopRole();
        // 服务层入参是原始类型 int（"没填"没法表达），所以「必填」这条只能在这里拦一次。
        // 拦成 40000 而不是默认 0：默认成「第 0 章」会把缺参变成一个看起来成功的错误数据。
        if (input.chapterNo() == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "章节序号 chapterNo 必填");
        }
        ScenarioDtos.ChapterView view = ScenarioDtos.ChapterView.of(
                chapterService.create(input.scenarioId(), CurrentUser.id(), input.chapterNo(),
                        input.chapterName(), input.chapterContent()));
        return toJson(view);
    }

    // ---------- 地图 ----------

    @McpTool(name = "create_map",
            description = "给**自己名下**的章节新建一张地图（服务端一次性生成 n×m 个默认格子）。"
                    + "一章只能有一张图。返回地图元信息视图（含 mapId）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String createMap(McpToolInputs.CreateMapInput input) {
        assertShopRole();
        MapDtos.MapView view = MapDtos.MapView.of(
                mapService.create(CurrentUser.id(), input.chapterId(), input.mapName(),
                        input.rowCount(), input.colCount(), input.mapType(), input.effectDesc()));
        return toJson(view);
    }

    // ---------- 建筑 ----------

    @McpTool(name = "create_building",
            description = "新建一个建筑形状（格子集合）。返回建筑详情（含 buildingId 与逐格视图）。"
                    + "形状规则由服务端判：每格必须有 cellType、至少一个出入口、出入口须在边缘且自身可通行。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String createBuilding(McpToolInputs.CreateBuildingInput input) {
        assertShopRole();
        // cells 原样交给服务层判（null / 空 / 重复坐标 / 无出入口都归它报），这里不预筛
        List<BuildingDtos.CellSpec> cells = input.cells() == null ? null : input.cells().stream()
                .map(cell -> new BuildingDtos.CellSpec(
                        cell.rowNo(), cell.colNo(), cell.cellType(),
                        cell.passable(), cell.moveCost(), cell.effectDesc(), cell.isEntrance()))
                .toList();
        BuildingDtos.CreateBuildingRequest request = new BuildingDtos.CreateBuildingRequest(
                input.buildingName(), input.buildingDesc(), input.destructible(), cells);
        BuildingDtos.BuildingDetailView view =
                buildingService.detail(buildingService.create(CurrentUser.id(), request));
        return toJson(view);
    }

    // ---------- 角色（只建 NPC 卡）----------

    @McpTool(name = "create_npc_character",
            description = "新建一张 NPC 线的角色卡（characterKind 缺省 NPC，也可填 FIXED_BUILDING 建固定物建筑卡；"
                    + "玩家卡不在本工具范围）。返回角色视图。支持三态立绘：portraitUrl / portraitLowUrl / portraitDeadUrl。"
                    + "数值七项全可不填：不填就是「不写数值」，与手动建卡口径一致。"
                    + "等级不得为负（≥ 0）；五项属性五项同给同省，"
                    + "合计不得超过额度 10 + 5 × max(0, 等级 − 1)；"
                    + "无职业（不传 professionId）不能给职业等级 professionLevel。"
                    + "新卡从草稿态起步，启用要走界面 / REST。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String createNpcCharacter(McpToolInputs.CreateNpcCharacterInput input) {
        assertShopRole();
        // 数值全空 = 旧请求（服务层 applyNumbers 是空操作），所以这里不补任何默认值。
        // 批次 97 / 契约 §90.4 第 1 条：职业等级原样透传，"无职业不能给职业等级"由服务层判 40000。
        CharacterDtos.CharacterNumbers numbers = new CharacterDtos.CharacterNumbers(
                input.level(), input.professionLevel(), input.strength(), input.constitution(),
                input.spirit(), input.agility(), input.charm());
        CharacterDtos.NpcCharacterView view = characterService.viewOf(
                characterService.create(CurrentUser.id(), input.characterKind(), input.characterName(),
                        input.gender(), input.raceId(), input.professionId(), input.portraitUrl(),
                        input.portraitLowUrl(), input.portraitDeadUrl(), input.background(), numbers));
        return toJson(view);
    }

    // ---------- 定义类：物品 / 技能 / 天赋 ----------

    @McpTool(name = "create_item",
            description = "新建一个物品定义（一律以**启用**起步，创建者 = 当前身份）。返回物品视图（含 itemId）。"
                    + "只有 itemName / itemType / volume 必填；类型之间的联动（如货币双条件、"
                    + "武器才能有伤害与持握方式）由服务端校验，不会被绕过。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String createItem(McpToolInputs.CreateItemInput input) {
        assertShopRole();
        ItemDtos.SaveItemRequest request = new ItemDtos.SaveItemRequest(
                input.itemName(), input.itemType(), input.armorPart(), input.volume(),
                input.capacity(), input.itemDesc(), input.effectDesc(), input.healAmount(),
                input.weaponDamage(), input.handHoldMode(), input.stackable(), input.isCurrency(),
                input.firstStrike(), input.reviveEffect(), input.attackRange(), input.useRange(),
                input.effectRange(), input.iconUrl(),
                itemEffects(input.effects()), itemBuffs(input.buffs()));
        return toJson(itemService.create(CurrentUser.id(), request));
    }

    @McpTool(name = "create_skill",
            description = "新建一个技能定义（一律以**启用**起步，创建者 = 当前身份）。返回技能视图（含 skillId）。"
                    + "只有 skillName / skillType / skillLevel 必填；类型联动与数值区间由服务端校验。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String createSkill(McpToolInputs.CreateSkillInput input) {
        assertShopRole();
        SkillDtos.SaveSkillRequest request = new SkillDtos.SaveSkillRequest(
                input.skillName(), input.skillDesc(), input.skillType(), input.damageValue(),
                input.effectDesc(), input.costDesc(), skillCosts(input.costs()),
                input.buffDurationRounds(), input.firstStrike(), input.reviveEffect(),
                input.useRange(), input.effectRange(), input.iconUrl(),
                skillEffects(input.effects()), skillBuffs(input.buffs()),
                input.rangeType(), input.cooldownRounds());
        return toJson(skillService.create(CurrentUser.id(), request));
    }

    @McpTool(name = "create_talent",
            description = "新建一个天赋定义（一律以**启用**起步，创建者 = 当前身份）。返回天赋视图（含 talentId）。"
                    + "只有 talentName 必填（天赋没有类型 / 等级）；天赋没有增减益行，只有 effects。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String createTalent(McpToolInputs.CreateTalentInput input) {
        assertShopRole();
        TalentDtos.SaveTalentRequest request = new TalentDtos.SaveTalentRequest(
                input.talentName(), input.talentDesc(), input.effectDesc(),
                input.firstStrike(), input.iconUrl(), talentEffects(input.effects()));
        return toJson(talentService.create(CurrentUser.id(), request));
    }

    // ---------- 入参映射（MCP 形状 → 业务 DTO）----------

    /**
     * 三处 `effects` 是三个不同的类（物品 / 技能 / 天赋各一份），形状相同但类型不同，
     * 所以各写一个转换。**`null` 原样传 `null`**：Service 用 `null` 与空数组区分语义
     * （物品的 `effects` 不传 = 这件物品没有固有修正），这里不拿空列表顶替。
     */
    /** 技能消耗行：MCP 形状 → 业务 DTO（`null` 原样传，`null` = 不传 = 清空）。 */
    private static List<SkillDtos.SaveSkillCostItem> skillCosts(List<McpToolInputs.SkillCostInput> costs) {
        return costs == null ? null : costs.stream()
                .map(cost -> new SkillDtos.SaveSkillCostItem(cost.costType(), cost.costAmount(),
                        cost.amountMode(), cost.itemId(), cost.itemType()))
                .toList();
    }

    private static List<ItemDtos.ItemEffectInput> itemEffects(List<McpToolInputs.EffectInput> effects) {
        return effects == null ? null : effects.stream()
                .map(effect -> new ItemDtos.ItemEffectInput(effect.attrCode(), effect.numValue()))
                .toList();
    }

    private static List<SkillDtos.EffectInput> skillEffects(List<McpToolInputs.EffectInput> effects) {
        return effects == null ? null : effects.stream()
                .map(effect -> new SkillDtos.EffectInput(effect.attrCode(), effect.numValue()))
                .toList();
    }

    private static List<TalentDtos.EffectInput> talentEffects(List<McpToolInputs.EffectInput> effects) {
        return effects == null ? null : effects.stream()
                .map(effect -> new TalentDtos.EffectInput(effect.attrCode(), effect.numValue()))
                .toList();
    }

    /** 物品增减益行 4 项 → `SaveItemBuffItem`（多一个 `timingType`，与技能那份不同）。 */
    private static List<ItemDtos.SaveItemBuffItem> itemBuffs(List<McpToolInputs.ItemBuffInput> buffs) {
        return buffs == null ? null : buffs.stream()
                .map(buff -> new ItemDtos.SaveItemBuffItem(buff.buffId(), buff.durationRounds(),
                        buff.targetType(), buff.timingType()))
                .toList();
    }

    /** 技能增减益行 3 项 → `SaveSkillBuffItem`（没有 `timingType`：时机由服务端按主动/被动推出）。 */
    private static List<SkillDtos.SaveSkillBuffItem> skillBuffs(List<McpToolInputs.SkillBuffInput> buffs) {
        return buffs == null ? null : buffs.stream()
                .map(buff -> new SkillDtos.SaveSkillBuffItem(buff.buffId(), buff.durationRounds(),
                        buff.targetType()))
                .toList();
    }

    /**
     * **MCP 的权限闸门**，与 {@link McpTools#assertShopRole()} 同一句判据、同一段文案。
     *
     * 角色取自 {@link CurrentUser#isShop()}——就是调用者在 `/mcp` 上出示的那张令牌，
     * **没有另造一套鉴权上下文**。「管理员算店家」这条口径（跨表决策 24）也在 `isShop()` 里，
     * 所以这里不会漏掉管理员。
     *
     * 抛业务异常而不是返回空结果：MCP 会把它变成 `isError=true` + 这句可读文本；
     * 文案里带上错误码，调用方（或 AI）能直接查到 40300 的含义，和 REST 的响应对得上。
     */
    private void assertShopRole() {
        if (!CurrentUser.isShop()) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "没有权限（" + ErrorCode.FORBIDDEN.code() + "）：MCP 工具与 REST 同源，"
                            + "只对店家/管理员开放");
        }
    }

    private String toJson(Object value) {
        return objectMapper.writeValueAsString(value);
    }
}

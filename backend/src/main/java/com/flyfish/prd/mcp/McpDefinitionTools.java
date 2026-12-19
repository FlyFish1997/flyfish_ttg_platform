package com.flyfish.prd.mcp;

import com.flyfish.prd.ability.AbilityGrantService;
import com.flyfish.prd.ability.AbilityShopDtos;
import com.flyfish.prd.ability.AbilityTypes;
import com.flyfish.prd.buff.BuffDtos;
import com.flyfish.prd.buff.BuffService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.item.ItemDtos;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.skill.SkillDtos;
import com.flyfish.prd.skill.SkillService;
import com.flyfish.prd.talent.TalentDtos;
import com.flyfish.prd.talent.TalentService;
import com.flyfish.prd.trade.AbilityPriceDtos;
import com.flyfish.prd.trade.SkillPriceService;
import com.flyfish.prd.trade.TalentPriceService;
import com.flyfish.prd.user.UserDtos;
import com.flyfish.prd.user.UserService;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * MCP 适配层：「定义与价格」中物品 / 技能 / 天赋 / 增减益四类定义的全部剩余操作工具（29 个），
 * 以及发放弹窗用的本组玩家名单读口。
 *
 * <p>与 {@link McpTools} / {@link McpCreateTools} 同一条纪律：这一层只做「MCP 形状 → 既有 Service 调用」
 * 的薄包装。权限判定、归属、可见范围、状态机、字段校验全部复用既有 Service（实参与对应 Controller
 * 一致），这里一条都不重写；每个工具第一行先过 {@link #assertShopRole()}，没有任何 try/catch，
 * 业务异常原样冒到 MCP 层转为可读错误。返回值是既有 View 的 JSON 字符串，与 REST data 同形。
 *
 * <p>旧的 {@code create_item} / {@code create_skill} / {@code create_talent} / {@code list_items} /
 * {@code list_skills} / {@code list_talents} 仍在 {@link McpTools} / {@link McpCreateTools} 中，
 * 本类刻意不重复定义同名工具。
 */
@Component
public class McpDefinitionTools {

    private final ItemService itemService;
    private final SkillService skillService;
    private final TalentService talentService;
    private final BuffService buffService;
    private final SkillPriceService skillPriceService;
    private final TalentPriceService talentPriceService;
    private final AbilityGrantService abilityGrantService;
    private final UserService userService;
    private final ObjectMapper objectMapper;

    public McpDefinitionTools(ItemService itemService,
                              SkillService skillService,
                              TalentService talentService,
                              BuffService buffService,
                              SkillPriceService skillPriceService,
                              TalentPriceService talentPriceService,
                              AbilityGrantService abilityGrantService,
                              UserService userService,
                              ObjectMapper objectMapper) {
        this.itemService = itemService;
        this.skillService = skillService;
        this.talentService = talentService;
        this.buffService = buffService;
        this.skillPriceService = skillPriceService;
        this.talentPriceService = talentPriceService;
        this.abilityGrantService = abilityGrantService;
        this.userService = userService;
        this.objectMapper = objectMapper;
    }

    // ---------- 物品定义 ----------

    @McpTool(name = "get_item",
            description = "读取单个物品定义详情（任意状态，含 effects / buffs 与全部字段），用于编辑前读当前完整值。"
                    + "不存在 → 40415。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getItem(
            @McpToolParam(description = "物品定义ID（必填）", required = true) String itemId) {
        assertShopRole();
        return toJson(itemService.detail(itemId));
    }

    @McpTool(name = "update_item",
            description = "修改物品定义（PUT 整体替换：请先 get_item 读当前完整值，再提交完整的期望状态；"
                    + "未传的可选字段会被清空/回默认）。字段集与 create_item 完全相同；"
                    + "管理员可改任意物品，店家只能改自己创建的（否则 40302）。"
                    + "类型联动（如货币双条件、武器才能有伤害与持握方式）由服务端校验。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String updateItem(McpDefinitionInputs.UpdateItemInput input) {
        assertShopRole();
        ItemDtos.SaveItemRequest request = new ItemDtos.SaveItemRequest(
                input.itemName(), input.itemType(), input.armorPart(), input.volume(),
                input.capacity(), input.itemDesc(), input.effectDesc(), input.healAmount(),
                input.weaponDamage(), input.handHoldMode(), input.stackable(), input.isCurrency(),
                input.firstStrike(), input.reviveEffect(), input.attackRange(), input.useRange(),
                input.effectRange(), input.iconUrl(),
                itemEffects(input.effects()), itemBuffs(input.buffs()));
        return toJson(itemService.update(input.itemId(), CurrentUser.id(), isAdmin(), request));
    }

    @McpTool(name = "enable_item",
            description = "启用一个物品定义（写既有记录，幂等）。归属判定同 update_item：管理员放行，"
                    + "店家只能操作自己创建的（否则 40302）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String enableItem(
            @McpToolParam(description = "物品定义ID（必填）", required = true) String itemId) {
        assertShopRole();
        return toJson(itemService.enable(itemId, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "disable_item",
            description = "停用一个物品定义（写既有记录，幂等）。归属判定同 update_item：管理员放行，"
                    + "店家只能操作自己创建的（否则 40302）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String disableItem(
            @McpToolParam(description = "物品定义ID（必填）", required = true) String itemId) {
        assertShopRole();
        return toJson(itemService.disable(itemId, CurrentUser.id(), isAdmin()));
    }

    // ---------- 技能定义 ----------

    @McpTool(name = "get_skill",
            description = "读取单个技能定义详情（含 costs / effects / buffs 与全部字段），用于编辑前读当前完整值。"
                    + "按组过滤可见范围：范围外与不存在一样都是 40423。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getSkill(
            @McpToolParam(description = "技能定义ID（必填）", required = true) String skillId) {
        assertShopRole();
        return toJson(skillService.detail(skillId, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "update_skill",
            description = "修改技能定义（PUT 整体替换：请先 get_skill 读当前完整值，再提交完整的期望状态；"
                    + "未传的可选字段会被清空/回默认）。字段集与 create_skill 完全相同（含 damageValue、costs、"
                    + "buffs、effects、rangeType、cooldownRounds 等）；管理员可改任意技能，店家只能改自己创建的"
                    + "（否则 40302）。类型联动与数值区间由服务端校验。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String updateSkill(McpDefinitionInputs.UpdateSkillInput input) {
        assertShopRole();
        SkillDtos.SaveSkillRequest request = new SkillDtos.SaveSkillRequest(
                input.skillName(), input.skillDesc(), input.skillType(), input.damageValue(),
                input.effectDesc(), input.costDesc(), skillCosts(input.costs()),
                input.buffDurationRounds(), input.firstStrike(), input.reviveEffect(),
                input.useRange(), input.effectRange(), input.iconUrl(),
                skillEffects(input.effects()), skillBuffs(input.buffs()),
                input.rangeType(), input.cooldownRounds());
        return toJson(skillService.update(input.skillId(), CurrentUser.id(), isAdmin(), request));
    }

    @McpTool(name = "enable_skill",
            description = "启用一个技能定义（写既有记录，幂等）。归属判定同 update_skill：管理员放行，"
                    + "店家只能操作自己创建的（否则 40302）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String enableSkill(
            @McpToolParam(description = "技能定义ID（必填）", required = true) String skillId) {
        assertShopRole();
        return toJson(skillService.enable(skillId, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "disable_skill",
            description = "停用一个技能定义（写既有记录，幂等）。归属判定同 update_skill：管理员放行，"
                    + "店家只能操作自己创建的（否则 40302）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String disableSkill(
            @McpToolParam(description = "技能定义ID（必填）", required = true) String skillId) {
        assertShopRole();
        return toJson(skillService.disable(skillId, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "grant_skill_to_players",
            description = "把一个启用且对调用者可见的技能定义发放给若干玩家（新增凭据，重复发放跳过）。"
                    + "playerIds 去重后 1~200 个；判序（可见 → 启用 → 形状 → 目标玩家 → 同组 → 组闸 → "
                    + "重复跳过 → 建凭据）全在服务端，返回 GrantToPlayersView 回执。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String grantSkillToPlayers(
            @McpToolParam(description = "技能定义ID（必填）", required = true) String skillId,
            @McpToolParam(description = "目标玩家 userId 列表（必填，去重后 1~200 个；可先用 list_shop_players 取名单）",
                    required = true) List<String> playerIds) {
        assertShopRole();
        AbilityShopDtos.GrantToPlayersView view = abilityGrantService.grantToPlayers(
                CurrentUser.id(), isAdmin(), AbilityTypes.SKILL, skillId, playerIds);
        return toJson(view);
    }

    @McpTool(name = "list_skill_prices",
            description = "列出某技能定义的全部价格行（含停用），按 updated_at 倒序。"
                    + "定价权 = 定义写权：管理员可看任意技能，店家只能看自己创建的（否则 40302）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listSkillPrices(
            @McpToolParam(description = "技能定义ID（必填）", required = true) String skillId) {
        assertShopRole();
        return toJson(skillPriceService.listForSkill(skillId, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "set_skill_price",
            description = "给技能定义设价 / 改价（PUT upsert：同一货币已有价格行则覆盖价格并置 ENABLED；"
                    + "没有则新建）。price 整数 1~999999；货币物品必须存在、启用且 isCurrency = 1。"
                    + "归属与货币校验由服务端判，返回该价格行。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String setSkillPrice(McpDefinitionInputs.SetSkillPriceInput input) {
        assertShopRole();
        AbilityPriceDtos.SkillPriceView view = skillPriceService.upsert(
                input.skillId(), input.currencyItemId(), input.price(), CurrentUser.id(), isAdmin());
        return toJson(view);
    }

    @McpTool(name = "enable_skill_price",
            description = "上架一个技能价格行（幂等；价格行保留、置 ENABLED）。价格行不存在 → 40431；"
                    + "归属判定同定义写权（店家动别人的技能 → 40302）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String enableSkillPrice(
            @McpToolParam(description = "技能定义ID（必填）", required = true) String skillId,
            @McpToolParam(description = "计价货币物品ID（必填）", required = true) String currencyItemId) {
        assertShopRole();
        return toJson(skillPriceService.enable(skillId, currencyItemId, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "disable_skill_price",
            description = "下架一个技能价格行（幂等，仅置 DISABLED，价格行保留、可再次上架）。"
                    + "价格行不存在 → 40431；归属判定同定义写权（店家动别人的技能 → 40302）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String disableSkillPrice(
            @McpToolParam(description = "技能定义ID（必填）", required = true) String skillId,
            @McpToolParam(description = "计价货币物品ID（必填）", required = true) String currencyItemId) {
        assertShopRole();
        return toJson(skillPriceService.disable(skillId, currencyItemId, CurrentUser.id(), isAdmin()));
    }

    // ---------- 天赋定义 ----------

    @McpTool(name = "get_talent",
            description = "读取单个天赋定义详情（含 effects 与全部字段），用于编辑前读当前完整值。"
                    + "按组过滤可见范围：范围外与不存在一样都是 40422。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getTalent(
            @McpToolParam(description = "天赋定义ID（必填）", required = true) String talentId) {
        assertShopRole();
        return toJson(talentService.detail(talentId, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "update_talent",
            description = "修改天赋定义（PUT 整体替换：请先 get_talent 读当前完整值，再提交完整的期望状态；"
                    + "未传的可选字段会被清空/回默认）。字段集与 create_talent 完全相同（talentName 必填，"
                    + "talentDesc / effectDesc / firstStrike / iconUrl / effects 可选）；管理员可改任意天赋，"
                    + "店家只能改自己创建的（否则 40302）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String updateTalent(McpDefinitionInputs.UpdateTalentInput input) {
        assertShopRole();
        TalentDtos.SaveTalentRequest request = new TalentDtos.SaveTalentRequest(
                input.talentName(), input.talentDesc(), input.effectDesc(),
                input.firstStrike(), input.iconUrl(), talentEffects(input.effects()));
        return toJson(talentService.update(input.talentId(), CurrentUser.id(), isAdmin(), request));
    }

    @McpTool(name = "enable_talent",
            description = "启用一个天赋定义（写既有记录，幂等）。归属判定同 update_talent：管理员放行，"
                    + "店家只能操作自己创建的（否则 40302）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String enableTalent(
            @McpToolParam(description = "天赋定义ID（必填）", required = true) String talentId) {
        assertShopRole();
        return toJson(talentService.enable(talentId, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "disable_talent",
            description = "停用一个天赋定义（写既有记录，幂等）。归属判定同 update_talent：管理员放行，"
                    + "店家只能操作自己创建的（否则 40302）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String disableTalent(
            @McpToolParam(description = "天赋定义ID（必填）", required = true) String talentId) {
        assertShopRole();
        return toJson(talentService.disable(talentId, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "grant_talent_to_players",
            description = "把一个启用且对调用者可见的天赋定义发放给若干玩家（新增凭据，重复发放跳过）。"
                    + "playerIds 去重后 1~200 个；判序（可见 → 启用 → 形状 → 目标玩家 → 同组 → 组闸 → "
                    + "重复跳过 → 建凭据）全在服务端，返回 GrantToPlayersView 回执。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String grantTalentToPlayers(
            @McpToolParam(description = "天赋定义ID（必填）", required = true) String talentId,
            @McpToolParam(description = "目标玩家 userId 列表（必填，去重后 1~200 个；可先用 list_shop_players 取名单）",
                    required = true) List<String> playerIds) {
        assertShopRole();
        AbilityShopDtos.GrantToPlayersView view = abilityGrantService.grantToPlayers(
                CurrentUser.id(), isAdmin(), AbilityTypes.TALENT, talentId, playerIds);
        return toJson(view);
    }

    @McpTool(name = "list_talent_prices",
            description = "列出某天赋定义的全部价格行（含停用），按 updated_at 倒序。"
                    + "定价权 = 定义写权：管理员可看任意天赋，店家只能看自己创建的（否则 40302）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listTalentPrices(
            @McpToolParam(description = "天赋定义ID（必填）", required = true) String talentId) {
        assertShopRole();
        return toJson(talentPriceService.listForTalent(talentId, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "set_talent_price",
            description = "给天赋定义设价 / 改价（PUT upsert：同一货币已有价格行则覆盖价格并置 ENABLED；"
                    + "没有则新建）。price 整数 1~999999；货币物品必须存在、启用且 isCurrency = 1。"
                    + "归属与货币校验由服务端判，返回该价格行。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String setTalentPrice(McpDefinitionInputs.SetTalentPriceInput input) {
        assertShopRole();
        AbilityPriceDtos.TalentPriceView view = talentPriceService.upsert(
                input.talentId(), input.currencyItemId(), input.price(), CurrentUser.id(), isAdmin());
        return toJson(view);
    }

    @McpTool(name = "enable_talent_price",
            description = "上架一个天赋价格行（幂等；价格行保留、置 ENABLED）。价格行不存在 → 40431；"
                    + "归属判定同定义写权（店家动别人的天赋 → 40302）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String enableTalentPrice(
            @McpToolParam(description = "天赋定义ID（必填）", required = true) String talentId,
            @McpToolParam(description = "计价货币物品ID（必填）", required = true) String currencyItemId) {
        assertShopRole();
        return toJson(talentPriceService.enable(talentId, currencyItemId, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "disable_talent_price",
            description = "下架一个天赋价格行（幂等，仅置 DISABLED，价格行保留、可再次上架）。"
                    + "价格行不存在 → 40431；归属判定同定义写权（店家动别人的天赋 → 40302）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String disableTalentPrice(
            @McpToolParam(description = "天赋定义ID（必填）", required = true) String talentId,
            @McpToolParam(description = "计价货币物品ID（必填）", required = true) String currencyItemId) {
        assertShopRole();
        return toJson(talentPriceService.disable(talentId, currencyItemId, CurrentUser.id(), isAdmin()));
    }

    // ---------- 增减益定义 ----------

    @McpTool(name = "list_buffs",
            description = "列出增减益定义（含 effects 与全部字段），用于拿到 buffId。默认只出启用项；"
                    + "status 传 DISABLED 是店家/管理员能力（玩家传会被拒，不是静默忽略）；可见范围按组过滤，"
                    + "由服务端判定。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listBuffs(
            @McpToolParam(description = "状态：ENABLED / DISABLED；不传默认只出启用项",
                    required = false) String status) {
        assertShopRole();
        return toJson(buffService.list(status, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "get_buff",
            description = "读取单个增减益定义详情（含 effects 与全部字段），用于编辑前读当前完整值。"
                    + "按组过滤可见范围：范围外与不存在一样都是 40432。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getBuff(
            @McpToolParam(description = "增减益定义ID（必填）", required = true) String buffId) {
        assertShopRole();
        return toJson(buffService.detail(buffId, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "create_buff",
            description = "新建一个增减益定义（一律以**启用**起步，创建者 = 当前身份）。返回增减益视图（含 buffId）。"
                    + "buffName / buffCategory / effects 必填（effects 至少 1 条）；durationRounds 可选 1~99 缺省 1；"
                    + "effectTarget 取字典 BUFF_EFFECT_TARGET、buffCategory 取字典 BUFF_CATEGORY、"
                    + "ATTR 行的 attrCode 取字典 CHAR_ATTR，均由服务端校验。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String createBuff(McpDefinitionInputs.CreateBuffInput input) {
        assertShopRole();
        BuffDtos.SaveBuffRequest request = new BuffDtos.SaveBuffRequest(
                input.buffName(), input.buffDesc(), input.buffCategory(), input.durationRounds(),
                input.effectDesc(), input.affectBuilding(), buffEffects(input.effects()));
        return toJson(buffService.create(CurrentUser.id(), request));
    }

    @McpTool(name = "update_buff",
            description = "修改增减益定义（PUT 整体替换：请先 get_buff 读当前完整值，再提交完整的期望状态；"
                    + "未传的可选字段会被清空/回默认）。字段集与 create_buff 完全相同（effects 必填且整体替换）；"
                    + "管理员可改任意增减益，店家只能改自己创建的（否则 40302）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String updateBuff(McpDefinitionInputs.UpdateBuffInput input) {
        assertShopRole();
        BuffDtos.SaveBuffRequest request = new BuffDtos.SaveBuffRequest(
                input.buffName(), input.buffDesc(), input.buffCategory(), input.durationRounds(),
                input.effectDesc(), input.affectBuilding(), buffEffects(input.effects()));
        return toJson(buffService.update(input.buffId(), CurrentUser.id(), isAdmin(), request));
    }

    @McpTool(name = "enable_buff",
            description = "启用一个增减益定义（写既有记录，幂等）。归属判定同 update_buff：管理员放行，"
                    + "店家只能操作自己创建的（否则 40302）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String enableBuff(
            @McpToolParam(description = "增减益定义ID（必填）", required = true) String buffId) {
        assertShopRole();
        return toJson(buffService.enable(buffId, CurrentUser.id(), isAdmin()));
    }

    @McpTool(name = "disable_buff",
            description = "停用一个增减益定义（写既有记录，幂等）：停用后不能新施加 / 新挂靠，已存在的行照原回合数走完。"
                    + "归属判定同 update_buff：管理员放行，店家只能操作自己创建的（否则 40302）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String disableBuff(
            @McpToolParam(description = "增减益定义ID（必填）", required = true) String buffId) {
        assertShopRole();
        return toJson(buffService.disable(buffId, CurrentUser.id(), isAdmin()));
    }

    // ---------- 读辅助 ----------

    @McpTool(name = "list_shop_players",
            description = "列出当前店家/管理员可发放的玩家名单（发放弹窗用的读口，形状同 GET /api/shop/players）："
                    + "每项 {userId, loginName, nickname}。管理员 → 全部 PLAYER；店家 → 同组玩家；"
                    + "无组店家 → 仅无组玩家。不分页、不收关键字。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listShopPlayers() {
        assertShopRole();
        List<UserDtos.PlayerBriefView> views = userService.listPlayersOfCallerGroup(CurrentUser.id()).stream()
                .map(UserDtos.PlayerBriefView::of)
                .toList();
        return toJson(views);
    }

    // ---------- 入参映射（MCP 形状 → 业务 DTO）----------

    private static List<ItemDtos.ItemEffectInput> itemEffects(List<McpToolInputs.EffectInput> effects) {
        return effects == null ? null : effects.stream()
                .map(effect -> new ItemDtos.ItemEffectInput(effect.attrCode(), effect.numValue()))
                .toList();
    }

    private static List<ItemDtos.SaveItemBuffItem> itemBuffs(List<McpToolInputs.ItemBuffInput> buffs) {
        return buffs == null ? null : buffs.stream()
                .map(buff -> new ItemDtos.SaveItemBuffItem(buff.buffId(), buff.durationRounds(),
                        buff.targetType(), buff.timingType()))
                .toList();
    }

    private static List<SkillDtos.SaveSkillCostItem> skillCosts(List<McpToolInputs.SkillCostInput> costs) {
        return costs == null ? null : costs.stream()
                .map(cost -> new SkillDtos.SaveSkillCostItem(cost.costType(), cost.costAmount(),
                        cost.amountMode(), cost.itemId(), cost.itemType()))
                .toList();
    }

    private static List<SkillDtos.EffectInput> skillEffects(List<McpToolInputs.EffectInput> effects) {
        return effects == null ? null : effects.stream()
                .map(effect -> new SkillDtos.EffectInput(effect.attrCode(), effect.numValue()))
                .toList();
    }

    private static List<SkillDtos.SaveSkillBuffItem> skillBuffs(List<McpToolInputs.SkillBuffInput> buffs) {
        return buffs == null ? null : buffs.stream()
                .map(buff -> new SkillDtos.SaveSkillBuffItem(buff.buffId(), buff.durationRounds(),
                        buff.targetType()))
                .toList();
    }

    private static List<TalentDtos.EffectInput> talentEffects(List<McpToolInputs.EffectInput> effects) {
        return effects == null ? null : effects.stream()
                .map(effect -> new TalentDtos.EffectInput(effect.attrCode(), effect.numValue()))
                .toList();
    }

    private static List<BuffDtos.BuffEffectInput> buffEffects(
            List<McpDefinitionInputs.BuffEffectInput> effects) {
        return effects == null ? null : effects.stream()
                .map(effect -> new BuffDtos.BuffEffectInput(effect.effectTarget(), effect.attrCode(),
                        effect.effectValue()))
                .toList();
    }

    // ---------- 身份自检 ----------

    /** 是否管理员：照抄各定义 Controller 的 {@code isAdmin}——只有它决定管理员放行这一支。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }

    /**
     * MCP 的权限闸门，与 {@link McpTools#assertShopRole()} / {@link McpCreateTools} 同一句判据、同一段文案。
     * 抛业务异常而不是返回空结果：MCP 会把它变成 {@code isError=true} 的可读文本。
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

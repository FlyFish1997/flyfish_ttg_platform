package com.flyfish.prd.mcp;

import com.flyfish.prd.persona.CharacterPersonaBindingService;
import com.flyfish.prd.character.CharacterCloneDtos;
import com.flyfish.prd.character.CharacterCloneService;
import com.flyfish.prd.character.CharacterDtos;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.character.CharacterStatuses;
import com.flyfish.prd.characterability.CharacterAbilityDtos;
import com.flyfish.prd.characterability.CharacterAbilityService;
import com.flyfish.prd.characterability.EffectiveAttributeService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.item.CharacterItemService;
import com.flyfish.prd.item.ItemDtos;
import com.flyfish.prd.race.RaceAttrService;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * MCP 适配层：「NPC 角色卡」域的读 / 写 / 操作工具（25 个）。
 *
 * <p>每个工具都是既有 Service 的一层薄包装：身份取 {@link CurrentUser#id()}，
 * 归属、可见性、状态机、数值校验、槽位 / 容量限制等全部交给既有 Service，
 * 这里不重写业务规则，也没有任何 try/catch。
 *
 * <p>每个工具第一行都过 {@link #assertShopRole()}（与 {@link McpTools} 同一句判据与文案）。
 * 返回值为既有 View / DTO 序列化后的 JSON 字符串，与 REST 响应的 {@code data} 同形。
 *
 * <p>注解口径：只读工具全部为 {@code readOnlyHint=true, destructiveHint=false,
 * idempotentHint=true}；复制与加物品属于追加语义，{@code destructiveHint=false,
 * idempotentHint=false}；修改、启停、转让、授权、撤回、装备变更、授予 / 解除、刷新与人格绑定
 * 均写既有记录，{@code destructiveHint=true}，幂等性按 Service 文档如实标注。
 */
@Component
public class McpNpcTools {

    private final CharacterService characterService;
    private final CharacterCloneService characterCloneService;
    private final CharacterItemService characterItemService;
    private final CharacterAbilityService characterAbilityService;
    private final EffectiveAttributeService effectiveAttributeService;
    private final CharacterPersonaBindingService personaBindingService;
    private final RaceAttrService raceAttrService;
    private final ObjectMapper objectMapper;

    public McpNpcTools(CharacterService characterService,
                       CharacterCloneService characterCloneService,
                       CharacterItemService characterItemService,
                       CharacterAbilityService characterAbilityService,
                       EffectiveAttributeService effectiveAttributeService,
                       CharacterPersonaBindingService personaBindingService,
                       RaceAttrService raceAttrService,
                       ObjectMapper objectMapper) {
        this.characterService = characterService;
        this.characterCloneService = characterCloneService;
        this.characterItemService = characterItemService;
        this.characterAbilityService = characterAbilityService;
        this.effectiveAttributeService = effectiveAttributeService;
        this.personaBindingService = personaBindingService;
        this.raceAttrService = raceAttrService;
        this.objectMapper = objectMapper;
    }

    // ---------- 读 ----------

    @McpTool(name = "get_npc_character",
            description = "读取一张 NPC 线角色卡的详情（身份字段、三态立绘生效值、17 项数值与派生字段等）。"
                    + "仅卡主本人可见；卡不存在、类别不符或不可见按 40406 处理。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getNpcCharacter(
            @McpToolParam(description = "角色卡ID（必填）", required = true) String characterId) {
        assertShopRole();
        return toJson(characterService.viewOf(
                characterService.requireVisibleTo(characterId, CurrentUser.id())));
    }

    @McpTool(name = "list_copyable_npc_characters",
            description = "列出**被有效授权给我复制**的 NPC 角色卡（含 characterId / characterName / ownerId / shareId）。"
                    + "只含授权 ACTIVE 且授权者仍是当前卡主的记录；已使用、已撤回或卡片已转让的不再出现。"
                    + "不需要参数。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listCopyableNpcCharacters() {
        assertShopRole();
        return toJson(characterCloneService.listCopyable(CurrentUser.id()));
    }

    @McpTool(name = "list_npc_shares",
            description = "列出某张 NPC 角色卡的复制授权记录（含已使用 / 已撤回，返回 shareId 可供撤回操作）。"
                    + "只有卡主能看；持有效授权的店家可见但非卡主返回 40302，不可见返回 40406。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listNpcShares(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 角色卡）", required = true)
            String characterId) {
        assertShopRole();
        List<CharacterCloneDtos.CharacterShareView> views =
                characterCloneService.listShares(characterId, CurrentUser.id()).stream()
                        .map(CharacterCloneDtos.CharacterShareView::of)
                        .toList();
        return toJson(views);
    }

    @McpTool(name = "get_npc_items",
            description = "读取一张角色卡的持有物品列表（含背包容量、散放总体积与每行持有记录）。"
                    + "按实际卡读取，不传战役镜像上下文。读取权限由服务层判定：卡主，"
                    + "或该角色未结束战役的店家 / 管理员。返回 CharacterItemsView。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getNpcItems(
            @McpToolParam(description = "角色卡ID（必填）", required = true) String characterId) {
        assertShopRole();
        return toJson(characterItemService.list(characterId, CurrentUser.id(), null));
    }

    @McpTool(name = "get_npc_abilities",
            description = "读取一张角色卡的能力面板（skillSlotLimit / equippedSkillCount / talents / skills / skippedSkills），"
                    + "含已解除的历史行，行 status 为真实状态。按实际卡读取，不读战役镜像。"
                    + "读取权限由服务层判定：卡主，或该角色未结束战役的店家 / 管理员（否则 40302 / 40406）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getNpcAbilities(
            @McpToolParam(description = "角色卡ID（必填）", required = true) String characterId) {
        assertShopRole();
        return toJson(characterAbilityService.abilities(characterId, CurrentUser.id()));
    }

    @McpTool(name = "get_character_effective_attrs",
            description = "读取一张角色卡的有效属性视图：{characterId, base, modifiers, effective}，"
                    + "effective = base + 全部常驻修正（不含本场战斗临时增益）。按实际卡计算，不读战役镜像。"
                    + "权限由服务层判定：卡主，或该角色未结束战役的店家 / 管理员（否则 40302 / 40406）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getCharacterEffectiveAttrs(
            @McpToolParam(description = "角色卡ID（必填）", required = true) String characterId) {
        assertShopRole();
        return toJson(effectiveAttributeService.viewForCampaign(
                characterId, null, CurrentUser.id()));
    }

    @McpTool(name = "get_npc_persona",
            description = "读取一张角色卡的 AI 人格绑定（{characterId, personaId}，personaId 为 null = 未绑定）。"
                    + "仅卡主 / 同组店家 / 管理员可读，由服务层判定；AI 托管只对已绑定人格的 NPC 发起决策。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getNpcPersona(
            @McpToolParam(description = "角色卡ID（必填）", required = true) String characterId) {
        assertShopRole();
        return toJson(personaBindingService.persona(characterId, CurrentUser.id()));
    }

    @McpTool(name = "list_race_attrs",
            description = "列出全部种族及各自的五项种族数值（raceId / raceName / strength / constitution / "
                    + "spirit / agility / charm；无行或列为 NULL 时对应数值返回 null）。"
                    + "用于建卡或改卡数值时核对种族值，与 GET /api/race-attrs 同形。"
                    + "不需要参数。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listRaceAttrs() {
        assertShopRole();
        return toJson(raceAttrService.listAll());
    }

    // ---------- 改卡 / 状态 / 转让 ----------

    @McpTool(name = "update_npc_character",
            description = "修改一张 NPC 线角色卡的身份类字段与数值。只改非空项；未传/null = 不改；"
                    + "portraitLowUrl/portraitDeadUrl 空串 = 清空回默认（portraitUrl 空串同样回到默认立绘；"
                    + "professionId 空串 = 清空职业，服务层同步清空职业等级）。"
                    + "数值 7 项口径与建卡一致并交给服务层校验：等级 / 职业等级不得为负，无职业不得给职业等级，"
                    + "五项属性须同给同省，且按种族值、等级 × 10 上限与属性点额度校验，任一不过整笔拒绝。"
                    + "只有卡主可改。返回更新后的角色卡视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String updateNpcCharacter(McpNpcInputs.UpdateNpcCharacterInput input) {
        assertShopRole();
        CharacterDtos.UpdateNpcCharacterRequest request = new CharacterDtos.UpdateNpcCharacterRequest(
                input.characterName(), input.gender(), input.raceId(), input.professionId(),
                input.portraitUrl(), input.background(), input.level(), input.professionLevel(),
                input.strength(), input.constitution(), input.spirit(), input.agility(),
                input.charm(), input.portraitLowUrl(), input.portraitDeadUrl());
        CharacterDtos.NpcCharacterView view = characterService.viewOf(characterService.update(
                input.characterId(), CurrentUser.id(),
                request.characterName(), request.gender(), request.raceId(), request.professionId(),
                request.portraitUrl(), request.portraitLowUrl(), request.portraitDeadUrl(),
                request.background(), request.numericPatch()));
        return toJson(view);
    }

    @McpTool(name = "enable_npc_character",
            description = "启用一张自己名下的 NPC 线角色卡（状态置为 ACTIVE；草稿 / 停用均可启用）。"
                    + "只写状态字段，重复启用幂等。只有卡主可操作。返回角色卡视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String enableNpcCharacter(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 线角色卡）", required = true)
            String characterId) {
        assertShopRole();
        return toJson(characterService.viewOf(characterService.setStatus(
                characterId, CurrentUser.id(), CharacterStatuses.CHARACTER_ACTIVE)));
    }

    @McpTool(name = "disable_npc_character",
            description = "停用一张自己名下的 NPC 线角色卡（状态置为 DISABLED）。"
                    + "只写状态字段，重复停用幂等。只有卡主可操作。返回角色卡视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String disableNpcCharacter(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 线角色卡）", required = true)
            String characterId) {
        assertShopRole();
        return toJson(characterService.viewOf(characterService.setStatus(
                characterId, CurrentUser.id(), CharacterStatuses.CHARACTER_DISABLED)));
    }

    @McpTool(name = "transfer_npc_character",
            description = "把自己名下的一张 NPC 角色卡转让给另一位店家（即刻生效）：接收方必须是店家账号；"
                    + "成功后原卡主的复制授权全部作废。仅 NPC 类型卡可转让（固定物建筑卡不可转让）。"
                    + "转让后原卡主不再拥有该卡，重复调用会被拒（不幂等）。只有卡主可转。"
                    + "返回转让后的角色卡视图（userId 已是接收方）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String transferNpcCharacter(
            @McpToolParam(description = "要转让的角色卡ID（必填，必须是当前身份名下的 NPC 角色卡）", required = true)
            String characterId,
            @McpToolParam(description = "接收方用户ID（必填，必须是店家账号）", required = true) String toUserId) {
        assertShopRole();
        return toJson(characterService.viewOf(
                characterService.transfer(characterId, CurrentUser.id(), toUserId)));
    }

    // ---------- 复制授权 / 复制 ----------

    @McpTool(name = "share_npc_character",
            description = "把自己名下的一张 NPC 角色卡授权给同组的另一位店家复制（一次性授权；同一目标重复授权"
                    + "复用同一行并置回 ACTIVE、清空 usedAt，幂等）。一次性复制成功后该授权置 USED；"
                    + "不能授权给自己 / 管理员 / 玩家 / 别组店家（服务层 40000）。返回授权记录视图（含 shareId）。"
                    + "只有卡主可授权。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String shareNpcCharacter(
            @McpToolParam(description = "要授权的角色卡ID（必填，必须是当前身份名下的 NPC 角色卡）", required = true)
            String characterId,
            @McpToolParam(description = "被授权店家的用户ID（必填，必须是卡主同组的店家账号，不能是本人）",
                    required = true) String toUserId) {
        assertShopRole();
        return toJson(CharacterCloneDtos.CharacterShareView.of(
                characterCloneService.share(characterId, CurrentUser.id(), toUserId)));
    }

    @McpTool(name = "revoke_npc_share",
            description = "作为 NPC 卡主撤回一条复制授权（ACTIVE / USED → REVOKED，幂等）；"
                    + "撤回后对方不能再复制，但不影响已经复制出来的副本。"
                    + "shareId 必须属于该 NPC，否则 40427；只有卡主能撤回。返回授权记录视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String revokeNpcShare(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 角色卡）", required = true)
            String characterId,
            @McpToolParam(description = "要撤回的授权记录ID（必填，可先用 list_npc_shares 获取）", required = true)
            String shareId) {
        assertShopRole();
        return toJson(CharacterCloneDtos.CharacterShareView.of(
                characterCloneService.revoke(characterId, shareId, CurrentUser.id())));
    }

    @McpTool(name = "copy_npc_character",
            description = "把一张 NPC 角色卡复制成当前身份名下的新 NPC 卡（全卡复制：新 characterId、"
                    + "名称加「（副本）」、状态 ACTIVE，并复制数值、持有物品、天赋与技能；不复制战役行 / 状态 / 日志）。"
                    + "卡主自复制不占授权；被授权者须有有效同组授权，复制成功后该授权置 USED（一次一授权）。"
                    + "玩家卡不可复制；每次调用都新建一张，不幂等。返回新卡视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String copyNpcCharacter(
            @McpToolParam(description = "源 NPC 角色卡ID（必填，当前身份自有的卡或持有效授权可复制的卡）",
                    required = true) String characterId) {
        assertShopRole();
        return toJson(characterService.viewOf(
                characterCloneService.copy(characterId, CurrentUser.id())));
    }

    // ---------- 物品 / 装备 ----------

    @McpTool(name = "add_npc_item",
            description = "给一张自己名下的 NPC 卡添加物品（新行一律散放，装备是另一个动作）。"
                    + "quantity 可选，缺省按 1；物品必须存在且启用，数量 / 可堆叠合并 / 无背包时仅背包可散放 / "
                    + "体积与容量限制均由服务层校验。玩家卡不能直接加物品（只能从仓库取出，服务层 40000）。"
                    + "返回新增或合并后的持有行视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String addNpcItem(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 卡）", required = true)
            String characterId,
            @McpToolParam(description = "物品定义ID（必填，必须是存在且启用的物品）", required = true)
            String itemId,
            @McpToolParam(description = "数量（可选，正整数；不传由服务层按 1 读）", required = false)
            Integer quantity) {
        assertShopRole();
        ItemDtos.CharacterItemView view = characterItemService.add(
                characterId, CurrentUser.id(), new ItemDtos.AddItemRequest(itemId, quantity));
        return toJson(view);
    }

    @McpTool(name = "equip_npc_item",
            description = "把一张自己名下 NPC 卡上的一条持有记录装备到指定槽位（equipSlot 取字典 EQUIP_SLOT）。"
                    + "槽位与物品类型 / 部位匹配、可堆叠物品不可装备、手持方式、同槽占用、背包换装容量等"
                    + "全部由服务层校验；已经在该槽时重复装备幂等成功。只有卡主可操作。"
                    + "返回持有行视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String equipNpcItem(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 卡）", required = true)
            String characterId,
            @McpToolParam(description = "角色物品持有记录ID（必填，来自 get_npc_items 的 characterItemId）",
                    required = true) String characterItemId,
            @McpToolParam(description = "目标装备槽码值（必填，取字典 EQUIP_SLOT）", required = true)
            String equipSlot) {
        assertShopRole();
        ItemDtos.CharacterItemView view = characterItemService.equip(
                characterId, CurrentUser.id(), characterItemId,
                new ItemDtos.EquipItemRequest(equipSlot));
        return toJson(view);
    }

    @McpTool(name = "unequip_npc_item",
            description = "卸下 NPC 卡上一条已装备的持有记录（清空槽位、回到散放或按服务层口径处理）。"
                    + "若卸下的是已装备背包且卡上还有散放物品，必须显式传 confirm=true（否则 40012），"
                    + "确认后这些散放物品会按 NPC 卡口径一并移除；没有散放物品时无需确认。"
                    + "confirm 缺省 false；本来就是散放状态时重复卸下幂等成功。只有卡主可操作。"
                    + "返回持有行视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String unequipNpcItem(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 卡）", required = true)
            String characterId,
            @McpToolParam(description = "角色物品持有记录ID（必填，来自 get_npc_items）", required = true)
            String characterItemId,
            @McpToolParam(description = "确认标记（可选 Boolean，缺省 false）；卸下已装备背包且卡上仍有散放物品时"
                    + "必须传 true，否则服务层返回 40012", required = false) Boolean confirm) {
        assertShopRole();
        ItemDtos.CharacterItemView view = characterItemService.unequip(
                characterId, CurrentUser.id(), characterItemId, Boolean.TRUE.equals(confirm));
        return toJson(view);
    }

    @McpTool(name = "remove_npc_item",
            description = "移除 NPC 卡上一条持有记录（NPC 卡按丢弃处理：status=REMOVED 且同时清空槽位；"
                    + "若为玩家卡则由服务层按回仓库口径处理）。若移除的是已装备背包且卡上还有散放物品，"
                    + "必须显式传 confirm=true（否则 40012），确认后散放物品会按服务层口径一并处理；"
                    + "没有散放物品时无需确认。confirm 缺省 false；重复移除幂等成功。只有卡主可操作。"
                    + "返回持有行视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String removeNpcItem(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 卡）", required = true)
            String characterId,
            @McpToolParam(description = "角色物品持有记录ID（必填，来自 get_npc_items）", required = true)
            String characterItemId,
            @McpToolParam(description = "确认标记（可选 Boolean，缺省 false）；移除已装备背包且卡上仍有散放物品时"
                    + "必须传 true，否则服务层返回 40012", required = false) Boolean confirm) {
        assertShopRole();
        ItemDtos.CharacterItemView view = characterItemService.remove(
                characterId, CurrentUser.id(), characterItemId, Boolean.TRUE.equals(confirm));
        return toJson(view);
    }

    // ---------- 天赋 / 技能 / 刷新 ----------

    @McpTool(name = "grant_character_talent",
            description = "给一张自己名下的 NPC 卡授予天赋（授予即生效，影响常驻属性修正并重算上限）。"
                    + "天赋定义须存在且启用并通过服务层组闸；当前已授予返回 40934，已解除的旧行会重新激活；"
                    + "玩家卡直接授予返回 40309。返回 CharacterTalentView。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String grantCharacterTalent(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 卡）", required = true)
            String characterId,
            @McpToolParam(description = "天赋定义ID（必填，须存在且启用；可先用 list_talents 获取）",
                    required = true) String talentId) {
        assertShopRole();
        CharacterAbilityDtos.CharacterTalentView view =
                characterAbilityService.grantTalentByCardOwner(
                        characterId, CurrentUser.id(), isAdmin(),
                        new CharacterAbilityDtos.GrantTalentRequest(talentId), null);
        return toJson(view);
    }

    @McpTool(name = "revoke_character_talent",
            description = "解除授予一张自己名下 NPC 卡上的一条天赋（行置为 INVALID，幂等；常驻修正与上限随之重算）。"
                    + "characterTalentId 必须属于该卡，否则 40424。返回 CharacterTalentView。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String revokeCharacterTalent(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 卡）", required = true)
            String characterId,
            @McpToolParam(description = "角色天赋行ID（必填，来自 get_npc_abilities 的 characterTalentId）",
                    required = true) String characterTalentId) {
        assertShopRole();
        return toJson(characterAbilityService.revokeTalent(
                characterId, CurrentUser.id(), characterTalentId, null));
    }

    @McpTool(name = "grant_character_skill",
            description = "给一张自己名下的 NPC 卡授予技能（授予即装配，行直接为 EQUIPPED 并占用职业槽位）。"
                    + "技能定义须存在且启用并通过服务层组闸；职业技能槽已满返回 40933，当前已授予返回 40934；"
                    + "已解除的旧行重新授予同样要判槽位；玩家卡直接授予返回 40309。返回 CharacterSkillView。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String grantCharacterSkill(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 卡）", required = true)
            String characterId,
            @McpToolParam(description = "技能定义ID（必填，须存在且启用；可先用 list_skills 获取）",
                    required = true) String skillId) {
        assertShopRole();
        CharacterAbilityDtos.CharacterSkillView view =
                characterAbilityService.grantSkillByCardOwner(
                        characterId, CurrentUser.id(), isAdmin(),
                        new CharacterAbilityDtos.GrantSkillRequest(skillId), null);
        return toJson(view);
    }

    @McpTool(name = "revoke_character_skill",
            description = "解除授予一张自己名下 NPC 卡上的一条技能（行置为 UNEQUIPPED 并腾出技能槽，幂等；"
                    + "常驻修正与上限随之重算）。characterSkillId 必须属于该卡，否则 40424。"
                    + "返回 CharacterSkillView。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String revokeCharacterSkill(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 卡）", required = true)
            String characterId,
            @McpToolParam(description = "角色技能行ID（必填，来自 get_npc_abilities 的 characterSkillId）",
                    required = true) String characterSkillId) {
        assertShopRole();
        return toJson(characterAbilityService.revokeSkill(
                characterId, CurrentUser.id(), characterSkillId, null));
    }

    @McpTool(name = "refresh_character_abilities",
            description = "按种族 / 职业自带清单刷新同步一张自己名下 NPC 卡的天赋与技能："
                    + "自带天赋 / 技能直接授予（技能占用槽位），不再自带的自动来源行被解除，"
                    + "MANUAL 手动行不受影响；槽位不足的自带技能不授予并在 skippedSkills 中点名。"
                    + "本工具不传战役上下文（仅战役外刷新），重复同步幂等。"
                    + "返回与能力面板同形的 CharacterAbilitiesView。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String refreshCharacterAbilities(
            @McpToolParam(description = "角色卡ID（必填，必须是当前身份名下的 NPC 卡）", required = true)
            String characterId) {
        assertShopRole();
        return toJson(characterAbilityService.refresh(characterId, CurrentUser.id(), null));
    }

    // ---------- AI 人格绑定 ----------

    @McpTool(name = "bind_npc_persona",
            description = "绑定或解绑一张 NPC 卡的 AI 人格 ID（项目只存字符串，人格由外部 AI 中心维护）。"
                    + "personaId 必填但允许传空串：空串 / 全空白 = 解绑。只有 NPC 卡可绑定（玩家卡 / "
                    + "固定物建筑卡由服务层拒绝）；仅卡主 / 同组店家 / 管理员可操作。"
                    + "重复绑定同一值幂等。返回 {characterId, personaId}（解绑后 personaId 为 null）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String bindNpcPersona(
            @McpToolParam(description = "角色卡ID（必填，必须是 NPC 卡）", required = true) String characterId,
            @McpToolParam(description = "人格ID（必填；允许空串或全空白，表示解绑）", required = true)
            String personaId) {
        assertShopRole();
        return toJson(personaBindingService.bindPersona(characterId, CurrentUser.id(), personaId));
    }

    // ---------- 权限闸门 / 序列化 ----------

    /** 是否管理员：与其它 MCP 工具 / Controller 同一判据。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }

    /**
     * MCP 的权限闸门，与 {@link McpTools#assertShopRole()} 同一句判据、同一段文案。
     * 抛业务异常让 MCP 层转成 {@code isError=true} 的可读结果，而不是静默返回空数据。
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

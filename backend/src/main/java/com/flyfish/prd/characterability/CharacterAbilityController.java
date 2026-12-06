package com.flyfish.prd.characterability;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 角色卡能力接口（契约 §94 起共 **6 个写读端点 + 1 个只读端点**）。前缀 **`/api/characters/{characterId}`**：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/abilities` | 卡主，或该角色未结束战役的店家 / 管理员（只读） |
 * | POST | `/talents` | 卡主（授予天赋） |
 * | POST | `/talents/{characterTalentId}/revoke` | 卡主（**解除授予**） |
 * | POST | `/skills` | 卡主（授予技能 = 装配，判槽位上限） |
 * | POST | `/skills/{characterSkillId}/revoke` | 卡主（**解除授予**） |
 * | POST | `/skills/{characterSkillId}/cast` | **卡主**，或该角色进行中战役的店家 / 管理员（契约 §39，§39.3） |
 * | GET | `/effective-attrs` | **卡主**，或该角色未结束战役的店家 / 管理员（契约 §40，§40.3） |
 * | POST | `/abilities/refresh` | 卡主（按种族 / 职业自带同步） |
 *
 * <p><b>契约 §94 的改动</b>（用户 2026-11-17：「不区分授予与装配的区别，授予即装配，拆下即解除授予」）：
 * 旧的 `talents/{id}/disable|enable` 与 `skills/{id}/equip|unequip` 四个端点**下线**，换成两个
 * `revoke`；授予端点自己就把状态落到「生效 / 已装配」并判槽位上限。语义只有两条：
 * **授予 = 装上**、**解除授予 = 卸下并腾出槽位**。
 *
 * **这些端点一个 `@PreAuthorize` 都没有**：与 {@code CharacterItemController} 同一做法——权限轴
 * 只有归属一条，由服务层走 {@code CharacterService.requireOwnedByAnyKind} 判（卡不存在 / 不可见 →
 * `40406`，非卡主 → `40302`）。在这里再挂角色注解只会多一层无用判定，还会把"卡主"两处分叉。
 *
 * 契约 §39 的 `cast` 多出第二条权限轴（该角色进行中战役的店家 / 管理员），判定收在
 * {@code CharacterUseAccess}，所以这里同样不挂角色注解（玩家卡主必须能调用自己的卡）。
 *
 * 前缀与玩家卡 / 角色物品两条线共用 `/api/characters`：这是**卡主自己的东西**，
 * NPC 卡主是店家、玩家卡主是玩家，两类卡共用同一套规则（§37.3 权限末段）。
 *
 * <p><b>D161 续：战役内展示读镜像。</b>`GET /abilities` 与 `GET /effective-attrs` 多一个
 * **可选**查询参数 `campaignCharacterId`（战役角色卡 id）：传了且该战役角色卡是启用中的
 * NPC 镜像副本时，读副本表（实际卡不动）；不传 / 玩家卡 / 未镜像 / 副本不属于这张卡 → 行为与以前
 * 完全一致。只加查询参数，不新增端点，`40406` / `40302` 口径不变。
 */
@RestController
@RequestMapping("/api/characters")
public class CharacterAbilityController {

    private final CharacterAbilityService characterAbilityService;
    private final SkillCastService skillCastService;
    private final EffectiveAttributeService effectiveAttributeService;

    public CharacterAbilityController(CharacterAbilityService characterAbilityService,
                                      SkillCastService skillCastService,
                                      EffectiveAttributeService effectiveAttributeService) {
        this.characterAbilityService = characterAbilityService;
        this.skillCastService = skillCastService;
        this.effectiveAttributeService = effectiveAttributeService;
    }

    /**
     * 能力面板：`{characterId, skillSlotLimit, equippedSkillCount, talents, skills}`。
     *
     * <p>**D161 续：战役内展示读镜像**——可选 `campaignCharacterId`（战役角色卡 id）：
     * 传了且该战役角色卡是启用中的 NPC 镜像副本 → 读天赋 / 技能副本表（行 id 返回副本的
     * `source_character_talent_id` / `source_character_skill_id`）；否则走实际卡，行为不变。
     */
    @GetMapping("/{characterId}/abilities")
    public ApiResponse<CharacterAbilityDtos.CharacterAbilitiesView> abilities(
            @PathVariable String characterId,
            @RequestParam(value = "campaignCharacterId", required = false) String campaignCharacterId) {
        return ApiResponse.ok(characterAbilityService.abilities(
                characterId, CurrentUser.id(), campaignCharacterId));
    }

    /**
     * **角色卡有效属性**（D54，契约 §40.3）：`{characterId,base,modifiers,effective}`。
     *
     * 谁：**卡主**（NPC 卡主 = 店家、玩家卡主 = 玩家），或该角色**未结束战役**
     * （`PREPARING / ONGOING`）的店家 / 管理员；其它人 → `40302`，角色不可见 → `40406`
     * （判定复用契约 §39 的 {@code CharacterUseAccess}）。**只读、无副作用**；
     * 不含本场战斗增益（临时来源只体现在战斗公式里）。
     *
     * <p>**D161 续：战役内展示读镜像**——可选 `campaignCharacterId`：传了且该战役角色卡是
     * 启用中的 NPC 镜像副本 → 基础五项与四路修正都读副本表（`characterId` 仍返回原角色卡 id）；
     * 否则走实际卡，行为不变。
     */
    @GetMapping("/{characterId}/effective-attrs")
    public ApiResponse<EffectiveAttrsDtos.EffectiveAttrsView> effectiveAttrs(
            @PathVariable String characterId,
            @RequestParam(value = "campaignCharacterId", required = false) String campaignCharacterId) {
        return ApiResponse.ok(effectiveAttributeService.viewForCampaign(
                characterId, campaignCharacterId, CurrentUser.id()));
    }

    /**
     * 刷新同步：按种族 / 职业自带清单对齐（§37.4），返回与 GET 同一形状。
     *
     * （批次 139 / D161 续）战役内查看 NPC 卡时**禁止**刷新同步：它会改实际卡，而战役内读的是镜像副本，
     * 既不符合「镜像卡不可调整」，也会让面板显示与实际卡回包不一致。传 `campaignCharacterId` → `40000`。
     */
    @PostMapping("/{characterId}/abilities/refresh")
    public ApiResponse<CharacterAbilityDtos.CharacterAbilitiesView> refresh(
            @PathVariable String characterId,
            @RequestParam(value = "campaignCharacterId", required = false) String campaignCharacterId) {
        return ApiResponse.ok(characterAbilityService.refresh(
                characterId, CurrentUser.id(), campaignCharacterId));
    }

    /**
     * 授予天赋 `{talentId}`（**店家内部渠道**，业务规则 §26 R8）。
     *
     * 定义须启用；**当前已授予** → `40934`（已解除的旧行会被重新激活，不报错）；
     * **玩家卡直接调用 → `40309`**（玩家卡的能力必须先在「技能天赋商城」购买、再从「我的待授予」授予）。
     */
    @PostMapping("/{characterId}/talents")
    public ApiResponse<CharacterAbilityDtos.CharacterTalentView> grantTalent(
            @PathVariable String characterId,
            @RequestParam(value = "campaignId", required = false) String campaignId,
            @RequestBody CharacterAbilityDtos.GrantTalentRequest request) {
        return ApiResponse.ok(characterAbilityService.grantTalentByCardOwner(
                characterId, CurrentUser.id(), isAdmin(), request, campaignId));
    }

    /** **解除授予**天赋（幂等，契约 §94.2 第 2 条）：行 → 失效；行不存在 / 不属于该卡 → `40424`。 */
    @PostMapping("/{characterId}/talents/{characterTalentId}/revoke")
    public ApiResponse<CharacterAbilityDtos.CharacterTalentView> revokeTalent(
            @PathVariable String characterId,
            @PathVariable String characterTalentId,
            @RequestParam(value = "campaignId", required = false) String campaignId) {
        return ApiResponse.ok(characterAbilityService.revokeTalent(
                characterId, CurrentUser.id(), characterTalentId, campaignId));
    }

    /**
     * 授予技能 `{skillId}`（**店家内部渠道**，业务规则 §26 R8）。
     *
     * **授予即装配**（契约 §94.2 第 1 条）：新行直接「已装配」，并在授予时判职业槽位上限；
     * 超上限 → `40933`。当前已授予 → `40934`（已解除的旧行会被重新激活）。
     */
    @PostMapping("/{characterId}/skills")
    public ApiResponse<CharacterAbilityDtos.CharacterSkillView> grantSkill(
            @PathVariable String characterId,
            @RequestParam(value = "campaignId", required = false) String campaignId,
            @RequestBody CharacterAbilityDtos.GrantSkillRequest request) {
        return ApiResponse.ok(characterAbilityService.grantSkillByCardOwner(
                characterId, CurrentUser.id(), isAdmin(), request, campaignId));
    }

    /** **解除授予**技能（幂等，契约 §94.2 第 1 条）：腾出槽位；行不存在 / 不属于该卡 → `40424`。 */
    @PostMapping("/{characterId}/skills/{characterSkillId}/revoke")
    public ApiResponse<CharacterAbilityDtos.CharacterSkillView> revokeSkill(
            @PathVariable String characterId,
            @PathVariable String characterSkillId,
            @RequestParam(value = "campaignId", required = false) String campaignId) {
        return ApiResponse.ok(characterAbilityService.revokeSkill(
                characterId, CurrentUser.id(), characterSkillId, campaignId));
    }

    /**
     * **战斗外施放技能**（D53，契约 §39.3 第 3 行）：只扣点 + 写操作日志。
     *
     * 谁：卡主（NPC 卡主 = 店家），或该角色进行中战役的店家 / 管理员（否则 `40302`；
     * 角色不可见 → `40406`）。**不生成增益、不改生命值**（§39.5 第 6 条）；返回 `SkillCastView`。
     */
    @PostMapping("/{characterId}/skills/{characterSkillId}/cast")
    public ApiResponse<CharacterAbilityDtos.SkillCastView> castSkill(
            @PathVariable String characterId,
            @PathVariable String characterSkillId,
            @RequestBody(required = false) CharacterAbilityDtos.SkillCastRequest request) {
        return ApiResponse.ok(skillCastService.cast(
                characterId, characterSkillId,
                request == null ? null : request.costItems(), CurrentUser.id()));
    }

    /** 是否管理员（业务规则 §26 R8 的内部渠道之一）。裸字符串 `"ADMIN"`，与既有控制器同一写法。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }
}

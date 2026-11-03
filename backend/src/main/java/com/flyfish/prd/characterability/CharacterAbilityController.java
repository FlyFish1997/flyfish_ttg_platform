package com.flyfish.prd.characterability;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 角色卡能力接口（契约 §37.3，批次 30；批次 33 加 1 个只读端点共 9 个）。前缀 **`/api/characters/{characterId}`**：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/abilities` | 卡主 |
 * | POST | `/talents` | 卡主（授予天赋） |
 * | POST | `/talents/{characterTalentId}/disable` `/enable` | 卡主 |
 * | POST | `/skills` | 卡主（授予技能） |
 * | POST | `/skills/{characterSkillId}/equip` `/unequip` | 卡主 |
 * | POST | `/skills/{characterSkillId}/cast` | **卡主**，或该角色进行中战役的店家 / 管理员（批次 32，§39.3） |
 * | GET | `/effective-attrs` | **卡主**，或该角色未结束战役的店家 / 管理员（批次 33，§40.3） |
 * | POST | `/abilities/refresh` | 卡主（按种族 / 职业自带同步） |
 *
 * **这些端点一个 `@PreAuthorize` 都没有**：与 {@code CharacterItemController} 同一做法——权限轴
 * 只有归属一条，由服务层走 {@code CharacterService.requireOwnedByAnyKind} 判（卡不存在 / 不可见 →
 * `40406`，非卡主 → `40302`）。在这里再挂角色注解只会多一层无用判定，还会把"卡主"两处分叉。
 *
 * 批次 32 的 `cast` 多出第二条权限轴（该角色进行中战役的店家 / 管理员），判定收在
 * {@code CharacterUseAccess}，所以这里同样不挂角色注解（玩家卡主必须能调用自己的卡）。
 *
 * 前缀与玩家卡 / 角色物品两条线共用 `/api/characters`：这是**卡主自己的东西**，
 * NPC 卡主是店家、玩家卡主是玩家，两类卡共用同一套规则（§37.3 权限末段）。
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

    /** 能力面板：`{characterId, skillSlotLimit, equippedSkillCount, talents, skills}`。 */
    @GetMapping("/{characterId}/abilities")
    public ApiResponse<CharacterAbilityDtos.CharacterAbilitiesView> abilities(
            @PathVariable String characterId) {
        return ApiResponse.ok(characterAbilityService.abilities(characterId, CurrentUser.id()));
    }

    /**
     * **角色卡有效属性**（批次 33 / D54，契约 §40.3）：`{characterId, base, modifiers, effective}`。
     *
     * 谁：**卡主**（NPC 卡主 = 店家、玩家卡主 = 玩家），或该角色**未结束战役**
     * （`PREPARING / ONGOING`）的店家 / 管理员；其它人 → `40302`，角色不可见 → `40406`
     * （判定复用批次 32 的 {@code CharacterUseAccess}）。**只读、无副作用**；
     * 不含本场战斗增益（临时来源只体现在战斗公式里）。
     */
    @GetMapping("/{characterId}/effective-attrs")
    public ApiResponse<EffectiveAttrsDtos.EffectiveAttrsView> effectiveAttrs(
            @PathVariable String characterId) {
        return ApiResponse.ok(effectiveAttributeService.view(characterId, CurrentUser.id()));
    }

    /** 刷新同步：按种族 / 职业自带清单对齐（§37.4），返回与 GET 同一形状。 */
    @PostMapping("/{characterId}/abilities/refresh")
    public ApiResponse<CharacterAbilityDtos.CharacterAbilitiesView> refresh(
            @PathVariable String characterId) {
        return ApiResponse.ok(characterAbilityService.refresh(characterId, CurrentUser.id()));
    }

    /**
     * 授予天赋 `{talentId}`（**店家内部渠道**，业务规则 §26 R8）。
     *
     * 定义须启用；已拥有（含失效）→ `40934`；**玩家卡直接调用 → `40309`**
     * （玩家卡的能力必须先在「技能天赋商城」购买、再从「我的待授予」授予）。
     */
    @PostMapping("/{characterId}/talents")
    public ApiResponse<CharacterAbilityDtos.CharacterTalentView> grantTalent(
            @PathVariable String characterId,
            @RequestBody CharacterAbilityDtos.GrantTalentRequest request) {
        return ApiResponse.ok(characterAbilityService.grantTalentByCardOwner(
                characterId, CurrentUser.id(), isAdmin(), request));
    }

    /** 禁用天赋（幂等）：行 → 失效；行不存在 / 不属于该卡 → `40424`。 */
    @PostMapping("/{characterId}/talents/{characterTalentId}/disable")
    public ApiResponse<CharacterAbilityDtos.CharacterTalentView> disableTalent(
            @PathVariable String characterId,
            @PathVariable String characterTalentId) {
        return ApiResponse.ok(characterAbilityService.disableTalent(
                characterId, CurrentUser.id(), characterTalentId));
    }

    /** 启用天赋（幂等）。 */
    @PostMapping("/{characterId}/talents/{characterTalentId}/enable")
    public ApiResponse<CharacterAbilityDtos.CharacterTalentView> enableTalent(
            @PathVariable String characterId,
            @PathVariable String characterTalentId) {
        return ApiResponse.ok(characterAbilityService.enableTalent(
                characterId, CurrentUser.id(), characterTalentId));
    }

    /**
     * 授予技能 `{skillId}`（**店家内部渠道**，业务规则 §26 R8）。
     *
     * 定义须启用；已拥有（含已拆下）→ `40934`；**玩家卡直接调用 → `40309`**；新行未装配。
     */
    @PostMapping("/{characterId}/skills")
    public ApiResponse<CharacterAbilityDtos.CharacterSkillView> grantSkill(
            @PathVariable String characterId,
            @RequestBody CharacterAbilityDtos.GrantSkillRequest request) {
        return ApiResponse.ok(characterAbilityService.grantSkillByCardOwner(
                characterId, CurrentUser.id(), isAdmin(), request));
    }

    /** 装配技能（幂等）：定义须启用；超职业 `skill_slot_limit` → `40933`。 */
    @PostMapping("/{characterId}/skills/{characterSkillId}/equip")
    public ApiResponse<CharacterAbilityDtos.CharacterSkillView> equipSkill(
            @PathVariable String characterId,
            @PathVariable String characterSkillId) {
        return ApiResponse.ok(characterAbilityService.equipSkill(
                characterId, CurrentUser.id(), characterSkillId));
    }

    /** 拆下技能（幂等）。 */
    @PostMapping("/{characterId}/skills/{characterSkillId}/unequip")
    public ApiResponse<CharacterAbilityDtos.CharacterSkillView> unequipSkill(
            @PathVariable String characterId,
            @PathVariable String characterSkillId) {
        return ApiResponse.ok(characterAbilityService.unequipSkill(
                characterId, CurrentUser.id(), characterSkillId));
    }

    /**
     * **战斗外施放技能**（批次 32 / D53，契约 §39.3 第 3 行）：只扣点 + 写操作日志。
     *
     * 谁：卡主（NPC 卡主 = 店家），或该角色进行中战役的店家 / 管理员（否则 `40302`；
     * 角色不可见 → `40406`）。**不生成增益、不改生命值**（§39.5 第 6 条）；返回 `SkillCastView`。
     */
    @PostMapping("/{characterId}/skills/{characterSkillId}/cast")
    public ApiResponse<CharacterAbilityDtos.SkillCastView> castSkill(
            @PathVariable String characterId,
            @PathVariable String characterSkillId) {
        return ApiResponse.ok(skillCastService.cast(
                characterId, characterSkillId, CurrentUser.id()));
    }

    /** 是否管理员（业务规则 §26 R8 的内部渠道之一）。裸字符串 `"ADMIN"`，与既有控制器同一写法。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }
}

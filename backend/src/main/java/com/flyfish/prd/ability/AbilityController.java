package com.flyfish.prd.ability;

import com.flyfish.prd.common.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 种族 / 职业自带能力清单接口（契约 §36.3，批次 29）。4 个端点：
 *
 * | 方法 | 路径 | 谁 | 说明 |
 * |---|---|---|---|
 * | GET | `/api/races/{raceId}/abilities` | 登录 | `{raceId, talents:[TalentView], skills:[SkillView]}`，只含启用行 |
 * | PUT | `/api/races/{raceId}/abilities` | **管理员** | `{talentIds, skillIds}` 整体替换（不删行） |
 * | GET | `/api/professions/{professionId}/abilities` | 登录 | 同种族，`professionId` 换掉 `raceId` |
 * | PUT | `/api/professions/{professionId}/abilities` | **管理员** | 同上 |
 *
 * 路径沿用「挂在 owner 下」的形态（`/api/races/{id}/abilities`），而不是另起
 * `/api/race-abilities`：自带清单是**某个种族 / 职业的属性**，不是独立资源——
 * URL 本身就说明了"哪个 owner 的能力"，也让 40417 / 40418 的归属一目了然。
 *
 * 管理员判定用 {@code hasRole('ADMIN')} 的既有写法（与 {@code ItemController} 一致）：
 * {@code Roles.ADMIN} 是裸字符串 {@code "ADMIN"}，直接写进注解不是 SpEL，会启动即报错。
 */
@RestController
@RequestMapping("/api")
public class AbilityController {

    private final AbilityService abilityService;

    public AbilityController(AbilityService abilityService) {
        this.abilityService = abilityService;
    }

    /** 种族自带清单：登录可读；种族不存在 → `40417`。 */
    @GetMapping("/races/{raceId}/abilities")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<AbilityDtos.RaceAbilityView> raceAbilities(@PathVariable String raceId) {
        return ApiResponse.ok(abilityService.raceAbilities(raceId));
    }

    /** 整体替换种族自带清单（管理员）；种族不存在 → `40417`。 */
    @PutMapping("/races/{raceId}/abilities")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<AbilityDtos.RaceAbilityView> replaceRaceAbilities(
            @PathVariable String raceId,
            @RequestBody AbilityDtos.SaveAbilitiesRequest request) {
        return ApiResponse.ok(abilityService.replaceRaceAbilities(raceId, request));
    }

    /** 职业自带清单：登录可读；职业不存在 → `40418`。 */
    @GetMapping("/professions/{professionId}/abilities")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<AbilityDtos.ProfessionAbilityView> professionAbilities(
            @PathVariable String professionId) {
        return ApiResponse.ok(abilityService.professionAbilities(professionId));
    }

    /** 整体替换职业自带清单（管理员）；职业不存在 → `40418`。 */
    @PutMapping("/professions/{professionId}/abilities")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<AbilityDtos.ProfessionAbilityView> replaceProfessionAbilities(
            @PathVariable String professionId,
            @RequestBody AbilityDtos.SaveAbilitiesRequest request) {
        return ApiResponse.ok(abilityService.replaceProfessionAbilities(professionId, request));
    }
}

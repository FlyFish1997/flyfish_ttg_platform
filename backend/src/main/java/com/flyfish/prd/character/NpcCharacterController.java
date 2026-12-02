package com.flyfish.prd.character;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * NPC 角色卡接口（契约 §5）。7 个端点：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | POST | `/api/npc-characters` | 店家（含管理员） |
 * | GET | `/api/npc-characters` | **店家**（只看得到自己的） |
 * | GET | `/api/npc-characters/{id}` | **店家**，不是我的 → 404 |
 * | PUT | `/api/npc-characters/{id}` | 卡主 |
 * | POST | `/api/npc-characters/{id}/enable` `/disable` | 卡主 |
 * | POST | `/api/npc-characters/{id}/transfer` | 卡主 |
 *
 * **7 个端点全部挂 {@code @PreAuthorize(Roles.SHOP_OR_ADMIN)}**：
 * 5 个写接口是应用层校验第 16 条；**2 个读接口是 2026-10-11 用户要求「玩家不能有这些权限」
 * 之后收紧的**（原来只要求登录）。「店家改别人的卡」是另一回事，由服务层的
 * {@link CharacterService#requireOwnedBy} 判成 40302。
 *
 * ⚠️ **玩家角色卡走的是另一条路**：`/api/characters/**`（§14.2，`character_kind = PLAYER`），
 * 那里是玩家自己的卡、**不收紧**。所以"NPC 这条线"整体是店家专属的。
 *
 * 卡主（`user_id`）与类别（`character_kind`）由服务端填，请求体里没有这两项；
 * **数值 17 项进响应**：建卡可以带等级 + 五属性；**批次 95（契约 §88.1）起改卡也收数值**——
 * 等级 / 职业等级 / 五项属性共 7 个可选字段（仍「只改非空项」），校验与派生重算在服务层。
 * **响应一律经 {@link CharacterService#viewOf} 装配**——（契约 §45）起多了 3 个派生字段
 * （`attrCap` / `expToNextLevel` / `professionExpToNextLevel`，契约 §45.3），
 * 其中职业轨那项要读职业曲线表，不能在这里自己拼。
 */
@RestController
@RequestMapping("/api")
public class NpcCharacterController {

    private final CharacterService characterService;

    public NpcCharacterController(CharacterService characterService) {
        this.characterService = characterService;
    }

    @PostMapping("/npc-characters")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CharacterDtos.NpcCharacterView> create(
            @Valid @RequestBody CharacterDtos.CreateNpcCharacterRequest request) {
        // 卡主按当前登录用户填、类别写死 NPC，两者都不从请求体收；
        // 数值 6 项（等级 + 五属性）打包给服务层，校验与派生值都在那里（契约 §25.2 / §25.3）
        CharacterEntity character = characterService.create(
                CurrentUser.id(),
                // （D164 / 契约 §134）：种类可选，缺省 NPC；固定物建筑也在这条建卡口上
                request.characterKind(),
                request.characterName(), request.gender(), request.raceId(),
                request.professionId(),
                request.portraitUrl(), request.portraitLowUrl(), request.portraitDeadUrl(),
                request.background(),
                request.numbers());
        return ApiResponse.ok(characterService.viewOf(character));
    }

    /**
     * 我的 NPC：卡主=我 且 `kind=NPC`。
     *
     * 玩家 → **40300**（2026-10-11 收紧；玩家的卡走 `/api/characters`，不在这条线上）。
     */
    @GetMapping("/npc-characters")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<CharacterDtos.NpcCharacterView>> mine() {
        return ApiResponse.ok(characterService.listMine(CurrentUser.id()).stream()
                .map(characterService::viewOf)
                .toList());
    }

    /**
     * 我名下**已启用**的固定物建筑卡池（D164 / 契约 §134）。
     *
     * <p>店家在战役里「任意引入」这类卡，来源就是这个卡池：下拉只列已启用的，
     * 草稿态根本选不进战役（拉卡 R4 要求「已启用」）。
     */
    @GetMapping("/npc-characters/fixed-buildings")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<CharacterDtos.NpcCharacterView>> fixedBuildingPool() {
        return ApiResponse.ok(characterService.listMine(CurrentUser.id(), CharacterKinds.FIXED_BUILDING).stream()
                .filter(card -> CharacterStatuses.CHARACTER_ACTIVE.equals(card.getStatus()))
                .map(characterService::viewOf)
                .toList());
    }

    /** 详情。玩家 → 40300；店家不是我的卡 → **40406**（不可见即 404，不泄露存在性）。 */
    @GetMapping("/npc-characters/{characterId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CharacterDtos.NpcCharacterView> get(@PathVariable String characterId) {
        return ApiResponse.ok(characterService.viewOf(
                characterService.requireVisibleTo(characterId, CurrentUser.id())));
    }

    /**
     * 改卡（批次 95，契约 §88.1）：身份类 6 项 + 可选数值 7 项（等级 / 职业等级 / 五项属性）。
     *
     * <p>7 项数值与身份类字段一样是「只改非空项」；数值的校验顺序 / 额度 / 派生重算全在
     * {@link CharacterService#update(String, String, String, String, String, String, String, String,
     * CharacterDtos.CharacterNumericPatch)} 一处（控制器不判规则）。玩家卡端点仍不收数值。
     */
    @PutMapping("/npc-characters/{characterId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CharacterDtos.NpcCharacterView> update(
            @PathVariable String characterId,
            @Valid @RequestBody CharacterDtos.UpdateNpcCharacterRequest request) {
        return ApiResponse.ok(characterService.viewOf(characterService.update(
                characterId, CurrentUser.id(),
                request.characterName(), request.gender(), request.raceId(),
                request.professionId(),
                request.portraitUrl(), request.portraitLowUrl(), request.portraitDeadUrl(),
                request.background(),
                request.numericPatch())));
    }

    @PostMapping("/npc-characters/{characterId}/enable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CharacterDtos.NpcCharacterView> enable(@PathVariable String characterId) {
        return ApiResponse.ok(characterService.viewOf(characterService.setStatus(
                characterId, CurrentUser.id(), CharacterStatuses.CHARACTER_ACTIVE)));
    }

    @PostMapping("/npc-characters/{characterId}/disable")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CharacterDtos.NpcCharacterView> disable(@PathVariable String characterId) {
        return ApiResponse.ok(characterService.viewOf(characterService.setStatus(
                characterId, CurrentUser.id(), CharacterStatuses.CHARACTER_DISABLED)));
    }

    /** 转让（Q-45）：接收方必须是店家账号。 */
    @PostMapping("/npc-characters/{characterId}/transfer")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CharacterDtos.NpcCharacterView> transfer(
            @PathVariable String characterId,
            @Valid @RequestBody CharacterDtos.TransferNpcCharacterRequest request) {
        return ApiResponse.ok(characterService.viewOf(characterService.transfer(
                characterId, CurrentUser.id(), request.toUserId())));
    }
}

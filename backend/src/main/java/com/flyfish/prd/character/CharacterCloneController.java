package com.flyfish.prd.character;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * NPC 复制接口（批次 36 / D61，契约 §43.3，6 个端点）。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/copyable-npc-characters` | 店家 / 管理员（被有效授权给我复制的） |
 * | POST | `/api/npc-characters/{characterId}/shares` | 卡主 |
 * | GET | `/api/npc-characters/{characterId}/shares` | 卡主 |
 * | POST | `/api/npc-characters/{characterId}/shares/{shareId}/revoke` | 卡主 |
 * | POST | `/api/npc-characters/{characterId}/shares/{shareId}/abandon` | 被授权者 |
 * | POST | `/api/npc-characters/{characterId}/copy` | 卡主本人，或持有效授权者 |
 *
 * **整组端点挂 {@code @PreAuthorize(Roles.SHOP_OR_ADMIN)}**：玩家 → `40300`；
 * 「不是卡主」的写操作 → `40302`；NPC 对调用方不可见 → `40406`（§43.3 权限口径）。
 * 复制品返回 {@link CharacterDtos.NpcCharacterView}——与既有 NPC 详情同一形状，前端可直接打开。
 */
@RestController
@RequestMapping("/api")
public class CharacterCloneController {

    private final CharacterCloneService cloneService;
    /** 视图装配统一走 {@link CharacterService#viewOf}：批次 38 的派生字段要读职业曲线表。 */
    private final CharacterService characterService;

    public CharacterCloneController(CharacterCloneService cloneService, CharacterService characterService) {
        this.cloneService = cloneService;
        this.characterService = characterService;
    }

    /** 「可复制的 NPC」：别人授权给我、且授权 `ACTIVE` 的列表。 */
    @GetMapping("/copyable-npc-characters")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<CharacterCloneDtos.CopyableNpcView>> copyable() {
        return ApiResponse.ok(cloneService.listCopyable(CurrentUser.id()));
    }

    /** 授权给同组店家（一次性；重复授权复用同一行并置回 `ACTIVE`、清 `used_at`）。 */
    @PostMapping("/npc-characters/{characterId}/shares")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CharacterCloneDtos.CharacterShareView> share(
            @PathVariable String characterId,
            @Valid @RequestBody CharacterCloneDtos.ShareRequest request) {
        return ApiResponse.ok(CharacterCloneDtos.CharacterShareView.of(
                cloneService.share(characterId, CurrentUser.id(), request.toUserId())));
    }

    /** 该 NPC 的授权列表（含已使用 / 已撤回），仅卡主能看。 */
    @GetMapping("/npc-characters/{characterId}/shares")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<CharacterCloneDtos.CharacterShareView>> shares(
            @PathVariable String characterId) {
        return ApiResponse.ok(cloneService.listShares(characterId, CurrentUser.id()).stream()
                .map(CharacterCloneDtos.CharacterShareView::of)
                .toList());
    }

    /** 撤回（`ACTIVE` / `USED` → `REVOKED`，幂等）；不影响已复制出来的副本。 */
    @PostMapping("/npc-characters/{characterId}/shares/{shareId}/revoke")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CharacterCloneDtos.CharacterShareView> revoke(
            @PathVariable String characterId,
            @PathVariable String shareId) {
        return ApiResponse.ok(CharacterCloneDtos.CharacterShareView.of(
                cloneService.revoke(characterId, shareId, CurrentUser.id())));
    }

    /** 被授权者放弃（→ `REVOKED`，幂等）；不影响已复制出来的副本。 */
    @PostMapping("/npc-characters/{characterId}/shares/{shareId}/abandon")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CharacterCloneDtos.CharacterShareView> abandon(
            @PathVariable String characterId,
            @PathVariable String shareId) {
        return ApiResponse.ok(CharacterCloneDtos.CharacterShareView.of(
                cloneService.abandon(characterId, shareId, CurrentUser.id())));
    }

    /**
     * 复制成自己的新 NPC 卡：卡主自复制不占授权；被授权者复制成功后该授权置 `USED`。
     * 返回新卡视图（与 NPC 详情同形）。
     */
    @PostMapping("/npc-characters/{characterId}/copy")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CharacterDtos.NpcCharacterView> copy(@PathVariable String characterId) {
        return ApiResponse.ok(characterService.viewOf(
                cloneService.copy(characterId, CurrentUser.id())));
    }
}

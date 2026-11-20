package com.flyfish.prd.campaign;

import com.flyfish.prd.characterability.CharacterAbilityDtos;
import com.flyfish.prd.characterability.SkillCastService;
import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.item.ItemDtos;
import com.flyfish.prd.item.ItemUseService;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 战役内「使用物品 / 施放技能」接口（D56，契约 §41.3 第 3、4 行，2 个端点）。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | POST | `/api/campaigns/{campaignId}/characters/{casterCampaignCharacterId}/skills/{characterSkillId}/cast` | 卡主 / 该战役店家（管理员同口径，见 §41.3） |
 * | POST | `/api/campaigns/{campaignId}/characters/{casterCampaignCharacterId}/items/{characterItemId}/use` | 同上 |
 *
 * **不挂 `@PreAuthorize`**：这两个端点对**玩家卡主**开放（玩家给自己在战役里的卡施放 / 使用），
 * 挂 `SHOP_OR_ADMIN` 会把卡主这条路堵死。判定在服务层
 * （{@link com.flyfish.prd.character.CharacterUseAccess#requireCampaignUse}）：
 * 战役不存在 / **不是未结束战役**（`PREPARING` / `ONGOING`）/ 不可见 → `40411`；
 * 施放者或目标不是本战役在用角色卡 → `40414`；
 * 既非施放者卡主也非该战役店家 → `40302`；缺 body / 非法 `characterSkillId` → `40000`。
 *
 * 请求体两个端点都是 `{targetCampaignCharacterId}`（必填）。路径按 §41.3 字面量写，
 * 与 {@link CampaignCharacterController} 的 `/{campaignCharacterId}/restore-combat` 等不冲突
 * （下一段 `skills` / `items` 是字面量）。
 */
@RestController
@RequestMapping("/api/campaigns/{campaignId}/characters/{casterCampaignCharacterId}")
public class CampaignUseController {

    private final SkillCastService skillCastService;
    private final ItemUseService itemUseService;

    public CampaignUseController(SkillCastService skillCastService, ItemUseService itemUseService) {
        this.skillCastService = skillCastService;
        this.itemUseService = itemUseService;
    }

    /**
     * 战役内施放技能（给**目标**角色卡生成角色状态；点数从**施放者**卡扣）。
     * 返回 `SkillCastView`（`characterId` = 施放者，`states[].characterId` = 目标）。
     */
    @PostMapping("/skills/{characterSkillId}/cast")
    public ApiResponse<CharacterAbilityDtos.SkillCastView> cast(
            @PathVariable String campaignId,
            @PathVariable String casterCampaignCharacterId,
            @PathVariable String characterSkillId,
            @RequestBody(required = false) CampaignUseDtos.CampaignUseRequest request) {
        return ApiResponse.ok(skillCastService.castInCampaign(
                campaignId, casterCampaignCharacterId, characterSkillId,
                request == null ? null : request.targetCampaignCharacterId(),
                request == null ? null : request.costItems(), CurrentUser.id()));
    }

    /**
     * 战役内使用消耗品（对**目标**治疗；物品从**施放者**卡扣；生命 > 0 恢复该战役可战斗）。
     * 返回 `ItemUseView`（`characterId` = 目标，物品字段来自施放者行）。
     */
    @PostMapping("/items/{characterItemId}/use")
    public ApiResponse<ItemDtos.ItemUseView> use(
            @PathVariable String campaignId,
            @PathVariable String casterCampaignCharacterId,
            @PathVariable String characterItemId,
            @RequestBody(required = false) CampaignUseDtos.CampaignUseRequest request) {
        return ApiResponse.ok(itemUseService.useInCampaign(
                campaignId, casterCampaignCharacterId, characterItemId,
                request == null ? null : request.targetCampaignCharacterId(), CurrentUser.id()));
    }
}

package com.flyfish.prd.character;

import com.flyfish.prd.campaign.CampaignStatuses;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 「谁能对这张角色卡执行一次使用动作」的唯一判定（批次 32 / D53，契约 §39.3）。
 *
 * 战斗外两个新端点——`POST /api/characters/{characterId}/items/{characterItemId}/use` 与
 * `POST /api/characters/{characterId}/skills/{characterSkillId}/cast`——的权限口径相同：
 *
 * > 卡主（NPC 卡主 = 店家），或该角色**进行中战役**的店家 / 管理员；其它人 → `40302`；
 * > 角色不可见 → `40406`。
 *
 * 三条解释性口径（本批 Lead 已确认 / 与批次 31 既有判定一致）：
 *
 * 1. **「进行中战役」= 未结束战役**（`CAMPAIGN_STATUS ∈ {PREPARING, ONGOING}`，
 *    即 {@link CampaignStatuses#OPEN}）。理由：战役建出来默认是 `PREPARING`，开一次会话才转
 *    `ONGOING`；而建战斗并不要求 `ONGOING`，只认 `ONGOING` 会把实际已存在 `UNFIGHTABLE` 的
 *    战役行漏掉（§39.4 第 5 条要恢复的就是这些行）。
 * 2. **管理员不特殊**：与批次 31 的战役写端点同一条（「管理员非归属方对战役写端点仍 `40302`」）——
 *    只有当他本身是那个战役的 `shop_id` 时才放行。
 * 3. `40406` 只用于「卡不存在 / 类别不是已知两种」；卡存在但调用方无权 → `40302`
 *    （契约 §39.3 原文「其它人 → `40302`」，与角色卡写入口的既有判法一致）。
 *
 * 本类**只读**、不写任何东西；把判定收在一处，是免得物品与技能两个新端点各写一份会漂移的权限。
 */
@Service
public class CharacterUseAccess {

    private final JdbcTemplate jdbc;

    public CharacterUseAccess(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 判定通过后交出的角色卡读数（调用方还要用生命 / 点数，省得再查一次库）。 */
    public record UsableCard(
            String characterId,
            String ownerId,
            String characterKind,
            Integer healthPoint,
            Integer maxHealthPoint,
            Integer professionPoint,
            Integer mindPoint) {
    }

    /**
     * 判定调用方是否有权对这个角色卡执行「使用物品 / 施放技能」。
     *
     * @param action 只用于错误提示语（「使用物品」/「施放技能」）
     * @throws BizException 卡不存在 / 类别未知 → `40406`；无权 → `40302`
     */
    public UsableCard requireUsable(String characterId, String userId, String action) {
        UsableCard card = findCard(characterId);
        if (card == null) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);   // 40406
        }
        if (card.ownerId() != null && card.ownerId().equals(userId)) {
            return card;                                             // 卡主
        }
        if (isShopOrAdmin(userId) && isShopOfOpenCampaignOfCharacter(characterId, userId)) {
            return card;                                             // 该角色进行中战役的店家
        }
        throw new BizException(ErrorCode.NOT_OWNER,
                "只能" + action + "自己的角色卡，或该角色进行中战役的店家");   // 40302
    }

    /**
     * 读卡。**类别必须是已知两种之一**（NPC / PLAYER）——与
     * {@code CharacterService.requireVisibleToAnyKind} 同一张白名单；
     * 其它值（含 null）按「不可见」处理成 `40406`。
     */
    private UsableCard findCard(String characterId) {
        if (characterId == null || characterId.isBlank()) {
            return null;
        }
        UsableCard card = jdbc.query(
                "select character_id, user_id, character_kind, health_point, max_health_point,"
                        + " profession_point, mind_point from public.t_character where character_id = ?",
                rs -> rs.next() ? new UsableCard(
                        rs.getString("character_id"), rs.getString("user_id"),
                        rs.getString("character_kind"),
                        rs.getObject("health_point", Integer.class),
                        rs.getObject("max_health_point", Integer.class),
                        rs.getObject("profession_point", Integer.class),
                        rs.getObject("mind_point", Integer.class)) : null,
                characterId);
        if (card == null || (!CharacterKinds.NPC.equals(card.characterKind())
                && !CharacterKinds.PLAYER.equals(card.characterKind()))) {
            return null;
        }
        return card;
    }

    /** 这个角色在调用方名下是否有**未结束战役**的战役角色卡行（§39.3 的「进行中战役」）。 */
    private boolean isShopOfOpenCampaignOfCharacter(String characterId, String shopId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_character cc"
                        + " join public.t_campaign c on c.campaign_id = cc.campaign_id"
                        + " where cc.character_id = ? and c.shop_id = ? and c.status in (?, ?)",
                Integer.class, characterId, shopId,
                CampaignStatuses.OPEN.get(0), CampaignStatuses.OPEN.get(1));
        return count != null && count > 0;
    }

    private boolean isShopOrAdmin(String userId) {
        List<String> types = jdbc.queryForList(
                "select user_type from public.t_user where user_id = ?", String.class, userId);
        return types.stream().anyMatch(type -> Roles.SHOP.equals(type) || Roles.ADMIN.equals(type));
    }
}

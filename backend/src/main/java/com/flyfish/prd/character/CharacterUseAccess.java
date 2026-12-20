package com.flyfish.prd.character;

import com.flyfish.prd.campaign.CampaignCharacterStatuses;
import com.flyfish.prd.campaign.CampaignStatuses;
import com.flyfish.prd.campaign.MemberStatuses;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 「谁能对这张角色卡执行一次使用动作」的唯一判定（D53，契约 §39.3）。
 *
 * 战斗外两个新端点——`POST /api/characters/{characterId}/items/{characterItemId}/use` 与
 * `POST /api/characters/{characterId}/skills/{characterSkillId}/cast`——的权限口径相同：
 *
 * > 卡主（NPC 卡主 = 店家），或该角色**进行中战役**的店家 / 管理员；其它人 → `40302`；
 * > 角色不可见 → `40406`。
 *
 * 三条解释性口径（本批 Lead 已确认 / 与契约 §38 既有判定一致）：
 *
 * 1. **「进行中战役」= 未结束战役**（`CAMPAIGN_STATUS ∈ {PREPARING,ONGOING}`，
 *    即 {@link CampaignStatuses#OPEN}）。理由：战役建出来默认是 `PREPARING`，开一次会话才转
 *    `ONGOING`；而建战斗并不要求 `ONGOING`，只认 `ONGOING` 会把实际已存在 `UNFIGHTABLE` 的
 *    战役行漏掉（§39.4 第 5 条要恢复的就是这些行）。
 * 2. **管理员不特殊**：与契约 §38 的战役写端点同一条（「管理员非归属方对战役写端点仍 `40302`」）——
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
        if (isCampaignShopOf(characterId, userId)) {
            return card;                                             // 该角色进行中战役的店家 / 管理员
        }
        throw new BizException(ErrorCode.NOT_OWNER,
                "只能" + action + "自己的角色卡，或该角色进行中战役的店家");   // 40302
    }

    /**
     * 调用方是不是「这张卡所在**未结束战役**」的店家 / 管理员（只读查看的放行轴，2026-11-25）。
     *
     * <p>与 {@link #requireUsable} 的战役分支同一条判据——抽出来给只读入口复用，
     * 免得「使用」与「只读查看」两处各写一份 SQL。管理员不特殊：本身是该战役 `shop_id` 才放行。
     *
     * <p>用途：战役桌面新增「查看角色」后，店家切到自己战役里的**玩家卡**时，背包 / 装备 /
     * 天赋 / 技能要能读（写仍只认卡主）。
     */
    public boolean isCampaignShopOf(String characterId, String userId) {
        return isShopOrAdmin(userId) && isShopOfOpenCampaignOfCharacter(characterId, userId);
    }

    // ==================== 战役内 use / cast 的上下文（§41.3） ====================

    /** 战役内两个端点通过判定后交出的上下文（施放者 / 目标的**角色卡**，不是战役角色卡行）。 */
    public record CampaignUseContext(
            String campaignId,
            String shopId,
            String casterCharacterId,
            String targetCharacterId) {
    }

    /**
     * 战役内「使用物品 / 施放技能」的归属与权限判定（契约 §41.3 的权限细则，2026-10-22 澄清稿）。
     *
     * 判定顺序（**顺序本身是判据**）：
     *
     * 1. `targetCampaignCharacterId` 缺 → `40000`（body 必填）；
     * 2. 战役不存在，或**不是未结束战役**（`CAMPAIGN_STATUS ∈ {PREPARING, ONGOING}`）→ `40411`
     *    （已结束 / 已取消与「不可见」同一口径，不新增错误码；2026-10-22 Lead 裁定）；
     * 3. 施放者 / 目标都必须是**本战役的在用（`ACTIVE`）角色卡** → 否则 `40414`
     *    （跨战役、已停用、不存在都走这一条）；
     * 4. 调用者是施放者卡的**卡主**，或**该战役店家**（管理员与契约 §39 的战役写端点同口径：
     *    本身是该战役 `shop_id` 才放行）→ 放行；
     * 5. 其它店家 → `40302`（§41.6 冒烟第 64 条负控 ①）；在团玩家但非卡主 → `40302`；
     * 6. 其余（非在团、非归属，含非归属管理员）→ `40411`（战役对他不可见，不承认它存在）。
     *
     * 目标卡的**卡主是谁不设限**（用户口径：可给本战役任意角色卡使用，业务规则 §17 第 3 条）。
     */
    public CampaignUseContext requireCampaignUse(String campaignId,
                                                 String casterCampaignCharacterId,
                                                 String targetCampaignCharacterId,
                                                 String userId,
                                                 String action) {
        if (targetCampaignCharacterId == null || targetCampaignCharacterId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "targetCampaignCharacterId 必填");   // 40000
        }
        CampaignRef campaign = findCampaign(campaignId);
        if (campaign == null) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);                               // 40411
        }
        // 战役必须未结束（PREPARING / ONGOING）：已结束 / 已取消按「不可见」→ 40411（不新增错误码）
        if (!CampaignStatuses.OPEN.contains(campaign.status())) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);                               // 40411
        }
        CampaignCharacterRef caster = requireActiveCampaignCharacter(campaignId,
                casterCampaignCharacterId);                                                     // 40414
        CampaignCharacterRef target = requireActiveCampaignCharacter(campaignId,
                targetCampaignCharacterId);                                                     // 40414
        String owner = cardOwner(caster.characterId());                                         // 卡主
        if (owner == null) {
            throw new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND,
                    "施放者的角色卡已经不存在了");                                              // 40414
        }
        // 决策协议 v2.0：AI 系统是受控的内部操作者，不伪装成店家；保留战役 / 角色 / 目标全部业务校验，仅跳过人类归属判断。
        if (com.flyfish.prd.operationlog.OperationLogActions.SYSTEM_OPERATOR.equals(userId)) {
            return new CampaignUseContext(campaignId, campaign.shopId(),
                    caster.characterId(), target.characterId());
        }
        if (owner.equals(userId) || campaign.shopId().equals(userId)) {
            return new CampaignUseContext(campaignId, campaign.shopId(),
                    caster.characterId(), target.characterId());
        }
        // 有店铺角色、但不是这个战役的店家 → 40302（§41.6 冒烟第 64 条①的类型）
        if (Roles.SHOP.equals(userType(userId))) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能" + action + "自己名下的角色卡，或本战役店家");
        }
        // 在团玩家（看得见本战役）但既非卡主也非店家 → 40302；可见但无权
        if (isActiveMember(campaignId, userId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能" + action + "自己名下的角色卡，或本战役店家");
        }
        // 其余（含非归属管理员）→ 40411：战役对他来说不可见
        throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);
    }

    /** 战役最小读数（`shop_id` 是归属轴、`status` 判「未结束」）。 */
    private record CampaignRef(String campaignId, String shopId, String status) {
    }

    /** 战役角色卡行（只取判定所需三列）。 */
    private record CampaignCharacterRef(String campaignCharacterId, String campaignId,
                                        String characterId, String status) {
    }

    private CampaignRef findCampaign(String campaignId) {
        if (campaignId == null || campaignId.isBlank()) {
            return null;
        }
        return jdbc.query(
                "select campaign_id, shop_id, status from public.t_campaign where campaign_id = ?",
                rs -> rs.next() ? new CampaignRef(
                        rs.getString("campaign_id"), rs.getString("shop_id"),
                        rs.getString("status")) : null,
                campaignId);
    }

    /**
     * 取一条**本战役**的战役角色卡行并断言它是「在用」：不存在 / 属于别的战役 / 已停用 /
     * 角色卡字段缺失 → 一律 `40414`（§41.3 原文：施放者与目标都必须是该战役 ACTIVE 角色卡）。
     */
    private CampaignCharacterRef requireActiveCampaignCharacter(String campaignId,
                                                                String campaignCharacterId) {
        if (campaignCharacterId == null || campaignCharacterId.isBlank()) {
            throw new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);   // 40414
        }
        CampaignCharacterRef row = jdbc.query(
                "select campaign_character_id, campaign_id, character_id, status"
                        + " from public.t_campaign_character where campaign_character_id = ?",
                rs -> rs.next() ? new CampaignCharacterRef(
                        rs.getString("campaign_character_id"), rs.getString("campaign_id"),
                        rs.getString("character_id"), rs.getString("status")) : null,
                campaignCharacterId);
        if (row == null || !campaignId.equals(row.campaignId())
                || !CampaignCharacterStatuses.ACTIVE.equals(row.status())
                || row.characterId() == null || row.characterId().isBlank()) {
            throw new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);   // 40414
        }
        return row;
    }

    /** 角色卡的卡主；角色卡缺失 → `null`（调用方按数据被改坏处理）。 */
    private String cardOwner(String characterId) {
        if (characterId == null || characterId.isBlank()) {
            return null;
        }
        List<String> owners = jdbc.queryForList(
                "select user_id from public.t_character where character_id = ?",
                String.class, characterId);
        return owners.isEmpty() ? null : owners.get(0);
    }

    /** 是否该战役的**在团**成员（`CAMPAIGN_MEMBER_STATUS = ACTIVE`）。 */
    private boolean isActiveMember(String campaignId, String userId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_member"
                        + " where campaign_id = ? and user_id = ? and status = ?",
                Integer.class, campaignId, userId, MemberStatuses.ACTIVE);
        return count != null && count > 0;
    }

    /** 账号类别（`PLAYER` / `SHOP` / `ADMIN`）；查不到 → `null`。 */
    private String userType(String userId) {
        List<String> types = jdbc.queryForList(
                "select user_type from public.t_user where user_id = ?", String.class, userId);
        return types.isEmpty() ? null : types.get(0);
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
                        + " where cc.character_id = ? and c.shop_id = ? and c.status in (?, ?, ?)",
                Integer.class, characterId, shopId,
                CampaignStatuses.OPEN.get(0), CampaignStatuses.OPEN.get(1), CampaignStatuses.OPEN.get(2));
        return count != null && count > 0;
    }

    private boolean isShopOrAdmin(String userId) {
        List<String> types = jdbc.queryForList(
                "select user_type from public.t_user where user_id = ?", String.class, userId);
        return types.stream().anyMatch(type -> Roles.SHOP.equals(type) || Roles.ADMIN.equals(type));
    }
}

package com.flyfish.prd.campaign;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 战役可见性的唯一判定（D150 收口）。
 *
 * <p><b>为什么要有这个类</b>：批次 146 新增的对话 / 角色事件两个读端点要求
 * 「与行动流水同款」的可见性（{@code 40302} / {@code 40411}），而那套判定原本是
 * {@code BattleService} 里的私有方法，别的包够不着。复制一份「{@code shop_id} 相等 + 在团成员」
 * 的两段判定，等于给自己留一个迟早与战斗端点漂移的岔口——所以把它抽到这里，
 * {@code BattleService} 与两个新服务共用<b>同一份</b>实现。
 * {@code BattleService} 的错误码、判定顺序与 message 一个字没变（它只是把原来那几行搬了过来）。
 *
 * <p>口径（逐条，改任何一条都要回契约对一遍）：
 * <ul>
 *   <li>战役店家本人 → 放行；</li>
 *   <li>{@code T_CAMPAIGN_MEMBER.status = ACTIVE} 的在团成员 → 放行
 *       （<b>已退团者 {@code LEFT} 不放行</b>：移出即「不再参与」，否则移出动作等于没做，§14.6 D5b）；</li>
 *   <li>别的店家 / 管理员 → {@code 40302}（{@code NOT_OWNER}）——他是店家，知道有这么一个战役，
 *       只是不是他的；</li>
 *   <li>其余人 → {@code 40411}（{@code CAMPAIGN_NOT_FOUND}）——不可见即 404，不承认它存在。</li>
 * </ul>
 *
 * <p>本类<b>只管「能不能看」</b>：终态 / 待审窗口 / 回合那些写入口的业务闸门不在这里。
 */
@Component
public class CampaignVisibilityGuard {

    /** 字典 {@code CAMPAIGN_MEMBER_STATUS} 的「在团」。 */
    private static final String MEMBER_ACTIVE = "ACTIVE";

    private final JdbcTemplate jdbc;

    public CampaignVisibilityGuard(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 只给 {@code campaignId} 的版本：自己把 {@code shop_id} 读出来。
     *
     * <p>对话 / 角色事件列表走这条（调用方手上没有战役行）；战役不存在 → {@code 40411}。
     */
    public void requireReadable(String campaignId, String viewerId, String deniedMessage) {
        String shopId = campaignId == null ? null : jdbc.query(
                "select shop_id from public.t_campaign where campaign_id = ?",
                rs -> rs.next() ? rs.getString("shop_id") : null,
                campaignId);
        requireReadable(campaignId, shopId, viewerId, deniedMessage);
    }

    /**
     * 调用方已经读过战役行的版本（{@code BattleService} 走这条，<b>不多查一次战役行</b>）。
     *
     * @param shopId 战役店家 id；{@code null} = 战役行不存在（→ {@code 40411}）
     */
    public void requireReadable(String campaignId, String shopId, String viewerId, String deniedMessage) {
        if (campaignId == null || shopId == null) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);            // 40411
        }
        if (shopId.equals(viewerId) || isActiveMember(campaignId, viewerId)) {
            return;
        }
        if (isShopOrAdmin(viewerId)) {
            throw new BizException(ErrorCode.NOT_OWNER, deniedMessage);      // 40302
        }
        throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);                // 40411
    }

    /** 是不是这个战役的<b>在团</b>成员——「能看什么」的统一判据。 */
    public boolean isActiveMember(String campaignId, String userId) {
        if (campaignId == null || userId == null) {
            return false;
        }
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_member"
                        + " where campaign_id = ? and user_id = ? and status = ?",
                Integer.class, campaignId, userId, MEMBER_ACTIVE);
        return count != null && count > 0;
    }

    /** 调用者是不是店家或管理员（管理员是特殊的店家，跨表决策 24）。 */
    public boolean isShopOrAdmin(String userId) {
        if (userId == null) {
            return false;
        }
        List<String> types = jdbc.queryForList(
                "select user_type from public.t_user where user_id = ?", String.class, userId);
        return types.stream().anyMatch(type -> Roles.SHOP.equals(type) || Roles.ADMIN.equals(type));
    }
}

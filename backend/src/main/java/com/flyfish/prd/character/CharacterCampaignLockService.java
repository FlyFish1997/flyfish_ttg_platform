package com.flyfish.prd.character;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * **战役中的角色卡：战役外不得调整**（2026-11-14，D122 第二部分 / 契约 §91.9）。
 *
 * <p>用户口径（逐字）：「玩家角色卡处于战役中时，不允许在战役外的管理界面进行物品、装备、技能、天赋、
 * 属性、立绘的调整。」（批次 105 追加：战役中「角色介绍」也不可编辑。）
 * 本类是这条口径的**唯一判定实现**，三个写入口都调它：
 * <ul>
 *   <li>卡级写端点的拦截器（{@code config.CharacterCampaignLockInterceptor}）：物品 / 装备 / 技能 /
 *       天赋的写；</li>
 *   <li>{@link CharacterService#updateOfKind}：改卡接口里的**立绘 / 角色介绍**变化（批次 105 起角色介绍同锁）；</li>
 *   <li>{@link com.flyfish.prd.warehouse.WarehouseTransferService#toCharacter}：仓库「取货到卡」。</li>
 * </ul>
 *
 * <h2>锁住的条件（四条同时成立）</h2>
 * <ol>
 *   <li>调用者不是店家 / 管理员（{@link CurrentUser#isShop()} 为 {@code false}）——店家 / 管理员维护
 *       NPC 卡与战役内代管，不受限；</li>
 *   <li>这张卡在**未结束战役**（`PREPARING` / `ONGOING`）里有一行 `T_CAMPAIGN_CHARACTER.status = 'ACTIVE'`；</li>
 *   <li>本次调用**没有**带匹配的战役上下文（查询参数 `campaignId`）：不带 = 战役外的管理界面；</li>
 *   <li>带了的 `campaignId` 不是这张卡 ACTIVE 的那个未结束战役（伪造 / 过期的上下文不算数）。</li>
 * </ol>
 *
 * <h2>为什么上下文是查询参数</h2>
 *
 * 卡级写端点有 10 来个（物品 4 + 技能 5 + 天赋 3），逐个加请求字段会改控制器签名、DTO 与契约。
 * 查询参数不改变请求体形状，Spring 对未声明的查询参数一律忽略；拦截器只看「路径 + 方法 + 这个参数」，
 * 一处生效。
 */
@Component
public class CharacterCampaignLockService {

    /** 该卡是否在**未结束战役**里有 `ACTIVE` 行（任意战役）。 */
    private static final String COUNT_ACTIVE_IN_OPEN_CAMPAIGN =
            "select count(*) from public.t_campaign_character cc"
                    + " join public.t_campaign c on c.campaign_id = cc.campaign_id"
                    + " where cc.character_id = ? and cc.status = 'ACTIVE'"
                    + " and c.status in ('PREPARING', 'ONGOING')";

    /** 同上，但限定某一个战役（战役上下文是否真的成立）。 */
    private static final String COUNT_ACTIVE_IN_CAMPAIGN =
            COUNT_ACTIVE_IN_OPEN_CAMPAIGN + " and cc.campaign_id = ?";

    private final JdbcTemplate jdbc;

    public CharacterCampaignLockService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 这张卡是否**锁定**（在未结束战役里 ACTIVE）。
     *
     * <p>不看调用者、不看上下文——视图字段 `campaignLocked` 用它；真正的放行判定用
     * {@link #assertAdjustable(String, String)}。
     */
    public boolean isLocked(String characterId) {
        if (characterId == null || characterId.isBlank()) {
            return false;
        }
        Integer count = jdbc.queryForObject(COUNT_ACTIVE_IN_OPEN_CAMPAIGN, Integer.class, characterId);
        return count != null && count > 0;
    }

    /** 这张卡是否在**指定的**战役里 ACTIVE（战役上下文校验）。 */
    public boolean isActiveIn(String characterId, String campaignId) {
        if (characterId == null || characterId.isBlank() || campaignId == null || campaignId.isBlank()) {
            return false;
        }
        Integer count = jdbc.queryForObject(COUNT_ACTIVE_IN_CAMPAIGN, Integer.class, characterId, campaignId);
        return count != null && count > 0;
    }

    /**
     * 这张卡所在的**某一个**未结束战役（按战役创建时间取最早的一行）；不在任何未结束战役里返回 `null`。
     *
     * <p>给**内部装配路径**用（演示 / 验收种子数据）：那条路径不是用户操作，没有登录上下文，
     * 但它往卡上加物品时确实处在「战役内」。查出真实战役 id 再交给
     * {@link #assertAdjustable(String, String)}，仍然走同一条规则，不开旁路。
     */
    public String activeCampaignIdOf(String characterId) {
        if (characterId == null || characterId.isBlank()) {
            return null;
        }
        List<String> rows = jdbc.queryForList(
                "select cc.campaign_id from public.t_campaign_character cc"
                        + " join public.t_campaign c on c.campaign_id = cc.campaign_id"
                        + " where cc.character_id = ? and cc.status = 'ACTIVE'"
                        + " and c.status in ('PREPARING', 'ONGOING')"
                        + " order by c.created_at asc, cc.campaign_id asc",
                String.class, characterId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 战役外调整的闸门：不满足时抛 {@link ErrorCode#CHARACTER_IN_CAMPAIGN_LOCKED}（`40960`）。
     *
     * <p>判序（顺序本身有意义）：
     * <ol>
     *   <li>不在任何未结束战役里 → 放行（最常见路径，不碰安全上下文——种子数据装配时没有登录态）；</li>
     *   <li>战役上下文与「这张卡确实在那个战役里 ACTIVE」一致 → 放行（战役内入口）；</li>
     *   <li>店家 / 管理员 → 放行（维护 NPC 卡与战役内代管）；</li>
     *   <li>其余 → `40960`。</li>
     * </ol>
     *
     * @param characterId   被写的角色卡
     * @param campaignId    本次调用的战役上下文（查询参数 `campaignId`；战役外的管理界面传 `null`）
     */
    public void assertAdjustable(String characterId, String campaignId) {
        if (!isLocked(characterId)) {
            return;
        }
        if (isActiveIn(characterId, campaignId)) {
            return;   // 战役内入口：上下文与「这张卡确实在这个战役里 ACTIVE」一致
        }
        if (CurrentUser.isShop()) {
            return;   // 店家 / 管理员不受限（维护 NPC 卡、战役内代管）
        }
        throw new BizException(ErrorCode.CHARACTER_IN_CAMPAIGN_LOCKED);
    }

    /**
     * **战役内也不放行**的闸门：只给「解除授予」用（批次 110 / 契约 §102 / 业务规则 §54）。
     *
     * <p>用户口径（2026-11-19）：「玩家角色卡在战役中时，不允许解除天赋、技能。」
     * 所以这里**不看 campaignId**：带不带战役上下文、带的是不是本战役，一律按 {@link #isLocked} 判；
     * 店家 / 管理员仍不受限（维护 NPC 卡）。与 {@link #assertAdjustable(String, String)} 的差别只有一条——
     * 后者把「战役内入口」当放行，本方法不认它。
     */
    public void assertAdjustableIgnoringCampaign(String characterId) {
        if (!isLocked(characterId)) {
            return;
        }
        if (CurrentUser.isShop()) {
            return;   // 店家 / 管理员不受限（维护 NPC 卡）
        }
        throw new BizException(ErrorCode.CHARACTER_IN_CAMPAIGN_LOCKED);
    }
}

package com.flyfish.prd.damage;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.campaignbuff.CampaignBuffService;
import com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 伤害结算管理器（契约 §110 / 业务规则 §62）。
 *
 * 职责只有一件事：**把一个已经算好的伤害值打到一张战役角色卡上**。
 * 它不重算命中、不重算属性、不读定义表——公式仍归各自的行动实现（技能 / 武器 / 将来的天赋、物品、增减益）。
 * 这样「扣血 + 归零 + 不可战斗 + 清增减益」只有一份实现，不会因为第四条伤害来源出现第四份拷贝。
 *
 * ## 按战役隔离
 *
 * 每次结算都要带 `campaignId`：管理器先核对这张战役角色卡确实属于该战役（否则 `40414`），
 * 再按该战役的镜像规则读写生命值（D95：NPC 写副本、玩家卡写实际卡），归零时也只清**该战役**
 * 的增减益。跨战役的同名卡不会被误伤——战役隔离由这一道归属判定兜住。
 *
 * ## 结算口径（与契约 §75.4 逐字一致）
 *
 * 1. 伤害值小于 0 时按 0 结算（伤害不反向加血）；
 * 2. 生命值先读后写，全程走 {@link CampaignSnapshotManager} 的唯一分流点；
 * 3. 结算后生命值 ≤ 0：置该战役角色卡 `combat_status = UNFIGHTABLE`，并同事务清空该角色
 *    在本战役的全部增减益（{@link CampaignBuffService#clearCharacterBuffs}）；
 * 4. 返回结算前后生命值，调用方据此写行动流水 / 审计。
 */
@Component
public class DamageManager {

    private static final Logger log = LoggerFactory.getLogger(DamageManager.class);

    private final CampaignSnapshotManager campaignSnapshotManager;
    private final CampaignBuffService campaignBuffService;
    private final JdbcTemplate jdbc;

    public DamageManager(CampaignSnapshotManager campaignSnapshotManager,
                         CampaignBuffService campaignBuffService,
                         JdbcTemplate jdbc) {
        this.campaignSnapshotManager = campaignSnapshotManager;
        this.campaignBuffService = campaignBuffService;
        this.jdbc = jdbc;
    }

    /**
     * 结算一次伤害（契约 §110.2）。
     *
     * @param campaignId                 战役 id（隔离锚点；必填）
     * @param targetCampaignCharacterId  被打的战役角色卡 id（必填）
     * @param damage                     已经算好的伤害值；小于 0 按 0
     * @param source                     伤害来源（记账 / 留痕）
     * @param now                        结算时刻（与调用方同一事务的同一时间基准）
     * @return 结算前后生命值与是否因此不可战斗
     */
    public DamageApplied apply(String campaignId, String targetCampaignCharacterId,
                               int damage, DamageSource source, LocalDateTime now) {
        if (campaignId == null || campaignId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "campaignId 必填");
        }
        if (targetCampaignCharacterId == null || targetCampaignCharacterId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "targetCampaignCharacterId 必填");
        }
        requireCardInCampaign(campaignId, targetCampaignCharacterId);
        int amount = Math.max(0, damage);
        int healthBefore = campaignSnapshotManager.healthOf(targetCampaignCharacterId);
        // （批次 121）生命值不可为负：伤害超过剩余生命时，结算值（回执行 / 行动行）夹到 0，
        // 与 writeHealth 的写入下限同一口径——不出现负数。
        int healthAfter = Math.max(0, healthBefore - amount);
        campaignSnapshotManager.writeHealth(targetCampaignCharacterId, healthAfter, now);
        boolean unfightable = false;
        if (healthAfter <= 0) {
            unfightable = true;
            // 「不可战斗」按战役记（决策 34）：只动本战役角色卡，不动 T_CHARACTER.status。
            jdbc.update("update public.t_campaign_character set combat_status = ?, updated_at = ?"
                            + " where campaign_character_id = ? and campaign_id = ?",
                    CombatStatuses.UNFIGHTABLE, now, targetCampaignCharacterId, campaignId);
            // 生命归 0 → 同事务清空该角色在本战役的全部增减益（契约 §75.4 第 1 条）。
            campaignBuffService.clearCharacterBuffs(campaignId, targetCampaignCharacterId);
        }
        if (log.isDebugEnabled()) {
            log.debug("伤害结算：campaign={} card={} source={} {} -> {}（伤害 {}）",
                    campaignId, targetCampaignCharacterId, source, healthBefore, healthAfter, amount);
        }
        return new DamageApplied(healthBefore, healthAfter, unfightable);
    }

    /**
     * 范围技能的单目标分摊值（契约 §109.3 / 业务规则 §61 R3）：`ceil(总伤害 / 目标数)`。
     *
     * 目标数为 0 时没有「分摊」可言——调用方不该走到这里（作用集合为空在更早一步就被拒）。
     * 总伤害 ≤ 0 时直接返回 0，避免负数被 ceil 放大。
     */
    public static int splitShare(int totalDamage, int targetCount) {
        if (targetCount <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "范围伤害至少需要一个作用目标");
        }
        int total = Math.max(0, totalDamage);
        return (total + targetCount - 1) / targetCount;
    }

    /** 战役隔离校验：这张战役角色卡必须属于该战役（否则 `40414`）。 */
    private void requireCardInCampaign(String campaignId, String targetCampaignCharacterId) {
        var rows = jdbc.queryForList(
                "select campaign_id from public.t_campaign_character where campaign_character_id = ?",
                String.class, targetCampaignCharacterId);
        if (rows.isEmpty() || !campaignId.equals(rows.get(0))) {
            throw new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
        }
    }

    /** 一次伤害结算的结果（契约 §110.2 回执）。 */
    public record DamageApplied(int healthBefore, int healthAfter, boolean unfightable) {
    }
}

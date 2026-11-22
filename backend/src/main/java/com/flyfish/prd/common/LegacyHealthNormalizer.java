package com.flyfish.prd.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * （批次 121 / 用户反馈第 2 条）**历史负生命数据一次性折到 0**。
 *
 * <p>本批起所有写生命值的路径都夹 `>= 0`（{@code CampaignSnapshotManager#writeHealth} /
 * {@code DamageManager}），但旧库里可能已有负值（负伤害/超杀历史行）。启动完成时做一次兜底修复：
 * <ul>
 *   <li>{@code T_CHARACTER.health_point < 0 → 0}（玩家实际卡）；</li>
 *   <li>{@code T_CAMPAIGN_CHARACTER_SNAPSHOT.health < 0 → 0}（NPC 战役副本）；</li>
 *   <li>{@code T_CAMPAIGN_ACTION.health_before / health_after < 0 → 0}（历史行动流水）。</li>
 * </ul>
 * 只修坏值、不动其它列；幂等，可重复执行。
 */
@Component
public class LegacyHealthNormalizer {

    private static final Logger log = LoggerFactory.getLogger(LegacyHealthNormalizer.class);

    private final JdbcTemplate jdbc;

    public LegacyHealthNormalizer(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 应用启动完成（所有 Bean 就绪、库结构已建）后执行；返回修复行数合计（测试可直接调）。 */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public int normalize() {
        int fixed = 0;
        fixed += jdbc.update("update public.t_character set health_point = 0 where health_point < 0");
        fixed += jdbc.update("update public.t_campaign_character_snapshot set health = 0 where health < 0");
        fixed += jdbc.update("update public.t_campaign_action set health_before = 0 where health_before < 0");
        fixed += jdbc.update("update public.t_campaign_action set health_after = 0 where health_after < 0");
        if (fixed > 0) {
            log.info("历史负生命值已折到 0：共 {} 处", fixed);
        }
        return fixed;
    }
}
package com.flyfish.prd.ai.decision;

import com.flyfish.prd.battle.BattleService;
import com.flyfish.prd.campaign.CampaignStatuses;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterRepository;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.persona.CharacterPersonaService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 回合驱动的 AI 托管编排器（PRD-09）。
 *
 * <p>只在回合事件（先手结算、当前行动者结束回合）或店家指定角色托管时触发，不再按秒轮询。
 * 同一战役同一时刻只允许一个 AI 循环（进程内单飞；多实例部署需要数据库条件更新或外部锁，当前单实例口径）。
 */
@Service
public class CampaignAiTurnOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(CampaignAiTurnOrchestrator.class);

    private final JdbcTemplate jdbc;
    private final BattleService battleService;
    private final CharacterRepository characterRepository;
    private final CharacterPersonaService characterPersonaService;
    private final AiDecisionLoopRunner loopRunner;
    private final Map<String, ActiveLoop> activeLoops = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread thread = new Thread(r, "ai-turn-orchestrator");
        thread.setDaemon(true);
        return thread;
    });

    private record ActiveLoop(String actorCampaignCharacterId, AiDecisionLoopToken token) {
    }

    public record StartDecision(boolean started, String reason) {
    }

    public CampaignAiTurnOrchestrator(JdbcTemplate jdbc, BattleService battleService,
                                      CharacterRepository characterRepository,
                                      CharacterPersonaService characterPersonaService,
                                      AiDecisionLoopRunner loopRunner) {
        this.jdbc = jdbc;
        this.battleService = battleService;
        this.characterRepository = characterRepository;
        this.characterPersonaService = characterPersonaService;
        this.loopRunner = loopRunner;
    }

    /** 尝试为当前行动者启动 AI 循环（由回合事件触发）。 */
    public StartDecision maybeStart(String campaignId) {
        if (activeLoops.containsKey(campaignId)) {
            return new StartDecision(false, "该战役已有 AI 决策循环正在运行");
        }
        String actor = battleService.currentActorCampaignCharacterId(campaignId);
        if (actor == null) {
            return new StartDecision(false, "当前没有可行动的角色");
        }
        return tryStart(campaignId, actor);
    }

    /** 尝试为指定战役角色启动 AI 循环；所有条件满足才提交后台循环。 */
    public StartDecision tryStart(String campaignId, String actorCampaignCharacterId) {
        if (actorCampaignCharacterId == null || actorCampaignCharacterId.isBlank()) {
            return new StartDecision(false, "缺少战役角色 ID");
        }
        String blocked = blockReason(campaignId, actorCampaignCharacterId);
        if (blocked != null) {
            return new StartDecision(false, blocked);
        }
        ActiveLoop loop = new ActiveLoop(actorCampaignCharacterId, new AiDecisionLoopToken());
        ActiveLoop existing = activeLoops.putIfAbsent(campaignId, loop);
        if (existing != null) {
            return new StartDecision(false, "该战役已有 AI 决策循环正在运行");
        }
        try {
            executor.submit(() -> {
                AiDecisionLoopRunner.LoopOutcome outcome = null;
                try {
                    outcome = loopRunner.run(campaignId, actorCampaignCharacterId, loop.token());
                } catch (RuntimeException e) {
                    log.warn("AI 决策循环异常终止（战役 {} / 角色 {}）：{}", campaignId,
                            actorCampaignCharacterId, e.getMessage(), e);
                } finally {
                    activeLoops.remove(campaignId, loop);
                    // 结束回合后下一位行动者可能是另一个托管 NPC；正常结束 / 离开条件时由这里接续，
                    // 降级或人工接管时 ai_hosted 已被清除，不会再启动同一角色。
                    if (outcome == null || outcome == AiDecisionLoopRunner.LoopOutcome.COMPLETED) {
                        maybeStart(campaignId);
                    }
                }
            });
            return new StartDecision(true, null);
        } catch (RuntimeException e) {
            activeLoops.remove(campaignId, loop);
            return new StartDecision(false, "无法提交 AI 决策任务：" + e.getMessage());
        }
    }

    /** 发起前逐项条件检查；返回 null 表示可以启动，否则返回可读原因。 */
    public String blockReason(String campaignId, String actorCampaignCharacterId) {
        List<String> campaigns = jdbc.query("select status from public.t_campaign where campaign_id = ?",
                (rs, rowNum) -> rs.getString(1), campaignId);
        if (campaigns.isEmpty()) {
            return "战役不存在";
        }
        String status = campaigns.get(0);
        if (CampaignStatuses.blocksActions(status)) {
            return "战役已暂停，不能发起 AI 托管";
        }
        if (CampaignStatuses.isTerminal(status)) {
            return "战役已结束，不能发起 AI 托管";
        }
        String current = battleService.currentActorCampaignCharacterId(campaignId);
        if (current == null) {
            return "当前没有可行动的角色";
        }
        if (!current.equals(actorCampaignCharacterId)) {
            return "该角色不是当前行动者";
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select cc.status as cc_status, c.character_id, c.character_kind, c.user_id as owner_id"
                        + " from public.t_campaign_character cc"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " where cc.campaign_id = ? and cc.campaign_character_id = ?",
                campaignId, actorCampaignCharacterId);
        if (rows.isEmpty()) {
            return "战役角色不存在或不属于本战役";
        }
        Map<String, Object> row = rows.get(0);
        if (!"ACTIVE".equals(stringOf(row.get("cc_status")))) {
            return "角色不在用，不能指定 AI 托管";
        }
        String characterId = stringOf(row.get("character_id"));
        String kind = stringOf(row.get("character_kind"));
        if (!CharacterKinds.NPC.equals(kind)) {
            return CharacterKinds.FIXED_BUILDING.equals(kind) ? "固定物建筑不能指定 AI 托管" : "只有 NPC 可以指定 AI 托管";
        }
        Integer aiEnabled = jdbc.queryForObject(
                "select count(*) from public.t_ai_campaign_config where campaign_id = ? and ai_enabled = 1",
                Integer.class, campaignId);
        if (aiEnabled == null || aiEnabled == 0) {
            return "战役 AI 托管未开启";
        }
        Integer hosted = jdbc.queryForObject(
                "select count(*) from public.t_campaign_character where campaign_id = ? and campaign_character_id = ?"
                        + " and coalesce(ai_hosted, 0) = 1",
                Integer.class, campaignId, actorCampaignCharacterId);
        if (hosted == null || hosted == 0) {
            return "该角色未被指定 AI 托管";
        }
        CharacterEntity character = characterRepository.findById(characterId).orElse(null);
        if (character == null) {
            return "角色卡不存在";
        }
        try {
            characterPersonaService.requireDecisionPersona(character);
        } catch (BizException e) {
            return e.getMessage();
        }
        if (activeLoops.containsKey(campaignId)) {
            return "该战役已有 AI 决策循环正在运行";
        }
        return null;
    }

    /** 人类对战役执行了一次动作（事务提交后）：若命中托管角色，取消循环并清除该角色托管。 */
    public void onHumanAction(String campaignId, String actorCampaignCharacterId) {
        ActiveLoop active = activeLoops.get(campaignId);
        if (active != null && active.actorCampaignCharacterId().equals(actorCampaignCharacterId)) {
            active.token().cancel();
        }
        jdbc.update("update public.t_campaign_character set ai_hosted = 0, updated_at = ?"
                        + " where campaign_id = ? and campaign_character_id = ? and coalesce(ai_hosted, 0) = 1",
                LocalDateTime.now(), campaignId, actorCampaignCharacterId);
        maybeStart(campaignId);
    }

    /** 店家取消角色托管：只取消该角色的在途循环，不补清其它角色。 */
    public void cancelForHostingDisabled(String campaignId, String actorCampaignCharacterId) {
        ActiveLoop active = activeLoops.get(campaignId);
        if (active != null && active.actorCampaignCharacterId().equals(actorCampaignCharacterId)) {
            active.token().cancel();
        }
    }

    /** 战役 AI 总开关关闭：取消该战役当前循环。 */
    public void cancelForCampaignDisabled(String campaignId) {
        ActiveLoop active = activeLoops.get(campaignId);
        if (active != null) {
            active.token().cancel();
        }
    }

    /** 仅供测试观测：该战役是否正在运行 AI 循环。 */
    public boolean isRunning(String campaignId) {
        return activeLoops.containsKey(campaignId);
    }

    @PreDestroy
    public void shutdown() {
        activeLoops.values().forEach(loop -> loop.token().cancel());
        executor.shutdownNow();
    }

    private static String stringOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}

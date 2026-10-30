package com.flyfish.prd.ai;

import com.flyfish.prd.battle.BattleEntity;
import com.flyfish.prd.battle.BattleParticipantEntity;
import com.flyfish.prd.battle.BattleParticipantRepository;
import com.flyfish.prd.battle.BattleParticipantStatuses;
import com.flyfish.prd.battle.BattleRepository;
import com.flyfish.prd.battle.BattleStatuses;
import com.flyfish.prd.campaign.CampaignCharacterEntity;
import com.flyfish.prd.campaign.CampaignCharacterRepository;
import com.flyfish.prd.campaign.CampaignCharacterStatuses;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterRepository;
import com.flyfish.prd.operationlog.OperationLogActions;
import com.flyfish.prd.operationlog.OperationLogService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * **自动轮转的核心规则**（批次 45 / D71，契约 §51.2 / §51.3）。定时触发在
 * {@link AiAutoRotationScheduler}；本类只回答「这个战役这一 tick 该不该发起、以谁发起」，
 * 以及「AI 中心失败后怎么暂停」。
 *
 * # 扫描对象与闸门（§51.2）
 *
 * 1. 只处理 `ai_enabled = 1` **且** `auto_rotation_enabled = 1` 的战役（调度器已筛过一次，
 *    这里按 `campaignId` 重读配置再确认一次——两个 tick 之间主持人可能刚关掉）；
 * 2. 该战役存在 `PENDING_REVIEW`（或 `SUSPENDED`，沿用 §46.3「未完成」口径）→ **跳过**；
 * 3. 同一战役同一 tick **至多一条**：本方法最后只有一个发起点，天然满足。
 *
 * # 战斗内（§51.2 第 2 条，实现期解读 A′，Lead 2026-10-27 裁定）
 *
 * 战斗模型里**没有「当前行动者」指针**（`T_BATTLE` 只有 `round_no`，参战者只有
 * `initiative_order`，§38.9 ④ 也不强制按先手顺序行动）。本实现按业务规则 §18.1
 * 「一回合全场按先手顺序各行动一次」推导：
 *
 * - **当前行动者** = 按 `initiative_order` 升序（同值按 `created_at`、`participant_id` 兜底）
 *   的第一个**在战**参战者，且它在本回合**尚无行动痕迹**——本回合没有它的 `T_BATTLE_ACTION`
 *   行，也没有同一 `battle_id` + `round_no` 的 `T_AI_DECISION` 行；
 * - 它是**已绑定人格的 NPC** → 以 `battleId` / `roundNo = T_BATTLE.round_no` 发起（与端点 3
 *   同一条内部路径）；它是**玩家卡** → 本 tick 跳过（等玩家行动写行动记录后自然轮到下一个）；
 * - 先手未结算（全部 `initiative_order` 为空）→ 跳过（没有顺序就没有「当前」）。
 *
 * 把「本回合已发起过 AI 决策」也算作已行动，是为了避免 `SAY` / `NARRATE` / `END_TURN` 不写
 * `T_BATTLE_ACTION`（§46.9 ⑨）导致同一个 NPC 每 tick 重复发起。**本批不推进回合**：全员都有
 * 痕迹后本方法不再发起，等主持人手动 `nextRound`（§51.9 不做「剧情推进」语义）。
 *
 * # 非战斗叙事（§51.2 第 3 条）
 *
 * - 候选 = 该战役**在用**（`T_CAMPAIGN_CHARACTER.status = ACTIVE`）且 `kind = NPC` 且
 *   `persona_id` 非空的角色卡，按 `character_id` 升序；
 * - 起点 = 该战役**最近一条非战斗决策**（`battle_id is null`）的 `character_id` 的**下一位**；
 *   无历史 → 第一位；到尾部回绕；
 * - **节流** = 距那条决策的 `created_at` ≥ `auto_rotation_interval_seconds` 秒；
 * - 命中的 NPC 发起一次决策，**不指定 `actionType`**（回执由 AI 中心决定 `SAY` / `NARRATE`）。
 *
 * # 失败处理（契约 §51.3 / 口径 3）
 *
 * `50200` / `50201` / `50202` → 该次决策行（已落的那一行）保持 / 置 `FAILED`，该战役
 * `ai_enabled = 0`，写一行**系统操作者**的 `T_OPERATION_LOG`（`detail` 含 errorCode /
 * decisionId / characterId / reason）。**不重试、不自动恢复**；恢复只能由主持人重新
 * `PUT ai/config`（那条走既有写日志路径）。暂停**幂等**：托管已经关着就不再重复写日志。
 *
 * 本类只被调度器调用，没有对外接口（契约 §51.5「不新增端点」）。
 */
@Service
public class AiAutoRotationService {

    private static final Logger log = LoggerFactory.getLogger(AiAutoRotationService.class);

    /** 暂停日志里 `reason` 的长度上限：`T_OPERATION_LOG.detail` 只有 2000 字符，留足余量。 */
    private static final int REASON_MAX = 500;

    private final AiCampaignConfigRepository configRepository;
    private final AiDecisionRepository decisionRepository;
    private final CampaignCharacterRepository campaignCharacterRepository;
    private final CharacterRepository characterRepository;
    private final BattleRepository battleRepository;
    private final BattleParticipantRepository participantRepository;
    private final AiDecisionService aiDecisionService;
    private final OperationLogService operationLogService;
    /**
     * 只为一件事引 {@link JdbcTemplate}：查「本回合已有哪些参战者动过」（`T_CAMPAIGN_ACTION`
     * 的 `actor_campaign_character_id`）。`battle` 包的仓库本批不在写范围（批次 45 只动 `ai` /
     * `operationlog`），而在 ai 包里再写一份实体映射反而是第二个来源——这里只读、按
     * `battle_id + round_no` 取一列，与 {@code AiSnapshotBuilder} 用 JdbcTemplate 的理由相同。
     */
    private final JdbcTemplate jdbc;

    public AiAutoRotationService(AiCampaignConfigRepository configRepository,
                                 AiDecisionRepository decisionRepository,
                                 CampaignCharacterRepository campaignCharacterRepository,
                                 CharacterRepository characterRepository,
                                 BattleRepository battleRepository,
                                 BattleParticipantRepository participantRepository,
                                 AiDecisionService aiDecisionService,
                                 OperationLogService operationLogService,
                                 JdbcTemplate jdbc) {
        this.configRepository = configRepository;
        this.decisionRepository = decisionRepository;
        this.campaignCharacterRepository = campaignCharacterRepository;
        this.characterRepository = characterRepository;
        this.battleRepository = battleRepository;
        this.participantRepository = participantRepository;
        this.aiDecisionService = aiDecisionService;
        this.operationLogService = operationLogService;
        this.jdbc = jdbc;
    }

    /**
     * 处理**一个战役**的一轮（调度器对每个扫描对象调一次；单战役一个事务）。
     *
     * 事务边界为什么在这里：一次发起 = 「落 FAILED 占位行 → 调 AI 中心 → 置待审 / 失败暂停」，
     * 失败暂停要与那条 `FAILED` 行一起提交；而 `AiDecisionService#autoTrigger` 在内部吞掉
     * `BizException`，所以本方法正常情况下不会带着异常回滚（异常只可能是数据库 / 程序错误，
     * 此时整轮回滚、由调度器记日志并跳过这个战役，不影响其它战役）。
     */
    @Transactional
    public void rotate(String campaignId) {
        AiCampaignConfigEntity config = configRepository.findByCampaignId(campaignId).orElse(null);
        if (!isAutoRotationOn(config)) {
            return;
        }
        if (hasBlockingDecision(campaignId)) {
            return;
        }
        BattleEntity battle = ongoingBattle(campaignId);
        if (battle != null) {
            rotateInBattle(campaignId, battle);
            return;
        }
        rotateNarrative(campaignId, config);
    }

    // ============================================================ 战斗内

    /**
     * 战斗内一轮（§51.2 第 2 条；实现期解读 A′ 见类注释）。
     *
     * 找不到「当前行动者」（无在战参战者 / 先手未结算 / 全员本回合已行动）→ 静默返回。
     * 当前行动者不是「已绑定人格的 NPC」→ 也返回（玩家回合，调度器不该抢跑）。
     */
    private void rotateInBattle(String campaignId, BattleEntity battle) {
        int roundNo = battle.getRoundNo() == null ? 1 : battle.getRoundNo();
        List<BattleParticipantEntity> participants = new ArrayList<>(
                participantRepository.findByBattleIdOrderByCreatedAtAsc(battle.getBattleId()));
        if (participants.isEmpty()) {
            return;
        }
        participants.sort(Comparator
                .comparing((BattleParticipantEntity p) -> p.getInitiativeOrder() == null
                        ? Integer.MAX_VALUE : p.getInitiativeOrder())
                .thenComparing(p -> p.getCreatedAt() == null ? LocalDateTime.MAX : p.getCreatedAt())
                .thenComparing(BattleParticipantEntity::getParticipantId));
        // 先手未结算（全部为空）：没有顺序就没有「当前」，跳过（A′）。
        if (participants.stream().allMatch(p -> p.getInitiativeOrder() == null)) {
            return;
        }
        Set<String> actedParticipantIds = actedParticipantIds(battle.getBattleId(), roundNo);
        Set<String> decidedCharacterIds = decidedCharacterIds(battle.getBattleId(), roundNo);
        for (BattleParticipantEntity participant : participants) {
            if (participant.getInitiativeOrder() == null) {
                continue; // 先手尚未结算的参战者不参与「当前行动者」判定
            }
            if (!BattleParticipantStatuses.isActive(participant.getParticipantStatus())) {
                continue; // 已退出（或历史 null = 在战由 isActive 处理）
            }
            if (actedParticipantIds.contains(participant.getCampaignCharacterId())) {
                continue; // 本回合已经用战斗行动动过
            }
            CharacterEntity character = characterOf(participant.getCampaignCharacterId());
            if (character == null) {
                continue; // 战役角色卡 / 角色卡缺失（脏数据）→ 当下面一位，不阻断轮转
            }
            if (decidedCharacterIds.contains(character.getCharacterId())) {
                continue; // 本回合已经发起过 AI 决策（含 SAY / NARRATE / END_TURN 这类不写战斗行动的动作）
            }
            if (!isPersonaNpc(character)) {
                return; // 当前行动者是玩家卡：本 tick 不发起，等玩家行动
            }
            triggerOrPause(campaignId, character.getCharacterId(), battle.getBattleId(), roundNo);
            return;
        }
        // 全员都有痕迹：等主持人推进回合，本 tick 不发起（§51.9 不做回合推进）
    }

    /** 本回合已有战斗行动的参战者（`T_CAMPAIGN_ACTION.actor_campaign_character_id`）。 */
    private Set<String> actedParticipantIds(String battleId, int roundNo) {
        List<String> rows = jdbc.queryForList(
                "select distinct actor_campaign_character_id from public.t_campaign_action"
                        + " where battle_id = ? and round_no = ?",
                String.class, battleId, roundNo);
        return new LinkedHashSet<>(rows);
    }

    /** 本回合已发起过 AI 决策的 NPC 角色卡（`T_AI_DECISION.battle_id + round_no`）。 */
    private Set<String> decidedCharacterIds(String battleId, int roundNo) {
        Set<String> ids = new LinkedHashSet<>();
        for (AiDecisionEntity decision : decisionRepository.findByBattleIdAndRoundNo(battleId, roundNo)) {
            if (decision.getCharacterId() != null) {
                ids.add(decision.getCharacterId());
            }
        }
        return ids;
    }

    // ============================================================ 非战斗叙事

    /** 非战斗叙事一轮（§51.2 第 3 条）：候选 / 续位 / 节流，见类注释。 */
    private void rotateNarrative(String campaignId, AiCampaignConfigEntity config) {
        List<String> candidates = personaNpcCandidates(campaignId);
        if (candidates.isEmpty()) {
            return;
        }
        AiDecisionEntity last = decisionRepository
                .findFirstByCampaignIdAndBattleIdIsNullOrderByCreatedAtDesc(campaignId)
                .orElse(null);
        if (last != null && last.getCreatedAt() != null) {
            long elapsed = Duration.between(last.getCreatedAt(), LocalDateTime.now()).toSeconds();
            int interval = intervalSeconds(config);
            if (elapsed < interval) {
                return; // 节流：距最近一条非战斗决策还不足间隔秒数
            }
        }
        String characterId = nextCandidate(candidates, last == null ? null : last.getCharacterId());
        triggerOrPause(campaignId, characterId, null, null);
    }

    /** 候选：该战役在用、`kind = NPC`、`persona_id` 非空的角色卡，按 `character_id` 升序。 */
    private List<String> personaNpcCandidates(String campaignId) {
        List<String> characterIds = campaignCharacterRepository
                .findByCampaignIdAndStatus(campaignId, CampaignCharacterStatuses.ACTIVE)
                .stream()
                .map(CampaignCharacterEntity::getCharacterId)
                .filter(Objects::nonNull)
                .toList();
        if (characterIds.isEmpty()) {
            return List.of();
        }
        List<String> candidates = new ArrayList<>();
        for (CharacterEntity character : characterRepository.findAllById(characterIds)) {
            if (isPersonaNpc(character)) {
                candidates.add(character.getCharacterId());
            }
        }
        candidates.sort(Comparator.naturalOrder());
        return candidates;
    }

    /**
     * 「最近一条非战斗决策」的 `character_id` 的**下一位**（无历史 → 第一位；尾部回绕）。
     *
     * 用「按 `character_id` 升序的第一个大于它的候选」而不是「先找下标再 +1」：两者在
     * `character_id` 连续时等价，但前者在「上一次行动的 NPC 已解绑人格 / 已停用」时仍然给出
     * 确定答案（不会退化成从第一位的空转）。
     */
    private String nextCandidate(List<String> sortedCandidates, String lastCharacterId) {
        if (lastCharacterId == null) {
            return sortedCandidates.get(0);
        }
        for (String candidate : sortedCandidates) {
            if (candidate.compareTo(lastCharacterId) > 0) {
                return candidate;
            }
        }
        return sortedCandidates.get(0);
    }

    // ============================================================ 发起 + 失败暂停

    /**
     * 发起一次决策；命中 `50200` / `50201` / `50202` 时**暂停该战役托管**并写系统日志
     * （契约 §51.3）。其它失败（参数 / 状态类）只记 warn：那是数据问题，不该关掉托管。
     */
    private void triggerOrPause(String campaignId, String characterId, String battleId, Integer roundNo) {
        AiDecisionService.AutoAttempt attempt = aiDecisionService.autoTrigger(campaignId, characterId, battleId, roundNo);
        if (attempt.ok()) {
            return;
        }
        if (AiCodes.isAutoPauseCode(attempt.errorCode())) {
            pause(campaignId, attempt);
            return;
        }
        log.warn("自动轮转发起失败（战役 {} / 角色 {} / code {}）：{}",
                campaignId, characterId, attempt.errorCode(), attempt.message());
    }

    /**
     * 失败暂停（契约 §51.3）：`ai_enabled = 0` + 写一行系统操作日志。**幂等**——托管已经关着
     * 就不再写第二行（同一 tick 内不会重复调用，但跨 tick 的并发 / 手工改库不应产生重复日志）。
     */
    private void pause(String campaignId, AiDecisionService.AutoAttempt attempt) {
        AiCampaignConfigEntity config = configRepository.findByCampaignId(campaignId).orElse(null);
        if (config == null || !Integer.valueOf(1).equals(config.getAiEnabled())) {
            return; // 已暂停 / 配置不存在：保持幂等，不重复写日志
        }
        LocalDateTime now = LocalDateTime.now();
        config.setAiEnabled(0);
        config.setUpdatedAt(now);
        configRepository.save(config);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", AiCodes.AUTO_PAUSE_ACTION);
        detail.put("errorCode", attempt.errorCode());
        detail.put("decisionId", attempt.decisionId());
        detail.put("characterId", attempt.characterId());
        detail.put("reason", trimTo(attempt.message(), REASON_MAX));
        operationLogService.record(OperationLogActions.SYSTEM_OPERATOR,
                OperationLogActions.AI_DECISION_REVIEW,
                OperationLogActions.TARGET_CAMPAIGN,
                campaignId, detail);
        log.info("自动轮转失败，已暂停该战役托管（战役 {} / decision {} / code {}）：{}",
                campaignId, attempt.decisionId(), attempt.errorCode(), attempt.message());
    }

    // ============================================================ 小工具

    private boolean isAutoRotationOn(AiCampaignConfigEntity config) {
        return config != null
                && Integer.valueOf(1).equals(config.getAiEnabled())
                && Integer.valueOf(1).equals(config.getAutoRotationEnabled());
    }

    /** 待审闸门（§51.2 第 1 条）：`PENDING_REVIEW` 与 `SUSPENDED` 都算「未完成」（§46.3）。 */
    private boolean hasBlockingDecision(String campaignId) {
        return !decisionRepository.findByCampaignIdAndStatusInOrderByCreatedAtDesc(
                campaignId, List.of(AiCodes.PENDING_REVIEW, AiCodes.SUSPENDED)).isEmpty();
    }

    /** 该战役未结束的战斗（口径「未 FINISHED」；多场时取最新一场）。 */
    private BattleEntity ongoingBattle(String campaignId) {
        return battleRepository.findByCampaignIdOrderByCreatedAtDesc(campaignId).stream()
                .filter(battle -> !BattleStatuses.FINISHED.equals(battle.getStatus()))
                .findFirst()
                .orElse(null);
    }

    /** 参战者行 → 角色卡（战役角色卡缺失 / 角色卡缺失 → null）。 */
    private CharacterEntity characterOf(String campaignCharacterId) {
        return campaignCharacterRepository.findById(campaignCharacterId)
                .flatMap(row -> characterRepository.findById(row.getCharacterId()))
                .orElse(null);
    }

    /** 「已绑定人格的 NPC」的唯一判据（§51.2：`kind = NPC` 且 `persona_id` 非空）。 */
    private static boolean isPersonaNpc(CharacterEntity character) {
        return CharacterKinds.NPC.equals(character.getCharacterKind())
                && character.getPersonaId() != null
                && !character.getPersonaId().isBlank();
    }

    /** 间隔秒数（列可空 → 缺省 3；越界值理论上进不来，防御性夹到 1..60）。 */
    private static int intervalSeconds(AiCampaignConfigEntity config) {
        Integer value = config == null ? null : config.getAutoRotationIntervalSeconds();
        if (value == null) {
            return AiCodes.DEFAULT_AUTO_ROTATION_INTERVAL_SECONDS;
        }
        return Math.max(AiCodes.MIN_AUTO_ROTATION_INTERVAL_SECONDS,
                Math.min(AiCodes.MAX_AUTO_ROTATION_INTERVAL_SECONDS, value));
    }

    private static String trimTo(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }
}

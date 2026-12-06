package com.flyfish.prd.ai;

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
 * **自动轮转的核心规则**（D71，契约 §51.2 / §51.3）。定时触发在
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
 * # 叙事轮转（§51.2 第 3 条）
 *
 * 战斗功能已整体删除（批次 150 / D168）：不存在「战斗内轮转」分支，本类只做战役层叙事轮转。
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
    private final AiDecisionService aiDecisionService;
    private final OperationLogService operationLogService;
    public AiAutoRotationService(AiCampaignConfigRepository configRepository,
                                 AiDecisionRepository decisionRepository,
                                 CampaignCharacterRepository campaignCharacterRepository,
                                 CharacterRepository characterRepository,
                                 AiDecisionService aiDecisionService,
                                 OperationLogService operationLogService) {
        this.configRepository = configRepository;
        this.decisionRepository = decisionRepository;
        this.campaignCharacterRepository = campaignCharacterRepository;
        this.characterRepository = characterRepository;
        this.aiDecisionService = aiDecisionService;
        this.operationLogService = operationLogService;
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
        rotateNarrative(campaignId, config);
    }

    // ============================================================ 战斗内


    // ============================================================ 非战斗叙事

    /** 非战斗叙事一轮（§51.2 第 3 条）：候选 / 续位 / 节流，见类注释。 */
    private void rotateNarrative(String campaignId, AiCampaignConfigEntity config) {
        List<String> candidates = personaNpcCandidates(campaignId);
        if (candidates.isEmpty()) {
            return;
        }
        AiDecisionEntity last = decisionRepository
                .findFirstByCampaignIdOrderByCreatedAtDesc(campaignId)
                .orElse(null);
        if (last != null && last.getCreatedAt() != null) {
            long elapsed = Duration.between(last.getCreatedAt(), LocalDateTime.now()).toSeconds();
            int interval = intervalSeconds(config);
            if (elapsed < interval) {
                return; // 节流：距最近一条非战斗决策还不足间隔秒数
            }
        }
        String characterId = nextCandidate(candidates, last == null ? null : last.getCharacterId());
        triggerOrPause(campaignId, characterId);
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
    private void triggerOrPause(String campaignId, String characterId) {
        AiDecisionService.AutoAttempt attempt = aiDecisionService.autoTrigger(campaignId, characterId);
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

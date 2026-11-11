package com.flyfish.prd.ai;

import com.flyfish.prd.battle.BattleActionTypes;
import com.flyfish.prd.battle.BattleDtos;
import com.flyfish.prd.battle.BattleEntity;
import com.flyfish.prd.battle.BattleRepository;
import com.flyfish.prd.battle.BattleService;
import com.flyfish.prd.battle.BattleStatuses;
import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.campaign.CampaignCharacterEntity;
import com.flyfish.prd.campaign.CampaignCharacterRepository;
import com.flyfish.prd.campaign.CampaignCharacterStatuses;
import com.flyfish.prd.campaign.CampaignEntity;
import com.flyfish.prd.campaign.CampaignMemberRepository;
import com.flyfish.prd.campaign.CampaignRepository;
import com.flyfish.prd.campaign.MemberStatuses;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterRepository;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.operationlog.OperationLogActions;
import com.flyfish.prd.operationlog.OperationLogEntity;
import com.flyfish.prd.operationlog.OperationLogRepository;
import com.flyfish.prd.operationlog.OperationLogService;
import com.flyfish.prd.position.CharacterStaminaStore;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * AI 托管与人工审核的核心服务（D28，契约 §46；口径正本业务规则 §18）。
 *
 * 一条决策的完整路径（协议见 {@code docs/AI中心协议.md}）：
 * <ol>
 *   <li>主持人显式发起 → 项目组装感知快照 + 合法动作清单 → 落一条 {@code FAILED} 占位行；</li>
 *   <li>出站调用 AI 中心（5 秒超时）→ 校验回执 → 命中自动通过规则则直接执行，否则置 {@code PENDING_REVIEW}；</li>
 *   <li>主持人通过（校验并执行）/ 打回（≤3 次后必须代打）/ 代打 / 恢复（超时暂停后）；</li>
 *   <li>玩家可提异议；店家可**逻辑回滚**（只改状态与叙事可见性，不反算数值）。</li>
 * </ol>
 *
 * 两条刻意做成「惰性」的东西：**人审 60 秒超时**和**过期待审的暂停**都不靠后台定时器，
 * 只在读取 / 写入路径上判定（契约 §46.9 边界 ②）。
 *
 * # （D67，契约 §47）在这份实现上的增量
 *
 * - **§47.3 回执 `params` 越界预校验**：`validateResponse` 在落 `PENDING_REVIEW` **之前**按协议 §5
 *   逐动作校验 `MOVE` / `ATTACK` / `USE_ITEM` 的 `params`，越界 → `50202`、该次尝试保持 `FAILED`、
 *   不产生待审行；执行阶段的既有校验**一行不改**（防御性双保险）；
 * - **§47.4 `legalActions` 取值范围**：战斗内给 `MOVE.allowedCells`（可见格 ∩ 可通行 ∩ 无占位 ∩
 *   `move_cost ≤ 当前体力` ∩ ≠当前格）、`ATTACK.targets / damageKinds / itemIds / skillIds`、
 *   `USE_ITEM.items / targets` 的真实取值；战斗外清单不变（只有 `SAY` / `NARRATE` / `END_TURN`）。
 *
 * # （D71，契约 §51）在这份实现上的增量
 *
 * - `PUT ai/config` 增 `autoRotationEnabled` / `autoRotationIntervalSeconds`（整体替换，缺省
 *   `false` / 3，越界 `40000`；应用层校验第 67 条），`GET ai/config` 额外回 `lastAutoPause`；
 * - 新增**内部发起路径** {@link #autoTrigger}：无登录用户（不做归属校验）、其余与
 *   {@link #trigger} 同一条路径；失败**不抛**而是返回带 errorCode / decisionId 的结果，
 *   由 {@code AiAutoRotationService} 决定「失败自动暂停托管」（§51.3）。
 *   把失败处理放在调用方，是为了让「该次决策行写库」与「暂停 + 系统操作日志」在
 *   **同一个事务**里提交，同时保持手工发起端点原有语义（`trigger` 仍抛异常、行保持 `FAILED`）。
 */
@Service
public class AiDecisionService {

    private final AiDecisionRepository decisionRepository;
    private final AiReviewRuleRepository reviewRuleRepository;
    private final AiCampaignConfigRepository configRepository;
    private final AiNarrativeMessageRepository narrativeRepository;
    private final CampaignRepository campaignRepository;
    private final CampaignMemberRepository memberRepository;
    private final CampaignCharacterRepository campaignCharacterRepository;
    private final CharacterRepository characterRepository;
    private final BattleRepository battleRepository;
    private final BattleService battleService;
    private final AiCenterClient aiCenterClient;
    private final AiPendingGuard pendingGuard;
    private final AiSnapshotBuilder snapshotBuilder;
    /** 体力读写的唯一实现（`position/CharacterStaminaStore`，Lead 裁定 Q2）；AI 侧只读当前值。 */
    private final CharacterStaminaStore staminaStore;
    private final OperationLogService operationLogService;
    /** 只读：的 `GET ai/config.lastAutoPause` 要取该战役最近一条系统暂停日志（契约 §51.5）。 */
    private final OperationLogRepository operationLogRepository;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;
    /**
     * 执行 AI 动作要独立事务（见契约 §46 / 验证者 F-20）。
     *
     * 原因：`approve` 是 `@Transactional`，而 `BattleService.execute` 也是 `@Transactional`；
     * 内层抛 `BizException` 会把它所在事务标成 rollback-only，外层再想「catch 后置 REJECTED」
     * 提交不了 → `UnexpectedRollbackException` → 全局兜底 `500/50000`。
     * 用 `REQUIRES_NEW` 把执行隔到内层事务：内层失败只回滚内层，外层照常落 REJECTED。
     * 代价：执行成功时内层先提交（战斗 / 位置 / 叙事），外层再提交决策状态；外层提交失败时
     * 内层不会回滚（记录为效力边界，可接受——比"契约路径不可达"好）。
     */
    private final org.springframework.transaction.support.TransactionTemplate executeTransaction;

    public AiDecisionService(AiDecisionRepository decisionRepository,
                             AiReviewRuleRepository reviewRuleRepository,
                             AiCampaignConfigRepository configRepository,
                             AiNarrativeMessageRepository narrativeRepository,
                             CampaignRepository campaignRepository,
                             CampaignMemberRepository memberRepository,
                             CampaignCharacterRepository campaignCharacterRepository,
                             CharacterRepository characterRepository,
                             BattleRepository battleRepository,
                             BattleService battleService,
                             AiCenterClient aiCenterClient,
                             AiPendingGuard pendingGuard,
                             AiSnapshotBuilder snapshotBuilder,
                             CharacterStaminaStore staminaStore,
                             OperationLogService operationLogService,
                             OperationLogRepository operationLogRepository,
                             UserRepository userRepository,
                             ObjectMapper objectMapper,
                             org.springframework.transaction.PlatformTransactionManager transactionManager) {
        this.decisionRepository = decisionRepository;
        this.reviewRuleRepository = reviewRuleRepository;
        this.configRepository = configRepository;
        this.narrativeRepository = narrativeRepository;
        this.campaignRepository = campaignRepository;
        this.memberRepository = memberRepository;
        this.campaignCharacterRepository = campaignCharacterRepository;
        this.characterRepository = characterRepository;
        this.battleRepository = battleRepository;
        this.battleService = battleService;
        this.aiCenterClient = aiCenterClient;
        this.pendingGuard = pendingGuard;
        this.snapshotBuilder = snapshotBuilder;
        this.staminaStore = staminaStore;
        this.operationLogService = operationLogService;
        this.operationLogRepository = operationLogRepository;
        this.userRepository = userRepository;
        this.objectMapper = objectMapper;
        this.executeTransaction = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        this.executeTransaction.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ============================================================ 托管配置

    @Transactional
    public AiDtos.ConfigView getConfig(String campaignId, String userId) {
        CampaignEntity campaign = requireCampaignWritable(campaignId, userId);
        pendingGuard.suspendExpired(campaign.getCampaignId());
        return configView(campaign.getCampaignId());
    }

    @Transactional
    public AiDtos.ConfigView putConfig(String campaignId, String userId, AiDtos.SaveConfigRequest request) {
        CampaignEntity campaign = requireCampaignWritable(campaignId, userId);
        if (request == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请求体不能为空");
        }
        // （契约 §51.4 / §51.5；应用层校验第 67 条）：整体替换语义下先校验再写，
        // 缺省 = false / 3；开关只收 0 / 1、间隔只收 1..60，越界一律 40000。
        boolean autoRotationEnabled = autoRotationEnabledOf(request.autoRotationEnabled());
        int autoRotationIntervalSeconds = autoRotationIntervalOf(request.autoRotationIntervalSeconds());
        AiCampaignConfigEntity config = configRepository.findByCampaignId(campaign.getCampaignId())
                .orElseGet(AiCampaignConfigEntity::new);
        boolean wasAiEnabled = Integer.valueOf(1).equals(config.getAiEnabled());
        LocalDateTime now = LocalDateTime.now();
        if (config.getConfigId() == null) {
            config.setConfigId(UserService.newId());
            config.setCampaignId(campaign.getCampaignId());
            config.setCreatedAt(now);
        }
        config.setAiEnabled(Boolean.TRUE.equals(request.aiEnabled()) ? 1 : 0);
        config.setAutoRotationEnabled(autoRotationEnabled ? 1 : 0);
        config.setAutoRotationIntervalSeconds(autoRotationIntervalSeconds);
        config.setNote(trimTo(request.note(), 200));
        config.setUpdatedAt(now);
        configRepository.save(config);
        replaceRules(campaign.getCampaignId(), request.rules(), now);
        // 契约 §51.3：主持人重新开启托管 = **恢复动作**，要写日志。是否叫「恢复」由
        // 「本次把 ai_enabled 从 0 打开、且此前有过系统暂停日志」判定（多算一次只读查询，
        // 换来审计里能一眼分出「首次开启」与「被系统暂停后恢复」）。
        String action = !wasAiEnabled
                && Boolean.TRUE.equals(request.aiEnabled())
                && findLastAutoPause(campaign.getCampaignId()) != null
                ? AiCodes.AUTO_RESUME_ACTION : "config_update";
        operationLogService.record(userId, OperationLogActions.AI_DECISION_REVIEW,
                OperationLogActions.TARGET_CAMPAIGN, campaign.getCampaignId(),
                detail("action", action,
                        "aiConfig", request.aiEnabled(),
                        "autoRotationEnabled", autoRotationEnabled,
                        "autoRotationIntervalSeconds", autoRotationIntervalSeconds,
                        "rules", request.rules() == null ? 0 : request.rules().size()));
        return configView(campaign.getCampaignId());
    }

    /**
     * 应用层校验第 67 条的**开关**一半（契约 §51.4）：只收 `0` / `1`（或 JSON 布尔），
     * 缺省 = `false`（`null`）；其余（`2` / `"x"` / 小数）→ `40000`。
     */
    private static boolean autoRotationEnabledOf(Object raw) {
        if (raw == null) {
            return false;
        }
        if (raw instanceof Boolean flag) {
            return flag;
        }
        Integer numeric = strictIntegerOrNull(raw);
        if (numeric != null && (numeric == 0 || numeric == 1)) {
            return numeric == 1;
        }
        throw new BizException(ErrorCode.PARAM_INVALID,
                "autoRotationEnabled 只接受 0 / 1（或 true / false），收到 " + raw);
    }

    /**
     * 应用层校验第 67 条的**间隔**一半（契约 §51.4）：缺省 = 3，只收整数 1..60；
     * 非整数 / 越界 → `40000`。
     */
    private static int autoRotationIntervalOf(Object raw) {
        if (raw == null) {
            return AiCodes.DEFAULT_AUTO_ROTATION_INTERVAL_SECONDS;
        }
        Integer numeric = strictIntegerOrNull(raw);
        if (numeric == null
                || numeric < AiCodes.MIN_AUTO_ROTATION_INTERVAL_SECONDS
                || numeric > AiCodes.MAX_AUTO_ROTATION_INTERVAL_SECONDS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "autoRotationIntervalSeconds 只接受 "
                            + AiCodes.MIN_AUTO_ROTATION_INTERVAL_SECONDS + ".."
                            + AiCodes.MAX_AUTO_ROTATION_INTERVAL_SECONDS + " 的整数，收到 " + raw);
        }
        return numeric;
    }

    /** 严格整数解析（只给上面的入参校验用）：整数值的 `Number` 才算，字符串 / 小数 → `null`。 */
    private static Integer strictIntegerOrNull(Object raw) {
        if (!(raw instanceof Number number)) {
            return null;
        }
        double numeric = number.doubleValue();
        if (Double.isInfinite(numeric) || numeric != Math.rint(numeric)) {
            return null;
        }
        return (int) numeric;
    }

    private void replaceRules(String campaignId, List<AiDtos.RuleRequest> rules, LocalDateTime now) {
        List<AiDtos.RuleRequest> wanted = rules == null ? List.of() : rules;
        Map<String, AiReviewRuleEntity> existing = new LinkedHashMap<>();
        for (AiReviewRuleEntity rule : reviewRuleRepository.findByCampaignIdOrderByCreatedAtAsc(campaignId)) {
            existing.put(key(rule.getScopeType(), rule.getScopeValue()), rule);
        }
        // （见契约 §46 / 验证者 F-12）：入参也要按 (scopeType,scopeValue) 去重。
        // 两条同键入参都进 saveAll 会撞唯一键 `uq_t_ai_review_rule`，被全局兜底成 500/50000。
        List<AiReviewRuleEntity> keep = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (AiDtos.RuleRequest request : wanted) {
            String scopeType = trimTo(request.scopeType(), 64);
            String scopeValue = trimTo(request.scopeValue(), 64);
            if (scopeType == null || scopeValue == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "审核规则的 scopeType / scopeValue 必填");
            }
            if (!seen.add(key(scopeType, scopeValue))) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "同一范围只能有一条审核规则：" + scopeType + " / " + scopeValue);
            }
            if (AiCodes.SCOPE_ACTION_TYPE.equals(scopeType)) {
                if (!AiCodes.ACTION_TYPES.contains(scopeValue)) {
                    throw new BizException(ErrorCode.PARAM_INVALID, "未知的内容类别：" + scopeValue);
                }
            } else if (AiCodes.SCOPE_CHARACTER.equals(scopeType)) {
                CharacterEntity character = characterRepository.findById(scopeValue)
                        .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "指定的 NPC 不存在"));
                if (!CharacterKinds.NPC.equals(character.getCharacterKind())) {
                    throw new BizException(ErrorCode.PARAM_INVALID, "审核规则只能指定 NPC 角色卡");
                }
            } else {
                throw new BizException(ErrorCode.PARAM_INVALID, "scopeType 只接受 ACTION_TYPE / CHARACTER");
            }
            AiReviewRuleEntity rule = existing.remove(key(scopeType, scopeValue));
            if (rule == null) {
                rule = new AiReviewRuleEntity();
                rule.setRuleId(UserService.newId());
                rule.setCampaignId(campaignId);
                rule.setScopeType(scopeType);
                rule.setScopeValue(scopeValue);
                rule.setCreatedAt(now);
            }
            rule.setAutoApprove(Boolean.FALSE.equals(request.autoApprove()) ? 0 : 1);
            rule.setNote(trimTo(request.note(), 200));
            rule.setUpdatedAt(now);
            keep.add(rule);
        }
        reviewRuleRepository.deleteAll(existing.values());
        reviewRuleRepository.saveAll(keep);
    }

    private AiDtos.ConfigView configView(String campaignId) {
        AiCampaignConfigEntity config = configRepository.findByCampaignId(campaignId).orElse(null);
        List<AiDtos.RuleView> rules = reviewRuleRepository.findByCampaignIdOrderByCreatedAtAsc(campaignId)
                .stream()
                .map(rule -> new AiDtos.RuleView(rule.getScopeType(), rule.getScopeValue(),
                        Integer.valueOf(1).equals(rule.getAutoApprove()), rule.getNote()))
                .toList();
        // 契约 §51.5：两列可空 → 读侧归一（关 / 3），与 PUT 的缺省语义一致。
        boolean autoRotationEnabled = config != null
                && Integer.valueOf(1).equals(config.getAutoRotationEnabled());
        int interval = config == null || config.getAutoRotationIntervalSeconds() == null
                ? AiCodes.DEFAULT_AUTO_ROTATION_INTERVAL_SECONDS
                : config.getAutoRotationIntervalSeconds();
        return new AiDtos.ConfigView(config != null && Integer.valueOf(1).equals(config.getAiEnabled()),
                autoRotationEnabled, interval,
                config == null ? null : config.getNote(), rules, aiCenterClient.isConfigured(),
                findLastAutoPause(campaignId));
    }

    /**
     * 该战役**最近一条由系统写入的暂停日志**（契约 §51.5 的 `lastAutoPause`）。
     *
     * 判据固定三层：`target_type = CAMPAIGN` + 该战役 + `operator_id = SYSTEM`（系统写入）
     * + `action_type = AI_DECISION_REVIEW`（复用既有字典码值），再按 `detail.action =
     * auto_pause` 过滤——因为同一个 action_type 也承载「主持人恢复」与「托管配置变更」。
     * 无则 `null`（前端据此不显示横幅）。
     */
    private AiDtos.AutoPauseView findLastAutoPause(String campaignId) {
        List<OperationLogEntity> rows =
                operationLogRepository.findByTargetTypeAndTargetIdAndOperatorIdAndActionTypeOrderByCreatedAtDesc(
                        OperationLogActions.TARGET_CAMPAIGN, campaignId,
                        OperationLogActions.SYSTEM_OPERATOR, OperationLogActions.AI_DECISION_REVIEW);
        for (OperationLogEntity row : rows) {
            Map<String, Object> detail = parseJsonObject(row.getDetail());
            if (!AiCodes.AUTO_PAUSE_ACTION.equals(stringOf(detail.get("action")))) {
                continue;
            }
            return new AiDtos.AutoPauseView(integerOrNull(detail.get("errorCode")),
                    row.getCreatedAt(), stringOf(detail.get("reason")));
        }
        return null;
    }

    /** 日志 `detail` 文本 → JSON 对象；不可解析按空表（只影响展示，不影响业务）。 */
    private Map<String, Object> parseJsonObject(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Object parsed = objectMapper.readValue(json, Object.class);
            if (parsed instanceof Map<?, ?> map) {
                Map<String, Object> typed = new LinkedHashMap<>();
                map.forEach((key, value) -> typed.put(String.valueOf(key), value));
                return typed;
            }
        } catch (RuntimeException ignored) {
            // 历史 / 手工写的日志可能不是 JSON：按空处理
        }
        return Map.of();
    }

    // ============================================================ 人格绑定

    @Transactional
    public AiDtos.PersonaView bindPersona(String characterId, String userId, String personaId) {
        CharacterEntity character = characterRepository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        if (!CharacterKinds.NPC.equals(character.getCharacterKind())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "只有 NPC 可以绑定人格");
        }
        if (!canManageCharacter(character, userId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只有卡主 / 同组店家 / 管理员可以绑定人格");
        }
        character.setPersonaId(trimTo(personaId, 128));
        characterRepository.save(character);
        return new AiDtos.PersonaView(characterId, character.getPersonaId());
    }

    @Transactional(readOnly = true)
    public AiDtos.PersonaView persona(String characterId, String userId) {
        CharacterEntity character = characterRepository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        // （见契约 §46）：读也要跟随「卡主 / 同组店家 / 管理员」，否则任意店家可读他人 NPC 的人格 ID。
        if (!canManageCharacter(character, userId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只有卡主 / 同组店家 / 管理员可以查看人格绑定");
        }
        return new AiDtos.PersonaView(characterId, character.getPersonaId());
    }

    private boolean canManageCharacter(CharacterEntity character, String userId) {
        if (character.getUserId().equals(userId) || isAdmin(userId)) {
            return true;
        }
        return sameGroup(character.getUserId(), userId) && isShop(userId);
    }

    // ============================================================ 决策：发起

    @Transactional(noRollbackFor = BizException.class)
    public AiDtos.DecisionDetailView trigger(String campaignId, String userId, AiDtos.TriggerRequest request) {
        CampaignEntity campaign = requireCampaignWritable(campaignId, userId);
        pendingGuard.suspendExpired(campaignId);
        pendingGuard.requireClear(campaignId);
        requireAiEnabled(campaignId);
        if (request == null || request.characterId() == null || request.characterId().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "characterId 必填");
        }
        CharacterEntity character = characterRepository.findById(request.characterId())
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        if (!CharacterKinds.NPC.equals(character.getCharacterKind())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "AI 托管只对 NPC 角色卡发起决策");
        }
        if (!Objects.equals(character.getUserId(), campaign.getShopId()) && !isAdmin(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "NPC 的卡主必须是该战役的店家");
        }
        if (character.getPersonaId() == null || character.getPersonaId().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "这张 NPC 还没有绑定人格（personaId 为空）");
        }
        BattleEntity battle = null;
        if (request.battleId() != null && !request.battleId().isBlank()) {
            battle = battleRepository.findById(request.battleId())
                    .orElseThrow(() -> new BizException(ErrorCode.BATTLE_NOT_FOUND));
            if (!battle.getCampaignId().equals(campaignId)) {
                throw new BizException(ErrorCode.BATTLE_NOT_FOUND, "这场战斗不属于该战役");
            }
            if (!BattleStatuses.ONGOING.equals(battle.getStatus())) {
                throw new BizException(ErrorCode.BATTLE_ENDED);
            }
        }
        Integer roundNo = request.roundNo() != null ? request.roundNo()
                : (battle == null ? null : battle.getRoundNo());
        String requestId = UserService.newId();
        AiDecisionEntity decision = requestAttempt(requestId, 1, campaign, character, battle, roundNo, null);
        return detailView(decision);
    }

    /**
     * **自动轮转的内部发起路径**（D71，契约 §51.2 / §51.3）——与 {@link #trigger}
     * 同一条路径（同一套感知快照、合法动作、审核策略、自动通过与待审窗口），区别只有三点：
     *
     * 1. **没有登录用户**：不做「归属店家」校验（调度器不是人），但硬前置一个不少——
     *    NPC 卡主必须是该战役店家、人格必须已绑定、战斗必须属于该战役且进行中、
     *    待审闸门与「托管已开启」照旧；
     * 2. **失败不抛异常**：`BizException`（含 AI 中心 `50200` / `50201` / `50202`）转成
     *    {@link AutoAttempt} 结果返回，该次决策行保持 `FAILED`；
     * 3. 失败结果带上 `decisionId` / `characterId` / `errorCode` / 原因，供调用方写
     *    「失败自动暂停托管」的系统操作日志（契约 §51.3）。
     *
     * 为什么不让它抛异常：调度器要在**同一事务**里完成「行落库 + `ai_enabled = 0` + 写日志」，
     * 抛出去会经过 `noRollbackFor` 的例外名单，容易和「回滚该次失败行」混在一起；返回结果
     * 最简单、也最容易在测试里断言。
     */
    @Transactional(noRollbackFor = BizException.class)
    public AutoAttempt autoTrigger(String campaignId, String characterId, String battleId, Integer roundNo) {
        CampaignEntity campaign;
        CharacterEntity character;
        try {
            campaign = requireCampaign(campaignId);
            character = characterId == null ? null : characterRepository.findById(characterId).orElse(null);
            if (character == null) {
                return AutoAttempt.failure(null, characterId,
                        ErrorCode.CHARACTER_NOT_FOUND.code(), "角色卡不存在：" + characterId);
            }
            if (!CharacterKinds.NPC.equals(character.getCharacterKind())) {
                return AutoAttempt.failure(null, characterId,
                        ErrorCode.PARAM_INVALID.code(), "AI 托管只对 NPC 角色卡发起决策");
            }
            if (!Objects.equals(character.getUserId(), campaign.getShopId())) {
                return AutoAttempt.failure(null, characterId,
                        ErrorCode.NOT_OWNER.code(), "NPC 的卡主不是该战役的店家");
            }
            if (character.getPersonaId() == null || character.getPersonaId().isBlank()) {
                return AutoAttempt.failure(null, characterId,
                        ErrorCode.PARAM_INVALID.code(), "这张 NPC 还没有绑定人格（personaId 为空）");
            }
            pendingGuard.suspendExpired(campaignId);
            pendingGuard.requireClear(campaignId);
            requireAiEnabled(campaignId);
        } catch (BizException e) {
            // 前置不满足（待审闸门 / 托管已关 / 战役不存在）：按「本次失败」返回，不暂停托管
            // （只有 AI 中心类错误才暂停，调用方按 errorCode 判）。
            return AutoAttempt.failure(null, characterId, e.errorCode().code(), e.getMessage());
        }
        try {
            BattleEntity battle = null;
            if (battleId != null && !battleId.isBlank()) {
                battle = battleRepository.findById(battleId)
                        .orElseThrow(() -> new BizException(ErrorCode.BATTLE_NOT_FOUND));
                if (!battle.getCampaignId().equals(campaignId)) {
                    throw new BizException(ErrorCode.BATTLE_NOT_FOUND, "这场战斗不属于该战役");
                }
                if (!BattleStatuses.ONGOING.equals(battle.getStatus())) {
                    throw new BizException(ErrorCode.BATTLE_ENDED);
                }
            }
            Integer resolvedRoundNo = roundNo != null ? roundNo
                    : (battle == null ? null : battle.getRoundNo());
            String requestId = UserService.newId();
            List<Map<String, Object>> legalActions =
                    legalActions(campaign.getCampaignId(), character, battle);
            AiDecisionEntity decision = prepareAttempt(requestId, 1, campaign, character, battle,
                    resolvedRoundNo, null, legalActions);
            try {
                return AutoAttempt.success(exchangeAttempt(decision, campaign, character,
                        requestId, 1, legalActions));
            } catch (BizException e) {
                markFailed(decision);
                return AutoAttempt.failure(decision.getDecisionId(), characterId,
                        e.errorCode().code(), e.getMessage());
            }
        } catch (BizException e) {
            // 战斗 / 组装阶段的失败：没有落行（或行已在上面处理），同样不暂停托管。
            return AutoAttempt.failure(null, characterId, e.errorCode().code(), e.getMessage());
        }
    }

    /** 一次自动发起的尝试结果（契约 §51.3 的失败处理需要 `decisionId` 与 `errorCode`）。 */
    public record AutoAttempt(boolean ok, String decisionId, String characterId,
                              Integer errorCode, String message) {

        static AutoAttempt success(AiDecisionEntity decision) {
            return new AutoAttempt(true, decision.getDecisionId(), decision.getCharacterId(), null, null);
        }

        static AutoAttempt failure(String decisionId, String characterId, Integer errorCode, String message) {
            return new AutoAttempt(false, decisionId, characterId, errorCode, message);
        }
    }

    /**
     * 发起一次尝试：先落行（{@code FAILED}），调用 AI 中心，成功后按审核策略置「待审」或直接执行。
     *
     * 契约 §47.3：回执校验（含 `params` 越界）在**置待审之前**；不合法时抛 `50202`，
     * 本次尝试保持落库时的 `FAILED`（`trigger` / `reject` 都标了 `noRollbackFor = BizException`）。
     *
     * 契约 §51 拆成两步（{@link #prepareAttempt} + {@link #exchangeAttempt}）：自动轮转要在
     * 「落行之后、出站之前」失败时仍知道那一行的 `decisionId`（§51.3 的日志要带它）。
     */
    private AiDecisionEntity requestAttempt(String requestId, int attemptNo, CampaignEntity campaign,
                                            CharacterEntity character, BattleEntity battle,
                                            Integer roundNo, String feedback) {
        List<Map<String, Object>> legalActions = legalActions(campaign.getCampaignId(), character, battle);
        AiDecisionEntity decision = prepareAttempt(requestId, attemptNo, campaign, character, battle,
                roundNo, feedback, legalActions);
        return exchangeAttempt(decision, campaign, character, requestId, attemptNo, legalActions);
    }

    /** 组装请求原文并**落一行 `FAILED`**（在出站之前；契约 §46.3「先落占位行」）。 */
    private AiDecisionEntity prepareAttempt(String requestId, int attemptNo, CampaignEntity campaign,
                                            CharacterEntity character, BattleEntity battle, Integer roundNo,
                                            String feedback, List<Map<String, Object>> legalActions) {
        String mapId = battle == null ? null : battle.getMapId();
        Map<String, Object> snapshot = snapshotBuilder.snapshot(campaign.getCampaignId(),
                character.getCharacterId(), mapId,
                character.getCharacterName(), character.getPersonaId(), selfAttributes(character));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("protocolVersion", AiCodes.PROTOCOL_VERSION);
        payload.put("requestId", requestId);
        payload.put("attemptNo", attemptNo);
        payload.put("campaignId", campaign.getCampaignId());
        payload.put("battleId", battle == null ? null : battle.getBattleId());
        payload.put("roundNo", roundNo);
        Map<String, Object> npc = new LinkedHashMap<>();
        npc.put("characterId", character.getCharacterId());
        npc.put("characterName", character.getCharacterName());
        npc.put("personaId", character.getPersonaId());
        payload.put("npc", npc);
        payload.put("authoritySnapshot", snapshot);
        payload.put("legalActions", legalActions);
        payload.put("memoryHints", Map.of("maxTurns", 20,
                "scopeKeys", List.of("npc:" + character.getPersonaId(),
                        "campaign:" + campaign.getCampaignId())));
        payload.put("feedback", feedback);

        AiDecisionEntity decision = new AiDecisionEntity();
        LocalDateTime now = LocalDateTime.now();
        decision.setDecisionId(UserService.newId());
        decision.setRequestId(requestId);
        decision.setAttemptNo(attemptNo);
        decision.setCampaignId(campaign.getCampaignId());
        decision.setBattleId(battle == null ? null : battle.getBattleId());
        decision.setCharacterId(character.getCharacterId());
        decision.setPersonaId(character.getPersonaId());
        decision.setRoundNo(roundNo);
        decision.setStatus(AiCodes.FAILED);
        decision.setFeedback(trimTo(feedback, 500));
        decision.setRequestPayload(aiCenterClient.toJson(payload));
        decision.setCreatedAt(now);
        decision.setUpdatedAt(now);
        decisionRepository.saveAndFlush(decision);
        return decision;
    }

    /** 出站调用 + 回执校验 + 审核策略落定（落行之后的那一半；失败时该行保持 `FAILED`）。 */
    private AiDecisionEntity exchangeAttempt(AiDecisionEntity decision, CampaignEntity campaign,
                                             CharacterEntity character, String requestId, int attemptNo,
                                             List<Map<String, Object>> legalActions) {
        LocalDateTime now = decision.getCreatedAt();
        String rawResponse = aiCenterClient.requestDecision(decision.getRequestPayload());
        Map<String, Object> response = aiCenterClient.parseResponse(rawResponse);
        validateResponse(response, requestId, attemptNo, legalActions);

        String actionType = String.valueOf(response.get("actionType"));
        decision.setResponsePayload(rawResponse);
        decision.setActionType(actionType);
        decision.setActionParams(response.get("params") == null ? "{}"
                : aiCenterClient.toJson(response.get("params")));
        decision.setDialogueText(trimTo((String) stringOf(response.get("dialogueText")), 4000));
        decision.setReason(trimTo(stringOf(response.get("reason")), 500));
        decision.setUpdatedAt(LocalDateTime.now());

        if (autoApproved(campaign.getCampaignId(), actionType, character.getCharacterId())) {
            decision.setAutoApproved(1);
            decision.setStatus(AiCodes.APPROVED);
            decision.setReviewerUserId(null);
            decision.setReviewedAt(LocalDateTime.now());
            executeSafely(decision, campaign);
            // （见契约 §46）：自动通过也必须写审计（契约 §46.7 末句 / 业务规则 §18.2 第 2 条）。
            audit(campaign.getShopId(), "auto_approve", decision);
        } else {
            decision.setAutoApproved(0);
            decision.setStatus(AiCodes.PENDING_REVIEW);
            // （见契约 §46 / 验证者 F-12）：deadline 必须由**同一个 now** 推出来，
            // 否则 created_at 与 review_deadline_at 差 60.x 秒，前端按 60 秒倒计时会显示 61。
            decision.setReviewDeadlineAt(now.plusSeconds(AiCodes.REVIEW_TIMEOUT_SECONDS));
        }
        decisionRepository.save(decision);
        return decision;
    }

    /** 自动发起失败：把该次尝试显式落成 `FAILED`（§51.3「该次决策行（若已落）置 FAILED」）。 */
    private void markFailed(AiDecisionEntity decision) {
        decision.setStatus(AiCodes.FAILED);
        decision.setUpdatedAt(LocalDateTime.now());
        decisionRepository.save(decision);
    }

    /**
     * 回执校验（协议 §6）。契约 §47.3 补最后一关：**回执 `params` 越界预校验**。
     *
     * 顺序固定在「落 `PENDING_REVIEW` 之前」：不合格 → `50202`，该次尝试保持 `FAILED`，
     * **不产生待审行**（§47.3）。执行阶段的既有校验一行不改（防御性双保险）。
     */
    private void validateResponse(Map<String, Object> response, String requestId, int attemptNo,
                                  List<Map<String, Object>> legalActions) {
        if (!Objects.equals(stringOf(response.get("requestId")), requestId)
                || !Objects.equals(intOf(response.get("attemptNo")), Integer.valueOf(attemptNo))) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE, "回执的 requestId / attemptNo 与请求不一致");
        }
        String actionType = stringOf(response.get("actionType"));
        if (actionType == null || !AiCodes.ACTION_TYPES.contains(actionType)) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE, "回执的 actionType 不在 6 类内");
        }
        if (!legalActions.stream().anyMatch(action -> actionType.equals(stringOf(action.get("actionType"))))) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE, "回执的 actionType 不在本回合合法动作清单内");
        }
        if (stringOf(response.get("reason")) == null) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE, "回执缺 reason");
        }
        if (AiCodes.NARRATIVE_ACTIONS.contains(actionType) && stringOf(response.get("dialogueText")) == null) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE, "台词 / 叙述动作缺 dialogueText");
        }
        validateParams(actionType, response.get("params"), legalActions);
    }

    // ============================================================ 回执 params 预校验（§47.3）

    /**
     * 逐动作校验回执 `params` 是否落在本次请求 `legalActions` 给出的取值范围内（契约 §47.3）。
     *
     * `SAY` / `NARRATE` / `END_TURN` **不判**（§47.3 表格最后一行）：`params` 缺失或 `{}` 都合法，
     * 多余字段按协议 §8 忽略、不报错。
     */
    private void validateParams(String actionType, Object rawParams,
                                List<Map<String, Object>> legalActions) {
        if (AiCodes.NARRATIVE_ACTIONS.contains(actionType) || AiCodes.END_TURN.equals(actionType)) {
            return;
        }
        Map<String, Object> allowed = legalActionParams(legalActions, actionType);
        Map<String, Object> params = typedMap(rawParams);
        switch (actionType) {
            case AiCodes.MOVE -> validateMoveParams(params, allowed);
            case AiCodes.ATTACK -> validateAttackParams(params, allowed);
            case AiCodes.USE_ITEM -> validateUseItemParams(params, allowed);
            default -> {
                // 6 类以外已在 validateResponse 挡掉，这里不会走到
            }
        }
    }

    /** 本次请求里某个 `actionType` 的 `params` 取值表；找不到给空表（越界消息里自然报越界）。 */
    private Map<String, Object> legalActionParams(List<Map<String, Object>> legalActions, String actionType) {
        for (Map<String, Object> action : legalActions) {
            if (actionType.equals(stringOf(action.get("actionType")))) {
                return typedMap(action.get("params"));
            }
        }
        return Map.of();
    }

    /** `MOVE`：`row` / `col` 为整数，且 `[row,col]` 在本次请求的 `MOVE.allowedCells` 内。 */
    private void validateMoveParams(Map<String, Object> params, Map<String, Object> allowed) {
        Integer row = integerOrNull(params.get("row"));
        Integer col = integerOrNull(params.get("col"));
        if (row == null || col == null) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE,
                    "回执 params 越界：MOVE 缺整数坐标 row / col（收到 row="
                            + params.get("row") + ", col=" + params.get("col") + "）");
        }
        if (!containsCell(allowed.get("allowedCells"), row, col)) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE,
                    "回执 params 越界：坐标 (" + row + "," + col + ") 不在 allowedCells 内");
        }
    }

    /** `ATTACK`：目标 / 伤害类别 / 武器 / 技能四条取值都在本次请求的 `ATTACK.params` 内。 */
    private void validateAttackParams(Map<String, Object> params, Map<String, Object> allowed) {
        String targetCharacterId = stringOf(params.get("targetCharacterId"));
        if (!containsText(allowed.get("targets"), targetCharacterId)) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE,
                    "回执 params 越界：targetCharacterId " + targetCharacterId + " 不在 ATTACK.targets 内");
        }
        String damageKind = stringOf(params.get("damageKind"));
        if (!containsText(allowed.get("damageKinds"), damageKind)) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE,
                    "回执 params 越界：damageKind " + damageKind + " 不在 ATTACK.damageKinds 内");
        }
        String characterItemId = stringOf(params.get("characterItemId"));
        if (BattleActionTypes.WEAPON_DAMAGE.equals(damageKind)
                && characterItemId != null && !containsText(allowed.get("itemIds"), characterItemId)) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE,
                    "回执 params 越界：characterItemId " + characterItemId + " 不在 ATTACK.itemIds 内");
        }
        if (BattleActionTypes.SKILL_DAMAGE.equals(damageKind)) {
            String skillId = stringOf(params.get("skillId"));
            if (skillId == null) {
                throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE,
                        "回执 params 越界：SKILL_DAMAGE 缺 skillId");
            }
            if (!containsText(allowed.get("skillIds"), skillId)) {
                throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE,
                        "回执 params 越界：skillId " + skillId + " 不在 ATTACK.skillIds 内");
            }
        }
    }

    /** `USE_ITEM`：物品记录与目标都在本次请求的 `USE_ITEM.params` 内。 */
    private void validateUseItemParams(Map<String, Object> params, Map<String, Object> allowed) {
        String characterItemId = stringOf(params.get("characterItemId"));
        if (!containsItemId(allowed.get("items"), characterItemId)) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE,
                    "回执 params 越界：characterItemId " + characterItemId + " 不在 USE_ITEM.items 内");
        }
        String targetCharacterId = stringOf(params.get("targetCharacterId"));
        if (!containsText(allowed.get("targets"), targetCharacterId)) {
            throw new BizException(ErrorCode.AI_CENTER_BAD_RESPONSE,
                    "回执 params 越界：targetCharacterId " + targetCharacterId + " 不在 USE_ITEM.targets 内");
        }
    }

    private boolean autoApproved(String campaignId, String actionType, String characterId) {
        AiReviewRuleEntity byCharacter = reviewRuleRepository
                .findByCampaignIdAndScopeTypeAndScopeValue(campaignId, AiCodes.SCOPE_CHARACTER, characterId)
                .orElse(null);
        if (byCharacter != null) {
            return Integer.valueOf(1).equals(byCharacter.getAutoApprove());
        }
        AiReviewRuleEntity byAction = reviewRuleRepository
                .findByCampaignIdAndScopeTypeAndScopeValue(campaignId, AiCodes.SCOPE_ACTION_TYPE, actionType)
                .orElse(null);
        return byAction != null && Integer.valueOf(1).equals(byAction.getAutoApprove());
    }

    // ============================================================ 决策：查询

    @Transactional
    public List<AiDtos.DecisionView> list(String campaignId, String userId, String status, String characterId,
                                          String battleId) {
        requireCampaignWritable(campaignId, userId);
        pendingGuard.suspendExpired(campaignId);
        List<AiDecisionEntity> rows;
        if (status != null && !status.isBlank()) {
            rows = characterId == null || characterId.isBlank()
                    ? decisionRepository.findByCampaignIdAndStatusOrderByCreatedAtDesc(campaignId, status)
                    : decisionRepository.findByCampaignIdAndCharacterIdAndStatusOrderByCreatedAtAsc(
                            campaignId, characterId, status);
        } else {
            rows = decisionRepository.findByCampaignIdOrderByCreatedAtDesc(campaignId);
        }
        return rows.stream()
                .filter(row -> battleId == null || battleId.isBlank() || battleId.equals(row.getBattleId()))
                .map(this::view).toList();
    }

    @Transactional
    public AiDtos.DecisionDetailView detail(String campaignId, String decisionId, String userId) {
        requireCampaignWritable(campaignId, userId);
        pendingGuard.suspendExpired(campaignId);
        return detailView(requireDecision(campaignId, decisionId));
    }

    // ============================================================ 决策：处置

    @Transactional
    public AiDtos.DecisionView approve(String campaignId, String decisionId, String userId) {
        CampaignEntity campaign = requireCampaignWritable(campaignId, userId);
        pendingGuard.suspendExpired(campaignId);
        AiDecisionEntity decision = requireDecision(campaignId, decisionId);
        requireStatus(decision, AiCodes.PENDING_REVIEW);
        decision.setStatus(AiCodes.APPROVED);
        decision.setReviewerUserId(userId);
        decision.setReviewedAt(LocalDateTime.now());
        decision.setUpdatedAt(LocalDateTime.now());
        executeSafely(decision, campaign);
        decisionRepository.save(decision);
        audit(userId, "approve", decision);
        return view(decision);
    }

    @Transactional(noRollbackFor = BizException.class)
    public AiDtos.DecisionView reject(String campaignId, String decisionId, String userId, String feedback) {
        CampaignEntity campaign = requireCampaignWritable(campaignId, userId);
        pendingGuard.suspendExpired(campaignId);
        AiDecisionEntity decision = requireDecision(campaignId, decisionId);
        // （见契约 §46）：执行失败的 `REJECTED` 行允许继续打回重试，保持 §46.3 的重试链
        // （否则 approve 校验失败后 reject 会给 40943，链断在这里）。
        if (AiCodes.SUSPENDED.equals(decision.getStatus())) {
            throw new BizException(ErrorCode.AI_REVIEW_TIMEOUT);
        }
        if (!AiCodes.PENDING_REVIEW.equals(decision.getStatus())
                && !AiCodes.REJECTED.equals(decision.getStatus())) {
            throw new BizException(ErrorCode.AI_DECISION_STATE_INVALID,
                    "决策当前状态是 " + decision.getStatus());
        }
        if (decision.getAttemptNo() != null && decision.getAttemptNo() >= AiCodes.MAX_ATTEMPT) {
            throw new BizException(ErrorCode.AI_RETRY_EXHAUSTED);
        }
        // （见契约 §46 / 验证者 F-19）：同一条尝试只能打回一次。
        // 否则对已 REJECTED 的 attempt1 再打回会再建 attempt2，撞 (request_id, attempt_no) 唯一键 → 500。
        if (decision.getAttemptNo() != null && decisionRepository
                .findByRequestIdAndAttemptNo(decision.getRequestId(), decision.getAttemptNo() + 1)
                .isPresent()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "这条尝试已有后续记录，不能再次打回");
        }
        String reason = trimTo(feedback, 500);
        decision.setStatus(AiCodes.REJECTED);
        decision.setFeedback(reason == null ? "主持人打回" : reason);
        decision.setReviewerUserId(userId);
        decision.setReviewedAt(LocalDateTime.now());
        decision.setUpdatedAt(LocalDateTime.now());
        decisionRepository.saveAndFlush(decision);
        audit(userId, "reject", decision);

        CharacterEntity character = characterRepository.findById(decision.getCharacterId())
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        BattleEntity battle = decision.getBattleId() == null ? null
                : battleRepository.findById(decision.getBattleId()).orElse(null);
        AiDecisionEntity retry = requestAttempt(decision.getRequestId(),
                decision.getAttemptNo() == null ? 2 : decision.getAttemptNo() + 1,
                campaign, character, battle, decision.getRoundNo(), decision.getFeedback());
        return view(retry);
    }

    @Transactional
    public AiDtos.DecisionView override(String campaignId, String decisionId, String userId,
                                        AiDtos.OverrideRequest request) {
        CampaignEntity campaign = requireCampaignWritable(campaignId, userId);
        pendingGuard.suspendExpired(campaignId);
        AiDecisionEntity decision = requireDecision(campaignId, decisionId);
        if (!List.of(AiCodes.PENDING_REVIEW, AiCodes.REJECTED, AiCodes.SUSPENDED)
                .contains(decision.getStatus())) {
            throw new BizException(ErrorCode.AI_DECISION_STATE_INVALID);
        }
        if (request == null || request.actionType() == null
                || !AiCodes.ACTION_TYPES.contains(request.actionType())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "actionType 只接受 6 类 AI 动作");
        }
        decision.setActionType(request.actionType());
        decision.setActionParams(request.params() == null ? "{}" : aiCenterClient.toJson(request.params()));
        decision.setDialogueText(trimTo(request.dialogueText(), 4000));
        decision.setReason(trimTo(request.reason(), 500));
        decision.setStatus(AiCodes.OVERRIDDEN);
        decision.setReviewerUserId(userId);
        decision.setReviewedAt(LocalDateTime.now());
        decision.setUpdatedAt(LocalDateTime.now());
        executeSafely(decision, campaign);
        decisionRepository.save(decision);
        audit(userId, "override", decision);
        return view(decision);
    }

    @Transactional
    public AiDtos.DecisionView resume(String campaignId, String decisionId, String userId) {
        requireCampaignWritable(campaignId, userId);
        AiDecisionEntity decision = requireDecision(campaignId, decisionId);
        requireStatus(decision, AiCodes.SUSPENDED);
        decision.setStatus(AiCodes.PENDING_REVIEW);
        decision.setReviewDeadlineAt(LocalDateTime.now().plusSeconds(AiCodes.REVIEW_TIMEOUT_SECONDS));
        decision.setUpdatedAt(LocalDateTime.now());
        decisionRepository.save(decision);
        audit(userId, "resume", decision);
        return view(decision);
    }

    @Transactional
    public AiDtos.DecisionView object(String campaignId, String decisionId, String userId, String reason) {
        CampaignEntity campaign = requireCampaignReadable(campaignId, userId);
        if (!memberRepository.existsByCampaignIdAndUserIdAndStatus(campaignId, userId, MemberStatuses.ACTIVE)) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有本战役的玩家可以提异议");
        }
        AiDecisionEntity decision = requireDecision(campaignId, decisionId);
        if (decision.getObjectionBy() != null) {
            throw new BizException(ErrorCode.AI_OBJECTION_DUPLICATED);
        }
        if (!AiCodes.EXECUTED.equals(decision.getStatus())) {
            throw new BizException(ErrorCode.AI_DECISION_STATE_INVALID, "只有已执行的决策可以提异议");
        }
        decision.setObjectionBy(userId);
        decision.setObjectedAt(LocalDateTime.now());
        decision.setObjectionReason(trimTo(reason, 500));
        decision.setUpdatedAt(LocalDateTime.now());
        decisionRepository.save(decision);
        audit(userId, "objection", decision);
        return view(decision);
    }

    @Transactional
    public AiDtos.DecisionView rollback(String campaignId, String decisionId, String userId, String reason) {
        CampaignEntity campaign = requireCampaignWritable(campaignId, userId);
        AiDecisionEntity decision = requireDecision(campaignId, decisionId);
        requireStatus(decision, AiCodes.EXECUTED);
        LocalDateTime now = LocalDateTime.now();
        decision.setStatus(AiCodes.ROLLED_BACK);
        decision.setRolledBackAt(now);
        decision.setRolledBackBy(userId);
        decision.setRollbackReason(trimTo(reason, 500));
        decision.setUpdatedAt(now);
        decisionRepository.save(decision);
        narrativeRepository.findByDecisionId(decision.getDecisionId()).ifPresent(message -> {
            message.setStatus(AiCodes.NARRATIVE_ROLLED_BACK);
            message.setUpdatedAt(now);
            narrativeRepository.save(message);
        });
        audit(userId, "rollback", decision);
        return view(decision);
    }

    // ============================================================ 叙事消息

    @Transactional
    public List<AiDtos.NarrativeView> narrative(String campaignId, String userId, boolean includeRolledBack) {
        boolean host = isCampaignHost(campaignId, userId);
        if (!host) {
            requireCampaignReadable(campaignId, userId);
        }
        List<AiNarrativeMessageEntity> messages = includeRolledBack && host
                ? narrativeRepository.findByCampaignIdOrderByCreatedAtAsc(campaignId)
                : narrativeRepository.findByCampaignIdAndStatusOrderByCreatedAtAsc(
                        campaignId, AiCodes.NARRATIVE_VISIBLE);
        Map<String, String> names = new LinkedHashMap<>();
        for (AiNarrativeMessageEntity message : messages) {
            names.computeIfAbsent(message.getCharacterId(), id ->
                    characterRepository.findById(id).map(CharacterEntity::getCharacterName).orElse(null));
        }
        return messages.stream()
                .map(message -> new AiDtos.NarrativeView(message.getMessageId(), message.getCampaignId(),
                        message.getDecisionId(), message.getCharacterId(),
                        names.get(message.getCharacterId()), message.getMessageType(),
                        message.getContent(), message.getStatus(), message.getCreatedAt()))
                .toList();
    }

    // ============================================================ 执行

    /** 校验并执行；执行失败不抛给调用方，而是把决策置「已打回」并留原因（契约 §46.4 第 6 行）。 */
    private void executeSafely(AiDecisionEntity decision, CampaignEntity campaign) {
        try {
            // F-20：执行放独立事务，内层业务服务的失败不会把外层事务标成 rollback-only。
            String ref = executeTransaction.execute(status -> execute(decision, campaign));
            decision.setExecutionRef(ref);
            decision.setExecutedAt(LocalDateTime.now());
            decision.setStatus(AiCodes.EXECUTED);
            decision.setUpdatedAt(LocalDateTime.now());
        } catch (BizException e) {
            decision.setStatus(AiCodes.REJECTED);
            decision.setFeedback(trimTo("校验 / 执行失败：" + e.getMessage(), 500));
            decision.setUpdatedAt(LocalDateTime.now());
        } catch (RuntimeException e) {
            // 内层非业务异常（如 DataIntegrityViolation）：同样落 REJECTED，不把 500 丢给主持人。
            decision.setStatus(AiCodes.REJECTED);
            decision.setFeedback(trimTo("执行异常：" + e.getClass().getSimpleName(), 500));
            decision.setUpdatedAt(LocalDateTime.now());
        }
    }

    private String execute(AiDecisionEntity decision, CampaignEntity campaign) {
        String actionType = decision.getActionType();
        if (AiCodes.NARRATIVE_ACTIONS.contains(actionType)) {
            return writeNarrative(decision);
        }
        if (AiCodes.END_TURN.equals(actionType)) {
            return "END_TURN";
        }
        if (decision.getBattleId() == null || decision.getBattleId().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "战斗外只允许台词 / 叙述 / 结束行动");
        }
        Map<String, Object> params = paramsMap(decision);
        String battleActionType = battleActionType(actionType, params);
        String campaignCharacterId = requireCampaignCharacter(decision);
        BattleDtos.BattleActionView action = battleService.executeBattleDecision(decision.getBattleId(),
                campaign.getShopId(),
                new BattleDtos.BattleActionRequest(battleActionType, campaignCharacterId,
                        intOf(params.get("row")), intOf(params.get("col")),
                        stringOf(params.get("targetCharacterId")),
                        stringOf(params.get("skillId")),
                        stringOf(params.get("characterItemId"))),
                decision.getDecisionId());
        return action.actionId();
    }

    private String battleActionType(String actionType, Map<String, Object> params) {
        return switch (actionType) {
            case AiCodes.MOVE -> BattleActionTypes.MOVE;
            case AiCodes.ATTACK -> "SKILL_DAMAGE".equals(stringOf(params.get("damageKind")))
                    ? BattleActionTypes.SKILL_DAMAGE : BattleActionTypes.WEAPON_DAMAGE;
            case AiCodes.USE_ITEM -> BattleActionTypes.ITEM_USE;
            default -> throw new BizException(ErrorCode.PARAM_INVALID, "不支持的 AI 动作：" + actionType);
        };
    }

    private String writeNarrative(AiDecisionEntity decision) {
        AiNarrativeMessageEntity message = new AiNarrativeMessageEntity();
        LocalDateTime now = LocalDateTime.now();
        message.setMessageId(UserService.newId());
        message.setCampaignId(decision.getCampaignId());
        message.setDecisionId(decision.getDecisionId());
        message.setCharacterId(decision.getCharacterId());
        message.setMessageType(decision.getActionType());
        message.setContent(decision.getDialogueText());
        message.setStatus(AiCodes.NARRATIVE_VISIBLE);
        message.setCreatedAt(now);
        message.setUpdatedAt(now);
        narrativeRepository.save(message);
        return message.getMessageId();
    }

    private String requireCampaignCharacter(AiDecisionEntity decision) {
        for (CampaignCharacterEntity row : campaignCharacterRepository
                .findByCampaignIdAndStatus(decision.getCampaignId(), CampaignCharacterStatuses.ACTIVE)) {
            if (row.getCharacterId().equals(decision.getCharacterId())) {
                return row.getCampaignCharacterId();
            }
        }
        throw new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
    }

    // ============================================================ 组装与校验

    /**
     * 本回合的合法动作清单（协议 §5；契约 §47.4 补取值范围）。
     *
     * 战斗外清单**不变**（只有 `SAY` / `NARRATE` / `END_TURN`，§46.11 第 9 条）；
     * 战斗内再给 `MOVE` / `ATTACK` / `USE_ITEM` 的真实可选范围——`[]` 的语义是
     * 「本回合该路线不可用」，不再是「项目未枚举」（§47.4）。
     */
    private List<Map<String, Object>> legalActions(String campaignId, CharacterEntity character,
                                                   BattleEntity battle) {
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(Map.of("actionType", AiCodes.SAY, "params", Map.of()));
        list.add(Map.of("actionType", AiCodes.NARRATE, "params", Map.of()));
        if (battle != null) {
            String mapId = battle.getMapId();
            String characterId = character.getCharacterId();
            List<String> targets = fightableTargets(campaignId, characterId, battle);
            list.add(Map.of("actionType", AiCodes.MOVE,
                    "params", Map.of("allowedCells", allowedMoveCells(characterId, mapId))));
            Map<String, Object> attackParams = new LinkedHashMap<>();
            attackParams.put("targets", targets);
            attackParams.put("damageKinds",
                    List.of(BattleActionTypes.WEAPON_DAMAGE, BattleActionTypes.SKILL_DAMAGE));
            attackParams.put("itemIds", snapshotBuilder.equippedWeaponItemIds(characterId));
            attackParams.put("skillIds", snapshotBuilder.equippedActiveSkillIds(characterId));
            list.add(Map.of("actionType", AiCodes.ATTACK, "params", attackParams));
            Map<String, Object> useItemParams = new LinkedHashMap<>();
            useItemParams.put("items", snapshotBuilder.heldConsumableItems(characterId));
            useItemParams.put("targets", targets);
            list.add(Map.of("actionType", AiCodes.USE_ITEM, "params", useItemParams));
        }
        list.add(Map.of("actionType", AiCodes.END_TURN, "params", Map.of()));
        return list;
    }

    /**
     * `MOVE.allowedCells`（契约 §47.4 逐条）：行动者**可见格**（§47.5，含遮挡）中同时满足
     * `passable = 1`、无其它角色占位、该格 `move_cost ≤ 当前体力`、且≠当前格。
     *
     * 当前体力读**唯一实现** `CharacterStaminaStore.of(...).current()`（数值空值按 0，批次 95 / §88.2），
     * 不在这里自己写体力 SQL。`allowedCells = []` 只会在「无可走格」时发生（§47.3 末句）。
     */
    private List<Map<String, Object>> allowedMoveCells(String characterId, String mapId) {
        if (mapId == null || mapId.isBlank()) {
            return List.of();
        }
        AiSnapshotBuilder.ActorCell actor = snapshotBuilder.actorCell(characterId, mapId);
        int stamina = staminaStore.of(characterId).current();
        Set<AiSnapshotBuilder.ActorCell> occupied = snapshotBuilder.occupiedCells(mapId, characterId);
        List<Map<String, Object>> cells = new ArrayList<>();
        for (AiSnapshotBuilder.VisibleCell cell : snapshotBuilder.visibleCells(characterId, mapId)) {
            if (cell.passable() != 1) {
                continue;
            }
            if (cell.moveCost() > stamina) {
                continue;
            }
            if (actor != null && actor.row() == cell.row() && actor.col() == cell.col()) {
                continue;
            }
            if (occupied.contains(new AiSnapshotBuilder.ActorCell(cell.row(), cell.col()))) {
                continue;
            }
            cells.add(Map.of("row", cell.row(), "col", cell.col()));
        }
        return cells;
    }

    /**
     * `ATTACK.targets` / `USE_ITEM.targets`（§47.4 + Lead 2026-10-26 裁定）：
     * **本场战斗在战参战者** ∩ `knownTargets`（可见范围内）∩ `combatStatus = FIGHTABLE`。
     *
     * 为什么要收紧到本场参战者：战役内但未参加这场的角色即便出现在 `knownTargets` 里，
     * 执行阶段也会 `40413`——把执行不了的目标给 AI 等于让协议无法实现。
     * `F-2` 的越界校验直接用同一份 `legalActions`，因此 targets 只有这一套口径。
     */
    private List<String> fightableTargets(String campaignId, String characterId, BattleEntity battle) {
        Set<String> participants = snapshotBuilder.battleParticipantCharacterIds(battle.getBattleId());
        return snapshotBuilder.knownTargets(campaignId, characterId, battle.getMapId()).stream()
                .filter(target -> CombatStatuses.FIGHTABLE.equals(target.combatStatus()))
                .filter(target -> target.characterId() != null
                        && participants.contains(target.characterId()))
                .map(AiSnapshotBuilder.KnownTarget::characterId)
                .toList();
    }

    /**
     * 传给外部 AI 的「自身属性」镜像。**数值空值一律按 0**（批次 95 / 契约 §88.2 第 7 条：
     * 给外部模型的读法要与仓内一致，不让它看到 `null` 再自己猜一个数）。
     */
    private Map<String, Object> selfAttributes(CharacterEntity character) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("strength", zero(character.getStrength()));
        values.put("constitution", zero(character.getConstitution()));
        values.put("spirit", zero(character.getSpirit()));
        values.put("agility", zero(character.getAgility()));
        values.put("charm", zero(character.getCharm()));
        values.put("healthPoint", zero(character.getHealthPoint()));
        values.put("maxHealthPoint", zero(character.getMaxHealthPoint()));
        values.put("spiritPoint", zero(character.getSpiritPoint()));
        values.put("maxSpiritPoint", zero(character.getMaxSpiritPoint()));
        values.put("staminaPoint", zero(character.getStaminaPoint()));
        values.put("maxStaminaPoint", zero(character.getMaxStaminaPoint()));
        values.put("mindPoint", zero(character.getMindPoint()));
        values.put("professionPoint", zero(character.getProfessionPoint()));
        return values;
    }

    /** 角色数值列「读出空值按 0」（批次 95 / 契约 §88.2）。 */
    private static int zero(Integer value) {
        return value == null ? 0 : value;
    }

    private Map<String, Object> paramsMap(AiDecisionEntity decision) {
        String json = decision.getActionParams();
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Object parsed = objectMapper.readValue(json, Object.class);
            if (parsed instanceof Map<?, ?> map) {
                Map<String, Object> typed = new LinkedHashMap<>();
                map.forEach((k, v) -> typed.put(String.valueOf(k), v));
                return typed;
            }
        } catch (RuntimeException ignored) {
            // 非法参数按空处理，执行阶段会给出 40000
        }
        return Map.of();
    }

    private AiDtos.DecisionView view(AiDecisionEntity decision) {
        String characterName = characterRepository.findById(decision.getCharacterId())
                .map(CharacterEntity::getCharacterName).orElse(null);
        return new AiDtos.DecisionView(decision.getDecisionId(), decision.getRequestId(),
                decision.getAttemptNo(), decision.getCampaignId(), decision.getBattleId(),
                decision.getCharacterId(), characterName, decision.getPersonaId(), decision.getRoundNo(),
                decision.getStatus(), decision.getActionType(), decision.getDialogueText(),
                decision.getReason(), decision.getFeedback(),
                decision.getAutoApproved() != null && decision.getAutoApproved() == 1,
                decision.getReviewDeadlineAt(), decision.getReviewedAt(), decision.getExecutedAt(),
                decision.getExecutionRef(), decision.getObjectionBy(), decision.getObjectionReason(),
                decision.getObjectedAt(), decision.getRolledBackAt(), decision.getRollbackReason(),
                decision.getCreatedAt());
    }

    private AiDtos.DecisionDetailView detailView(AiDecisionEntity decision) {
        List<String> types = new ArrayList<>();
        String json = decision.getRequestPayload();
        if (json != null && !json.isBlank()) {
            try {
                Object parsed = objectMapper.readValue(json, Object.class);
                if (parsed instanceof Map<?, ?> map && map.get("legalActions") instanceof List<?> actions) {
                    for (Object action : actions) {
                        if (action instanceof Map<?, ?> item && item.get("actionType") != null) {
                            types.add(String.valueOf(item.get("actionType")));
                        }
                    }
                }
            } catch (RuntimeException ignored) {
                // 详情里附件的动作清单是只读信息，解析失败就不返回
            }
        }
        return new AiDtos.DecisionDetailView(view(decision), decision.getRequestPayload(),
                decision.getResponsePayload(), types);
    }

    private void requireStatus(AiDecisionEntity decision, String status) {
        if (status.equals(decision.getStatus())) {
            return;
        }
        if (AiCodes.SUSPENDED.equals(decision.getStatus())) {
            throw new BizException(ErrorCode.AI_REVIEW_TIMEOUT);
        }
        throw new BizException(ErrorCode.AI_DECISION_STATE_INVALID,
                "决策当前状态是 " + decision.getStatus());
    }

    private AiDecisionEntity requireDecision(String campaignId, String decisionId) {
        return decisionRepository.findById(decisionId)
                .filter(decision -> decision.getCampaignId().equals(campaignId))
                .orElseThrow(() -> new BizException(ErrorCode.AI_DECISION_NOT_FOUND));
    }

    private void requireAiEnabled(String campaignId) {
        AiCampaignConfigEntity config = configRepository.findByCampaignId(campaignId).orElse(null);
        if (config == null || !Integer.valueOf(1).equals(config.getAiEnabled())) {
            throw new BizException(ErrorCode.AI_DISABLED);
        }
        if (!aiCenterClient.isConfigured()) {
            throw new BizException(ErrorCode.AI_DISABLED, "配置项 app.ai-center 未启用或未填 base-url");
        }
    }

    private void audit(String userId, String action, AiDecisionEntity decision) {
        operationLogService.record(userId, OperationLogActions.AI_DECISION_REVIEW,
                OperationLogActions.TARGET_AI_DECISION, decision.getDecisionId(),
                detail("action", action, "status", decision.getStatus(),
                        "attemptNo", decision.getAttemptNo()));
    }

    private Map<String, Object> detail(Object... pairs) {
        Map<String, Object> detail = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            detail.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return detail;
    }

    // ---------- 战役 / 身份 ----------

    private CampaignEntity requireCampaign(String campaignId) {
        return campaignRepository.findById(campaignId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_NOT_FOUND));
    }

    private CampaignEntity requireCampaignWritable(String campaignId, String userId) {
        CampaignEntity campaign = requireCampaign(campaignId);
        if (!isCampaignHost(campaignId, userId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只有该战役的店家 / 管理员可以操作 AI 托管");
        }
        return campaign;
    }

    private CampaignEntity requireCampaignReadable(String campaignId, String userId) {
        CampaignEntity campaign = requireCampaign(campaignId);
        if (isCampaignHost(campaignId, userId)
                || memberRepository.existsByCampaignIdAndUserIdAndStatus(
                        campaignId, userId, MemberStatuses.ACTIVE)) {
            return campaign;
        }
        throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);
    }

    private boolean isCampaignHost(String campaignId, String userId) {
        return campaignRepository.findById(campaignId)
                .map(campaign -> campaign.getShopId().equals(userId) || isAdmin(userId))
                .orElse(false);
    }

    private boolean isAdmin(String userId) {
        return userRepository.findById(userId)
                .map(user -> Roles.ADMIN.equals(user.getUserType()))
                .orElse(false);
    }

    private boolean isShop(String userId) {
        return userRepository.findById(userId)
                .map(UserEntity::getUserType)
                .map(type -> Roles.SHOP.equals(type) || Roles.ADMIN.equals(type))
                .orElse(false);
    }

    private boolean sameGroup(String userA, String userB) {
        UserEntity a = userRepository.findById(userA).orElse(null);
        UserEntity b = userRepository.findById(userB).orElse(null);
        return a != null && b != null && a.getGroupId() != null && a.getGroupId().equals(b.getGroupId());
    }

    // ---------- 小工具 ----------

    private static String key(String scopeType, String scopeValue) {
        return scopeType + "\u0000" + scopeValue;
    }

    private static String trimTo(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private static String stringOf(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    /** 把任意对象当 JSON 对象读（非对象 → 空表）；回执 `params` 的预校验与后续组装共用。 */
    private static Map<String, Object> typedMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> typed = new LinkedHashMap<>();
        map.forEach((mapKey, mapValue) -> typed.put(String.valueOf(mapKey), mapValue));
        return typed;
    }

    /**
     * **宽松整数解析**（只给回执 `params` 预校验用）：整数值的 `Number`（含 `5.0`）与数字字符串
     * 都接受，解析不出整数返回 `null`——调用方据此报「回执 params 越界」`50202`。
     *
     * 与 {@link #intOf} 的区别：这里**不抛** `40000`。回执不合法属于 AI 中心的错（`50202`），
     * 不是调用方的参数错。
     */
    private static Integer integerOrNull(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            double numeric = number.doubleValue();
            if (Double.isInfinite(numeric) || numeric != Math.rint(numeric)) {
                return null;
            }
            return (int) numeric;
        }
        if (value instanceof String text) {
            try {
                return Integer.valueOf(text.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /** `allowedCells` 里是否有 `[row, col]`（契约 §47.3 的 MOVE 判据）。 */
    private static boolean containsCell(Object cells, int row, int col) {
        if (!(cells instanceof List<?> list)) {
            return false;
        }
        for (Object cell : list) {
            if (cell instanceof Map<?, ?> map
                    && Integer.valueOf(row).equals(integerOrNull(map.get("row")))
                    && Integer.valueOf(col).equals(integerOrNull(map.get("col")))) {
                return true;
            }
        }
        return false;
    }

    /** 字符数组（`targets` / `damageKinds` / `itemIds` / `skillIds`）里是否有这个值。 */
    private static boolean containsText(Object values, String wanted) {
        if (wanted == null || !(values instanceof List<?> list)) {
            return false;
        }
        for (Object value : list) {
            if (wanted.equals(stringOf(value))) {
                return true;
            }
        }
        return false;
    }

    /** `USE_ITEM.items` 里是否有该 `characterItemId`。 */
    private static boolean containsItemId(Object items, String characterItemId) {
        if (characterItemId == null || !(items instanceof List<?> list)) {
            return false;
        }
        for (Object item : list) {
            if (item instanceof Map<?, ?> map
                    && characterItemId.equals(stringOf(map.get("characterItemId")))) {
                return true;
            }
        }
        return false;
    }

    private static Integer intOf(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "动作参数里的数字格式不对：" + value);
        }
    }
}

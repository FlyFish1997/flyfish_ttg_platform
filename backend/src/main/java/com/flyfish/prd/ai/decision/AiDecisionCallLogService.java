package com.flyfish.prd.ai.decision;

import com.flyfish.prd.ai.AiActionCallEntity;
import com.flyfish.prd.ai.AiActionCallRepository;
import com.flyfish.prd.ai.AiActionCallStatuses;
import com.flyfish.prd.user.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * AI 行动调用留痕写入（PRD-10）：每次 HTTP 请求尝试一行；降级时清除角色托管与写失败结果在同一事务。
 */
@Service
public class AiDecisionCallLogService {

    private final AiActionCallRepository repository;
    private final JdbcTemplate jdbc;

    public AiDecisionCallLogService(AiActionCallRepository repository, JdbcTemplate jdbc) {
        this.repository = repository;
        this.jdbc = jdbc;
    }

    public record CallLogView(String callId, String requestId, String campaignId, String campaignCharacterId,
                              String characterId, String personaId, Integer roundNo, Integer stepNo, Integer attemptNo,
                              String toolName, String toolArguments, String status, String rejectReason,
                              String actionId, String failureReason, Integer durationMs,
                              LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    @Transactional
    public void start(String callId, String requestId, String campaignId, String campaignCharacterId,
                      String characterId, String personaId, int roundNo, int stepNo, int attemptNo) {
        LocalDateTime now = LocalDateTime.now();
        AiActionCallEntity row = new AiActionCallEntity();
        row.setCallId(callId);
        row.setRequestId(requestId);
        row.setCampaignId(campaignId);
        row.setCampaignCharacterId(campaignCharacterId);
        row.setCharacterId(characterId);
        row.setPersonaId(truncate(personaId, 32));
        row.setRoundNo(roundNo);
        row.setStepNo(stepNo);
        row.setAttemptNo(attemptNo);
        row.setStatus(AiActionCallStatuses.REQUESTING);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        repository.save(row);
    }

    @Transactional
    public void executed(String callId, String toolName, String toolArguments, String actionId, long durationMs) {
        AiActionCallEntity row = require(callId);
        row.setToolName(truncate(toolName, 64));
        row.setToolArguments(truncate(toolArguments, 4000));
        row.setStatus(AiActionCallStatuses.EXECUTED);
        row.setActionId(actionId);
        row.setDurationMs(clampDuration(durationMs));
        row.setUpdatedAt(LocalDateTime.now());
        repository.save(row);
    }

    @Transactional
    public void rejected(String callId, String toolName, String toolArguments, String reason, long durationMs) {
        AiActionCallEntity row = require(callId);
        row.setToolName(truncate(toolName, 64));
        row.setToolArguments(truncate(toolArguments, 4000));
        row.setStatus(AiActionCallStatuses.REJECTED);
        row.setRejectReason(truncate(reason, 500));
        row.setDurationMs(clampDuration(durationMs));
        row.setUpdatedAt(LocalDateTime.now());
        repository.save(row);
    }

    @Transactional
    public void failed(String callId, String toolName, String toolArguments, String failureReason, long durationMs) {
        AiActionCallEntity row = require(callId);
        row.setToolName(truncate(toolName, 64));
        row.setToolArguments(truncate(toolArguments, 4000));
        row.setStatus(AiActionCallStatuses.FAILED);
        row.setFailureReason(truncate(failureReason, 1000));
        row.setDurationMs(clampDuration(durationMs));
        row.setUpdatedAt(LocalDateTime.now());
        repository.save(row);
    }

    @Transactional
    public void abandoned(String callId, String toolName, String toolArguments, String reason, long durationMs) {
        AiActionCallEntity row = require(callId);
        row.setToolName(truncate(toolName, 64));
        row.setToolArguments(truncate(toolArguments, 4000));
        row.setStatus(AiActionCallStatuses.ABANDONED);
        row.setFailureReason(truncate(reason, 1000));
        row.setDurationMs(clampDuration(durationMs));
        row.setUpdatedAt(LocalDateTime.now());
        repository.save(row);
    }

    /** 远端 / 模型失败降级：最后尝试置 FAILED、写失败原因，并清除该角色在本战役的托管。 */
    @Transactional
    public void degradeFailedCall(String callId, String campaignId, String campaignCharacterId,
                                  String toolName, String toolArguments, String failureReason, long durationMs) {
        AiActionCallEntity row = require(callId);
        row.setToolName(truncate(toolName, 64));
        row.setToolArguments(truncate(toolArguments, 4000));
        row.setStatus(AiActionCallStatuses.FAILED);
        row.setFailureReason(truncate(failureReason, 1000));
        row.setDurationMs(clampDuration(durationMs));
        row.setUpdatedAt(LocalDateTime.now());
        repository.save(row);
        clearHosting(campaignId, campaignCharacterId);
    }

    /** 同一步第 3 次仍非法：最后尝试置 FAILED，保留拒绝原因与失败类别，并清除托管。 */
    @Transactional
    public void degradeIllegalAttempt(String callId, String campaignId, String campaignCharacterId,
                                      String toolName, String toolArguments, String rejectReason,
                                      String failureReason, long durationMs) {
        AiActionCallEntity row = require(callId);
        row.setToolName(truncate(toolName, 64));
        row.setToolArguments(truncate(toolArguments, 4000));
        row.setStatus(AiActionCallStatuses.FAILED);
        row.setRejectReason(truncate(rejectReason, 500));
        row.setFailureReason(truncate(failureReason, 1000));
        row.setDurationMs(clampDuration(durationMs));
        row.setUpdatedAt(LocalDateTime.now());
        repository.save(row);
        clearHosting(campaignId, campaignCharacterId);
    }

    /** 连续成功达到 20 个非 end_turn 动作：在最后一条已执行留痕上补记失败原因，并清除托管。 */
    @Transactional
    public void degradeExecutedLimit(String callId, String campaignId, String campaignCharacterId, String failureReason) {
        AiActionCallEntity row = require(callId);
        row.setFailureReason(truncate(failureReason, 1000));
        row.setUpdatedAt(LocalDateTime.now());
        repository.save(row);
        clearHosting(campaignId, campaignCharacterId);
    }

    private void clearHosting(String campaignId, String campaignCharacterId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("update public.t_campaign_character set ai_hosted = 0, updated_at = ?"
                        + " where campaign_id = ? and campaign_character_id = ? and ai_hosted = 1",
                now, campaignId, campaignCharacterId);
    }

    @Transactional(readOnly = true)
    public List<CallLogView> list(String campaignId) {
        return repository.findByCampaignIdOrderByCreatedAtAsc(campaignId).stream()
                .map(row -> new CallLogView(row.getCallId(), row.getRequestId(), row.getCampaignId(),
                        row.getCampaignCharacterId(), row.getCharacterId(), row.getPersonaId(),
                        row.getRoundNo(), row.getStepNo(), row.getAttemptNo(), row.getToolName(),
                        row.getToolArguments(), row.getStatus(), row.getRejectReason(), row.getActionId(),
                        row.getFailureReason(), row.getDurationMs(), row.getCreatedAt(), row.getUpdatedAt()))
                .toList();
    }

    private AiActionCallEntity require(String callId) {
        return repository.findById(callId).orElseThrow(() -> new IllegalStateException("AI 调用留痕不存在：" + callId));
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private static Integer clampDuration(long durationMs) {
        if (durationMs < 0) {
            return 0;
        }
        return durationMs > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) durationMs;
    }

    public static String newCallId() {
        return UserService.newId();
    }
}

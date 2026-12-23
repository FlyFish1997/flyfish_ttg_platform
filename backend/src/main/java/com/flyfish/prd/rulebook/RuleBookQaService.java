package com.flyfish.prd.rulebook;

import com.flyfish.prd.aicenter.AiRuleQaClient;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 业务规则书语义问答编排（只读）。真源：{@code flyfish_ttg_aicenter/docs/规则问答协议.md} §7。
 *
 * <p>流程：校验问题 → PRD 本地检索切片 → 无候选直接 NO_EVIDENCE（不调远端）→ 否则请求 AI 中心 →
 * 对模型输出做引用 / 候选校验与库内元数据映射。远端调用失败、响应非法、引用越界或本地检索异常
 * 一律降级为 {@code DEGRADED} + 固定提示 + 既有 {@link RuleBookService#search(String)} 的派生关键词结果，
 * 不向调用方抛出 5xx。本服务不记录问题原文、回答或切片正文。
 */
@Service
public class RuleBookQaService {

    public static final String MODE_ANSWERED = "ANSWERED";
    public static final String MODE_NO_EVIDENCE = "NO_EVIDENCE";
    public static final String MODE_DEGRADED = "DEGRADED";

    public static final String REASON_NOT_CONFIGURED = "NOT_CONFIGURED";
    public static final String REASON_TIMEOUT = "TIMEOUT";
    public static final String REASON_MODEL_ERROR = "MODEL_ERROR";

    public static final int MAX_QUESTION_LENGTH = 500;

    private final RuleBookService ruleBookService;
    private final RuleQaRetrievalService retrievalService;
    private final AiRuleQaClient aiRuleQaClient;

    public RuleBookQaService(RuleBookService ruleBookService,
                             RuleQaRetrievalService retrievalService,
                             AiRuleQaClient aiRuleQaClient) {
        this.ruleBookService = ruleBookService;
        this.retrievalService = retrievalService;
        this.aiRuleQaClient = aiRuleQaClient;
    }

    /**
     * 回答一个自然语言问题。参数不合法抛 {@code 40000}；其余任何运行时失败都转成降级响应。
     */
    public RuleBookDtos.RuleQaResponse qa(RuleBookDtos.RuleQaRequest request) {
        String raw = request == null ? null : request.question();
        String question = raw == null ? "" : raw.strip();
        if (question.isEmpty() || question.length() > MAX_QUESTION_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID, "question 去首尾空白后长度必须为 1..500 字符");
        }
        try {
            return execute(question);
        } catch (RuntimeException e) {
            // 兜底：编排过程中的任何意外都不得让语义问答接口向界面抛 5xx。
            return degraded(question, REASON_MODEL_ERROR);
        }
    }

    private RuleBookDtos.RuleQaResponse execute(String question) {
        RuleQaRetrievalService.RetrievalSnapshot snapshot;
        try {
            snapshot = retrievalService.retrieve(question);
        } catch (RuntimeException e) {
            // 本地检索异常同样走降级；降级检索仍从原问题派生关键词。
            return degraded(question, REASON_MODEL_ERROR);
        }
        if (snapshot == null || snapshot.result() == null || snapshot.result().hits().isEmpty()) {
            return new RuleBookDtos.RuleQaResponse(question, MODE_NO_EVIDENCE, "",
                    List.of(), List.of(), null, null, null);
        }

        RuleQaRetriever.Result result = snapshot.result();
        AiRuleQaClient.CallRequest callRequest = new AiRuleQaClient.CallRequest(
                question,
                new AiRuleQaClient.Book(snapshot.ruleBookId(), snapshot.bookName(), snapshot.edition()),
                result.hits().stream().map(scored -> toClientChunk(scored.chunk())).toList());

        AiRuleQaClient.CallResult call;
        try {
            call = aiRuleQaClient.ask(callRequest);
        } catch (RuntimeException e) {
            return degraded(question, REASON_MODEL_ERROR);
        }
        if (call == null) {
            return degraded(question, REASON_MODEL_ERROR);
        }
        if (!call.success()) {
            return degraded(question, reasonOf(call.outcome()));
        }

        Map<String, RuleQaRetriever.ChapterCandidate> candidatesById = new LinkedHashMap<>();
        for (RuleQaRetriever.ChapterCandidate candidate : result.candidates()) {
            candidatesById.putIfAbsent(candidate.ruleChapterId(), candidate);
        }
        Set<String> requestedChapterIds = new LinkedHashSet<>();
        for (RuleQaRetriever.ScoredChunk hit : result.hits()) {
            requestedChapterIds.add(hit.chunk().ruleChapterId());
        }

        if (call.answerable()) {
            String answer = call.answer();
            List<String> citationIds = call.citations();
            if (answer == null || answer.isBlank() || citationIds == null || citationIds.isEmpty()
                    || !requestedChapterIds.containsAll(citationIds)) {
                return degraded(question, REASON_MODEL_ERROR);
            }
            List<RuleBookDtos.RuleQaCitation> citations = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (String chapterId : citationIds) {
                if (chapterId == null || !seen.add(chapterId)) {
                    continue;
                }
                RuleQaRetriever.ChapterCandidate candidate = candidatesById.get(chapterId);
                if (candidate == null) {
                    return degraded(question, REASON_MODEL_ERROR);
                }
                citations.add(toCitation(candidate));
            }
            if (citations.isEmpty()) {
                return degraded(question, REASON_MODEL_ERROR);
            }
            return new RuleBookDtos.RuleQaResponse(question, MODE_ANSWERED, answer,
                    List.copyOf(citations), List.of(), null, null, null);
        }

        // answerable=false：忽略模型的解释文本与 citations，只映射候选章节。
        List<String> modelCandidateIds = call.candidateChapterIds();
        if (modelCandidateIds == null) {
            modelCandidateIds = List.of();
        }
        Set<String> selectedChapterIds = new LinkedHashSet<>();
        if (modelCandidateIds.isEmpty()) {
            selectedChapterIds.addAll(candidatesById.keySet());
        } else {
            if (!requestedChapterIds.containsAll(modelCandidateIds)) {
                return degraded(question, REASON_MODEL_ERROR);
            }
            for (String chapterId : modelCandidateIds) {
                if (chapterId == null) {
                    return degraded(question, REASON_MODEL_ERROR);
                }
                selectedChapterIds.add(chapterId);
            }
        }
        List<RuleBookDtos.RuleQaCitation> candidateChapters = new ArrayList<>();
        // 顺序固定按本地章节最佳检索得分降序（result.candidates 已是该顺序），不跟随模型 ID 顺序。
        for (RuleQaRetriever.ChapterCandidate candidate : result.candidates()) {
            if (selectedChapterIds.contains(candidate.ruleChapterId())) {
                candidateChapters.add(toCitation(candidate));
            }
        }
        if (candidateChapters.isEmpty() && !selectedChapterIds.isEmpty()) {
            return degraded(question, REASON_MODEL_ERROR);
        }
        return new RuleBookDtos.RuleQaResponse(question, MODE_NO_EVIDENCE, "",
                List.of(), List.copyOf(candidateChapters), null, null, null);
    }

    private RuleBookDtos.RuleQaResponse degraded(String question, String reason) {
        RuleBookDtos.RuleBookSearchResult search;
        try {
            search = RuleQaKeywordDeriver.search(ruleBookService, question);
        } catch (RuntimeException e) {
            search = emptySearch(safeKeyword(question));
        }
        if (search == null) {
            search = emptySearch(safeKeyword(question));
        }
        return new RuleBookDtos.RuleQaResponse(question, MODE_DEGRADED, "",
                List.of(), List.of(), reason, degradeMessage(reason), search);
    }

    private static RuleBookDtos.RuleBookSearchResult emptySearch(String keyword) {
        List<String> terms = keyword.isBlank() ? List.of() : List.of(keyword.split("\\s+"));
        return new RuleBookDtos.RuleBookSearchResult(keyword, terms, 0, List.of());
    }

    private static String safeKeyword(String question) {
        String normalized = question == null ? ""
                : question.replace('\u3000', ' ').replace('\u00A0', ' ').strip();
        if (normalized.isEmpty()) {
            normalized = "规则";
        }
        if (normalized.length() > RuleBookService.MAX_KEYWORD_LENGTH) {
            int end = RuleBookService.MAX_KEYWORD_LENGTH;
            if (end > 0 && Character.isHighSurrogate(normalized.charAt(end - 1))) {
                end--;
            }
            normalized = normalized.substring(0, end).strip();
            if (normalized.isEmpty()) {
                normalized = "规则";
            }
        }
        return normalized;
    }

    private static String reasonOf(AiRuleQaClient.Outcome outcome) {
        if (outcome == AiRuleQaClient.Outcome.NOT_CONFIGURED) {
            return REASON_NOT_CONFIGURED;
        }
        if (outcome == AiRuleQaClient.Outcome.TIMEOUT) {
            return REASON_TIMEOUT;
        }
        return REASON_MODEL_ERROR;
    }

    /** 协议 §7 固定文案，逐字保持一致。 */
    static String degradeMessage(String reason) {
        if (REASON_NOT_CONFIGURED.equals(reason)) {
            return "AI 中心规则问答模型尚未配置，已切换为关键词检索。";
        }
        if (REASON_TIMEOUT.equals(reason)) {
            return "AI 问答超时，已切换为关键词检索。";
        }
        return "AI 问答暂不可用，已切换为关键词检索。";
    }

    private static AiRuleQaClient.Chunk toClientChunk(RuleQaRetriever.Chunk chunk) {
        return new AiRuleQaClient.Chunk(
                chunk.chunkId(), chunk.ruleChapterId(), chunk.chapterNo(), chunk.chapterTitle(),
                chunk.volumeNo(), chunk.volumeTitle(), chunk.text());
    }

    private static RuleBookDtos.RuleQaCitation toCitation(RuleQaRetriever.ChapterCandidate candidate) {
        return new RuleBookDtos.RuleQaCitation(
                candidate.ruleChapterId(), candidate.chapterNo(), candidate.title(),
                candidate.volumeId(), candidate.volumeNo(), candidate.volumeTitle(), candidate.excerpt());
    }
}

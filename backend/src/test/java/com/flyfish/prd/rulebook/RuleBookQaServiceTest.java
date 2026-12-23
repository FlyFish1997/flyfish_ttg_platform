package com.flyfish.prd.rulebook;

import com.flyfish.prd.aicenter.AiRuleQaClient;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 语义问答编排的本地异常降级单元测试：本地检索抛异常时不调用远端，
 * 仍以原问题派生关键词调用既有 search；即使降级检索本身也失败，也返回合法响应而非 5xx。
 */
class RuleBookQaServiceTest {

    private static final String QUESTION = "角色死亡后，他身上的装备会去哪里？";
    private static final String MSG_MODEL_ERROR = "AI 问答暂不可用，已切换为关键词检索。";

    @Test
    void localRetrievalFailureDegradesAndDerivesKeywordFromOriginalQuestion() {
        RuleBookService ruleBookService = mock(RuleBookService.class);
        RuleQaRetrievalService retrievalService = mock(RuleQaRetrievalService.class);
        AiRuleQaClient aiRuleQaClient = mock(AiRuleQaClient.class);
        when(retrievalService.retrieve(anyString())).thenThrow(new RuntimeException("数据库暂不可用"));
        when(ruleBookService.search(anyString())).thenAnswer(invocation -> {
            String keyword = invocation.getArgument(0);
            RuleBookDtos.RuleBookSearchHit hit = new RuleBookDtos.RuleBookSearchHit(
                    "RB-06-05", "第五章", "生命归零、鬼魂态与复活",
                    "RB-06", "第六卷", "战斗与行动", false, "命中片段");
            return new RuleBookDtos.RuleBookSearchResult(keyword, List.of(keyword.split("\\s+")), 1, List.of(hit));
        });

        RuleBookQaService service = new RuleBookQaService(ruleBookService, retrievalService, aiRuleQaClient);
        RuleBookDtos.RuleQaResponse response = service.qa(new RuleBookDtos.RuleQaRequest("  " + QUESTION + "  "));

        assertThat(response.question()).isEqualTo(QUESTION);
        assertThat(response.mode()).isEqualTo("DEGRADED");
        assertThat(response.answer()).isEqualTo("");
        assertThat(response.citations()).isEmpty();
        assertThat(response.candidateChapters()).isEmpty();
        assertThat(response.degradeReason()).isEqualTo("MODEL_ERROR");
        assertThat(response.degradeMessage()).isEqualTo(MSG_MODEL_ERROR);
        assertThat(response.search()).isNotNull();
        assertThat(response.search().keyword()).isNotBlank();
        assertThat(response.search().keyword().length()).isLessThanOrEqualTo(100);
        assertThat(response.search().total()).isEqualTo(1);
        assertThat(response.search().hits()).hasSize(1);

        ArgumentCaptor<String> keywords = ArgumentCaptor.forClass(String.class);
        verify(ruleBookService, atLeastOnce()).search(keywords.capture());
        assertThat(keywords.getAllValues().get(0)).as("优先尝试原问题").isEqualTo(QUESTION);
        assertThat(keywords.getAllValues()).allSatisfy(keyword -> {
            assertThat(keyword).isNotBlank();
            assertThat(keyword.length()).isLessThanOrEqualTo(100);
        });
        verifyNoInteractions(aiRuleQaClient);
    }

    @Test
    void fallbackSearchFailureStillReturnsValidDegradedShapeWithoutThrowing() {
        RuleBookService ruleBookService = mock(RuleBookService.class);
        RuleQaRetrievalService retrievalService = mock(RuleQaRetrievalService.class);
        AiRuleQaClient aiRuleQaClient = mock(AiRuleQaClient.class);
        when(retrievalService.retrieve(anyString())).thenThrow(new RuntimeException("本地检索异常"));
        when(ruleBookService.search(anyString())).thenThrow(new RuntimeException("关键词检索异常"));

        RuleBookQaService service = new RuleBookQaService(ruleBookService, retrievalService, aiRuleQaClient);
        RuleBookDtos.RuleQaResponse response = service.qa(new RuleBookDtos.RuleQaRequest(QUESTION));

        assertThat(response.mode()).isEqualTo("DEGRADED");
        assertThat(response.degradeReason()).isEqualTo("MODEL_ERROR");
        assertThat(response.degradeMessage()).isEqualTo(MSG_MODEL_ERROR);
        assertThat(response.search()).isNotNull();
        assertThat(response.search().keyword()).isNotBlank();
        assertThat(response.search().keyword().length()).isLessThanOrEqualTo(100);
        assertThat(response.search().terms()).containsExactly(response.search().keyword().split("\\s+"));
        assertThat(response.search().total()).isZero();
        assertThat(response.search().hits()).isEmpty();
        verifyNoInteractions(aiRuleQaClient);
    }
}

package com.flyfish.prd;

import com.flyfish.prd.rulebook.RuleBookDtos;
import com.flyfish.prd.rulebook.RuleQaRetriever;
import com.flyfish.prd.rulebook.RuleQaRetriever.ChapterCandidate;
import com.flyfish.prd.rulebook.RuleQaRetriever.Chunk;
import com.flyfish.prd.rulebook.RuleQaRetriever.ScoredChunk;
import com.flyfish.prd.rulebook.RuleQaRetriever.SourceChapter;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 规则问答本地检索（协议 §8）的纯函数测试：直接读取真实内置规则书 {@code rulebook/rulebook.json}，
 * 不启动 Spring、不调用外部模型。
 */
class RuleQaRetrievalTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private record EvalCase(String question, String expectedChapterId) {
    }

    @Test
    void chunksStayWithinChapterRespectLimitAndKeepOriginalBody() throws Exception {
        RuleBookDtos.SeedBook seed = seedBook();
        Map<String, SourceChapter> sourceById = sourcesById(seed);
        RuleQaRetriever retriever = new RuleQaRetriever(new ArrayList<>(sourceById.values()));

        assertThat(retriever.chunks()).isNotEmpty();
        Set<String> chunkIds = new HashSet<>();
        for (Chunk chunk : retriever.chunks()) {
            assertThat(chunk.chunkId()).isNotBlank();
            assertThat(chunk.chunkId().length()).isBetween(1, 80);
            assertThat(chunkIds.add(chunk.chunkId())).as("chunkId 必须唯一：%s", chunk.chunkId()).isTrue();

            SourceChapter source = sourceById.get(chunk.ruleChapterId());
            assertThat(source).as("切片必须属于真实章节 %s", chunk.ruleChapterId()).isNotNull();
            assertThat(chunk.chapterNo()).isEqualTo(source.chapterNo());
            assertThat(chunk.chapterTitle()).isEqualTo(source.title());
            assertThat(chunk.volumeId()).isEqualTo(source.volumeId());
            assertThat(chunk.volumeNo()).isEqualTo(source.volumeNo());
            assertThat(chunk.volumeTitle()).isEqualTo(source.volumeTitle());

            assertThat(chunk.text()).isNotBlank();
            assertThat(chunk.text().length()).as("单条切片不超过 480 字符：%s", chunk.chunkId())
                    .isLessThanOrEqualTo(RuleQaRetriever.MAX_CHUNK_LENGTH);
            assertThat(chunk.body()).isNotBlank();
            assertThat(chunk.text()).contains(chunk.body()).contains(chunk.chapterTitle());
            if (!chunk.heading().isBlank()) {
                assertThat(chunk.text()).contains(chunk.heading());
            }
            String normalizedContent = source.content().replace("\r\n", "\n").replace('\r', '\n');
            assertThat(normalizedContent)
                    .as("切片正文必须是本意的连续子串（不改写、不跨章）：%s", chunk.chunkId())
                    .contains(chunk.body());
        }
    }

    @Test
    void evaluationSetHitsAtLeastEightyPercentAndCoversSixVolumes() throws Exception {
        RuleBookDtos.SeedBook seed = seedBook();
        RuleQaRetriever retriever = new RuleQaRetriever(new ArrayList<>(sourcesById(seed).values()));

        Set<String> chapterTitles = new HashSet<>();
        Map<String, String> volumeByChapter = new HashMap<>();
        for (RuleBookDtos.SeedVolume volume : seed.volumes()) {
            for (RuleBookDtos.SeedChapter chapter : volume.chapters()) {
                chapterTitles.add(chapter.title());
                volumeByChapter.put(chapter.ruleChapterId(), volume.ruleChapterId());
            }
        }

        List<EvalCase> evalCases = List.of(
                new EvalCase("店家账号可以自己注册吗？", "RB-01-03"),
                new EvalCase("AI 给出的决策默认需要主持人审核吗？", "RB-01-04"),
                new EvalCase("把剧本分享给另一位店家需要对方同意吗？", "RB-02-04"),
                new EvalCase("角色卡在什么时机检查是否命中剧本禁用清单？", "RB-02-06"),
                new EvalCase("角色升级以后会发放多少未分配属性点？", "RB-03-04"),
                new EvalCase("固定物建筑会进入行动顺序或者能说话吗？", "RB-03-07"),
                new EvalCase("角色一共有几个装备槽，可以同时拿两把武器吗？", "RB-04-02"),
                new EvalCase("更换已装备的背包时，新背包比旧背包小可以吗？", "RB-04-03"),
                new EvalCase("玩家之间买卖东西为什么只能用仓库里的货币？", "RB-04-05"),
                new EvalCase("主动技能施放前要满足哪些消耗和冷却条件？", "RB-05-02"),
                new EvalCase("持续性的增减益效果是按什么时间单位计算剩余回合的？", "RB-05-04"),
                new EvalCase("回合结束时体力和行动点会自动回满吗？", "RB-06-01"),
                new EvalCase("地图上两个格子之间的距离怎么计算？", "RB-06-03"),
                new EvalCase("角色生命值归零后还能做哪些行动，怎么复活？", "RB-06-05"),
                new EvalCase("战役建立之后再修改剧本，会同步到已经开始的战役里吗？", "RB-07-02"),
                new EvalCase("玩家能不能看到其他玩家的角色视野？迷雾分为哪几种状态？", "RB-07-04"),
                new EvalCase("格类型的默认体力消耗和职业经验曲线由谁维护？", "RB-08-01"));

        assertThat(evalCases.size()).isGreaterThanOrEqualTo(12);
        Set<String> coveredVolumes = new LinkedHashSet<>();
        int hitCount = 0;
        for (EvalCase evalCase : evalCases) {
            assertThat(evalCase.question().length()).isBetween(1, 500);
            assertThat(chapterTitles).as("评测问题不得直接复制章节标题作为整句").doesNotContain(evalCase.question().strip());

            RuleQaRetriever.Result result = retriever.retrieve(evalCase.question());
            assertThat(result.hits().size()).isLessThanOrEqualTo(RuleQaRetriever.TOP_K);
            Map<String, Integer> perChapter = new HashMap<>();
            List<String> hitChapters = new ArrayList<>();
            double previousScore = Double.POSITIVE_INFINITY;
            Chunk previousChunk = null;
            for (ScoredChunk hit : result.hits()) {
                assertThat(hit.score()).isGreaterThan(0.0);
                assertThat(hit.score()).isLessThanOrEqualTo(previousScore);
                if (previousChunk != null && Double.compare(hit.score(), previousScore) == 0) {
                    boolean inDirectoryOrder = hit.chunk().chapterOrder() > previousChunk.chapterOrder()
                            || (hit.chunk().chapterOrder() == previousChunk.chapterOrder()
                            && hit.chunk().chunkOrder() > previousChunk.chunkOrder());
                    assertThat(inDirectoryOrder).as("同分按目录顺序稳定排序").isTrue();
                }
                previousScore = hit.score();
                previousChunk = hit.chunk();

                String chapterId = hit.chunk().ruleChapterId();
                hitChapters.add(chapterId);
                int count = perChapter.merge(chapterId, 1, Integer::sum);
                assertThat(count).as("同一章最多 2 条：%s", chapterId).isLessThanOrEqualTo(2);
            }

            List<String> candidateIds = result.candidates().stream().map(ChapterCandidate::ruleChapterId).toList();
            assertThat(candidateIds).doesNotHaveDuplicates();
            assertThat(candidateIds).containsExactlyElementsOf(new ArrayList<>(new LinkedHashSet<>(hitChapters)));
            Map<String, String> firstExcerpt = new LinkedHashMap<>();
            for (ScoredChunk hit : result.hits()) {
                firstExcerpt.putIfAbsent(hit.chunk().ruleChapterId(), hit.chunk().text());
            }
            for (ChapterCandidate candidate : result.candidates()) {
                assertThat(candidate.ruleChapterId()).isNotBlank();
                assertThat(candidate.chapterNo()).isNotBlank();
                assertThat(candidate.title()).isNotBlank();
                assertThat(candidate.volumeId()).isNotBlank();
                assertThat(candidate.volumeNo()).isNotBlank();
                assertThat(candidate.volumeTitle()).isNotBlank();
                assertThat(candidate.excerpt()).isNotBlank().isEqualTo(firstExcerpt.get(candidate.ruleChapterId()));
            }

            if (hitChapters.contains(evalCase.expectedChapterId())) {
                hitCount++;
                coveredVolumes.add(volumeByChapter.get(evalCase.expectedChapterId()));
            }
        }

        assertThat(coveredVolumes.size()).as("评测集覆盖卷数").isGreaterThanOrEqualTo(6);
        int minimumHits = (int) Math.ceil(evalCases.size() * 0.8);
        assertThat(hitCount).as("Top-8 切片所属章节命中率 %d/%d", hitCount, evalCases.size())
                .isGreaterThanOrEqualTo(minimumHits);
    }

    @Test
    void capsPerChapterAndKeepsTieOrderByDirectoryOrder() {
        String longParagraph = "独特" + "规则内容".repeat(80) + "。";
        String chapterAContent = String.join("\n\n",
                longParagraph, longParagraph, longParagraph, longParagraph);
        SourceChapter chapterA = new SourceChapter("A", "第一章", "甲章", "V1", "第一卷", "测试卷", chapterAContent);
        SourceChapter chapterB = new SourceChapter("B", "第二章", "乙章", "V1", "第一卷", "测试卷", longParagraph);
        RuleQaRetriever cappedRetriever = new RuleQaRetriever(List.of(chapterA, chapterB));

        RuleQaRetriever.Result capped = cappedRetriever.retrieve("独特");
        assertThat(capped.hits()).hasSize(3);
        Map<String, Integer> perChapter = new HashMap<>();
        for (ScoredChunk hit : capped.hits()) {
            perChapter.merge(hit.chunk().ruleChapterId(), 1, Integer::sum);
        }
        assertThat(perChapter.get("A")).as("同一章最多 2 条").isEqualTo(2);
        assertThat(perChapter.get("B")).isEqualTo(1);
        assertThat(capped.candidates()).extracting(ChapterCandidate::ruleChapterId).containsExactly("A", "B");

        SourceChapter tieA = new SourceChapter("A", "第一章", "甲", "V1", "第一卷", "测试卷", "共同词出现。");
        SourceChapter tieB = new SourceChapter("B", "第二章", "乙", "V1", "第一卷", "测试卷", "共同词出现。");
        RuleQaRetriever tieRetriever = new RuleQaRetriever(List.of(tieA, tieB));
        RuleQaRetriever.Result tie = tieRetriever.retrieve("共同");
        assertThat(tie.hits()).hasSize(2);
        assertThat(tie.hits().get(0).score()).isEqualTo(tie.hits().get(1).score());
        assertThat(tie.hits().get(0).chunk().ruleChapterId()).isEqualTo("A");
        assertThat(tie.hits().get(1).chunk().ruleChapterId()).isEqualTo("B");
    }

    @Test
    void tokenizerEmitsCjkBigramsAndLowercaseAsciiAlnumTokens() {
        assertThat(RuleQaRetriever.tokenize("角色，AI 1D20！")).containsExactly("角色", "ai", "1d20");
        assertThat(RuleQaRetriever.tokenize("托管测试")).containsExactly("托管", "管测", "测试");
        assertThat(RuleQaRetriever.tokenize("单")).isEmpty();
        assertThat(RuleQaRetriever.tokenize("")).isEmpty();
        assertThat(RuleQaRetriever.tokenize(null)).isEmpty();
        RuleQaRetriever.Result empty = new RuleQaRetriever(List.of()).retrieve("AI 托管");
        assertThat(empty.hits()).isEmpty();
        assertThat(empty.candidates()).isEmpty();
    }

    private static RuleBookDtos.SeedBook seedBook() throws Exception {
        try (InputStream in = new ClassPathResource("rulebook/rulebook.json").getInputStream()) {
            return MAPPER.readValue(in, RuleBookDtos.SeedBook.class);
        }
    }

    private static Map<String, SourceChapter> sourcesById(RuleBookDtos.SeedBook seed) {
        Map<String, SourceChapter> byId = new LinkedHashMap<>();
        for (RuleBookDtos.SeedVolume volume : seed.volumes()) {
            for (RuleBookDtos.SeedChapter chapter : volume.chapters()) {
                byId.put(chapter.ruleChapterId(), new SourceChapter(
                        chapter.ruleChapterId(), chapter.chapterNo(), chapter.title(),
                        volume.ruleChapterId(), volume.chapterNo(), volume.title(), chapter.content()));
            }
        }
        return byId;
    }
}

package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 23（D37，契约 §30.3）——**摘章节的两条新规则**：
 *
 * 1. 所属剧本状态为「已发布」或「已归档」→ `40902`（Q-57 的答案；只看**剧本**状态，
 *    不看章节自身状态）。「已归档」是批次 24 收尾（2026-10-19 用户拍板）补上的；
 * 2. 草稿剧本摘掉一章后，同剧本其余章节按原序号升序**重排为连续 1..n**
 *    （只改 `chapter_no`；章节 id / 内容 / 归属不动；不留单独记录，靠 `updated_at`）。
 *
 * 重排要过 `uq_t_chapter_scenario_no` 这道唯一索引——实现里先置空再赋最终值（两段 flush）。
 * 这里不做"有没有抛异常"这种弱断言：直接断言**序号集合恰为 {1..n}**。如果实现跳过重排，
 * 集合会是 `{1,3,4}`；如果撞了唯一索引，请求本身就是 40901，用例同样会红。
 *
 * 已发布 / 已归档的拦截只判**剧本**状态、不看章节状态。批次 27 起「剧本发布前置 = 章节全部已发布」
 * （契约 §34.2 第 1 行），所以这里先逐章发布再发布剧本；要构造「已发布剧本 + 草稿章节」只能
 * **发布后再新增**一章草稿（效力边界①：发布后新增的草稿章节不拦发布动作），
 * 用它来证明摘除判定与章节自身状态无关。
 */
class ChapterDetachRenumberTest extends AbstractApiTest {

    /** 用一个远古时间当哨兵：摘除后 `updated_at` 必须离开它。 */
    private static final Timestamp SENTINEL = Timestamp.valueOf("2020-01-01 00:00:00");

    // ---------- 前置：已发布剧本不允许摘 ----------

    @Test
    void publishedScenarioRejectsDetachWith40902() {
        String owner = createShopAndLogin("it_dr_pub_" + suffix);
        String scenarioId = createScenario(owner, "已发布剧本_" + suffix);
        String first = createChapter(owner, scenarioId, 1, "第一章", "正文1");
        String second = createChapter(owner, scenarioId, 2, "第二章", "正文2");

        // 批次 27（契约 §34.2 第 1 行）：剧本发布前置要求章节全部已发布，先逐章发布再发布剧本
        post("/api/chapters/" + first + "/publish", null, owner);
        post("/api/chapters/" + second + "/publish", null, owner);
        assertThat(post("/api/scenarios/" + scenarioId + "/publish", null, owner).getStatusCode())
                .as("剧本应当能发布").isEqualTo(HttpStatus.OK);

        // 用「发布后新增的草稿章节」验判据只看**剧本**状态、不看章节状态（效力边界①：发布后新增草稿章不拦发布动作）
        String draftChapter = createChapter(owner, scenarioId, 3, "第三章", "正文3");
        ResponseEntity<Map> resp = post("/api/chapters/" + draftChapter + "/detach", null, owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code"))
                .as("已发布剧本不允许摘章节 → 40902").isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());

        // 章节自身是草稿（默认态），照样被拦——判据只看剧本状态，不看章节状态
        assertThat(chapterIds(chapterRows(owner, scenarioId)))
                .as("被拒的摘除不得改动任何章节").containsExactly(first, second, draftChapter);
        assertThat(chapterNos(chapterRows(owner, scenarioId))).containsExactly(1, 2, 3);
    }

    /** 前置判的是**当前**剧本状态：发布时拦住，撤回成草稿后就应当放开。 */
    @Test
    void unpublishingScenarioMakesDetachAllowedAgain() {
        String owner = createShopAndLogin("it_dr_unpub_" + suffix);
        String scenarioId = createScenario(owner, "撤回后可摘_" + suffix);
        String chapterId = createChapter(owner, scenarioId, 1, "第一章", "正文1");
        // 批次 27（契约 §34.2 第 1 行）：先发布章节，再发布剧本
        post("/api/chapters/" + chapterId + "/publish", null, owner);
        post("/api/scenarios/" + scenarioId + "/publish", null, owner);

        assertThat(post("/api/chapters/" + chapterId + "/detach", null, owner).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        assertThat(post("/api/scenarios/" + scenarioId + "/unpublish", null, owner).getStatusCode())
                .as("剧本应当能撤回成草稿").isEqualTo(HttpStatus.OK);
        assertThat(post("/api/chapters/" + chapterId + "/detach", null, owner).getStatusCode())
                .as("撤回后不再是已发布，可以摘").isEqualTo(HttpStatus.OK);
    }

    /**
     * 批次 24 收尾（2026-10-19 用户拍板）：**已归档（ARCHIVED）的剧本也禁止摘章节**。
     *
     * 路径是 `草稿 → 发布 → 归档 → 摘`，三处都要否证：
     * 1. 归档态摘章必须 409/40902（批次 23 的实现只拦 PUBLISHED，这里会放行 → 用例会红）；
     * 2. 被拒后章节仍挂在剧本上（`scenario_id` 非空、序号不变、章节列表仍含它）——
     *    只断言状态码不看落库，抓不到"先摘一半再回滚失败"这类实现；
     * 3. 归档只是内容管理侧状态，「已发布」侧不许回归：`unarchive` 回发布后摘章**仍然** 40902；
     *    最后 `unpublish` 成草稿才放行——这条正向对照保证 40902 真的来自"当前状态"，
     *    而不是"所有摘除都坏了"。
     */
    @Test
    void archivedScenarioAlsoRejectsDetachWith40902() {
        String owner = createShopAndLogin("it_dr_arch_" + suffix);
        String scenarioId = createScenario(owner, "已归档剧本_" + suffix);
        String first = createChapter(owner, scenarioId, 1, "第一章", "正文1");
        String second = createChapter(owner, scenarioId, 2, "第二章", "正文2");

        // 批次 27（契约 §34.2 第 1 行）：剧本发布前置要求章节全部已发布，先逐章发布再发布剧本
        post("/api/chapters/" + first + "/publish", null, owner);
        post("/api/chapters/" + second + "/publish", null, owner);
        assertThat(post("/api/scenarios/" + scenarioId + "/publish", null, owner).getStatusCode())
                .as("剧本应当能发布").isEqualTo(HttpStatus.OK);
        assertThat(post("/api/scenarios/" + scenarioId + "/archive", null, owner).getStatusCode())
                .as("已发布剧本应当能归档").isEqualTo(HttpStatus.OK);

        // ① 归档态摘章 → 409 / 40902，message 要覆盖「已归档」这种状态
        ResponseEntity<Map> resp = post("/api/chapters/" + second + "/detach", null, owner);
        assertThat(resp.getStatusCode()).as("已归档剧本不允许摘章节")
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code"))
                .as("已归档剧本不允许摘章节 → 40902").isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
        assertThat(String.valueOf(resp.getBody().get("message")))
                .as("提示语要能覆盖「已发布或已归档」两种状态").contains("已归档");

        // ② 被拒的摘除零副作用：章节仍挂着、序号没变、列表仍含它
        List<Map<String, Object>> rows = chapterRows(owner, scenarioId);
        assertThat(chapterIds(rows)).as("被拒的摘除不得改动任何章节").containsExactly(first, second);
        assertThat(chapterNos(rows)).containsExactly(1, 2);
        assertThat(jdbc.queryForObject(
                "select scenario_id from public.t_chapter where chapter_id = ?", String.class, second))
                .isEqualTo(scenarioId);
        assertThat(jdbc.queryForObject(
                "select chapter_no from public.t_chapter where chapter_id = ?", Integer.class, second))
                .isEqualTo(2);

        // ③ 归档 → 撤回（回到已发布）→ 摘章仍 40902：已发布侧不许因为这次改动被放开
        assertThat(post("/api/scenarios/" + scenarioId + "/unarchive", null, owner).getStatusCode())
                .as("已归档剧本应当能恢复成已发布").isEqualTo(HttpStatus.OK);
        ResponseEntity<Map> stillBlocked = post("/api/chapters/" + second + "/detach", null, owner);
        assertThat(stillBlocked.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(stillBlocked.getBody().get("code"))
                .isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());

        // ④ 正向对照：撤回成草稿后才允许摘（证明拦截判的是当前状态）
        assertThat(post("/api/scenarios/" + scenarioId + "/unpublish", null, owner).getStatusCode())
                .as("已发布剧本应当能撤回成草稿").isEqualTo(HttpStatus.OK);
        assertThat(post("/api/chapters/" + second + "/detach", null, owner).getStatusCode())
                .as("草稿剧本可以摘章节").isEqualTo(HttpStatus.OK);
    }

    // ---------- 重排：摘中间章 → 剩余连续 1..n ----------

    @Test
    void detachingMiddleChapterRenumbersRemainingToContiguousOneToN() {
        String owner = createShopAndLogin("it_dr_mid_" + suffix);
        String scenarioId = createScenario(owner, "摘中间章_" + suffix);
        String c1 = createChapter(owner, scenarioId, 1, "第一章", "正文1");
        String c2 = createChapter(owner, scenarioId, 2, "第二章", "正文2");
        String c3 = createChapter(owner, scenarioId, 3, "第三章", "正文3");
        String c4 = createChapter(owner, scenarioId, 4, "第四章", "正文4");
        for (String chapterId : List.of(c1, c2, c3, c4)) {
            setUpdatedAt(chapterId, SENTINEL);
        }

        ResponseEntity<Map> resp = post("/api/chapters/" + c2 + "/detach", null, owner);
        assertThat(resp.getStatusCode()).as("未发布剧本应当能摘：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);

        Map<String, Object> body = data(resp);
        assertThat(body.get("chapterId")).isEqualTo(c2);
        assertThat(body.get("chapterName")).isEqualTo("第二章");
        assertThat(body.get("scenarioId")).isNull();
        assertThat(body.get("chapterNo")).isNull();

        // 剩余章节：序号必须**恰好**是 1..n（不是"看起来有序"），名称与 id 按原顺序保留
        List<Map<String, Object>> rows = chapterRows(owner, scenarioId);
        assertThat(chapterNos(rows)).as("剩余章节序号必须恰为连续的 1..n").containsExactly(1, 2, 3);
        assertThat(chapterNames(rows)).containsExactly("第一章", "第三章", "第四章");
        assertThat(chapterIds(rows)).containsExactly(c1, c3, c4);
        // 库里同一剧本的序号集合也恰好是 {1,2,3}，且没有重复（唯一索引没把重排挡住）
        assertThat(jdbc.queryForList(
                "select chapter_no from public.t_chapter where scenario_id = ? order by chapter_no",
                Integer.class, scenarioId)).containsExactly(1, 2, 3);
        assertThat(jdbc.queryForObject(
                "select count(distinct chapter_no) from public.t_chapter where scenario_id = ?",
                Integer.class, scenarioId)).isEqualTo(3);

        // 摘下来的那一章真的是独立章节：不在剧本下，进了「我的独立章节」，库里两列为空
        assertThat(jdbc.queryForObject(
                "select scenario_id from public.t_chapter where chapter_id = ?", String.class, c2)).isNull();
        assertThat(jdbc.queryForObject(
                "select chapter_no from public.t_chapter where chapter_id = ?", Integer.class, c2)).isNull();
        assertThat(standaloneChapterIds(owner)).contains(c2);

        // 不留单独记录：痕迹在 updated_at 上（其它章节的内容不动）
        Timestamp after = jdbc.queryForObject(
                "select updated_at from public.t_chapter where chapter_id = ?", Timestamp.class, c2);
        assertThat(after).as("摘除必须留下 updated_at 痕迹").isAfter(SENTINEL);
        assertThat(data(get("/api/chapters/" + c3, owner)).get("chapterContent"))
                .as("重排不得动章节内容").isEqualTo("正文3");
    }

    /** 摘**第一章**同样要整体重排（不是只补中间的空洞）。 */
    @Test
    void detachingFirstChapterAlsoRenumbersRemaining() {
        String owner = createShopAndLogin("it_dr_first_" + suffix);
        String scenarioId = createScenario(owner, "摘第一章_" + suffix);
        String c1 = createChapter(owner, scenarioId, 1, "第一章", "正文1");
        String c2 = createChapter(owner, scenarioId, 2, "第二章", "正文2");
        String c3 = createChapter(owner, scenarioId, 3, "第三章", "正文3");

        assertThat(post("/api/chapters/" + c1 + "/detach", null, owner).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        List<Map<String, Object>> rows = chapterRows(owner, scenarioId);
        assertThat(chapterNos(rows)).containsExactly(1, 2);
        assertThat(chapterNames(rows)).containsExactly("第二章", "第三章");
        assertThat(chapterIds(rows)).containsExactly(c2, c3);
    }

    // ---------- 辅助 ----------

    private String createScenario(String token, String name) {
        ResponseEntity<Map> resp = post("/api/scenarios",
                Map.of("scenarioName", name, "scenarioSummary", "批次 23 自动化测试"), token);
        assertThat(resp.getStatusCode()).as("建剧本应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("scenarioId").toString();
    }

    private String createChapter(String token, String scenarioId, int chapterNo,
                                 String name, String content) {
        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", chapterNo, "chapterName", name, "chapterContent", content), token);
        assertThat(resp.getStatusCode()).as("建章节应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("chapterId").toString();
    }

    private List<Map<String, Object>> chapterRows(String token, String scenarioId) {
        ResponseEntity<Map> resp = get("/api/scenarios/" + scenarioId + "/chapters", token);
        assertThat(resp.getStatusCode()).as("列章节应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return dataList(resp);
    }

    private List<Integer> chapterNos(List<Map<String, Object>> rows) {
        return rows.stream().map(row -> ((Number) row.get("chapterNo")).intValue()).toList();
    }

    private List<String> chapterNames(List<Map<String, Object>> rows) {
        return rows.stream().map(row -> row.get("chapterName").toString()).toList();
    }

    private List<String> chapterIds(List<Map<String, Object>> rows) {
        return rows.stream().map(row -> row.get("chapterId").toString()).toList();
    }

    private List<String> standaloneChapterIds(String token) {
        return dataList(get("/api/chapters/mine", token)).stream()
                .map(row -> row.get("chapterId").toString())
                .toList();
    }

    /** 直接把 `updated_at` 改成哨兵值（服务层没有能"改时间"的入口，只能经 JDBC 造前置）。 */
    private void setUpdatedAt(String chapterId, Timestamp value) {
        jdbc.update("update public.t_chapter set updated_at = ? where chapter_id = ?", value, chapterId);
    }
}

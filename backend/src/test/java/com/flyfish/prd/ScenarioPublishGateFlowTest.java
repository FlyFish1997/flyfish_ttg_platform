package com.flyfish.prd;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 27（D43-①，契约 §34.2 第 1 行 / §34.3）：**剧本发布前置**。
 *
 * 口径：`POST /api/scenarios/{id}/publish` 与 `POST /api/scenarios/{id}/unarchive`（恢复为已发布）时，
 * 该剧本下**所有章节**必须 `CHAPTER_STATUS = PUBLISHED`，否则 **`40930`**（HTTP 409）；
 * **零章节视为通过**（空真）。发布后新增的草稿章节**不拦**（效力边界①：口径只约束发布动作）。
 *
 * 判据分两层，缺一层就会被"两种对称的错法"蒙过去：
 * 1. **拦得住**：有草稿章节时发布 / 恢复被拒，且错误码是 `40930`（不是笼统的 409 或既有 40902），
 *    同时剧本状态**不得**被改掉一半；
 * 2. **不误拦**：零章节、全部章节已发布、撤回后再发布——这些必须放行。
 *    只做第 1 层会被"任何情况都拒绝"骗过；只做第 2 层会被"完全没检查"骗过。
 *
 * `40930` 在这里写成**字面量**而不是引用 `ErrorCode.SCENARIO_CHAPTERS_NOT_PUBLISHED.code()`：
 * 这是契约冻结的线上码值（§34.3），用字面量才能发现"常量值写错"这种错法。
 */
class ScenarioPublishGateFlowTest extends AbstractApiTest {

    /** 契约 §34.3 冻结的「剧本下的章节必须全部已发布」码值。 */
    private static final int SCENARIO_CHAPTERS_NOT_PUBLISHED = 40930;

    // ---------- 不误拦：零章节 / 全部已发布 ----------

    /**
     * **判据①：零章节可发布（空真）**。
     *
     * 能区分「把前置写成『必须有至少一章』」这种错法——它会把这里拦成 40930；
     * 也能区分「发布被前置整体堵死」。
     */
    @Test
    void scenarioWithoutChaptersCanBePublished() {
        String owner = createShopAndLogin("it_pg_none_" + suffix);
        String scenarioId = createScenario(owner, "零章节剧本");

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/publish", null, owner);

        assertThat(resp.getStatusCode()).as("零章节应当视为通过：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("PUBLISHED");
    }

    /**
     * **判据③：全部章节已发布 → 发布成功且状态 PUBLISHED**。
     *
     * 能区分「条件取反 / 过严」的错法（例如要求存在草稿章节、或把"全部已发布"写成"全部未发布"）；
     * 也能区分「检查通过但状态没落」——必须同时钉住响应里的 status。
     */
    @Test
    void allChaptersPublishedMakesPublishSucceed() {
        String owner = createShopAndLogin("it_pg_all_" + suffix);
        String scenarioId = createScenario(owner, "章节全发布剧本");
        String first = createChapter(owner, scenarioId, 1, "第一章");
        String second = createChapter(owner, scenarioId, 2, "第二章");
        publishChapter(owner, first);
        publishChapter(owner, second);

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/publish", null, owner);

        assertThat(resp.getStatusCode()).as("全部章节已发布应当放行：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("PUBLISHED");
    }

    // ---------- 拦得住：草稿章节 ----------

    /**
     * **判据②：存在草稿章节 → HTTP 409 / code 40930，且剧本状态不变**。
     *
     * 三种构造，分别区分不同错法：
     * - A：唯一一章是草稿 → 区分「完全没有做章节检查」（旧实现会 200 放行）；
     * - B：两章只发布了**第一章** → 区分「只要求"至少有一章已发布"」以及「只检查第一章就返回」；
     * - C：两章只发布了**第二章** → 区分「只检查最后一章（或只检查章号最大的那章）」。
     *
     * 每次失败后都断言剧本仍是 `DRAFT`：区分「先改状态再检查、靠抛异常回滚」这种半落库写法——
     * 它在这条断言下可能因事务回滚而通过，但一旦有人把检查挪出事务就会露馅；
     * 更直接的作用是证明被拒的发布**没有副作用**。
     */
    @Test
    void draftChapterBlocksPublishWith40930() {
        String owner = createShopAndLogin("it_pg_draft_" + suffix);

        // A：唯一一章是草稿
        String onlyDraft = createScenario(owner, "唯一一章是草稿");
        createChapter(owner, onlyDraft, 1, "草稿章");
        assertBlockedBy40930(post("/api/scenarios/" + onlyDraft + "/publish", null, owner),
                "唯一一章是草稿");
        assertThat(scenarioStatus(owner, onlyDraft)).as("被拒的发布不得改剧本状态").isEqualTo("DRAFT");

        // B：两章只发布第一章
        String firstPublished = createScenario(owner, "只发第一章");
        publishChapter(owner, createChapter(owner, firstPublished, 1, "第一章"));
        createChapter(owner, firstPublished, 2, "第二章草稿");
        assertBlockedBy40930(post("/api/scenarios/" + firstPublished + "/publish", null, owner),
                "第一章已发布、第二章仍是草稿");
        assertThat(scenarioStatus(owner, firstPublished)).as("被拒的发布不得改剧本状态").isEqualTo("DRAFT");

        // C：两章只发布第二章（防止「只看第一章」的实现蒙过去）
        String lastPublished = createScenario(owner, "只发第二章");
        createChapter(owner, lastPublished, 1, "第一章草稿");
        publishChapter(owner, createChapter(owner, lastPublished, 2, "第二章"));
        assertBlockedBy40930(post("/api/scenarios/" + lastPublished + "/publish", null, owner),
                "第二章已发布、第一章仍是草稿");
        assertThat(scenarioStatus(owner, lastPublished)).as("被拒的发布不得改剧本状态").isEqualTo("DRAFT");
    }

    /**
     * **判据④：撤回剧本 → 撤回章节 → 再发布剧本被拒；重新发布章节后才成功**。
     *
     * 能区分「前置只在"草稿→已发布"的第一次生效」这种错法（例如把检查挂在创建路径、
     * 或只在剧本从未发布过时检查）：这条路径上剧本**曾经发布过**，仍必须重新检查章节状态。
     * 顺带否证「撤回（unpublish）也被前置误拦」——撤回不受章节状态约束。
     */
    @Test
    void republishingAfterUnpublishChecksChaptersAgain() {
        String owner = createShopAndLogin("it_pg_repub_" + suffix);
        String scenarioId = createScenario(owner, "撤回后再发布");
        String chapterId = createChapter(owner, scenarioId, 1, "第一章");
        publishChapter(owner, chapterId);
        assertThat(post("/api/scenarios/" + scenarioId + "/publish", null, owner).getStatusCode())
                .as("章节全部已发布时首次发布应当成功").isEqualTo(HttpStatus.OK);
        assertThat(post("/api/scenarios/" + scenarioId + "/unpublish", null, owner).getStatusCode())
                .as("已发布剧本应当能撤回成草稿").isEqualTo(HttpStatus.OK);
        assertThat(post("/api/chapters/" + chapterId + "/unpublish", null, owner).getStatusCode())
                .as("已发布章节应当能撤回成草稿").isEqualTo(HttpStatus.OK);

        assertBlockedBy40930(post("/api/scenarios/" + scenarioId + "/publish", null, owner),
                "撤回后章节又变回草稿");
        assertThat(scenarioStatus(owner, scenarioId)).isEqualTo("DRAFT");

        publishChapter(owner, chapterId);
        ResponseEntity<Map> again = post("/api/scenarios/" + scenarioId + "/publish", null, owner);
        assertThat(again.getStatusCode()).as("章节重新发布后应当能再次发布剧本：%s", again.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(again).get("status")).isEqualTo("PUBLISHED");
    }

    // ---------- 拦得住：恢复为已发布（unarchive）同规则 ----------

    /**
     * **判据⑤：归档 → 恢复（unarchive）时存在草稿章节 → 40930**。
     *
     * 构造：剧本发布（章节已发布）→ 归档 → **归档期间新增一章草稿** → 恢复被拒。
     * 能区分两类错法：
     * - 「只在 publish 上判，unarchive 漏判」（漏判会 200 恢复，这条红）；
     * - 「恢复失败后状态被改了一半」（断言仍是 `ARCHIVED`）。
     *
     * 末尾把草稿章发布后再恢复**必须成功**：这是正对照，证明拒绝真的来自章节状态，
     * 而不是「unarchive 坏了 / 一律拒绝」。
     */
    @Test
    void unarchiveIsGatedByDraftChapters() {
        String owner = createShopAndLogin("it_pg_unarch_" + suffix);
        String scenarioId = createScenario(owner, "归档后有草稿章");
        String published = createChapter(owner, scenarioId, 1, "已发布章");
        publishChapter(owner, published);
        assertThat(post("/api/scenarios/" + scenarioId + "/publish", null, owner).getStatusCode())
                .as("章节全部已发布时发布应当成功").isEqualTo(HttpStatus.OK);
        assertThat(post("/api/scenarios/" + scenarioId + "/archive", null, owner).getStatusCode())
                .as("已发布剧本应当能归档").isEqualTo(HttpStatus.OK);

        // 效力边界①：发布后新增草稿章节不拦发布动作本身——所以这里能加进草稿章，
        // 但它会拦住下一次「恢复为已发布」，因为恢复也是一次发布动作。
        String draftChapter = createChapter(owner, scenarioId, 2, "归档期间新增的草稿章");
        assertThat(data(get("/api/chapters/" + draftChapter, owner)).get("status"))
                .as("新章节是草稿").isEqualTo("DRAFT");

        assertBlockedBy40930(post("/api/scenarios/" + scenarioId + "/unarchive", null, owner),
                "归档剧本里新增了草稿章节");
        assertThat(scenarioStatus(owner, scenarioId)).as("被拒的恢复不得改剧本状态")
                .isEqualTo("ARCHIVED");

        publishChapter(owner, draftChapter);
        ResponseEntity<Map> restored = post("/api/scenarios/" + scenarioId + "/unarchive", null, owner);
        assertThat(restored.getStatusCode()).as("章节全部发布后恢复应当成功：%s", restored.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(restored).get("status")).isEqualTo("PUBLISHED");
    }

    /**
     * **判据⑥：零章节下 unarchive 成功**（否证：规则不是「必须有章节」）。
     *
     * 能区分「把空真写反成『必须有章节才能恢复』」的错法；与判据①一起，
     * 把「零章节」在 publish / unarchive 两条路径上的空真都钉住。
     */
    @Test
    void zeroChapterScenarioCanBeUnarchived() {
        String owner = createShopAndLogin("it_pg_unarch0_" + suffix);
        String scenarioId = createScenario(owner, "零章节归档剧本");
        assertThat(post("/api/scenarios/" + scenarioId + "/publish", null, owner).getStatusCode())
                .as("零章节剧本应当能发布").isEqualTo(HttpStatus.OK);
        assertThat(post("/api/scenarios/" + scenarioId + "/archive", null, owner).getStatusCode())
                .as("零章节剧本应当能归档").isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> restored = post("/api/scenarios/" + scenarioId + "/unarchive", null, owner);

        assertThat(restored.getStatusCode()).as("零章节剧本应当能恢复为已发布：%s", restored.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(restored).get("status")).isEqualTo("PUBLISHED");
    }

    // ---------- 辅助 ----------

    /** 断言被发布前置拒绝：HTTP 409 + 契约码 40930（顺带钉住提示语描述的是章节，不是别的 40902）。 */
    private void assertBlockedBy40930(ResponseEntity<Map> resp, String why) {
        assertThat(resp.getStatusCode()).as("%s → 应当 HTTP 409：%s", why, resp.getBody())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).as("%s → 应当是 40930", why)
                .isEqualTo(SCENARIO_CHAPTERS_NOT_PUBLISHED);
        assertThat(String.valueOf(resp.getBody().get("message"))).as("%s → 提示应当说清是章节未发布", why)
                .contains("章节");
    }

    private String scenarioStatus(String token, String scenarioId) {
        return data(get("/api/scenarios/" + scenarioId, token)).get("status").toString();
    }

    private void publishChapter(String token, String chapterId) {
        ResponseEntity<Map> resp = post("/api/chapters/" + chapterId + "/publish", null, token);
        assertThat(resp.getStatusCode()).as("发布章节应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String createScenario(String token, String name) {
        ResponseEntity<Map> resp = post("/api/scenarios",
                Map.of("scenarioName", name + "_" + suffix, "scenarioSummary", "自动化测试创建"), token);
        assertThat(resp.getStatusCode()).as("建剧本应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("scenarioId").toString();
    }

    private String createChapter(String token, String scenarioId, int chapterNo, String name) {
        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", chapterNo, "chapterName", name, "chapterContent", "正文"), token);
        assertThat(resp.getStatusCode()).as("建章节应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("chapterId").toString();
    }
}

package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 27：**停用书架不能开新团**（契约 §34.2 第 2 行 / §34.3 的 40931、§34.7 效力边界②）。
 *
 * 本类只管建战役时的「书架闸」，用自有 helper 造数据（建店 / 建剧本 / 建章 / 发布章节 /
 * 发布剧本 / 上架 / 建战役），不改 {@code CampaignFlowTest}（它由批次 27 的发布前置适配任务负责）。
 *
 * 三条错误的实现各自会被哪条判据打红：
 * - **完全没判书架状态**（批次 27 之前的行为）：剧本在停用书架上仍能开团 → `disabledShelf...` 变红；
 * - **命中任意停用书架就拒**：同一剧本同时在启用 / 停用书架上时被误拦 → `scenarioAlsoOnEnabledShelf...` 变红；
 * - **把「书架上没有 SHELVED 条目」也报 40931**：本该 40405 的场景错了码 →
 *   `noShelvedEntry...` 变红（它专门用「条目已下架」与「压根没条目」两种形态覆盖）。
 */
class CampaignShelfGateTest extends AbstractApiTest {

    // ==================== 停用书架闸 ====================

    /**
     * 剧本只在**停用**书架上有 `SHELVED` 条目 → 建战役被拒：HTTP 409 / code 40931。
     *
     * 判据区分「没判书架状态」的错法：那种实现会返回 200（条目是 SHELVED，老逻辑直接放行）。
     */
    @Test
    void disabledShelfBlocksNewCampaign() {
        String shop = createShopAndLogin("it_csg_disable_" + suffix);
        String scenarioId = publishedScenario(shop, "停用书架上的剧本");
        String shelfId = newBookshelf(shop, "会被停用的书架");
        shelve(shop, shelfId, scenarioId);
        disableShelf(shop, shelfId);

        ResponseEntity<Map> resp = campaignResponse(shop, scenarioId, "停用后开团");

        assertThat(resp.getStatusCode()).as("停用书架不能开新团：%s", resp.getBody())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).as("必须是 40931，不能与 40405 / 40903 混用")
                .isEqualTo(ErrorCode.BOOKSHELF_DISABLED.code());
    }

    /**
     * 同一剧本**同时**挂在一张启用书架与一张停用书架（两张都是 `SHELVED`）→ 仍可开团。
     *
     * 停用书架**先建**（遍历顺序在前）：实现必须「遇到停用的上架条目继续找」，
     * 而不是「撞到第一张停用书架就拒」才能过。
     *
     * 判据区分「命中任意停用书架就拒」的错法：那种实现会把这一合法场景误拦成 40931。
     */
    @Test
    void scenarioAlsoShelvedOnEnabledShelfStillStartsCampaign() {
        String shop = createShopAndLogin("it_csg_two_" + suffix);
        String scenarioId = publishedScenario(shop, "两张书架都上架");
        String disabledShelf = newBookshelf(shop, "停用书架");
        shelve(shop, disabledShelf, scenarioId);
        disableShelf(shop, disabledShelf);
        String enabledShelf = newBookshelf(shop, "启用书架");
        shelve(shop, enabledShelf, scenarioId);

        ResponseEntity<Map> resp = campaignResponse(shop, scenarioId, "双书架仍可开团");

        assertThat(resp.getStatusCode()).as("启用书架命中即通过：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("campaignId")).isNotNull();
    }

    /**
     * 停用 → 被拒（40931）；**重新启用** → 又能开团。
     *
     * 判据区分「只看历史状态 / 缓存了停用结果」的错法：那种实现重新启用后仍会拒。
     */
    @Test
    void reEnablingShelfAllowsNewCampaignAgain() {
        String shop = createShopAndLogin("it_csg_reenable_" + suffix);
        String scenarioId = publishedScenario(shop, "停用再启用");
        String shelfId = newBookshelf(shop, "会被停用的书架");
        shelve(shop, shelfId, scenarioId);

        disableShelf(shop, shelfId);
        assertThat(campaignResponse(shop, scenarioId, "停用时开团").getBody().get("code"))
                .isEqualTo(ErrorCode.BOOKSHELF_DISABLED.code());

        enableShelf(shop, shelfId);
        ResponseEntity<Map> resp = campaignResponse(shop, scenarioId, "启用后开团");
        assertThat(resp.getStatusCode()).as("重新启用后应能开团：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("campaignId")).isNotNull();
    }

    /**
     * **没有 `SHELVED` 条目**时，即使书架是停用的，也维持 **40405**（不是 40931）。
     *
     * 两种形态都覆盖：
     * - 书架停用、条目**已下架**（`UNSHELVED`）；
     * - 剧本**从没上架**过（书架上根本没有这一行）。
     *
     * 判据区分两种错法：①「书架上有这一行就报 40931」（不看条目状态）→ 第一种形态变红；
     * ②「一律报 40931」（把缺条目也当成停用）→ 两种形态都变红。
     */
    @Test
    void noShelvedEntryStillReturns40405Not40931() {
        String shop = createShopAndLogin("it_csg_noshelf_" + suffix);
        String delistedScenario = publishedScenario(shop, "上架后又下架");
        String shelfId = newBookshelf(shop, "会被停用的书架");
        shelve(shop, shelfId, delistedScenario);
        post("/api/bookshelves/" + shelfId + "/scenarios/" + delistedScenario + "/delist", null, shop);
        disableShelf(shop, shelfId);

        ResponseEntity<Map> delisted = campaignResponse(shop, delistedScenario, "已下架想开团");
        assertThat(delisted.getStatusCode()).as("已下架仍是 404：%s", delisted.getBody())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(delisted.getBody().get("code")).as("已下架不是停用书架，必须是 40405")
                .isEqualTo(ErrorCode.SHELF_ENTRY_NOT_FOUND.code());

        String neverShelved = publishedScenario(shop, "从没上架");
        ResponseEntity<Map> never = campaignResponse(shop, neverShelved, "从没上架想开团");
        assertThat(never.getStatusCode()).as("从没上架仍是 404：%s", never.getBody())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(never.getBody().get("code")).as("从没上架不是停用书架，必须是 40405")
                .isEqualTo(ErrorCode.SHELF_ENTRY_NOT_FOUND.code());
    }

    // ==================== 效力边界：进行中战役不受影响 ====================

    /**
     * 停用书架只挡**新开团**：已经开出来的战役照常可读、可排场次（契约 §34.7 效力边界②）。
     *
     * 判据区分「把书架状态判定塞进战役通用可见性 / 排场次路径」的错法：那样停用后
     * 详情或排场次会变 4xx/5xx，本用例变红。
     */
    @Test
    void disablingShelfDoesNotAffectRunningCampaign() {
        String shop = createShopAndLogin("it_csg_running_" + suffix);
        String scenarioId = publishedScenario(shop, "停用前开出来的团");
        String shelfId = newBookshelf(shop, "开团后被停用");
        shelve(shop, shelfId, scenarioId);
        String campaignId = data(campaignResponse(shop, scenarioId, "进行中的团")).get("campaignId").toString();

        disableShelf(shop, shelfId);

        assertThat(get("/api/campaigns/" + campaignId, shop).getStatusCode())
                .as("停用书架不影响已开战役的详情").isEqualTo(HttpStatus.OK);
        ResponseEntity<Map> session = post("/api/campaigns/" + campaignId + "/sessions", Map.of(), shop);
        assertThat(session.getStatusCode()).as("停用书架不影响已开战役排场次：%s", session.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    // ==================== 辅助 ====================

    private ResponseEntity<Map> campaignResponse(String token, String scenarioId, String campaignName) {
        return post("/api/campaigns",
                Map.of("campaignName", campaignName + "_" + suffix, "scenarioId", scenarioId), token);
    }

    private String newBookshelf(String token, String name) {
        ResponseEntity<Map> resp = post("/api/bookshelves", Map.of("bookshelfName", name + "_" + suffix), token);
        assertThat(resp.getStatusCode()).as("建书架应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("bookshelfId").toString();
    }

    private void shelve(String token, String shelfId, String scenarioId) {
        ResponseEntity<Map> resp = post("/api/bookshelves/" + shelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), token);
        assertThat(resp.getStatusCode()).as("上架应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private void disableShelf(String token, String shelfId) {
        ResponseEntity<Map> resp = post("/api/bookshelves/" + shelfId + "/disable", null, token);
        assertThat(resp.getStatusCode()).as("停用书架应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("DISABLED");
    }

    private void enableShelf(String token, String shelfId) {
        ResponseEntity<Map> resp = post("/api/bookshelves/" + shelfId + "/enable", null, token);
        assertThat(resp.getStatusCode()).as("启用书架应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("ENABLED");
    }

    /**
     * 造一个**已发布**的剧本：新口径（批次 27 / 契约 §34.2 第 1 行）要求发布剧本前
     * 它下面的章节全部已发布，所以这里先建一章并发布，再发布剧本。
     */
    private String publishedScenario(String token, String name) {
        ResponseEntity<Map> scenario = post("/api/scenarios",
                Map.of("scenarioName", name + "_" + suffix, "scenarioSummary", "停用书架闸测试"), token);
        assertThat(scenario.getStatusCode()).as("建剧本应当成功：%s", scenario.getBody()).isEqualTo(HttpStatus.OK);
        String scenarioId = data(scenario).get("scenarioId").toString();

        ResponseEntity<Map> chapter = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token);
        assertThat(chapter.getStatusCode()).as("建章节应当成功：%s", chapter.getBody()).isEqualTo(HttpStatus.OK);
        String chapterId = data(chapter).get("chapterId").toString();

        ResponseEntity<Map> publishChapter = post("/api/chapters/" + chapterId + "/publish", null, token);
        assertThat(publishChapter.getStatusCode()).as("发布章节应当成功：%s", publishChapter.getBody())
                .isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> publish = post("/api/scenarios/" + scenarioId + "/publish", null, token);
        assertThat(publish.getStatusCode()).as("发布剧本应当成功：%s", publish.getBody()).isEqualTo(HttpStatus.OK);
        return scenarioId;
    }
}

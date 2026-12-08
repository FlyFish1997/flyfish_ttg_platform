package com.flyfish.prd;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （批次 155 / 契约 §146）：NPC 卡跨战役共用时，**只有本战役剧本章节图上的位置才算「已落位」**。
 *
 * <p>用户 2026-12-08 报告：「战役【全流程·灰港谜案】中已添加 NPC【验收·守夜人】和【演示·守塔人】，
 * 但在地图上无他们，【新角色落位】也选不到他们。」根因：这两张 NPC 卡同时属于别的剧本的战役，
 * 身上有一条**别的剧本图**上的 `ON_MAP` 行；`/board.characters[].mapId` 取「任意图的最新行」→ 被判成已落位，
 * 而那个位置在本战役的地图上根本不存在。
 */
class Batch155ScenarioScopedPositionFlowTest extends AbstractCampaignActionTest {

    @Test
    void positionOnAnotherScenarioMapDoesNotCountAsPlaced() {
        World worldA = newWorld(3, 3);
        String token = worldA.token();
        String npc = newNpc(token, "跨剧本NPC");
        String ccA = addCard(worldA, npc);
        place(npc, worldA.mapId(), 0, 0);

        // 同一店家、另一套剧本（章节 / 图 / 战役），把**同一张 NPC 卡**也拉进去
        String scenarioB = data(post("/api/scenarios", body("scenarioName", "批次155剧本，" + suffix,
                "scenarioSummary", "自动化测试"), token)).get("scenarioId").toString();
        String chapterB = data(post("/api/scenarios/" + scenarioB + "/chapters", body(
                "chapterNo", 1, "chapterName", "批次155第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterB + "/publish", null, token);
        post("/api/scenarios/" + scenarioB + "/publish", null, token);
        String shelf = data(post("/api/bookshelves", body("bookshelfName", "批次155书架，" + suffix), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + shelf + "/scenarios", body("scenarioId", scenarioB), token);
        // （批次 159 冻结口径）先建剧本 B 的地图、再建战役 B：建战役冻结章节地图镜像。
        String mapB = data(post("/api/maps", body("chapterId", chapterB,
                "mapName", "批次155第一章图，" + suffix, "rowCount", 3, "colCount", 3,
                "mapType", "OUTDOOR"), token)).get("mapId").toString();
        String campaignB = data(post("/api/campaigns", body("campaignName", "批次155团，" + suffix,
                "scenarioId", scenarioB), token)).get("campaignId").toString();
        String ccB = data(post("/api/campaigns/" + campaignB + "/characters",
                body("characterId", npc), token)).get("campaignCharacterId").toString();

        // ① 本战役（B）里：那条位置在别的剧本的图上 → 不算已落位
        Map<String, Object> boardB = data(get("/api/campaigns/" + campaignB + "/board", token));
        Map<String, Object> rowB = rowOf(boardB, ccB);
        assertThat(rowB.get("mapId")).as("别的剧本图上的位置不算本战役的落位").isNull();
        assertThat(rowB.get("mapChapterNo")).isNull();

        // ② 原战役（A）里那条位置仍有效
        Map<String, Object> boardA = data(get("/api/campaigns/" + worldA.campaignId() + "/board", token));
        assertThat(rowOf(boardA, ccA).get("mapId")).isEqualTo(worldA.mapId());

        // ③ 因此「新角色落位」可以把它放到 B 的图上
        startCampaignB(campaignB, token);
        ResponseEntity<Map> placed = post("/api/campaigns/" + campaignB + "/actions/place-character",
                body("campaignCharacterId", ccB, "chapterNo", 1, "rowNo", 1, "colNo", 1), token);
        assertThat(placed.getStatusCode()).as("新角色落位应当成功：%s", placed.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(rowOf(data(get("/api/campaigns/" + campaignB + "/board", token)), ccB).get("mapId"))
                .as("落位后本战役里能看到它的位置").isEqualTo(mapB);
        // ④（批次 156 / 契约 §147）：在 B 落位**不得**删掉它在 A 的剧本图上的位置
        Map<String, Object> boardAAfter = data(get("/api/campaigns/" + worldA.campaignId() + "/board", token));
        assertThat(rowOf(boardAAfter, ccA).get("mapId"))
                .as("在 B 落位不得影响 A 的剧本图上的位置").isEqualTo(worldA.mapId());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> rowOf(Map<String, Object> board, String campaignCharacterId) {
        return ((List<Map<String, Object>>) board.get("characters")).stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow();
    }

    /** 开始一场把战役推到 ONGOING（「新角色落位」允许 PREPARING，但结算前也不改状态；这里只为贴近真实流程）。 */
    private void startCampaignB(String campaignId, String token) {
        String sessionId = data(post("/api/campaigns/" + campaignId + "/sessions", Map.of(), token))
                .get("sessionId").toString();
        post("/api/sessions/" + sessionId + "/start", null, token);

    }
}

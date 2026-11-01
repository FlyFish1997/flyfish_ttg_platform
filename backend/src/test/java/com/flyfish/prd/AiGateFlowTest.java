package com.flyfish.prd;

import com.flyfish.prd.ai.AiCodes;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 40（契约 {@code docs/接口契约.md} §47.2）：**6 个写端点的待审闸门**。
 *
 * 判据（§47.2）：
 * 1. **窗口期** = 该战役存在 `PENDING_REVIEW` 或 `SUSPENDED` 决策（超时暂停也算未完成，§46.11 第 2 条）；
 *    窗口期内下列 6 个端点一律 `409` / `40942`：
 *    `position/place`、`position/leave`、`campaigns/{id}/finish`、`campaigns/{id}/cancel`、
 *    `sessions/{id}/finish`、`sessions/{id}/cancel`（后两个在契约 §47.2 表里记作
 *    `campaigns/{campaignId}/sessions/{sessionId}/finish|cancel`，本仓库实际的控制器路径是
 *    `/api/sessions/{sessionId}/finish|cancel`，见 {@code SessionController}——**落点同一条服务方法**）。
 * 2. **位置端点的归属战役**：地图 → 章节 → 剧本 → 该剧本下**任一** `OPEN` 战役（§47.2 第 2、5 条）。
 * 3. **判定顺序**：归属 / 权限（`40406` / `40302` / `40407` / `40411`）先于闸门；闸门先于其余业务校验
 *    （坐标 / 通行性 / `40410` / `40902`）。
 * 4. 窗口结束后（主持人处置掉待审行 / 本来就没有待审）恢复 `200`——这是**正控**：
 *    少了它，「闸门被误改成永远拒绝」也会让负例全绿。
 *
 * 夹具的两个刻意选择：
 * - 待审行**直接落库**（`T_AI_DECISION` 一行）。本类验的是 6 个端点**读闸门**的行为，不是
 *   「发起决策如何落待审」——后者由 `AiFlowTest` own。用 jdbc 造这一行，就不必为 6 个用例
 *   各起一个假 AI 中心，避免把两件事绑在一起。
 * - 战役 / 章节 / 地图 / 角色卡全部走**真接口**建（与 `PositionFlowTest` / `CampaignFlowTest` 同一
 *   套造数），这样 `T_CAMPAIGN.scenario_id` 与 `T_CHAPTER.scenario_id` 的链路是真的通的，
 *   而不是被夹具"假装"出来的。
 */
class AiGateFlowTest extends AbstractApiTest {

    // ============================================================ 1. 位置：place

    @Test
    void placeIsBlockedWhileDecisionPending() {
        Fixture f = newFixture("place");
        String decisionId = insertPendingDecision(f.campaignId(), f.npcId());

        assertError(place(f.shopToken(), f.npcId(), f.mapId(), 0, 0),
                HttpStatus.CONFLICT, ErrorCode.AI_PENDING_BLOCKS.code());
        assertThat(countPositions(f.npcId(), f.mapId())).as("闸门拒绝时一行都不写").isZero();

        // 超时暂停也算「前位未完成」（§46.11 第 2 条 / §47.2 第 1 条）
        updateDecisionStatus(decisionId, AiCodes.SUSPENDED);
        assertError(place(f.shopToken(), f.npcId(), f.mapId(), 0, 0),
                HttpStatus.CONFLICT, ErrorCode.AI_PENDING_BLOCKS.code());
        assertThat(countPositions(f.npcId(), f.mapId())).as("SUSPENDED 同样拦").isZero();
    }

    // ============================================================ 2. 位置：leave

    @Test
    void leaveIsBlockedWhileDecisionPending() {
        Fixture f = newFixture("leave");
        // 先把位置行落上去（此时还没有待审行；place 的正路径由下面的正控再用一次）
        placeOk(f.shopToken(), f.npcId(), f.mapId(), 0, 0);
        insertPendingDecision(f.campaignId(), f.npcId());

        // 带 mapId（只离这一张图）与不带 mapId（离该角色所有图）都拦
        assertError(leave(f.shopToken(), f.npcId(), f.mapId()),
                HttpStatus.CONFLICT, ErrorCode.AI_PENDING_BLOCKS.code());
        assertError(leave(f.shopToken(), f.npcId(), null),
                HttpStatus.CONFLICT, ErrorCode.AI_PENDING_BLOCKS.code());
        assertThat(positionStatus(f.npcId(), f.mapId())).as("拒绝时行仍是 ON_MAP").isEqualTo("ON_MAP");
    }

    // ============================================================ 3. 战役：finish

    @Test
    void finishCampaignIsBlockedWhileDecisionPending() {
        Fixture f = newFixture("finish");
        insertPendingDecision(f.campaignId(), f.npcId());

        assertError(post("/api/campaigns/" + f.campaignId() + "/finish", null, f.shopToken()),
                HttpStatus.CONFLICT, ErrorCode.AI_PENDING_BLOCKS.code());
        assertThat(campaignStatus(f.campaignId())).as("拒绝时战役状态不变").isEqualTo("PREPARING");
    }

    // ============================================================ 4. 战役：cancel

    @Test
    void cancelCampaignIsBlockedWhileDecisionPending() {
        Fixture f = newFixture("cancel");
        insertPendingDecision(f.campaignId(), f.npcId());

        assertError(post("/api/campaigns/" + f.campaignId() + "/cancel", null, f.shopToken()),
                HttpStatus.CONFLICT, ErrorCode.AI_PENDING_BLOCKS.code());
        assertThat(campaignStatus(f.campaignId())).as("拒绝时战役状态不变").isEqualTo("PREPARING");
    }

    // ============================================================ 5. 场次：finish

    @Test
    void finishSessionIsBlockedWhileDecisionPending() {
        Fixture f = newFixture("sess_finish");
        String sessionId = createSession(f.campaignId(), f.shopToken());
        insertPendingDecision(f.campaignId(), f.npcId());

        assertError(post("/api/sessions/" + sessionId + "/finish", null, f.shopToken()),
                HttpStatus.CONFLICT, ErrorCode.AI_PENDING_BLOCKS.code());
        assertThat(sessionStatus(sessionId)).as("拒绝时场次状态不变").isEqualTo("PLANNED");
    }

    // ============================================================ 6. 场次：cancel

    @Test
    void cancelSessionIsBlockedWhileDecisionPending() {
        Fixture f = newFixture("sess_cancel");
        String sessionId = createSession(f.campaignId(), f.shopToken());
        insertPendingDecision(f.campaignId(), f.npcId());

        assertError(post("/api/sessions/" + sessionId + "/cancel", null, f.shopToken()),
                HttpStatus.CONFLICT, ErrorCode.AI_PENDING_BLOCKS.code());
        assertThat(sessionStatus(sessionId)).as("拒绝时场次状态不变").isEqualTo("PLANNED");
    }

    // ============================================================ 正控 1：本来就没有待审

    @Test
    void writesSucceedWhenNoDecisionIsPending() {
        Fixture f = newFixture("clear");

        // 位置：放位 / 离场都 200
        assertThat(placeOk(f.shopToken(), f.npcId(), f.mapId(), 0, 0).get("status"))
                .isEqualTo("ON_MAP");
        assertThat(leave(f.shopToken(), f.npcId(), null).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 场次：结束 / 取消都 200
        String sessionToFinish = createSession(f.campaignId(), f.shopToken());
        String sessionToCancel = createSession(f.campaignId(), f.shopToken());
        assertThat(post("/api/sessions/" + sessionToFinish + "/finish", null, f.shopToken()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(post("/api/sessions/" + sessionToCancel + "/cancel", null, f.shopToken()).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 战役：结束 200
        assertThat(post("/api/campaigns/" + f.campaignId() + "/finish", null, f.shopToken()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(campaignStatus(f.campaignId())).isEqualTo("COMPLETED");
    }

    // ============================================================ 正控 2：处置之后恢复

    @Test
    void disposedDecisionRestoresCampaignAndSessionWrites() {
        Fixture f = newFixture("disposed");
        String sessionId = createSession(f.campaignId(), f.shopToken());
        String decisionId = insertPendingDecision(f.campaignId(), f.npcId());

        // 待审窗口期：结束战役 / 取消场次都被拦
        assertError(post("/api/campaigns/" + f.campaignId() + "/finish", null, f.shopToken()),
                HttpStatus.CONFLICT, ErrorCode.AI_PENDING_BLOCKS.code());
        assertError(post("/api/sessions/" + sessionId + "/cancel", null, f.shopToken()),
                HttpStatus.CONFLICT, ErrorCode.AI_PENDING_BLOCKS.code());

        // 主持人处置完（状态离开 PENDING_REVIEW / SUSPENDED）→ 同一批端点恢复 200
        updateDecisionStatus(decisionId, AiCodes.APPROVED);
        assertThat(post("/api/sessions/" + sessionId + "/cancel", null, f.shopToken()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        String sessionToFinish = createSession(f.campaignId(), f.shopToken());
        assertThat(post("/api/sessions/" + sessionToFinish + "/finish", null, f.shopToken()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(post("/api/campaigns/" + f.campaignId() + "/finish", null, f.shopToken()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(campaignStatus(f.campaignId())).as("恢复后真的走到终态").isEqualTo("COMPLETED");
    }

    // ============================================================ 顺序：归属 / 权限先于闸门

    @Test
    void ownershipChecksComeBeforeGate() {
        Fixture f = newFixture("order");
        insertPendingDecision(f.campaignId(), f.npcId());
        String otherShop = createShopAndLogin(login("order_other"));

        // ① 卡存在但不是调用者的 → 40302（不能被 40942 掩盖）
        assertError(place(otherShop, f.npcId(), f.mapId(), 0, 0),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER.code());
        // ② 卡不存在（对调用方不可见）→ 40406
        assertError(place(f.shopToken(), "it_gate_missing_" + suffix, f.mapId(), 0, 0),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND.code());
        // ③ 战役不是他的 → 40411（战役结束 / 取消与场次结束 / 取消共用这条归属判定）
        assertError(post("/api/campaigns/" + f.campaignId() + "/finish", null, otherShop),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND.code());
        assertError(post("/api/campaigns/" + f.campaignId() + "/cancel", null, otherShop),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND.code());
        String sessionId = createSession(f.campaignId(), f.shopToken());
        assertError(post("/api/sessions/" + sessionId + "/finish", null, otherShop),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND.code());
        assertError(post("/api/sessions/" + sessionId + "/cancel", null, otherShop),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND.code());

        // ④ 我的卡 + 别人的图 → 40407（地图可见性先于闸门）
        Fixture other = newFixture("order_other_map");
        assertError(place(f.shopToken(), f.npcId(), other.mapId(), 0, 0),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND.code());

        // ⑤ 闸门先于其余业务校验（§47.2 第 3 条）：已完结战役上还有待审（异常数据）时，
        //    给的是 40942 而不是「状态不允许」40902——顺序钉在这里，改了顺序本用例必红。
        Fixture terminal = newFixture("order_terminal");
        assertThat(post("/api/campaigns/" + terminal.campaignId() + "/finish", null, terminal.shopToken())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        insertPendingDecision(terminal.campaignId(), terminal.npcId());
        assertError(post("/api/campaigns/" + terminal.campaignId() + "/finish", null, terminal.shopToken()),
                HttpStatus.CONFLICT, ErrorCode.AI_PENDING_BLOCKS.code());
    }

    // ============================================================ 夹具

    private record Fixture(String shopToken, String mapId, String campaignId, String npcId) {
    }

    /**
     * 一个「剧本（已发布 / 已上架）→ 章节（已发布）→ 地图 → 战役（筹备中 = OPEN）」的场景，
     * 外加一张店家自己的 NPC 卡。地图与战役挂在**同一个剧本**下，§47.2 的
     * 「地图 → 章节 → 剧本 → 战役」链路才成立。
     */
    private Fixture newFixture(String label) {
        String shopToken = createShopAndLogin(login(label));
        String scenarioId = newScenario(shopToken, label);
        String chapterId = newChapter(shopToken, scenarioId, label);
        // 批次 27（契约 §34.2 第 1 行）：剧本发布会要求章节先全部发布；建战役要求剧本已上架。
        assertThat(post("/api/chapters/" + chapterId + "/publish", null, shopToken).getStatusCode())
                .as("发布章节应当成功").isEqualTo(HttpStatus.OK);
        assertThat(post("/api/scenarios/" + scenarioId + "/publish", null, shopToken).getStatusCode())
                .as("发布剧本应当成功").isEqualTo(HttpStatus.OK);
        shelveScenario(shopToken, scenarioId, label);

        String mapId = newMapForChapter(shopToken, chapterId, label);
        String campaignId = newCampaign(shopToken, scenarioId, label);
        String npcId = newNpc(shopToken, label);
        return new Fixture(shopToken, mapId, campaignId, npcId);
    }

    private String login(String label) {
        return "it_gate_" + label + "_" + suffix;
    }

    private String newScenario(String token, String label) {
        ResponseEntity<Map> resp = post("/api/scenarios",
                Map.of("scenarioName", "闸门测试剧本_" + label + "_" + suffix), token);
        assertThat(resp.getStatusCode()).as("建剧本应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("scenarioId").toString();
    }

    private String newChapter(String token, String scenarioId, String label) {
        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "闸门测试章节_" + label + "_" + suffix,
                        "chapterContent", "正文"), token);
        assertThat(resp.getStatusCode()).as("建章节应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("chapterId").toString();
    }

    /** 把剧本挂上自己的书架——建战役的前置（§14.3 校验 2 / 校验 15）。 */
    private void shelveScenario(String token, String scenarioId, String label) {
        ResponseEntity<Map> shelf = post("/api/bookshelves",
                Map.of("bookshelfName", "闸门测试书架_" + label + "_" + suffix), token);
        assertThat(shelf.getStatusCode()).as("建书架应当成功：%s", shelf.getBody()).isEqualTo(HttpStatus.OK);
        String bookshelfId = data(shelf).get("bookshelfId").toString();
        assertThat(post("/api/bookshelves/" + bookshelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), token).getStatusCode())
                .as("上架应当成功").isEqualTo(HttpStatus.OK);
    }

    private String newMapForChapter(String token, String chapterId, String label) {
        ResponseEntity<Map> resp = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", "闸门测试图_" + label + "_" + suffix,
                "rowCount", 3, "colCount", 3, "mapType", "INDOOR"), token);
        assertThat(resp.getStatusCode()).as("建图应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapId").toString();
    }

    private String newCampaign(String token, String scenarioId, String label) {
        ResponseEntity<Map> resp = post("/api/campaigns",
                Map.of("campaignName", "闸门测试战役_" + label + "_" + suffix, "scenarioId", scenarioId),
                token);
        assertThat(resp.getStatusCode()).as("建战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignId").toString();
    }

    /** 店家自己的 NPC 卡；顺手把体力写到"走一步不会缺"（与 PositionFlowTest 同一套夹具口径）。 */
    private String newNpc(String token, String label) {
        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", "闸门测试NPC_" + label + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("建 NPC 应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        String characterId = data(resp).get("characterId").toString();
        jdbc.update("update public.t_character set level = 10, agility = 0, "
                + "stamina_point = 20, max_stamina_point = 20 where character_id = ?", characterId);
        return characterId;
    }

    private String createSession(String campaignId, String shopToken) {
        // 与其他 FlowTest 同一种请求形态：只有计划开始时间（局部 ISO，秒级）。
        String plannedStartAt = LocalDateTime.now().plusDays(1).withNano(0).toString();
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/sessions",
                Map.of("plannedStartAt", plannedStartAt), shopToken);
        assertThat(resp.getStatusCode()).as("排场次应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("sessionId").toString();
    }

    /**
     * 造一条**待审**决策行（`PENDING_REVIEW`，`review_deadline_at = now + 60s` 所以不会被惰性超时）。
     *
     * 为什么可以直接落库：本类验的是 6 个端点**读闸门**的行为。发起决策 / 落待审是 `AiFlowTest`
     * 的判据；把它复制过来只会让本类多起一个假 AI 中心，两件事互相绑定。
     */
    private String insertPendingDecision(String campaignId, String characterId) {
        return insertDecision(campaignId, characterId, AiCodes.PENDING_REVIEW,
                LocalDateTime.now().plusSeconds(AiCodes.REVIEW_TIMEOUT_SECONDS));
    }

    private String insertDecision(String campaignId, String characterId, String status,
                                  LocalDateTime reviewDeadlineAt) {
        String decisionId = UserService.newId();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_ai_decision (decision_id, request_id, attempt_no, campaign_id, "
                        + "character_id, status, action_type, review_deadline_at, created_at, updated_at) "
                        + "values (?, ?, 1, ?, ?, ?, ?, ?, ?, ?)",
                decisionId, UserService.newId(), campaignId, characterId, status, AiCodes.SAY,
                reviewDeadlineAt, now, now);
        return decisionId;
    }

    /** 模拟「主持人已处置」：让状态离开 `PENDING_REVIEW` / `SUSPENDED` 这两个窗口态。 */
    private void updateDecisionStatus(String decisionId, String status) {
        jdbc.update("update public.t_ai_decision set status = ?, updated_at = ? where decision_id = ?",
                status, LocalDateTime.now(), decisionId);
    }

    // ---------- 发请求 ----------

    private ResponseEntity<Map> place(String token, String characterId, String mapId, int rowNo, int colNo) {
        return put("/api/characters/" + characterId + "/position",
                Map.of("mapId", mapId, "rowNo", rowNo, "colNo", colNo), token);
    }

    private Map<String, Object> placeOk(String token, String characterId, String mapId, int rowNo, int colNo) {
        ResponseEntity<Map> resp = place(token, characterId, mapId, rowNo, colNo);
        assertThat(resp.getStatusCode()).as("放位应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> leave(String token, String characterId, String mapId) {
        String path = "/api/characters/" + characterId + "/position/leave";
        if (mapId != null) {
            path = path + "?mapId=" + mapId;
        }
        return post(path, null, token);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, int code) {
        assertThat(resp.getStatusCode()).as("错误响应的 HTTP 状态：%s", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody().get("code")).as("错误响应的业务码").isEqualTo(code);
    }

    // ---------- 读库（拒绝不留痕 / 状态不变） ----------

    private int countPositions(String characterId, String mapId) {
        return jdbc.queryForObject("select count(*) from public.t_character_position "
                + "where character_id = ? and map_id = ?", Integer.class, characterId, mapId);
    }

    private String positionStatus(String characterId, String mapId) {
        return jdbc.queryForObject("select status from public.t_character_position "
                + "where character_id = ? and map_id = ?", String.class, characterId, mapId);
    }

    private String campaignStatus(String campaignId) {
        return jdbc.queryForObject("select status from public.t_campaign where campaign_id = ?",
                String.class, campaignId);
    }

    private String sessionStatus(String sessionId) {
        return jdbc.queryForObject("select status from public.t_session where session_id = ?",
                String.class, sessionId);
    }
}

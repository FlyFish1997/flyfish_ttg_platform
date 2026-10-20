package com.flyfish.prd;

import com.flyfish.prd.campaign.AttendanceStatuses;
import com.flyfish.prd.campaign.CampaignStatuses;
import com.flyfish.prd.campaign.MemberStatuses;
import com.flyfish.prd.campaign.SessionStatuses;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 开团的端到端测试（契约 {@code docs/接口契约.md} §14.3 端点 / §14.4 字段 / §14.6 裁定）。
 *
 * 覆盖四块：
 * 1. **战役**：开团前必须"剧本在我书架上（且是上架状态）+ 已发布"；`/mine` 只给未结束的，
 *    历史走 `/history`（带 `attendanceSummary`）；结束 / 取消是**改状态不删行**。
 * 2. **成员**：只有店家能拉（玩家调写接口 → 40300，**没有自助报名**）；目标是玩家；
 *    重复拉 → 40912；移出是改状态（可用 jdbc 查库证明行还在、再拉回是复用同一行）。
 * 3. **场次**：编号自增；开始后**状态仍是 `计划中`**（§14.6），靠 `actualStartAt` 表达"进行中"；
 *    结束写进度章节（必须属于该战役的剧本 → 否则 40402）；取消是终态。
 * 4. **出勤**：`GET` 给在团成员名单、没记的 `status = null`；`PUT` 批量 upsert 后返回全量；
 *    非成员 → 40000；四种状态。
 *
 * 另外两条独立的读法：**非参与者一律 40411**（不是 403）；**派生字段必须拼好**
 * （`scenarioName` / `shopName` / `memberCount` / `sessionCount` / `nextSessionAt` /
 * `progressChapterName` / `attendanceSummary` / `myAttendance`）——§14.4 明写"禁止前端 join"。
 */
class CampaignFlowTest extends AbstractApiTest {

    // ==================== 建战役 ====================

    @Test
    void shopCanCreateCampaignAndDerivedFieldsAreFilled() {
        String token = createShopAndLogin("it_cp_new_" + suffix);
        String scenarioId = shelveNewScenario(token, "开团用的剧本");

        ResponseEntity<Map> resp = post("/api/campaigns", Map.of(
                "campaignName", "周末团",
                "scenarioId", scenarioId,
                "summary", "第一次开团",
                "playerLimit", 4,
                "startDate", "2026-10-20"), token);

        assertThat(resp.getStatusCode()).as("建战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("campaignId")).isNotNull();
        assertThat(body.get("campaignName")).isEqualTo("周末团");
        // shop_id 由服务端按当前登录用户填，不是请求里给的
        assertThat(body.get("shopId")).isEqualTo(userIdOf(token));
        assertThat(body.get("scenarioId")).isEqualTo(scenarioId);
        assertThat(body.get("status")).isEqualTo(CampaignStatuses.PREPARING);
        assertThat(body.get("playerLimit")).isEqualTo(4);
        assertThat(body.get("startDate")).isEqualTo("2026-10-20");
        // 派生字段：前端不许多次请求自己 join
        assertThat(body.get("scenarioName")).as("派生字段 scenarioName 必须拼好")
                .isEqualTo("开团用的剧本_" + suffix);
        assertThat(body.get("memberCount")).isEqualTo(0);
        assertThat(body.get("sessionCount")).isEqualTo(0);
        assertThat(body.get("nextSessionAt")).isNull();
    }

    /** **校验第 2 条**：剧本没上架（或别人的剧本）就不能开团 → 40405。 */
    @Test
    void campaignScenarioMustBeShelvedOnMyShelf() {
        String shop = createShopAndLogin("it_cp_shelf1_" + suffix);
        String other = createShopAndLogin("it_cp_shelf2_" + suffix);

        // 自己建的剧本，但**没上架** → 不在书架上
        String unshelvedScenario = createScenario(shop, "没上架的剧本");
        ResponseEntity<Map> notShelved = post("/api/campaigns",
                Map.of("campaignName", "开不了", "scenarioId", unshelvedScenario), shop);
        assertThat(notShelved.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(notShelved.getBody().get("code")).isEqualTo(ErrorCode.SHELF_ENTRY_NOT_FOUND.code());

        // 剧本压根不存在 → 40401（与"不在书架上"分开）
        ResponseEntity<Map> missing = post("/api/campaigns",
                Map.of("campaignName", "开不了", "scenarioId", "it_no_such_scenario_" + suffix), shop);
        assertThat(missing.getBody().get("code")).isEqualTo(ErrorCode.SCENARIO_NOT_FOUND.code());

        // 别人书架上架着的剧本，不是我的 → 也不在我的书架上
        String theirScenario = shelveNewScenario(other, "别人家的剧本");
        ResponseEntity<Map> theirs = post("/api/campaigns",
                Map.of("campaignName", "蹭团", "scenarioId", theirScenario), shop);
        assertThat(theirs.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(theirs.getBody().get("code")).isEqualTo(ErrorCode.SHELF_ENTRY_NOT_FOUND.code());
    }

    /** **已下架不算**（§14.6）：下架之后就不能拿它开团了。 */
    @Test
    void delistedScenarioCannotStartCampaign() {
        String token = createShopAndLogin("it_cp_delist_" + suffix);
        String scenarioId = createScenario(token, "会下架的剧本");
        String chapterId = createChapter(token, scenarioId, 1, "第一章", "正文");
        // 批次 27（契约 §34.2 第 1 行）：发布剧本的前置是章节全部已发布
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = newBookshelf(token);
        post("/api/bookshelves/" + bookshelfId + "/scenarios", Map.of("scenarioId", scenarioId), token);

        // 上架时能开
        assertThat(createCampaign(token, scenarioId, "上架时能开")).isNotBlank();

        // 下架之后开第二团 → 40405
        post("/api/bookshelves/" + bookshelfId + "/scenarios/" + scenarioId + "/delist", null, token);
        ResponseEntity<Map> afterDelist = post("/api/campaigns",
                Map.of("campaignName", "下架后开不了", "scenarioId", scenarioId), token);

        assertThat(afterDelist.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(afterDelist.getBody().get("code")).isEqualTo(ErrorCode.SHELF_ENTRY_NOT_FOUND.code());
    }

    /** 玩家不能建战役（应用层校验第 1 条 / §14.1 权限矩阵）→ 40300。 */
    @Test
    void playerCannotCreateCampaign() {
        String token = createUserAndLogin("it_cp_player_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> resp = post("/api/campaigns",
                Map.of("campaignName", "玩家的团", "scenarioId", "x"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
    }

    // ==================== 我的战役 / 历史 ====================

    /** `/mine` **只返回未结束的**；已完结 / 已取消走 `/history`（§14.6）。 */
    @Test
    void mineOnlyReturnsOpenCampaignsAndHistoryOnlyTerminalOnes() {
        String token = createShopAndLogin("it_cp_mine_" + suffix);
        String scenarioId = shelveNewScenario(token, "分开两个列表");
        String open = createCampaign(token, scenarioId, "进行中的团");
        String done = createCampaign(token, scenarioId, "已完结的团");
        String cancelled = createCampaign(token, scenarioId, "已取消的团");
        post("/api/campaigns/" + done + "/finish", null, token);
        post("/api/campaigns/" + cancelled + "/cancel", null, token);

        List<String> mineIds = dataList(get("/api/campaigns/mine", token)).stream()
                .map(row -> row.get("campaignId").toString()).toList();
        assertThat(mineIds).contains(open).doesNotContain(done, cancelled);

        List<Map<String, Object>> history = dataList(get("/api/campaigns/history", token));
        assertThat(history.stream().map(row -> row.get("campaignId").toString()).toList())
                .contains(done, cancelled).doesNotContain(open);
        // 历史项是 CampaignView + 嵌套 attendanceSummary（§14.6：不摊平成四个字段）
        Map<String, Object> one = history.stream()
                .filter(row -> done.equals(row.get("campaignId").toString())).findFirst().orElseThrow();
        assertThat(one.get("scenarioName")).isEqualTo("分开两个列表_" + suffix);
        assertThat(one.get("attendanceSummary")).isInstanceOf(Map.class);
        assertThat(((Map<?, ?>) one.get("attendanceSummary")).get("present")).isEqualTo(0);
    }

    /** 结束 / 取消是**改状态不删行**，且都是终态（再来一次 → 40902）。 */
    @Test
    void finishAndCancelAreTerminalButDoNotDeleteTheRow() {
        String token = createShopAndLogin("it_cp_term_" + suffix);
        String scenarioId = shelveNewScenario(token, "终态");
        String finished = createCampaign(token, scenarioId, "要结束的团");
        String cancelled = createCampaign(token, scenarioId, "要取消的团");

        ResponseEntity<Map> done = post("/api/campaigns/" + finished + "/finish", null, token);
        assertThat(done.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(done).get("status")).isEqualTo(CampaignStatuses.COMPLETED);
        assertThat(data(done).get("endDate")).isNotNull();

        ResponseEntity<Map> cancelledResp = post("/api/campaigns/" + cancelled + "/cancel", null, token);
        assertThat(data(cancelledResp).get("status")).isEqualTo(CampaignStatuses.CANCELLED);

        // 终态再结束 / 再取消 → 40902
        assertThat(post("/api/campaigns/" + finished + "/finish", null, token).getBody().get("code"))
                .isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
        assertThat(post("/api/campaigns/" + finished + "/cancel", null, token).getBody().get("code"))
                .isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());

        // **行还在**（约定 2：改状态不删行）——这条权限测试照不到，只能查库
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign where campaign_id = ?", Integer.class, finished))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select status from public.t_campaign where campaign_id = ?", String.class, finished))
                .isEqualTo(CampaignStatuses.COMPLETED);
    }

    /** 改战役：名字 / 简介 / 人数上限 / 起止日期；**剧本换不了**（§14.6）。 */
    @Test
    void campaignCanBeUpdatedButScenarioCannotBeSwitched() {
        String token = createShopAndLogin("it_cp_upd_" + suffix);
        String scenarioId = shelveNewScenario(token, "改战役");
        String campaignId = createCampaign(token, scenarioId, "原名字");

        ResponseEntity<Map> resp = put("/api/campaigns/" + campaignId, Map.of(
                "campaignName", "新名字",
                "summary", "新简介",
                "playerLimit", 6,
                "startDate", "2026-11-01",
                "endDate", "2026-12-01"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("campaignName")).isEqualTo("新名字");
        assertThat(body.get("summary")).isEqualTo("新简介");
        assertThat(body.get("playerLimit")).isEqualTo(6);
        assertThat(body.get("endDate")).isEqualTo("2026-12-01");
        // 请求体里根本没有 scenarioId 这一项，原值保持不变
        assertThat(body.get("scenarioId")).isEqualTo(scenarioId);

        // 结团日期早于开团日期 → 40000（两个日期都给了还倒着，是明确的输入错误）
        assertThat(put("/api/campaigns/" + campaignId,
                Map.of("startDate", "2026-12-31", "endDate", "2026-01-01"), token)
                .getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    // ==================== 拉人 ====================

    /** **只有店家能拉**（用户明确口径）：玩家调 → 40300，别的店家 → 40411，没有自助报名。 */
    @Test
    void onlyTheOwningShopCanAddMembers() {
        String owner = createShopAndLogin("it_cp_add1_" + suffix);
        String other = createShopAndLogin("it_cp_add2_" + suffix);
        String playerToken = createUserAndLogin("it_cp_add3_" + suffix, Roles.PLAYER);
        String campaignId = createCampaign(owner, shelveNewScenario(owner, "拉人"), "拉人团");

        // 玩家自己报名 —— 唯一能加人的接口就是这一个，而它挂 SHOP_OR_ADMIN
        ResponseEntity<Map> byPlayer = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", userIdOf(playerToken)), playerToken);
        assertThat(byPlayer.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(byPlayer.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());

        // 别的店家：这张战役对他不可见 → 40411（不是 40302）
        ResponseEntity<Map> byOtherShop = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", userIdOf(playerToken)), other);
        assertThat(byOtherShop.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(byOtherShop.getBody().get("code")).isEqualTo(ErrorCode.CAMPAIGN_NOT_FOUND.code());
    }

    /** 目标是店家 / 管理员 → 40000；不存在 → 40400；重复拉 → 40912；成功项带登录名与昵称。 */
    @Test
    void memberTargetMustBeAPlayerAndDuplicateIs40912() {
        String owner = createShopAndLogin("it_cp_add4_" + suffix);
        String anotherShop = createShopAndLogin("it_cp_add5_" + suffix);
        String playerToken = createUserAndLogin("it_cp_add6_" + suffix, Roles.PLAYER);
        String playerId = userIdOf(playerToken);
        String campaignId = createCampaign(owner, shelveNewScenario(owner, "拉人校验"), "拉人校验团");

        ResponseEntity<Map> shopTarget = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", userIdOf(anotherShop)), owner);
        assertThat(shopTarget.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(shopTarget.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        ResponseEntity<Map> missingTarget = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", "it_no_such_user_" + suffix), owner);
        assertThat(missingTarget.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missingTarget.getBody().get("code")).isEqualTo(ErrorCode.NOT_FOUND.code());

        ResponseEntity<Map> added = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", playerId), owner);
        assertThat(added.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> member = data(added);
        assertThat(member.get("userId")).isEqualTo(playerId);
        assertThat(member.get("status")).isEqualTo(MemberStatuses.ACTIVE);
        assertThat(member.get("loginName")).isEqualTo("it_cp_add6_" + suffix);
        assertThat(member.get("nickname")).isEqualTo("it_cp_add6_" + suffix);

        ResponseEntity<Map> duplicate = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", playerId), owner);
        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(duplicate.getBody().get("code")).isEqualTo(ErrorCode.CAMPAIGN_MEMBER_EXISTS.code());

        // memberCount 是派生字段
        assertThat(data(get("/api/campaigns/" + campaignId, owner)).get("memberCount")).isEqualTo(1);
    }

    /** 移出成员是**改状态不删行**；再拉回来**复用同一行**（唯一约束决定不能插新行）。 */
    @Test
    void removedMemberKeepsItsRowAndCanBeReAdded() {
        String owner = createShopAndLogin("it_cp_rm_" + suffix);
        String playerToken = createUserAndLogin("it_cp_rm2_" + suffix, Roles.PLAYER);
        String campaignId = createCampaign(owner, shelveNewScenario(owner, "退团"), "退团团");
        String memberId = addMember(owner, campaignId, userIdOf(playerToken));

        ResponseEntity<Map> removed = post(
                "/api/campaigns/" + campaignId + "/members/" + memberId + "/remove", null, owner);
        assertThat(removed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(removed).get("status")).isEqualTo(MemberStatuses.LEFT);
        assertThat(data(get("/api/campaigns/" + campaignId, owner)).get("memberCount")).isEqualTo(0);
        // 行还在（改状态不删行）
        assertThat(jdbc.queryForObject(
                "select status from public.t_campaign_member where member_id = ?", String.class, memberId))
                .isEqualTo(MemberStatuses.LEFT);

        // 再拉回来 → 复用同一行（memberId 不变、表里仍只有一行）
        ResponseEntity<Map> again = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", userIdOf(playerToken)), owner);
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(again).get("memberId")).isEqualTo(memberId);
        assertThat(data(again).get("status")).isEqualTo(MemberStatuses.ACTIVE);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_member where campaign_id = ?", Integer.class, campaignId))
                .isEqualTo(1);

        // 已经在团了，再"移出"第二次 → 40902
        post("/api/campaigns/" + campaignId + "/members/" + memberId + "/remove", null, owner);
        assertThat(post("/api/campaigns/" + campaignId + "/members/" + memberId + "/remove", null, owner)
                .getBody().get("code")).isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
    }

    /**
     * **§14.6 裁定 D5b**：移出成员（`LEFT`）之后——
     * ① **详情 / 成员 / 场次 / 我的出勤四个读口子全部 40411**（移出的语义就是"他不再参与"，
     *    否则等于没移出：人还在群里看排期）；
     * ② **但 `/joined/history` 仍看得到他打过的那场已结束战役与自己的出勤**——
     *    那是历史数据，不该被退团抹掉。
     *
     * 这条用例的两半**必须同时成立**：只验①会把历史一起收紧（误伤），只验②漏掉移出的真实效果。
     * 先断言"移出前他看得到"，才能证明后面的 40411 是**移出造成的**，而不是别的原因。
     */
    @Test
    void removedMemberLosesDetailButKeepsHistory() {
        String owner = createShopAndLogin("it_cp_d5b1_" + suffix);
        String player = createUserAndLogin("it_cp_d5b2_" + suffix, Roles.PLAYER);
        String campaignId = createCampaign(owner, shelveNewScenario(owner, "退团后的可见性"), "退团可见性");
        String memberId = addMember(owner, campaignId, userIdOf(player));
        String sessionId = createSession(owner, campaignId, "2026-11-20T19:00:00");
        put("/api/sessions/" + sessionId + "/attendance",
                Map.of("records", List.of(Map.of("userId", userIdOf(player), "status", AttendanceStatuses.PRESENT))), owner);
        post("/api/sessions/" + sessionId + "/finish", null, owner);

        // 移出**之前**：在团 → 四个读口子都看得到（这是后面 40411 的对照）
        assertThat(get("/api/campaigns/" + campaignId, player).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/api/campaigns/" + campaignId + "/members", player).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/api/campaigns/" + campaignId + "/sessions", player).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(get("/api/sessions/" + sessionId + "/attendance/me", player)).get("status"))
                .isEqualTo(AttendanceStatuses.PRESENT);

        post("/api/campaigns/" + campaignId + "/members/" + memberId + "/remove", null, owner);

        // ① 移出之后：四个读口子全部 40411
        for (String path : List.of(
                "/api/campaigns/" + campaignId,
                "/api/campaigns/" + campaignId + "/members",
                "/api/campaigns/" + campaignId + "/sessions",
                "/api/sessions/" + sessionId + "/attendance/me")) {
            ResponseEntity<Map> afterRemove = get(path, player);
            assertThat(afterRemove.getStatusCode()).as("移出后 %s 应当 404", path).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(afterRemove.getBody().get("code")).as("移出后 %s 的错误码", path)
                    .isEqualTo(ErrorCode.CAMPAIGN_NOT_FOUND.code());
        }
        // 店家自己不受影响
        assertThat(get("/api/campaigns/" + campaignId, owner).getStatusCode()).isEqualTo(HttpStatus.OK);

        // ② 战役结束之后：他**仍然**在「历史对局」里看得到这一场与自己的出勤
        post("/api/campaigns/" + campaignId + "/finish", null, owner);

        List<Map<String, Object>> history = dataList(get("/api/campaigns/joined/history", player));
        Map<String, Object> row = history.stream()
                .filter(item -> campaignId.equals(item.get("campaignId").toString())).findFirst()
                .orElseThrow(() -> new AssertionError("退团不该抹掉历史对局"));
        @SuppressWarnings("unchecked")
        Map<String, Object> mine = (Map<String, Object>) row.get("myAttendance");
        assertThat(mine.get("present")).as("他自己的历史出勤不该被退团抹掉").isEqualTo(1);
        assertThat(row.get("status")).isEqualTo(CampaignStatuses.COMPLETED);

        // 而「我参加的战役（在团）」里不该再有它——他已经退团了
        assertThat(dataList(get("/api/campaigns/joined", player)).stream()
                .map(item -> item.get("campaignId").toString()).toList()).doesNotContain(campaignId);
    }

    // ==================== 场次 ====================

    /** 编号自增 + 派生字段（`nextSessionAt` / `progressChapterName`）。 */
    @Test
    void sessionNumbersIncrementAndDerivedFieldsAreFilled() {
        String owner = createShopAndLogin("it_cp_sess_" + suffix);
        String scenarioId = createScenario(owner, "场次");
        String chapterId = createChapter(owner, scenarioId, 1, "第一章", "正文");
        // 批次 27（契约 §34.2 第 1 行）：章节先发布，剧本才能发布
        post("/api/chapters/" + chapterId + "/publish", null, owner);
        post("/api/scenarios/" + scenarioId + "/publish", null, owner);
        shelve(owner, scenarioId);
        String campaignId = createCampaign(owner, scenarioId, "排场次");

        ResponseEntity<Map> first = post("/api/campaigns/" + campaignId + "/sessions",
                Map.of("plannedStartAt", "2026-11-01T19:00:00", "plannedEndAt", "2026-11-01T23:00:00"), owner);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(first).get("sessionNo")).isEqualTo(1);
        assertThat(data(first).get("status")).isEqualTo(SessionStatuses.PLANNED);

        ResponseEntity<Map> second = post("/api/campaigns/" + campaignId + "/sessions",
                Map.of("plannedStartAt", "2026-11-08T19:00:00"), owner);
        String secondSessionId = data(second).get("sessionId").toString();
        assertThat(data(second).get("sessionNo")).isEqualTo(2);

        // sessionCount 与 nextSessionAt（计划中场次里最早的那一个）
        Map<String, Object> detail = data(get("/api/campaigns/" + campaignId, owner));
        assertThat(detail.get("sessionCount")).isEqualTo(2);
        assertThat(detail.get("nextSessionAt")).isEqualTo("2026-11-01T19:00:00");

        // 结束第一场：写进度章节 → progressChapterName 派生出来
        String firstSessionId = data(first).get("sessionId").toString();
        ResponseEntity<Map> finished = post("/api/sessions/" + firstSessionId + "/finish",
                Map.of("progressChapterId", chapterId, "summary", "打完第一章"), owner);
        assertThat(finished.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> finishedBody = data(finished);
        assertThat(finishedBody.get("status")).isEqualTo(SessionStatuses.FINISHED);
        assertThat(finishedBody.get("progressChapterId")).isEqualTo(chapterId);
        assertThat(finishedBody.get("progressChapterName")).as("派生字段 progressChapterName 必须拼好")
                .isEqualTo("第一章");
        assertThat(finishedBody.get("actualEndAt")).isNotNull();

        // 进度真源在 T_SESSION 上（战役表不加进度列）
        assertThat(jdbc.queryForObject(
                "select progress_chapter_id from public.t_session where session_id = ?",
                String.class, firstSessionId)).isEqualTo(chapterId);
        // 第二场还没结束 → 不受影响
        assertThat(dataList(get("/api/campaigns/" + campaignId + "/sessions", owner)).stream()
                .filter(row -> secondSessionId.equals(row.get("sessionId").toString()))
                .findFirst().orElseThrow().get("progressChapterId")).isNull();
    }

    /** 进度章节必须属于该战役的剧本（校验第 5 条）→ 40402。 */
    @Test
    void progressChapterMustBelongToTheCampaignScenario() {
        String owner = createShopAndLogin("it_cp_prog_" + suffix);
        String scenarioId = shelveNewScenario(owner, "进度章节");
        String campaignId = createCampaign(owner, scenarioId, "进度校验");
        String sessionId = createSession(owner, campaignId, "2026-11-02T19:00:00");

        // 另一个剧本的章节（存在，但不属于这个战役的剧本）
        String otherScenario = createScenario(owner, "另一个剧本");
        String otherChapter = createChapter(owner, otherScenario, 1, "别家的第一章", "正文");
        ResponseEntity<Map> wrongChapter = post("/api/sessions/" + sessionId + "/finish",
                Map.of("progressChapterId", otherChapter), owner);
        assertThat(wrongChapter.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(wrongChapter.getBody().get("code")).isEqualTo(ErrorCode.CHAPTER_NOT_FOUND.code());

        // 章节不存在 → 同样 40402
        assertThat(post("/api/sessions/" + sessionId + "/finish",
                Map.of("progressChapterId", "it_no_such_chapter_" + suffix), owner)
                .getBody().get("code")).isEqualTo(ErrorCode.CHAPTER_NOT_FOUND.code());

        // 两个字段都可选（§14.6）：不传章节也能结束，进度留空
        ResponseEntity<Map> noProgress = post("/api/sessions/" + sessionId + "/finish", null, owner);
        assertThat(noProgress.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(noProgress).get("progressChapterId")).isNull();
        assertThat(data(noProgress).get("status")).isEqualTo(SessionStatuses.FINISHED);

        // 已结束再结束 → 40902
        assertThat(post("/api/sessions/" + sessionId + "/finish", null, owner).getBody().get("code"))
                .isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
    }

    /**
     * **`SESSION_STATUS` 没有"进行中"**（§14.6）：开始后状态**仍是 `计划中`**，
     * 靠 `actualStartAt != null && actualEndAt == null` 表达进行中；"开始 → 结束"这条路要通。
     */
    @Test
    void startKeepsSessionPlannedAndMarksActualStart() {
        String owner = createShopAndLogin("it_cp_start_" + suffix);
        String campaignId = createCampaign(owner, shelveNewScenario(owner, "开始一场"), "开始");
        String sessionId = createSession(owner, campaignId, "2026-11-03T19:00:00");

        ResponseEntity<Map> started = post("/api/sessions/" + sessionId + "/start", null, owner);
        assertThat(started.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(started);
        assertThat(body.get("status")).as("开始后状态仍是计划中（字典里没有进行中）")
                .isEqualTo(SessionStatuses.PLANNED);
        assertThat(body.get("actualStartAt")).isNotNull();
        assertThat(body.get("actualEndAt")).isNull();

        // 开始之后战役从筹备中进到进行中
        assertThat(data(get("/api/campaigns/" + campaignId, owner)).get("status"))
                .isEqualTo(CampaignStatuses.ONGOING);

        // 开始过的场次还能结束
        ResponseEntity<Map> finished = post("/api/sessions/" + sessionId + "/finish", null, owner);
        assertThat(finished.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(finished).get("status")).isEqualTo(SessionStatuses.FINISHED);
        assertThat(data(finished).get("actualEndAt")).isNotNull();

        // 结束之后再开始 → 40902
        assertThat(post("/api/sessions/" + sessionId + "/start", null, owner).getBody().get("code"))
                .isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
    }

    /** 取消本场是终态；改场次（计划时间 / 纪要）能改。 */
    @Test
    void sessionCanBeCancelledAndUpdated() {
        String owner = createShopAndLogin("it_cp_cancel_" + suffix);
        String campaignId = createCampaign(owner, shelveNewScenario(owner, "取消场次"), "取消");
        String sessionId = createSession(owner, campaignId, "2026-11-04T19:00:00");

        ResponseEntity<Map> updated = put("/api/sessions/" + sessionId,
                Map.of("plannedStartAt", "2026-11-04T20:00:00", "summary", "改到八点"), owner);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(updated).get("plannedStartAt")).isEqualTo("2026-11-04T20:00:00");
        assertThat(data(updated).get("summary")).isEqualTo("改到八点");

        ResponseEntity<Map> cancelled = post("/api/sessions/" + sessionId + "/cancel", null, owner);
        assertThat(data(cancelled).get("status")).isEqualTo(SessionStatuses.CANCELLED);
        // 取消过的再取消 / 再结束 → 40902
        assertThat(post("/api/sessions/" + sessionId + "/cancel", null, owner).getBody().get("code"))
                .isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
        assertThat(post("/api/sessions/" + sessionId + "/finish", null, owner).getBody().get("code"))
                .isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
    }

    // ==================== 出勤 ====================

    /**
     * `GET /attendance` 给**在团成员**名单、没记的人 `status = null`；
     * `PUT /attendance` 是批量 upsert，**返回保存后的全量**（§14.6）。
     */
    @Test
    void attendanceRosterShowsUnrecordedMembersAsNullAndPutReturnsFullList() {
        String owner = createShopAndLogin("it_cp_att1_" + suffix);
        String p1 = createUserAndLogin("it_cp_att2_" + suffix, Roles.PLAYER);
        String p2 = createUserAndLogin("it_cp_att3_" + suffix, Roles.PLAYER);
        String campaignId = createCampaign(owner, shelveNewScenario(owner, "出勤"), "出勤团");
        addMember(owner, campaignId, userIdOf(p1));
        addMember(owner, campaignId, userIdOf(p2));
        String sessionId = createSession(owner, campaignId, "2026-11-05T19:00:00");

        List<Map<String, Object>> roster = dataList(get("/api/sessions/" + sessionId + "/attendance", owner));
        assertThat(roster).hasSize(2);
        for (Map<String, Object> row : roster) {
            assertThat(row.get("status")).as("还没记的人 status = null").isNull();
            assertThat(row.get("attendanceId")).isNull();
            assertThat(row.get("loginName")).isNotNull();
            assertThat(row.get("nickname")).isNotNull();
        }

        ResponseEntity<Map> recorded = put("/api/sessions/" + sessionId + "/attendance",
                Map.of("records", List.of(Map.of("userId", userIdOf(p1), "status", AttendanceStatuses.PRESENT))), owner);
        assertThat(recorded.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> after = dataList(recorded);
        assertThat(after).as("PUT 返回保存后的全量").hasSize(2);
        assertThat(after.stream().filter(row -> userIdOf(p1).equals(row.get("userId"))).findFirst()
                .orElseThrow().get("status")).isEqualTo(AttendanceStatuses.PRESENT);
        assertThat(after.stream().filter(row -> userIdOf(p2).equals(row.get("userId"))).findFirst()
                .orElseThrow().get("status")).isNull();

        // 再改一次：upsert 同一行，不是插新行
        put("/api/sessions/" + sessionId + "/attendance",
                Map.of("records", List.of(Map.of("userId", userIdOf(p1), "status", AttendanceStatuses.LATE))), owner);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_session_attendance where session_id = ?",
                Integer.class, sessionId)).isEqualTo(1);
        assertThat(dataList(get("/api/sessions/" + sessionId + "/attendance", owner)).stream()
                .filter(row -> userIdOf(p1).equals(row.get("userId"))).findFirst()
                .orElseThrow().get("status")).isEqualTo(AttendanceStatuses.LATE);
    }

    /** 四种状态都能记，并在历史战役的 `attendanceSummary` 里各算一份（只统计已结束场次）。 */
    @Test
    void attendanceSupportsFourStatusesAndShowsUpInHistorySummary() {
        String owner = createShopAndLogin("it_cp_att4_" + suffix);
        String p1 = createUserAndLogin("it_cp_att5_" + suffix, Roles.PLAYER);
        String p2 = createUserAndLogin("it_cp_att6_" + suffix, Roles.PLAYER);
        String p3 = createUserAndLogin("it_cp_att7_" + suffix, Roles.PLAYER);
        String p4 = createUserAndLogin("it_cp_att8_" + suffix, Roles.PLAYER);
        String campaignId = createCampaign(owner, shelveNewScenario(owner, "四种出勤"), "出勤统计");
        for (String player : List.of(p1, p2, p3, p4)) {
            addMember(owner, campaignId, userIdOf(player));
        }
        String sessionId = createSession(owner, campaignId, "2026-11-06T19:00:00");

        ResponseEntity<Map> resp = put("/api/sessions/" + sessionId + "/attendance", Map.of("records", List.of(
                Map.of("userId", userIdOf(p1), "status", AttendanceStatuses.PRESENT),
                Map.of("userId", userIdOf(p2), "status", AttendanceStatuses.LATE),
                Map.of("userId", userIdOf(p3), "status", AttendanceStatuses.ABSENT),
                Map.of("userId", userIdOf(p4), "status", AttendanceStatuses.LEAVE))), owner);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dataList(resp)).hasSize(4);

        post("/api/sessions/" + sessionId + "/finish", null, owner);
        post("/api/campaigns/" + campaignId + "/finish", null, owner);

        Map<String, Object> historyRow = dataList(get("/api/campaigns/history", owner)).stream()
                .filter(row -> campaignId.equals(row.get("campaignId").toString())).findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) historyRow.get("attendanceSummary");
        assertThat(summary.get("present")).isEqualTo(1);
        assertThat(summary.get("late")).isEqualTo(1);
        assertThat(summary.get("absent")).isEqualTo(1);
        assertThat(summary.get("leave")).isEqualTo(1);
    }

    /** 记出勤的前提是**这个战役的在团成员**（校验第 6 条）；状态只收四个码值。 */
    @Test
    void attendanceRequiresMembershipAndValidStatus() {
        String owner = createShopAndLogin("it_cp_att9_" + suffix);
        String member = createUserAndLogin("it_cp_att10_" + suffix, Roles.PLAYER);
        String outsider = createUserAndLogin("it_cp_att11_" + suffix, Roles.PLAYER);
        String campaignId = createCampaign(owner, shelveNewScenario(owner, "出勤校验"), "出勤校验团");
        addMember(owner, campaignId, userIdOf(member));
        String sessionId = createSession(owner, campaignId, "2026-11-07T19:00:00");

        // 不是成员 → 40000
        ResponseEntity<Map> outsiderResp = put("/api/sessions/" + sessionId + "/attendance",
                Map.of("records", List.of(Map.of("userId", userIdOf(outsider), "status", AttendanceStatuses.PRESENT))), owner);
        assertThat(outsiderResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(outsiderResp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 状态不在四个码值里 → 40000
        assertThat(put("/api/sessions/" + sessionId + "/attendance",
                Map.of("records", List.of(Map.of("userId", userIdOf(member), "status", "SLEEPING"))), owner)
                .getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 一批里有一条不合法 → 整批都不写（全或无）
        put("/api/sessions/" + sessionId + "/attendance",
                Map.of("records", List.of(Map.of("userId", userIdOf(member), "status", AttendanceStatuses.PRESENT))), owner);
        put("/api/sessions/" + sessionId + "/attendance", Map.of("records", List.of(
                Map.of("userId", userIdOf(member), "status", AttendanceStatuses.ABSENT),
                Map.of("userId", userIdOf(outsider), "status", AttendanceStatuses.PRESENT))), owner);
        assertThat(dataList(get("/api/sessions/" + sessionId + "/attendance", owner)).stream()
                .filter(row -> userIdOf(member).equals(row.get("userId"))).findFirst()
                .orElseThrow().get("status")).as("整批拒绝，先写的那条也不生效")
                .isEqualTo(AttendanceStatuses.PRESENT);

        // 出勤是店家侧的写接口：玩家调 → 40300
        assertThat(put("/api/sessions/" + sessionId + "/attendance",
                Map.of("records", List.of(Map.of("userId", userIdOf(member), "status", AttendanceStatuses.PRESENT))),
                member).getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
    }

    // ==================== 玩家侧 ====================

    /** 玩家：我在这一场的出勤（没记 → `status = null` 的 200，前端显示"未记录"）。 */
    @Test
    void myAttendanceIsNullUntilRecorded() {
        String owner = createShopAndLogin("it_cp_me1_" + suffix);
        String player = createUserAndLogin("it_cp_me2_" + suffix, Roles.PLAYER);
        String outsider = createUserAndLogin("it_cp_me3_" + suffix, Roles.PLAYER);
        String campaignId = createCampaign(owner, shelveNewScenario(owner, "我的出勤"), "我的出勤团");
        addMember(owner, campaignId, userIdOf(player));
        String sessionId = createSession(owner, campaignId, "2026-11-09T19:00:00");

        ResponseEntity<Map> before = get("/api/sessions/" + sessionId + "/attendance/me", player);
        assertThat(before.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(before);
        assertThat(body.get("status")).isNull();
        assertThat(body.get("sessionNo")).isEqualTo(1);
        assertThat(body.get("plannedStartAt")).isEqualTo("2026-11-09T19:00:00");

        put("/api/sessions/" + sessionId + "/attendance",
                Map.of("records", List.of(Map.of("userId", userIdOf(player), "status", AttendanceStatuses.LATE))), owner);

        assertThat(data(get("/api/sessions/" + sessionId + "/attendance/me", player)).get("status"))
                .isEqualTo(AttendanceStatuses.LATE);

        // 没参加的人看不到这一场 → 40411
        ResponseEntity<Map> byOutsider = get("/api/sessions/" + sessionId + "/attendance/me", outsider);
        assertThat(byOutsider.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(byOutsider.getBody().get("code")).isEqualTo(ErrorCode.CAMPAIGN_NOT_FOUND.code());
    }

    /**
     * 玩家侧两个列表：`/joined` 只给**在团 + 未结束**（`myAttendance` 为 null），
     * `/joined/history` 给历史对局并带上**我在其中的出勤**；店家侧字段照旧可用。
     *
     * **出勤统计只算已结束场次**（§14.4 + §14.6）：这个团里另外还有一场**已取消**和一场
     * **计划中**的，两场都记了我 `PRESENT`——它们**都不该进统计**，否则 `present` 会变 3。
     * 店家侧的 `attendanceSummary` 与玩家的 `myAttendance` 必须给出同一组数。
     */
    @Test
    void joinedAndJoinedHistoryCarryShopNameAndMyAttendance() {
        String owner = createShopAndLogin("it_cp_join_" + suffix);
        String player = createUserAndLogin("it_cp_join2_" + suffix, Roles.PLAYER);
        String scenarioId = shelveNewScenario(owner, "玩家看的团");

        // 一个进行中的团
        String open = createCampaign(owner, scenarioId, "还在打");
        addMember(owner, open, userIdOf(player));
        createSession(owner, open, "2026-11-10T19:00:00");

        // 一个已结束的团：两场已结束（PRESENT / ABSENT）+ 一场已取消 + 一场计划中，
        // 后两场也记了 PRESENT —— 用来证明"非对局不计入"
        String done = createCampaign(owner, scenarioId, "打完了");
        addMember(owner, done, userIdOf(player));
        String doneSessionA = createSession(owner, done, "2026-11-01T19:00:00");
        String doneSessionB = createSession(owner, done, "2026-11-02T19:00:00");
        String cancelledSession = createSession(owner, done, "2026-11-03T19:00:00");
        String plannedSession = createSession(owner, done, "2026-11-04T19:00:00");
        put("/api/sessions/" + doneSessionA + "/attendance",
                Map.of("records", List.of(Map.of("userId", userIdOf(player), "status", AttendanceStatuses.PRESENT))), owner);
        put("/api/sessions/" + doneSessionB + "/attendance",
                Map.of("records", List.of(Map.of("userId", userIdOf(player), "status", AttendanceStatuses.ABSENT))), owner);
        put("/api/sessions/" + cancelledSession + "/attendance",
                Map.of("records", List.of(Map.of("userId", userIdOf(player), "status", AttendanceStatuses.PRESENT))), owner);
        put("/api/sessions/" + plannedSession + "/attendance",
                Map.of("records", List.of(Map.of("userId", userIdOf(player), "status", AttendanceStatuses.PRESENT))), owner);
        post("/api/sessions/" + cancelledSession + "/cancel", null, owner);
        post("/api/sessions/" + doneSessionA + "/finish", null, owner);
        post("/api/sessions/" + doneSessionB + "/finish", null, owner);
        post("/api/campaigns/" + done + "/finish", null, owner);

        List<Map<String, Object>> joined = dataList(get("/api/campaigns/joined", player));
        Map<String, Object> openRow = joined.stream()
                .filter(row -> open.equals(row.get("campaignId").toString())).findFirst().orElseThrow();
        assertThat(joined.stream().map(row -> row.get("campaignId").toString()).toList())
                .as("已结束的团不在 /joined 里").doesNotContain(done);
        assertThat(openRow.get("scenarioName")).isEqualTo("玩家看的团_" + suffix);
        assertThat(openRow.get("shopName")).as("派生字段 shopName = 店家昵称").isEqualTo("it_cp_join_" + suffix);
        assertThat(openRow.get("memberCount")).isEqualTo(1);
        assertThat(openRow.get("sessionCount")).isEqualTo(1);
        assertThat(openRow.get("nextSessionAt")).isEqualTo("2026-11-10T19:00:00");
        assertThat(openRow.get("myAttendance")).as("进行中的列表里 myAttendance 为 null").isNull();

        List<Map<String, Object>> history = dataList(get("/api/campaigns/joined/history", player));
        Map<String, Object> doneRow = history.stream()
                .filter(row -> done.equals(row.get("campaignId").toString())).findFirst().orElseThrow();
        assertThat(doneRow.get("status")).isEqualTo(CampaignStatuses.COMPLETED);
        // sessionCount 是"这个团排过几场"（含取消），与出勤统计的口径不同，这是有意的
        assertThat(doneRow.get("sessionCount")).isEqualTo(4);
        @SuppressWarnings("unchecked")
        Map<String, Object> mine = (Map<String, Object>) doneRow.get("myAttendance");
        assertThat(mine.get("present")).as("我在其中的出勤：已取消 / 计划中的那两场不计入")
                .isEqualTo(1);
        assertThat(mine.get("absent")).isEqualTo(1);
        assertThat(mine.get("late")).isEqualTo(0);
        assertThat(mine.get("leave")).isEqualTo(0);

        // 店家侧的概况与玩家的必须是同一组数（同一口径，§14.6 裁定）
        Map<String, Object> historyRow = dataList(get("/api/campaigns/history", owner)).stream()
                .filter(row -> done.equals(row.get("campaignId").toString())).findFirst().orElseThrow();
        assertThat(historyRow.get("attendanceSummary")).isEqualTo(mine);
    }

    /** **没参加的人看不到** → 40411（详情 / 成员 / 场次三个读口子一致）。 */
    @Test
    void nonParticipantCannotSeeTheCampaign() {
        String owner = createShopAndLogin("it_cp_vis1_" + suffix);
        String otherShop = createShopAndLogin("it_cp_vis2_" + suffix);
        String outsider = createUserAndLogin("it_cp_vis3_" + suffix, Roles.PLAYER);
        String campaignId = createCampaign(owner, shelveNewScenario(owner, "私有战役"), "私有战役");
        String sessionId = createSession(owner, campaignId, "2026-11-11T19:00:00");

        for (String path : List.of(
                "/api/campaigns/" + campaignId,
                "/api/campaigns/" + campaignId + "/members",
                "/api/campaigns/" + campaignId + "/sessions",
                "/api/sessions/" + sessionId + "/attendance/me")) {
            ResponseEntity<Map> byOutsider = get(path, outsider);
            assertThat(byOutsider.getStatusCode()).as("%s 对非参与者应当 404", path)
                    .isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(byOutsider.getBody().get("code")).as("%s 的错误码", path)
                    .isEqualTo(ErrorCode.CAMPAIGN_NOT_FOUND.code());

            ResponseEntity<Map> byOtherShop = get(path, otherShop);
            assertThat(byOtherShop.getStatusCode()).as("%s 对别的店家应当 404", path)
                    .isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(byOtherShop.getBody().get("code")).isEqualTo(ErrorCode.CAMPAIGN_NOT_FOUND.code());
        }

        // 店家自己看得到；成员也看得到
        assertThat(get("/api/campaigns/" + campaignId, owner).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /** 别的店家对我的战役做任何写操作 → 40411（不可见），不是 40302。 */
    @Test
    void otherShopCannotOperateMyCampaign() {
        String owner = createShopAndLogin("it_cp_ops1_" + suffix);
        String other = createShopAndLogin("it_cp_ops2_" + suffix);
        String campaignId = createCampaign(owner, shelveNewScenario(owner, "别人的团"), "我的团");
        String sessionId = createSession(owner, campaignId, "2026-11-12T19:00:00");

        for (ResponseEntity<Map> resp : List.of(
                put("/api/campaigns/" + campaignId, Map.of("campaignName", "改名"), other),
                post("/api/campaigns/" + campaignId + "/finish", null, other),
                post("/api/campaigns/" + campaignId + "/cancel", null, other),
                post("/api/campaigns/" + campaignId + "/members", Map.of("userId", "x"), other),
                post("/api/campaigns/" + campaignId + "/sessions", Map.of(), other),
                put("/api/sessions/" + sessionId, Map.of("summary", "改纪要"), other),
                post("/api/sessions/" + sessionId + "/start", null, other),
                post("/api/sessions/" + sessionId + "/cancel", null, other))) {
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.CAMPAIGN_NOT_FOUND.code());
        }
    }

    /** 未登录 → 401（玩家侧读接口也只要求登录，不要求店家）。 */
    @Test
    void anonymousCannotReadCampaigns() {
        assertThat(get("/api/campaigns/joined", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(get("/api/campaigns/mine", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    // ==================== 辅助 ====================

    private String createScenario(String token, String name) {
        ResponseEntity<Map> resp = post("/api/scenarios",
                Map.of("scenarioName", name + "_" + suffix, "scenarioSummary", "自动化测试创建"), token);
        assertThat(resp.getStatusCode()).as("建剧本应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("scenarioId").toString();
    }

    private String createChapter(String token, String scenarioId, int chapterNo, String name, String content) {
        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", chapterNo, "chapterName", name, "chapterContent", content), token);
        assertThat(resp.getStatusCode()).as("建章节应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("chapterId").toString();
    }

    private String newBookshelf(String token) {
        ResponseEntity<Map> resp = post("/api/bookshelves", Map.of("bookshelfName", "书架_" + suffix), token);
        assertThat(resp.getStatusCode()).as("建书架应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("bookshelfId").toString();
    }

    private void shelve(String token, String scenarioId) {
        String bookshelfId = newBookshelf(token);
        ResponseEntity<Map> resp = post("/api/bookshelves/" + bookshelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), token);
        assertThat(resp.getStatusCode()).as("上架应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 开团的前置条件（校验 2 + 15）：**已发布**且**已上架**的剧本。 */
    private String shelveNewScenario(String token, String name) {
        String scenarioId = createScenario(token, name);
        String chapterId = createChapter(token, scenarioId, 1, "第一章", "正文");
        // 批次 27（契约 §34.2 第 1 行）：剧本发布前置 = 章节全部已发布
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        shelve(token, scenarioId);
        return scenarioId;
    }

    private String createCampaign(String token, String scenarioId, String name) {
        ResponseEntity<Map> resp = post("/api/campaigns",
                Map.of("campaignName", name, "scenarioId", scenarioId), token);
        assertThat(resp.getStatusCode()).as("建战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignId").toString();
    }

    private String addMember(String token, String campaignId, String userId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", userId), token);
        assertThat(resp.getStatusCode()).as("拉人应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("memberId").toString();
    }

    private String createSession(String token, String campaignId, String plannedStartAt) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/sessions",
                Map.of("plannedStartAt", plannedStartAt), token);
        assertThat(resp.getStatusCode()).as("排场次应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("sessionId").toString();
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }
}

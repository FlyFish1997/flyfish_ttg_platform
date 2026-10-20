package com.flyfish.prd;

import com.flyfish.prd.campaign.AttendanceStatuses;
import com.flyfish.prd.campaign.CampaignStatuses;
import com.flyfish.prd.campaign.SessionStatuses;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 27 的规则判据（D43-⑤⑥⑦，契约 {@code docs/接口契约.md} §34.5）。
 *
 * 这一批**不新增生产行为**（§34.5 的结论是"⑤⑥⑦ 已落地，只补判据"），所以本类不改任何
 * 生产代码，只把既有口径钉成**能变红**的判据——每条用例的注释写明「它能区分哪种错法」，
 * 判据的价值在于实现被改坏时会红，而不是再跑一遍已经绿的代码。
 *
 * # 先做的现状核对（判据写在哪一层，取决于代码把数据放在哪一层）
 *
 * - **⑤ 进度章节**：**写**入口在 {@code CampaignService.finishSession}（`progressChapterId`
 *   可空；非空时必须属于该战役的剧本，否则 40402）；**读**出口是场次视图
 *   {@code SessionView.progressChapterName}（{@code CampaignService.toSessionViews} 批量 join
 *   `T_CHAPTER`）。⚠️ **契约 §34.5 说的「战役详情的 progressChapterName」在后端并不存在**：
 *   `CampaignView` 的冻结形状（§14.4）里没有这个字段，也没有任何"战役级进度"计算。
 *   战役详情页的「最新进度」是**前端**按场次列表推导的（`CampaignDetailView.vue` 的
 *   `latestProgressChapterId`：非空进度的场次里 `sessionNo` 最大的那一场）。
 *   本类的判据因此锁定「场次视图这组数据足以推出最新进度」这一后端契约（§34.1：Q-20 由
 *   **结束场次**承载，本批不加独立端点、不改接口形状）。
 * - **⑥ 战役完结 / 取消**：{@code CampaignService.finish|cancel → transitToTerminal}
 *   （终态守卫 → 40902；改状态不删行），列表侧由 {@code listMine}（只取 OPEN）与
 *   {@code listHistory}（只取 TERMINAL）分工。
 * - **⑦ 场次取消**：{@code cancelSession} 只改场次状态、**不动出勤行**；统计口径在
 *   {@code finishedOnly} / {@code finishedSessionsOf}（只取 `SESSION_STATUS = FINISHED`），
 *   `attendanceSummary` 与 `myAttendance` 共用它。
 *
 * 数据一律走真实 HTTP 造，用 {@link AbstractApiTest#suffix} 隔离；jdbc 只用来**证明行还在**
 * （"改状态不删行"这类约定权限断言照不到，只能查库）。
 */
class CampaignRulesFlowTest extends AbstractApiTest {

    // ==================== ⑤ 进度章节 ====================

    /**
     * 连续两场都写进度：**每场的进度各存各的**，战役详情页的「最新进度」取 sessionNo 最大的
     * 那一场（这里 = 第二场的章B）。
     *
     * **能区分哪种错法**：
     * - ① `finishSession` 不再落 `progressChapterId` → 两场的 id / 名字都变 null（红）；
     * - ② `toSessionViews` 的章节名 join 断了 → `progressChapterName` 为 null（红）；
     * - ③ 进度被改成"战役级一个字段"或被后一场覆盖前一场 → 第一场的 id 不再是章A（红）；
     * - ④ 真源被挪走（`T_SESSION` 那两行没有 progress_chapter_id）→ jdbc 断言红。
     */
    @Test
    void latestProgressChapterComesFromTheNewestFinishedSession() {
        String token = createShopAndLogin("it_cr_prog_" + suffix);
        PublishedScenario scenario = publishedScenario(token, "连续两场进度",
                List.of("第一章 启程", "第二章 深入"));
        String chapterA = scenario.chapterIds().get(0);
        String chapterB = scenario.chapterIds().get(1);
        String campaignId = createCampaign(token, scenario.scenarioId(), "连续两场的故事");

        String firstSession = createSession(token, campaignId, "2026-12-01T19:00:00");
        String secondSession = createSession(token, campaignId, "2026-12-08T19:00:00");

        Map<String, Object> finishedFirst = data(finishSession(token, firstSession, chapterA));
        assertThat(finishedFirst.get("status")).isEqualTo(SessionStatuses.FINISHED);
        assertThat(finishedFirst.get("progressChapterId")).isEqualTo(chapterA);
        assertThat(finishedFirst.get("progressChapterName")).as("结束响应里的章节名要拼好")
                .isEqualTo("第一章 启程");

        Map<String, Object> finishedSecond = data(finishSession(token, secondSession, chapterB));
        assertThat(finishedSecond.get("progressChapterId")).isEqualTo(chapterB);
        assertThat(finishedSecond.get("progressChapterName")).isEqualTo("第二章 深入");

        // 场次视图：两场的进度都还在、各是各的（不是"只有最后一场记得"）
        List<Map<String, Object>> sessions = dataList(get("/api/campaigns/" + campaignId + "/sessions", token));
        assertThat(sessions).hasSize(2);
        assertThat(rowOf(sessions, "sessionId", firstSession).get("progressChapterId")).isEqualTo(chapterA);
        assertThat(rowOf(sessions, "sessionId", firstSession).get("progressChapterName")).isEqualTo("第一章 启程");
        assertThat(rowOf(sessions, "sessionId", secondSession).get("progressChapterId")).isEqualTo(chapterB);
        assertThat(rowOf(sessions, "sessionId", secondSession).get("progressChapterName")).isEqualTo("第二章 深入");

        // 战役详情页就是拿这份列表推「最新进度」的：非空进度里 sessionNo 最大者 → 章B
        Map<String, Object> latest = latestSessionWithProgress(sessions);
        assertThat(latest.get("sessionNo")).as("最新进度取 sessionNo 最大的一场").isEqualTo(2);
        assertThat(latest.get("sessionId")).isEqualTo(secondSession);
        assertThat(latest.get("progressChapterId")).isEqualTo(chapterB);
        assertThat(latest.get("progressChapterName")).isEqualTo("第二章 深入");

        // 进度真源在 T_SESSION（战役表不加进度列，§34.5）
        assertThat(jdbc.queryForObject(
                "select progress_chapter_id from public.t_session where session_id = ?",
                String.class, firstSession)).isEqualTo(chapterA);
        assertThat(jdbc.queryForObject(
                "select progress_chapter_id from public.t_session where session_id = ?",
                String.class, secondSession)).isEqualTo(chapterB);
    }

    /**
     * 第三场**取消**之后，进度仍然是第二场的章B——取消的场次不带来进度、也不改变已有进度。
     *
     * **能区分哪种错法**：
     * - ① 取消场次时顺手写了 / 清了进度（例如把"最新一场"当成"最新进度"）→ 取消场
     *   `progressChapterId` 不再是 null，或最新进度不再是章B（红）；
     * - ② 取消把前面场次的进度行清空 → 上面 jdbc 断言与"最新进度"一起红；
     * - ③ 取消没有真正落库（只回响应不改状态）→ `T_SESSION.status` 断言红；
     * - ④ 取消的终态守卫被放宽（允许取消已结束的场次）→ 40902 断言红——那时"已结束场次
     *   带着进度被取消"就变得可达，"取消不改变进度"不再是结构保证。
     *
     * ⚠️ **口径现状（写判据时核对出来的）**：契约 §34.5 想表达的是"取消的场次不改变进度"，
     * 但接口层面**造不出"带进度的取消场"**：`progressChapterId` 只能由 `finish` 写入，
     * 而 `cancel` 只接受 `PLANNED`（下面这条 40902 就是证据，见 {@code cancelSession} 的
     * `requirePlanned`）。所以这条口径的结构性保证是"取消根本不写进度"；本用例把可观察面
     * 钉住：取消场不出现进度、已结束场次的进度不受影响、最新进度仍是章B。
     */
    @Test
    void cancelledSessionDoesNotChangeTheProgressChapter() {
        String token = createShopAndLogin("it_cr_progcancel_" + suffix);
        PublishedScenario scenario = publishedScenario(token, "取消不改进度",
                List.of("第一章 启程", "第二章 深入"));
        String chapterA = scenario.chapterIds().get(0);
        String chapterB = scenario.chapterIds().get(1);
        String campaignId = createCampaign(token, scenario.scenarioId(), "取消一场的故事");

        String firstSession = createSession(token, campaignId, "2026-12-01T19:00:00");
        String secondSession = createSession(token, campaignId, "2026-12-08T19:00:00");
        finishSession(token, firstSession, chapterA);
        finishSession(token, secondSession, chapterB);

        // 已结束的场次不能再取消（终态）——"带进度的取消场"因此不可达：进度只能由 finish 写，
        // finish 之后 cancel 是 40902。这条守卫在就是"取消不改变进度"的结构保证。
        ResponseEntity<Map> cancelFinished = post("/api/sessions/" + secondSession + "/cancel", null, token);
        assertThat(cancelFinished.getStatusCode()).as("已结束的场次不能再取消：%s", cancelFinished.getBody())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(cancelFinished.getBody().get("code"))
                .isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());

        // 第三场：计划中 → 取消
        String thirdSession = createSession(token, campaignId, "2026-12-15T19:00:00");
        Map<String, Object> cancelled = data(post("/api/sessions/" + thirdSession + "/cancel", null, token));
        assertThat(cancelled.get("status")).isEqualTo(SessionStatuses.CANCELLED);

        List<Map<String, Object>> sessions = dataList(get("/api/campaigns/" + campaignId + "/sessions", token));
        assertThat(sessions).hasSize(3);
        Map<String, Object> cancelledRow = rowOf(sessions, "sessionId", thirdSession);
        assertThat(cancelledRow.get("progressChapterId")).as("取消不会凭空产生进度").isNull();
        assertThat(cancelledRow.get("progressChapterName")).isNull();

        // 已有进度不受影响：最新进度仍是第二场的章B
        Map<String, Object> latest = latestSessionWithProgress(sessions);
        assertThat(latest.get("sessionNo")).isEqualTo(2);
        assertThat(latest.get("progressChapterId")).isEqualTo(chapterB);
        assertThat(latest.get("progressChapterName")).isEqualTo("第二章 深入");
        assertThat(rowOf(sessions, "sessionId", firstSession).get("progressChapterId")).isEqualTo(chapterA);

        // 取消是"改状态不删行"：这一行还在，只是状态变了
        assertThat(jdbc.queryForObject(
                "select status from public.t_session where session_id = ?", String.class, thirdSession))
                .isEqualTo(SessionStatuses.CANCELLED);
        assertThat(jdbc.queryForObject(
                "select progress_chapter_id from public.t_session where session_id = ?", String.class, thirdSession))
                .isNull();
    }

    // ==================== ⑥ 战役完结 / 取消 ====================

    /**
     * `finish`：终态 `COMPLETED`、**行还在**、`/mine` 不再返回、`/history` 返回（带概要）。
     *
     * **能区分哪种错法**：
     * - ① 结束战役变成"删行" → jdbc `count(*)` 为 0（红）；
     * - ② 结束写了别的状态（例如直接 `CANCELLED` / 仍 `ONGOING`）→ 响应与库里状态断言红；
     * - ③ `listMine` 的过滤没排除终态（玩家还能在"进行中"里看到）→ `mine` 断言红；
     * - ④ `listHistory` 漏掉已完结（历史里看不到）→ `history` 断言红；
     * - ⑤ `endDate` 没落（历史列表显示没有结束日期）→ `endDate` 断言红。
     */
    @Test
    void finishedCampaignIsTerminalKeepsItsRowAndMovesFromMineToHistory() {
        String token = createShopAndLogin("it_cr_fin_" + suffix);
        String scenarioId = publishedScenario(token, "结团", List.of("唯一章")).scenarioId();
        String campaignId = createCampaign(token, scenarioId, "要结束的团");

        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/finish", null, token);
        assertThat(resp.getStatusCode()).as("结束战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("status")).isEqualTo(CampaignStatuses.COMPLETED);
        assertThat(body.get("endDate")).as("结束要落 end_date").isNotNull();

        // 改状态不删行（约定 2）：这条权限类测试照不到，只能查库
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign where campaign_id = ?", Integer.class, campaignId))
                .as("结束战役是改状态，不是删行").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select status from public.t_campaign where campaign_id = ?", String.class, campaignId))
                .isEqualTo(CampaignStatuses.COMPLETED);

        // /mine 只给未结束；/history 只给终态
        assertThat(campaignIdsOf(dataList(get("/api/campaigns/mine", token))))
                .as("已完结的团不该再出现在 /mine").doesNotContain(campaignId);
        Map<String, Object> historyRow = rowOf(
                dataList(get("/api/campaigns/history", token)), "campaignId", campaignId);
        assertThat(historyRow.get("status")).isEqualTo(CampaignStatuses.COMPLETED);
        assertThat(historyRow.get("attendanceSummary")).as("历史战役要带出勤概要").isInstanceOf(Map.class);
    }

    /**
     * `cancel`：终态 `CANCELLED`、**行还在**、`/mine` 不再返回、`/history` 返回。
     *
     * **能区分哪种错法**（与 finish 各验一遍，防止"两个动作被写成同一个"）：
     * - ① 取消也走成 `COMPLETED`（两个动作混淆）→ 状态断言红；
     * - ② 取消删行 / 只回响应不落库 → jdbc 断言红；
     * - ③ 取消的战役还留在 `/mine`、或不在 `/history` → 两个列表断言红。
     */
    @Test
    void cancelledCampaignIsTerminalKeepsItsRowAndMovesFromMineToHistory() {
        String token = createShopAndLogin("it_cr_cancel_" + suffix);
        String scenarioId = publishedScenario(token, "取消团", List.of("唯一章")).scenarioId();
        String campaignId = createCampaign(token, scenarioId, "要取消的团");

        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/cancel", null, token);
        assertThat(resp.getStatusCode()).as("取消战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo(CampaignStatuses.CANCELLED);

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign where campaign_id = ?", Integer.class, campaignId))
                .as("取消战役同样是改状态不删行").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select status from public.t_campaign where campaign_id = ?", String.class, campaignId))
                .isEqualTo(CampaignStatuses.CANCELLED);

        assertThat(campaignIdsOf(dataList(get("/api/campaigns/mine", token))))
                .doesNotContain(campaignId);
        assertThat(rowOf(dataList(get("/api/campaigns/history", token)), "campaignId", campaignId)
                .get("status")).isEqualTo(CampaignStatuses.CANCELLED);
    }

    /**
     * 终态战役**再 finish / 再 cancel 都是 40902**——且两种终态都验、两种动作都验
     * （不是只挡"重复同一个动作"，也不是只挡已完结）。
     *
     * **能区分哪种错法**：
     * - ① 没有终态守卫（第二次返回 200）→ 状态码断言红；
     * - ② 守卫只管同一个动作（已完结 → 再取消被允许，战役从 `COMPLETED` 翻成 `CANCELLED`）
     *   → 40902 断言红、且"状态没被第二次调用改掉"的断言红；
     * - ③ 守卫抛的不是 40902（例如 40000）→ 错误码断言红。
     */
    @Test
    void terminalCampaignRejectsFinishAndCancelAgain() {
        String token = createShopAndLogin("it_cr_term_" + suffix);
        String scenarioId = publishedScenario(token, "终态守卫", List.of("唯一章")).scenarioId();
        String finishedCampaign = createCampaign(token, scenarioId, "已完结的团");
        String cancelledCampaign = createCampaign(token, scenarioId, "已取消的团");

        assertThat(post("/api/campaigns/" + finishedCampaign + "/finish", null, token).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(post("/api/campaigns/" + cancelledCampaign + "/cancel", null, token).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        for (String campaignId : List.of(finishedCampaign, cancelledCampaign)) {
            for (String action : List.of("finish", "cancel")) {
                ResponseEntity<Map> again = post("/api/campaigns/" + campaignId + "/" + action, null, token);
                assertThat(again.getStatusCode())
                        .as("终态战役再 %s 应当 409：%s", action, again.getBody())
                        .isEqualTo(HttpStatus.CONFLICT);
                assertThat(again.getBody().get("code"))
                        .as("终态战役再 %s 的错误码", action)
                        .isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
            }
        }

        // 被拒绝的第二次调用没有改掉状态（guard 在落库之前）
        assertThat(jdbc.queryForObject(
                "select status from public.t_campaign where campaign_id = ?", String.class, finishedCampaign))
                .isEqualTo(CampaignStatuses.COMPLETED);
        assertThat(jdbc.queryForObject(
                "select status from public.t_campaign where campaign_id = ?", String.class, cancelledCampaign))
                .isEqualTo(CampaignStatuses.CANCELLED);
    }

    // ==================== ⑦ 场次取消统计 ====================

    /**
     * 两场（一 `FINISHED` 记 `PRESENT`、一 `CANCELLED` 记 `LATE`）+ 战役结束 →
     * 历史战役的 `attendanceSummary` **只算已结束的那一场**，而取消场的出勤行**仍在库**。
     *
     * **能区分哪种错法**：
     * - ① 把已取消场次算进统计（`finishedOnly` 的过滤被去掉）→ `late` 变 1（红）；
     * - ② 取消时把出勤行删了 → jdbc `count(*)` 为 0（红）；
     * - ③ 统计口径错成"只数 PRESENT" / 状态映射错位 → `present` / `late` 的具体计数对不上（红）；
     * - ④ 把"场次数"和"统计口径"混了 → `sessionCount = 2`（含取消）与
     *   `attendanceSummary.late = 0` 同时成立这条对照会红。
     */
    @Test
    void attendanceSummaryCountsOnlyFinishedSessionsWhileCancelledAttendanceRowsRemain() {
        AttendanceFixture fixture = newAttendanceFixture("it_cr_att1_",
                AttendanceStatuses.PRESENT, AttendanceStatuses.LATE);

        // 取消场次只改场次状态：那一场的出勤行还在，值也没被清
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_session_attendance where session_id = ?",
                Integer.class, fixture.cancelledSessionId()))
                .as("取消场次时不该删出勤行").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select status from public.t_session_attendance where session_id = ?",
                String.class, fixture.cancelledSessionId()))
                .isEqualTo(AttendanceStatuses.LATE);

        Map<String, Object> historyRow = rowOf(
                dataList(get("/api/campaigns/history", fixture.ownerToken())),
                "campaignId", fixture.campaignId());
        // sessionCount 是"排过几场"（含取消），与出勤统计口径不同——这条对照本身也是判据
        assertThat(historyRow.get("sessionCount")).isEqualTo(2);
        Map<?, ?> summary = (Map<?, ?>) historyRow.get("attendanceSummary");
        assertThat(summary.get("present")).as("已结束场记的 PRESENT 要算进去").isEqualTo(1);
        assertThat(summary.get("late")).as("已取消场记的 LATE 不该算进去").isEqualTo(0);
        assertThat(summary.get("absent")).isEqualTo(0);
        assertThat(summary.get("leave")).isEqualTo(0);
    }

    /**
     * 战役结束之后，取消场的出勤行**仍然可读**（不是被终态收口清掉）：
     * 那一场的 `attendance/me` 还能读到当时记的 `LATE`。
     *
     * **能区分哪种错法**：
     * - ① 取消时删了出勤行 → jdbc count 为 0、`attendance/me` 只能给 null（红）；
     * - ② 取消场次时清了 `status`（改成 null 但留行）→ `attendance/me` 返回 null（红）；
     * - ③ 战役结束触发"历史清理" → 结束后的这次读取与 jdbc 断言同时红。
     */
    @Test
    void cancelledSessionAttendanceRowSurvivesCampaignCompletion() {
        AttendanceFixture fixture = newAttendanceFixture("it_cr_att2_",
                AttendanceStatuses.PRESENT, AttendanceStatuses.LATE);

        // 战役已结束（fixture 里已 finish）
        assertThat(jdbc.queryForObject(
                "select status from public.t_campaign where campaign_id = ?", String.class, fixture.campaignId()))
                .isEqualTo(CampaignStatuses.COMPLETED);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_session_attendance where session_id = ?",
                Integer.class, fixture.cancelledSessionId()))
                .as("战役终态不该清理已取消场次的出勤行").isEqualTo(1);
        assertThat(data(get("/api/sessions/" + fixture.cancelledSessionId() + "/attendance/me",
                fixture.playerToken())).get("status"))
                .as("取消场的出勤行还在 → 读得到当时的 LATE").isEqualTo(AttendanceStatuses.LATE);
    }

    /**
     * 玩家侧 `myAttendance` 与店家侧 `attendanceSummary` **同一口径**（§14.6 裁定）：
     * 只算已结束场次，取消场记的 `LATE` 两边都不计。
     *
     * **能区分哪种错法**：
     * - ① 玩家侧没做 `finishedOnly` 过滤（把取消场算进去）→ `late` 变 1（红）；
     * - ② 两侧口径漂移（一处算取消场、一处不算）→ 两个 Map 不相等（红）；
     * - ③ `myAttendance` 干脆没给（历史对局里为 null）→ 断言红。
     */
    @Test
    void playerMyAttendanceUsesTheSameFinishedOnlyRuleAsShopSummary() {
        AttendanceFixture fixture = newAttendanceFixture("it_cr_att3_",
                AttendanceStatuses.PRESENT, AttendanceStatuses.LATE);

        Map<String, Object> playerRow = rowOf(
                dataList(get("/api/campaigns/joined/history", fixture.playerToken())),
                "campaignId", fixture.campaignId());
        Map<?, ?> mine = (Map<?, ?>) playerRow.get("myAttendance");
        assertThat(mine).as("历史对局要带出我自己的出勤").isNotNull();
        assertThat(mine.get("present")).as("已结束场记的 PRESENT 要算进去").isEqualTo(1);
        assertThat(mine.get("late")).as("已取消场记的 LATE 不该算进去").isEqualTo(0);
        assertThat(mine.get("absent")).isEqualTo(0);
        assertThat(mine.get("leave")).isEqualTo(0);

        // 店家侧与玩家侧必须是同一组数（同一口径，§14.6 裁定）
        Map<String, Object> shopRow = rowOf(
                dataList(get("/api/campaigns/history", fixture.ownerToken())),
                "campaignId", fixture.campaignId());
        assertThat((Map<?, ?>) shopRow.get("attendanceSummary")).isEqualTo(mine);
    }

    // ==================== 辅助 ====================

    /** 一个"可开团"的剧本：剧本 id + 按章号顺序的章节 id（⑤ 要用到两章）。 */
    private record PublishedScenario(String scenarioId, List<String> chapterIds) {
    }

    /**
     * 造一个能开团的剧本：建章节 → **逐章发布** → 发布剧本 → 上架。
     *
     * ⚠️ 批次 27（§34.2 第 1 行）起，**发布剧本前所有章节必须已发布**（否则 40930）；
     * 所以 helper 把"发布章节"放在"发布剧本"之前，顺序不能反。
     */
    private PublishedScenario publishedScenario(String token, String name, List<String> chapterNames) {
        ResponseEntity<Map> scenarioResp = post("/api/scenarios",
                Map.of("scenarioName", name + "_" + suffix, "scenarioSummary", "自动化测试创建"), token);
        assertThat(scenarioResp.getStatusCode()).as("建剧本应当成功：%s", scenarioResp.getBody())
                .isEqualTo(HttpStatus.OK);
        String scenarioId = data(scenarioResp).get("scenarioId").toString();

        List<String> chapterIds = new ArrayList<>();
        int chapterNo = 1;
        for (String chapterName : chapterNames) {
            ResponseEntity<Map> chapterResp = post("/api/scenarios/" + scenarioId + "/chapters",
                    Map.of("chapterNo", chapterNo++, "chapterName", chapterName, "chapterContent", "正文"), token);
            assertThat(chapterResp.getStatusCode()).as("建章节应当成功：%s", chapterResp.getBody())
                    .isEqualTo(HttpStatus.OK);
            chapterIds.add(data(chapterResp).get("chapterId").toString());
        }

        for (String chapterId : chapterIds) {
            ResponseEntity<Map> published = post("/api/chapters/" + chapterId + "/publish", null, token);
            assertThat(published.getStatusCode()).as("发布章节应当成功：%s", published.getBody())
                    .isEqualTo(HttpStatus.OK);
        }

        ResponseEntity<Map> scenarioPublished = post("/api/scenarios/" + scenarioId + "/publish", null, token);
        assertThat(scenarioPublished.getStatusCode()).as("发布剧本应当成功：%s", scenarioPublished.getBody())
                .isEqualTo(HttpStatus.OK);
        shelve(token, scenarioId);
        return new PublishedScenario(scenarioId, chapterIds);
    }

    private void shelve(String token, String scenarioId) {
        ResponseEntity<Map> shelfResp = post("/api/bookshelves",
                Map.of("bookshelfName", "书架_" + suffix), token);
        assertThat(shelfResp.getStatusCode()).as("建书架应当成功：%s", shelfResp.getBody())
                .isEqualTo(HttpStatus.OK);
        String bookshelfId = data(shelfResp).get("bookshelfId").toString();
        ResponseEntity<Map> shelved = post("/api/bookshelves/" + bookshelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), token);
        assertThat(shelved.getStatusCode()).as("上架应当成功：%s", shelved.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    private String createCampaign(String token, String scenarioId, String name) {
        ResponseEntity<Map> resp = post("/api/campaigns",
                Map.of("campaignName", name, "scenarioId", scenarioId), token);
        assertThat(resp.getStatusCode()).as("建战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignId").toString();
    }

    private void addMember(String token, String campaignId, String userId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", userId), token);
        assertThat(resp.getStatusCode()).as("拉人应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String createSession(String token, String campaignId, String plannedStartAt) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/sessions",
                Map.of("plannedStartAt", plannedStartAt), token);
        assertThat(resp.getStatusCode()).as("排场次应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("sessionId").toString();
    }

    /** 结束本场；`progressChapterId` 为 null 时 send 空 body（两个字段都可选，§14.6）。 */
    private ResponseEntity<Map> finishSession(String token, String sessionId, String progressChapterId) {
        Map<String, Object> body = progressChapterId == null
                ? null
                : Map.of("progressChapterId", progressChapterId);
        ResponseEntity<Map> resp = post("/api/sessions/" + sessionId + "/finish", body, token);
        assertThat(resp.getStatusCode()).as("结束场次应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return resp;
    }

    private void recordAttendance(String token, String sessionId, String userId, String status) {
        ResponseEntity<Map> resp = put("/api/sessions/" + sessionId + "/attendance",
                Map.of("records", List.of(Map.of("userId", userId, "status", status))), token);
        assertThat(resp.getStatusCode()).as("记出勤应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /**
     * ⑦ 的公共现场：店家 + 玩家（在团）→ 两场（第一场结束记 `finishedStatus`、
     * 第二场取消记 `cancelledStatus`）→ 战役结束。
     *
     * 顺序刻意是"两场都先记出勤，再一场结束 / 一场取消，最后结团"——这样"取消到底动没动
     * 出勤行"与"结团到底清没清历史"两件事都被覆盖。
     */
    private AttendanceFixture newAttendanceFixture(String loginPrefix, String finishedStatus,
                                                  String cancelledStatus) {
        String owner = createShopAndLogin(loginPrefix + "shop_" + suffix);
        String player = createUserAndLogin(loginPrefix + "player_" + suffix, Roles.PLAYER);
        String playerId = userIdOf(player);
        String scenarioId = publishedScenario(owner, "出勤统计剧本", List.of("唯一章")).scenarioId();
        String campaignId = createCampaign(owner, scenarioId, "出勤统计团");
        addMember(owner, campaignId, playerId);

        String finishedSessionId = createSession(owner, campaignId, "2026-12-01T19:00:00");
        String cancelledSessionId = createSession(owner, campaignId, "2026-12-08T19:00:00");
        recordAttendance(owner, finishedSessionId, playerId, finishedStatus);
        recordAttendance(owner, cancelledSessionId, playerId, cancelledStatus);

        post("/api/sessions/" + cancelledSessionId + "/cancel", null, owner);
        finishSession(owner, finishedSessionId, null);
        post("/api/campaigns/" + campaignId + "/finish", null, owner);

        return new AttendanceFixture(owner, player, campaignId, cancelledSessionId);
    }

    /** ⑦ 用例的现场（店家令牌 + 玩家令牌 + 战役 + 那场被取消的场次）。 */
    private record AttendanceFixture(String ownerToken, String playerToken, String campaignId,
                                     String cancelledSessionId) {
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private List<String> campaignIdsOf(List<Map<String, Object>> rows) {
        return rows.stream().map(row -> row.get("campaignId").toString()).toList();
    }

    /** 按某个字段值找一行；找不到时把整个列表带进失败信息（排查时不用再跑一遍）。 */
    private Map<String, Object> rowOf(List<Map<String, Object>> rows, String key, String value) {
        return rows.stream()
                .filter(row -> value.equals(row.get(key)))
                .findFirst()
                .orElseThrow(() -> new AssertionError(key + " = " + value + " 的行不存在：" + rows));
    }

    /**
     * 战役详情页「最新进度」的推导（与前端 `CampaignDetailView.vue` 的
     * `latestProgressChapterId` 同一条规则）：**非空进度的场次里 `sessionNo` 最大的一场**。
     *
     * 后端不产出"战役级进度"字段（§34.5 现状核对），这条推导就是详情页展示的唯一依据；
     * 判据锁定"这份数据足以推出最新进度"，而不是再实现一遍业务规则。
     */
    private Map<String, Object> latestSessionWithProgress(List<Map<String, Object>> sessions) {
        return sessions.stream()
                .filter(row -> row.get("progressChapterId") != null)
                .max(Comparator.comparingInt(row -> ((Number) row.get("sessionNo")).intValue()))
                .orElseThrow(() -> new AssertionError("没有任何一场带进度章节：" + sessions));
    }
}

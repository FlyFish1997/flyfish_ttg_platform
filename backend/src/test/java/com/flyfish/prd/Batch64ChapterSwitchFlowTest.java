package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （契约 §64.2 / §64.8 后端判据 1~6、9、10、12）：章节地图切换 + 主持人推进章节
 * + 全局站位唯一的端到端测试。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 切图范围 ×3 | §64.2：`1 ≤ chapterNo ≤ current_chapter_no`；越界 / 未来章节 → `40952` |
 * | 默认章节 | §64.2：不传参数 = 当前进度章节（开团即第 1 章） |
 * | 无图章节 | §64.2：该章没有地图**不是错误**，地图五项 `null`、数组为空 |
 * | 章节清单 | §64.2 / ②.2：`chapters[]` = 第 1 章 ~ 当前进度章节，带 `hasMap` / `switchable` / `isCurrent` |
 * | 推进章节正路 / 幂等 / 负控 ×6 | §64.2 / ②.3：200、幂等 `200`（`updated_at` 不变）、`40951`、`40300`、`40302`、`40902`、`40000` |
 * | 推进后桌面立刻变 | §64.2 / ②.4：不用结束场次，`/board` 跟着变 |
 * | 全局站位唯一 ×2 | §64.1 / ③.1：写完新行删旧图行；历史多行被收敛成一行 |
 * | 首次落位不受约束 | §64.3 / ③.3：没有任何 `ON_MAP` 行时随便放，**不产生 `END_TURN`** |
 * | 旧端点跨图 | §64.3 / ③.3：`40953`，且一行都不写 |
 * | 结束场次仍推进 | §64.2 / ②.4：结束场次写第 3 章 → `current_chapter_no` = 3（既有行为没被改坏） |
 *
 * # 夹具纪律（沿用 `BattleTurnFlowTest`）
 *
 * 「战役角色卡」在本批仍**没有对应的写接口**，所以夹具直接落库造前置状态；
 * 被断言的始终是被测接口与库里的真实结果。**期望值由本用例按契约自己算**，不抄实现的输出。
 *
 * # 为什么战役要先「开始一场」
 *
 * 「推进章节」要求战役 `ONGOING`（契约 ②.3），而开团默认是 `PREPARING`；
 * 唯一的真实转换动作是「开始一场（`POST /sessions/{id}/start`）」，所以夹具走它而不是直接改状态列。
 */
class Batch64ChapterSwitchFlowTest extends AbstractApiTest {

    // ==================== ① 切图范围 / 默认 / 无图章节 ====================

    /**
     * 契约 §64.2：`current_chapter_no = 2` 时
     * `?chapterNo=1` → 200 且地图 = 第一章图；`?chapterNo=2` → 200；`?chapterNo=3` → `40952`。
     *
     * 「第 X 章以后不能切换」的两道门都在这里：能切的是**清单里出现的**，越界直接拒。
     */
    @Test
    void switchableChaptersAreOneThroughProgress() {
        World world = newWorld();
        advanceTo(world, 2);

        Map<String, Object> first = board(world, 1);
        assertThat(first.get("chapterNo")).as("看的是第 1 章").isEqualTo(1);
        assertThat(first.get("progressChapterId")).as("进度章节仍是第 2 章").isEqualTo(world.chapterId(2));
        assertThat(first.get("mapId")).as("第 1 章的地图").isEqualTo(world.mapId(1));
        assertThat(first.get("mapName")).isEqualTo(world.mapName(1));

        Map<String, Object> second = board(world, 2);
        assertThat(second.get("chapterNo")).isEqualTo(2);
        assertThat(second.get("mapId")).as("第 2 章的地图").isEqualTo(world.mapId(2));

        assertCode(get(boardPath(world) + "?chapterNo=3", world.token()),
                HttpStatus.CONFLICT, ErrorCode.CHAPTER_NOT_SWITCHABLE);
        assertCode(get(boardPath(world) + "?chapterNo=0", world.token()),
                HttpStatus.CONFLICT, ErrorCode.CHAPTER_NOT_SWITCHABLE);
        assertCode(get(boardPath(world) + "?chapterNo=99", world.token()),
                HttpStatus.CONFLICT, ErrorCode.CHAPTER_NOT_SWITCHABLE);
    }

    /** 契约 §64.2：不传 `chapterNo` → `chapterNo = currentChapterNo`，地图 = 该章图。 */
    @Test
    void boardDefaultsToCurrentProgressChapter() {
        World world = newWorld();

        // 开团 = 第 1 章（不传参数就是它）
        Map<String, Object> fresh = data(get(boardPath(world), world.token()));
        assertThat(fresh.get("chapterNo")).as("开团默认第 1 章").isEqualTo(1);
        assertThat(fresh.get("progressChapterId")).isEqualTo(world.chapterId(1));
        assertThat(fresh.get("progressChapterName")).isEqualTo("第一章");
        assertThat(fresh.get("mapId")).isEqualTo(world.mapId(1));

        advanceTo(world, 2);
        Map<String, Object> afterAdvance = data(get(boardPath(world), world.token()));
        assertThat(afterAdvance.get("chapterNo")).as("默认跟随最新进度").isEqualTo(2);
        assertThat(afterAdvance.get("progressChapterId")).isEqualTo(world.chapterId(2));
        assertThat(afterAdvance.get("mapId")).isEqualTo(world.mapId(2));
    }

    /**
     * 契约 §64.2：该章没有地图**不报错**——`mapId` 等五项全 `null`、`cells/buildings/characters` 为空数组，
     * 前端显示「这一章还没有地图」。这是空态，不是错误页。
     */
    @Test
    void chapterWithoutMapReturnsEmptyBoardInsteadOfError() {
        World world = newWorld();   // 第 3 章刻意不建图
        advanceTo(world, 3);

        Map<String, Object> board = board(world, 3);

        assertThat(board.get("chapterNo")).isEqualTo(3);
        assertThat(board.get("progressChapterId")).as("进度就是这一章").isEqualTo(world.chapterId(3));
        assertThat(board.get("progressChapterName")).isEqualTo("第三章");
        assertThat(board.get("mapId")).as("无图 → mapId 为 null").isNull();
        assertThat(board.get("mapName")).isNull();
        assertThat(board.get("rowCount")).isNull();
        assertThat(board.get("colCount")).isNull();
        assertThat(board.get("mapType")).isNull();
        assertThat(listOfMap(board, "cells")).as("无图 → 无格子").isEmpty();
        assertThat(listOfMap(board, "buildings")).isEmpty();
        // 角色仍在场，只是没有图就没有行列
        assertThat(listOfMap(board, "characters")).allSatisfy(row ->
                assertThat(row.get("rowNo")).isNull());
    }

    /**
     * 契约 §64.2 / ②.2：`chapters[]` = 第 1 章 ~ 当前进度章节（按 `chapterNo` 升序），
     * 每项形状 `{chapterNo, chapterId, chapterName, hasMap, switchable, isCurrent}`；
     * `isCurrent` 只标当前进度章节，`switchable` 恒 true，`hasMap` 反映该章有没有图。
     */
    @Test
    void chaptersListCoversOneThroughProgressWithFlags() {
        World world = newWorld();
        advanceTo(world, 3);

        List<Map<String, Object>> chapters = listOfMap(data(get(boardPath(world), world.token())), "chapters");

        assertThat(chapters).as("第 1 ~ 3 章，不多不少").hasSize(3);
        assertThat(chapters.stream().map(row -> row.get("chapterNo")).toList())
                .as("按 chapterNo 升序").containsExactly(1, 2, 3);
        assertThat(chapters.stream().map(row -> row.get("chapterId")).toList())
                .containsExactly(world.chapterId(1), world.chapterId(2), world.chapterId(3));
        assertThat(chapters.stream().map(row -> row.get("chapterName")).toList())
                .containsExactly("第一章", "第二章", "第三章");
        assertThat(chapters.stream().map(row -> row.get("hasMap")).toList())
                .as("第 3 章没有地图").containsExactly(true, true, false);
        assertThat(chapters).allSatisfy(row -> assertThat(row.get("switchable")).isEqualTo(true));
        assertThat(chapters.stream().map(row -> row.get("isCurrent")).toList())
                .as("只有进度章节是 current").containsExactly(false, false, true);
    }

    // ==================== ② 主持人推进章节（②.3） ====================

    /**
     * 契约 ②.3 的正路与幂等：
     * `PUT {chapterNo:2}` → 200；`PUT {chapterNo:2}` 再来一次 → 幂等 200 且 **`updated_at` 不变**；
     * `PUT {chapterNo:1}` → `40951`（只能往前）。
     */
    @Test
    void advancingChapterIsForwardOnlyAndIdempotent() {
        World world = newWorld();
        startBattlelessCampaign(world);   // 契约 ②.3：只有 ONGOING 的战役能推进

        Map<String, Object> advanced = data(put(currentChapterPath(world),
                body("chapterNo", 2), world.token()));
        assertThat(advanced.get("campaignId")).isEqualTo(world.campaignId());
        assertThat(advanced.get("currentChapterNo")).isEqualTo(2);
        assertThat(currentChapterNoInDb(world)).isEqualTo(2);

        String updatedAtAfterAdvance = updatedAtInDb(world);
        data(put(currentChapterPath(world), body("chapterNo", 2), world.token()));
        assertThat(currentChapterNoInDb(world)).as("原地推进仍是 2").isEqualTo(2);
        assertThat(updatedAtInDb(world)).as("幂等分支不写库：updated_at 不变")
                .isEqualTo(updatedAtAfterAdvance);

        assertCode(put(currentChapterPath(world), body("chapterNo", 1), world.token()),
                HttpStatus.CONFLICT, ErrorCode.CHAPTER_PROGRESS_BACKWARD);
        assertThat(currentChapterNoInDb(world)).as("被拒的倒推一行都不写").isEqualTo(2);
    }

    /**
     * 契约 ②.3 的负控与参数校验：
     * 玩家 → `40300`；别店店家 → `40302`；战役已完结 → `40902`；参数不合法（缺 / 0 / 超出最后一章）→ `40000`。
     */
    @Test
    void advancingChapterRejectsUnauthorizedInvalidAndTerminalCampaigns() {
        World world = newWorld();
        String player = createUserAndLogin("it_b64_player_" + suffix, Roles.PLAYER);
        String otherShop = createShopAndLogin("it_b64_othershop_" + suffix);

        assertCode(put(currentChapterPath(world), body("chapterNo", 2), player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);                    // 40300
        assertCode(put(currentChapterPath(world), body("chapterNo", 2), otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);                    // 40302
        assertCode(put(currentChapterPath(world), body("chapterNo", 2), null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        // 契约 ②.3 的闸门是「战役必须 ONGOING」：筹备中的团不给推进（不是"终态才拦"）
        assertCode(put(currentChapterPath(world), body("chapterNo", 2), world.token()),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertThat(currentChapterNoInDb(world)).as("筹备中被拒后进度不动").isEqualTo(1);

        // 参数校验要在**过了闸门之后**观察得到（拒绝顺序：归属 → 闸门 → 参数）
        startBattlelessCampaign(world);
        // 参数：缺 / 非正 / 超过本剧本最后一章（第 3 章）
        assertCode(put(currentChapterPath(world), Map.of(), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(put(currentChapterPath(world), body("chapterNo", 0), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(put(currentChapterPath(world), body("chapterNo", 4), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(currentChapterNoInDb(world)).as("全部被拒后进度不动").isEqualTo(1);

        // 战役已完结 → 40902（不是 40905：那是"落位与已有建筑重叠"）
        assertThat(post("/api/campaigns/" + world.campaignId() + "/finish", null, world.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertCode(put(currentChapterPath(world), body("chapterNo", 2), world.token()),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
    }

    /**
     * 契约 ②.4：推进章节**不用结束场次**，`/board` 立刻跟着变（这正是用户第 2 条的诉求：
     * 桌面上按一下就换图，不需要先跑完一场）。
     */
    @Test
    void advancingChapterImmediatelyChangesBoard() {
        World world = newWorld();
        startBattlelessCampaign(world);   // 只有 ONGOING 能推进（契约 ②.3）
        assertThat(data(get(boardPath(world), world.token())).get("mapId")).isEqualTo(world.mapId(1));

        data(put(currentChapterPath(world), body("chapterNo", 2), world.token()));

        Map<String, Object> board = data(get(boardPath(world), world.token()));
        assertThat(board.get("chapterNo")).as("桌面立刻换到第 2 章").isEqualTo(2);
        assertThat(board.get("mapId")).isEqualTo(world.mapId(2));
        assertThat(board.get("progressChapterId")).isEqualTo(world.chapterId(2));
    }

    // ==================== ③ 全局站位唯一（③.1 / ③.3） ====================

    /**
     * 契约 ③.1：一张卡原本在 A 图，**再去 B 图** → 另一张图不再有它的生效落位。
     *
     * ⚠️ 正常 `place` 路径已经造不出「两张图都有行」（跨图直接 `40953`，见本类另一条），
     * 所以这里用**直接落库**复现历史数据（老版本允许同一张卡在多图各留一行）。
     * 判据：把卡在图 B 上再放一次 → 只剩一行且 `map_id = B`；`/board?chapterNo=A` 里该卡 `rowNo = null`。
     */
    @Test
    void aCharacterHasExactlyOneOnMapRowAndIsGoneFromTheOtherChapter() {
        World world = newWorld();
        // 要看到第 2 章的桌面，进度必须先推到第 2 章（`?chapterNo` 不能超过 current_chapter_no）。
        advanceTo(world, 2);
        String character = newNpcCard(world.token(), "换图角色");
        seedMoveStamina(character);
        campaignCharacter(world, character, 1);
        insertOnMapRow(character, world.mapId(1), 0, 0);
        insertOnMapRow(character, world.mapId(2), 1, 1);

        // 同图（B）再放一次：服务层把其它图的行收敛掉
        ResponseEntity<Map> placed = put("/api/characters/" + character + "/position",
                body("mapId", world.mapId(2), "rowNo", 2, "colNo", 1), world.token());
        assertThat(placed.getStatusCode()).as("同图移动应当成功：%s", placed.getBody())
                .isEqualTo(HttpStatus.OK);

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position where character_id = ? and status = 'ON_MAP'",
                Integer.class, character)).as("全局只剩一行").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select map_id from public.t_character_position where character_id = ?",
                String.class, character)).as("剩的是目标图").isEqualTo(world.mapId(2));

        // A 章的桌面上没有它（位置行被删 → 行列 null；它不是"在别处"，就是这一章没有它）
        Map<String, Object> boardA = board(world, 1);
        assertThat(listOfMap(boardA, "characters")).hasSize(1);
        assertThat(listOfMap(boardA, "characters").get(0).get("rowNo"))
                .as("A 章桌面不再画它").isNull();
        // B 章桌面上它在 (2,1)
        Map<String, Object> boardB = board(world, 2);
        assertThat(listOfMap(boardB, "characters").get(0).get("rowNo")).isEqualTo(2);
        assertThat(listOfMap(boardB, "characters").get(0).get("colNo")).isEqualTo(1);
    }

    /**
     * 契约 ③.3 第 1 条：**首次落位不受约束**——角色本来不在任何图上时，直接放位 → 200，
     * 且**不产生 `END_TURN`**（首次落位不消耗回合）。
     */
    @Test
    void firstPlacementDoesNotConsumeTheTurn() {
        World world = newWorld();
        String character = newNpcCard(world.token(), "首次落位角色");
        seedMoveStamina(character);
        campaignCharacter(world, character, 1);
        startBattlelessCampaign(world);   // 让"回合"真的存在，END_TURN 才会被观察到

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_action where campaign_id = ? and action_type = ?",
                Integer.class, world.campaignId(), "END_TURN")).as("前提：本回合还没有 END_TURN").isZero();

        ResponseEntity<Map> placed = put("/api/characters/" + character + "/position",
                body("mapId", world.mapId(1), "rowNo", 1, "colNo", 1), world.token());

        assertThat(placed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_action where campaign_id = ?",
                Integer.class, world.campaignId()))
                .as("首次落位不写任何战役行动（更不产生 END_TURN）").isZero();
    }

    /**
     * 契约 ③.3 第 2 条：卡已在 A 图，旧端点 `PUT /characters/{id}/position` 到 B 图 → **`40953`**，
     * 且**一行都不写**（旧行仍在 A）。跨图换位只能走主持人的换章端点。
     */
    @Test
    void oldEndpointRejectsCrossChapterPlacement() {
        World world = newWorld();
        String character = newNpcCard(world.token(), "跨图被拒角色");
        campaignCharacter(world, character, 1);
        insertOnMapRow(character, world.mapId(1), 0, 0);

        assertCode(put("/api/characters/" + character + "/position",
                        body("mapId", world.mapId(2), "rowNo", 1, "colNo", 1), world.token()),
                HttpStatus.CONFLICT, ErrorCode.CROSS_CHAPTER_PLACE_FORBIDDEN);

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position where character_id = ?",
                Integer.class, character)).as("拒绝不留痕").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select map_id from public.t_character_position where character_id = ?",
                String.class, character)).as("仍在原图").isEqualTo(world.mapId(1));
    }

    // ==================== ④ 结束场次仍推进（既有行为不能被改坏） ====================

    /**
     * 契约 ②.4：结束场次写 `progress_chapter_id = 第 3 章` → 同事务把 `current_chapter_no` 抬到 3。
     *
     * 这条守的是「结束场次推进」的既有行为：本批把桌面推导来源从场次改成战役列，
     * 但「结束场次仍然会推进」必须一字不差。
     */
    @Test
    void finishingSessionStillRaisesCurrentChapter() {
        World world = newWorld();
        String sessionId = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();

        assertThat(post("/api/sessions/" + sessionId + "/finish",
                body("progressChapterId", world.chapterId(3)), world.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        assertThat(currentChapterNoInDb(world)).as("结束场次把进度抬到第 3 章").isEqualTo(3);
        Map<String, Object> board = data(get(boardPath(world), world.token()));
        assertThat(board.get("chapterNo")).isEqualTo(3);
        assertThat(board.get("progressChapterId")).isEqualTo(world.chapterId(3));
    }

    /** 结束场次写的是**更靠前**的章时不倒退（`max(现值, 该章序号)`，只升不降）。 */
    @Test
    void finishingEarlierChapterNeverMovesProgressBackwards() {
        World world = newWorld();
        advanceTo(world, 3);

        String sessionId = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();
        assertThat(post("/api/sessions/" + sessionId + "/finish",
                body("progressChapterId", world.chapterId(1)), world.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        assertThat(currentChapterNoInDb(world)).as("只升不降").isEqualTo(3);
    }

    /**
     * 契约 ②.5：`CampaignView` **末尾追加** `currentChapterNo`，且推进章节之后**该值立即是新的**
     * ——不是只在 `/board` 里对。
     *
     * 这条守的是管理页的「推进章节」弹窗：它要靠这个字段列「当前进度之后的章节」。
     * 若前端只能按"最新场次进度"推，别人推进过、页面重新打开就会低估进度，
     * 候选里混进已推进过的章、点了报 `40951`（Lead 2026-11-01 追加口径）。
     */
    @Test
    void campaignViewCarriesCurrentChapterNoAfterAdvancing() {
        World world = newWorld();

        assertThat(myCampaign(world).get("currentChapterNo")).as("开团 = 第 1 章").isEqualTo(1);

        advanceTo(world, 2);

        assertThat(myCampaign(world).get("currentChapterNo"))
                .as("/campaigns/mine 里是推进后的真值").isEqualTo(2);
        assertThat(data(get("/api/campaigns/" + world.campaignId(), world.token())).get("currentChapterNo"))
                .as("详情也是同一个值").isEqualTo(2);
    }

    /** 契约 ②.5：历史战役（`/campaigns/history`）同样带 `currentChapterNo`（终态战役的进度是历史事实）。 */
    @Test
    void campaignHistoryCarriesCurrentChapterNo() {
        World world = newWorld();
        advanceTo(world, 3);
        assertThat(post("/api/campaigns/" + world.campaignId() + "/finish", null, world.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        List<Map<String, Object>> history = dataList(get("/api/campaigns/history", world.token()));
        Map<String, Object> row = history.stream()
                .filter(item -> world.campaignId().equals(item.get("campaignId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("历史战役里没有这个战役"));
        assertThat(row.get("currentChapterNo")).as("历史战役也带进度章节").isEqualTo(3);
        assertThat(row.get("attendanceSummary")).as("既有字段不受影响").isInstanceOf(Map.class);
    }

    // ==================== 夹具 ====================

    /**
     * 一套「店家 + 已发布已上架的 3 章剧本 + 战役 + 第 1/2 章各一张 3×3 地图」。
     *
     * 第 3 章**刻意不建图**：无图章节的空态是同批判据之一（契约 §64.2）。
     * 战役默认 `PREPARING`；需要「推进章节」的用例走 {@link #advanceTo}（它会先把战役开始一场）。
     */
    private record World(String token, String campaignId, String scenarioId,
                         String chapter1, String chapter2, String chapter3,
                         String map1, String map2) {

        String chapterId(int no) {
            return switch (no) {
                case 1 -> chapter1;
                case 2 -> chapter2;
                case 3 -> chapter3;
                default -> throw new IllegalArgumentException("夹具只有 3 章：" + no);
            };
        }

        String mapId(int no) {
            return switch (no) {
                case 1 -> map1;
                case 2 -> map2;
                default -> throw new IllegalArgumentException("夹具只给第 1/2 章建了图：" + no);
            };
        }

        String mapName(int no) {
            return "批次64地图" + no;
        }
    }

    private World newWorld() {
        String token = createShopAndLogin("it_b64_shop_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "批次64剧本_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapter1 = newChapter(token, scenarioId, 1, "第一章");
        String chapter2 = newChapter(token, scenarioId, 2, "第二章");
        String chapter3 = newChapter(token, scenarioId, 3, "第三章");
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "批次64书架_" + suffix), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        // （批次 159 冻结口径）**先建地图、再建战役**：建战役一次性冻结全部已发布章节的地图镜像，
        // 顺序反了镜像就是空的（第 3 章刻意不建图，用于「该章没有地图」判据）。
        String map1 = newMap(token, chapter1, 1);
        String map2 = newMap(token, chapter2, 2);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "批次64团_" + suffix, "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        return new World(token, campaignId, scenarioId, chapter1, chapter2, chapter3, map1, map2);
    }

    private String newChapter(String token, String scenarioId, int chapterNo, String name) {
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", chapterNo, "chapterName", name, "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        return chapterId;
    }

    private String newMap(String token, String chapterId, int no) {
        return data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "批次64地图" + no,
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    /**
     * 战役角色卡（直接落库：本批仍没有它的写接口）。`turnOrder` 决定谁是当前行动者。
     */
    private String campaignCharacter(World world, String characterId, int turnOrder) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " turn_order, created_at, updated_at) values (?, ?, ?, 'ACTIVE', 'FIGHTABLE', ?, ?, ?)",
                id, world.campaignId(), characterId, turnOrder, now, now);
        return id;
    }

    /**
     * 把战役推进到第 `no` 章：先「开始一场」让战役从 `PREPARING` 转 `ONGOING`（推进章节的前置），
     * 再走真实的 `PUT /current-chapter`。
     */
    private void advanceTo(World world, int no) {
        startBattlelessCampaign(world);
        assertThat(put(currentChapterPath(world), body("chapterNo", no), world.token()).getStatusCode())
                .as("推进到第 %s 章应当成功", no).isEqualTo(HttpStatus.OK);
    }

    /** 「开始一场」：战役随之 `PREPARING → ONGOING`（唯一真实的状态转换动作）。 */
    private void startBattlelessCampaign(World world) {
        String status = jdbc.queryForObject("select status from public.t_campaign where campaign_id = ?",
                String.class, world.campaignId());
        if ("ONGOING".equals(status)) {
            return;
        }
        String sessionId = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();
        assertThat(post("/api/sessions/" + sessionId + "/start", null, world.token()).getStatusCode())
                .as("开始场次应当成功").isEqualTo(HttpStatus.OK);
    }

    private String boardPath(World world) {
        return "/api/campaigns/" + world.campaignId() + "/board";
    }

    private String currentChapterPath(World world) {
        return "/api/campaigns/" + world.campaignId() + "/current-chapter";
    }

    private Map<String, Object> board(World world, int chapterNo) {
        return data(get(boardPath(world) + "?chapterNo=" + chapterNo, world.token()));
    }

    /** `/campaigns/mine` 里这个战役那一行（`CampaignView`，契约 ②.5 的判据读它）。 */
    private Map<String, Object> myCampaign(World world) {
        return dataList(get("/api/campaigns/mine", world.token())).stream()
                .filter(row -> world.campaignId().equals(row.get("campaignId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("我的战役里没有这个战役：" + world.campaignId()));
    }

    private int currentChapterNoInDb(World world) {
        Integer value = jdbc.queryForObject(
                "select current_chapter_no from public.t_campaign where campaign_id = ?",
                Integer.class, world.campaignId());
        return value == null ? -1 : value;
    }

    private String updatedAtInDb(World world) {
        return jdbc.queryForObject(
                "select cast(updated_at as varchar) from public.t_campaign where campaign_id = ?",
                String.class, world.campaignId());
    }

    /** 直接落一条 `ON_MAP` 行——只为复现「老库同一张卡多图各一行」的历史数据（契约 ③.1）。 */
    private void insertOnMapRow(String characterId, String mapId, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo,
                LocalDateTime.now(), LocalDateTime.now());
    }

    /**
     * 给**要移动**的卡补合法数值（批次 95 / 契约 §88.2）：等级 / 敏捷决定体力上限，
     * 不补的话数值空值按 0 → 体力 0，`PUT /position` 移动会先撞 `40915`。
     * （位置移动不经过鬼魂闸，但会扣体力，所以只需要体力够付这一次进格。）
     */
    private void seedMoveStamina(String characterId) {
        jdbc.update("update public.t_character set level = 5, agility = 0,"
                        + " stamina_point = 10, max_stamina_point = 10, updated_at = ? where character_id = ?",
                LocalDateTime.now(), characterId);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOfMap(Map<String, Object> view, String key) {
        Object value = view.get(key);
        assertThat(value).as("应当有 %s 数组", key).isInstanceOf(List.class);
        return (List<Map<String, Object>>) value;
    }

    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }

    /** 可变 body：{@code Map.of} 不收 null，而"不传某个可选字段"正是这里要表达的东西。 */
    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                body.put((String) keyValues[i], keyValues[i + 1]);
            }
        }
        return body;
    }

    private String newId(String prefix) {
        return (prefix + java.util.UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }
}

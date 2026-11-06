package com.flyfish.prd;

import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 76 / D96（契约 §4.1）：`GET /api/campaigns/{id}/board` 新增**稀疏顶层数组** `cellBuffs[]`
 * 的端到端测试。
 *
 * # 每个用例保护哪一条口径
 *
 * | 用例 | 契约 |
 * |---|---|
 * | {@link #boardCarriesSparseCellBuffsOfMaterializedCampaign} | §1.1 形状 + §1.2 数据来源：建战役时从模板物化 → `cellBuffs` 恰 1 行、7 项逐项正确；且 `cells[]` 仍是 5 键（体积纪律） |
 * | {@link #boardCellBuffsEmptyWhenNothingMaterialized} | §1.1 末条：没有已物化实例 → **空数组、不是 `null`**；§70.8 时机：建战役后再挂模板**不回溯** |
 * | {@link #boardSkipsCellBuffRowsWhoseCellIsNotOnThisMap} | §1.1 / §4.1 第 3 条：`targetId` 不属于本章地图的脏行**跳过**，不 500 |
 *
 * # 为什么是稀疏顶层数组而不是 `cells[].effectDesc`
 *
 * 桌面画布 200×200 最多 4 万格，`cells[]` 只带「能不能走 / 走一格花几点」（§54.5 与
 * `frontend/src/api/types.ts` 记录的体积纪律）。所以本类除了验行内容，还**钉住 `cells[0]` 的键集合**：
 * 一个把说明文本顺手塞进 `cells` 的坏实现会因为这条断言红掉。
 *
 * # 夹具纪律
 *
 * 世界走真实接口造（剧本 / 章节 / 发布 / 上架 / 地图 / 增减益定义 / 挂靠 / 战役）：这些是**被测行为的
 * 前置**，直插库会让「物化时读到的模板」与真实链路脱节。唯一直接落库的是第 3 条用例里那两行
 * **脏数据**——那正是它要造的形状（接口建不出"目标格在另一张图"的实例行）。
 *
 * 建战役的**顺序**是判据：先建图 → 挂模板 → 再建战役（物化发生在建战役那一刻，§70.8）。
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）。
 */
class Batch76BoardCellDetailFlowTest extends AbstractApiTest {

    // ==================== §1.1 形状 + §1.2 物化 ====================

    /**
     * 契约 §4.1 第 1 条：3×3 图 + 增减益定义（`HEALTH_POINT` −2、定义持续 3）挂到 (1,1)（持续 3）
     * → 建战役物化第 1 章 → `/board.cellBuffs` **恰 1 行**，且 7 项逐项正确。
     *
     * 同时钉住体积纪律：`cells[0]` 的 JSON 键集合**仍是 5 个**（`rowNo` / `colNo` / `cellType` /
     * `passable` / `moveCost`）——格增减益必须是**顶层**数组，不是塞进每格的说明文本。
     *
     * 断言全部按**契约原文的值**写：`remainingRounds = 3` 来自挂靠时给的 `durationRounds`（物化复制），
     * 不是从响应里抄；`buffName` 带 `suffix` 保证匹配的确实是本用例建的定義。
     */
    @Test
    void boardCarriesSparseCellBuffsOfMaterializedCampaign() {
        World shell = newWorldShell("sparse");
        String buffId = createBuff(shell.token(), "毒沼", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));
        String cellId = cellIdAt(shell.token(), shell.mapId(), 1, 1);
        attachOk(shell.token(), shell.mapId(), cellId, buffId, Map.of("durationRounds", 3));

        World world = withCampaign(shell, createCampaign(shell.token(), shell.scenarioId(), "格详情团"));

        Map<String, Object> board = data(get(boardPath(world), world.token()));
        List<Map<String, Object>> cellBuffs = listOfMap(board, "cellBuffs");
        assertThat(cellBuffs).as("只挂了一个格子 → 稀疏数组恰 1 行").hasSize(1);

        Map<String, Object> row = cellBuffs.get(0);
        assertThat(row.get("rowNo")).as("坐标来自 T_MAP_CELL，存储从 0 起").isEqualTo(1);
        assertThat(row.get("colNo")).isEqualTo(1);
        assertThat(row.get("buffId")).isEqualTo(buffId);
        assertThat(row.get("buffName")).as("从定义读，名字带 suffix 才能证明是本用例建的").isEqualTo("毒沼_" + suffix);
        assertThat(row.get("buffCategory")).as("定义类别原样出").isEqualTo("DEBUFF");
        assertThat(row.get("remainingRounds")).as("= 挂靠时给的 durationRounds（物化复制，§70.8）").isEqualTo(3);

        List<Map<String, Object>> effects = listOfMap(row, "effects");
        assertThat(effects).as("效果按定义展开（实例行不存效果数值，§70.7 第 3 条）").hasSize(1);
        assertThat(effects.get(0).get("effectTarget")).isEqualTo("HEALTH_POINT");
        assertThat(((Number) effects.get(0).get("effectValue")).intValue()).as("定义的效果数值原样带出").isEqualTo(-2);
        assertThat(effects.get(0).get("attrCode")).as("非 ATTR 目标恒 null（§70.3）").isNull();

        // 体积纪律：cells[] 仍只有既有的 5 项，没被塞进格增减益说明
        List<Map<String, Object>> cells = listOfMap(board, "cells");
        assertThat(cells).as("3×3 图的格子照常全量返回").hasSize(9);
        assertThat(cells.get(0).keySet())
                .as("cells[0] 的 JSON 键集合仍为 5 个（不把说明塞进 cells）")
                .containsExactlyInAnyOrder("rowNo", "colNo", "cellType", "passable", "moveCost");
    }

    // ==================== 空数组 / 不回溯 ====================

    /**
     * 契约 §4.1 第 2 条：无挂靠时建战役 → `cellBuffs` 是**空数组**（不是 `null`）；
     * **建战役之后再挂模板仍为空**（固化 §70.8 的物化时机：只在建战役 / 开章那一刻复制，不回溯）。
     *
     * 「再挂模板后仍为空」这一半是重点：一个每次读都回查 `T_MAP_CELL_BUFF` 的坏实现能过前半段，
     * 但会被后半段抓住——那等于把"已物化"与"当前模板"混成一件事。
     * 末尾再查一行库：模板确实挂上了、实例行确实是 0（证明空是**跳过**而不是整个读口坏了）。
     */
    @Test
    void boardCellBuffsEmptyWhenNothingMaterialized() {
        World shell = newWorldShell("empty");
        World world = withCampaign(shell, createCampaign(shell.token(), shell.scenarioId(), "空格增减益团"));

        Map<String, Object> before = data(get(boardPath(world), world.token()));
        assertThat(before.get("cellBuffs")).as("没有已物化实例 → 空数组，绝不是 null")
                .isInstanceOf(List.class);
        assertThat(listOfMap(before, "cellBuffs")).as("没有挂模板 → 0 条").isEmpty();

        // 建战役之后再挂模板：物化已经发生过，不会回溯复制
        String buffId = createBuff(world.token(), "后挂毒沼", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -1)));
        String cellId = cellIdAt(world.token(), world.mapId(), 0, 2);
        attachOk(world.token(), world.mapId(), cellId, buffId, Map.of("durationRounds", 3));

        Map<String, Object> after = data(get(boardPath(world), world.token()));
        assertThat(listOfMap(after, "cellBuffs"))
                .as("战役建立后再挂模板不会回溯出现（§70.8 时机口径）").isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from public.t_map_cell_buff where map_id = ?",
                Integer.class, world.mapId())).as("模板确实挂上了").isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_buff"
                        + " where campaign_id = ? and target_type = 'MAP_CELL'",
                Integer.class, world.campaignId())).as("但本战役没有任何实例行").isZero();
    }

    // ==================== 脏行跳过 ====================

    /**
     * 契约 §4.1 第 3 条：直插 `T_CAMPAIGN_BUFF` 的两行脏数据——`target_id` 分别是
     * **另一张图的真实格子 id**（查得到但不在本章地图索引里）与**不存在的格子 id**——`cellBuffs` 跳过它们
     * （空数组）且**不 500**。
     *
     * 两个形状都要：只测"不存在"的话，「按 targetId 直接 join T_MAP_CELL、join 不到就当坐标 null」
     * 这类会抛 NPE / 脏数据的实现可能漏网；只测"另一张图"的话，索引命中路径的隔离性没被证明。
     *
     * 直插而不是走接口：接口建不出「目标格在另一张图」的实例行——那正是本用例要造的脏形状。
     * 列按 `tools/schema/designs/t-campaign-buff.json` 的设计源填（`reserve_*` 可空，省略）。
     */
    @Test
    void boardSkipsCellBuffRowsWhoseCellIsNotOnThisMap() {
        World shell = newWorldShell("ghost");
        World world = withCampaign(shell, createCampaign(shell.token(), shell.scenarioId(), "脏行团"));
        assertThat(listOfMap(data(get(boardPath(world), world.token())), "cellBuffs"))
                .as("夹具前置：本章地图上本来没有已物化的格增减益").isEmpty();

        String buffId = createBuff(world.token(), "脏行减益", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -1)));
        // 另一张图（另造一个店家的另一个剧本：只要不是本章地图，目标格就不在本章索引里）上的真实格子
        World other = newWorldShell("ghostother");
        String foreignCellId = cellIdAt(other.token(), other.mapId(), 0, 0);
        String missingCellId = "it_b76_no_such_cell_" + suffix;

        insertCampaignBuff(world.campaignId(), foreignCellId, buffId, 3);
        insertCampaignBuff(world.campaignId(), missingCellId, buffId, 3);
        assertThat(instanceRowCount(world.campaignId())).as("两行脏数据确实落在本战役下").isEqualTo(2);

        ResponseEntity<Map> resp = get(boardPath(world), world.token());
        assertThat(resp.getStatusCode()).as("脏行必须被跳过，不许 500（body=%s）", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(listOfMap(data(resp), "cellBuffs"))
                .as("两个 targetId 都不在本章地图索引里 → 全部跳过").isEmpty();
    }

    // ==================== 夹具：世界 ====================

    /**
     * 一个「店家 + 已发布已上架的 1 章剧本 +（可选）3×3 地图 +（可选）战役」的世界。
     *
     * `campaignId` 可空：物化用例必须**先挂模板、后建战役**，所以分两步造世界
     * （{@link #newWorldShell} → 挂模板 → {@link #withCampaign}）。
     */
    private record World(String token, String scenarioId, String chapterId, String mapId, String campaignId) {
    }

    /** 半成品世界：有店 / 剧本 / 章节 / 地图，**还没有战役**。 */
    private World newWorldShell(String label) {
        String token = createShopInGroup("it_b76_" + label + "_" + suffix, null);
        String scenarioId = shelveNewScenario(token, "批次76桌面剧本" + label);
        String chapterId = chapterIdOf(token, scenarioId);
        String mapId = createMap(token, chapterId, "批次76桌面地图" + label, 3, 3);
        return new World(token, scenarioId, chapterId, mapId, null);
    }

    private World withCampaign(World shell, String campaignId) {
        return new World(shell.token(), shell.scenarioId(), shell.chapterId(), shell.mapId(), campaignId);
    }

    private String createShopInGroup(String loginName, String groupId) {
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, Roles.SHOP, groupId);
        assertThat(user.getUserId()).as("造店家账号应当成功").isNotBlank();
        return login(loginName, DEFAULT_PASSWORD);
    }

    /** 建剧本 → 发布章节 → 发布剧本 → 建书架并上架（开团的前置，与既有夹具同一套）。 */
    private String shelveNewScenario(String token, String name) {
        String scenarioId = data(post("/api/scenarios",
                Map.of("scenarioName", name + "_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                Map.of("bookshelfName", "书架_" + suffix), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", Map.of("scenarioId", scenarioId), token);
        return scenarioId;
    }

    private String chapterIdOf(String token, String scenarioId) {
        List<Map<String, Object>> chapters = dataList(
                get("/api/scenarios/" + scenarioId + "/chapters", token));
        assertThat(chapters).as("剧本应当有第一章").isNotEmpty();
        return chapters.get(0).get("chapterId").toString();
    }

    private String createMap(String token, String chapterId, String name, int rows, int cols) {
        ResponseEntity<Map> resp = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", name + "_" + suffix,
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token);
        assertThat(resp.getStatusCode()).as("建图应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapId").toString();
    }

    /** 建战役（物化第 1 章地图上的格增减益模板，§70.8；返回 `campaignId`）。 */
    private String createCampaign(String token, String scenarioId, String name) {
        ResponseEntity<Map> resp = post("/api/campaigns",
                Map.of("campaignName", name + "_" + suffix, "scenarioId", scenarioId), token);
        assertThat(resp.getStatusCode()).as("建战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignId").toString();
    }

    // ==================== 夹具：增减益定义与地图挂靠 ====================

    private String createBuff(String token, String name, String category, Object durationRounds,
                              List<Map<String, Object>> effects) {
        Map<String, Object> body = new HashMap<>();
        body.put("buffName", name + "_" + suffix);
        body.put("buffDesc", "自动化测试");
        body.put("buffCategory", category);
        if (durationRounds != null) {
            body.put("durationRounds", durationRounds);
        }
        body.put("effects", effects);
        ResponseEntity<Map> resp = post("/api/buffs", body, token);
        assertThat(resp.getStatusCode()).as("建增减益应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buffId").toString();
    }

    private Map<String, Object> effect(String target, String attrCode, int value) {
        Map<String, Object> row = new HashMap<>();
        row.put("effectTarget", target);
        if (attrCode != null) {
            row.put("attrCode", attrCode);
        }
        row.put("effectValue", value);
        return row;
    }

    /** 某坐标的格子 id（走真实读接口，`row_no` / `col_no` **从 0 起**）。 */
    private String cellIdAt(String token, String mapId, int rowNo, int colNo) {
        List<Map<String, Object>> cells = dataList(get("/api/maps/" + mapId + "/cells", token));
        return cells.stream()
                .filter(cell -> Integer.valueOf(rowNo).equals(cell.get("rowNo"))
                        && Integer.valueOf(colNo).equals(cell.get("colNo")))
                .map(cell -> cell.get("mapCellId").toString())
                .findFirst()
                .orElseThrow(() -> new AssertionError("地图 " + mapId + " 上没有 (" + rowNo + "," + colNo + ")"));
    }

    private void attachOk(String token, String mapId, String mapCellId, String buffId,
                          Map<String, Object> body) {
        ResponseEntity<Map> resp = put(
                "/api/maps/" + mapId + "/cells/" + mapCellId + "/buffs/" + buffId, body, token);
        assertThat(resp.getStatusCode()).as("挂靠应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 直插一行战役增减益实例（只用于"脏数据"用例：接口建不出跨图的 `targetId`）。 */
    private void insertCampaignBuff(String campaignId, String targetId, String buffId, int remainingRounds) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_buff"
                        + " (campaign_buff_id, campaign_id, target_type, target_id, buff_id,"
                        + " remaining_rounds, created_at, updated_at)"
                        + " values (?, ?, 'MAP_CELL', ?, ?, ?, ?, ?)",
                newId("cb_"), campaignId, targetId, buffId, remainingRounds, now, now);
    }

    // ==================== 端点与查询辅助 ====================

    private String boardPath(World world) {
        return "/api/campaigns/" + world.campaignId() + "/board";
    }

    private int instanceRowCount(String campaignId) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_buff"
                + " where campaign_id = ? and target_type = 'MAP_CELL'", Integer.class, campaignId);
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOfMap(Map<String, Object> view, String key) {
        Object value = view.get(key);
        assertThat(value).as("视图里应当有 %s 数组", key).isInstanceOf(List.class);
        return new ArrayList<>((List<Map<String, Object>>) value);
    }
}

package com.flyfish.prd;

import com.flyfish.prd.map.MapCellTypes;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （批次 159 / 契约 §149 / 业务规则 §90）战役五类镜像彻底化——**写入口 + 删除保护**的端到端覆盖。
 *
 * <p>覆盖三件事：
 * <ol>
 *   <li><b>建战役一次性冻结全部已发布章节及其地图</b>：剧本 2 个已发布章节、各带地图 / 建筑 / 地格增减益；
 *       建团后 1 剧本行 + 2 章节行、2 地图快照、两图全部格子快照、建筑快照（名称 / 说明 / 可摧毁逐行复制）、
 *       两章各一条格增减益实例行（全部 jdbc 直查）。</li>
 *   <li><b>冻结后实际变化不进战役</b>：建团后实际新增第 3 章（并建图）、改实际章节名 / 地图名 →
 *       快照仍是 2 章 2 图，名称不变，第 3 章没有任何镜像行。</li>
 *   <li><b>删除实际地图不破坏战役</b>（§149.4）：被镜像的图 → 快照行全在、图上角色位置行仍
 *       {@code ON_MAP} 且坐标不变；实际地图行 / 格子 / 落位仍物理删除。未被镜像的图 → 按批次 158
 *       的离场口径清位置行（证明保护按「是否被镜像命中」判定，不是无条件保留）。</li>
 * </ol>
 *
 * <p>数据用 {@link AbstractApiTest#suffix} 隔离：库是同一个 {@code mvn test} 内共享的。
 */
class Batch159CampaignMirrorFreezeFlowTest extends AbstractApiTest {

    // ==================== 1. 建战役冻结全部章节 ====================

    @Test
    void campaignCreationFreezesAllPublishedChaptersMapsBuildingsAndCellBuffs() {
        String token = createShopAndLogin("it_b159_freeze_" + suffix);
        String scenarioId = createScenario(token, "镜像冻结剧本");
        String ch1 = createChapter(token, scenarioId, 1, "第一章");
        String ch2 = createChapter(token, scenarioId, 2, "第二章");
        publishChapter(token, ch1);
        publishChapter(token, ch2);
        publishScenario(token, scenarioId);
        shelfScenario(token, scenarioId);
        String map1 = createMap(token, ch1, "一章图");
        String map2 = createMap(token, ch2, "二章图");
        // 建筑：每张图各落一栋；定义不同（名称 / 可摧毁不同）便于逐行验证复制的不是同一行
        String building1 = newBuilding(token, "镜像灯塔", "灯塔说明", 1);
        String building2 = newBuilding(token, "镜像酒馆", "酒馆说明", 0);
        placeBuilding(token, map1, building1, 0, 0);
        placeBuilding(token, map2, building2, 0, 0);
        // 地格增减益模板：每张图各挂一条（模板行随章节一次性物化成战役实例行）
        String buffId = newBuff(token, "镜像地格增益");
        attachCellBuff(token, map1, cellIdAt(token, map1, 2, 2), buffId);
        attachCellBuff(token, map2, cellIdAt(token, map2, 2, 2), buffId);
        // 前置：模板 / 落位真的造出来了（避免「空库也能通过」的无效断言）
        assertThat(countRows("t_map_cell_buff", "map_id", map1)).isEqualTo(1);
        assertThat(countRows("t_map_cell_buff", "map_id", map2)).isEqualTo(1);
        assertThat(countRows("t_map_building", "map_id", map1)).isEqualTo(1);
        assertThat(countRows("t_map_building", "map_id", map2)).isEqualTo(1);

        String campaignId = createCampaign(token, scenarioId, "冻结团");

        // ---- 剧本 / 章节镜像：1 行剧本级 + 2 行章节 ----
        assertThat(count("select count(*) from public.t_campaign_scenario_snapshot"
                + " where campaign_id = ? and chapter_id is null", campaignId))
                .as("剧本级镜像行").isEqualTo(1);
        assertThat(count("select count(*) from public.t_campaign_scenario_snapshot"
                + " where campaign_id = ? and chapter_id is not null", campaignId))
                .as("两个已发布章节各一行镜像").isEqualTo(2);

        // ---- 地图镜像：2 行（每章一张），来源地图 id 对得上 ----
        assertThat(jdbc.queryForList(
                "select source_map_id from public.t_campaign_map_snapshot"
                        + " where campaign_id = ? order by source_map_id", String.class, campaignId))
                .as("两章地图各一行快照").containsExactlyInAnyOrder(map1, map2);

        // ---- 格子镜像：每张图 3×3 = 9 格 ----
        assertThat(count("select count(*) from public.t_campaign_map_cell_snapshot c"
                + " join public.t_campaign_map_snapshot m on m.map_snapshot_id = c.map_snapshot_id"
                + " where m.campaign_id = ?", campaignId))
                .as("两张 3×3 地图共 18 行格子快照").isEqualTo(18);

        // ---- 建筑镜像：2 行；名称 / 说明 / 可摧毁 / 状态逐列是镜像时刻的值 ----
        assertThat(count("select count(*) from public.t_campaign_building_snapshot"
                + " where campaign_id = ?", campaignId)).as("两张图各一栋建筑镜像").isEqualTo(2);
        assertThat(buildingSnapshotCountOf(campaignId, map1)).as("一章图的建筑镜像").isEqualTo(1);
        assertThat(buildingSnapshotCountOf(campaignId, map2)).as("二章图的建筑镜像").isEqualTo(1);
        assertThat(buildingSnapshotString(campaignId, map1, "building_name")).isEqualTo("镜像灯塔_" + suffix);
        assertThat(buildingSnapshotString(campaignId, map1, "building_desc")).isEqualTo("灯塔说明");
        assertThat(buildingSnapshotInt(campaignId, map1, "destructible")).isEqualTo(1);
        assertThat(buildingSnapshotString(campaignId, map2, "building_name")).isEqualTo("镜像酒馆_" + suffix);
        assertThat(buildingSnapshotString(campaignId, map2, "building_desc")).isEqualTo("酒馆说明");
        assertThat(buildingSnapshotInt(campaignId, map2, "destructible")).isEqualTo(0);
        assertThat(count("select count(*) from public.t_campaign_building_snapshot"
                + " where campaign_id = ? and status = 'ENABLED'", campaignId))
                .as("建筑镜像行初始状态 = 启用").isEqualTo(2);

        // ---- 地格增减益实例：两章各一条，target_id = 来源格子的 map_cell_id，模板回合数原样复制 ----
        assertThat(count("select count(*) from public.t_campaign_buff"
                + " where campaign_id = ? and target_type = 'MAP_CELL'", campaignId))
                .as("两章各一条格增减益实例行").isEqualTo(2);
        assertThat(jdbc.queryForList(
                "select target_id from public.t_campaign_buff"
                        + " where campaign_id = ? and target_type = 'MAP_CELL' order by target_id",
                String.class, campaignId))
                .as("实例行指向两张图各自挂靠的格子").containsExactlyInAnyOrder(
                        cellIdAt(token, map1, 2, 2), cellIdAt(token, map2, 2, 2));
        assertThat(jdbc.queryForList(
                "select remaining_rounds from public.t_campaign_buff"
                        + " where campaign_id = ? and target_type = 'MAP_CELL'",
                Integer.class, campaignId))
                .as("模板 durationRounds = 2 原样复制进实例行").containsExactly(2, 2);
    }

    // ==================== 2. 冻结后实际变化不进战役 ====================

    @Test
    void laterActualChaptersAndRenamesDoNotEnterFrozenCampaign() {
        String token = createShopAndLogin("it_b159_frozen_" + suffix);
        String scenarioId = createScenario(token, "冻结后变化剧本");
        String ch1 = createChapter(token, scenarioId, 1, "原第一章");
        String ch2 = createChapter(token, scenarioId, 2, "原第二章");
        publishChapter(token, ch1);
        publishChapter(token, ch2);
        publishScenario(token, scenarioId);
        shelfScenario(token, scenarioId);
        String map1 = createMap(token, ch1, "原一章图");
        String map2 = createMap(token, ch2, "原二章图");

        String campaignId = createCampaign(token, scenarioId, "冻结后变化团");

        // 建战役之后：实际新增第 3 章（并建图）
        String ch3 = createChapter(token, scenarioId, 3, "后来的第三章");
        publishChapter(token, ch3);
        String map3 = createMap(token, ch3, "后来的三章图");
        // 改实际章节名 / 地图名
        assertThat(put("/api/chapters/" + ch2, Map.of("chapterName", "改后的第二章"), token)
                .getStatusCode()).as("改实际章节名应当成功").isEqualTo(HttpStatus.OK);
        assertThat(put("/api/maps/" + map2, Map.of("mapName", "改后的二章图"), token)
                .getStatusCode()).as("改实际地图名应当成功").isEqualTo(HttpStatus.OK);

        // 快照仍是 2 章 2 图：后来新增的第 3 章 / 图没有任何镜像行
        assertThat(count("select count(*) from public.t_campaign_scenario_snapshot"
                + " where campaign_id = ? and chapter_id is not null", campaignId))
                .as("快照仍只有 2 个章节行").isEqualTo(2);
        assertThat(count("select count(*) from public.t_campaign_scenario_snapshot"
                + " where campaign_id = ? and chapter_id = ?", campaignId, ch3))
                .as("后来新增的第 3 章不进战役").isZero();
        assertThat(count("select count(*) from public.t_campaign_map_snapshot"
                + " where campaign_id = ?", campaignId)).as("快照仍只有 2 张地图").isEqualTo(2);
        assertThat(count("select count(*) from public.t_campaign_map_snapshot"
                + " where campaign_id = ? and source_map_id = ?", campaignId, map3))
                .as("后来新增的第三章地图不进战役").isZero();

        // 镜像行不刷新：章节名 / 地图名都停在冻结时刻
        assertThat(jdbc.queryForObject(
                "select chapter_name from public.t_campaign_scenario_snapshot"
                        + " where campaign_id = ? and chapter_id = ?",
                String.class, campaignId, ch2)).as("章节名镜像不随实际改名").isEqualTo("原第二章");
        assertThat(jdbc.queryForObject(
                "select map_name from public.t_campaign_map_snapshot"
                        + " where campaign_id = ? and source_map_id = ?",
                String.class, campaignId, map2)).as("地图名镜像不随实际改名")
                .isEqualTo("原二章图_" + suffix);
    }

    // ==================== 3. 删除实际地图：镜像保护的判定 ====================

    @Test
    void deletingActualMapKeepsMirroredSnapshotsAndPositionsButReleasesUnmirroredMap() {
        String token = createShopAndLogin("it_b159_delete_" + suffix);
        String scenarioId = createScenario(token, "删除保护剧本");
        String ch1 = createChapter(token, scenarioId, 1, "第一章");
        publishChapter(token, ch1);
        publishScenario(token, scenarioId);
        shelfScenario(token, scenarioId);
        String map1 = createMap(token, ch1, "被镜像的图");
        String building1 = newBuilding(token, "被镜像的楼", "楼说明", 1);
        placeBuilding(token, map1, building1, 0, 0);
        // 图上角色（位置行是删除保护的核心证据）
        String npc1 = newNpc(token, "镜像图上的角色");
        assertThat(move(token, npc1, map1, 2, 2).getStatusCode())
                .as("放上被镜像的图应当成功").isEqualTo(HttpStatus.OK);

        String campaignId = createCampaign(token, scenarioId, "删除保护团");

        // 未被任何战役镜像的图：建战役**之后**再造（独立章节 + 图 + 角色）
        String standalone = data(post("/api/chapters",
                Map.of("chapterName", "独立章节_" + suffix, "chapterContent", "正文"), token))
                .get("chapterId").toString();
        String map3 = data(post("/api/maps", Map.of(
                "chapterId", standalone, "mapName", "未被镜像的图_" + suffix,
                "rowCount", 2, "colCount", 2, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        String npc2 = newNpc(token, "离场角色");
        assertThat(move(token, npc2, map3, 0, 0).getStatusCode())
                .as("放上未被镜像的图应当成功").isEqualTo(HttpStatus.OK);

        // 前置：镜像快照与两条位置行都在
        assertThat(count("select count(*) from public.t_campaign_map_snapshot"
                + " where campaign_id = ? and source_map_id = ?", campaignId, map1)).isEqualTo(1);
        assertThat(mirroredCellSnapshotCount(campaignId)).isEqualTo(9);
        assertThat(buildingSnapshotCountOf(campaignId, map1)).isEqualTo(1);
        assertThat(positionStatus(npc1, map1)).as("前置：被镜像图上 ON_MAP").isEqualTo("ON_MAP");
        assertThat(positionStatus(npc2, map3)).as("前置：未被镜像图上 ON_MAP").isEqualTo("ON_MAP");

        // ---- 删除被镜像的图 ----
        assertThat(post("/api/maps/" + map1 + "/delete", null, token).getStatusCode())
                .as("删除应当成功").isEqualTo(HttpStatus.OK);

        // 战役快照一行不动（地图 / 格子 / 建筑）
        assertThat(count("select count(*) from public.t_campaign_map_snapshot"
                + " where campaign_id = ? and source_map_id = ?", campaignId, map1))
                .as("地图镜像行仍在").isEqualTo(1);
        assertThat(mirroredCellSnapshotCount(campaignId)).as("格子镜像行仍在").isEqualTo(9);
        assertThat(buildingSnapshotCountOf(campaignId, map1)).as("建筑镜像行仍在").isEqualTo(1);
        // 位置行保持原样：ON_MAP + 坐标不变（战役继续可玩）
        assertThat(positionStatus(npc1, map1)).as("被镜像图的角色位置保持 ON_MAP").isEqualTo("ON_MAP");
        assertThat(positionInt(npc1, map1, "row_no")).as("行号不变").isEqualTo(2);
        assertThat(positionInt(npc1, map1, "col_no")).as("列号不变").isEqualTo(2);
        // 实际物仍物理删除
        assertThat(countRows("t_map", "map_id", map1)).as("实际地图行已物理删除").isZero();
        assertThat(countRows("t_map_cell", "map_id", map1)).as("实际格子已物理删除").isZero();
        assertThat(countRows("t_map_building", "map_id", map1)).as("实际落位已物理删除").isZero();

        // ---- 删除未被镜像的图：维持批次 158 的离场清理 ----
        assertThat(post("/api/maps/" + map3 + "/delete", null, token).getStatusCode())
                .as("删除应当成功").isEqualTo(HttpStatus.OK);
        assertThat(positionStatus(npc2, map3)).as("未被镜像图的角色位置改为离场").isEqualTo("OFF_MAP");
        assertThat(count("select count(*) from public.t_character_position"
                + " where character_id = ? and map_id = ?"
                + " and (row_no is not null or col_no is not null"
                + " or map_building_id is not null or entered_at is not null)",
                npc2, map3)).as("离场后坐标 / 落位 / enteredAt 清空").isZero();
        // 反证：保护不是「无条件保留」——两张图的位置行结局不同
        assertThat(positionStatus(npc1, map1)).isEqualTo("ON_MAP");
        assertThat(positionStatus(npc2, map3)).isEqualTo("OFF_MAP");
    }

    // ==================== 夹具 ====================

    private String createScenario(String token, String name) {
        ResponseEntity<Map> resp = post("/api/scenarios", Map.of(
                "scenarioName", name + "_" + suffix, "scenarioSummary", "批次159镜像用例"), token);
        assertThat(resp.getStatusCode()).as("建剧本应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("scenarioId").toString();
    }

    private String createChapter(String token, String scenarioId, int chapterNo, String name) {
        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/chapters", Map.of(
                "chapterNo", chapterNo, "chapterName", name, "chapterContent", "正文"), token);
        assertThat(resp.getStatusCode()).as("建章节应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("chapterId").toString();
    }

    private void publishChapter(String token, String chapterId) {
        assertThat(post("/api/chapters/" + chapterId + "/publish", null, token).getStatusCode())
                .as("发布章节应当成功").isEqualTo(HttpStatus.OK);
    }

    private void publishScenario(String token, String scenarioId) {
        assertThat(post("/api/scenarios/" + scenarioId + "/publish", null, token).getStatusCode())
                .as("发布剧本应当成功").isEqualTo(HttpStatus.OK);
    }

    private void shelfScenario(String token, String scenarioId) {
        String bookshelfId = data(post("/api/bookshelves",
                Map.of("bookshelfName", "批次159书架_" + suffix), token)).get("bookshelfId").toString();
        assertThat(post("/api/bookshelves/" + bookshelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), token).getStatusCode())
                .as("剧本上架应当成功").isEqualTo(HttpStatus.OK);
    }

    private String createMap(String token, String chapterId, String name) {
        ResponseEntity<Map> resp = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", name + "_" + suffix,
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token);
        assertThat(resp.getStatusCode()).as("建图应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapId").toString();
    }

    /** 一格地图格子的 id（格子增减益挂靠用）。 */
    private String cellIdAt(String token, String mapId, int rowNo, int colNo) {
        return dataList(get("/api/maps/" + mapId + "/cells", token)).stream()
                .filter(cell -> Integer.valueOf(rowNo).equals(cell.get("rowNo"))
                        && Integer.valueOf(colNo).equals(cell.get("colNo")))
                .findFirst().orElseThrow(() -> new AssertionError(
                        "地图 " + mapId + " 上找不到格子 (" + rowNo + "," + colNo + ")"))
                .get("mapCellId").toString();
    }

    private String newBuilding(String token, String name, String desc, int destructible) {
        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", name + "_" + suffix, "buildingDesc", desc,
                "destructible", destructible,
                "cells", List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0))), token);
        assertThat(resp.getStatusCode()).as("建建筑应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buildingId").toString();
    }

    private Map<String, Object> shapeCell(int rowNo, int colNo, int isEntrance) {
        return Map.of("rowNo", rowNo, "colNo", colNo, "cellType", MapCellTypes.GRASS,
                "passable", 1, "moveCost", 1, "isEntrance", isEntrance);
    }

    private String placeBuilding(String token, String mapId, String buildingId, int originRow, int originCol) {
        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", originRow, "originCol", originCol), token);
        assertThat(resp.getStatusCode()).as("落位应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapBuildingId").toString();
    }

    private String newBuff(String token, String name) {
        ResponseEntity<Map> resp = post("/api/buffs", Map.of(
                "buffName", name + "_" + suffix, "buffDesc", "批次159地格增减益",
                "buffCategory", "BUFF",
                "effects", List.of(Map.of("effectTarget", "MIND_POINT", "effectValue", 1))), token);
        assertThat(resp.getStatusCode()).as("建增减益应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buffId").toString();
    }

    private void attachCellBuff(String token, String mapId, String mapCellId, String buffId) {
        assertThat(put("/api/maps/" + mapId + "/cells/" + mapCellId + "/buffs/" + buffId,
                Map.of("durationRounds", 2), token).getStatusCode())
                .as("格增减益挂靠应当成功").isEqualTo(HttpStatus.OK);
    }

    private String createCampaign(String token, String scenarioId, String name) {
        ResponseEntity<Map> resp = post("/api/campaigns", Map.of(
                "campaignName", name + "_" + suffix, "scenarioId", scenarioId), token);
        assertThat(resp.getStatusCode()).as("建战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignId").toString();
    }

    private String newNpc(String token, String name) {
        ResponseEntity<Map> resp = post("/api/npc-characters", Map.of(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("建 NPC 应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    private ResponseEntity<Map> move(String token, String characterId, String mapId, int rowNo, int colNo) {
        return put("/api/characters/" + characterId + "/position",
                Map.of("mapId", mapId, "rowNo", rowNo, "colNo", colNo), token);
    }

    // ==================== jdbc 直查辅助 ====================

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private int countRows(String table, String column, String value) {
        return count("select count(*) from public." + table + " where " + column + " = ?", value);
    }

    private int mirroredCellSnapshotCount(String campaignId) {
        return count("select count(*) from public.t_campaign_map_cell_snapshot c"
                + " join public.t_campaign_map_snapshot m on m.map_snapshot_id = c.map_snapshot_id"
                + " where m.campaign_id = ?", campaignId);
    }

    private int buildingSnapshotCountOf(String campaignId, String sourceMapId) {
        return count("select count(*) from public.t_campaign_building_snapshot bs"
                + " join public.t_campaign_map_snapshot m on m.map_snapshot_id = bs.map_snapshot_id"
                + " where m.campaign_id = ? and m.source_map_id = ?", campaignId, sourceMapId);
    }

    private String buildingSnapshotString(String campaignId, String sourceMapId, String column) {
        return jdbc.queryForObject("select bs." + column + " from public.t_campaign_building_snapshot bs"
                + " join public.t_campaign_map_snapshot m on m.map_snapshot_id = bs.map_snapshot_id"
                + " where m.campaign_id = ? and m.source_map_id = ?",
                String.class, campaignId, sourceMapId);
    }

    private int buildingSnapshotInt(String campaignId, String sourceMapId, String column) {
        Integer n = jdbc.queryForObject("select bs." + column
                        + " from public.t_campaign_building_snapshot bs"
                        + " join public.t_campaign_map_snapshot m on m.map_snapshot_id = bs.map_snapshot_id"
                        + " where m.campaign_id = ? and m.source_map_id = ?",
                Integer.class, campaignId, sourceMapId);
        return n == null ? -1 : n;
    }

    private String positionStatus(String characterId, String mapId) {
        return jdbc.queryForObject("select status from public.t_character_position"
                + " where character_id = ? and map_id = ?", String.class, characterId, mapId);
    }

    private int positionInt(String characterId, String mapId, String column) {
        Integer n = jdbc.queryForObject("select " + column + " from public.t_character_position"
                + " where character_id = ? and map_id = ?", Integer.class, characterId, mapId);
        return n == null ? -1 : n;
    }
}

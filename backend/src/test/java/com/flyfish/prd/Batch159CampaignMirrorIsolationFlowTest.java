package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.map.MapCellTypes;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （批次 159 / 契约 §149.3 / §149.4 / §149.5 / 业务规则 §90 R2 / R3 / R4）：
 * **战役读口全部只读镜像**——实际物改名 / 改格子 / 删除 / 归档之后，战役照常可读可玩。
 *
 * <p>与 {@link Batch159CampaignMirrorFreezeFlowTest}（写入口：冻结了什么）互为两半：
 * 本类钉的是**读口**——`/board` 的章节 / 地图 / 格子 / 建筑、角色 `mapChapterNo`、
 * 战役列表与详情的剧本名、战役层 MOVE、以及世界观只读端点。
 *
 * <p>覆盖六组：
 * <ol>
 *   <li>建战役后 `/board` 与镜像一致；改实际章节名 / 地图名 / 格子 / 建筑名后 `/board` 不变；</li>
 *   <li>删除实际地图后 `/board` 仍返回同一来源 mapId / mapName / 格子 / 建筑，位置行仍 `ON_MAP`，
 *       战役层 MOVE 仍成功（证明动作上下文也读镜像）；</li>
 *   <li>删除实际建筑（先把地图删掉使落位不存在）后 `/board` 建筑名仍在（读建筑快照）；</li>
 *   <li>归档剧本后战役列表 / 详情 `scenarioName` 与 `/board` 照常；</li>
 *   <li>建战役后实际新增章节不进 `/board` 章节清单；`PUT current-chapter` 到新章号按镜像校验拒绝（40000）；</li>
 *   <li>世界观只读端点：改 / 停用实际世界观后仍返回发布快照；别人读 40411；无世界观 `data = null`。</li>
 * </ol>
 */
class Batch159CampaignMirrorIsolationFlowTest extends AbstractCampaignActionTest {

    // ==================== 1. /board 只读镜像；实际改名 / 改格子不进战役 ====================

    @Test
    void boardReadsMirrorAndActualRenamesDoNotLeak() {
        // 建筑：2×1（入口 + 内格，地形 WOOD / moveCost 2），落在 (0,0) 覆盖底色格（战役前落位）
        MirrorWorld world = newMirrorWorld(2, 3, 3, "镜像客栈");
        String map1 = world.mapIds().get(0);
        String buildingId = world.buildingId();
        // 角色：拉进战役后在第一章图上落位（位置行是活数据，不在镜像里）
        String npc = newNpc(world.token(), "读镜像的角色");
        String cc = addCard(world, npc);
        place(npc, map1, 1, 1);

        Map<String, Object> before = board(world);
        assertThat(before.get("mapId")).as("对外 mapId 仍是来源地图 id").isEqualTo(map1);
        assertThat(before.get("mapName")).isEqualTo("镜像图1_" + suffix);
        // 章节清单只列 1..当前进度章：开团 = 第 1 章 → 只出现第 1 章（第 2 章在镜像里但不可切换）
        assertThat(listOf(before, "chapters")).as("章节清单 = 进度第 1 章").hasSize(1);
        assertThat(listOf(before, "cells")).as("3×3 镜像格").hasSize(9);
        Map<String, Object> covered = cellAt(before, 0, 0);
        assertThat(covered.get("cellType")).as("/board.cells[] 返回镜像生效地形（建筑覆盖后的值）")
                .isEqualTo(MapCellTypes.WOOD);
        assertThat(covered.get("moveCost")).as("生效地形 moveCost = 物化格值").isEqualTo(2);
        assertThat(buildingsOf(before)).as("本章一栋建筑镜像").hasSize(1);
        assertThat(buildingsOf(before).get(0).get("buildingName")).isEqualTo("镜像客栈_" + suffix);
        Map<String, Object> character = rowOfCharacter(before, cc);
        assertThat(character.get("mapChapterNo")).as("角色所在地图章节号读镜像章节").isEqualTo(1);

        // ---- 建战役之后改实际物：章节名 / 地图名 / 格子 / 建筑名 ----
        assertThat(put("/api/chapters/" + world.chapterIds().get(0),
                Map.of("chapterName", "改后的第一章"), world.token()).getStatusCode())
                .as("改实际章节名应当成功").isEqualTo(HttpStatus.OK);
        assertThat(put("/api/maps/" + map1, Map.of("mapName", "改后的地图名"), world.token())
                .getStatusCode()).as("改实际地图名应当成功").isEqualTo(HttpStatus.OK);
        assertThat(put("/api/maps/" + map1 + "/cells", Map.of("cells", List.of(Map.of(
                        "rowNo", 2, "colNo", 2, "cellType", "WATER", "passable", 0, "moveCost", 1))),
                world.token()).getStatusCode()).as("改实际地图格应当成功").isEqualTo(HttpStatus.OK);
        assertThat(put("/api/buildings/" + buildingId, Map.of("buildingName", "改后的楼名"), world.token())
                .getStatusCode()).as("改实际建筑名应当成功").isEqualTo(HttpStatus.OK);

        Map<String, Object> after = board(world);
        assertThat(after.get("mapName")).as("地图名镜像不随实际改名").isEqualTo("镜像图1_" + suffix);
        assertThat(listOf(after, "chapters").stream().map(row -> castMap(row).get("chapterName")).toList())
                .as("章节名镜像不随实际改名").containsExactly("第1章");
        assertThat(after.get("progressChapterName")).as("进度章节名读镜像").isEqualTo("第1章");
        assertThat(cellAt(after, 2, 2).get("cellType")).as("格子镜像不随实际改格").isEqualTo(MapCellTypes.GRASS);
        assertThat(cellAt(after, 2, 2).get("passable")).isEqualTo(1);
        assertThat(buildingsOf(after).get(0).get("buildingName"))
                .as("建筑名镜像不随实际改名").isEqualTo("镜像客栈_" + suffix);
    }

    // ==================== 2. 删除实际地图：桌面 / 位置 / 战役层 MOVE 全部照常 ====================

    @Test
    void deletingActualMapKeepsBoardPositionsAndCampaignMove() {
        MirrorWorld world = newMirrorWorld(1, 4, 4, "删除保护建筑");
        String map1 = world.mapIds().get(0);

        String npc = newNpc(world.token(), "删图后仍可走");
        readyForAction(npc);
        String cc = addCard(world, npc);
        place(npc, map1, 1, 1);
        startCampaign(world, cc);

        assertThat(post("/api/maps/" + map1 + "/delete", null, world.token()).getStatusCode())
                .as("删除实际地图应当成功").isEqualTo(HttpStatus.OK);
        // 实际物真的没了（证明读口不是靠「地图还在」混过去的）
        assertThat(count("select count(*) from public.t_map where map_id = ?", map1)).isZero();
        assertThat(count("select count(*) from public.t_map_cell where map_id = ?", map1)).isZero();
        assertThat(count("select count(*) from public.t_map_building where map_id = ?", map1)).isZero();

        Map<String, Object> board = board(world);
        assertThat(board.get("mapId")).as("镜像仍返回同一来源 mapId").isEqualTo(map1);
        assertThat(board.get("mapName")).isEqualTo("镜像图1_" + suffix);
        assertThat(listOf(board, "cells")).as("格子镜像仍在").hasSize(16);
        assertThat(buildingsOf(board)).as("建筑镜像仍在").hasSize(1);
        assertThat(buildingsOf(board).get(0).get("buildingName")).isEqualTo("删除保护建筑_" + suffix);
        assertThat(positionStatus(npc, map1)).as("被镜像地图上的位置行保持 ON_MAP").isEqualTo("ON_MAP");

        // 战役层 MOVE：动作上下文也读镜像 → 删图后仍能走
        Map<String, Object> moved = actOk(world, body(
                "actionType", "MOVE", "actorCampaignCharacterId", cc,
                "toRowNo", 1, "toColNo", 2));
        assertThat(intOf(moved, "staminaCost")).as("普通格 1 点体力").isEqualTo(1);
        assertThat(jdbc.queryForObject("select col_no from public.t_character_position"
                        + " where character_id = ? and map_id = ?", Integer.class, npc, map1))
                .as("位置行写到同一来源地图 id").isEqualTo(2);
    }

    // ==================== 3. 删除实际建筑：/board 建筑名仍读建筑快照 ====================

    @Test
    void deletingActualBuildingKeepsBoardBuildingName() {
        MirrorWorld world = newMirrorWorld(1, 3, 3, "会被删的楼");
        String map1 = world.mapIds().get(0);
        String buildingId = world.buildingId();

        // 先删实际地图：落位随图物理删除 → 再删建筑不会被 40907 挡住
        assertThat(post("/api/maps/" + map1 + "/delete", null, world.token()).getStatusCode())
                .as("删除实际地图应当成功").isEqualTo(HttpStatus.OK);
        assertThat(post("/api/buildings/" + buildingId + "/delete", null, world.token()).getStatusCode())
                .as("删除实际建筑应当成功").isEqualTo(HttpStatus.OK);

        Map<String, Object> board = board(world);
        assertThat(buildingsOf(board)).as("建筑镜像行仍在").hasSize(1);
        assertThat(buildingsOf(board).get(0).get("buildingName"))
                .as("实际建筑删除后仍读建筑快照").isEqualTo("会被删的楼_" + suffix);
    }

    // ==================== 4. 归档剧本：列表 / 详情 / 桌面照常 ====================

    @Test
    void archivedScenarioKeepsCampaignNamesAndBoard() {
        MirrorWorld world = newMirrorWorld(1, 3, 3);
        assertThat(post("/api/scenarios/" + world.scenarioId() + "/archive", null, world.token())
                .getStatusCode()).as("归档剧本应当成功").isEqualTo(HttpStatus.OK);

        Map<String, Object> mine = dataList(get("/api/campaigns/mine", world.token())).stream()
                .filter(row -> world.campaignId().equals(row.get("campaignId")))
                .findFirst().orElseThrow();
        assertThat(mine.get("scenarioName")).as("战役列表剧本名读镜像").isEqualTo("镜像剧本_" + suffix);

        Map<String, Object> detail = data(get("/api/campaigns/" + world.campaignId(), world.token()));
        assertThat(detail.get("scenarioName")).as("战役详情剧本名读镜像").isEqualTo("镜像剧本_" + suffix);
        assertThat(board(world).get("mapId")).as("归档后桌面照常").isEqualTo(world.mapIds().get(0));
    }

    // ==================== 5. 冻结后新增章节不进战役、不可推进 ====================

    @Test
    void laterActualChapterIsNotSwitchableOrAdvanceable() {
        MirrorWorld world = newMirrorWorld(2, 3, 3);
        startCampaign(world, null);   // 推进章节要求 ONGOING
        // 先按镜像章节推进到第 2 章（镜像里有第 2 章 → 允许）
        assertThat(put("/api/campaigns/" + world.campaignId() + "/current-chapter",
                body("chapterNo", 2), world.token()).getStatusCode()).as("推进到镜像第 2 章应当成功")
                .isEqualTo(HttpStatus.OK);

        // 建战役之后实际新增第 3 章并发布
        String chapter3 = data(post("/api/scenarios/" + world.scenarioId() + "/chapters",
                body("chapterNo", 3, "chapterName", "后来的第三章", "chapterContent", "正文"),
                world.token())).get("chapterId").toString();
        assertThat(post("/api/chapters/" + chapter3 + "/publish", null, world.token()).getStatusCode())
                .as("新增章节发布应当成功").isEqualTo(HttpStatus.OK);

        Map<String, Object> board = board(world);
        List<Integer> chapterNos = listOf(board, "chapters").stream()
                .map(row -> intOf(castMap(row), "chapterNo")).toList();
        assertThat(chapterNos).as("冻结的章节清单只有 2 章，不含后来新增的第 3 章")
                .containsExactly(1, 2);

        ResponseEntity<Map> advance = put("/api/campaigns/" + world.campaignId() + "/current-chapter",
                body("chapterNo", 3), world.token());
        assertThat(advance.getStatusCode()).as("推进到实际新增章应当被拒").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(advance.getBody().get("code")).as("按镜像校验 → 既有 40000 语义")
                .isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    // ==================== 6. 世界观只读端点（契约 §149.5） ====================

    @Test
    void campaignWorldviewReadsPublishedSnapshotAndRespectsVisibility() {
        String shop = createShopAndLogin("it_b159_wv_" + suffix);
        String worldviewId = data(post("/api/worldviews", body(
                "worldviewTitle", "发布时标题", "worldviewContent", "发布时正文"), shop))
                .get("worldviewId").toString();
        MirrorWorld world = newMirrorWorld(shop, "世界观剧本", 1, 3, 3, worldviewId);

        Map<String, Object> view = data(get("/api/campaigns/" + world.campaignId() + "/worldview", shop));
        assertThat(view.get("worldviewId")).isEqualTo(worldviewId);
        assertThat(view.get("title")).as("标题 = 发布快照").isEqualTo("发布时标题");
        assertThat(view.get("content")).as("正文 = 发布快照").isEqualTo("发布时正文");
        assertThat(view.get("snapshotAt")).as("snapshotAt = 快照 created_at").isNotNull();

        // 改实际世界观 + 停用：战役仍读发布快照
        assertThat(put("/api/worldviews/" + worldviewId, body(
                "worldviewTitle", "改后标题", "worldviewContent", "改后正文"), shop)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(post("/api/worldviews/" + worldviewId + "/disable", null, shop).getStatusCode())
                .as("停用实际世界观应当成功").isEqualTo(HttpStatus.OK);
        Map<String, Object> after = data(get("/api/campaigns/" + world.campaignId() + "/worldview", shop));
        assertThat(after.get("title")).as("实际改名 / 停用不进战役").isEqualTo("发布时标题");
        assertThat(after.get("content")).isEqualTo("发布时正文");

        // 别人读 → 40411
        String stranger = createShopAndLogin("it_b159_wv_other_" + suffix);
        ResponseEntity<Map> hidden = get("/api/campaigns/" + world.campaignId() + "/worldview", stranger);
        assertThat(hidden.getStatusCode()).as("不可见战役 → 404").isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(hidden.getBody().get("code")).as("40411").isEqualTo(ErrorCode.CAMPAIGN_NOT_FOUND.code());
    }

    @Test
    void campaignWithoutWorldviewReturnsNullData() {
        String shop = createShopAndLogin("it_b159_wv_none_" + suffix);
        MirrorWorld world = newMirrorWorld(shop, "无世界观剧本", 1, 3, 3, null);
        ResponseEntity<Map> resp = get("/api/campaigns/" + world.campaignId() + "/worldview", shop);
        assertThat(resp.getStatusCode()).as("没有世界观不是 404（空态是正常结果）").isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().get("data")).as("data = null").isNull();
    }

    // ==================== 夹具 ====================

    /** 一套多章夹具：剧本 / 章节 / 地图（可选建筑落位）都**先于战役**建好（冻结口径）。 */
    private record MirrorWorld(String token, String scenarioId, List<String> chapterIds,
                               List<String> mapIds, String campaignId, String buildingId) {
    }

    private MirrorWorld newMirrorWorld(int chapters, int rows, int cols) {
        return newMirrorWorld(chapters, rows, cols, null);
    }

    private MirrorWorld newMirrorWorld(int chapters, int rows, int cols, String buildingName) {
        return newMirrorWorld(createShopAndLogin("it_b159_iso_" + suffix), "镜像剧本", chapters,
                rows, cols, null, buildingName);
    }

    /** 建一套夹具；{@code buildingName} 非空时在第 1 章图上先落一栋 2×1 建筑（冻结进战役）。 */
    private MirrorWorld newMirrorWorld(String token, String scenarioName, int chapters,
                                       int rows, int cols, String worldviewId) {
        return newMirrorWorld(token, scenarioName, chapters, rows, cols, worldviewId, null);
    }

    private MirrorWorld newMirrorWorld(String token, String scenarioName, int chapters,
                                       int rows, int cols, String worldviewId, String buildingName) {
        Map<String, Object> scenarioBody = body("scenarioName", scenarioName + "_" + suffix,
                "scenarioSummary", "批次159读口隔离用例", "worldviewId", worldviewId);
        String scenarioId = data(post("/api/scenarios", scenarioBody, token)).get("scenarioId").toString();
        List<String> chapterIds = new ArrayList<>();
        List<String> mapIds = new ArrayList<>();
        for (int no = 1; no <= chapters; no++) {
            String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                    "chapterNo", no, "chapterName", "第" + no + "章", "chapterContent", "正文"), token))
                    .get("chapterId").toString();
            chapterIds.add(chapterId);
            assertThat(post("/api/chapters/" + chapterId + "/publish", null, token).getStatusCode())
                    .as("发布章节应当成功").isEqualTo(HttpStatus.OK);
        }
        assertThat(post("/api/scenarios/" + scenarioId + "/publish", null, token).getStatusCode())
                .as("发布剧本应当成功").isEqualTo(HttpStatus.OK);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "批次159书架_" + suffix), token)).get("bookshelfId").toString();
        assertThat(post("/api/bookshelves/" + bookshelfId + "/scenarios",
                body("scenarioId", scenarioId), token).getStatusCode()).as("上架应当成功")
                .isEqualTo(HttpStatus.OK);
        // 地图先于战役（建战役一次性冻结全部已发布章节的地图镜像）
        for (int no = 0; no < chapters; no++) {
            String mapId = data(post("/api/maps", body(
                    "chapterId", chapterIds.get(no), "mapName", "镜像图" + (no + 1) + "_" + suffix,
                    "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token))
                    .get("mapId").toString();
            mapIds.add(mapId);
        }
        // 建筑也必须在战役之前落位：建战役时把「生效落位 → 建筑定义」一起冻结进建筑快照
        String buildingId = null;
        if (buildingName != null) {
            buildingId = newBuilding(token, buildingName);
            placeBuilding(token, mapIds.get(0), buildingId, 0, 0);
        }
        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "镜像隔离团_" + suffix, "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        return new MirrorWorld(token, scenarioId, chapterIds, mapIds, campaignId, buildingId);
    }

    /** 开始一场把战役推到 ONGOING（`PUT current-chapter` 的前置）；传角色卡时顺带结算行动顺序。 */
    private void startCampaign(MirrorWorld world, String campaignCharacterId) {
        String status = jdbc.queryForObject("select status from public.t_campaign where campaign_id = ?",
                String.class, world.campaignId());
        if (!"ONGOING".equals(status)) {
            String sessionId = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                    Map.of(), world.token())).get("sessionId").toString();
            assertThat(post("/api/sessions/" + sessionId + "/start", null, world.token()).getStatusCode())
                    .as("开始场次应当成功").isEqualTo(HttpStatus.OK);
        }
        if (campaignCharacterId != null) {
            assertThat(post("/api/campaigns/" + world.campaignId() + "/initiative", null,
                    world.token()).getStatusCode()).as("结算行动顺序应当成功").isEqualTo(HttpStatus.OK);
        }
    }

    private String newBuilding(String token, String name) {
        ResponseEntity<Map> resp = post("/api/buildings", body(
                "buildingName", name + "_" + suffix, "buildingDesc", "批次159读口隔离",
                "destructible", 1,
                "cells", List.of(
                        Map.of("rowNo", 0, "colNo", 0, "cellType", MapCellTypes.WOOD,
                                "passable", 1, "moveCost", 2, "isEntrance", 1),
                        Map.of("rowNo", 0, "colNo", 1, "cellType", MapCellTypes.WOOD,
                                "passable", 1, "moveCost", 2))), token);
        assertThat(resp.getStatusCode()).as("建建筑应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buildingId").toString();
    }

    private void placeBuilding(String token, String mapId, String buildingId, int rowNo, int colNo) {
        assertThat(post("/api/maps/" + mapId + "/buildings", body(
                "buildingId", buildingId, "originRow", rowNo, "originCol", colNo), token).getStatusCode())
                .as("建筑落位应当成功").isEqualTo(HttpStatus.OK);
    }

    // ==================== 与基类同形的 MirrorWorld 版本动作口 ====================

    /** 本夹具的桌面聚合（基类同名方法收 `World`，这里按 `MirrorWorld` 重载）。 */
    private Map<String, Object> board(MirrorWorld world) {
        return data(get("/api/campaigns/" + world.campaignId() + "/board", world.token()));
    }

    /** 拉卡进战役（NPC 会镜像）；返回战役角色卡 id。 */
    private String addCard(MirrorWorld world, String characterId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/characters",
                Map.of("characterId", characterId), world.token());
        assertThat(resp.getStatusCode()).as("拉卡进战役应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignCharacterId").toString();
    }

    /** 战役层动作成功并返回 data。 */
    private Map<String, Object> actOk(MirrorWorld world, Map<String, Object> actionBody) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/actions",
                actionBody, world.token());
        assertThat(resp.getStatusCode()).as("动作应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    // ==================== 读响应 / jdbc 辅助 ====================

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOf(Map<String, Object> board, String field) {
        Object value = board.get(field);
        assertThat(value).as("board." + field + " 应当是数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) value;
    }

    private List<Map<String, Object>> buildingsOf(Map<String, Object> board) {
        return listOf(board, "buildings");
    }

    private Map<String, Object> cellAt(Map<String, Object> board, int rowNo, int colNo) {
        return listOf(board, "cells").stream()
                .filter(cell -> Integer.valueOf(rowNo).equals(cell.get("rowNo"))
                        && Integer.valueOf(colNo).equals(cell.get("colNo")))
                .findFirst().orElseThrow(() -> new AssertionError("棋盘没有格 (" + rowNo + "," + colNo + ")"));
    }

    private Map<String, Object> rowOfCharacter(Map<String, Object> board, String campaignCharacterId) {
        return listOf(board, "characters").stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow(() -> new AssertionError("桌面没有角色 " + campaignCharacterId));
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private String positionStatus(String characterId, String mapId) {
        List<String> statuses = jdbc.queryForList("select status from public.t_character_position"
                + " where character_id = ? and map_id = ?", String.class, characterId, mapId);
        return statuses.isEmpty() ? null : statuses.get(0);
    }
}

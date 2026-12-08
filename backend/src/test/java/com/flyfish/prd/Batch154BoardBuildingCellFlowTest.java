package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （批次 154 / 契约 §145.2 / §145.3）：**物化格是这一格的物理地形**，桌面必须把它交出去。
 *
 * <p>用户 2026-12-07 报告：「(0,3) 到 (4,2) 没有可通行路径，(4,2) 明明是建筑入口。」
 * 根因：`/board.cells[]` 按契约原样给地图格（该格是水域、passable = 0），而物化格的 passable = 1；
 * 前端寻路没有叠物化格 → 判成不可走。本类锁两件事：
 * ① `/board.buildings[].cells[]` 必须带 `passable` / `moveCost`（前端叠地形用）；
 * ② 后端移动本身按物化格判定——盖在不可通行格上的建筑入口**可以进**，普通不可通行格仍 `40009`。
 */
class Batch154BoardBuildingCellFlowTest extends AbstractCampaignActionTest {

    @Test
    void boardExposesMaterializedTerrainAndMoveEntersEntranceOverWater() {
        World shell = newShell(4, 4);
        // ① 地图格 (1,1)、(2,2) 改成水域（不可通行）：仓库里已有默认格，这里只覆盖这两格。
        ResponseEntity<Map> cellsUpdated = put("/api/maps/" + shell.mapId() + "/cells", body(
                "cells", List.of(
                        Map.of("rowNo", 1, "colNo", 1, "cellType", "WATER", "passable", 0, "moveCost", 1),
                        Map.of("rowNo", 2, "colNo", 2, "cellType", "WATER", "passable", 0, "moveCost", 1))),
                shell.token());
        assertThat(cellsUpdated.getStatusCode()).as("改地图格应当成功：%s", cellsUpdated.getBody())
                .isEqualTo(HttpStatus.OK);

        // ② 1×1 建筑（唯一格 = 入口），落在 (1,1)——盖在水域上（批次 23 的落位链路允许）
        String buildingId = data(post("/api/buildings", body(
                "buildingName", "批次154工棚，" + suffix,
                "buildingDesc", "批次 154 冒烟/单测夹具",
                "destructible", 1,
                // 1×1 建筑会被拒（入口在建筑内没有可通行的相邻格，40006），所以用 2×1：
                // 出入口 (0,0) 与内格 (0,1)；落位原点 (1,1) → 入口 = (1,1)，内格 = (1,2)。
                "cells", List.of(
                        Map.of("rowNo", 0, "colNo", 0, "cellType", "WOOD",
                                "passable", 1, "moveCost", 1, "isEntrance", 1),
                        Map.of("rowNo", 0, "colNo", 1, "cellType", "WOOD",
                                "passable", 1, "moveCost", 1))),
                shell.token())).get("buildingId").toString();
        ResponseEntity<Map> placed = post("/api/maps/" + shell.mapId() + "/buildings", body(
                "buildingId", buildingId, "originRow", 1, "originCol", 1), shell.token());
        assertThat(placed.getStatusCode()).as("建筑落位应当成功：%s", placed.getBody())
                .isEqualTo(HttpStatus.OK);

        World world = openCampaign(shell);
        String actor = newNpc(world.token(), "过桥人");
        readyForAction(actor);
        String cc = addCard(world, actor);
        place(actor, world.mapId(), 0, 0);
        startCampaign(world);
        settleInitiative(world);

        // ③ /board：物化格带 passable / moveCost；**cells[] 是镜像的生效地形**（批次 159 / §149.3）
        Map<String, Object> board = data(get("/api/campaigns/" + world.campaignId() + "/board",
                world.token()));
        List<Map<String, Object>> buildings = (List<Map<String, Object>>) board.get("buildings");
        assertThat(buildings).as("本章应有一栋生效落位").hasSize(1);
        Map<String, Object> builtCell = ((List<Map<String, Object>>) buildings.get(0).get("cells"))
                .stream().filter(cell -> Integer.valueOf(1).equals(cell.get("isEntrance")))
                .findFirst().orElseThrow();
        assertThat(builtCell.get("rowNo")).as("入口落在 (1,1)").isEqualTo(1);
        assertThat(builtCell.get("passable")).as("物化格可通行").isEqualTo(1);
        assertThat(builtCell.get("moveCost")).as("契约 §145.2：物化格要带 moveCost，前端按它累加体力")
                .isEqualTo(1);
        Map<String, Object> mapCell = ((List<Map<String, Object>>) board.get("cells")).stream()
                .filter(cell -> Integer.valueOf(1).equals(cell.get("rowNo"))
                        && Integer.valueOf(1).equals(cell.get("colNo")))
                .findFirst().orElseThrow();
        // 批次 159 / 契约 §149.3：/board.cells[] 收口为**镜像的生效地形**（落位物化格已覆盖），
        // 所以 (1,1) 从底色格 WATER 变成物化格 WOOD / 可通行——前端「buildings 覆盖地形」的叠加不变。
        assertThat(mapCell.get("cellType")).as("生效地形 = 物化格地形").isEqualTo("WOOD");
        assertThat(mapCell.get("passable")).as("生效地形 = 物化格通行性").isEqualTo(1);
        assertThat(mapCell.get("moveCost")).as("生效地形 = 物化格体力消耗").isEqualTo(1);

        // ④ 进建筑入口：后端按物化格判 → 成功
        actOk(world, body("actionType", "MOVE", "actorCampaignCharacterId", cc,
                "toRowNo", 1, "toColNo", 1,
                "pathCells", List.of(Map.of("rowNo", 1, "colNo", 1))));
        assertThat(jdbc.queryForObject("select row_no from public.t_character_position"
                + " where character_id = ? and status = 'ON_MAP'", Integer.class, actor))
                .as("移动后应站在入口格").isEqualTo(1);

        // ⑤ 负控：没有建筑的水域格仍不可通行（40009），证明不是「水域被放开了」
        ResponseEntity<Map> rejected = post("/api/campaigns/" + world.campaignId() + "/actions",
                body("actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 2, "toColNo", 2,
                        "pathCells", List.of(Map.of("rowNo", 2, "colNo", 2))),
                world.token());
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(rejected.getBody().get("code")).isEqualTo(ErrorCode.TARGET_CELL_NOT_PASSABLE.code());
    }
}

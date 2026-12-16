package com.flyfish.prd;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （批次 159 追加 / 契约 §149.2）**建筑落位格的格子加成在战役内照样生效**。
 *
 * <p>背景：批次 159 的镜像是「建战役一次性冻结实际物」。格子快照最初只存来源底色格的
 * {@code map_cell_id} 与来源落位的 {@code map_building_id}，没有存**落位格自己的 id**，
 * 于是 {@code BattleService#cellBonus} 只能按 {@code owner_type = MAP_CELL} 读底色格属性——
 * 建筑格自己的属性加成在战役内读不到。
 *
 * <p>本批补上 {@code T_CAMPAIGN_MAP_CELL_SNAPSHOT.source_map_building_cell_id}（字段 1084 → 1085），
 * 战役内一律按它读 {@code T_ATTR_VALUE} 的 {@code owner_type = MAP_BUILDING_CELL} 行。
 *
 * <p>覆盖四件事：
 * <ol>
 *   <li>快照列：建筑格那一行有来源落位格 id，普通格为空；</li>
 *   <li>伤害值取**建筑格**属性（命中公式 2026-12-15 改版后不再读格子加成）；</li>
 *   <li>站在普通格上仍读底色格属性（避免「一律改读落位格」的反向错误）；</li>
 *   <li>把实际落位格行删掉之后，战役内加成不变（值来自镜像列，不回查实际 {@code T_MAP_BUILDING_CELL}）。</li>
 * </ol>
 */
class Batch159CampaignCellBonusMirrorFlowTest extends AbstractCampaignActionTest {

    @Test
    @DisplayName("建筑格加成：快照存来源落位格 id，战役内按 MAP_BUILDING_CELL 读属性（契约 §149.2）")
    void buildingCellBonusComesFromMirroredPlacementCell() {
        World shell = newShell(3, 3);
        // 形状取仓库既有冒烟同款 2×2（左上角 = 出入口）：满足「出入口自身可通行 /
        // 建筑内有可通行相邻格 / 四邻有一个在形状外」三条模板校验。
        String buildingId = newBuilding(shell.token(), "加成石屋",
                List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0),
                        shapeCell(1, 0, 0), shapeCell(1, 1, 0)));
        String mapBuildingId = placeBuilding(shell.token(), shell.mapId(), buildingId, 0, 0);
        // 行动者站**楼内非出入口格** (1,1)：距离公式只允许相邻格（空手 / 近战 = 1，曼哈顿），
        // 目标放 (1,2)（楼外、与 (1,1) 距离 1）——这样既能读到建筑格加成、又能开打。
        String buildingCellId = cellOfPlacement(mapBuildingId, 1, 1);
        // 建筑格自己的属性：命中 +5、伤害 +7
        attrValue("MAP_BUILDING_CELL", buildingCellId, "HIT", 5);
        attrValue("MAP_BUILDING_CELL", buildingCellId, "DAMAGE", 7);
        // 底色格给更大的值：若实现回退到底色格，下面的期望值会明显不同
        String baseCellId = cellIdAt(shell.token(), shell.mapId(), 1, 1);
        attrValue("MAP_CELL", baseCellId, "HIT", 100);
        attrValue("MAP_CELL", baseCellId, "DAMAGE", 50);

        World world = openCampaign(shell);
        startCampaign(world);

        // ---- ① 快照列：建筑格有来源落位格 id，普通格为空 ----
        assertThat(mirroredBuildingCellId(world.campaignId(), 1, 1))
                .as("建筑格的格子快照应存来源落位格 id").isEqualTo(buildingCellId);
        assertThat(mirroredBuildingCellId(world.campaignId(), 1, 2))
                .as("普通格的格子快照不该有来源落位格 id").isNull();

        String attackerCard = newNpc(world.token(), "踩石者");
        String targetCard = newNpc(world.token(), "靶子");
        readyForAction(attackerCard);
        readyForAction(targetCard);
        setChar(attackerCard, "strength", 0);
        setChar(attackerCard, "agility", 0);
        setChar(attackerCard, "charm", 0);
        setChar(targetCard, "strength", 0);
        setChar(targetCard, "agility", 0);
        setChar(targetCard, "charm", 0);
        String attackerCc = campaignCharacter(world, attackerCard);
        String targetCc = campaignCharacter(world, targetCard);
        // 交互范围规则：**楼内角色只能与同一栋楼内的对象交互**——所以第一次攻击让双方都站在
        // 这栋 2×2 楼里（(1,1) 与 (1,0)，曼哈顿距离 1），两边都读各自的 MAP_BUILDING_CELL 属性。
        // 楼内两格的底色格属性由后面的「楼外对照组」证明不会被误读。
        String targetBuildingCellId = cellOfPlacement(mapBuildingId, 1, 0);
        attrValue("MAP_BUILDING_CELL", targetBuildingCellId, "DODGE", 2);
        place(attackerCard, world.mapId(), 1, 1);
        place(targetCard, world.mapId(), 1, 0);
        jdbc.update("update public.t_character_position set map_building_id = ?"
                + " where character_id = ? and map_id = ?", mapBuildingId, attackerCard, world.mapId());
        jdbc.update("update public.t_character_position set map_building_id = ?"
                + " where character_id = ? and map_id = ?", mapBuildingId, targetCard, world.mapId());
        setCampaignSeed(world, 20261208);
        String weaponId = newWeapon("钝器", 0, 1);
        String characterItemId = giveItem(attackerCard, weaponId, 1, "RIGHT_HAND");

        // 命中值 = max(0, 守方三项 0 − 攻方三项 0) = 0（格子 HIT / DODGE 不再参与）
        Map<String, Object> onBuilding = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", attackerCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId));
        assertThat(intOf(onBuilding, "hitValue"))
                .as("新公式只读攻守三项，格子 HIT / DODGE 不参与：实际 %s", onBuilding.get("hitValue"))
                .isZero();
        assertThat(intOf(onBuilding, "isHit")).as("命中值 0 → 必中").isEqualTo(1);
        assertThat(intOf(onBuilding, "damageValue"))
                .as("伤害应取建筑格 DAMAGE 7（其余项全 0），不是底色格 50：实际 %s",
                        onBuilding.get("damageValue"))
                .isEqualTo(7);

        // ---- ② 反向对照：楼外普通格仍读底色格属性（不会被误改成一律读落位格）----
        // 两人都搬出楼（(2,1) / (2,2) 曼哈顿距离 1），给出比建筑格更小的底色格属性：
        // 底色格 HIT / DODGE 不再影响命中值；伤害仍按底色格 DAMAGE 读。
        attrValue("MAP_CELL", cellIdAt(shell.token(), shell.mapId(), 2, 1), "HIT", 4);
        attrValue("MAP_CELL", cellIdAt(shell.token(), shell.mapId(), 2, 2), "DODGE", 1);
        movePosition(attackerCard, world.mapId(), 2, 1);
        movePosition(targetCard, world.mapId(), 2, 2);
        jdbc.update("update public.t_character_position set map_building_id = null"
                + " where character_id in (?, ?) and map_id = ?", attackerCard, targetCard, world.mapId());
        setCampaignRound(world, 2);
        Map<String, Object> onPlainCells = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", attackerCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId));
        assertThat(intOf(onPlainCells, "hitValue"))
                .as("新公式下命中值与格子无关，仍为 0：实际 %s", onPlainCells.get("hitValue"))
                .isZero();
        assertThat(intOf(onPlainCells, "damageValue"))
                .as("普通格没有底色格 DAMAGE 行 → 伤害只剩 0（若误读建筑格 +7 会变成 7）：实际 %s",
                        onPlainCells.get("damageValue"))
                .isZero();

        // ---- ③ 删掉实际落位格行之后，楼内那次攻击的结果不变（值来自镜像列）----
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("delete from public.t_map_building_cell where map_building_id = ?", mapBuildingId);
        jdbc.update("delete from public.t_map_building where map_building_id = ?", mapBuildingId);
        jdbc.update("update public.t_character_position set map_building_id = ?"
                + " where character_id in (?, ?) and map_id = ?", mapBuildingId, attackerCard, targetCard,
                world.mapId());
        movePosition(attackerCard, world.mapId(), 1, 1);
        movePosition(targetCard, world.mapId(), 1, 0);
        setCampaignRound(world, 3);
        Map<String, Object> afterActualDeletion = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", attackerCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId));
        assertThat(intOf(afterActualDeletion, "hitValue"))
                .as("实际落位格删除后命中值不变（仍 0）：实际 %s", afterActualDeletion.get("hitValue"))
                .isZero();
        assertThat(intOf(afterActualDeletion, "damageValue"))
                .as("实际落位格删除后伤害不变（仍 7）：实际 %s", afterActualDeletion.get("damageValue"))
                .isEqualTo(7);
    }

    // ==================== 夹具 ====================

    /** 建筑形状里的一格：局部坐标 + 通行 / 消耗 + 是否入口。 */
    private Map<String, Object> shapeCell(int rowNo, int colNo, int isEntrance) {
        Map<String, Object> row = new HashMap<>();
        row.put("rowNo", rowNo);
        row.put("colNo", colNo);
        row.put("cellType", "GRASS");
        row.put("passable", 1);
        row.put("moveCost", 1);
        row.put("isEntrance", isEntrance);
        return row;
    }

    private String newBuilding(String token, String label, List<Map<String, Object>> cells) {
        ResponseEntity<Map> resp = post("/api/buildings", body(
                "buildingName", label + "_" + suffix,
                "buildingDesc", "格子加成镜像用例",
                "destructible", 1,
                "cells", new ArrayList<>(cells)), token);
        assertThat(resp.getStatusCode()).as("建建筑应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buildingId").toString();
    }

    /** 落位（返回 mapBuildingId）。 */
    private String placeBuilding(String token, String mapId, String buildingId, int originRow, int originCol) {
        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings", body(
                "buildingId", buildingId, "originRow", originRow, "originCol", originCol), token);
        assertThat(resp.getStatusCode()).as("建筑落位应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapBuildingId").toString();
    }

    /** 落位物化格的 id（局部坐标 = 绝对坐标，左上角 0,0）。 */
    private String cellOfPlacement(String mapBuildingId, int rowNo, int colNo) {
        return jdbc.queryForObject("select map_building_cell_id from public.t_map_building_cell"
                + " where map_building_id = ? and row_no = ? and col_no = ?",
                String.class, mapBuildingId, rowNo, colNo);
    }

    /** 一张地图上某格的地图格 id。 */
    private String cellIdAt(String token, String mapId, int rowNo, int colNo) {
        return dataList(get("/api/maps/" + mapId + "/cells", token)).stream()
                .filter(cell -> Integer.valueOf(rowNo).equals(cell.get("rowNo"))
                        && Integer.valueOf(colNo).equals(cell.get("colNo")))
                .findFirst().orElseThrow(() -> new AssertionError(
                        "地图 " + mapId + " 上找不到格子 (" + rowNo + "," + colNo + ")"))
                .get("mapCellId").toString();
    }

    /** 战役镜像格里某格的来源落位格 id（普通格为空）。 */
    private String mirroredBuildingCellId(String campaignId, int rowNo, int colNo) {
        List<String> ids = jdbc.queryForList(
                "select c.source_map_building_cell_id from public.t_campaign_map_cell_snapshot c"
                        + " join public.t_campaign_map_snapshot m on m.map_snapshot_id = c.map_snapshot_id"
                        + " where m.campaign_id = ? and c.row_no = ? and c.col_no = ?",
                String.class, campaignId, rowNo, colNo);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** 直插一条属性值（`T_ATTR_VALUE` 本期没有写接口，测试夹具直插是仓库既有做法）。 */
    private void attrValue(String ownerType, String ownerId, String attrCode, int value) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_attr_value"
                        + " (attr_value_id, owner_type, owner_id, attr_code, num_value, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, 'ENABLED', ?, ?)",
                newId("av"), ownerType, ownerId, attrCode, value, now, now);
    }
}

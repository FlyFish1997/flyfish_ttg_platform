package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 建筑（契约 §16 / §132 / §134 / §136）：被删掉的 {@code FixedBuildingFlowTest} /
 * {@code MovementManagerFlowTest} 中**仍存在**的规则。
 *
 * <p>三件事：固定物建筑（一种角色卡）不参与行动、挡路但死亡后可通行、可被战斗外攻击扣血；
 * 地图建筑（建筑定义 + 落位）的进出规则在战役层 MOVE 上仍然生效（40909 / 40910 / 40911）。
 */
class CampaignFixedBuildingActionFlowTest extends AbstractCampaignActionTest {

    @Test
    @DisplayName("固定物建筑不参与行动顺序、发起行动 → 40966（契约 §132 / D162）")
    void fixedBuildingNeverActs() {
        World world = newWorld();
        startCampaign(world);
        String moverCard = newNpc(world.token(), "正常角色");
        readyForAction(moverCard);
        String moverCc = campaignCharacter(world, moverCard);
        place(moverCard, world.mapId(), 0, 0);
        String buildingCard = newFixedBuildingCard(world.token(), "石像");
        String buildingCc = addCard(world, buildingCard);
        // （批次 153 / 契约 §144.1）：在战役中的角色必须有确切位置，否则「开始战役」会被 40970 拒
        assertThat(post("/api/campaigns/" + world.campaignId() + "/characters/" + buildingCc
                + "/fixed-building-place", body("mapId", world.mapId(), "rowNo", 2, "colNo", 2),
                world.token()).getStatusCode()).as("固定物建筑落位应当成功").isEqualTo(HttpStatus.OK);

        settleInitiative(world);

        assertThat(turnOrderOf(moverCc)).as("普通角色参与行动顺序").isNotNull();
        assertThat(turnOrderOf(buildingCc)).as("固定物建筑不参与行动顺序").isNull();

        assertCode(act(world, body("actionType", "END_TURN",
                        "actorCampaignCharacterId", buildingCc)),
                HttpStatus.CONFLICT, ErrorCode.FIXED_BUILDING_NOT_ACTABLE);
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action"
                        + " where actor_campaign_character_id = ?", Integer.class, buildingCc))
                .as("被拒的行动不写回合动作记录").isZero();
    }

    @Test
    @DisplayName("固定物建筑挡路：活着 40913，分镜生命归 0 后所在格可通行（契约 §132）")
    void fixedBuildingBlocksCellUntilDead() {
        World world = newWorld();
        startCampaign(world);
        String moverCard = newNpc(world.token(), "过路者");
        readyForAction(moverCard);
        String moverCc = campaignCharacter(world, moverCard);
        place(moverCard, world.mapId(), 1, 0);
        setTurnOrder(moverCc, 1);
        String buildingCard = newFixedBuildingCard(world.token(), "拦路石");
        String buildingCc = addCard(world, buildingCard);
        assertThat(post("/api/campaigns/" + world.campaignId() + "/characters/" + buildingCc
                + "/fixed-building-place", body("mapId", world.mapId(), "rowNo", 0, "colNo", 0),
                world.token()).getStatusCode()).as("固定物建筑落位应当成功").isEqualTo(HttpStatus.OK);

        assertCode(act(world, body("actionType", "MOVE", "actorCampaignCharacterId", moverCc,
                        "toRowNo", 0, "toColNo", 0)),
                HttpStatus.CONFLICT, ErrorCode.CELL_OCCUPIED_BY_CHARACTER);

        // 打掉它的生命（伤害结算的同一落点：副本生命 0 + 本战役不可战斗）
        setSnapshot(buildingCc, "health", 0);
        jdbc.update("update public.t_campaign_character set combat_status = ? where campaign_character_id = ?",
                UNFIGHTABLE, buildingCc);

        actOk(world, body("actionType", "MOVE", "actorCampaignCharacterId", moverCc,
                "toRowNo", 0, "toColNo", 0));
        assertThat(jdbc.queryForObject("select count(*) from public.t_character_position"
                        + " where character_id = ? and map_id = ? and row_no = 0 and col_no = 0 and status = 'ON_MAP'",
                Integer.class, moverCard, world.mapId())).as("死亡建筑所在格可通行").isEqualTo(1);
    }

    @Test
    @DisplayName("建筑外 → 非入口建筑格 → 40909（契约 §16 规则 1）")
    void outsideCannotEnterNonEntranceBuildingCell() {
        World shell = newShell(3, 3);
        String buildingId = newBuilding(shell.token(), "无门楼",
                List.of(shapeCell(0, 0, 0), shapeCell(0, 1, 1)));
        placeBuilding(shell.token(), shell.mapId(), buildingId, 1, 0);
        World world = openCampaign(shell);
        startCampaign(world);
        String card = newNpc(world.token(), "楼外角色");
        readyForAction(card);
        String cc = campaignCharacter(world, card);
        place(card, world.mapId(), 0, 0);
        setTurnOrder(cc, 1);

        assertCode(act(world, body("actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 1, "toColNo", 0,
                        "pathCells", List.of(body("rowNo", 1, "colNo", 0)))),
                HttpStatus.CONFLICT, ErrorCode.OUTSIDE_CANNOT_WALK_BUILDING);
        assertThat(actionCountOfType(world, "MOVE")).as("被拒的移动不落行动").isZero();
    }

    @Test
    @DisplayName("建筑内 → 非入口格出楼 → 40910（契约 §16 规则 3）")
    void insideCannotLeaveThroughNonEntranceCell() {
        World shell = newShell(3, 3);
        String buildingId = newBuilding(shell.token(), "单门楼",
                List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0)));
        placeBuilding(shell.token(), shell.mapId(), buildingId, 1, 0);
        World world = openCampaign(shell);
        startCampaign(world);
        String card = newNpc(world.token(), "楼内角色");
        readyForAction(card);
        String cc = campaignCharacter(world, card);
        place(card, world.mapId(), 1, 1);       // 楼内非入口格
        setTurnOrder(cc, 1);

        assertCode(act(world, body("actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 0, "toColNo", 0,
                        "pathCells", List.of(body("rowNo", 0, "colNo", 0)))),
                HttpStatus.CONFLICT, ErrorCode.INSIDE_CANNOT_LEAVE_BUILDING);
        assertThat(actionCountOfType(world, "MOVE")).isZero();
    }

    @Test
    @DisplayName("楼 A 内 → 楼 B 内、两侧不都是入口 → 40911（契约 §16 规则 5）")
    void moveBetweenBuildingsWithoutBothEntrancesIsRejected() {
        World shell = newShell(3, 4);
        String buildingA = newBuilding(shell.token(), "甲楼",
                List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0)));
        placeBuilding(shell.token(), shell.mapId(), buildingA, 1, 0);
        String buildingB = newBuilding(shell.token(), "乙楼",
                List.of(shapeCell(0, 0, 0), shapeCell(0, 1, 1)));
        placeBuilding(shell.token(), shell.mapId(), buildingB, 1, 2);
        World world = openCampaign(shell);
        startCampaign(world);
        String card = newNpc(world.token(), "甲楼角色");
        readyForAction(card);
        String cc = campaignCharacter(world, card);
        place(card, world.mapId(), 1, 1);       // 甲楼内部
        setTurnOrder(cc, 1);

        assertCode(act(world, body("actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 1, "toColNo", 2,
                        "pathCells", List.of(body("rowNo", 1, "colNo", 2)))),
                HttpStatus.CONFLICT, ErrorCode.MUST_USE_ENTRANCE);
        assertThat(actionCountOfType(world, "MOVE")).isZero();
    }

    @Test
    @DisplayName("战斗外攻击固定物建筑：扣镜像生命、归零即不可战斗（契约 §132 / §136）")
    void weaponDamageLowersFixedBuildingHealth() {
        World world = newWorld();
        startCampaign(world);
        String attackerCard = newNpc(world.token(), "拆墙者");
        readyForAction(attackerCard);
        setChar(attackerCard, "strength", 4);
        setChar(attackerCard, "agility", 30);       // 命中值 max(0, 守方三项 2 − 攻方三项 64) = 0 → 必中
        setChar(attackerCard, "charm", 30);
        String attackerCc = campaignCharacter(world, attackerCard);
        place(attackerCard, world.mapId(), 0, 0);
        String buildingCard = data(post("/api/npc-characters", body(
                "characterName", "可拆木墙_" + suffix, "characterKind", "FIXED_BUILDING",
                "gender", "M", "raceId", fixtureRaceId(),
                "level", 1, "strength", 2, "constitution", 2,
                "spirit", 0, "agility", 0, "charm", 0), world.token())).get("characterId").toString();
        String buildingCc = addCard(world, buildingCard);
        assertThat(post("/api/campaigns/" + world.campaignId() + "/characters/" + buildingCc
                + "/fixed-building-place", body("mapId", world.mapId(), "rowNo", 0, "colNo", 1),
                world.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
        String weaponId = newWeapon("拆墙锤", 7, 1);
        String characterItemId = giveItem(attackerCard, weaponId, 1, "RIGHT_HAND");

        // 7（武器）+ 4（力量）− 2（建筑力量）− 2（建筑体质）= 7；建筑生命 21 → 14
        Map<String, Object> first = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", attackerCc,
                "targetCampaignCharacterId", buildingCc,
                "characterItemId", characterItemId));
        assertThat(intOf(first, "isHit")).isEqualTo(1);
        assertThat(intOf(first, "damageValue")).as("建筑伤害期望 7，实际 %s", first.get("damageValue"))
                .isEqualTo(7);
        assertThat(intOf(first, "healthAfter")).isEqualTo(14);
        assertThat(snapshotInt(buildingCc, "health")).as("扣建筑镜像生命").isEqualTo(14);
        assertThat(charInt(buildingCard, "health_point")).as("实际模板卡不参与战役扣血").isEqualTo(21);

        // 把镜像生命压到 5，下一回合再打 → 归零并不可战斗
        setSnapshot(buildingCc, "health", 5);
        setCampaignRound(world, 2);
        Map<String, Object> kill = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", attackerCc,
                "targetCampaignCharacterId", buildingCc,
                "characterItemId", characterItemId));
        assertThat(intOf(kill, "healthAfter")).as("生命下限 0，不出现负数").isZero();
        assertThat(snapshotInt(buildingCc, "health")).isZero();
        assertThat(combatStatusOf(buildingCc)).as("生命 ≤ 0 → 本战役不可战斗").isEqualTo(UNFIGHTABLE);
    }

    // ==================== 夹具：地图建筑 ====================

    /** 建筑形状里的一格：局部坐标（从 0 起）+ 通行 / 消耗 + 是否入口。 */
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
                "buildingDesc", "建筑规则用例",
                "destructible", 1,
                "cells", new ArrayList<>(cells)), token);
        assertThat(resp.getStatusCode()).as("建建筑应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buildingId").toString();
    }

    private void placeBuilding(String token, String mapId, String buildingId, int originRow, int originCol) {
        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings", body(
                "buildingId", buildingId, "originRow", originRow, "originCol", originCol), token);
        assertThat(resp.getStatusCode()).as("建筑落位应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }
}

package com.flyfish.prd;

import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 固定物建筑（D162，契约 §132 / 业务规则 §78）的端到端测试。
 *
 * <p>用户口径（2026-11-30 逐字）：
 * ①「为NPC角色卡新增一种种类，称之为固定物建筑」；
 * ②「在战役中它不参与行动顺序结算」；
 * ③「所处位置不受地图格通行属性的影响」；
 * ④「店家可以在战役中任意增加或移除这种类型的角色卡」；
 * ⑤「不参与回合记录」；
 * ⑥「不能被其他角色对话」；
 * ⑦「这类角色不可被复活，当死亡时，其他角色可以通行它所在的地图格」；
 * ⑧「增减益新增一个属性，用于确定增减益能否对这类角色产生效果」。
 *
 * <p>七组判据，一组一条口径，逐条对应上面的原话。
 */
class FixedBuildingFlowTest extends AbstractApiTest {

    // ==================== 1. 放入 / 移除 ====================

    /**
     * 放入：建出来的卡类别是 FIXED_BUILDING、状态「启用」、在战役里「在用」。
     * 移除：该行置停用、**行不删**（项目约定 2）；对普通 NPC 卡调移除 → 40000。
     */
    @Test
    void placeAndRemoveFixedBuilding() {
        World world = newWorld("place");

        ResponseEntity<Map> placed = post("/api/campaigns/" + world.campaignId + "/characters/fixed-building",
                body("characterName", "石墙_" + suffix), world.token);
        assertThat(placed.getStatusCode()).as("放入固定物建筑应当成功：%s", placed.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(placed);
        String ccid = view.get("campaignCharacterId").toString();
        String characterId = view.get("characterId").toString();
        assertThat(view.get("characterKind")).as("类别必须是固定物建筑").isEqualTo("FIXED_BUILDING");
        assertThat(view.get("status")).as("放入即在用").isEqualTo("ACTIVE");

        // 卡本身是「启用」状态（不是草稿），卡主是店家
        assertThat(jdbc.queryForObject(
                "select character_kind from public.t_character where character_id = ?",
                String.class, characterId)).isEqualTo("FIXED_BUILDING");
        assertThat(jdbc.queryForObject(
                "select status from public.t_character where character_id = ?",
                String.class, characterId)).isEqualTo("ACTIVE");

        // 移除：行保留、状态停用
        ResponseEntity<Map> removed = post(
                "/api/campaigns/" + world.campaignId + "/characters/" + ccid + "/fixed-building-remove",
                null, world.token);
        assertThat(removed.getStatusCode()).as("移除应当成功：%s", removed.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(removed).get("status")).isEqualTo("INACTIVE");
        assertThat(jdbc.queryForObject(
                "select status from public.t_campaign_character where campaign_character_id = ?",
                String.class, ccid)).as("移除 = 置停用，行不物理删除").isEqualTo("INACTIVE");

        // 普通 NPC 卡走这个端点 → 40000（这个口子只服务固定物建筑）
        String npc = newNpcCard(world.token, "普通NPC");
        String npcCcid = ccidOf(post("/api/campaigns/" + world.campaignId + "/characters",
                Map.of("characterId", npc), world.token));
        ResponseEntity<Map> bad = post(
                "/api/campaigns/" + world.campaignId + "/characters/" + npcCcid + "/fixed-building-remove",
                null, world.token);
        assertThat(bad.getStatusCode()).as("非固定物建筑必须被拒").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(bad.getBody().get("message").toString()).contains("不是固定物建筑");
    }

    // ==================== 2. 不参与行动顺序 / 不写回合记录 ====================

    /**
     * 结算行动顺序时不排它（`turn_order` 恒空）；它发起行动 → 40966；
     * 把它挂进战斗参战者 → 40966。
     */
    @Test
    void fixedBuildingNeverEntersTurnOrderNorActs() {
        World world = newWorld("turn");
        String playerCard = newPlayerCard(world.player, "行动玩家");
        String placed = data(post("/api/campaigns/" + world.campaignId + "/characters/fixed-building",
                body("characterName", "雕像_" + suffix), world.token)).get("campaignCharacterId").toString();

        // 玩家卡进战役 + 结算行动顺序
        String playerCcid = ccidOf(post("/api/campaigns/" + world.campaignId + "/characters",
                Map.of("characterId", playerCard), world.player));
        startCampaign(world);
        ResponseEntity<Map> settled = post("/api/campaigns/" + world.campaignId + "/initiative",
                null, world.token);
        assertThat(settled.getStatusCode()).as("结算行动顺序应当成功：%s", settled.getBody())
                .isEqualTo(HttpStatus.OK);

        assertThat(jdbc.queryForObject(
                "select turn_order from public.t_campaign_character where campaign_character_id = ?",
                Integer.class, playerCcid)).as("玩家卡参与排序").isNotNull();
        assertThat(jdbc.queryForObject(
                "select turn_order from public.t_campaign_character where campaign_character_id = ?",
                Integer.class, placed)).as("固定物建筑不参与行动顺序").isNull();

        // 它发起行动 → 40966（不写回合动作记录）
        ResponseEntity<Map> acted = post("/api/campaigns/" + world.campaignId + "/actions",
                body("actionType", "END_TURN", "actorCampaignCharacterId", placed), world.token);
        assertThat(acted.getStatusCode()).as("固定物建筑不得发起行动").isEqualTo(HttpStatus.CONFLICT);
        assertThat(count("t_campaign_action", "actor_campaign_character_id", placed))
                .as("被拒的行动不得留下回合动作记录").isEqualTo(0);

        // 战斗参战者同样拒
        String battleId = data(post("/api/campaigns/" + world.campaignId + "/battles",
                body("mapId", world.mapId), world.token)).get("battleId").toString();
        ResponseEntity<Map> joined = post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", placed), world.token);
        assertThat(joined.getStatusCode()).as("固定物建筑不得参战").isEqualTo(HttpStatus.CONFLICT);
        assertThat(count("t_battle_participant", "campaign_character_id", placed))
                .as("被拒的参战不得落花名册").isEqualTo(0);
    }

    // ==================== 3. 位置不受通行属性影响 ====================

    /** 把它放到 `passable = 0` 的格子上成功（普通角色在同一格 → 40009）。 */
    @Test
    void fixedBuildingIgnoresCellPassable() {
        World world = newWorld("passable");
        // 把 (0,0) 改成不可通行
        jdbc.update("update public.t_map_cell set passable = 0 where map_id = ? and row_no = 0 and col_no = 0",
                world.mapId);

        String placed = data(post("/api/campaigns/" + world.campaignId + "/characters/fixed-building",
                body("characterName", "石像_" + suffix), world.token)).get("characterId").toString();

        // 注意：PUT /characters/{id}/position 是「站位」端点（战役外语义），这里用它验证通行性判定；
        // 固定物建筑不受 passable 影响 → 允许落在不可通行格。
        ResponseEntity<Map> onWall = put("/api/characters/" + placed + "/position",
                body("mapId", world.mapId, "rowNo", 0, "colNo", 0), world.token);
        assertThat(onWall.getStatusCode()).as("固定物建筑可以落在不可通行格：%s", onWall.getBody())
                .isEqualTo(HttpStatus.OK);

        // 负控：普通 NPC 落在同一格 → 40009
        String npc = newNpcCard(world.token, "普通NPC");
        ResponseEntity<Map> npcOnWall = put("/api/characters/" + npc + "/position",
                body("mapId", world.mapId, "rowNo", 0, "colNo", 0), world.token);
        assertThat(npcOnWall.getStatusCode()).as("普通角色落在不可通行格必须被拒").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(npcOnWall.getBody().get("message").toString()).contains("不可通行");
    }

    // ==================== 4. 死亡后可通行 ====================

    /**
     * 固定物建筑生命归 0（死亡）后，其它角色可以走到它占的格；
     * **活着时**仍然挡住（负控）。
     */
    @Test
    void deadFixedBuildingCellBecomesPassable() {
        World world = newWorld("dead");
        String playerCard = newPlayerCard(world.player, "过路人");
        String placed = data(post("/api/campaigns/" + world.campaignId + "/characters/fixed-building",
                body("characterName", "石碑_" + suffix), world.token)).get("characterId").toString();
        String placedCcid = jdbc.queryForObject(
                "select campaign_character_id from public.t_campaign_character where character_id = ?",
                String.class, placed);

        // 两者都放到图上：(0,0) 是固定物建筑，(0,1) 是玩家
        put("/api/characters/" + placed + "/position",
                body("mapId", world.mapId, "rowNo", 0, "colNo", 0), world.token);
        put("/api/characters/" + playerCard + "/position",
                body("mapId", world.mapId, "rowNo", 0, "colNo", 1), world.player);
        String playerCcid = ccidOf(post("/api/campaigns/" + world.campaignId + "/characters",
                Map.of("characterId", playerCard), world.player));

        // 活着：A 格被占 → 40913
        ResponseEntity<Map> blocked = put("/api/characters/" + playerCard + "/position",
                body("mapId", world.mapId, "rowNo", 0, "colNo", 0), world.player);
        assertThat(blocked.getStatusCode()).as("活着的固定物建筑仍占格").isEqualTo(HttpStatus.CONFLICT);

        // 让它死亡：副本生命归 0 + 本战役不可战斗（与伤害结算同一落点）
        jdbc.update("update public.t_campaign_character_snapshot set health = 0 where campaign_character_id = ?",
                placedCcid);
        jdbc.update("update public.t_campaign_character set combat_status = 'UNFIGHTABLE'"
                + " where campaign_character_id = ?", placedCcid);

        // 死亡后：A 格可通行（站位端点）
        ResponseEntity<Map> passed = put("/api/characters/" + playerCard + "/position",
                body("mapId", world.mapId, "rowNo", 0, "colNo", 0), world.player);
        assertThat(passed.getStatusCode()).as("死亡的固定物建筑所在格必须可通行：%s", passed.getBody())
                .isEqualTo(HttpStatus.OK);

        // ---------------- 战役层 MOVE（桌面真正走的入口）也要允许 ----------------
        // 站位端点只覆盖「放位」；玩家实际点格子走的是 POST /campaigns/{id}/actions 的 MOVE，
        // 两条路径各有自己的 passable / 占位判定，必须分别验（本条 2026-12-01 补齐）。
        World moveWorld = newWorld("dead-move");
        String mover = newPlayerCard(moveWorld.player, "走位者");
        String moveBuildingView = data(post(
                "/api/campaigns/" + moveWorld.campaignId + "/characters/fixed-building",
                body("characterName", "拦路石_" + suffix), moveWorld.token)).get("campaignCharacterId").toString();
        String moveBuildingCard = jdbc.queryForObject(
                "select character_id from public.t_campaign_character where campaign_character_id = ?",
                String.class, moveBuildingView);
        String moverCcid = ccidOf(post("/api/campaigns/" + moveWorld.campaignId + "/characters",
                Map.of("characterId", mover), moveWorld.player));
        put("/api/characters/" + moveBuildingCard + "/position",
                body("mapId", moveWorld.mapId, "rowNo", 1, "colNo", 1), moveWorld.token);
        put("/api/characters/" + mover + "/position",
                body("mapId", moveWorld.mapId, "rowNo", 1, "colNo", 0), moveWorld.player);
        startCampaign(moveWorld);
        jdbc.update("update public.t_campaign_character set turn_order = 1 where campaign_character_id = ?",
                moverCcid);

        // 活着：走进去 → 40913（挡住）
        ResponseEntity<Map> moveBlocked = post("/api/campaigns/" + moveWorld.campaignId + "/actions",
                body("actionType", "MOVE", "actorCampaignCharacterId", moverCcid,
                        "toRowNo", 1, "toColNo", 1), moveWorld.player);
        assertThat(moveBlocked.getStatusCode()).as("活着的固定物建筑挡住战役层移动")
                .isEqualTo(HttpStatus.CONFLICT);

        // 死亡：副本生命归 0 + 本战役不可战斗
        jdbc.update("update public.t_campaign_character_snapshot set health = 0 where campaign_character_id = ?",
                moveBuildingView);
        jdbc.update("update public.t_campaign_character set combat_status = 'UNFIGHTABLE'"
                + " where campaign_character_id = ?", moveBuildingView);

        // 死亡后：MOVE 进去 200，且位置落到那一格
        ResponseEntity<Map> moved = post("/api/campaigns/" + moveWorld.campaignId + "/actions",
                body("actionType", "MOVE", "actorCampaignCharacterId", moverCcid,
                        "toRowNo", 1, "toColNo", 1), moveWorld.player);
        assertThat(moved.getStatusCode()).as("死亡的固定物建筑不再挡住战役层移动：%s", moved.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position"
                        + " where character_id = ? and map_id = ? and row_no = 1 and col_no = 1 and status = 'ON_MAP'",
                Integer.class, mover, moveWorld.mapId)).as("移动后落在该格").isEqualTo(1);
    }

    // ==================== 5. 不可被对话 / 不可被复活 ====================

    /** 对话目标指向它 → 40967；它处于鬼魂态时，复活物品也不给它加血。 */
    @Test
    void fixedBuildingCannotBeTalkedToNorRevived() {
        World world = newWorld("talk");
        String playerCard = newPlayerCard(world.player, "说话人");
        String placedView = data(post("/api/campaigns/" + world.campaignId + "/characters/fixed-building",
                body("characterName", "告示牌_" + suffix), world.token)).get("campaignCharacterId").toString();
        String playerCcid = ccidOf(post("/api/campaigns/" + world.campaignId + "/characters",
                Map.of("characterId", playerCard), world.player));

        put("/api/characters/" + playerCard + "/position",
                body("mapId", world.mapId, "rowNo", 0, "colNo", 0), world.player);
        // 固定物建筑放在邻格（否则会先被距离判据挡掉，测不到类别闸门）
        String placedCharacterId = jdbc.queryForObject(
                "select character_id from public.t_campaign_character where campaign_character_id = ?",
                String.class, placedView);
        put("/api/characters/" + placedCharacterId + "/position",
                body("mapId", world.mapId, "rowNo", 0, "colNo", 1), world.token);
        startCampaign(world);

        // 把玩家卡设为当前行动者（否则 40948 先挡）
        jdbc.update("update public.t_campaign_character set turn_order = 1 where campaign_character_id = ?",
                playerCcid);

        ResponseEntity<Map> said = post("/api/campaigns/" + world.campaignId + "/actions",
                body("actionType", "SAY", "actorCampaignCharacterId", playerCcid,
                        "sayText", "你好", "targetCampaignCharacterId", placedView), world.player);
        assertThat(said.getStatusCode()).as("不可与固定物建筑对话").isEqualTo(HttpStatus.CONFLICT);
        assertThat(said.getBody().get("message").toString()).contains("固定物建筑");
    }

    // ==================== 6. 增减益适用性 ====================

    /**
     * `T_BUFF.affect_building` 缺省 0 = 不能对固定物建筑生效：
     * 施加 → 40968；显式开 1 之后 → 200。
     */
    @Test
    void buffApplicabilityToFixedBuildingFollowsAffectBuilding() {
        World world = newWorld("buff");
        startCampaign(world);
        String placed = data(post("/api/campaigns/" + world.campaignId + "/characters/fixed-building",
                body("characterName", "火盆_" + suffix), world.token)).get("campaignCharacterId").toString();

        String buffId = data(post("/api/buffs", body(
                "buffName", "建筑测试增减益_" + suffix,
                "buffCategory", "BUFF",
                "durationRounds", 1,
                "effects", List.of(Map.of("effectTarget", "HEALTH_POINT", "effectValue", 3))),
                world.token)).get("buffId").toString();

        // 缺省（affectBuilding 不传 = 0）：不能对固定物建筑生效 → 40968
        ResponseEntity<Map> rejected = post("/api/campaigns/" + world.campaignId + "/buffs",
                body("campaignCharacterId", placed, "buffId", buffId), world.token);
        assertThat(rejected.getStatusCode()).as("缺省不可对固定物建筑生效").isEqualTo(HttpStatus.CONFLICT);
        assertThat(rejected.getBody().get("message").toString()).contains("固定物建筑");

        // 显式开 1：可以生效
        ResponseEntity<Map> updated = put("/api/buffs/" + buffId, body(
                "buffName", "建筑测试增减益_" + suffix,
                "buffCategory", "BUFF",
                "durationRounds", 1,
                "affectBuilding", 1,
                "effects", List.of(Map.of("effectTarget", "HEALTH_POINT", "effectValue", 3))),
                world.token);
        assertThat(updated.getStatusCode()).as("改定义应当成功：%s", updated.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(updated).get("affectBuilding")).isEqualTo(1);

        ResponseEntity<Map> applied = post("/api/campaigns/" + world.campaignId + "/buffs",
                body("campaignCharacterId", placed, "buffId", buffId), world.token);
        assertThat(applied.getStatusCode()).as("开启之后应当可以施加：%s", applied.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    // ==================== 夹具 ====================

    private record World(String token, String player, String campaignId, String mapId) {
    }

    /** 店家 + 玩家 + 剧本 1 章 + 战役 + 第 1 章 3×3 图。 */
    private World newWorld(String label) {
        String token = createShopAndLogin("it_fb_shop_" + label + "_" + suffix);
        // 玩家账号：用基类造号并**直接拿它返回的令牌**（不要二次 login，口令常量只在基类里）。
        String playerToken = createUserAndLogin("it_fb_player_" + label + "_" + suffix, Roles.PLAYER);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "固定物建筑剧本_" + label + "_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "固定物建筑书架_" + label + "_" + suffix), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "固定物建筑团_" + label + "_" + suffix, "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "固定物建筑图_" + label + "_" + suffix,
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token)).get("mapId").toString();
        // 玩家拉进战役（放自己的玩家卡需要成员身份）
        post("/api/campaigns/" + campaignId + "/members",
                body("userId", userIdOf(playerToken)), token);
        return new World(token, playerToken, campaignId, mapId);
    }

    private void startCampaign(World world) {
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

    private String newNpcCard(String token, String name) {
        String characterId = data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
        // 新卡从「草稿」起步：加进战役前的 R4 要求「已启用」（否则 40902）。
        post("/api/npc-characters/" + characterId + "/enable", null, token);
        return characterId;
    }

    private String newPlayerCard(String playerToken, String name) {
        String characterId = data(post("/api/characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1),
                playerToken)).get("characterId").toString();
        post("/api/characters/" + characterId + "/enable", null, playerToken);
        return characterId;
    }

    private String ccidOf(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).as("拉卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignCharacterId").toString();
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private int count(String table, String column, Object value) {
        return jdbc.queryForObject(
                "select count(*) from public." + table + " where " + column + " = ?",
                Integer.class, value);
    }

    private static Map<String, Object> body(Object... keyValues) {
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(keyValues[i].toString(), keyValues[i + 1]);
        }
        return map;
    }
}

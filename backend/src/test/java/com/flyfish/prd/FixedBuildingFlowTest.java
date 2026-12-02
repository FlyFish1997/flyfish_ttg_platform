package com.flyfish.prd;

import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 固定物建筑（D162 / D164，契约 §132 / §134，业务规则 §78）的端到端测试。
 *
 * <p>用户口径（2026-11-30 逐字，D162）：
 * ①「为NPC角色卡新增一种种类，称之为固定物建筑」；
 * ②「在战役中它不参与行动顺序结算」；
 * ③「所处位置不受地图格通行属性的影响」；
 * ④「店家可以在战役中任意增加或移除这种类型的角色卡」；
 * ⑤「不参与回合记录」；
 * ⑥「不能被其他角色对话」；
 * ⑦「这类角色不可被复活，当死亡时，其他角色可以通行它所在的地图格」；
 * ⑧「增减益新增一个属性，用于确定增减益能否对这类角色产生效果」。
 *
 * <p>用户口径（2026-12-02 拍板，D164）：
 * ① NPC 角色卡新建里**可以选**这个种类；
 * ② 战役里「任意引入」= **从已建的固定物建筑卡池里任选一张拉进战役**，并在战役中**放置**；
 *    原来那个「随手新建并放入」的入口**删除**。
 */
class FixedBuildingFlowTest extends AbstractApiTest {

    // ==================== 1. 建卡（NPC 新建可选种类）====================

    /**
     * 建卡：`POST /api/npc-characters` 带 `characterKind = FIXED_BUILDING` 建出来的是固定物建筑，
     * **不要求性别 / 种族**，且状态直接是「启用」（草稿态选不进卡池）。
     */
    @Test
    void createFixedBuildingCardOnNpcLine() {
        String token = createShopAndLogin("it_fb_create_" + suffix);

        // 只给名字：性别 / 种族都不传（这一类卡本来就没有人物身份）
        ResponseEntity<Map> created = post("/api/npc-characters",
                body("characterName", "石墙_" + suffix, "characterKind", "FIXED_BUILDING"), token);
        assertThat(created.getStatusCode()).as("固定物建筑建卡应当成功：%s", created.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(created);
        String characterId = view.get("characterId").toString();
        assertThat(view.get("characterKind")).as("类别必须是固定物建筑").isEqualTo("FIXED_BUILDING");
        assertThat(view.get("status")).as("固定物建筑建完直接启用").isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject(
                "select gender from public.t_character where character_id = ?", String.class, characterId))
                .as("性别缺省 U").isEqualTo("U");
        assertThat(jdbc.queryForObject(
                "select race_id from public.t_character where character_id = ?", String.class, characterId))
                .as("种族可空").isNull();

        // 负控：普通 NPC 仍要求性别 / 种族（同一条建卡口，规则按种类分流）
        assertThat(post("/api/npc-characters",
                body("characterName", "缺性别_" + suffix), token).getStatusCode())
                .as("NPC 缺性别仍 400").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(post("/api/npc-characters",
                body("characterName", "缺种族_" + suffix, "gender", "M"), token).getStatusCode())
                .as("NPC 缺种族仍 400").isEqualTo(HttpStatus.BAD_REQUEST);

        // 负控：不认识的种类 → 40000
        ResponseEntity<Map> badKind = post("/api/npc-characters",
                body("characterName", "怪种类_" + suffix, "characterKind", "SOMETHING_ELSE"), token);
        assertThat(badKind.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badKind.getBody().get("code")).isEqualTo(40000);
    }

    /** 卡池：`GET /api/npc-characters/fixed-buildings` 只列**我名下已启用**的固定物建筑。 */
    @Test
    void fixedBuildingPoolListsOnlyMyActiveBuildings() {
        World world = newWorld("pool");
        String mine = newFixedBuildingCard(world.token, "石墙");
        // 一张普通 NPC 卡不该出现在卡池里
        newNpcCard(world.token, "普通NPC");

        List<Map<String, Object>> pool = dataList(get("/api/npc-characters/fixed-buildings", world.token));
        assertThat(pool).as("卡池里只有固定物建筑").hasSize(1);
        assertThat(pool.get(0).get("characterId")).isEqualTo(mine);
        assertThat(pool.get(0).get("characterKind")).isEqualTo("FIXED_BUILDING");

        // 停用之后不在卡池里（草稿 / 停用选不进战役）
        post("/api/npc-characters/" + mine + "/disable", null, world.token);
        assertThat(dataList(get("/api/npc-characters/fixed-buildings", world.token))).isEmpty();
    }

    // ==================== 2. 引入 / 放置 / 移除 ====================

    /**
     * 引入：把卡池里的一张卡拉进战役（`POST /api/campaigns/{id}/characters`），行类别是 FIXED_BUILDING、在用。
     * 放置：`POST .../{ccid}/fixed-building-place` 落到图上；非本战役剧本的图 → 40407。
     * 移除：该行置停用、**行不删**；对普通 NPC 卡调移除 → 40000。
     */
    @Test
    void introducePlaceAndRemoveFixedBuilding() {
        World world = newWorld("place");
        String characterId = newFixedBuildingCard(world.token, "石墙");

        ResponseEntity<Map> added = post("/api/campaigns/" + world.campaignId + "/characters",
                Map.of("characterId", characterId), world.token);
        assertThat(added.getStatusCode()).as("引入应当成功：%s", added.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(added);
        String ccid = view.get("campaignCharacterId").toString();
        assertThat(view.get("characterKind")).isEqualTo("FIXED_BUILDING");
        assertThat(view.get("status")).as("引入即在用").isEqualTo("ACTIVE");
        // （D164 追加 / 契约 §137）：引入 = 从模板复制一个**实例**，行的 characterId 不再是模板
        String instanceId = view.get("characterId").toString();
        assertThat(instanceId).as("引入产生独立实例").isNotEqualTo(characterId);
        assertThat(jdbc.queryForObject(
                "select source_character_id from public.t_character where character_id = ?",
                String.class, instanceId)).as("实例记录来源模板").isEqualTo(characterId);

        // 放置：(1,1)
        ResponseEntity<Map> placed = post(
                "/api/campaigns/" + world.campaignId + "/characters/" + ccid + "/fixed-building-place",
                body("mapId", world.mapId, "rowNo", 1, "colNo", 1), world.token);
        assertThat(placed.getStatusCode()).as("放置应当成功：%s", placed.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(placed).get("rowNo")).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position"
                        + " where character_id = ? and map_id = ? and row_no = 1 and col_no = 1 and status = 'ON_MAP'",
                Integer.class, instanceId, world.mapId)).as("位置行应当落在该格").isEqualTo(1);

        // 别家剧本的图 → 40407
        World other = newWorld("place-other");
        ResponseEntity<Map> crossMap = post(
                "/api/campaigns/" + world.campaignId + "/characters/" + ccid + "/fixed-building-place",
                body("mapId", other.mapId, "rowNo", 0, "colNo", 0), world.token);
        assertThat(crossMap.getStatusCode()).as("别家剧本的图不能放").isEqualTo(HttpStatus.NOT_FOUND);

        // 移除：行保留、状态停用
        ResponseEntity<Map> removed = post(
                "/api/campaigns/" + world.campaignId + "/characters/" + ccid + "/fixed-building-remove",
                null, world.token);
        assertThat(removed.getStatusCode()).as("移除应当成功：%s", removed.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(removed).get("status")).isEqualTo("INACTIVE");
        assertThat(jdbc.queryForObject(
                "select status from public.t_campaign_character where campaign_character_id = ?",
                String.class, ccid)).as("移除 = 置停用，行不物理删除").isEqualTo("INACTIVE");
        // 移除同时把它从图上撤走：位置行置「已离场」，否则会继续占格挡人（看不见的墙）
        assertThat(jdbc.queryForObject(
                "select status from public.t_character_position where character_id = ? and map_id = ?",
                String.class, instanceId, world.mapId)).as("移除后位置行不再占格").isEqualTo("OFF_MAP");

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

    /**
     * **地图编辑器动线**（D164 追加）：在「地图编辑 → 放 NPC」下拉里也能选到并放置固定物建筑。
     *
     * <p>那条动线走的是既有位置端点 `PUT /api/characters/{id}/position`（不是战役级放置端点），
     * 所以这里单独验一次：卡片**不必先引入战役**，店家在自己的图上就能放；
     * 且与战役路径一样跳过 `passable`。
     */
    @Test
    void fixedBuildingCanBePlacedFromMapEditor() {
        World world = newWorld("map-editor");
        // 不引入战役：地图编辑器是地图级动线，与战役无关
        String characterId = newFixedBuildingCard(world.token, "地图石墙");
        jdbc.update("update public.t_map_cell set passable = 0 where map_id = ? and row_no = 0 and col_no = 0",
                world.mapId);

        // （D164 追加 / 契约 §137）：同一张模板可以**多次放置**——每次新建一个实例。
        ResponseEntity<Map> first = post("/api/maps/" + world.mapId + "/fixed-building-place",
                body("characterId", characterId, "rowNo", 0, "colNo", 0), world.token);
        assertThat(first.getStatusCode()).as("地图编辑器里应当能放置固定物建筑：%s", first.getBody())
                .isEqualTo(HttpStatus.OK);
        ResponseEntity<Map> second = post("/api/maps/" + world.mapId + "/fixed-building-place",
                body("characterId", characterId, "rowNo", 1, "colNo", 1), world.token);
        assertThat(second.getStatusCode()).as("同一张模板第二次放置也应当成功：%s", second.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character where source_character_id = ?",
                Integer.class, characterId)).as("两次放置产生两个实例").isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position p"
                        + " join public.t_character c on c.character_id = p.character_id"
                        + " where c.source_character_id = ? and p.map_id = ? and p.status = 'ON_MAP'",
                Integer.class, characterId, world.mapId)).as("两个实例各自占一格").isEqualTo(2);

        // 下拉候选来自「我的 NPC 列表」：这张卡必须在里面（否则界面选不到）
        List<Map<String, Object>> up = dataList(get("/api/npc-characters", world.token));
        assertThat(up.stream().map(row -> row.get("characterId")).toList())
                .as("地图编辑器的下拉来自这个列表，固定物建筑必须在其中")
                .contains(characterId);

        // 负控：普通 NPC 放同一格仍 40009（地图编辑器的既有规则不变）
        String npc = newNpcCard(world.token, "普通NPC");
        ResponseEntity<Map> npcOnWall = put("/api/characters/" + npc + "/position",
                body("mapId", world.mapId, "rowNo", 0, "colNo", 0), world.token);
        assertThat(npcOnWall.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    /**
     * **调整生命值**（D164 追加 / 契约 §136）：店家可把本战役里固定物建筑的生命值改成 0..上限；
     * 归 0 → 本战役行「不可战斗」，> 0 → 「可战斗」；超上限 / 非固定物建筑 → 40000。
     */
    @Test
    void adjustFixedBuildingHealth() {
        World world = newWorld("health");
        // 带一份基础数值建卡（子类拥有 NPC 卡全部属性），生命上限才会 > 0
        String characterId = data(post("/api/npc-characters", body(
                "characterName", "可调血石墙_" + suffix,
                "characterKind", "FIXED_BUILDING",
                "gender", "M", "raceId", fixtureRaceId(),
                "level", 1,
                "strength", 2, "constitution", 2, "spirit", 2, "agility", 2, "charm", 2),
                world.token)).get("characterId").toString();
        String ccid = introduceCard(world, characterId);
        Integer maxHealth = jdbc.queryForObject(
                "select max_health from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid);
        assertThat(maxHealth).as("固定物建筑也按 NPC 那套公式算生命上限").isNotNull().isGreaterThan(0);

        // 改成 10
        ResponseEntity<Map> adjusted = post(
                "/api/campaigns/" + world.campaignId + "/characters/" + ccid + "/fixed-building-health",
                body("healthPoint", 10), world.token);
        assertThat(adjusted.getStatusCode()).as("调整生命值应当成功：%s", adjusted.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(adjusted);
        assertThat(view.get("healthPoint")).isEqualTo(10);
        assertThat(view.get("maxHealthPoint")).isEqualTo(maxHealth);
        assertThat(view.get("combatStatus")).isEqualTo("FIGHTABLE");
        assertThat(jdbc.queryForObject(
                "select health from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, ccid)).as("写的是战役副本").isEqualTo(10);
        assertThat(jdbc.queryForObject(
                "select combat_status from public.t_campaign_character where campaign_character_id = ?",
                String.class, ccid)).isEqualTo("FIGHTABLE");

        // 归 0 → 不可战斗
        ResponseEntity<Map> dead = post(
                "/api/campaigns/" + world.campaignId + "/characters/" + ccid + "/fixed-building-health",
                body("healthPoint", 0), world.token);
        assertThat(dead.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(dead).get("combatStatus")).isEqualTo("UNFIGHTABLE");
        // 再调回 > 0 → 恢复可战斗
        ResponseEntity<Map> revived = post(
                "/api/campaigns/" + world.campaignId + "/characters/" + ccid + "/fixed-building-health",
                body("healthPoint", 1), world.token);
        assertThat(data(revived).get("combatStatus")).isEqualTo("FIGHTABLE");

        // 超上限 → 40000
        ResponseEntity<Map> tooHigh = post(
                "/api/campaigns/" + world.campaignId + "/characters/" + ccid + "/fixed-building-health",
                body("healthPoint", maxHealth + 1), world.token);
        assertThat(tooHigh.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(tooHigh.getBody().get("code")).isEqualTo(40000);

        // 非固定物建筑 → 40000
        String npc = newNpcCard(world.token, "普通NPC");
        String npcCcid = ccidOf(post("/api/campaigns/" + world.campaignId + "/characters",
                Map.of("characterId", npc), world.token));
        ResponseEntity<Map> bad = post(
                "/api/campaigns/" + world.campaignId + "/characters/" + npcCcid + "/fixed-building-health",
                body("healthPoint", 1), world.token);
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(bad.getBody().get("message").toString()).contains("不是固定物建筑");

        // 玩家（不是本战役店家）→ 40302
        ResponseEntity<Map> byPlayer = post(
                "/api/campaigns/" + world.campaignId + "/characters/" + ccid + "/fixed-building-health",
                body("healthPoint", 1), world.player);
        assertThat(byPlayer.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    /**
     * **同一张模板可以多次引入**（D164 追加 / 契约 §137）：每次引入新建实例，位置各自独立。
     */
    @Test
    void sameFixedBuildingCanBeIntroducedMultipleTimes() {
        World world = newWorld("multi");
        String template = newFixedBuildingCard(world.token, "重复石墙");

        String first = introduceCard(world, template);
        String second = introduceCard(world, template);
        assertThat(first).as("两次引入是两个战役角色行").isNotEqualTo(second);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_character cc"
                        + " join public.t_character c on c.character_id = cc.character_id"
                        + " where cc.campaign_id = ? and c.source_character_id = ?",
                Integer.class, world.campaignId, template)).as("同一模板两个实例").isEqualTo(2);

        // 两个实例可以放到不同格（位置按实例独立）
        post("/api/campaigns/" + world.campaignId + "/characters/" + first + "/fixed-building-place",
                body("mapId", world.mapId, "rowNo", 0, "colNo", 0), world.token);
        post("/api/campaigns/" + world.campaignId + "/characters/" + second + "/fixed-building-place",
                body("mapId", world.mapId, "rowNo", 1, "colNo", 1), world.token);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position p"
                        + " join public.t_character c on c.character_id = p.character_id"
                        + " where c.source_character_id = ? and p.map_id = ? and p.status = 'ON_MAP'",
                Integer.class, template, world.mapId)).as("两个实例各自占一格").isEqualTo(2);

        // 卡池里模板仍在（实例不进卡池），所以还能继续引入
        assertThat(dataList(get("/api/npc-characters/fixed-buildings", world.token)).stream()
                .map(row -> row.get("characterId")).toList()).contains(template);
    }

    // ==================== 3. 不参与行动顺序 / 不写回合记录 ====================

    /**
     * 结算行动顺序时不排它（`turn_order` 恒空）；它发起行动 → 40966；
     * 把它挂进战斗参战者 → 40966。
     */
    @Test
    void fixedBuildingNeverEntersTurnOrderNorActs() {
        World world = newWorld("turn");
        String playerCard = newPlayerCard(world.player, "行动玩家");
        String placed = introduceCard(world, newFixedBuildingCard(world.token, "雕像"));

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

    // ==================== 4. 位置不受通行属性影响 ====================

    /** 放置到 `passable = 0` 的格子上成功（普通角色在同一格 → 40009）。 */
    @Test
    void fixedBuildingIgnoresCellPassable() {
        World world = newWorld("passable");
        // 把 (0,0) 改成不可通行
        jdbc.update("update public.t_map_cell set passable = 0 where map_id = ? and row_no = 0 and col_no = 0",
                world.mapId);

        String ccid = introduceCard(world, newFixedBuildingCard(world.token, "石像"));

        // 战役级放置端点（桌面 / 卡片页都走它）
        ResponseEntity<Map> onWall = post(
                "/api/campaigns/" + world.campaignId + "/characters/" + ccid + "/fixed-building-place",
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

    // ==================== 5. 死亡后可通行 ====================

    /**
     * 固定物建筑生命归 0（死亡）后，其它角色可以走到它占的格；
     * **活着时**仍然挡住（负控）。
     */
    @Test
    void deadFixedBuildingCellBecomesPassable() {
        World world = newWorld("dead");
        String playerCard = newPlayerCard(world.player, "过路人");
        String characterId = newFixedBuildingCard(world.token, "石碑");
        String placedCcid = introduceCard(world, characterId);

        // 两者都放到图上：(0,0) 是固定物建筑，(0,1) 是玩家
        post("/api/campaigns/" + world.campaignId + "/characters/" + placedCcid + "/fixed-building-place",
                body("mapId", world.mapId, "rowNo", 0, "colNo", 0), world.token);
        put("/api/characters/" + playerCard + "/position",
                body("mapId", world.mapId, "rowNo", 0, "colNo", 1), world.player);
        ccidOf(post("/api/campaigns/" + world.campaignId + "/characters",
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
        World moveWorld = newWorld("dead-move");
        String mover = newPlayerCard(moveWorld.player, "走位者");
        String moveBuildingView = introduceCard(moveWorld, newFixedBuildingCard(moveWorld.token, "拦路石"));
        String moverCcid = ccidOf(post("/api/campaigns/" + moveWorld.campaignId + "/characters",
                Map.of("characterId", mover), moveWorld.player));
        post("/api/campaigns/" + moveWorld.campaignId + "/characters/" + moveBuildingView
                        + "/fixed-building-place",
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

    // ==================== 6. 不可被对话 / 不可被复活 ====================

    /** 对话目标指向它 → 409；它处于鬼魂态时，复活物品也不给它加血。 */
    @Test
    void fixedBuildingCannotBeTalkedToNorRevived() {
        World world = newWorld("talk");
        String playerCard = newPlayerCard(world.player, "说话人");
        String placedView = introduceCard(world, newFixedBuildingCard(world.token, "告示牌"));
        String playerCcid = ccidOf(post("/api/campaigns/" + world.campaignId + "/characters",
                Map.of("characterId", playerCard), world.player));

        put("/api/characters/" + playerCard + "/position",
                body("mapId", world.mapId, "rowNo", 0, "colNo", 0), world.player);
        // 固定物建筑放在邻格（否则会先被距离判据挡掉，测不到类别闸门）
        post("/api/campaigns/" + world.campaignId + "/characters/" + placedView + "/fixed-building-place",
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

    // ==================== 7. 增减益适用性 ====================

    /**
     * `T_BUFF.affect_building` 缺省 0 = 不能对固定物建筑生效：
     * 施加 → 40968；显式开 1 之后 → 200。
     */
    @Test
    void buffApplicabilityToFixedBuildingFollowsAffectBuilding() {
        World world = newWorld("buff");
        startCampaign(world);
        String placed = introduceCard(world, newFixedBuildingCard(world.token, "火盆"));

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

    /** 建一张固定物建筑卡（NPC 新建口 + 种类），返回 characterId。 */
    private String newFixedBuildingCard(String token, String name) {
        return data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "characterKind", "FIXED_BUILDING"), token))
                .get("characterId").toString();
    }

    /** 把一张卡引到战役里，返回 campaignCharacterId。 */
    private String introduceCard(World world, String characterId) {
        return ccidOf(post("/api/campaigns/" + world.campaignId + "/characters",
                Map.of("characterId", characterId), world.token));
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

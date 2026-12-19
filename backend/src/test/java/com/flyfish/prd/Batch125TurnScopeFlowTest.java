package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.UUID;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （契约 §118 / 业务规则 §70）：**参与行动排序的角色范围**——
 * 全部玩家角色 + 「现在位置在已解锁章节地图上」的 NPC；其他角色不参与排序。
 * 地图的「已解锁」由**章节进度**（`T_CAMPAIGN.current_chapter_no`）判断。
 *
 * # 每个用例保护哪一条
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 无位置角色的玩家卡被「开始战役」拒绝（批次 153） | §144.1 / §144.3：40970，且不写 turn_order |
 * | NPC 在已解锁章节图上 → 参与 | §118 R2：turn_order 有值、能被轮到时认可 |
 * | NPC 站在未解锁章节图上 → 不参与 | §118 R2：turn_order 保持空、桌面 turnOrder 显示空 |
 * | NPC 走进已解锁章节图 → 自动参与（读侧动态） | §118 R3：不重排也会加入轮转 |
 * | 玩家侧无法查看未解锁章节地图 | §118 R4：`?chapterNo=` 越界 `40952` |
 * | 店家可查看已解锁章节地图 | §118 R4：1..进度章都能看 |
 *
 * # 夹具纪律
 *
 * 战役先「开始一场」推到 `ONGOING`；战役角色卡与位置行直接落库（仍没有它们的写接口）。
 * 期望值按 §118 的口径自己算，不抄实现输出。
 */
class Batch125TurnScopeFlowTest extends AbstractApiTest {

    // ==================== R1 玩家角色永远参与 ====================

    /**
     * 批次 153 / 契约 §144.1、§144.3（用户 2026-12-07 第 2、3 条）：玩家卡**没有位置行**时
     * 不参与行动排序；而且战役里只要有这种角色，「开始战役」直接拒绝（40970、一行都不写）。
     * 补上位置之后才排得出来。
     */
    @Test
    void playerCardWithoutPositionBlocksSettleAndJoinsAfterPlaced() {
        World world = newWorld("player");
        startCampaign(world);
        String player = newPlayerCard(world.token(), "无站位玩家");
        String cc = campaignCharacter(world, player, null);

        assertCode(settle(world), HttpStatus.CONFLICT, ErrorCode.CAMPAIGN_CHARACTER_POSITION_REQUIRED);
        assertThat(turnOrderOf(cc)).as("被拒时一行都不写").isNull();

        place(player, world.mapId(1), 0, 0);
        Map<String, Object> view = data(settle(world));
        assertThat(orderIds(view)).as("补上位置后玩家卡进入 order").contains(cc);
        assertThat(turnOrderOf(cc)).as("玩家卡被写入 turn_order").isEqualTo(1);
        assertThat(data(get(boardPath(world), world.token())).get("currentActorCampaignCharacterId"))
                .as("玩家卡是当前行动者").isEqualTo(cc);
    }

    // ==================== R2 NPC 范围 ====================

    /** 用户 2026-12-19：NPC 与玩家角色在同一张地图上 → 不指定也参与行动排序。 */
    @Test
    void npcOnSameMapAsPlayerJoinsTurnOrderWithoutDesignation() {
        World world = newWorld("npc-on");
        advanceTo(world, 2);
        String player = newPlayerCard(world.token(), "同图玩家");
        String playerCc = campaignCharacter(world, player, null);
        place(player, world.mapId(1), 2, 2);
        String npc = newNpcCard(world.token(), "已解锁章NPC");
        String cc = campaignCharacter(world, npc, null);
        place(npc, world.mapId(1), 0, 1);

        Map<String, Object> view = data(settle(world));

        assertThat(orderIds(view)).as("同图有玩家角色 → NPC 自动参与").contains(cc, playerCc);
        assertThat(boardRow(world, cc).get("turnOrder")).as("桌面展示行动顺序").isNotNull();
        assertThat(boardRow(world, cc).get("turnDesignated")).as("未指定时为 0").isEqualTo(0);
    }

    /** 用户 2026-12-19：地图上没有玩家角色时，NPC 默认不参与；主持人指定后才参与，可取消。 */
    @Test
    void npcWithoutPlayerOnMapJoinsOnlyAfterHostDesignation() {
        World world = newWorld("npc-designated");
        advanceTo(world, 2);
        String npc = newNpcCard(world.token(), "单独在地图的NPC");
        String cc = campaignCharacter(world, npc, null);
        place(npc, world.mapId(1), 0, 1);

        data(settle(world));
        assertThat(boardRow(world, cc).get("turnOrder")).as("没有玩家同图且未指定 → 不参与").isNull();
        assertThat(data(get(boardPath(world), world.token())).get("currentActorCampaignCharacterId"))
                .as("当前行动者也轮不到它").isNull();

        ResponseEntity<Map> designated = post("/api/campaigns/" + world.campaignId()
                + "/characters/" + cc + "/turn-designation", body("designated", true), world.token());
        assertThat(designated.getStatusCode()).as("主持人指定应当成功：%s", designated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(designated).get("turnDesignated")).as("回执带指定标记").isEqualTo(1);
        assertThat(boardRow(world, cc).get("turnOrder")).as("指定后参与行动排序").isNotNull();
        assertThat(data(get(boardPath(world), world.token())).get("currentActorCampaignCharacterId"))
                .as("指定后成为当前行动者").isEqualTo(cc);

        post("/api/campaigns/" + world.campaignId() + "/characters/" + cc + "/turn-designation",
                body("designated", false), world.token());
        assertThat(boardRow(world, cc).get("turnOrder")).as("取消指定后不再参与").isNull();
    }

    /** 用户 2026-12-19：NPC 与玩家在不同地图 → NPC 不参与（即使同属已解锁章节）。 */
    @Test
    void npcOnDifferentMapThanPlayerDoesNotJoin() {
        World world = newWorld("npc-other-map");
        advanceTo(world, 2);
        String player = newPlayerCard(world.token(), "第一章玩家");
        String playerCc = campaignCharacter(world, player, null);
        place(player, world.mapId(1), 0, 0);
        String npc = newNpcCard(world.token(), "第二章NPC");
        String cc = campaignCharacter(world, npc, null);
        place(npc, world.mapId(2), 0, 0);

        data(settle(world));

        assertThat(boardRow(world, playerCc).get("turnOrder")).as("玩家参与").isNotNull();
        assertThat(boardRow(world, cc).get("turnOrder")).as("NPC 所在图没有玩家 → 不参与").isNull();
        assertThat(data(get(boardPath(world), world.token())).get("currentActorCampaignCharacterId"))
                .as("当前行动者是玩家").isEqualTo(playerCc);
    }

    /** 用户 2026-12-19：指定端点的权限 / 入参 / 目标类别边界。 */
    @Test
    void turnDesignationEndpointGuards() {
        World world = newWorld("designation-guard");
        advanceTo(world, 2);
        String npc = newNpcCard(world.token(), "被指定的NPC");
        String npcCc = campaignCharacter(world, npc, null);
        String player = newPlayerCard(world.token(), "被指定的玩家卡");
        String playerCc = campaignCharacter(world, player, null);
        String path = "/api/campaigns/" + world.campaignId() + "/characters/" + npcCc + "/turn-designation";

        assertCode(post(path, body("designated", "yes"), world.token()), HttpStatus.BAD_REQUEST,
                ErrorCode.PARAM_INVALID);
        assertCode(post("/api/campaigns/" + world.campaignId() + "/characters/" + playerCc
                + "/turn-designation", body("designated", true), world.token()), HttpStatus.BAD_REQUEST,
                ErrorCode.PARAM_INVALID);

        String playerToken = createUserAndLogin("it_b125_pl_" + suffix, "PLAYER");
        assertCode(post(path, body("designated", true), playerToken), HttpStatus.FORBIDDEN,
                ErrorCode.FORBIDDEN);

        String otherShop = createShopAndLogin("it_b125_other_" + suffix);
        assertCode(post(path, body("designated", true), otherShop), HttpStatus.FORBIDDEN,
                ErrorCode.NOT_OWNER);
    }

    /**
     * §118 R2：NPC 位置在第 3 章图（进度只到第 2 章 → 未解锁）→ **不参与行动排序**。
     *
     * 「开始战役」仍给全场在用卡排 1..N（顺序是排一次的快照），但**轮转**只认参与者的位置：
     * 桌面把这枚 NPC 的 turnOrder 显示为空，当前行动者也轮不到它。
     */
    @Test
    void npcOnLockedChapterMapIsExcludedFromTurnOrder() {
        World world = newWorld("npc-locked");
        advanceTo(world, 2);
        String npc = newNpcCard(world.token(), "未解锁章NPC");
        String cc = campaignCharacter(world, npc, null);
        // 第 3 章建图但进度没到 → 该图属于未解锁章节
        String futureMap = newMap(world.token(), world.chapterId(3), "未解锁章地图", 3, 3);
        place(npc, futureMap, 0, 0);

        ResponseEntity<Map> resp = settle(world);

        assertThat(resp.getStatusCode()).as("顺序照常排出（候选集不按位置过滤）").isEqualTo(HttpStatus.OK);
        assertThat(turnOrderOf(cc)).as("库里仍有顺序号（快照）").isEqualTo(1);
        assertThat(boardRow(world, cc).get("turnOrder")).as("但桌面不把它算进本轮 → 不展示顺序").isNull();
        assertThat(data(get(boardPath(world), world.token())).get("currentActorCampaignCharacterId"))
                .as("当前行动者也轮不到它").isNull();
    }

    /** §118 R3（读侧动态）：NPC 之后走进已解锁章节图 → 不重排也会进入轮转。 */
    @Test
    void npcJoinsTurnOrderDynamicallyWhenMovingOntoUnlockedMap() {
        World world = newWorld("npc-dyn");
        advanceTo(world, 2);
        String player = newPlayerCard(world.token(), "先手玩家");
        String playerCc = campaignCharacter(world, player, null);
        // （批次 153 / 契约 §144.1）：玩家卡也要有确切位置才参与排序
        place(player, world.mapId(1), 0, 1);
        String npc = newNpcCard(world.token(), "后到NPC");
        String npcCc = campaignCharacter(world, npc, null);
        // 一开始 NPC 站在未解锁的第 3 章图 → 只有玩家参与
        String futureMap = newMap(world.token(), world.chapterId(3), "未解锁章地图", 3, 3);
        place(npc, futureMap, 0, 0);
        data(settle(world));
        assertThat(boardRow(world, npcCc).get("turnOrder")).as("未解锁章 → 不进本轮").isNull();
        assertThat(data(get(boardPath(world), world.token())).get("currentActorCampaignCharacterId"))
                .as("当前行动者只有玩家").isEqualTo(playerCc);

        // 把 NPC 挪到第 1 章图（已解锁），不重排顺序
        jdbc.update("update public.t_character_position set map_id = ?, row_no = 0, col_no = 2"
                + " where character_id = ?", world.mapId(1), npc);

        Map<String, Object> board = data(get(boardPath(world), world.token()));
        assertThat(board.get("currentActorCampaignCharacterId")).as("当前行动者仍是玩家（顺序未重排）")
                .isEqualTo(playerCc);
        // 玩家结束回合 → 轮到 NPC（它已参与，但 turn_order 为空 → 排在有值者之后，仍可行动）
        post("/api/campaigns/" + world.campaignId() + "/actions",
                body("actionType", "END_TURN", "actorCampaignCharacterId", playerCc), world.token());
        Map<String, Object> after = data(get(boardPath(world), world.token()));
        assertThat(after.get("currentActorCampaignCharacterId"))
                .as("（批次 125 §118 R3）走进已解锁章节图的 NPC 自动加入轮转").isEqualTo(npcCc);
    }

    // ==================== R4 章节地图可见性 ====================

    /** §118 R4：玩家**不能**查看未解锁章节的地图（`40952`），但可以回看已解锁的旧章。 */
    @Test
    void playerCannotViewLockedChapterMap() {
        World world = newWorld("player-chapter");
        advanceTo(world, 2);
        String playerToken = createUserAndLogin("it_b125_pl_" + suffix, "PLAYER");
        addMember(world, playerToken);

        assertThat(get(boardPath(world) + "?chapterNo=2", playerToken).getStatusCode())
                .as("已解锁章节可看").isEqualTo(HttpStatus.OK);
        assertThat(get(boardPath(world) + "?chapterNo=1", playerToken).getStatusCode())
                .as("已解锁旧章可回看").isEqualTo(HttpStatus.OK);
        assertCode(get(boardPath(world) + "?chapterNo=3", playerToken),
                HttpStatus.CONFLICT, ErrorCode.CHAPTER_NOT_SWITCHABLE);
    }

    /** §118 R4：店家可以查看任意已解锁章节（1..进度章）。 */
    @Test
    void shopCanViewEveryUnlockedChapterMap() {
        World world = newWorld("shop-chapter");
        advanceTo(world, 2);

        assertThat(get(boardPath(world) + "?chapterNo=1", world.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get(boardPath(world) + "?chapterNo=2", world.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertCode(get(boardPath(world) + "?chapterNo=3", world.token()),
                HttpStatus.CONFLICT, ErrorCode.CHAPTER_NOT_SWITCHABLE);
    }

    // ==================== 夹具 ====================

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
    }

    /** 店家 + 3 章剧本（第 3 章不建图）+ 战役 + 第 1 章 3×3 图 + 第 2 章 2×2 图。 */
    private World newWorld(String label) {
        String token = createShopAndLogin("it_b125_shop_" + label + "_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "批次125范围剧本_" + label + "_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapter1 = newChapter(token, scenarioId, 1, "第一章");
        String chapter2 = newChapter(token, scenarioId, 2, "第二章");
        String chapter3 = newChapter(token, scenarioId, 3, "第三章");
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "批次125范围书架_" + label + "_" + suffix), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        // （批次 159 冻结口径）先建地图、再建战役：建战役冻结全部已发布章节的地图镜像；
        // 第 3 章刻意不建图（测试里再补的「未解锁章地图」也不会进战役，正好用于负控）。
        String map1 = newMap(token, chapter1, "批次125第一章图", 3, 3);
        String map2 = newMap(token, chapter2, "批次125第二章图", 2, 2);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "批次125范围团_" + label + "_" + suffix, "scenarioId", scenarioId), token))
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

    private String newMap(String token, String chapterId, String name, int rowCount, int colCount) {
        ResponseEntity<Map> resp = post("/api/maps", body(
                "chapterId", chapterId, "mapName", name + "_" + suffix,
                "rowCount", rowCount, "colCount", colCount, "mapType", "OUTDOOR"), token);
        assertThat(resp.getStatusCode()).as("建图应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapId").toString();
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

    /** 推进进度章节（真实端点，不直接改列）。 */
    private void advanceTo(World world, int no) {
        startCampaign(world);
        ResponseEntity<Map> advanced = put("/api/campaigns/" + world.campaignId() + "/current-chapter",
                body("chapterNo", no), world.token());
        assertThat(advanced.getStatusCode()).as("推进到第 %s 章应当成功：%s", no, advanced.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    private void addMember(World world, String memberToken) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/members",
                body("userId", userIdOf(memberToken)), world.token());
        assertThat(resp.getStatusCode()).as("拉人应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    private String newPlayerCard(String playerToken, String name) {
        String characterId = data(post("/api/characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1),
                playerToken)).get("characterId").toString();
        post("/api/characters/" + characterId + "/enable", null, playerToken);
        return characterId;
    }

    /** 战役角色卡（直插库：仍没有它的写接口）。 */
    private String campaignCharacter(World world, String characterId, Integer turnOrder) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " turn_order, created_at, updated_at) values (?, ?, ?, 'ACTIVE', 'FIGHTABLE', ?, ?, ?)",
                id, world.campaignId(), characterId, turnOrder, now, now);
        return id;
    }

    private void place(String characterId, String mapId, int rowNo, int colNo) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo, now, now);
    }

    private String settlePath(World world) {
        return "/api/campaigns/" + world.campaignId() + "/initiative";
    }

    private ResponseEntity<Map> settle(World world) {
        return post(settlePath(world), null, world.token());
    }

    private String boardPath(World world) {
        return "/api/campaigns/" + world.campaignId() + "/board";
    }

    private Map<String, Object> boardRow(World world, String campaignCharacterId) {
        Map<String, Object> board = data(get(boardPath(world), world.token()));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) board.get("characters");
        return rows.stream().filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow(() -> new AssertionError("桌面角色里没有 " + campaignCharacterId));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> order(Map<String, Object> view) {
        Object order = view.get("order");
        assertThat(order).as("响应里应当有 order 数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) order;
    }

    private List<String> orderIds(Map<String, Object> view) {
        return order(view).stream().map(row -> row.get("campaignCharacterId").toString()).toList();
    }

    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private Integer turnOrderOf(String campaignCharacterId) {
        return jdbc.queryForObject(
                "select turn_order from public.t_campaign_character where campaign_character_id = ?",
                Integer.class, campaignCharacterId);
    }

    /** 业务码断言（与各批次同名辅助同口径）。 */
    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().get("code")).as("业务码（body=%s）", resp.getBody())
                .isEqualTo(code.code());
    }
}

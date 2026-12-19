package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （批次 153 / 契约 §144）**角色落位**：在战役中的角色必须有确切地图位置；
 * 「开始战役」遇到没落位的角色要拒绝；「新角色落位」只收第一次落位、
 * 不扣体力、参与排序从下一个回合开始；成员回归时恢复他此前的玩家卡。
 *
 * # 每个用例保护哪一条
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 有未落位角色时「开始战役」40970，且一行都不写 | §144.1 / §144.3 |
 * | 补上位置后才能开始战役 | §144.3 |
 * | 未落位角色即使有 turn_order 也不参与（不是当前行动者、桌面 turnOrder 为空） | §144.2 |
 * | 新角色落位：200、写 ON_MAP、不扣体力、当期不参与、下一回合补号参与 | §144.2 / §144.4 |
 * | 已经落位过 → 40971 | §144.2 |
 * | 玩家调 → 40300；别店店家 → 40302 | §144.2 |
 * | 章节越界 / 目标格越界 → 40952 / 40003 | §144.2 |
 * | 固定物建筑同样可以用「新角色落位」 | §144.1 |
 * | 移出成员再拉回 → 玩家卡恢复在用（角色栏里又能看到） | §144.6 |
 *
 * # 夹具纪律
 *
 * 战役先「开始一场」推到 ONGOING；战役角色卡与位置行直接落库（地图 / 卡仍走真实接口）。
 * 期望值按口径自己算，不抄实现输出。
 */
class Batch153PlacementFlowTest extends AbstractCampaignActionTest {

    // ==================== 1. 「开始战役」的落位闸门（40970） ====================

    @Test
    void settleRejectsWhenAnActiveCharacterHasNoPosition() {
        World world = newWorld(4, 4);
        startCampaign(world);
        String npc = newNpc(world.token(), "没落位NPC");
        String cc = campaignCharacter(world, npc);

        ResponseEntity<Map> resp = post(initiativePath(world), null, world.token());

        expectCode(resp, HttpStatus.CONFLICT, ErrorCode.CAMPAIGN_CHARACTER_POSITION_REQUIRED);
        assertThat(resp.getBody().get("message").toString())
                .as("文案要点名缺口角色并指引「新角色落位」")
                .contains("没落位NPC").contains("新角色落位");
        assertThat(turnOrderOf(cc)).as("被拒时 turn_order 一个都不写").isNull();

        place(npc, world.mapId(), 0, 0);
        assertThat(post(initiativePath(world), null, world.token()).getStatusCode())
                .as("落位之后开始战役应当成功").isEqualTo(HttpStatus.OK);
        assertThat(turnOrderOf(cc)).isEqualTo(1);
    }

    @Test
    void settleRejectsWhenOnlyAPlayerCardMissesPosition() {
        World world = newWorld(4, 4);
        startCampaign(world);
        String playerToken = createUserAndLogin("it_b153_np_" + suffix, Roles.PLAYER);
        addMemberOk(world, playerToken);
        String card = newPlayerCard(playerToken, "没落位玩家卡");
        String cc = campaignCharacter(world, card);

        expectCode(post(initiativePath(world), null, world.token()),
                HttpStatus.CONFLICT, ErrorCode.CAMPAIGN_CHARACTER_POSITION_REQUIRED);
        assertThat(turnOrderOf(cc)).isNull();
    }

    // ==================== 2. 未落位 → 不参与行动排序 ====================

    @Test
    void positionlessCharacterNeverBecomesCurrentActorEvenWithTurnOrder() {
        World world = newWorld(4, 4);
        startCampaign(world);
        String npc = newNpc(world.token(), "幽灵顺序NPC");
        String cc = campaignCharacter(world, npc);
        setTurnOrder(cc, 1);

        Map<String, Object> board = data(get(boardPath(world), world.token()));

        assertThat(board.get("currentActorCampaignCharacterId"))
                .as("没有位置 → 不参与排序 → 不是当前行动者").isNull();
        assertThat(boardCharacter(board, cc).get("turnOrder"))
                .as("桌面把不参与者的行动顺序显示为空").isNull();
    }

    // ==================== 3. 新角色落位（§144.2 / §144.4） ====================

    @Test
    void placeCharacterPutsNewJoinerOnMapForFreeAndItJoinsNextRound() {
        World world = newWorld(4, 4);
        startCampaign(world);
        String first = newNpc(world.token(), "先行动者");
        String firstCc = campaignCharacter(world, first);
        place(first, world.mapId(), 0, 0);
        settleInitiative(world);

        String joiner = newNpc(world.token(), "刚加入NPC");
        String joinerCc = addCard(world, joiner);
        int staminaBefore = staminaOf(joiner);

        ResponseEntity<Map> placed = post(placePath(world),
                body("campaignCharacterId", joinerCc, "chapterNo", 1, "rowNo", 2, "colNo", 2),
                world.token());

        assertThat(placed.getStatusCode()).as("落位应当成功：%s", placed.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> view = data(placed);
        assertThat(view.get("campaignCharacterId")).isEqualTo(joinerCc);
        assertThat(view.get("chapterNo")).isEqualTo(1);
        assertThat(view.get("rowNo")).isEqualTo(2);
        assertThat(view.get("colNo")).isEqualTo(2);
        assertThat(view.get("participatesFromRoundNo"))
                .as("战役已开始 → 从下一个回合参与").isEqualTo(((Number) view.get("roundNo")).intValue() + 1);
        assertThat(turnOrderOf(joinerCc)).as("当期不写顺序号").isNull();
        assertThat(staminaOf(joiner)).as("落位是主持人的安排，不扣体力").isEqualTo(staminaBefore);
        assertThat(onMapCount(joiner)).isEqualTo(1);

        Map<String, Object> board = data(get(boardPath(world), world.token()));
        Map<String, Object> joinerRow = boardCharacter(board, joinerCc);
        assertThat(joinerRow.get("rowNo")).isEqualTo(2);
        assertThat(joinerRow.get("colNo")).isEqualTo(2);
        assertThat(joinerRow.get("mapChapterNo")).as("桌面要知道它在第几章（跳图用）").isEqualTo(1);
        assertThat(board.get("currentActorCampaignCharacterId"))
                .as("放置当回合仍轮到原来那位").isEqualTo(firstCc);

        endTurnAction(world, body("actionType", "END_TURN", "actorCampaignCharacterId", firstCc));
        assertThat(turnOrderOf(joinerCc)).as("下一个回合开始时补上顺序号").isEqualTo(2);
        // 新回合从顺序号 1 的那位重新开始，所以当前行动者仍是 firstCc；
        // 它结束回合之后就该轮到新加入的角色——这就是「下一个回合开始参与」的可观察结果。
        assertThat(data(get(boardPath(world), world.token())).get("currentActorCampaignCharacterId"))
                .as("新回合仍从顺序号 1 开始").isEqualTo(firstCc);
        endTurnAction(world, body("actionType", "END_TURN", "actorCampaignCharacterId", firstCc));
        assertThat(data(get(boardPath(world), world.token())).get("currentActorCampaignCharacterId"))
                .as("从下一个回合开始参与行动排序").isEqualTo(joinerCc);
    }

    @Test
    void placeCharacterRejectsCharacterThatIsAlreadyOnMap() {
        World world = newWorld(4, 4);
        startCampaign(world);
        String npc = newNpc(world.token(), "已在图NPC");
        String cc = campaignCharacter(world, npc);
        place(npc, world.mapId(), 0, 0);

        expectCode(post(placePath(world),
                        body("campaignCharacterId", cc, "chapterNo", 1, "rowNo", 1, "colNo", 1), world.token()),
                HttpStatus.CONFLICT, ErrorCode.CAMPAIGN_CHARACTER_ALREADY_PLACED);
    }

    @Test
    void placeCharacterIsShopOnlyAndRejectsOtherShop() {
        World world = newWorld(4, 4);
        startCampaign(world);
        String npc = newNpc(world.token(), "权限NPC");
        String cc = campaignCharacter(world, npc);

        String playerToken = createUserAndLogin("it_b153_perm_" + suffix, Roles.PLAYER);
        addMemberOk(world, playerToken);
        expectCode(post(placePath(world),
                        body("campaignCharacterId", cc, "chapterNo", 1, "rowNo", 0, "colNo", 1), playerToken),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);

        String otherShop = createShopAndLogin("it_b153_shop2_" + suffix);
        expectCode(post(placePath(world),
                        body("campaignCharacterId", cc, "chapterNo", 1, "rowNo", 0, "colNo", 1), otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
    }

    @Test
    void placeCharacterValidatesChapterAndCell() {
        World world = newWorld(4, 4);
        startCampaign(world);
        String npc = newNpc(world.token(), "章节NPC");
        String cc = campaignCharacter(world, npc);

        expectCode(post(placePath(world),
                        body("campaignCharacterId", cc, "chapterNo", 2, "rowNo", 0, "colNo", 0), world.token()),
                HttpStatus.CONFLICT, ErrorCode.CHAPTER_NOT_SWITCHABLE);
        expectCode(post(placePath(world),
                        body("campaignCharacterId", cc, "chapterNo", 1, "rowNo", 99, "colNo", 99), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.CELL_COORD_OUT_OF_RANGE);
        assertThat(onMapCount(npc)).as("失败的落位一行都不写").isZero();
    }

    @Test
    void placeCharacterAcceptsFixedBuilding() {
        World world = newWorld(4, 4);
        startCampaign(world);
        String building = newFixedBuildingCard(world.token(), "新路障");
        String cc = addCard(world, building);

        ResponseEntity<Map> placed = post(placePath(world),
                body("campaignCharacterId", cc, "chapterNo", 1, "rowNo", 3, "colNo", 3), world.token());

        assertThat(placed.getStatusCode()).as("固定物建筑也要能落位：%s", placed.getBody())
                .isEqualTo(HttpStatus.OK);
        // 固定物建筑每次「引入」都新建一个实例（契约 §137），落的是实例的 character_id
        assertThat(onMapCount(characterIdOf(cc))).isEqualTo(1);
        assertThat(boardCharacter(data(get(boardPath(world), world.token())), cc).get("mapChapterNo"))
                .isEqualTo(1);
    }

    /**
     * 范围边界（批次 158）：**「新角色落位」仍保留建筑出入口校验**（`40909`）。
     *
     * <p>用户"地图编辑放 NPC 不受出入口限制"只管 `PUT /api/characters/{id}/position`；
     * 这条路径走 {@code placeForCampaignWithoutStamina}，判定一名不差（与战役层 MOVE 同口径）。
     * 同一条用例顺带证明从出入口落位是通的——只验前者的话，"整条路径被跳过"也能通过。
     */
    @Test
    void placeCharacterStillChecksBuildingEntrances() {
        World world = newWorld(4, 4);
        startCampaign(world);
        // 4×4 图上摆一栋楼：形状 2×1 —— 落位原点 (1,1)：那里是普通格，右侧 (1,2) 是出入口
        String building = newBuilding(world.token(), "落位用的楼",
                List.of(shapeCell(0, 0, 0), shapeCell(0, 1, 1)));
        placeBuilding(world.token(), world.mapId(), building, 1, 1);

        String joiner = newNpc(world.token(), "受出入口限制的NPC");
        String cc = addCard(world, joiner);

        // ① 放到建筑内**非入口格** → 40909，且不留位置行
        ResponseEntity<Map> rejected = post(placePath(world),
                body("campaignCharacterId", cc, "chapterNo", 1, "rowNo", 1, "colNo", 1), world.token());
        expectCode(rejected, HttpStatus.CONFLICT, ErrorCode.OUTSIDE_CANNOT_WALK_BUILDING);
        assertThat(onMapCount(joiner)).as("被拒的落位不留位置行").isZero();

        // ② 从出入口格落位 → 成功
        ResponseEntity<Map> entered = post(placePath(world),
                body("campaignCharacterId", cc, "chapterNo", 1, "rowNo", 1, "colNo", 2), world.token());
        assertThat(entered.getStatusCode()).as("从出入口落位应当成功：%s", entered.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(onMapCount(joiner)).isEqualTo(1);
    }

    // ==================== 4. 成员回归恢复玩家卡（§144.6） ====================

    @Test
    void rejoinRestoresPlayerCardsThatWereDeactivatedOnLeave() {
        World world = newWorld(4, 4);
        startCampaign(world);
        String playerToken = createUserAndLogin("it_b153_re_" + suffix, Roles.PLAYER);
        String memberId = addMemberOk(world, playerToken);
        String card = newPlayerCard(playerToken, "回归玩家卡");
        // 用户 2026-12-19：玩家不能自助放卡，由店家拉卡
        String cc = addCardAs(world, card, world.token());
        place(card, world.mapId(), 0, 0);

        post("/api/campaigns/" + world.campaignId() + "/members/" + memberId + "/remove", null, world.token());
        assertThat(statusOf(cc)).as("移出成员 → R10 把他的玩家卡停用").isEqualTo("INACTIVE");
        assertThat(characterIdsOnBoard(world))
                .as("停用的卡不在桌面角色栏里").doesNotContain(cc);

        ResponseEntity<Map> rejoined = post("/api/campaigns/" + world.campaignId() + "/members",
                body("userId", userIdOf(playerToken)), world.token());

        assertThat(rejoined.getStatusCode()).as("重新拉回应当成功：%s", rejoined.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(statusOf(cc)).as("拉回 → 玩家卡恢复在用").isEqualTo("ACTIVE");
        assertThat(characterIdsOnBoard(world)).as("角色栏里又能看到这张卡").contains(cc);
    }

    // ==================== 夹具 ====================

    private String initiativePath(World world) {
        return "/api/campaigns/" + world.campaignId() + "/initiative";
    }

    private String placePath(World world) {
        return "/api/campaigns/" + world.campaignId() + "/actions/place-character";
    }

    /** 建筑形状里的一个格（默认 GRASS / 可通行 / cost 1，只区分是否出入口）。 */
    private Map<String, Object> shapeCell(int rowNo, int colNo, int isEntrance) {
        return Map.of("rowNo", rowNo, "colNo", colNo, "cellType", MapCellTypes.GRASS,
                "passable", 1, "moveCost", 1, "isEntrance", isEntrance);
    }

    private String newBuilding(String token, String label, List<Map<String, Object>> cells) {
        ResponseEntity<Map> resp = post("/api/buildings", body(
                "buildingName", label + "_" + suffix,
                "buildingDesc", "新角色落位的出入口边界用例",
                "destructible", 1,
                "cells", cells), token);
        assertThat(resp.getStatusCode()).as("建建筑应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buildingId").toString();
    }

    private void placeBuilding(String token, String mapId, String buildingId, int originRow, int originCol) {
        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings",
                body("buildingId", buildingId, "originRow", originRow, "originCol", originCol), token);
        assertThat(resp.getStatusCode()).as("落位应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String boardPath(World world) {
        return "/api/campaigns/" + world.campaignId() + "/board";
    }

    private void endTurnAction(World world, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/actions",
                body, world.token());
        assertThat(resp.getStatusCode()).as("行动应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String addMemberOk(World world, String playerToken) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/members",
                body("userId", userIdOf(playerToken)), world.token());
        assertThat(resp.getStatusCode()).as("拉人应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("memberId").toString();
    }

    private String addCardAs(World world, String characterId, String token) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/characters",
                body("characterId", characterId), token);
        assertThat(resp.getStatusCode()).as("拉卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignCharacterId").toString();
    }

    /** 桌面角色栏（board.characters[]）里的战役角色卡 ID——桌面只返回在用的卡。 */
    @SuppressWarnings("unchecked")
    private List<String> characterIdsOnBoard(World world) {
        return ((List<Map<String, Object>>) data(get(boardPath(world), world.token())).get("characters"))
                .stream().map(row -> row.get("campaignCharacterId").toString()).toList();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> boardCharacter(Map<String, Object> board, String campaignCharacterId) {
        return ((List<Map<String, Object>>) board.get("characters")).stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow(() -> new AssertionError("桌面角色里没有 " + campaignCharacterId));
    }

    private String statusOf(String campaignCharacterId) {
        return jdbc.queryForObject("select status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    private String characterIdOf(String campaignCharacterId) {
        return jdbc.queryForObject("select character_id from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    private int onMapCount(String characterId) {
        Integer count = jdbc.queryForObject("select count(*) from public.t_character_position"
                + " where character_id = ? and status = 'ON_MAP'", Integer.class, characterId);
        return count == null ? 0 : count;
    }

    private int staminaOf(String characterId) {
        Integer value = jdbc.queryForObject("select coalesce(stamina_point, 0) from public.t_character"
                + " where character_id = ?", Integer.class, characterId);
        return value == null ? 0 : value;
    }

    private void expectCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }
}

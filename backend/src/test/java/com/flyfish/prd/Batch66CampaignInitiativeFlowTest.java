package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （契约 §1.1 / §1.2 / §1.4）：战役级「结算行动顺序」端点
 * `POST /api/campaigns/{campaignId}/initiative` 的端到端测试。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 正路 | §1.2 排序键：3 张卡敏捷不同 → 敏捷大者优先；`turn_order = 1..N` 落库（`updated_at` 同事务写）；当前行动者 = 第一；`/board` 同值 |
 * | 必然先手 | §1.2 第 1 键：低敏捷但持「必然先手」天赋 → 排第一；持有行失效 → 回到逐项比较 |
 * | 可重复调用 | §1.1：改属性后重调 → 200 且覆盖为新顺序（不报「已结算」） |
 * | 负控 | §1.1 判定顺序 1~5：`40411` / 玩家 `40300` / 别店店家 `40302` / 非 `ONGOING` `40902` / 无在用角色卡 `40902` |
 * | 确定性 | §1.2 第 3 键：五项全同 → 顺序固定（`created_at` → `campaign_character_id`），重调仍同序 |
 *
 * # 夹具纪律
 *
 * 战役先「开始一场」（`POST /sessions` + `POST /sessions/{id}/start`）推到 `ONGOING`；
 * 战役角色卡与角色数值**直接落库**（本批仍没有战役角色卡的写接口），它们是前置状态、不是被测行为。
 * 期望值全部由本用例按 §1.2 的排序键**自己算**，不抄实现的输出——实现一旦偏离就会红。
 */
class Batch66CampaignInitiativeFlowTest extends AbstractApiTest {

    // ==================== 正路（契约 §1.2） ====================

    /**
     * 契约 §1.2 正路：3 张卡敏捷不同 → 200、`order` 顺序正确、`turn_order = 1..3`、
     * 当前行动者 = 第一、`/board` 的 `currentActorCampaignCharacterId` 同值。
     *
     * `created_at` 故意设在 2020 年：这样「`updated_at` 被同一事务写」可以用
     * `updated_at > created_at` 观察（不是靠微秒级时间戳比较）。
     */
    @Test
    void settleWritesTurnOrderAndBoardAgrees() {
        World world = newWorld("main");
        startCampaign(world);
        String agile = newNpcCard(world.token(), "敏捷最高");
        String middle = newNpcCard(world.token(), "敏捷居中");
        String slow = newNpcCard(world.token(), "敏捷最低");
        // 敏捷 7 / 5 / 3；其余四项全 0（让期望顺序只由敏捷决定）
        setCharacter(agile, 7, 0, 0, 0, 0);
        setCharacter(middle, 5, 0, 0, 0, 0);
        setCharacter(slow, 3, 0, 0, 0, 0);
        LocalDateTime createdAt = LocalDateTime.of(2020, 1, 1, 0, 0);
        String agileCc = campaignCharacterAt(world, agile, null, createdAt);
        String middleCc = campaignCharacterAt(world, middle, null, createdAt);
        String slowCc = campaignCharacterAt(world, slow, null, createdAt);

        Map<String, Object> view = data(settle(world));

        assertThat(view.get("campaignId")).isEqualTo(world.campaignId());
        assertThat(view.get("roundNo")).isEqualTo(1);
        assertThat(orderIds(view)).as("敏捷 7 → 5 → 3").containsExactly(agileCc, middleCc, slowCc);
        assertThat(orderTurnOrders(view)).containsExactly(1, 2, 3);
        assertThat(orderNames(view)).containsExactly(
                "敏捷最高_" + suffix, "敏捷居中_" + suffix, "敏捷最低_" + suffix);
        assertThat(view.get("currentActorCampaignCharacterId"))
                .as("当前行动者 = 排第一的人").isEqualTo(agileCc);

        // DB：turn_order = 1..3，updated_at 被同一事务写（created_at 是 2020 年，所以这个判据可靠）
        assertThat(turnOrderOf(agileCc)).isEqualTo(1);
        assertThat(turnOrderOf(middleCc)).isEqualTo(2);
        assertThat(turnOrderOf(slowCc)).isEqualTo(3);
        assertThat(updatedAtAfterCreatedAt(agileCc)).as("updated_at 同事务写").isTrue();
        assertThat(updatedAtAfterCreatedAt(middleCc)).isTrue();
        assertThat(updatedAtAfterCreatedAt(slowCc)).isTrue();

        // /board 的当前行动者与响应同值（同源：currentActorCampaignCharacterId）
        Map<String, Object> board = data(get(boardPath(world), world.token()));
        assertThat(board.get("currentActorCampaignCharacterId")).isEqualTo(agileCc);
        assertThat(board.get("roundNo")).isEqualTo(1);
    }

    // ==================== 必然先手（契约 §1.2 第 1 键） ====================

    /**
     * 契约 §1.2 第 1 键：低敏捷但持「必然先手」天赋 → 排第一；组内仍是敏捷大者优先。
     *
     * 同时做一条**负控**：把持有行改成 `INVALID` 后重算，必然先手不再成立，顺序回到逐项比较
     * （敏捷 9 → 5 → 1）——证明「排第一」的原因是那条天赋，不是夹具碰巧。
     */
    @Test
    void guaranteedFirstStrikeTalentMovesLowAgilityCardFirst() {
        World world = newWorld("strike");
        startCampaign(world);
        String slow = newNpcCard(world.token(), "低敏捷先手");
        String agile = newNpcCard(world.token(), "高敏捷");
        String middle = newNpcCard(world.token(), "中敏捷");
        setCharacter(slow, 1, 0, 0, 0, 0);
        setCharacter(agile, 9, 0, 0, 0, 0);
        setCharacter(middle, 5, 0, 0, 0, 0);
        String slowCc = campaignCharacter(world, slow, null);
        String agileCc = campaignCharacter(world, agile, null);
        String middleCc = campaignCharacter(world, middle, null);
        String talentId = newTalentDefinition(1, "ENABLED");
        grantTalent(slow, talentId, "EFFECTIVE");

        Map<String, Object> view = data(settle(world));

        assertThat(orderIds(view)).as("必然先手整组在前，组内敏捷大者优先")
                .containsExactly(slowCc, agileCc, middleCc);
        assertThat(view.get("currentActorCampaignCharacterId")).isEqualTo(slowCc);
        assertThat(turnOrderOf(slowCc)).isEqualTo(1);
        assertThat(turnOrderOf(agileCc)).isEqualTo(2);
        assertThat(turnOrderOf(middleCc)).isEqualTo(3);

        // 负控：持有行失效 → 必然先手不成立，回到逐项比较
        setTalentHoldStatus(slow, talentId, "INVALID");
        Map<String, Object> again = data(settle(world));
        assertThat(orderIds(again)).as("失效后回到敏捷大者优先").containsExactly(agileCc, middleCc, slowCc);
        assertThat(turnOrderOf(slowCc)).isEqualTo(3);
    }

    // ==================== 可重复调用（契约 §1.1） ====================

    /**
     * 契约 §1.1：**可以重复调用**——每次重算并覆盖 `turn_order`，不报错。
     *
     * 期望由用例自己算：初始敏捷 1 vs 2 → [b, a]；把 a 改成 9 → [a, b]，且 DB 覆盖为 1 / 2。
     */
    @Test
    void settleCanBeRepeatedAndOverwritesTurnOrder() {
        World world = newWorld("repeat");
        startCampaign(world);
        String first = newNpcCard(world.token(), "后改敏捷");
        String second = newNpcCard(world.token(), "原敏捷更高");
        setCharacter(first, 1, 0, 0, 0, 0);
        setCharacter(second, 2, 0, 0, 0, 0);
        String firstCc = campaignCharacter(world, first, null);
        String secondCc = campaignCharacter(world, second, null);

        Map<String, Object> before = data(settle(world));
        assertThat(orderIds(before)).containsExactly(secondCc, firstCc);
        assertThat(turnOrderOf(firstCc)).isEqualTo(2);
        assertThat(turnOrderOf(secondCc)).isEqualTo(1);

        // 改属性后重调：覆盖而不是「已结算 → 40902」
        setCharacter(first, 9, 0, 0, 0, 0);
        Map<String, Object> after = data(settle(world));
        assertThat(orderIds(after)).as("重算覆盖为新顺序").containsExactly(firstCc, secondCc);
        assertThat(after.get("currentActorCampaignCharacterId")).isEqualTo(firstCc);
        assertThat(turnOrderOf(firstCc)).isEqualTo(1);
        assertThat(turnOrderOf(secondCc)).isEqualTo(2);
    }

    // ==================== 负控（契约 §1.1 判定顺序 1~5） ====================

    /**
     * 契约 §1.1 判定顺序逐条：`40411` → 玩家 `40300` / 别店店家 `40302` / 匿名 `401`
     * → 非 `ONGOING` `40902`（筹备中 + 已完结）→ 无在用角色卡 `40902`。
     *
     * 被拒的调用一律**不写库**：`turn_order` 保持 `null`（同一事务的负控）。
     */
    @Test
    void negativeControlsFollowTheContractOrder() {
        // ① 40411：战役不存在
        World world = newWorld("main");
        startCampaign(world);
        String card = newNpcCard(world.token(), "权限角色");
        String cc = campaignCharacter(world, card, null);
        assertCode(post("/api/campaigns/it_b66_missing_" + suffix + "/initiative", null, world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);

        // ② 玩家 → 40300（Controller 的 Roles.SHOP_OR_ADMIN）；别店店家 → 40302；匿名 → 401
        String player = createUserAndLogin("it_b66_player_" + suffix, Roles.PLAYER);
        String otherShop = createShopAndLogin("it_b66_other_" + suffix);
        assertCode(post(settlePath(world), null, player), HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertCode(post(settlePath(world), null, otherShop), HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(post(settlePath(world), null, null), HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        assertThat(turnOrderOf(cc)).as("被拒不得写 turn_order").isNull();

        // ③ 非 ONGOING（筹备中）→ 40902
        World preparing = newWorld("preparing");
        String preparingCard = newNpcCard(preparing.token(), "筹备中角色");
        String preparingCc = campaignCharacter(preparing, preparingCard, null);
        assertCode(settle(preparing), HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertThat(turnOrderOf(preparingCc)).as("筹备中不写库").isNull();

        // ④ 终态（已完结）→ 40902
        assertThat(post("/api/campaigns/" + world.campaignId() + "/finish", null, world.token())
                .getStatusCode()).as("结束战役应当成功").isEqualTo(HttpStatus.OK);
        assertCode(settle(world), HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertThat(turnOrderOf(cc)).as("已完结不写库").isNull();

        // ⑤ 无在用角色卡 → 40902（文案「本战役没有在用的角色卡，无法结算行动顺序」）
        World noCardWorld = newWorld("nocards");
        startCampaign(noCardWorld);
        String inactiveCharacter = newNpcCard(noCardWorld.token(), "已停用角色");
        String inactiveCc = campaignCharacterWithStatus(noCardWorld, inactiveCharacter, "INACTIVE");
        ResponseEntity<Map> noCards = settle(noCardWorld);
        assertCode(noCards, HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertThat(String.valueOf(noCards.getBody().get("message")))
                .as("文案要指出「没有在用的角色卡」").contains("没有在用的角色卡");
        assertThat(turnOrderOf(inactiveCc)).as("停用卡不参与、也不写库").isNull();
    }

    // ==================== 确定性（契约 §1.2 第 3 键） ====================

    /**
     * 契约 §1.2 第 3 键：五项属性全同 → 顺序由 `created_at` → `campaign_character_id` 定死，
     * 重算可重放（两次调用得到同一顺序）。
     *
     * 期望值由用例自己算：两张 `created_at` 相同的卡按 id 升序，`created_at` 更晚的卡排最后。
     */
    @Test
    void tiesFallBackToCreatedAtThenCampaignCharacterId() {
        World world = newWorld("tie");
        startCampaign(world);
        String characterA = newNpcCard(world.token(), "同值甲");
        String characterB = newNpcCard(world.token(), "同值乙");
        String characterLate = newNpcCard(world.token(), "同值晚到");
        // 五项属性全 0（建卡接口不写数值列；两边都是 NULL → 有效属性 = 0）
        LocalDateTime base = LocalDateTime.of(2026, 1, 1, 0, 0);
        String first = campaignCharacterAt(world, characterA, null, base);
        String second = campaignCharacterAt(world, characterB, null, base);
        String late = campaignCharacterAt(world, characterLate, null, base.plusMinutes(1));

        List<String> expected = new ArrayList<>(List.of(first, second));
        Collections.sort(expected);
        expected.add(late);

        Map<String, Object> view = data(settle(world));
        assertThat(orderIds(view)).as("created_at 相同按 id 升序，最晚创建排最后")
                .containsExactlyElementsOf(expected);
        assertThat(jdbc.queryForObject(
                "select turn_order from public.t_campaign_character where campaign_character_id = ?",
                Integer.class, expected.get(0))).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select turn_order from public.t_campaign_character where campaign_character_id = ?",
                Integer.class, expected.get(2))).isEqualTo(3);

        // 重调仍同序（确定性：同一批参战者与属性 → 同一个顺序）
        assertThat(orderIds(data(settle(world)))).containsExactlyElementsOf(expected);
    }

    // ==================== 夹具 ====================

    /** 一套「店家 + 已发布已上架的 1 章剧本 + 战役 + 3×3 地图」。 */
    private record World(String token, String campaignId, String scenarioId,
                         String chapterId, String mapId) {
    }

    /**
     * 造一套「店家 + 已发布已上架的 1 章剧本 + 战役 + 3×3 地图」。
     *
     * `label` 进登录名与各资源名：同一个用例里要造多套夹具（负控要「筹备中」「无在用卡」
     * 各一套），而店家登录名是唯一的，不能都叫同一个名字。
     */
    private World newWorld(String label) {
        String token = createShopAndLogin("it_b66_shop_" + label + "_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "批次66行动顺序剧本_" + label + "_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "批次66行动顺序书架_" + label + "_" + suffix), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        // （批次 159 冻结口径）先建地图、再建战役：建战役冻结全部已发布章节的地图镜像。
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "批次66行动顺序地图_" + label + "_" + suffix,
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "批次66行动顺序团_" + label + "_" + suffix, "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        return new World(token, campaignId, scenarioId, chapterId, mapId);
    }

    /**
     * 把战役推到 `ONGOING`：建一场场次并「开始本场」——这是「筹备中 → 进行中」的唯一触发动作
     * （`CampaignService#startSession`），与换章夹具同一做法。
     */
    private void startCampaign(World world) {
        String sessionId = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();
        assertThat(post("/api/sessions/" + sessionId + "/start", null, world.token()).getStatusCode())
                .as("开始场次应当成功").isEqualTo(HttpStatus.OK);
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    private String campaignCharacter(World world, String characterId, Integer turnOrder) {
        return campaignCharacterAt(world, characterId, turnOrder, LocalDateTime.now());
    }

    /**
     * 战役角色卡（直接落库：本批仍没有它的写接口）；`createdAt` 显式给，排序兜底要它。
     *
     * `updated_at` 也落成 `createdAt`（「建好之后没更新过」）：这样正路用例可以拿
     * `updated_at > created_at` 观察「结算真的同事务写了 `updated_at`」。
     */
    private String campaignCharacterAt(World world, String characterId, Integer turnOrder,
                                       LocalDateTime createdAt) {
        // （批次 125 / 契约 §118）：NPC 只有「现在位置在已解锁章节地图上」才参与行动排序，
        // 所以夹具必须把卡放到第 1 章图上（该图的章节号 = 1 ≤ 当前进度章）。
        place(characterId, world.mapId(), 0, placedCount++);
        String id = newId("cc");
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " turn_order, turn_designated, created_at, updated_at)"
                        + " values (?, ?, ?, 'ACTIVE', 'FIGHTABLE', ?, 1, ?, ?)",
                id, world.campaignId(), characterId, turnOrder, createdAt, createdAt);
        return id;
    }

    /** 指定 `status` 的战役角色卡（负控「无在用角色卡」用 `INACTIVE`）。 */
    /** 把角色放到指定地图的一格（直插库：位置没有「开局摆放」之外的夹具需求）。 */
    private void place(String characterId, String mapId, int rowNo, int colNo) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo, now, now);
    }

    /** 夹具自增列号：同一张图上多个角色不重叠（桌面的占位判定会用到）。 */
    private int placedCount = 0;

    private String campaignCharacterWithStatus(World world, String characterId, String status) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " turn_order, created_at, updated_at) values (?, ?, ?, ?, 'FIGHTABLE', null, ?, ?)",
                id, world.campaignId(), characterId, status, now, now);
        return id;
    }

    /** 数值列（建卡接口刻意不收，见 §5.2 / §14.2）：只给五项属性，其余列不动。 */
    private void setCharacter(String characterId, int agility, int strength, int constitution,
                              int charm, int spirit) {
        jdbc.update("update public.t_character set agility = ?, strength = ?, constitution = ?,"
                        + " charm = ?, spirit = ?, updated_at = ? where character_id = ?",
                agility, strength, constitution, charm, spirit, LocalDateTime.now(), characterId);
    }

    // ---------- 「必然先手」天赋（直接落库造前置状态） ----------

    private String newTalentDefinition(int firstStrike, String status) {
        String talentId = newId("tal");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_talent"
                        + " (talent_id, talent_name, first_strike, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?)",
                talentId, "批次66先手天赋_" + suffix, firstStrike, status, now, now);
        return talentId;
    }

    private void grantTalent(String characterId, String talentId, String holdStatus) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_talent"
                        + " (character_talent_id, character_id, talent_id, source_type, status,"
                        + " created_at, updated_at) values (?, ?, ?, 'MANUAL', ?, ?, ?)",
                newId("ct"), characterId, talentId, holdStatus, now, now);
    }

    private void setTalentHoldStatus(String characterId, String talentId, String holdStatus) {
        jdbc.update("update public.t_character_talent set status = ? where character_id = ? and talent_id = ?",
                holdStatus, characterId, talentId);
    }

    // ---------- 请求 / 断言 ----------

    private String settlePath(World world) {
        return "/api/campaigns/" + world.campaignId() + "/initiative";
    }

    private ResponseEntity<Map> settle(World world) {
        return post(settlePath(world), null, world.token());
    }

    private String boardPath(World world) {
        return "/api/campaigns/" + world.campaignId() + "/board";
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

    private List<String> orderNames(Map<String, Object> view) {
        return order(view).stream().map(row -> row.get("characterName").toString()).toList();
    }

    private List<Integer> orderTurnOrders(Map<String, Object> view) {
        return order(view).stream().map(row -> ((Number) row.get("turnOrder")).intValue()).toList();
    }

    private Integer turnOrderOf(String campaignCharacterId) {
        return jdbc.queryForObject(
                "select turn_order from public.t_campaign_character where campaign_character_id = ?",
                Integer.class, campaignCharacterId);
    }

    /** 「`updated_at` 被同一事务写过」的判据：夹具的 `created_at` 是 2020 年，比较可靠。 */
    private boolean updatedAtAfterCreatedAt(String campaignCharacterId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_character"
                        + " where campaign_character_id = ? and updated_at > created_at",
                Integer.class, campaignCharacterId);
        return count != null && count > 0;
    }

    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }

    /** 可变 body：{@code Map.of} 不收 null，而"不传某个可选字段"正是这里要表达的东西。 */
    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                body.put((String) keyValues[i], keyValues[i + 1]);
            }
        }
        return body;
    }

    private String newId(String prefix) {
        return (prefix + java.util.UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }
}

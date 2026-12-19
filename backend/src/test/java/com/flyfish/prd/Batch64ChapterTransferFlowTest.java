package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （契约 §64.3 / §64.8 后端判据 7、8）：跨章节换位端点
 * `POST /api/campaigns/{campaignId}/actions/transfer-chapter` 的端到端测试。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 正路 | §64.3 执行顺序：删旧行 → 目标图写 ON_MAP → `TRANSFER_CHAPTER` + `END_TURN` → 回合交给下一位；**不扣体力** |
 * | 不是它的回合 | ③.2 #4 → `40948` |
 * | 本回合已行动过 | ③.2 #5 → `40950`（防止"动完再换章"白拿一个回合） |
 * | 章节越界 / 无图 | ③.2 #6 → `40952`；③.2 #7 → `40000` |
 * | 目标格不可通行 / 越界 / 被占 | ③.2 #8 → `40000` / `40003`；③.2 #9 → `40913` |
 * | 权限 / 状态 / 角色卡 | ③.2 #1 → `40300` / `40302`；#2 → `40902`；#3 → `40400` / `40948` |
 * | 先手未结算（契约 §18.1 #4） | `turn_order` 全空 → 当前行动者为空 → 放行，且不自动推进回合 |
 *
 * # 夹具纪律
 *
 * 战役先「开始一场」转 `ONGOING`（换章的前置条件），进度再走真实的
 * `PUT /current-chapter` 推到第 2 章；战役角色卡与位置行直接落库（本批仍没有它们的写接口）。
 * **期望值由本用例按契约自己算**，不抄实现的输出。
 */
class Batch64ChapterTransferFlowTest extends AbstractApiTest {

    // ==================== 正路（契约 ③.2 执行顺序 1~6） ====================

    /**
     * 契约 ③.2 的正路：轮到我 + 本回合没行动 → 换章成功。
     *
     * 一次请求要同时满足六件事，逐条断言：
     * 1. 旧图那行**消失**（不是置 `OFF_MAP`）、目标图新增一行；
     * 2. 该角色全局只剩一行 `ON_MAP`；
     * 3. 行动流水里有 `TRANSFER_CHAPTER`（起止坐标 + 本回合回合号）与 `END_TURN` 各一条；
     * 4. 桌面当前行动者换到下一位（`cc2`），回合号不变（还有下一位没动）；
     * 5. **不扣体力**（换章是主持人搬运，不是移动）；
     * 6. 响应形状 = `{campaignCharacterId, chapterNo, rowNo, colNo, roundNo, nextActorCampaignCharacterId}`。
     */
    @Test
    void transferMovesTheCardEndsItsTurnAndWritesBothActionRows() {
        World world = newWorld();
        world = advanceTo(world, 2);
        String actorCharacter = newNpcCard(world.token(), "换章角色");
        String nextCharacter = newNpcCard(world.token(), "下一位角色");
        String actorCc = campaignCharacter(world, actorCharacter, 1);
        String nextCc = campaignCharacter(world, nextCharacter, 2);
        insertOnMapRow(actorCharacter, world.mapId(1), 0, 0);
        // （批次 153 / 契约 §144.1）：下一位也要有确切位置，否则它不参与行动排序、回合会直接推进
        insertOnMapRow(nextCharacter, world.mapId(1), 0, 1);
        Integer staminaBefore = staminaOf(actorCharacter);

        Map<String, Object> view = data(transfer(world, actorCc, 2, 1, 2));

        assertThat(view.get("campaignCharacterId")).isEqualTo(actorCc);
        assertThat(view.get("chapterNo")).isEqualTo(2);
        assertThat(view.get("rowNo")).isEqualTo(1);
        assertThat(view.get("colNo")).isEqualTo(2);
        assertThat(view.get("roundNo")).as("下一位还没结束，回合不推进").isEqualTo(1);
        assertThat(view.get("nextActorCampaignCharacterId")).as("回合交给下一位").isEqualTo(nextCc);

        // 旧行消失、新行落在目标图
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position where character_id = ?",
                Integer.class, actorCharacter)).as("全局只剩一行").isEqualTo(1);
        Map<String, Object> row = jdbc.queryForMap(
                "select map_id, row_no, col_no, status from public.t_character_position"
                        + " where character_id = ?", actorCharacter);
        assertThat(row.get("MAP_ID")).isEqualTo(world.mapId(2));
        assertThat(row.get("ROW_NO")).isEqualTo(1);
        assertThat(row.get("COL_NO")).isEqualTo(2);
        assertThat(row.get("STATUS")).isEqualTo("ON_MAP");

        // 两条行动流水
        Map<String, Object> transferRow = jdbc.queryForMap(
                "select * from public.t_campaign_action where campaign_id = ? and action_type = ?",
                world.campaignId(), "TRANSFER_CHAPTER");
        assertThat(transferRow.get("ROUND_NO")).as("回合号取当前战役回合").isEqualTo(1);
        assertThat(transferRow.get("ACTOR_CAMPAIGN_CHARACTER_ID")).isEqualTo(actorCc);
        assertThat(transferRow.get("FROM_ROW_NO")).as("旧位置").isEqualTo(0);
        assertThat(transferRow.get("FROM_COL_NO")).isEqualTo(0);
        assertThat(transferRow.get("TO_ROW_NO")).as("新位置").isEqualTo(1);
        assertThat(transferRow.get("TO_COL_NO")).isEqualTo(2);
        assertThat(transferRow.get("STAMINA_COST")).as("换章不扣体力").isNull();
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_action"
                        + " where campaign_id = ? and action_type = ? and actor_campaign_character_id = ?",
                Integer.class, world.campaignId(), "END_TURN", actorCc))
                .as("同 actor 一条 END_TURN").isEqualTo(1);

        // 桌面跟随：行动者换成 cc2（它的位置在第 1 章，所以默认地图是第 1 章；这里显式看第 2 章）
        Map<String, Object> board = data(get(boardPath(world) + "?chapterNo=2", world.token()));
        assertThat(board.get("currentActorCampaignCharacterId")).isEqualTo(nextCc);
        assertThat(board.get("roundNo")).isEqualTo(1);
        assertThat(staminaOf(actorCharacter)).as("不扣体力（换章不是移动）").isEqualTo(staminaBefore);
        // 桌面上（第 2 章）能画到它的新位置
        assertThat(characterRow(board, actorCc).get("rowNo")).isEqualTo(1);
        assertThat(characterRow(board, actorCc).get("colNo")).isEqualTo(2);
    }

    // ==================== 负控（契约 ③.2 #4 #5） ====================

    /** 契约 ③.2 #4：**必须是该角色的回合**，不是 → `40948`。 */
    @Test
    void transferRejectsActorWhoseTurnItIsNot() {
        World world = newWorld();
        world = advanceTo(world, 2);
        String first = newNpcCard(world.token(), "先手角色");
        String second = newNpcCard(world.token(), "后手角色");
        String firstCc = campaignCharacter(world, first, 1);
        String secondCc = campaignCharacter(world, second, 2);
        // （批次 153 / 契约 §144.1）：先手角色也要在图上，否则只有后手参与排序、"不是它的回合"不可观测
        insertOnMapRow(first, world.mapId(1), 0, 1);
        insertOnMapRow(second, world.mapId(1), 0, 0);

        assertCode(transfer(world, secondCc, 2, 1, 1),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);
        // 对照：轮到先手时可以换
        assertThat(transfer(world, firstCc, 2, 1, 1).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /**
     * 契约 ③.2 #5：该角色**本回合已经执行过任何行动** → `40950`。
     *
     * 反例的意义：换章会强制 `END_TURN`，如果允许"动完再换章"，等于白拿一个回合。
     * 这里用真实的 `SAY` 行动造"已动过"（不是直接插行动行），判据走的是同一条流水。
     */
    @Test
    void transferRejectsActorThatAlreadyActedThisRound() {
        World world = newWorld();
        world = advanceTo(world, 2);
        String character = newNpcCard(world.token(), "已行动角色");
        seedActionableVitals(character);
        String cc = campaignCharacter(world, character, 1);
        campaignCharacter(world, newNpcCard(world.token(), "占位角色"), 2);
        insertOnMapRow(character, world.mapId(1), 0, 0);

        assertThat(post("/api/campaigns/" + world.campaignId() + "/actions",
                body("actionType", "SAY", "actorCampaignCharacterId", cc, "sayText", "我动过了"),
                world.token()).getStatusCode()).as("SAY 应当成功").isEqualTo(HttpStatus.OK);

        assertCode(transfer(world, cc, 2, 1, 1),
                HttpStatus.CONFLICT, ErrorCode.TURN_ACTION_ALREADY_TAKEN);
        // 被拒不留痕：位置仍在原图，且没有新增 TRANSFER_CHAPTER
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_action where campaign_id = ? and action_type = ?",
                Integer.class, world.campaignId(), "TRANSFER_CHAPTER")).isZero();
        assertThat(jdbc.queryForObject(
                "select map_id from public.t_character_position where character_id = ?",
                String.class, character)).isEqualTo(world.mapId(1));
    }

    // ==================== 负控（契约 ③.2 #6 #7 #8 #9） ====================

    /** 契约 ③.2 #6：目标章节必须在 `1 ≤ chapterNo ≤ current_chapter_no`，否则 `40952`。 */
    @Test
    void transferRejectsChapterBeyondProgress() {
        World world = newWorld();
        // 只把战役推到 ONGOING（开始一场），**不推进章节**：进度仍是第 1 章，第 2 章属于"未来章节"
        world = startCampaign(world);
        String character = newNpcCard(world.token(), "越界章节角色");
        String cc = campaignCharacter(world, character, 1);
        insertOnMapRow(character, world.mapId(1), 0, 0);

        assertCode(transfer(world, cc, 2, 1, 1),
                HttpStatus.CONFLICT, ErrorCode.CHAPTER_NOT_SWITCHABLE);
        assertCode(transfer(world, cc, 0, 1, 1),
                HttpStatus.CONFLICT, ErrorCode.CHAPTER_NOT_SWITCHABLE);
    }

    /** 契约 ③.2 #7：目标章节**没有地图** → `40000`（文案「目标章节还没有地图」）。 */
    @Test
    void transferRejectsChapterWithoutMap() {
        World world = newWorld();
        world = advanceTo(world, 3);   // 第 3 章存在但没有图
        String character = newNpcCard(world.token(), "无图章节角色");
        String cc = campaignCharacter(world, character, 1);
        insertOnMapRow(character, world.mapId(1), 0, 0);

        ResponseEntity<Map> resp = transfer(world, cc, 3, 1, 1);

        assertCode(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(resp.getBody().get("message"))).contains("地图");
    }

    /** 契约 ③.2 #8：目标格 `passable = 0` → `40000`（与 §64.8 第 8 条「目标格不可通行 → 40000」一致）。 */
    @Test
    void transferRejectsImpassableTargetCell() {
        World world = newWorld();
        world = advanceTo(world, 2);
        String character = newNpcCard(world.token(), "不可通行角色");
        String cc = campaignCharacter(world, character, 1);
        insertOnMapRow(character, world.mapId(1), 0, 0);
        // （批次 159）战役只读镜像：把**镜像格**改成不可通行（改实际 T_MAP_CELL 不进战役，
        // 那正是本批要证明的冻结口径）。
        setSnapshotCellPassable(world.campaignId(), world.mapId(2), 1, 1, 0);

        assertCode(transfer(world, cc, 2, 1, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(jdbc.queryForObject(
                "select map_id from public.t_character_position where character_id = ?",
                String.class, character)).as("被拒不搬人").isEqualTo(world.mapId(1));
    }

    /** 契约 ③.2 #8：目标格越界 → 既有坐标码 `40003`。 */
    @Test
    void transferRejectsTargetCellOutOfBounds() {
        World world = newWorld();
        world = advanceTo(world, 2);
        String character = newNpcCard(world.token(), "越界格角色");
        String cc = campaignCharacter(world, character, 1);
        insertOnMapRow(character, world.mapId(1), 0, 0);

        assertCode(transfer(world, cc, 2, 9, 9),
                HttpStatus.BAD_REQUEST, ErrorCode.CELL_COORD_OUT_OF_RANGE);
    }

    /** 契约 ③.2 #9：目标格已被**别的**角色占 → `40913`。 */
    @Test
    void transferRejectsOccupiedTargetCell() {
        World world = newWorld();
        world = advanceTo(world, 2);
        String character = newNpcCard(world.token(), "换章角色");
        String blocker = newNpcCard(world.token(), "占位角色");
        String cc = campaignCharacter(world, character, 1);
        campaignCharacter(world, blocker, 2);
        insertOnMapRow(character, world.mapId(1), 0, 0);
        insertOnMapRow(blocker, world.mapId(2), 1, 1);

        assertCode(transfer(world, cc, 2, 1, 1),
                HttpStatus.CONFLICT, ErrorCode.CELL_OCCUPIED_BY_CHARACTER);
    }

    // ==================== 负控（契约 ③.2 #1 #2 #3） ====================

    /**
     * 契约 ③.2 #1 #2：玩家 → `40300`；别店店家 → `40302`；战役已完结 → `40902`。
     *
     * ⚠️ 「战役必须 ONGOING」用 **40902**（`STATUS_TRANSITION_NOT_ALLOWED`），**不是 40905**——
     * 后者是 `PLACEMENT_OVERLAPS`「落位与已有建筑重叠」（Lead 2026-11-01 裁决）。
     */
    @Test
    void transferRejectsPlayersOtherShopsAndTerminalCampaigns() {
        World world = newWorld();
        world = advanceTo(world, 2);
        String character = newNpcCard(world.token(), "权限角色");
        String cc = campaignCharacter(world, character, 1);
        insertOnMapRow(character, world.mapId(1), 0, 0);
        String player = createUserAndLogin("it_b64_tr_player_" + suffix, Roles.PLAYER);
        String otherShop = createShopAndLogin("it_b64_tr_other_" + suffix);

        assertCode(transfer(world, cc, 2, 1, 1, player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);                    // 40300
        assertCode(transfer(world, cc, 2, 1, 1, otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);                    // 40302
        assertCode(post(transferPath(world), body(
                        "actorCampaignCharacterId", cc, "chapterNo", 2, "rowNo", 1, "colNo", 1), null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);

        // 战役已完结 → 40902
        assertThat(post("/api/campaigns/" + world.campaignId() + "/finish", null, world.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertCode(transfer(world, cc, 2, 1, 1),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
    }

    /**
     * 契约 ③.2 #3：角色卡必须**在本战役里「在用」**。
     * 不存在的卡 → `40400`；在用但 `turn_order` 为空、而**已有别人是当前行动者** → **`40948`**。
     *
     * （业务规则 §18.1 #4 / 契约 §2）改口径：`turn_order` 为空本身不再报 `40902`；
     * 是否放行只看「当前行动者」——为空则放行（见 `transferSucceedsWhenNoTurnOrderIsSettled`），
     * 非空且不是它才是 `40948`。
     */
    @Test
    void transferRejectsMissingOrUnorderedCampaignCharacter() {
        World world = newWorld();
        world = advanceTo(world, 2);
        String currentCharacter = newNpcCard(world.token(), "当前行动者");
        String unorderedCharacter = newNpcCard(world.token(), "未结算顺序角色");
        campaignCharacter(world, currentCharacter, 1);
        // （批次 153 / 契约 §144.1）：当前行动者必须有位置，否则「当前行动者为空 → 放行」会掩盖本用例
        insertOnMapRow(currentCharacter, world.mapId(1), 0, 0);
        String unorderedCc = campaignCharacterWithTurnOrder(world, unorderedCharacter, null);

        assertCode(transfer(world, "it_b64_no_such_cc_" + suffix, 2, 1, 1),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND);
        assertCode(transfer(world, unorderedCc, 2, 1, 1),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);
    }

    // ==================== 先手未结算（/ 业务规则 §18.1 #4） ====================

    /**
     * ：**全部角色 `turn_order` 为空**（先手未结算）→ 当前行动者为 `null` → 换章放行。
     *
     * 口径与 `requireCampaignCurrentActor` 逐字一致（契约 §2）；断言：
     * 1. 目标图落位（全局只剩一行 `ON_MAP`，旧图那行消失）；
     * 2. 写 `TRANSFER_CHAPTER` + `END_TURN` 各一条；
     * 3. `round_no` **不自动推进**（`maybeAdvanceCampaignRound` 在未结算先手时不动回合）。
     */
    @Test
    void transferSucceedsWhenNoTurnOrderIsSettled() {
        World world = newWorld();
        world = advanceTo(world, 2);
        String actorCharacter = newNpcCard(world.token(), "先手未结算角色");
        String otherCharacter = newNpcCard(world.token(), "另一位未结算角色");
        String actorCc = campaignCharacterWithTurnOrder(world, actorCharacter, null);
        campaignCharacterWithTurnOrder(world, otherCharacter, null);
        insertOnMapRow(actorCharacter, world.mapId(1), 0, 0);

        Map<String, Object> view = data(transfer(world, actorCc, 2, 1, 2));

        assertThat(view.get("campaignCharacterId")).isEqualTo(actorCc);
        assertThat(view.get("chapterNo")).isEqualTo(2);
        assertThat(view.get("rowNo")).isEqualTo(1);
        assertThat(view.get("colNo")).isEqualTo(2);
        assertThat(view.get("roundNo")).as("先手未结算不自动推进回合").isEqualTo(1);
        assertThat(view.get("nextActorCampaignCharacterId"))
                .as("未结算先手 → 没有当前行动者").isNull();

        // 目标图落位、旧图那行消失、全局唯一
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position where character_id = ?",
                Integer.class, actorCharacter)).as("全局只剩一行").isEqualTo(1);
        Map<String, Object> row = jdbc.queryForMap(
                "select map_id, row_no, col_no, status from public.t_character_position"
                        + " where character_id = ?", actorCharacter);
        assertThat(row.get("MAP_ID")).isEqualTo(world.mapId(2));
        assertThat(row.get("ROW_NO")).isEqualTo(1);
        assertThat(row.get("COL_NO")).isEqualTo(2);
        assertThat(row.get("STATUS")).isEqualTo("ON_MAP");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position"
                        + " where character_id = ? and map_id = ?",
                Integer.class, actorCharacter, world.mapId(1))).as("旧图 ON_MAP 行消失").isZero();

        // 两条行动流水
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_action"
                        + " where campaign_id = ? and action_type = ? and actor_campaign_character_id = ?",
                Integer.class, world.campaignId(), "TRANSFER_CHAPTER", actorCc)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_action"
                        + " where campaign_id = ? and action_type = ? and actor_campaign_character_id = ?",
                Integer.class, world.campaignId(), "END_TURN", actorCc)).isEqualTo(1);

        // 回合真源（T_CAMPAIGN.round_no）不动：仍是第 1 回合
        assertThat(jdbc.queryForObject(
                "select round_no from public.t_campaign where campaign_id = ?",
                Integer.class, world.campaignId())).as("不自动推进回合").isEqualTo(1);
    }

    // ==================== 夹具 ====================

    /** 一套「店家 + 已发布已上架的 3 章剧本 + 第 1/2 章地图 + 战役」。 */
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

    private World newWorld() {
        String token = createShopAndLogin("it_b64_tr_shop_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "批次64换章剧本_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapter1 = newChapter(token, scenarioId, 1, "第一章");
        String chapter2 = newChapter(token, scenarioId, 2, "第二章");
        String chapter3 = newChapter(token, scenarioId, 3, "第三章");
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "批次64换章书架_" + suffix), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        // （批次 159 冻结口径）先建地图、再建战役：建战役冻结全部已发布章节的地图镜像。
        String map1 = newMap(token, chapter1, 1);
        String map2 = newMap(token, chapter2, 2);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "批次64换章团_" + suffix, "scenarioId", scenarioId), token))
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

    private String newMap(String token, String chapterId, int no) {
        return data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "批次64换章地图" + no,
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    /**
     * 战役角色卡（直接落库：本批仍没有它的写接口）。`turnOrder` 决定谁是当前行动者，
     * `null` = 尚未结算行动顺序（契约 ③.2 #3 的负控要它）。
     */
    private String campaignCharacter(World world, String characterId, int turnOrder) {
        return campaignCharacterWithTurnOrder(world, characterId, turnOrder);
    }

    private String campaignCharacterWithTurnOrder(World world, String characterId, Integer turnOrder) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " turn_order, turn_designated, created_at, updated_at)"
                        + " values (?, ?, ?, 'ACTIVE', 'FIGHTABLE', ?, 1, ?, ?)",
                id, world.campaignId(), characterId, turnOrder, now, now);
        return id;
    }

    /** 直接落一条 `ON_MAP` 行（位置写接口不涉本批，夹具直接造前置状态）。 */
    private void insertOnMapRow(String characterId, String mapId, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo,
                LocalDateTime.now(), LocalDateTime.now());
    }

    /**
     * 给**要发 SAY** 的卡补生命（批次 95 / 契约 §88.2）：空值按 0 → 空生命即鬼魂态，
     * 战役层 `SAY` 会先撞 `40916`，造不出「本回合已行动」的前置。
     */
    private void seedActionableVitals(String characterId) {
        jdbc.update("update public.t_character set level = 1, health_point = 10, max_health_point = 10,"
                        + " stamina_point = 10, max_stamina_point = 10, updated_at = ? where character_id = ?",
                LocalDateTime.now(), characterId);
    }

    /**
     * 把战役推进到第 `no` 章：先「开始一场」让战役 `PREPARING → ONGOING`（换章前置），
     * 再走真实的 `PUT /current-chapter`。
     */
    private World advanceTo(World world, int no) {
        startCampaign(world);
        assertThat(put("/api/campaigns/" + world.campaignId() + "/current-chapter",
                body("chapterNo", no), world.token()).getStatusCode())
                .as("推进到第 %s 章应当成功", no).isEqualTo(HttpStatus.OK);
        return world;
    }

    /**
     * 只把战役推到 `ONGOING`（开始一场），**不动章节进度**。
     *
     * 「必须有进行中的战役」是换章的前置（契约 ③.2 #2），而"目标章还没推进到"（`40952`）
     * 要在**战役已 ONGOING** 的前提下才观察得到——否则先命中的是终态闸门。
     */
    private World startCampaign(World world) {
        String sessionId = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();
        assertThat(post("/api/sessions/" + sessionId + "/start", null, world.token()).getStatusCode())
                .as("开始场次应当成功").isEqualTo(HttpStatus.OK);
        return world;
    }

    private String boardPath(World world) {
        return "/api/campaigns/" + world.campaignId() + "/board";
    }

    private String transferPath(World world) {
        return "/api/campaigns/" + world.campaignId() + "/actions/transfer-chapter";
    }

    private ResponseEntity<Map> transfer(World world, String actorCampaignCharacterId,
                                         int chapterNo, int rowNo, int colNo) {
        return transfer(world, actorCampaignCharacterId, chapterNo, rowNo, colNo, world.token());
    }

    private ResponseEntity<Map> transfer(World world, String actorCampaignCharacterId,
                                         int chapterNo, int rowNo, int colNo, String token) {
        return post(transferPath(world), body(
                "actorCampaignCharacterId", actorCampaignCharacterId,
                "chapterNo", chapterNo, "rowNo", rowNo, "colNo", colNo), token);
    }

    /** 改**战役镜像格**的通行性（批次 159 起战役层读口只认镜像）。 */
    private void setSnapshotCellPassable(String campaignId, String mapId, int rowNo, int colNo,
                                         int passable) {
        int updated = jdbc.update("update public.t_campaign_map_cell_snapshot c"
                        + "   set passable = ?, updated_at = current_timestamp"
                        + " where c.row_no = ? and c.col_no = ? and c.map_snapshot_id in ("
                        + "   select m.map_snapshot_id from public.t_campaign_map_snapshot m"
                        + "   where m.campaign_id = ? and m.source_map_id = ?)",
                passable, rowNo, colNo, campaignId, mapId);
        assertThat(updated).as("镜像格应当存在（夹具前置）").isEqualTo(1);
    }

    private Integer staminaOf(String characterId) {
        return jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> characterRow(Map<String, Object> board, String campaignCharacterId) {
        List<Map<String, Object>> characters = (List<Map<String, Object>>) board.get("characters");
        return characters.stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("桌面上没有这一条角色：" + campaignCharacterId));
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

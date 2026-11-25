package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 85 / D107（契约 §82 / 业务规则 §38）：**战役桌面地图跟随当前回合行动者**的端到端测试。
 *
 * # 每个用例保护哪一条口径（kickoff §2 / §6）
 *
 * | 用例 | 口径 |
 * |---|---|
 * | {@link #noCurrentActorFallsBackToProgressChapterMap} | §2.1 第 1 条 + §2.2：`turn_order` 全空 → 行动者 `null` → 回退当前进度章节图，`mapSource = ACTOR_FALLBACK` |
 * | {@link #actorOnProgressChapterMapIsFollowed} | §2.1 第 2 条：行动者在当前进度章节图 → `mapSource = ACTOR` |
 * | {@link #actorOnOldChapterMapKeepsBoardOnOldChapter} | §1 第 3 条（用户拍板「旧章也跟随」）：进度第 2 章、行动者站第 1 章图 → 桌面画第 1 章图，`chapterNo = 1`，`progressChapter*` 仍是第 2 章 |
 * | {@link #boardFollowsNextActorAfterEndTurn} | §2.1 / §7：结束当前行动者回合 → 下一位（站另一张图）成为行动者 → 桌面自动换图 |
 * | {@link #actorWithoutPositionFallsBackToProgressChapterMap} | §2.1 第 4 条：行动者没有 `ON_MAP` 行 → 回退（`ACTOR_FALLBACK`） |
 * | {@link #actorPositionOnForeignScenarioMapFallsBack} | §2.1 第 3 条：站位行指向**本战役剧本之外**的图（脏数据直插）→ 回退，200 不报错 |
 * | {@link #actorPositionOnFutureChapterMapFallsBack} | §2.1 第 3 条：站位图 `chapter_no > current_chapter_no` → 回退 |
 * | {@link #explicitChapterNoKeepsTheManualView} | §2.3：显式 `?chapterNo=n` 行为逐字不变（`mapSource = CHAPTER`；越界仍 `40952`），且不改变默认跟随 |
 * | {@link #dirtyMultipleOnMapRowsResolveByCurrentThenMaxChapter} | §2.1 第 3 条：同一行动者脏数据多行 `ON_MAP` → 优先当前进度章，否则章节号最大；重复读结果确定 |
 * | {@link #campaignMoveUsesActorMapForSizeAndMoveCost} | §2.4 + §6.8：战役层 `MOVE` 的越界判定与格 `move_cost` 用**行动者那张图** |
 * | {@link #campaignWeaponDamageRangeUsesActorMap} | §2.4 + §6.9：战役层 `WEAPON_DAMAGE` 的距离用行动者那张图（旧口径会因目标在那张图上没站位而「判不了就不判」） |
 * | {@link #battleOnOldChapterMapStillUsesBattleMap} | §2.4 + §6.10 回归钉：战斗内动作仍用**该场战斗的 `map_id`**，不受本批影响 |
 *
 * # 夹具纪律
 *
 * 世界走真实接口造（店家 / 剧本 / 三章 / 发布 / 上架 / 地图 / 战役 / 开局推进章节）。
 * 唯一直接落库的是：战役角色卡行（本批仍无写接口）、`ON_MAP` 位置行、角色数值列——它们是**前置状态**，
 * 不是被测行为；其中「别组图 / 未来章图 / 同一卡多行」三种脏数据只能直插（接口建不出）。
 * 期望值全部由本用例按 kickoff 口径**自己算**，不抄实现输出。
 *
 * 地图尺寸刻意不同（第 1 章 3×3、第 2 章 2×2）：这样「用的是哪张图」在「坐标越界」和
 * 「格 `move_cost`」上可观察，而不是只能信 `mapId` 字段。
 */
class BoardFollowsActorMapFlowTest extends AbstractApiTest {

    // ==================== 1. 无当前行动者 → 回退 ====================

    /**
     * kickoff §2.1 第 1 条 + §2.2：`turn_order` 全空（先手未结算）→ 当前行动者为 `null`
     * → 回退**当前进度章节**（第 2 章）的地图，`mapSource = ACTOR_FALLBACK`。
     *
     * 刻意让那张卡**站在第 1 章图上**：证明回退不是因为"没位置"，而是因为"没有当前行动者"。
     */
    @Test
    void noCurrentActorFallsBackToProgressChapterMap() {
        World world = newWorld();
        advanceTo(world, 2);
        String character = newNpcCard(world.token(), "先手未结算");
        String cc = campaignCharacter(world, character, null);   // turn_order = null
        place(character, world.mapId(1), 0, 1);

        Map<String, Object> board = defaultBoard(world);

        assertThat(board.get("currentActorCampaignCharacterId")).as("没有当前行动者").isNull();
        assertThat(board.get("mapSource")).isEqualTo("ACTOR_FALLBACK");
        assertThat(board.get("mapId")).as("回退到第 2 章图").isEqualTo(world.mapId(2));
        assertThat(board.get("chapterNo")).as("展示地图所在章节 = 当前进度章节").isEqualTo(2);
        assertThat(board.get("progressChapterId")).as("进度章节仍是第 2 章").isEqualTo(world.chapterId(2));
        assertThat(characterRow(board, cc).get("rowNo")).as("第 2 章图上没有它 → 行列 null").isNull();
    }

    // ==================== 2. 行动者在当前进度章节图 → 跟随 ====================

    /** kickoff §2.1 第 2 条：行动者就在当前进度章节图上 → `mapSource = ACTOR`，章节号与进度一致。 */
    @Test
    void actorOnProgressChapterMapIsFollowed() {
        World world = newWorld();
        advanceTo(world, 2);
        String character = newNpcCard(world.token(), "第二章角色");
        String cc = campaignCharacter(world, character, 1);
        place(character, world.mapId(2), 0, 1);

        Map<String, Object> board = defaultBoard(world);

        assertThat(board.get("currentActorCampaignCharacterId")).isEqualTo(cc);
        assertThat(board.get("mapSource")).isEqualTo("ACTOR");
        assertThat(board.get("mapId")).isEqualTo(world.mapId(2));
        assertThat(board.get("chapterNo")).isEqualTo(2);
        assertThat(board.get("rowCount")).as("第 2 章图 = 2×2").isEqualTo(2);
        assertThat(characterRow(board, cc).get("rowNo")).isEqualTo(0);
        assertThat(characterRow(board, cc).get("colNo")).isEqualTo(1);
    }

    // ==================== 3. 旧章也跟随（用户拍板） ====================

    /**
     * kickoff §1 第 3 条（用户拍板「旧章也跟随」）：进度已经推进到第 2 章，但当前行动者还站在
     * **第 1 章图**上 → 桌面就画第 1 章图；`chapterNo = 1`，而 `progressChapterId/Name` 仍是第 2 章。
     *
     * 三个读点一起钉：地图五项（第 1 章图）、章节号（1）、进度字段（2）；再用 `cells` 数量（9 vs 4）
     * 证明返回的确实是第 1 章那张 3×3 图的格子。
     */
    @Test
    void actorOnOldChapterMapKeepsBoardOnOldChapter() {
        World world = newWorld();
        advanceTo(world, 2);
        String character = newNpcCard(world.token(), "旧章滞留者");
        String cc = campaignCharacter(world, character, 1);
        place(character, world.mapId(1), 0, 1);

        Map<String, Object> board = defaultBoard(world);

        assertThat(board.get("mapSource")).as("严格按原话：跟随行动者，旧章也跟随").isEqualTo("ACTOR");
        assertThat(board.get("mapId")).isEqualTo(world.mapId(1));
        assertThat(board.get("chapterNo")).as("展示地图所在章节 = 旧章").isEqualTo(1);
        assertThat(board.get("rowCount")).as("第 1 章图 = 3×3").isEqualTo(3);
        assertThat(listOfMap(board, "cells")).as("第 1 章图的 9 格").hasSize(9);
        assertThat(board.get("progressChapterId")).as("进度字段不跟着旧章回退").isEqualTo(world.chapterId(2));
        assertThat(board.get("progressChapterName")).isEqualTo("第二章");
        assertThat(characterRow(board, cc).get("rowNo")).as("旧章图上的位置照常画").isEqualTo(0);
        assertThat(characterRow(board, cc).get("colNo")).isEqualTo(1);
    }

    // ==================== 4. 换行动者 → 换图 ====================

    /**
     * kickoff §2.1 + 冒烟判据 1 的后半段：A（第 1 章图）先行动、B（第 2 章图）后行动。
     * A 结束回合 → 当前行动者变成 B → 不需要刷新参数，桌面自动切到第 2 章图。
     */
    @Test
    void boardFollowsNextActorAfterEndTurn() {
        World world = newWorld();
        advanceTo(world, 2);
        String aCharacter = newNpcCard(world.token(), "第一位");
        String bCharacter = newNpcCard(world.token(), "第二位");
        String aCc = campaignCharacter(world, aCharacter, 1);
        String bCc = campaignCharacter(world, bCharacter, 2);
        setVitals(aCharacter, 1, 0, 50, 20);
        setVitals(bCharacter, 1, 0, 50, 20);
        place(aCharacter, world.mapId(1), 0, 0);
        place(bCharacter, world.mapId(2), 0, 1);

        Map<String, Object> before = defaultBoard(world);
        assertThat(before.get("currentActorCampaignCharacterId")).isEqualTo(aCc);
        assertThat(before.get("mapId")).as("A 在第 1 章图 → 桌面显示第 1 章图").isEqualTo(world.mapId(1));

        ResponseEntity<Map> ended = post("/api/campaigns/" + world.campaignId() + "/actions",
                body("actionType", "END_TURN", "actorCampaignCharacterId", aCc), world.token());
        assertThat(ended.getStatusCode()).as("结束回合应当成功：%s", ended.getBody()).isEqualTo(HttpStatus.OK);

        Map<String, Object> after = defaultBoard(world);
        assertThat(after.get("currentActorCampaignCharacterId")).as("回合交给 B").isEqualTo(bCc);
        assertThat(after.get("mapSource")).isEqualTo("ACTOR");
        assertThat(after.get("mapId")).as("B 在第 2 章图 → 桌面切到第 2 章图").isEqualTo(world.mapId(2));
        assertThat(after.get("chapterNo")).isEqualTo(2);
    }

    // ==================== 5. 行动者无位置行 → 回退 ====================

    /** kickoff §2.1 第 4 条：行动者没有任何 `ON_MAP` 行 → 回退当前进度章节图。 */
    @Test
    void actorWithoutPositionFallsBackToProgressChapterMap() {
        World world = newWorld();
        advanceTo(world, 2);
        String character = newNpcCard(world.token(), "没放位");
        String cc = campaignCharacter(world, character, 1);

        Map<String, Object> board = defaultBoard(world);

        assertThat(board.get("currentActorCampaignCharacterId")).as("行动者存在").isEqualTo(cc);
        assertThat(board.get("mapSource")).as("但站位解析不到 → 回退").isEqualTo("ACTOR_FALLBACK");
        assertThat(board.get("mapId")).isEqualTo(world.mapId(2));
        assertThat(board.get("chapterNo")).isEqualTo(2);
    }

    // ==================== 6 / 7. 脏数据：别组图 / 未来章图 → 回退 ====================

    /**
     * kickoff §2.1 第 3 条：行动者站位指向**本战役剧本之外**的图（脏数据直插）→ 回退，不 500、不报错。
     *
     * （批次 125 / 契约 §118）：这类 NPC 的位置不在本剧本任何地图上 → **不参与行动排序**，
     * 所以桌面不再把它当当前行动者；地图仍按批次 85 的口径回退当前进度章节图，且整张桌面不报错。
     */
    @Test
    void actorPositionOnForeignScenarioMapFallsBack() {
        World world = newWorld();
        advanceTo(world, 2);
        String character = newNpcCard(world.token(), "脏数据别组图");
        String cc = campaignCharacter(world, character, 1);
        String foreignMap = foreignScenarioMap(world);

        place(character, foreignMap, 0, 0);   // 直插：接口建不出"站在别组图上"的站位

        ResponseEntity<Map> resp = get(boardPath(world), world.token());
        assertThat(resp.getStatusCode()).as("脏数据不该让桌面 500：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> board = data(resp);
        assertThat(board.get("currentActorCampaignCharacterId"))
                .as("（批次 125 / §118）位置在别组剧本图上 → 不参与行动排序，不是当前行动者").isNull();
        assertThat(board.get("mapSource")).as("别组图不算 → 回退").isEqualTo("ACTOR_FALLBACK");
        assertThat(board.get("mapId")).isEqualTo(world.mapId(2));
        assertThat(characterRow(board, cc).get("turnOrder")).as("不参与者不展示行动顺序").isNull();
    }

    /**
     * kickoff §2.1 第 3 条：行动者站在 `chapter_no > current_chapter_no` 的**未来章图**上 → 回退。
     *
     * （批次 125 / 契约 §118）：未解锁章节图上的 NPC **不参与行动排序** → 不是当前行动者；
     * 地图仍回退当前进度章节图，桌面不报错。
     */
    @Test
    void actorPositionOnFutureChapterMapFallsBack() {
        World world = newWorld();
        advanceTo(world, 2);
        String character = newNpcCard(world.token(), "脏数据未来章");
        String cc = campaignCharacter(world, character, 1);
        // 第 3 章的图：章节行已存在（夹具三章），地图本批再补上
        String futureMap = newMap(world.token(), world.chapterId(3), "未来章地图", 3, 4);

        place(character, futureMap, 0, 0);   // 直插：进度未到第 3 章

        Map<String, Object> board = defaultBoard(world);
        assertThat(board.get("currentActorCampaignCharacterId"))
                .as("（批次 125 / §118）位置在未解锁章节图上 → 不参与行动排序").isNull();
        assertThat(board.get("mapSource")).as("未来章图不算 → 回退").isEqualTo("ACTOR_FALLBACK");
        assertThat(board.get("mapId")).as("回退当前进度章节（第 2 章）图").isEqualTo(world.mapId(2));
        assertThat(board.get("chapterNo")).isEqualTo(2);
    }

    // ==================== 8. 显式章节 = 手动查看（逐字不变） ====================

    /**
     * kickoff §2.3：显式 `?chapterNo=n` 的行为**逐字不变**——`mapSource = CHAPTER`、地图/章节号按参数；
     * 越界（0 / 未来章）仍 `40952`；且显式调用不改变默认跟随（两次默认读仍跟行动者）。
     */
    @Test
    void explicitChapterNoKeepsTheManualView() {
        World world = newWorld();
        advanceTo(world, 2);
        String character = newNpcCard(world.token(), "手动查看者");
        campaignCharacter(world, character, 1);
        place(character, world.mapId(2), 0, 1);

        Map<String, Object> first = boardAtChapter(world, 1);
        assertThat(first.get("mapSource")).isEqualTo("CHAPTER");
        assertThat(first.get("mapId")).as("显式第 1 章").isEqualTo(world.mapId(1));
        assertThat(first.get("chapterNo")).isEqualTo(1);
        assertThat(first.get("progressChapterId")).as("进度字段仍是第 2 章").isEqualTo(world.chapterId(2));

        Map<String, Object> second = boardAtChapter(world, 2);
        assertThat(second.get("mapSource")).isEqualTo("CHAPTER");
        assertThat(second.get("mapId")).isEqualTo(world.mapId(2));
        assertThat(second.get("chapterNo")).isEqualTo(2);

        assertCode(get(boardPath(world) + "?chapterNo=3", world.token()),
                HttpStatus.CONFLICT, ErrorCode.CHAPTER_NOT_SWITCHABLE);
        assertCode(get(boardPath(world) + "?chapterNo=0", world.token()),
                HttpStatus.CONFLICT, ErrorCode.CHAPTER_NOT_SWITCHABLE);

        Map<String, Object> defaultView = defaultBoard(world);
        assertThat(defaultView.get("mapSource")).as("手动查看不改变默认跟随").isEqualTo("ACTOR");
        assertThat(defaultView.get("mapId")).isEqualTo(world.mapId(2));
    }

    // ==================== 9. 脏数据多行：定序确定 ====================

    /**
     * kickoff §2.1 第 3 条：行动者有多行 `ON_MAP`（历史脏数据）时，**优先当前进度章**；
     * 否则取 `chapter_no` 最大那张；再按 `map_id`。
     *
     * 造法：进度推到第 3 章（该章刻意没有地图），行动者同时有第 1、2 章两张图的行 →
     * 两行都不属于当前进度章，于是取章节号最大的第 2 章图。读两次结果必须一致（确定性）。
     */
    @Test
    void dirtyMultipleOnMapRowsResolveByCurrentThenMaxChapter() {
        World world = newWorld();
        advanceTo(world, 3);
        String character = newNpcCard(world.token(), "多行脏数据");
        campaignCharacter(world, character, 1);
        place(character, world.mapId(1), 0, 0);
        place(character, world.mapId(2), 1, 1);

        Map<String, Object> first = defaultBoard(world);
        Map<String, Object> second = defaultBoard(world);

        assertThat(first.get("mapSource")).isEqualTo("ACTOR");
        assertThat(first.get("mapId")).as("当前进度章无行 → 取章节号最大的第 2 章图").isEqualTo(world.mapId(2));
        assertThat(first.get("chapterNo")).isEqualTo(2);
        assertThat(first.get("progressChapterId")).isEqualTo(world.chapterId(3));
        assertThat(second.get("mapId")).as("重复读结果确定").isEqualTo(first.get("mapId"));
        assertThat(second.get("chapterNo")).isEqualTo(first.get("chapterNo"));
    }

    // ==================== 10. 战役层 MOVE 用行动者地图 ====================

    /**
     * kickoff §2.4 + §6.8：战役层无战斗 `MOVE` 的目标图 = 行动者所在地图。
     *
     * 用**只有第 1 章图才存在**的坐标 `(0,2)` 与**第 1 章图专有的 `move_cost`** 做区分：
     * 目标格与路径只在 3×3 的第 1 章图上成立；若按旧口径（当前进度第 2 章图，2×2）判定，
     * 这一动会先 `40003`（越界），或体力消耗对不上。
     */
    @Test
    void campaignMoveUsesActorMapForSizeAndMoveCost() {
        World world = newWorld();
        advanceTo(world, 2);
        String character = newNpcCard(world.token(), "旧章移动者");
        String cc = campaignCharacter(world, character, 1);
        setVitals(character, 1, 0, 50, 20);
        place(character, world.mapId(1), 0, 0);
        // 第 1 章图专有的格消耗：进入 (0,1) 花 3、(0,2) 花 2 → 合计 5
        setCell(world.mapId(1), 0, 1, 1, 3);
        setCell(world.mapId(1), 0, 2, 1, 2);

        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/actions", body(
                "actionType", "MOVE", "actorCampaignCharacterId", cc,
                "toRowNo", 0, "toColNo", 2, "pathCells", List.of(cell(0, 1), cell(0, 2))), world.token());
        assertThat(resp.getStatusCode()).as("MOVE 应当成功（坐标只在第 1 章图里成立）：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);

        Map<String, Object> action = data(resp);
        assertThat(action.get("battleId")).as("没有进行中战斗 → 战役层动作").isNull();
        assertThat(action.get("staminaCost")).as("= 第 1 章图两格的 move_cost 3 + 2").isEqualTo(5);
        assertThat(positionOf(character, world.mapId(1))).as("位置落在那张图上").containsExactly(0, 2);
    }

    // ==================== 11. 战役层伤害距离用行动者地图 ====================

    /**
     * kickoff §2.4 + §6.9：战役层 `WEAPON_DAMAGE` 的距离判定用**行动者所在地图**。
     *
     * 区分点：目标在**第 1 章图**上隔 2 格（空手距离 1）→ 必须 `40949`。旧口径用第 2 章图时，
     * 双方在第 2 章图上都没有站位行 → 既有「判不了就不判」会放行（200），于是这条在修复前必红。
     * 接着把目标挪到邻格再打一次 → 200，证明 40949 来自距离，而不是"这张图一律不能打"。
     */
    @Test
    void campaignWeaponDamageRangeUsesActorMap() {
        World world = newWorld();
        advanceTo(world, 2);
        String attacker = newNpcCard(world.token(), "旧章攻击者");
        String target = newNpcCard(world.token(), "旧章目标");
        String attackerCc = campaignCharacter(world, attacker, 1);
        String targetCc = campaignCharacter(world, target, 2);
        setVitals(attacker, 1, 0, 50, 20);
        setVitals(target, 1, 0, 50, 20);
        place(attacker, world.mapId(1), 0, 0);
        place(target, world.mapId(1), 2, 2);   // 切比雪夫距离 2 > 空手 1

        assertCode(post("/api/campaigns/" + world.campaignId() + "/actions", body(
                        "actionType", "WEAPON_DAMAGE", "actorCampaignCharacterId", attackerCc,
                        "targetCampaignCharacterId", targetCc), world.token()),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);

        // 负控的正向对照：挪到邻格 → 距离 1，放行（掷骰命中与否不影响 HTTP 结果）
        jdbc.update("update public.t_character_position set row_no = 0, col_no = 1"
                + " where character_id = ? and map_id = ?", target, world.mapId(1));
        ResponseEntity<Map> adjacent = post("/api/campaigns/" + world.campaignId() + "/actions", body(
                "actionType", "WEAPON_DAMAGE", "actorCampaignCharacterId", attackerCc,
                "targetCampaignCharacterId", targetCc), world.token());
        assertThat(adjacent.getStatusCode()).as("邻格目标应当放行：%s", adjacent.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(adjacent).get("battleId")).isNull();
    }

    // ==================== 12. 战斗内动作仍用战斗地图（回归钉） ====================

    /**
     * kickoff §2.4 末条 + §9：战斗内动作仍用**该场战斗的 `map_id`**。本批只改「无战斗的战役层动作」
     * 的地图来源，不能顺手把战斗内判定也改成行动者的战役站位图。
     *
     * 造法：进度已到第 2 章，战斗建立在**第 1 章图**上，行动者是参战者；战斗内 `MOVE` 到只有
     * 第 1 章图才有的坐标 `(0,2)` → 必须 200，且回执 `battleId` 是该场战斗（不是战役层 `null`）。
     */
    @Test
    void battleOnOldChapterMapStillUsesBattleMap() {
        World world = newWorld();
        advanceTo(world, 2);
        String character = newNpcCard(world.token(), "战斗内行动者");
        String cc = campaignCharacter(world, character, 1);
        setVitals(character, 1, 0, 100, 20);
        place(character, world.mapId(1), 0, 0);

        String battleId = startBattle(world, world.mapId(1));
        addParticipant(world, battleId, cc);
        resolveBattleInitiative(world, battleId, cc);

        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/actions", body(
                "actionType", "MOVE", "actorCampaignCharacterId", cc, "battleId", battleId,
                "toRowNo", 0, "toColNo", 2, "pathCells", List.of(cell(0, 1), cell(0, 2))), world.token());
        assertThat(resp.getStatusCode()).as("战斗内 MOVE 应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("battleId")).as("战斗内动作 → 回执带这场战斗 id").isEqualTo(battleId);
        assertThat(positionOf(character, world.mapId(1))).containsExactly(0, 2);
    }

    // ==================== 夹具：世界 ====================

    /**
     * 一套「店家 + 已发布已上架的 3 章剧本 + 战役 + 第 1 章 3×3 图 + 第 2 章 2×2 图」。
     *
     * 第 3 章在建世界时**刻意不建图**：这样「未来章图」（测试自己补图）与「当前进度章无图」
     * 两种局面都能在需要时造出来。
     */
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
        String token = createShopAndLogin("it_b85_shop_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "批次85跟随剧本_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapter1 = newChapter(token, scenarioId, 1, "第一章");
        String chapter2 = newChapter(token, scenarioId, 2, "第二章");
        String chapter3 = newChapter(token, scenarioId, 3, "第三章");
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "批次85跟随书架_" + suffix), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "批次85跟随团_" + suffix, "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String map1 = newMap(token, chapter1, "批次85第一章图", 3, 3);
        String map2 = newMap(token, chapter2, "批次85第二章图", 2, 2);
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

    /** 同一店家名下**另一个剧本**的地图——用来直插「行动者站在别组图上」的脏数据。 */
    private String foreignScenarioMap(World world) {
        String otherScenario = data(post("/api/scenarios", body(
                "scenarioName", "批次85别组剧本_" + suffix, "scenarioSummary", "自动化测试"), world.token()))
                .get("scenarioId").toString();
        String otherChapter = newChapter(world.token(), otherScenario, 1, "别组第一章");
        return newMap(world.token(), otherChapter, "批次85别组图", 3, 3);
    }

    /** 把战役推到 `ONGOING` 并推进进度章节到第 `no` 章（「开始一场」是唯一真实的状态转换动作）。 */
    private void advanceTo(World world, int no) {
        startCampaign(world);
        ResponseEntity<Map> advanced = put("/api/campaigns/" + world.campaignId() + "/current-chapter",
                body("chapterNo", no), world.token());
        assertThat(advanced.getStatusCode()).as("推进到第 %s 章应当成功：%s", no, advanced.getBody())
                .isEqualTo(HttpStatus.OK);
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

    // ==================== 夹具：角色 / 位置 / 数值 ====================

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    /** 战役角色卡（直插库：本批仍没有它的写接口）；`turnOrder` 决定谁是当前行动者。 */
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

    /** 数值列（建卡接口刻意不收）：生命给正值，避开鬼魂闸；体力给够，供移动消耗。 */
    private void setVitals(String characterId, int level, int agility, int health, int stamina) {
        jdbc.update("update public.t_character set level = ?, agility = ?, health_point = ?,"
                        + " stamina_point = ?, updated_at = ? where character_id = ?",
                level, agility, health, stamina, LocalDateTime.now(), characterId);
    }

    private void setCell(String mapId, int rowNo, int colNo, int passable, int moveCost) {
        jdbc.update("update public.t_map_cell set passable = ?, move_cost = ?"
                + " where map_id = ? and row_no = ? and col_no = ?", passable, moveCost, mapId, rowNo, colNo);
    }

    // ==================== 夹具：战斗（回归钉用） ====================

    private String startBattle(World world, String mapId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", mapId), world.token());
        assertThat(resp.getStatusCode()).as("建战斗应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("battleId").toString();
    }

    private void addParticipant(World world, String battleId, String campaignCharacterId) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", campaignCharacterId), world.token());
        assertThat(resp.getStatusCode()).as("加参战者应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private void resolveBattleInitiative(World world, String battleId, String... expectedOrder) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/initiative", null, world.token());
        assertThat(resp.getStatusCode()).as("结算先手应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(dataList(resp).stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("先手顺序").containsExactly(expectedOrder);
    }

    // ==================== 读口 / 断言辅助 ====================

    private String boardPath(World world) {
        return "/api/campaigns/" + world.campaignId() + "/board";
    }

    private Map<String, Object> defaultBoard(World world) {
        return data(get(boardPath(world), world.token()));
    }

    private Map<String, Object> boardAtChapter(World world, int chapterNo) {
        return data(get(boardPath(world) + "?chapterNo=" + chapterNo, world.token()));
    }

    /** 桌面上某个战役角色卡那一行。 */
    private Map<String, Object> characterRow(Map<String, Object> board, String campaignCharacterId) {
        return listOfMap(board, "characters").stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("桌面角色里没有 " + campaignCharacterId));
    }

    private List<Integer> positionOf(String characterId, String mapId) {
        Map<String, Object> row = jdbc.queryForMap(
                "select row_no, col_no from public.t_character_position"
                        + " where character_id = ? and map_id = ? and status = 'ON_MAP'",
                characterId, mapId);
        return List.of(((Number) row.get("row_no")).intValue(), ((Number) row.get("col_no")).intValue());
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOfMap(Map<String, Object> view, String key) {
        Object value = view.get(key);
        assertThat(value).as("视图里应当有 %s 数组", key).isInstanceOf(List.class);
        return (List<Map<String, Object>>) value;
    }

    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }

    /** 路径里的一格（`pathCells` 元素；坐标从 0 起）。 */
    private Map<String, Object> cell(int rowNo, int colNo) {
        return Map.of("rowNo", rowNo, "colNo", colNo);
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
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }
}

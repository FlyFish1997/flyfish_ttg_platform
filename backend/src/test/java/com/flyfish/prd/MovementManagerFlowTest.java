package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 77 / D97（契约 §5.1）：**移动管理器**（`MovementManager`）的端到端测试。
 *
 * # 每个用例保护哪一条口径
 *
 * | 用例 | 契约 §5.1 |
 * |---|---|
 * | {@link #moveWithPathCellsTriggersCellBuffAndAccumulatesStamina} | 1：带 `pathCells` 途经带增减益格 → 角色实例 + HP 结算 + `staminaCost` = 路径和 + 回执 `triggeredBuffs` + 格实例仍在 |
 * | {@link #moveWithoutPathCellsUsesBackendShortestPathAndStillTriggers} | 2：未传路径 → 后端最短路径照样触发（AI / 旧调用方兼容） |
 * | {@link #sameBuffOnTwoPathCellsTriggersOnceWithMaxRoundsAndSettlesOnce} | 3：同次移动两格同一增减益 → 1 行、取最大剩余回合、即时效果只结算一次 |
 * | {@link #existingCharacterBuffIsRefreshedToCellInstanceRounds} | 4：已有同增减益旧行 → 刷新为格实例的剩余回合 |
 * | {@link #requestedPathIsAuthoritativeEvenWhenLongerThanShortest} | 5：路径权威——更长合法绕行以它为准（`staminaCost` 与触发格都不是最短路径算出来的） |
 * | {@link #requestedPathValidationRejectsBadPathsWithoutSideEffects} | 6：路径校验负控组（`40000` ×4 + `40913` ×1），每次位置 / 体力 / 行动记录 / 增减益全不变 |
 * | {@link #cellBuffsAreIsolatedPerCampaign} | 7：战役隔离——A 战役移动只触发 A 的实例，B 战役角色无变化 |
 * | {@link #battleContextMoveTriggersForNpcAndPlayerCards} | 8：进行中战斗内 MOVE（带 `battleId`）触发；NPC 与玩家卡都触发 |
 * | {@link #brandNewCampaignWithoutFinishedSessionCanMove} | 9（§74 实现期修订 / 冒烟第 116 条回归）：新战役没有已结束场次也能走战役层 MOVE |
 * | {@link #npcMoveThroughBuffKeepsStaminaDeductionAndUsesSnapshotValues} | 10（D95 双轨 P1 回归）：NPC 移动触发的即时结算读/写**副本**——移动扣的体力不被退回、副本 HP 以副本值为基 |
 * | {@link #npcInstantBuffSettlesOnSnapshotWithoutResettingOtherColumns} | 11（D95 双轨 P1 回归）：即时结算不把副本其它列打回实际卡值；副本 HP 归零 → UNFIGHTABLE；实际卡不变 |
 * | 批次 121 建筑入口 ×3 | 12：外→非入口建筑格 `40909`；外→入口→内部成功；内→非入口外 `40910`；A 内→B 内非双入口 `40911` |
 * | 批次 121 回退路径 | 13：未传 `pathCells` 的最短路径也遵守进出建筑规则（绕到入口） |
 * | 批次 121 正邻优先 | 14：同等总消耗时四正邻格优先（少斜走）——用途经格触发证明实际走的是正路 |
 *
 * # 夹具纪律
 *
 * - **格实例必须物化出来**：模板（`T_MAP_CELL_BUFF`）走真实挂靠接口，且**先挂模板、再建战役**
 *   （物化发生在建战役那一刻，§70.8）；直插模板会让「物化」这条被测链路失去意义。
 * - **战役层 MOVE 的地图**：按 `current_chapter_no` 取（§74 修订），新战役即可移动；旧夹具
 *   `asCampaign` 仍会「建场次 + 带 progressChapterId 结束」，用来兼容老调用方场景；
 *   第 9 条刻意**只建战役不建场次**，把「新战役」这个现场钉住。
 * - 角色卡 / 战役角色卡 / 位置 / 数值列**直接落库**（造前置状态）：它们的写接口分别由
 *   `CampaignCharacterFlowTest` / `PositionFlowTest` 覆盖，这里只关心移动管理器的行为；
 *   角色卡本身走真实建卡接口（NPC / 玩家两类都要真）。
 * - **NPC 双轨（D95）用例**（第 10~11 条）：NPC 卡走真实「建卡 → 启用 → 拉卡进战役」，
 *   副本行由生产链路（拉卡即镜像）产生；副本行 / 实际卡的数值列直插库，用来模拟
 *   「战役内伤害已改副本」与「实际卡是另一套值」这两种修 bug 必须区分开的现场。
 * - 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）。
 */
class MovementManagerFlowTest extends AbstractApiTest {

    // ==================== 1：带 pathCells 的 MOVE 触发格增减益 ====================

    /**
     * 契约 §5.1 第 1 条：格实例（`HEALTH_POINT -2`、剩 3）→ 角色带路径经过该格移动 →
     *
     * - `/buffs?targetType=CHARACTER` 出现该角色实例（`remainingRounds = 3`）；
     * - 角色 HP −2（即时结算）；
     * - `action.staminaCost` = 路径每格 `moveCost` 之和（不是只扣目标格）；
     * - 回执 `triggeredBuffs` 含该定义；
     * - **格实例行仍在**（触发不消耗格实例，§5.2 末条）。
     *
     * 最后顺手钉住「其它行动 `triggeredBuffs` 是 null」：{@code END_TURN} 的回执必须是 `null`
     * （契约 §2：只 `MOVE` 返回数组）。
     */
    @Test
    void moveWithPathCellsTriggersCellBuffAndAccumulatesStamina() {
        World shell = newWorldShell("path");
        String buffId = createBuff(shell.token(), "毒沼", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));
        String buffCell = cellIdAt(shell.token(), shell.mapId(), 0, 1);
        attachOk(shell.token(), shell.mapId(), buffCell, buffId, 3);
        // 路径 (0,0) → (0,1)[2 点] → (0,2)[1 点]：总消耗 3，能区分「按路径和」与「只扣目标格 1」
        setCell(shell.mapId(), 0, 1, 1, 2);
        setCell(shell.mapId(), 0, 2, 1, 1);
        World world = asCampaign(shell, "路径触发团");

        String card = createNpcCard(world.token(), "踩毒者");
        String cc = campaignCharacter(world.campaignId(), card);
        setCharacter(card, 5, 0, 10, 10);
        place(card, world.mapId(), 0, 0);

        Map<String, Object> action = data(moveOk(world.token(), world.campaignId(), body(
                "actionType", "MOVE", "actorCampaignCharacterId", cc,
                "toRowNo", 0, "toColNo", 2,
                "pathCells", List.of(cell(0, 1), cell(0, 2)))));

        assertThat(action.get("actionType")).isEqualTo("MOVE");
        assertThat(action.get("battleId")).as("没有进行中战斗 → 战役层行动").isNull();
        assertThat(action.get("staminaCost")).as("= 进入 (0,1) 的 2 + 进入 (0,2) 的 1").isEqualTo(3);
        List<Map<String, Object>> triggered = listOfMap(action, "triggeredBuffs");
        assertThat(triggered).as("途经格触发一条").hasSize(1);
        assertThat(triggered.get(0).get("buffId")).isEqualTo(buffId);
        assertThat(triggered.get(0).get("buffName")).isEqualTo("毒沼_" + suffix);
        assertThat(triggered.get(0).get("buffCategory")).isEqualTo("DEBUFF");
        assertThat(triggered.get(0).get("remainingRounds")).as("= 格实例的 remainingRounds").isEqualTo(3);

        Map<String, Object> instance = characterBuff(world.token(), world.campaignId(), cc, buffId);
        assertThat(instance.get("targetType")).isEqualTo("CHARACTER");
        assertThat(instance.get("remainingRounds")).isEqualTo(3);
        assertThat(healthOf(card)).as("即时结算 −2").isEqualTo(8);
        assertThat(mapCellBuffInstanceCount(world.campaignId())).as("格实例不消耗（可反复触发）").isEqualTo(1);
        assertThat(positionOf(card, world.mapId())).as("位置落到目标格").containsExactly(0, 2);
        assertThat(actionCount(world.campaignId())).isEqualTo(1);

        // 契约 §2：其它行动的 triggeredBuffs 是 null（不是空数组）
        Map<String, Object> endTurn = data(post("/api/campaigns/" + world.campaignId() + "/actions",
                body("actionType", "END_TURN", "actorCampaignCharacterId", cc), world.token()));
        assertThat(endTurn.get("triggeredBuffs")).as("非 MOVE 行动不给数组").isNull();
    }

    // ==================== 2：未传路径 → 后端最短路径照样触发 ====================

    /**
     * 契约 §5.1 第 2 条：不传 `pathCells`（AI / 旧调用方）→ 后端按 8 邻最短路径算，经过带 buff 的
     * **目标格**时同样触发。目标放在 buff 格上，最短路径必然包含它（不依赖 tie-break）。
     */
    @Test
    void moveWithoutPathCellsUsesBackendShortestPathAndStillTriggers() {
        World shell = newWorldShell("shortest");
        String buffId = createBuff(shell.token(), "目标毒格", "DEBUFF", 4,
                List.of(effect("HEALTH_POINT", null, -2)));
        String buffCell = cellIdAt(shell.token(), shell.mapId(), 0, 1);
        attachOk(shell.token(), shell.mapId(), buffCell, buffId, 4);
        World world = asCampaign(shell, "最短路径团");

        String card = createNpcCard(world.token(), "旧调用方");
        String cc = campaignCharacter(world.campaignId(), card);
        setCharacter(card, 5, 0, 10, 10);
        place(card, world.mapId(), 0, 0);

        Map<String, Object> action = data(moveOk(world.token(), world.campaignId(), body(
                "actionType", "MOVE", "actorCampaignCharacterId", cc,
                "toRowNo", 0, "toColNo", 1)));

        assertThat(action.get("staminaCost")).as("默认 move_cost = 1").isEqualTo(1);
        List<Map<String, Object>> triggered = listOfMap(action, "triggeredBuffs");
        assertThat(triggered).as("最短路径经过目标格 → 照样触发").hasSize(1);
        assertThat(triggered.get(0).get("buffId")).isEqualTo(buffId);
        assertThat(triggered.get(0).get("remainingRounds")).isEqualTo(4);
        assertThat(healthOf(card)).isEqualTo(8);
        assertThat(characterBuff(world.token(), world.campaignId(), cc, buffId).get("remainingRounds"))
                .isEqualTo(4);
    }

    // ==================== 3：同次移动按 buffId 去重 ====================

    /**
     * 契约 §5.1 第 3 条：同一条增减益挂在路径上两格（剩 3 / 剩 5）→
     *
     * - 角色身上**只有 1 行**、`remainingRounds = 5`（取最大）；
     * - 即时效果**只结算一次**（HP 10 → 8，不是 6）；
     * - 回执只有 1 条；两格的格实例都还在。
     */
    @Test
    void sameBuffOnTwoPathCellsTriggersOnceWithMaxRoundsAndSettlesOnce() {
        World shell = newWorldShell("dedupe");
        String buffId = createBuff(shell.token(), "连片毒沼", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));
        attachOk(shell.token(), shell.mapId(), cellIdAt(shell.token(), shell.mapId(), 0, 1), buffId, 3);
        attachOk(shell.token(), shell.mapId(), cellIdAt(shell.token(), shell.mapId(), 0, 2), buffId, 5);
        World world = asCampaign(shell, "去重团");

        String card = createNpcCard(world.token(), "连踩两脚");
        String cc = campaignCharacter(world.campaignId(), card);
        setCharacter(card, 5, 0, 10, 10);
        place(card, world.mapId(), 0, 0);

        Map<String, Object> action = data(moveOk(world.token(), world.campaignId(), body(
                "actionType", "MOVE", "actorCampaignCharacterId", cc,
                "toRowNo", 0, "toColNo", 2,
                "pathCells", List.of(cell(0, 1), cell(0, 2)))));

        assertThat(action.get("staminaCost")).isEqualTo(2);
        List<Map<String, Object>> triggered = listOfMap(action, "triggeredBuffs");
        assertThat(triggered).as("同 buffId 只触发一次").hasSize(1);
        assertThat(triggered.get(0).get("remainingRounds")).as("取路径上的最大剩余回合").isEqualTo(5);
        assertThat(characterBuffRowCount(world.campaignId())).as("角色身上只有 1 行").isEqualTo(1);
        assertThat(characterBuff(world.token(), world.campaignId(), cc, buffId).get("remainingRounds"))
                .isEqualTo(5);
        assertThat(healthOf(card)).as("即时效果只结算一次（8 而不是 6）").isEqualTo(8);
        assertThat(mapCellBuffInstanceCount(world.campaignId())).as("两个格实例都还在").isEqualTo(2);
    }

    // ==================== 4：已有同增减益旧行 → 刷新 ====================

    /**
     * 契约 §5.1 第 4 条：已有同增减益旧行（手动加了 9 回合）→ 移动触发后**刷新为格实例的 3 回合**
     * （不是保留 9、也不是取大）。即时效果每次都结算，所以 HP 会再 −2。
     *
     * 用真实施加接口造旧行（§70.7 的店家手动施加），与移动触发走同一张表、同一个唯一键 ——
     * 这条同时证明「§28 R4 同目标恒一行」在两个入口之间真的成立。
     */
    @Test
    void existingCharacterBuffIsRefreshedToCellInstanceRounds() {
        World shell = newWorldShell("refresh");
        String buffId = createBuff(shell.token(), "刷新毒", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));
        attachOk(shell.token(), shell.mapId(), cellIdAt(shell.token(), shell.mapId(), 0, 1), buffId, 3);
        World world = asCampaign(shell, "刷新团");

        String card = createNpcCard(world.token(), "已有毒者");
        String cc = campaignCharacter(world.campaignId(), card);
        setCharacter(card, 5, 0, 10, 10);
        place(card, world.mapId(), 0, 0);

        Map<String, Object> applied = data(post("/api/campaigns/" + world.campaignId() + "/buffs",
                body("campaignCharacterId", cc, "buffId", buffId, "durationRounds", 9), world.token()));
        assertThat(applied.get("remainingRounds")).as("旧行 = 9 回合").isEqualTo(9);
        assertThat(healthOf(card)).as("手动施加先结算一次").isEqualTo(8);
        assertThat(characterBuffRowCount(world.campaignId())).isEqualTo(1);

        Map<String, Object> action = data(moveOk(world.token(), world.campaignId(), body(
                "actionType", "MOVE", "actorCampaignCharacterId", cc,
                "toRowNo", 0, "toColNo", 1, "pathCells", List.of(cell(0, 1)))));
        assertThat(listOfMap(action, "triggeredBuffs").get(0).get("remainingRounds")).isEqualTo(3);
        assertThat(characterBuffRowCount(world.campaignId())).as("还是同一行（upsert）").isEqualTo(1);
        assertThat(characterBuff(world.token(), world.campaignId(), cc, buffId).get("remainingRounds"))
                .as("刷新为格实例的剩余回合（不是保留 9）").isEqualTo(3);
        assertThat(healthOf(card)).as("即时效果每次触发都结算").isEqualTo(6);
    }

    // ==================== 5：路径权威（比最短路径更长的合法绕行） ====================

    /**
     * 契约 §5.1 第 5 条：给一条**比最短路径更长**的合法绕行 → `staminaCost` = 该路径和（6，不是最短 2）、
     * 终点正确、**绕行格上的 buff 被触发**（证明后端没有重算最短路径）。
     *
     * 直路：`(0,1)[1] + (0,2)[1] = 2`；绕行：`(0,1)[1] + (1,1)[2] + (1,2)[2] + (0,2)[1] = 6`。
     * buff 挂在**只有绕行才经过**的 `(1,2)` 上——最短路径不可能踩到它。
     */
    @Test
    void requestedPathIsAuthoritativeEvenWhenLongerThanShortest() {
        World shell = newWorldShell("authority");
        String buffId = createBuff(shell.token(), "绕行毒", "DEBUFF", 4,
                List.of(effect("HEALTH_POINT", null, -2)));
        attachOk(shell.token(), shell.mapId(), cellIdAt(shell.token(), shell.mapId(), 1, 2), buffId, 4);
        setCell(shell.mapId(), 0, 1, 1, 1);
        setCell(shell.mapId(), 0, 2, 1, 1);
        setCell(shell.mapId(), 1, 1, 1, 2);
        setCell(shell.mapId(), 1, 2, 1, 2);
        World world = asCampaign(shell, "路径权威团");

        String card = createNpcCard(world.token(), "绕行者");
        String cc = campaignCharacter(world.campaignId(), card);
        setCharacter(card, 5, 0, 10, 10);
        place(card, world.mapId(), 0, 0);

        Map<String, Object> action = data(moveOk(world.token(), world.campaignId(), body(
                "actionType", "MOVE", "actorCampaignCharacterId", cc,
                "toRowNo", 0, "toColNo", 2,
                "pathCells", List.of(cell(0, 1), cell(1, 1), cell(1, 2), cell(0, 2)))));

        assertThat(action.get("staminaCost")).as("= 前端路径和 1+2+2+1（最短路径是 2）").isEqualTo(6);
        assertThat(staminaOf(card)).as("10 − 6").isEqualTo(4);
        assertThat(positionOf(card, world.mapId())).containsExactly(0, 2);
        List<Map<String, Object>> triggered = listOfMap(action, "triggeredBuffs");
        assertThat(triggered).as("绕行格 (1,2) 上的 buff 被触发 → 后端没重算最短路径").hasSize(1);
        assertThat(triggered.get(0).get("buffId")).isEqualTo(buffId);
        assertThat(healthOf(card)).isEqualTo(8);
    }

    // ==================== 6：路径校验负控组 ====================

    /**
     * 契约 §5.1 第 6 条 / §3 判序：非相邻 `40000`、重复格 `40000`、终点不符 `40000`、
     * 中途不可通行 `40000`、中途被别的角色占 `40913`。
     *
     * 每条都断言**位置 / 体力 / 行动记录 / 角色增减益全不变**（§3 末条：失败全回滚）——
     * 一个「先扣体力再校验路径」的坏实现会被这四条里任意一条抓住。
     */
    @Test
    void requestedPathValidationRejectsBadPathsWithoutSideEffects() {
        World shell = newWorldShell("reject");
        World world = asCampaign(shell, "路径校验团");

        String card = createNpcCard(world.token(), "被校验者");
        String cc = campaignCharacter(world.campaignId(), card);
        setCharacter(card, 5, 0, 10, 10);
        place(card, world.mapId(), 0, 0);
        // 挡住 (1,1) 作为「中途不可通行」；另一个角色占住 (1,2) 作为「中途被占」
        setCell(world.mapId(), 1, 1, 0, 1);
        String blockerCard = createNpcCard(world.token(), "占位者");
        campaignCharacter(world.campaignId(), blockerCard);
        place(blockerCard, world.mapId(), 1, 2);

        // ① 首格与当前位置不相邻
        assertError(move(world.token(), world.campaignId(), body(
                        "actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 0, "toColNo", 2,
                        "pathCells", List.of(cell(0, 2)))),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // ② 路径内重复同一格（不连续的重复，避免先被「相邻」判走）
        assertError(move(world.token(), world.campaignId(), body(
                        "actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 0, "toColNo", 2,
                        "pathCells", List.of(cell(0, 1), cell(0, 2), cell(0, 1), cell(0, 2)))),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // ③ 最后一格 ≠ 请求的目标格
        assertError(move(world.token(), world.campaignId(), body(
                        "actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 0, "toColNo", 1,
                        "pathCells", List.of(cell(0, 1), cell(0, 2)))),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // ④ 中途格不可通行
        assertError(move(world.token(), world.campaignId(), body(
                        "actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 0, "toColNo", 2,
                        "pathCells", List.of(cell(0, 1), cell(1, 1), cell(0, 2)))),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // ⑤ 中途格被别的角色占
        assertError(move(world.token(), world.campaignId(), body(
                        "actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 0, "toColNo", 2,
                        "pathCells", List.of(cell(0, 1), cell(1, 2), cell(0, 2)))),
                HttpStatus.CONFLICT, ErrorCode.CELL_OCCUPIED_BY_CHARACTER);

        assertThat(positionOf(card, world.mapId())).as("位置不变").containsExactly(0, 0);
        assertThat(staminaOf(card)).as("体力不变（没被路径校验前先扣）").isEqualTo(10);
        assertThat(actionCount(world.campaignId())).as("一条行动记录都不许落").isZero();
        assertThat(characterBuffRowCount(world.campaignId())).as("角色增减益不变").isZero();
    }

    // ==================== 7：战役隔离 ====================

    /**
     * 契约 §5.1 第 7 条：同一张地图上两个战役各自物化格实例 → A 战役角色移动**只触发 A 的实例**，
     * B 战役角色无变化。
     *
     * 两个战役由同一个店家开（同一剧本可开多个团）；模板在两次建团时都还在，
     * 所以 `MAP_CELL` 实例行各有一份——这正是「按 `campaign_id` 隔离」要证明的形状。
     */
    @Test
    void cellBuffsAreIsolatedPerCampaign() {
        World shell = newWorldShell("isolation");
        String buffId = createBuff(shell.token(), "隔离毒", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));
        attachOk(shell.token(), shell.mapId(), cellIdAt(shell.token(), shell.mapId(), 0, 1), buffId, 3);
        World campaignA = asCampaign(shell, "隔离团A");
        World campaignB = asCampaign(shell, "隔离团B");
        assertThat(mapCellBuffInstanceCount(campaignA.campaignId())).as("A 已物化").isEqualTo(1);
        assertThat(mapCellBuffInstanceCount(campaignB.campaignId())).as("B 已物化").isEqualTo(1);

        String cardA = createNpcCard(campaignA.token(), "甲团角色");
        String ccA = campaignCharacter(campaignA.campaignId(), cardA);
        setCharacter(cardA, 5, 0, 10, 10);
        place(cardA, campaignA.mapId(), 0, 0);

        String cardB = createNpcCard(campaignA.token(), "乙团角色");
        String ccB = campaignCharacter(campaignB.campaignId(), cardB);
        setCharacter(cardB, 5, 0, 10, 10);
        place(cardB, campaignB.mapId(), 2, 2);

        Map<String, Object> action = data(moveOk(campaignA.token(), campaignA.campaignId(), body(
                "actionType", "MOVE", "actorCampaignCharacterId", ccA,
                "toRowNo", 0, "toColNo", 1, "pathCells", List.of(cell(0, 1)))));
        assertThat(listOfMap(action, "triggeredBuffs")).hasSize(1);

        assertThat(characterBuffRowCount(campaignA.campaignId())).as("只挂到 A 的角色").isEqualTo(1);
        assertThat(characterBuffRowCount(campaignB.campaignId())).as("B 战役一条都不该有").isZero();
        assertThat(healthOf(cardA)).as("A 角色被扣血").isEqualTo(8);
        assertThat(healthOf(cardB)).as("B 角色无变化").isEqualTo(10);
        assertThat(mapCellBuffInstanceCount(campaignB.campaignId())).as("B 的格实例也还在").isEqualTo(1);
    }

    // ==================== 8：战斗上下文 + NPC / 玩家卡都触发 ====================

    /**
     * 契约 §5.1 第 8 条（用户拍板：所有角色都触发、无豁免）：进行中的战斗内 MOVE（带 `battleId`）
     * 触发格增减益；**NPC 与玩家卡都触发**。
     *
     * 两条 MOVE 分别用「店家操作自己名下 NPC」与「玩家操作自己的卡」两种真实权限路径，
     * 并且都断言回执 `battleId` 非空（证明走的是战斗上下文，而不是战役层分支）。
     */
    @Test
    void battleContextMoveTriggersForNpcAndPlayerCards() {
        World shell = newWorldShell("kinds");
        String npcBuff = createBuff(shell.token(), "NPC 毒", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));
        String playerBuff = createBuff(shell.token(), "玩家毒", "DEBUFF", 2,
                List.of(effect("HEALTH_POINT", null, -2)));
        attachOk(shell.token(), shell.mapId(), cellIdAt(shell.token(), shell.mapId(), 0, 1), npcBuff, 3);
        attachOk(shell.token(), shell.mapId(), cellIdAt(shell.token(), shell.mapId(), 2, 1), playerBuff, 2);
        World world = asCampaign(shell, "类别团");

        // NPC（店家名下）与玩家卡（玩家名下）都走真实建卡接口
        String npcCard = createNpcCard(world.token(), "NPC行者");
        String playerToken = createPlayerToken("it_b77_player_" + suffix);
        joinCampaign(world, playerToken);
        String playerCard = data(post("/api/characters",
                body("characterName", "玩家行者_" + suffix, "gender", "M", "raceId", fixtureRaceId()),
                playerToken)).get("characterId").toString();

        String npcCc = campaignCharacter(world.campaignId(), npcCard);
        String playerCc = campaignCharacter(world.campaignId(), playerCard);
        setCharacter(npcCard, 5, 0, 10, 10);
        setCharacter(playerCard, 5, 0, 10, 10);
        place(npcCard, world.mapId(), 0, 0);
        place(playerCard, world.mapId(), 2, 2);

        String battleId = startBattle(world.token(), world.campaignId(), world.mapId());
        addParticipant(world.token(), battleId, npcCc);
        addParticipant(world.token(), battleId, playerCc);

        // NPC：店家操作自己名下的 NPC 卡
        Map<String, Object> npcAction = data(moveOk(world.token(), world.campaignId(), body(
                "actionType", "MOVE", "actorCampaignCharacterId", npcCc, "battleId", battleId,
                "toRowNo", 0, "toColNo", 1, "pathCells", List.of(cell(0, 1)))));
        assertThat(npcAction.get("battleId")).as("战斗上下文").isEqualTo(battleId);
        assertThat(listOfMap(npcAction, "triggeredBuffs")).hasSize(1);
        assertThat(healthOf(npcCard)).as("NPC 也触发（无豁免）").isEqualTo(8);
        assertThat(characterBuff(world.token(), world.campaignId(), npcCc, npcBuff).get("remainingRounds"))
                .isEqualTo(3);

        // 玩家：玩家操作自己的卡（不代打）
        Map<String, Object> playerAction = data(moveOk(playerToken, world.campaignId(), body(
                "actionType", "MOVE", "actorCampaignCharacterId", playerCc, "battleId", battleId,
                "toRowNo", 2, "toColNo", 1, "pathCells", List.of(cell(2, 1)))));
        assertThat(playerAction.get("battleId")).as("同一场战斗的上下文").isEqualTo(battleId);
        List<Map<String, Object>> playerTriggered = listOfMap(playerAction, "triggeredBuffs");
        assertThat(playerTriggered).hasSize(1);
        assertThat(playerTriggered.get(0).get("buffId")).isEqualTo(playerBuff);
        assertThat(playerTriggered.get(0).get("remainingRounds")).isEqualTo(2);
        assertThat(healthOf(playerCard)).as("玩家卡也触发").isEqualTo(8);
        assertThat(characterBuff(world.token(), world.campaignId(), playerCc, playerBuff).get("remainingRounds"))
                .isEqualTo(2);
    }

    // ==================== 9：新建战役（还没有已结束场次）也能走战役层 MOVE ====================

    /**
     * 批次 77 冒烟第 116 条回归（独立验证 P1）：**刚建的战役还没有已结束场次**，
     * `current_chapter_no = 1` 且第 1 章有图 → 无战斗 MOVE 带 `pathCells` 必须能走。
     *
     * 旧实现的地图取「最新**已结束场次**的 `progress_chapter_id` 对应地图」→ 新战役没有场次
     * → `mapId = null` → `400/40000「战役还没有可用的地图（最新进度章节未定），不能移动」`。
     * 批次 77 前端统一走战役层 MOVE 后，新团桌面直接不能移动。修法见
     * `BattleService#campaignActionContext`：地图改按 `current_chapter_no → T_CHAPTER → T_MAP`
     * 取（与 `/board` 同一口径，§64.2 / §74 修订）。
     *
     * 修复前这条**必然红**（400/40000，连触发断言都走不到）；修复后断言：
     * 200、`battleId = null`（确实是战役层动作）、`staminaCost` = 路径每格和、位置落到目标格、
     * 途经格的格增减益照常触发（新战役物化 → 触发链一起验）。
     */
    @Test
    void brandNewCampaignWithoutFinishedSessionCanMove() {
        World shell = newWorldShell("no-session");
        String buffId = createBuff(shell.token(), "首章毒", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));
        attachOk(shell.token(), shell.mapId(), cellIdAt(shell.token(), shell.mapId(), 0, 1), buffId, 3);
        setCell(shell.mapId(), 0, 1, 1, 2);
        // 关键：只建战役，**不建也不结束场次**（冒烟第 116 条的现场）
        World world = createCampaignOnly(shell, "无场次团");

        // 夹具前提（负责把「为什么旧实现会红」钉住）：进度章节 = 1、本章有图、但没有任何已结束场次
        assertThat(jdbc.queryForObject("select current_chapter_no from public.t_campaign"
                        + " where campaign_id = ?", Integer.class, world.campaignId()))
                .as("开团 = 第 1 章").isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from public.t_session"
                        + " where campaign_id = ? and status = 'FINISHED'", Integer.class, world.campaignId()))
                .as("还没有已结束场次（旧实现的地图来源会是 null）").isZero();

        String card = createNpcCard(world.token(), "新团行者");
        String cc = campaignCharacter(world.campaignId(), card);
        setCharacter(card, 5, 0, 10, 10);
        place(card, world.mapId(), 0, 0);

        Map<String, Object> action = data(moveOk(world.token(), world.campaignId(), body(
                "actionType", "MOVE", "actorCampaignCharacterId", cc,
                "toRowNo", 0, "toColNo", 1, "pathCells", List.of(cell(0, 1)))));

        assertThat(action.get("battleId")).as("没有进行中战斗 → 战役层动作").isNull();
        assertThat(action.get("staminaCost")).as("= 进入 (0,1) 的 moveCost 2").isEqualTo(2);
        assertThat(positionOf(card, world.mapId())).containsExactly(0, 1);
        List<Map<String, Object>> triggered = listOfMap(action, "triggeredBuffs");
        assertThat(triggered).as("新战役同样物化格实例并触发").hasSize(1);
        assertThat(triggered.get(0).get("buffId")).isEqualTo(buffId);
        assertThat(healthOf(card)).isEqualTo(8);
        assertThat(actionCount(world.campaignId())).isEqualTo(1);
    }

    // ==================== 10~11：D95 双轨 P1（NPC 即时结算读 / 写必须都在副本） ====================

    /**
     * 批次 77 独立验证 P1 回归（D95 既有缺陷，移动触发后暴露）：**NPC 走副本**时，移动扣掉的体力
     * 不能被即时结算「退回」，副本 HP 也必须以**副本当前值**为基（不是实际卡）。
     *
     * 修复前 {@code CampaignBuffService#settleInstantEffects} 用 `T_CHARACTER`（实际卡）读当前值，
     * 却把结果写回副本：① 本次移动扣的体力被实际卡值覆盖（回执 `staminaCost` 对，但副本体力没扣）；
     * ② 副本 HP 按实际卡重算（可把战役内伤害洗掉）。
     *
     * 夹具刻意让**实际卡值 ≠ 副本值**，这样「读了哪张表」在结果上可区分：
     * 副本 stamina 6 / HP 4；实际卡 stamina 99 / HP 99。路径消耗 4 且途经 HP−2 格 →
     * 副本 stamina = 2、HP = 2；实际卡两列仍是 99（NPC 的战役内数值一滴都不写实际卡）。
     */
    @Test
    void npcMoveThroughBuffKeepsStaminaDeductionAndUsesSnapshotValues() {
        World shell = newWorldShell("npc-snapshot");
        String buffId = createBuff(shell.token(), "副本毒", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));
        attachOk(shell.token(), shell.mapId(), cellIdAt(shell.token(), shell.mapId(), 0, 1), buffId, 3);
        setCell(shell.mapId(), 0, 1, 1, 2);
        setCell(shell.mapId(), 0, 2, 1, 2);
        World world = asCampaign(shell, "副本结算团");

        String card = createEnabledNpcCard(world.token(), "副本行者");
        // 走真实拉卡接口 → D95「拉卡即镜像」：副本行在这里出现（读 / 写都该是这张表）
        String cc = addCardToCampaign(world, card);
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("update public.t_campaign_character_snapshot set health = 4, max_health = 10,"
                        + " stamina = 6, max_stamina = 10, spirit = 3, max_spirit = 10,"
                        + " mind = 1, profession_point = 7, updated_at = ? where campaign_character_id = ?",
                now, cc);
        // 实际卡改成完全不同的值：修复前它会被读进结算并写回副本（体力"退回"、HP 被重算）
        jdbc.update("update public.t_character set health_point = 99, max_health_point = 100,"
                + " stamina_point = 99, max_stamina_point = 100, updated_at = ? where character_id = ?",
                now, card);
        place(card, world.mapId(), 0, 0);

        Map<String, Object> action = data(moveOk(world.token(), world.campaignId(), body(
                "actionType", "MOVE", "actorCampaignCharacterId", cc,
                "toRowNo", 0, "toColNo", 2,
                "pathCells", List.of(cell(0, 1), cell(0, 2)))));

        assertThat(action.get("staminaCost")).as("= 路径进入消耗 2 + 2").isEqualTo(4);
        assertThat(listOfMap(action, "triggeredBuffs")).hasSize(1);
        assertThat(snapshotInt(cc, "stamina"))
                .as("副本体力 6 − 4 = 2（修复前被实际卡 99 覆盖，等于没扣）").isEqualTo(2);
        assertThat(snapshotInt(cc, "health"))
                .as("副本 HP 4 − 2 = 2（修复前按实际卡 99 为基重算）").isEqualTo(2);
        assertThat(snapshotInt(cc, "spirit")).as("未被本 buff 触及的副本列保持原值").isEqualTo(3);
        assertThat(snapshotInt(cc, "profession_point")).isEqualTo(7);
        // NPC 的战役内数值不写实际卡
        assertThat(columnOf(card, "stamina_point")).as("实际卡体力不动").isEqualTo(99);
        assertThat(columnOf(card, "health_point")).as("实际卡 HP 不动").isEqualTo(99);
        assertThat(combatStatusOf(cc)).as("HP 2 > 0 → 仍可战斗").isEqualTo("FIGHTABLE");
    }

    /**
     * 同一 P1 的**手动施加**面（同一段即时结算代码）：副本 HP 已因战役内伤害变成 2、其它列是
     * 战役内的值；此时施加一条 HP−2 的增减益 →
     *
     * - 副本 HP = **0** 且 `combat_status = UNFIGHTABLE`（修复前按实际卡 HP 4 算成 2，不会倒下）；
     * - 副本 stamina / spirit / mind / profession 列**不被实际卡值重置**；
     * - 实际卡的五列一律不变。
     *
     * 这条同时覆盖「本修法顺带修掉『店家手动施加会重置副本体力 / 其它点数』」这条既有问题。
     */
    @Test
    void npcInstantBuffSettlesOnSnapshotWithoutResettingOtherColumns() {
        World shell = newWorldShell("npc-settle");
        World world = asCampaign(shell, "副本受术团");
        String buffId = createBuff(world.token(), "副本重击", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));

        String card = createEnabledNpcCard(world.token(), "副本受术");
        String cc = addCardToCampaign(world, card);
        LocalDateTime now = LocalDateTime.now();
        // 模拟「战役内伤害已经扣过副本」：副本 HP 2，其它列是战役内的值
        jdbc.update("update public.t_campaign_character_snapshot set health = 2, max_health = 10,"
                        + " stamina = 6, max_stamina = 10, spirit = 5, max_spirit = 10,"
                        + " mind = 2, profession_point = 4, updated_at = ? where campaign_character_id = ?",
                now, cc);
        // 实际卡是另一套值（修复前会被读进来写回副本）
        jdbc.update("update public.t_character set health_point = 4, max_health_point = 10,"
                        + " stamina_point = 9, spirit_point = 3, mind_point = 1, profession_point = 7,"
                        + " updated_at = ? where character_id = ?", now, card);

        Map<String, Object> applied = data(post("/api/campaigns/" + world.campaignId() + "/buffs",
                body("campaignCharacterId", cc, "buffId", buffId, "durationRounds", 3), world.token()));

        assertThat(applied.get("remainingRounds")).as("手动施加走同一段即时结算").isEqualTo(3);
        assertThat(snapshotInt(cc, "health")).as("副本 HP 2 − 2 = 0（修复前按实际卡 4 算成 2）").isZero();
        assertThat(combatStatusOf(cc)).as("副本 HP 归零 → 该战役该角色不可战斗")
                .isEqualTo("UNFIGHTABLE");
        assertThat(snapshotInt(cc, "stamina")).as("副本体力 6 不被实际卡 9 重置").isEqualTo(6);
        assertThat(snapshotInt(cc, "spirit")).as("副本精神 5 不被实际卡 3 重置").isEqualTo(5);
        assertThat(snapshotInt(cc, "mind")).as("副本心灵点 2 不被实际卡 1 重置").isEqualTo(2);
        assertThat(snapshotInt(cc, "profession_point")).as("副本职业点 4 不被实际卡 7 重置").isEqualTo(4);
        // 实际卡五列一个字节都不动
        assertThat(columnOf(card, "health_point")).isEqualTo(4);
        assertThat(columnOf(card, "stamina_point")).isEqualTo(9);
        assertThat(columnOf(card, "spirit_point")).isEqualTo(3);
        assertThat(columnOf(card, "mind_point")).isEqualTo(1);
        assertThat(columnOf(card, "profession_point")).isEqualTo(7);
    }

    // ==================== 批次 121：进出建筑必须经过入口 ====================

    /**
     * 契约 §16 规则 1（批次 121 接到 MOVE）：**建筑外 → 非入口建筑格** → `40909`。
     *
     * <p>楼 A 是 2×1：落位 (1,0) 的 (1,0) 是普通格、(1,1) 是入口。角色在楼外 (0,0)，直接踩 (1,0)
     * 必须被拒；位置 / 行动行一个都不写。
     */
    @Test
    void moveOutsideCannotEnterNonEntranceBuildingCell() {
        World shell = newWorldShell("bld_noentrance", 3, 3);
        String buildingId = newBuilding(shell.token(), "无门楼",
                List.of(shapeCell(0, 0, 0), shapeCell(0, 1, 1)));
        placeBuilding(shell.token(), shell.mapId(), buildingId, 1, 0);   // (1,0) 非入口 / (1,1) 入口
        World world = createCampaignOnly(shell, "建筑入口规则团");
        String card = createNpcCard(world.token(), "楼外角色");
        String cc = campaignCharacter(world.campaignId(), card);
        setCharacter(card, 5, 0, 10, 10);
        place(card, world.mapId(), 0, 0);

        assertError(move(world.token(), world.campaignId(), body(
                        "actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 1, "toColNo", 0,
                        "pathCells", List.of(cell(1, 0)))),
                HttpStatus.CONFLICT, ErrorCode.OUTSIDE_CANNOT_WALK_BUILDING);
        assertThat(positionOf(card, world.mapId())).as("被拒的移动不写位置").containsExactly(0, 0);
        assertThat(actionCount(world.campaignId())).as("被拒的移动不落行动行").isZero();
    }

    /** 契约 §16 规则 3（批次 121 接到 MOVE）：**外 → 入口 → 内部** 允许，体力 = 两格 move_cost 和。 */
    @Test
    void moveMayEnterBuildingThroughEntranceAndWalkInside() {
        World shell = newWorldShell("bld_enter", 3, 3);
        String buildingId = newBuilding(shell.token(), "单门楼",
                List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0)));
        placeBuilding(shell.token(), shell.mapId(), buildingId, 1, 0);   // (1,0) 入口 / (1,1) 内部
        World world = createCampaignOnly(shell, "进楼成功团");
        String card = createNpcCard(world.token(), "进楼角色");
        String cc = campaignCharacter(world.campaignId(), card);
        setCharacter(card, 5, 0, 10, 10);
        place(card, world.mapId(), 0, 0);

        Map<String, Object> action = data(moveOk(world.token(), world.campaignId(), body(
                "actionType", "MOVE", "actorCampaignCharacterId", cc,
                "toRowNo", 1, "toColNo", 1,
                "pathCells", List.of(cell(1, 0), cell(1, 1)))));

        assertThat(action.get("staminaCost")).as("进入 (1,0)/(1,1) 各 1 点").isEqualTo(2);
        assertThat(positionOf(card, world.mapId())).as("外→入口→内部：成功").containsExactly(1, 1);
    }

    /** 契约 §16 规则 3（批次 121 接到 MOVE）：**建筑内 → 非入口格出楼** → `40910`。 */
    @Test
    void moveInsideCannotLeaveThroughNonEntranceCell() {
        World shell = newWorldShell("bld_leave", 3, 3);
        String buildingId = newBuilding(shell.token(), "单门楼离场",
                List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0)));
        placeBuilding(shell.token(), shell.mapId(), buildingId, 1, 0);
        World world = createCampaignOnly(shell, "出楼规则团");
        String card = createNpcCard(world.token(), "楼内角色");
        String cc = campaignCharacter(world.campaignId(), card);
        setCharacter(card, 5, 0, 10, 10);
        place(card, world.mapId(), 1, 1);   // 楼内非入口格

        assertError(move(world.token(), world.campaignId(), body(
                        "actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 0, "toColNo", 0,
                        "pathCells", List.of(cell(0, 0)))),
                HttpStatus.CONFLICT, ErrorCode.INSIDE_CANNOT_LEAVE_BUILDING);
        assertThat(positionOf(card, world.mapId())).as("被拒的移动仍留在楼内").containsExactly(1, 1);
        assertThat(actionCount(world.campaignId())).as("被拒的移动不落行动行").isZero();
    }

    /**
     * 契约 §16 规则 5（批次 121 接到 MOVE）：楼 A 内 → 楼 B 内、两侧不都是入口 → `40911`。
     *
     * <p>A 的内部格 (1,1) 与 B 的内部格 (1,2) 相邻；两边的入口分别是 (1,0) / (1,3)，
     * 所以「从内部直接跨到另一栋内部」必须被拒。
     */
    @Test
    void moveBetweenBuildingsInsideWithoutBothEntrancesIsRejected() {
        World shell = newWorldShell("bld_cross", 3, 4);
        String buildingA = newBuilding(shell.token(), "甲楼",
                List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0)));
        placeBuilding(shell.token(), shell.mapId(), buildingA, 1, 0);   // (1,0) 入口 / (1,1) 内部
        String buildingB = newBuilding(shell.token(), "乙楼",
                List.of(shapeCell(0, 0, 0), shapeCell(0, 1, 1)));
        placeBuilding(shell.token(), shell.mapId(), buildingB, 1, 2);   // (1,2) 内部 / (1,3) 入口
        World world = createCampaignOnly(shell, "跨楼规则团");
        String card = createNpcCard(world.token(), "甲楼角色");
        String cc = campaignCharacter(world.campaignId(), card);
        setCharacter(card, 5, 0, 10, 10);
        place(card, world.mapId(), 1, 1);   // 甲楼内部

        assertError(move(world.token(), world.campaignId(), body(
                        "actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 1, "toColNo", 2,
                        "pathCells", List.of(cell(1, 2)))),
                HttpStatus.CONFLICT, ErrorCode.MUST_USE_ENTRANCE);
        assertThat(positionOf(card, world.mapId())).containsExactly(1, 1);
    }

    /**
     * 批次 121：**未传 `pathCells` 的回退最短路径也遵守进出建筑规则**。
     *
     * <p>楼 A 是 2×2（落位 (1,0)，唯一入口 (1,0)）。角色在楼外 (0,0)，目标楼内 (2,1)。
     * 把非法直入格 (1,1) 的 `move_cost` 设成 0：无视规则时最短是 (0,0)→(1,1)→(2,1) 共 **1** 点；
     * 遵守规则时只能先走入口 (1,0) 再斜进目标格，共 **2** 点。体力读数就是路径证据
     * （回执不回传路径数组；两种走法的斜走步数相同，所以这条只由「进出建筑规则」决定）。
     */
    @Test
    void fallbackShortestPathAlsoRespectsBuildingEntranceRules() {
        World shell = newWorldShell("bld_fallback", 3, 3);
        String buildingId = newBuilding(shell.token(), "双行楼", List.of(
                shapeCell(0, 0, 1), shapeCell(0, 1, 0),
                shapeCell(1, 0, 0), shapeCell(1, 1, 0)));
        placeBuilding(shell.token(), shell.mapId(), buildingId, 1, 0);   // 唯一入口 (1,0)
        setCell(shell.mapId(), 1, 1, 1, 0);   // 非法直入格做成「更便宜」，只有规则能拦住它
        World world = createCampaignOnly(shell, "回退路径团");
        String card = createNpcCard(world.token(), "回退角色");
        String cc = campaignCharacter(world.campaignId(), card);
        setCharacter(card, 5, 0, 10, 10);
        place(card, world.mapId(), 0, 0);

        Map<String, Object> action = data(moveOk(world.token(), world.campaignId(), body(
                "actionType", "MOVE", "actorCampaignCharacterId", cc,
                "toRowNo", 2, "toColNo", 1)));

        assertThat(action.get("staminaCost"))
                .as("必须绕到入口 (1,0)：2 点（无视规则会走便宜 1 点的非法直入）").isEqualTo(2);
        assertThat(positionOf(card, world.mapId())).containsExactly(2, 1);
    }

    // ==================== 批次 121：同等消耗时四正邻格优先 ====================

    /**
     * 批次 121：Dijkstra 的**次级键 = 斜走步数少者优先**（主口径仍是最小体力消耗）。
     *
     * <p>构造三条总消耗都是 **0** 的走法（从 (0,0) 到 (0,2)）：
     * <ul>
     *   <li>四正路线：(0,0)→(0,1)[0]→(0,2)[0]，斜走 **0** 步；</li>
     *   <li>纯斜路线：(0,0)→(1,1)[0]→(0,2)[0]，斜走 **2** 步；</li>
     *   <li>绕斜格再走正路：(0,0)→(1,1)[0]→(0,1)[0]→(0,2)[0]，斜走 **1** 步。</li>
     * </ul>
     * 三种都等价于 0 点，所以「哪条被触发」就是次级排序的直接证据：必须只触发四正路线上的那个
     * （斜路线上的格增减益在 (1,1)，四正路线上的是 (0,1)）。
     */
    @Test
    void equalCostPrefersOrthogonalStepsOverDiagonal() {
        World shell = newWorldShell("orth_first", 3, 3);
        setCell(shell.mapId(), 0, 1, 1, 0);   // 四正路线进入 (0,1)
        setCell(shell.mapId(), 0, 2, 1, 0);   // 目标格
        setCell(shell.mapId(), 1, 1, 1, 0);   // 斜路线上的中继格
        String straightBuff = createBuff(shell.token(), "正路标记", "DEBUFF", 1,
                List.of(effect("HEALTH_POINT", null, -1)));
        String diagonalBuff = createBuff(shell.token(), "斜路标记", "DEBUFF", 1,
                List.of(effect("HEALTH_POINT", null, -1)));
        attachOk(shell.token(), shell.mapId(), cellIdAt(shell.token(), shell.mapId(), 0, 1), straightBuff, 1);
        attachOk(shell.token(), shell.mapId(), cellIdAt(shell.token(), shell.mapId(), 1, 1), diagonalBuff, 1);
        World world = createCampaignOnly(shell, "正邻优先团");
        String card = createNpcCard(world.token(), "正邻角色");
        String cc = campaignCharacter(world.campaignId(), card);
        setCharacter(card, 5, 0, 10, 10);
        place(card, world.mapId(), 0, 0);

        Map<String, Object> action = data(moveOk(world.token(), world.campaignId(), body(
                "actionType", "MOVE", "actorCampaignCharacterId", cc,
                "toRowNo", 0, "toColNo", 2)));

        assertThat(action.get("staminaCost")).as("三条路线都是 0 点：取四正那条").isEqualTo(0);
        List<Map<String, Object>> triggered = listOfMap(action, "triggeredBuffs");
        assertThat(triggered).as("只经过四正路线 (0,1)，没走含斜步的路线 (1,1)").hasSize(1);
        assertThat(triggered.get(0).get("buffId")).isEqualTo(straightBuff);
    }

    // ==================== 夹具：世界 ====================

    /** 一个「店家 + 已发布已上架的 1 章剧本 + 地图 +（可选）战役」的世界。 */
    private record World(String token, String scenarioId, String chapterId, String mapId, String campaignId) {
    }

    /** 半成品世界（3×3 地图）：只有店 / 剧本 / 章节 / 地图，**还没有战役**（模板要在建战役之前挂）。 */
    private World newWorldShell(String label) {
        return newWorldShell(label, 3, 3);
    }

    /** 同上，地图尺寸可指定（建筑规则用例需要 3×4）。 */
    private World newWorldShell(String label, int rowCount, int colCount) {
        String token = createShopAndLogin("it_b77_" + label + "_" + suffix);
        String scenarioId = data(post("/api/scenarios",
                body("scenarioName", "批次77移动剧本_" + label + "_" + suffix, "scenarioSummary", "自动化测试"),
                token)).get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters",
                body("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "批次77移动书架_" + label + "_" + suffix), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "批次77移动地图_" + label + "_" + suffix,
                "rowCount", rowCount, "colCount", colCount, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        return new World(token, scenarioId, chapterId, mapId, null);
    }

    /**
     * 把半成品世界变成「已建战役 + 已推进进度章节」的世界。
     *
     * 建战役**必须**在挂完模板之后（物化发生在建战役那一刻，§70.8）。结束一场带
     * `progressChapterId` 的场次是**旧夹具习惯**（改造前战役层 MOVE 的地图取「最新已结束场次」）；
     * 现在地图已按 `current_chapter_no` 取（§74 修订），不再依赖它——新战役走
     * {@link #createCampaignOnly} 即可（见 `brandNewCampaignWithoutFinishedSessionCanMove`）。
     */
    private World asCampaign(World shell, String campaignName) {
        World world = createCampaignOnly(shell, campaignName);
        finishProgressSession(world);
        return world;
    }

    /** 只建战役（会物化第 1 章模板），**不建也不结束场次**——冒烟第 116 条「新战役」的现场。 */
    private World createCampaignOnly(World shell, String campaignName) {
        ResponseEntity<Map> resp = post("/api/campaigns",
                body("campaignName", campaignName + "_" + suffix, "scenarioId", shell.scenarioId()),
                shell.token());
        assertThat(resp.getStatusCode()).as("建战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return new World(shell.token(), shell.scenarioId(), shell.chapterId(), shell.mapId(),
                data(resp).get("campaignId").toString());
    }

    /** 建一场场次并带 `progressChapterId` 结束（旧夹具 / 老调用方场景；地图口径已不依赖它）。 */
    private void finishProgressSession(World world) {
        String sessionId = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();
        ResponseEntity<Map> finished = post("/api/sessions/" + sessionId + "/finish",
                body("progressChapterId", world.chapterId()), world.token());
        assertThat(finished.getStatusCode()).as("结束场次（写进度章节）应当成功：%s", finished.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    private String createPlayerToken(String loginName) {
        return createUserAndLogin(loginName, Roles.PLAYER);
    }

    private void joinCampaign(World world, String memberToken) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/members",
                body("userId", userIdOf(memberToken)), world.token());
        assertThat(resp.getStatusCode()).as("拉人进战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    // ==================== 夹具：增减益定义与挂靠 ====================

    private String createBuff(String token, String name, String category, Object durationRounds,
                              List<Map<String, Object>> effects) {
        Map<String, Object> body = new HashMap<>();
        body.put("buffName", name + "_" + suffix);
        body.put("buffDesc", "自动化测试");
        body.put("buffCategory", category);
        if (durationRounds != null) {
            body.put("durationRounds", durationRounds);
        }
        body.put("effects", effects);
        ResponseEntity<Map> resp = post("/api/buffs", body, token);
        assertThat(resp.getStatusCode()).as("建增减益应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buffId").toString();
    }

    private Map<String, Object> effect(String target, String attrCode, int value) {
        Map<String, Object> row = new HashMap<>();
        row.put("effectTarget", target);
        if (attrCode != null) {
            row.put("attrCode", attrCode);
        }
        row.put("effectValue", value);
        return row;
    }

    /** 某坐标的格子 id（走真实读接口，`row_no` / `col_no` **从 0 起**）。 */
    private String cellIdAt(String token, String mapId, int rowNo, int colNo) {
        return dataList(get("/api/maps/" + mapId + "/cells", token)).stream()
                .filter(cell -> Integer.valueOf(rowNo).equals(cell.get("rowNo"))
                        && Integer.valueOf(colNo).equals(cell.get("colNo")))
                .map(cell -> cell.get("mapCellId").toString())
                .findFirst()
                .orElseThrow(() -> new AssertionError("地图 " + mapId + " 上没有 (" + rowNo + "," + colNo + ")"));
    }

    // ==================== 夹具：建筑（走真实接口，物化格由 building 模块落） ====================

    /** 建筑形状里的一格：局部坐标 + 类型 + 通行 / 消耗 + 是否入口。 */
    private Map<String, Object> shapeCell(int rowNo, int colNo, int isEntrance) {
        Map<String, Object> row = new HashMap<>();
        row.put("rowNo", rowNo);
        row.put("colNo", colNo);
        row.put("cellType", MapCellTypes.GRASS);
        row.put("passable", 1);
        row.put("moveCost", 1);
        row.put("isEntrance", isEntrance);
        return row;
    }

    /** 建建筑定义（形状 = 局部坐标格集合），返回 `buildingId`。 */
    private String newBuilding(String token, String label, List<Map<String, Object>> cells) {
        ResponseEntity<Map> resp = post("/api/buildings", body(
                "buildingName", label + "_" + suffix,
                "buildingDesc", "移动建筑规则用例",
                "destructible", 1,
                "cells", cells), token);
        assertThat(resp.getStatusCode()).as("建建筑应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buildingId").toString();
    }

    /** 把建筑摆到地图上（原点 + 形状），返回 `mapBuildingId`（物化格同时落库）。 */
    private String placeBuilding(String token, String mapId, String buildingId,
                                 int originRow, int originCol) {
        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings", body(
                "buildingId", buildingId, "originRow", originRow, "originCol", originCol), token);
        assertThat(resp.getStatusCode()).as("落位应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapBuildingId").toString();
    }

    private void attachOk(String token, String mapId, String mapCellId, String buffId, int durationRounds) {
        ResponseEntity<Map> resp = put(
                "/api/maps/" + mapId + "/cells/" + mapCellId + "/buffs/" + buffId,
                body("durationRounds", durationRounds), token);
        assertThat(resp.getStatusCode()).as("挂靠模板应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    // ==================== 夹具：角色卡 / 战役角色卡 / 位置 / 数值 ====================

    private String createNpcCard(String token, String name) {
        return data(post("/api/npc-characters",
                body("characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    /** 战役角色卡（直插库：加卡的写接口与校验由 `CampaignCharacterFlowTest` 覆盖）。 */
    private String campaignCharacter(String campaignId, String characterId) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, 'ACTIVE', 'FIGHTABLE', ?, ?)",
                id, campaignId, characterId, now, now);
        return id;
    }

    /** 建 NPC 卡并**启用**：拉卡进战役要求卡自身「启用」（R4），否则 `40902`。 */
    private String createEnabledNpcCard(String token, String name) {
        String characterId = createNpcCard(token, name);
        ResponseEntity<Map> enabled = post("/api/npc-characters/" + characterId + "/enable", null, token);
        assertThat(enabled.getStatusCode()).as("启用 NPC 卡应当成功：%s", enabled.getBody())
                .isEqualTo(HttpStatus.OK);
        return characterId;
    }

    /**
     * 拉卡进战役（走真实接口 → 触发 D95「拉卡即镜像」：NPC 从这一刻起有副本行，
     * 战役内数值读写都该落在副本上）。返回 `campaignCharacterId`。
     */
    private String addCardToCampaign(World world, String characterId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/characters",
                body("characterId", characterId), world.token());
        assertThat(resp.getStatusCode()).as("拉卡进战役应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignCharacterId").toString();
    }

    /** NPC 副本行的一列（战役内数值的读 / 写都该是这张表；列名由用例写死，非外部输入）。 */
    private int snapshotInt(String campaignCharacterId, String column) {
        return jdbc.queryForObject("select coalesce(" + column + ", 0)"
                        + " from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, campaignCharacterId);
    }

    /** 实际卡 `T_CHARACTER` 的一列（证明 NPC 的战役内结算不写实际卡）。 */
    private int columnOf(String characterId, String column) {
        return jdbc.queryForObject("select coalesce(" + column + ", 0) from public.t_character"
                + " where character_id = ?", Integer.class, characterId);
    }

    private String combatStatusOf(String campaignCharacterId) {
        return jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    /** 在图上放一个 `ON_MAP` 位置行（与 `BattleFlowTest#place` 同一写法）。 */
    private void place(String characterId, String mapId, int rowNo, int colNo) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo, now, now);
    }

    /**
     * 数值列（建卡接口刻意不收数值）：等级 × 2 + 敏捷决定体力上限（`CharacterStaminaStore` 的公式），
     * 生命上限用于即时结算的封顶断言。
     */
    private void setCharacter(String characterId, int level, int agility, int health, int maxHealth) {
        jdbc.update("update public.t_character set level = ?, agility = ?,"
                        + " health_point = ?, max_health_point = ?,"
                        + " stamina_point = ?, max_stamina_point = ?, updated_at = ? where character_id = ?",
                level, agility, health, maxHealth, level * 2 + agility, level * 2 + agility,
                LocalDateTime.now(), characterId);
    }

    /** 改一格的通行 / 消耗（地图建好之后改：移动读的是 `T_MAP_CELL` 的当前值）。 */
    private void setCell(String mapId, int rowNo, int colNo, int passable, int moveCost) {
        jdbc.update("update public.t_map_cell set passable = ?, move_cost = ?"
                + " where map_id = ? and row_no = ? and col_no = ?", passable, moveCost, mapId, rowNo, colNo);
    }

    private String startBattle(String token, String campaignId, String mapId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/battles",
                body("mapId", mapId), token);
        assertThat(resp.getStatusCode()).as("建战斗应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("battleId").toString();
    }

    private void addParticipant(String token, String battleId, String campaignCharacterId) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", campaignCharacterId), token);
        assertThat(resp.getStatusCode()).as("加参战者应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    // ==================== 端点 / 断言辅助 ====================

    private ResponseEntity<Map> move(String token, String campaignId, Map<String, Object> body) {
        return post("/api/campaigns/" + campaignId + "/actions", body, token);
    }

    /** 断言移动成功并返回**响应体包装**（调用方再 `data(...)` 取 data：与既有测试习惯一致）。 */
    private ResponseEntity<Map> moveOk(String token, String campaignId, Map<String, Object> body) {
        ResponseEntity<Map> resp = move(token, campaignId, body);
        assertThat(resp.getStatusCode()).as("移动应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return resp;
    }

    /** 路径里的一格（`pathCells` 元素；坐标从 0 起）。 */
    private Map<String, Object> cell(int rowNo, int colNo) {
        return Map.of("rowNo", rowNo, "colNo", colNo);
    }

    /** 角色身上某条增减益实例行（走真实读口 `?targetType=CHARACTER`）。 */
    private Map<String, Object> characterBuff(String token, String campaignId,
                                              String campaignCharacterId, String buffId) {
        List<Map<String, Object>> matched = dataList(get(
                "/api/campaigns/" + campaignId + "/buffs?targetType=CHARACTER", token)).stream()
                .filter(row -> campaignCharacterId.equals(row.get("targetId"))
                        && buffId.equals(row.get("buffId")))
                .toList();
        assertThat(matched).as("角色身上应当恰有 1 条 buff=%s", buffId).hasSize(1);
        return matched.get(0);
    }

    private int healthOf(String characterId) {
        return jdbc.queryForObject("select coalesce(health_point, 0) from public.t_character"
                + " where character_id = ?", Integer.class, characterId);
    }

    private int staminaOf(String characterId) {
        return jdbc.queryForObject("select coalesce(stamina_point, 0) from public.t_character"
                + " where character_id = ?", Integer.class, characterId);
    }

    private List<Integer> positionOf(String characterId, String mapId) {
        Map<String, Object> row = jdbc.queryForMap(
                "select row_no, col_no from public.t_character_position"
                        + " where character_id = ? and map_id = ? and status = 'ON_MAP'",
                characterId, mapId);
        return List.of(((Number) row.get("row_no")).intValue(), ((Number) row.get("col_no")).intValue());
    }

    private int actionCount(String campaignId) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_action where campaign_id = ?",
                Integer.class, campaignId);
    }

    /** 本战役已物化的**格**增减益实例数（`MAP_CELL`）。 */
    private int mapCellBuffInstanceCount(String campaignId) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_buff"
                + " where campaign_id = ? and target_type = 'MAP_CELL'", Integer.class, campaignId);
    }

    /** 本战役已挂到角色身上的增减益实例数（`CHARACTER`）。 */
    private int characterBuffRowCount(String campaignId) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_buff"
                + " where campaign_id = ? and target_type = 'CHARACTER'", Integer.class, campaignId);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOfMap(Map<String, Object> view, String key) {
        Object value = view.get(key);
        assertThat(value).as("视图里应当有 %s 数组", key).isInstanceOf(List.class);
        return new ArrayList<>((List<Map<String, Object>>) value);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }

    /** 可变 body：`Map.of` 不收 null，而"不传某个可选字段"正是这里要表达的东西。 */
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

package com.flyfish.prd;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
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
 * 回合引擎 / 行动流水 / 战役桌面 / 对话 / 邻格 / 玩家操作自己的卡
 * 的端到端测试（口径正本：{@code docs/接口契约.md} §54）。
 *
 * ⚠️ 契约 §57 / §58 已把回合与动作整体上移战役层：
 * **回合引擎只剩战役层一份**（`T_CAMPAIGN.round_no` + `T_CAMPAIGN_CHARACTER.turn_order`），
 * 动作唯一入口是 `POST /api/campaigns/{campaignId}/actions`；本类用例的**语义**不变，
 * 夹具与调用已按新入口改写（`AbstractApiTest#postAction`）。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 严格顺序 ×2 | §57.3 / §58：按 `turn_order` 升序轮流；**非当前行动者 → `40948`** |
 * | 先手未结算兼容 | §54.13：`turn_order` 全空 → 谁都能动、**不自动推进** |
 * | 自动推进 ×2 | §57.3：全员结束回合 → `round_no + 1` + 体力 / 职业点回满 + 增益递减；**同事务** |
 * | 行动流水 ×3 | §57.4：`GET /campaigns/{id}/actions` 按 `created_at` 升序、`?roundNo=` 过滤、可见性同桌面 |
 * | 对话 SAY ×4 | §54.6 / §139：`sayText` trim 1~100（否则 `40000`）、每角色每回合最多一次（否则 `40969`）、写 `say_text`、其余行动 `null` |
 * | 邻格 ×4 | §54.7 / §54.13 / **§60.1**：`ITEM_USE` / `SKILL_CAST` 目标**切比雪夫距离** > use_range（缺省 1）或**任一方无位置** → `40949`；斜向相邻合法；移动不受限 |
 * | 玩家操作自己的卡 ×3 | §54.8：卡主可操作、**别人的卡 `40302`**、其余写端点仍店家专属 |
 * | 战役桌面 ×3 | §54.5：进度章节 / 地图 / 格子 / 落位 / 角色位置 / 战斗与当前行动者；无图 `mapId = null` |
 *
 * # 夹具纪律（沿用 `BattleFlowTest`）
 *
 * 「战役角色卡」「属性数值」「位置」在本批仍**没有对应的写接口**，所以夹具**直接落库**造前置状态；
 * 被断言的始终是被测接口与库里的真实结果。**期望值由本用例按契约自己算**，不抄实现的输出。
 *
 * # 与 AI 自动轮转的对齐
 *
 * 自动推进判定读的是「本回合（`round_no` 过滤）已有行动记录的参战者」——与
 * {@code ai/AiAutoRotationService#actedParticipantIds} 同一口径（Lead 2026-10-29 明确要求
 * 按 `round_no` 过滤、不要看历史全量）。同一参战者在**上一回合**动过，不影响本回合的轮转。
 *
 * # 口径变更：生命值 ≤ 0 的角色（契约 §75.4 / 业务规则 §32 R3）
 *
 * 两条距离用例原本把行动者 / 目标的生命值随手设成 0，新口径下会先撞鬼魂态两道闸门
 * （行动者只能 `END_TURN`、非复活物品不给 0 血目标加血），测到的就不是距离了。
 * 所以这两处的生命值夹具改为 10——判据仍是 §54.7 / §59 / §60.1 的距离。
 * 0 血角色的行为本身由 `GhostReviveRulesFlowTest` 覆盖。
 */
class BattleTurnFlowTest extends AbstractApiTest {

    // ==================== 严格顺序（已结算先手） ====================

    /**
     * §55.2 / §55.3：先手已结算 → **只有排第一的人是当前行动者**，非当前行动者 → `40948`；
     * **当前行动者可以连续行动多次**（修掉「一动作就换人」），
     * 只有 `END_TURN` 才把回合交给下一位。
     */
    @Test
    void strictTurnOrderRejectsNonCurrentActorWith40948() {
        World world = newWorld();
        Duel duel = newDuel(world, 4901);
        // 甲敏捷 9 > 乙敏捷 1 → 甲先手。血量给足，避免被一击打倒干扰轮次判定。
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 9, 0, 500, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 1, 0, 500, 10, 0);
        resolveInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());

        // 乙还排在后面 → 40948
        assertCode(attack(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc(), duel.skillId()),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);
        assertThat(actionCount(duel.battleId())).as("被拒的行动不落库").isZero();

        // 甲（当前行动者）可以行动 —— 而且是**多次**
        assertThat(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), duel.skillId())
                .getStatusCode()).as("当前行动者可以行动").isEqualTo(HttpStatus.OK);
        assertThat(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), duel.skillId())
                .getStatusCode()).as("同一角色一回合可多次行动（§55.2）").isEqualTo(HttpStatus.OK);
        assertThat(actionCount(duel.battleId())).as("两条行动都落库").isEqualTo(2);

        // 甲**没结束回合** → 乙仍然不能动
        assertCode(attack(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc(), duel.skillId()),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);

        // 甲 END_TURN → 轮到乙；此时甲再动 → 40948
        assertThat(endTurn(world.token(), duel.battleId(), duel.actorCc()).getStatusCode())
                .as("结束回合").isEqualTo(HttpStatus.OK);
        assertCode(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), duel.skillId()),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);
        assertThat(attack(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc(), duel.skillId())
                .getStatusCode()).as("轮到乙了").isEqualTo(HttpStatus.OK);
    }

    /**
     * §54.3：先手顺序就是行动顺序——先手排第二的人即使敏捷更高也不能插队；
     * 三人局里第一人动完后由**第二个**（而非任意一个）接手。
     */
    @Test
    void turnOrderFollowsInitiativeSequenceNotAgility() {
        World world = newWorld();
        String firstCharacter = newNpcCard(world.token(), "先手甲");
        String secondCharacter = newNpcCard(world.token(), "先手乙");
        String thirdCharacter = newNpcCard(world.token(), "先手丙");
        String firstCc = campaignCharacter(world.campaignId(), firstCharacter);
        String secondCc = campaignCharacter(world.campaignId(), secondCharacter);
        String thirdCc = campaignCharacter(world.campaignId(), thirdCharacter);
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId());
        for (String cc : List.of(firstCc, secondCc, thirdCc)) {
            addParticipant(world.token(), battleId, cc);
        }
        // 敏捷 9 / 5 / 1 → 顺序固定为 甲 乙 丙
        setCharacter(firstCharacter, 1, 0, 0, 0, 9, 0, 500, 10, 0);
        setCharacter(secondCharacter, 1, 0, 0, 0, 5, 0, 500, 10, 0);
        setCharacter(thirdCharacter, 1, 0, 0, 0, 1, 0, 500, 10, 0);
        String skillId = newSkill("三人局技能");
        for (String character : List.of(firstCharacter, secondCharacter, thirdCharacter)) {
            equip(character, skillId);
        }
        resolveInitiative(world.token(), battleId, firstCc, secondCc, thirdCc);

        // 丙 / 乙 想抢先 → 40948；甲可以
        assertCode(attack(world.token(), battleId, thirdCc, firstCc, skillId),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);
        assertCode(attack(world.token(), battleId, secondCc, firstCc, skillId),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);
        assertThat(attack(world.token(), battleId, firstCc, thirdCc, skillId).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 甲**没结束回合** → 乙 / 丙仍不能动（：行动不换人）
        assertCode(attack(world.token(), battleId, thirdCc, firstCc, skillId),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);
        assertCode(attack(world.token(), battleId, secondCc, thirdCc, skillId),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);

        // 甲 END_TURN → 乙；丙仍不能插队
        assertThat(endTurn(world.token(), battleId, firstCc).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertCode(attack(world.token(), battleId, thirdCc, firstCc, skillId),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);
        assertThat(attack(world.token(), battleId, secondCc, thirdCc, skillId).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 乙 END_TURN → 丙
        assertThat(endTurn(world.token(), battleId, secondCc).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertCode(attack(world.token(), battleId, firstCc, thirdCc, skillId),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);
        assertThat(attack(world.token(), battleId, thirdCc, firstCc, skillId).getStatusCode())
                .as("最后一位").isEqualTo(HttpStatus.OK);
    }

    // ==================== 先手未结算的兼容分支 ====================

    /**
     * §54.3 / §54.13（Lead 2026-10-29 明确要求保留）：**`initiative_order` 全为空 → 不强制顺序**，
     * 任何在战参战者都能行动，且**不自动推进回合**。
     *
     * 这条同时保护「旧数据 / 既有测试」：它们都是「建战斗 → 直接发行动」，从不结算先手。
     */
    @Test
    void unresolvedInitiativeAllowsAnyoneAndNeverAutoAdvances() {
        World world = newWorld();
        Duel duel = newDuel(world, 4902);
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 9, 0, 500, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 1, 0, 500, 10, 0);
        // 刻意**不**调 /initiative
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle_participant"
                + " where battle_id = ? and initiative_order is not null",
                Integer.class, duel.battleId())).as("夹具前提：先手未结算").isZero();

        // 后手位也能动（不强制顺序）
        assertThat(attack(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc(), duel.skillId())
                .getStatusCode()).as("先手未结算 → 谁都能动").isEqualTo(HttpStatus.OK);
        // 先手位同样能动（没有被"别人动过"挡住）
        assertThat(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), duel.skillId())
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        // 全员都动过也不推进回合（§54.3 末行：先手未结算不自动推进）
        assertThat(roundNoOf(duel.battleId())).as("先手未结算 → 不自动推进").isEqualTo(1);
        assertThat(actionCount(duel.battleId())).isEqualTo(2);
    }

    // ==================== 自动推进回合 ====================

    /**
     * §55.2 / §55.3：**全员都 `END_TURN` → 自动 `round + 1`**，并在同一事务里回满体力与职业点、
     * 递减本场增益（与手工 `rounds/next` 同一份实现）。
     *
     * 的口径变更：**行动本身不推进回合**（一回合可多动作），推进只由 `END_TURN` 触发。
     *
     * 体力上限 = 等级 3 × 2 + 敏捷 4 = 10；职业点上限 = floor(职业等级 / 10) + 1——
     * 无职业（职业等级空按 0）→ **1**（批次 121 公式修订；与本类角色等级 3 无关）。
     */
    @Test
    void autoAdvancesRoundAndRefillsWhenEveryActorHasActed() {
        World world = newWorld();
        Duel duel = newDuel(world, 4903);
        setCharacter(duel.actorCharacter(), 3, 0, 0, 0, 4, 0, 500, 0, 0);   // 体力 0 / 职业点 0
        setCharacter(duel.targetCharacter(), 2, 0, 0, 0, 1, 0, 500, 0, 0);
        resolveInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());

        // 一条持续 2 回合的增益：自动推进后应减到 1
        data(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                "STRENGTH", 1, "SKILL", duel.skillId(), 2));

        // 甲行动 + 结束回合：还没全员结束 → 回合不动
        data(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(roundNoOf(duel.battleId())).as("只行动不推进（§55.2）").isEqualTo(1);
        data(endTurn(world.token(), duel.battleId(), duel.actorCc()));
        assertThat(roundNoOf(duel.battleId())).as("只有一人结束回合，回合不动").isEqualTo(1);

        // 乙行动 + 结束回合：全员结束 → 自动进入第 2 回合
        data(attack(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc(), duel.skillId()));
        assertThat(roundNoOf(duel.battleId())).as("乙还没结束回合").isEqualTo(1);
        data(endTurn(world.token(), duel.battleId(), duel.targetCc()));
        assertThat(roundNoOf(duel.battleId())).as("全员结束回合 → 自动推进").isEqualTo(2);

        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("体力回满到 3×2+4 = 10").isEqualTo(10);
        assertThat(jdbc.queryForObject("select profession_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("职业点回满到 floor(0 / 10) + 1 = 1（无职业）").isEqualTo(1);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.targetCharacter())).as("全体回满（上限 2×2+1 = 5）").isEqualTo(5);
        assertThat(jdbc.queryForObject("select remaining_rounds from public.t_battle_buff where battle_id = ?",
                Integer.class, duel.battleId())).as("增益同事务递减").isEqualTo(1);

        // 新回合里行动记录按 round_no 分开：第 2 回合的两人又都能动
        assertThat(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), duel.skillId())
                .getStatusCode()).as("新回合重新轮转").isEqualTo(HttpStatus.OK);
        assertThat(dataList(get("/api/campaigns/" + world.campaignId() + "/actions?roundNo=2", world.token())))
                .as("第 2 回合只数本回合的行动").hasSize(1);
    }

    /**
     * §54.13：**行动失败（异常）不得推进**——被拒的行动既不落库，也不改变回合号；
     * 而且「被拒的行动不算某人动过」，他下一次仍能正常行动。
     */
    @Test
    void failedActionNeverAdvancesRoundNorConsumesTheTurn() {
        World world = newWorld();
        Duel duel = newDuel(world, 4904);
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 9, 0, 500, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 1, 0, 500, 10, 0);
        resolveInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());

        // 非当前行动者被拒（40948）→ 回合号不变、无行动记录
        assertCode(attack(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc(), duel.skillId()),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);
        assertThat(roundNoOf(duel.battleId())).isEqualTo(1);
        assertThat(actionCount(duel.battleId())).isZero();

        // 当前行动者用不存在的技能（40400）→ 同样不推进、不算他动过
        assertCode(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(),
                        "sk_missing_" + suffix),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND);
        assertThat(roundNoOf(duel.battleId())).isEqualTo(1);
        assertThat(actionCount(duel.battleId())).isZero();

        // 甲仍能正常行动（失败没有"用掉"他的回合）；之后乙才被放行
        assertThat(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), duel.skillId())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        // （契约 §55.2）：行动不换人，必须先 END_TURN 乙才轮得到
        assertThat(roundNoOf(duel.battleId())).as("行动不推进").isEqualTo(1);
        assertThat(endTurn(world.token(), duel.battleId(), duel.actorCc()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(attack(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc(), duel.skillId())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(endTurn(world.token(), duel.battleId(), duel.targetCc()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(roundNoOf(duel.battleId())).as("两人都结束回合 → 推进").isEqualTo(2);
    }

    // ==================== 行动流水读端点（§54.4） ====================

    /** §54.4：`GET /battles/{id}/actions` 返回 `BattleActionView[]`，按 `created_at` 升序且字段齐全。 */
    @Test
    void actionLogListsInAscendingOrderWithContractFields() {
        World world = newWorld();
        Duel duel = newDuel(world, 4905);
        setCharacter(duel.actorCharacter(), 1, 5, 0, 0, 9, 5, 500, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 1, 0, 500, 10, 0);

        Map<String, Object> first = data(attack(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), duel.skillId()));
        Map<String, Object> second = data(postAction(duel.battleId(),
                body("actionType", "SAY", "actorCampaignCharacterId", duel.targetCc(),
                        "sayText", " 我在这里 "), world.token()));

        List<Map<String, Object>> actions =
                dataList(get("/api/campaigns/" + world.campaignId() + "/actions", world.token()));
        assertThat(actions).as("两条行动按发生顺序返回").hasSize(2);
        assertThat(actions.get(0).get("actionId")).isEqualTo(first.get("actionId"));
        assertThat(actions.get(1).get("actionId")).isEqualTo(second.get("actionId"));
        // 契约 §57：响应是 BattleActionView——点住新增的 sayText 与既有字段
        assertThat(actions.get(0)).containsKeys("actionId", "campaignId", "battleId", "roundNo", "actionType",
                "actorCampaignCharacterId", "targetCampaignCharacterId", "hitValue", "hitRoll", "isHit",
                "damageValue", "healthBefore", "healthAfter", "createdAt", "sayText");
        assertThat(actions.get(0).get("sayText")).as("技能伤害的 sayText 为 null").isNull();
        assertThat(actions.get(1).get("sayText")).as("对话行动带 sayText（trim 后）").isEqualTo("我在这里");
    }

    /** §54.4：`?roundNo=` 只返回该回合的行动；不传则全部。 */
    @Test
    void actionLogFiltersByRoundNo() {
        World world = newWorld();
        Duel duel = newDuel(world, 4906);
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 9, 0, 500, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 1, 0, 500, 10, 0);
        resolveInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());

        // （契约 §55.2）：行动不换人；先手甲动两次 + 乙动一次都在第 1 回合
        data(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), duel.skillId()));
        data(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), duel.skillId()));
        data(endTurn(world.token(), duel.battleId(), duel.actorCc()));
        data(attack(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc(), duel.skillId()));
        assertThat(roundNoOf(duel.battleId())).as("乙还没结束回合").isEqualTo(1);
        data(endTurn(world.token(), duel.battleId(), duel.targetCc()));
        assertThat(roundNoOf(duel.battleId())).as("两人都结束回合 → 第 2 回合").isEqualTo(2);
        data(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), duel.skillId()));

        assertThat(dataList(get("/api/campaigns/" + world.campaignId() + "/actions", world.token())))
                .as("不传 roundNo → 全部（含两条 END_TURN）").hasSize(6);
        assertThat(dataList(get("/api/campaigns/" + world.campaignId() + "/actions?roundNo=1", world.token())))
                .as("第 1 回合：2 次攻击 + 1 次攻击 + 2 条 END_TURN").hasSize(5);
        List<Map<String, Object>> second = dataList(
                get("/api/campaigns/" + world.campaignId() + "/actions?roundNo=2", world.token()));
        assertThat(second).as("第 2 回合一条").hasSize(1);
        assertThat(second.get(0).get("roundNo")).isEqualTo(2);
    }

    /**
     * §54.4：读行动流水的可见性**同 `GET /battles/{id}`**——在团成员可读、
     * 不在团 → `40412`、别的店家 → `40302`、匿名 → `401`。
     */
    @Test
    void actionLogFollowsBattleVisibility() {
        World world = newWorld();
        Duel duel = newDuel(world, 4907);
        String member = createUserAndLogin("it_b49_member_" + suffix, Roles.PLAYER);
        String outsider = createUserAndLogin("it_b49_outsider_" + suffix, Roles.PLAYER);
        String otherShop = createShopAndLogin("it_b49_othershop_" + suffix);
        joinCampaign(world, member);
        data(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), duel.skillId()));

        assertThat(dataList(get("/api/campaigns/" + world.campaignId() + "/actions", world.token())))
                .as("店家可读").hasSize(1);
        assertThat(dataList(get("/api/campaigns/" + world.campaignId() + "/actions", member)))
                .as("在团成员可读").hasSize(1);
        assertCode(get("/api/campaigns/" + world.campaignId() + "/actions", outsider),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
        assertCode(get("/api/campaigns/" + world.campaignId() + "/actions", otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(get("/api/campaigns/" + world.campaignId() + "/actions", null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
    }

    // ==================== 对话行动 SAY（§54.6） ====================

    /**
     * §54.6 + §55.2：`SAY` 写 `say_text`、其余字段全 `null`；
     * **此前「算一次行动」不再等于「用掉回合」**——同一角色还能继续说话 / 行动，
     * 只有 `END_TURN` 才换人。
     */
    @Test
    void sayRecordsTextCountsAsTurnAndLeavesOtherFieldsNull() {
        World world = newWorld();
        Duel duel = newDuel(world, 4908);
        resolveInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());

        Map<String, Object> action = data(say(world.token(), duel.battleId(), duel.actorCc(), "  你好  ", null));
        assertThat(action.get("actionType")).isEqualTo("SAY");
        assertThat(action.get("sayText")).as("trim 后落响应").isEqualTo("你好");
        assertThat(action.get("targetCampaignCharacterId")).as("不给目标 → null").isNull();
        assertThat(action.get("skillId")).isNull();
        assertThat(action.get("itemId")).isNull();
        assertThat(action.get("staminaCost")).isNull();
        assertThat(action.get("hitValue")).isNull();
        assertThat(action.get("damageValue")).isNull();
        assertThat(action.get("healthBefore")).isNull();
        assertThat(action.get("healthAfter")).isNull();

        // 数据库里真的落了 say_text，且 trim 过
        assertThat(jdbc.queryForObject("select say_text from public.t_campaign_action where action_id = ?",
                String.class, action.get("actionId"))).isEqualTo("你好");
        assertThat(jdbc.queryForObject("select action_type from public.t_campaign_action where action_id = ?",
                String.class, action.get("actionId"))).isEqualTo("SAY");

        // （契约 §55.2）说话不推进回合；（批次 147 / 契约 §139）但**一回合只能说一次**：
        // 同回合第二句 → 409 / 40969。旧口径「对话也可以在同一回合连说多次」已被用户 2026-12-03 废止。
        assertCode(say(world.token(), duel.battleId(), duel.actorCc(), "再说一句", null),
                HttpStatus.CONFLICT, ErrorCode.SAY_ONCE_PER_ROUND);
        assertThat(roundNoOf(duel.battleId())).as("行动不推进回合").isEqualTo(1);

        // 只有 END_TURN 才把回合交给下一位
        assertThat(endTurn(world.token(), duel.battleId(), duel.actorCc()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertCode(say(world.token(), duel.battleId(), duel.actorCc(), "换人后再说话", null),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);
    }

    /**
     * §54.6 + （批次 147 / 契约 §139）：`sayText` 缺 / 空白 / 超 **100**（**trim 后**）→ `40000`；100 正好可以。
     *
     * 旧口径是 1~500（列宽 500），用户 2026-12-03 收紧到 100；列宽仍是 500，只是上限变小。
     * 每个角色一回合只能说一次（§139），所以「合法 / 带空白」两条各用一个**不同角色**，
     * 否则第二条会先撞 `40969` 而不是长度判据。
     */
    @Test
    void sayTextIsValidatedAfterTrim() {
        World world = newWorld();
        Duel duel = newDuel(world, 4909);

        assertCode(say(world.token(), duel.battleId(), duel.actorCc(), null, null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(say(world.token(), duel.battleId(), duel.actorCc(), "   ", null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(say(world.token(), duel.battleId(), duel.actorCc(), "字".repeat(101), null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(actionCount(duel.battleId())).as("被拒的对话不落库").isZero();

        // 100 字正好可以（甲说）
        assertThat(say(world.token(), duel.battleId(), duel.actorCc(), "字".repeat(100), null)
                .getStatusCode()).as("trim 后 100 字合法").isEqualTo(HttpStatus.OK);
        // 两侧空白 trim 后仍在界内也可以（换乙说：一回合一次）
        assertThat(say(world.token(), duel.battleId(), duel.targetCc(),
                "  " + "字".repeat(100) + "  ", null).getStatusCode())
                .as("先 trim 再判长度：100 字带两侧空白也合法").isEqualTo(HttpStatus.OK);
    }

    /**
     * §54.6 + （契约 §60.1）：`targetCampaignCharacterId` 可选；给了必须**邻格**。
     * 邻格 = **8 邻**（切比雪夫距离 ≤ 1），所以对角相邻合法，距离 2 才 `40949`。
     */
    @Test
    void sayTargetMustBeAdjacentWhenGiven() {
        World world = newWorld();
        Duel duel = newDuel(world, 4910);
        place(duel.actorCharacter(), world.mapId(), 1, 1);
        place(duel.targetCharacter(), world.mapId(), 1, 2);   // 邻格（正交）

        Map<String, Object> action = data(say(world.token(), duel.battleId(), duel.actorCc(), "你也在",
                duel.targetCc()));
        assertThat(action.get("targetCampaignCharacterId"))
                .as("给了目标就记下来").isEqualTo(duel.targetCc());

        // 下面每次再发一句前都推进一个战役回合：批次 147 / 契约 §139 起一回合只能说一次话，
        // 同一角色同回合的第二句会先撞 40969，判据就不再指向距离规则。
        bumpCampaignRound(world);
        // ：对角 (2,2) 与 (1,1) 的切比雪夫距离 = 1 → **邻格合法**（旧曼哈顿口径这里是 2）
        jdbc.update("update public.t_character_position set row_no = 2, col_no = 2"
                + " where character_id = ? and map_id = ?", duel.targetCharacter(), world.mapId());
        assertThat(say(world.token(), duel.battleId(), duel.actorCc(), "对角也算挨着", duel.targetCc())
                .getStatusCode()).as("斜向相邻（切比雪夫距离 1）合法").isEqualTo(HttpStatus.OK);

        // 挪到距离 2 → 40949（契约 §59：码值不变，枚举名与 message 改为「超出距离」）
        jdbc.update("update public.t_character_position set row_no = 1, col_no = 3"
                + " where character_id = ? and map_id = ?", duel.targetCharacter(), world.mapId());
        assertCode(say(world.token(), duel.battleId(), duel.actorCc(), "够不着", duel.targetCc()),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);

        // 目标不在本战斗参战名单 → 40413（先判参战、再判距离）
        assertCode(say(world.token(), duel.battleId(), duel.actorCc(), "谁", "cc_missing_" + suffix),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND);
    }

    /** §54.12 / §54.6：对话在战斗内**公开**——凡能看这场战斗的人都能从行动流水读到台词。 */
    @Test
    void sayIsPubliclyVisibleWithinTheBattle() {
        World world = newWorld();
        Duel duel = newDuel(world, 4911);
        String member = createUserAndLogin("it_b49_saymember_" + suffix, Roles.PLAYER);
        joinCampaign(world, member);

        data(say(world.token(), duel.battleId(), duel.actorCc(), "所有人都听得到", null));

        List<Map<String, Object>> actions =
                dataList(get("/api/campaigns/" + world.campaignId() + "/actions", member));
        assertThat(actions).hasSize(1);
        assertThat(actions.get(0).get("sayText")).as("战斗内公开可见").isEqualTo("所有人都听得到");
    }

    // ==================== 邻格限制（§54.7） ====================

    /**
     * （契约 §59）：战斗内 `ITEM_USE` 判据从「邻格（= 1）」改为「距离 ≤ 物品 use_range」；
     * 缺省 `use_range = 1`，所以**距离 2 及以上 → `40949`、距离 0 / 1 放行**。
     *
     * （契约 §60.1）把距离算法换成**切比雪夫**、邻格 = 8 邻：
     * 所以**对角相邻（距离 1）也放行**——旧曼哈顿口径会把它算成 2 而拒绝。
     * 邻格放行且物品真的被消耗。
     *
     * （批次 79 / D99，契约 §76.3 第 5 条）作用集合**含施放者**：同格那一步的释放点 = 目标所在格，
     * 行动者本人也在 effect_range = 0 的范围内，会被**一起治疗**。所以双方都必须有合法生命值：
     * 行动者若留着建卡时的 `NULL` 生命，会走「NULL 按 0 读 → 从 0 起算」并把 0 写回
     * （D95 双轨读取口 `CampaignSnapshotManager#healthOf` 把 NULL 折成 0），下一步就先撞
     * 鬼魂闸 `40916`，测到的就不是距离了。本用例意图**只是距离**，故行动者与目标都设 10/10。
     */
    @Test
    void itemUseRejectsTargetsThatAreNotAdjacent() {
        Board board = newDuelAt(null, 4912, 5, 5);
        World world = board.world();
        Duel duel = board.duel();
        // 双方生命 10（不是 0）：生命 0 会先撞「鬼魂态只可结束回合 / 非复活物品不加血」两道闸门
        // （契约 §75.4）；行动者同理——同格那一步它自己也在作用集合里（批次 79 / D99）。
        setVitals(duel.actorCharacter(), 10, 10, 10, 0, 0);
        setVitals(duel.targetCharacter(), 10, 10, 10, 0, 0);
        String itemId = newItem("邻格药水", 10, 1);
        String rowId = addCharacterItem(duel.actorCharacter(), itemId, "HELD", 4);
        place(duel.actorCharacter(), world.mapId(), 1, 1);

        // 对角 (2,2)：切比雪夫距离 = 1 → **合法邻格**（旧曼哈顿口径是 2，会 40949）
        place(duel.targetCharacter(), world.mapId(), 2, 2);
        Map<String, Object> diagonal = data(useItem(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), rowId));
        assertThat(diagonal.get("actionType")).isEqualTo("ITEM_USE");
        assertThat(itemQuantityOf(rowId)).as("斜向相邻的使用真的消耗").isEqualTo(3);
        // 同格（距离 0）：≤ use_range(1) → 放行（§59「距离 0 = 对自己，恒合法」的泛化：
        // 判据是「≤ 上限」而不是「= 邻格」）。这一条与的「同格也拒绝」不同，是有意的语义变更。
        // （批次 79 / D99）同格时行动者与目标都在 effect_range = 0 内 → 两个作用对象各一条记录。
        moveTargetTo(world, duel, 1, 1);
        Map<String, Object> sameCell = data(useItem(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), rowId));
        assertThat(sameCell.get("actionType")).isEqualTo("ITEM_USE");
        assertThat(itemQuantityOf(rowId)).as("距离 0 的使用真的消耗（一次行动只扣 1 件）").isEqualTo(2);
        // 正上方两格（距离 2）→ 40949
        moveTargetTo(world, duel, 3, 1);
        assertCode(useItem(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), rowId),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(itemQuantityOf(rowId)).as("被拒的使用不消耗物品").isEqualTo(2);

        // 邻格 (1,2) → 放行
        moveTargetTo(world, duel, 1, 2);
        Map<String, Object> action = data(useItem(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), rowId));
        assertThat(action.get("actionType")).isEqualTo("ITEM_USE");
        assertThat(action.get("healthAfter")).isEqualTo(10);
        assertThat(itemQuantityOf(rowId)).as("邻格使用真的消耗").isEqualTo(1);
    }

    /**
     * §54.7 / §54.13 + §59：`SKILL_CAST` 与物品同规则（≤ skill.use_range）；
     * 且**任一方没有位置行 → 放行**（邻格 / 距离是「有位置时的约束」，不是「没位置时的拒绝」）。
     */
    @Test
    void skillCastRequiresAdjacentTargetAndPositionRows() {
        Board board = newDuelAt(null, 4913, 5, 5);
        World world = board.world();
        Duel duel = board.duel();
        String skillId = newSkillWithBuff("邻格技能");
        equip(duel.actorCharacter(), skillId);
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 5, 0, 100, 10, 10);

        // 双方都没位置 → 不做距离判定，放行（沿用前的行为）
        data(castSkill(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), skillId));

        // 只有行动者有位置、目标没位置 → 同样放行
        place(duel.actorCharacter(), world.mapId(), 1, 1);
        data(castSkill(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), skillId));

        // 目标隔一格（距离 2）→ 40949：双方都有位置，距离规则生效
        place(duel.targetCharacter(), world.mapId(), 1, 3);
        assertCode(castSkill(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), skillId),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);

        // 邻格 → 放行，且生成增益
        moveTargetTo(world, duel, 1, 2);
        Map<String, Object> action = data(castSkill(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), skillId));
        assertThat(action.get("actionType")).isEqualTo("SKILL_CAST");
        assertThat(dataList(get("/api/battles/" + duel.battleId() + "/buffs", world.token())))
                .as("邻格施放生成了增益").isNotEmpty();
    }

    /**
     * §54.7 末行：**移动仍是任意可达格**——邻格限制只作用于物品 / 技能 / 对话目标，
     * 不新增移动距离规则（远端格照样能走，只受既有 8 条规则与体力约束）。
     */
    @Test
    void moveIsNotLimitedToAdjacentCells() {
        Board board = newDuelAt(null, 4914, 5, 5);
        World world = board.world();
        Duel duel = board.duel();
        setCharacter(duel.actorCharacter(), 3, 0, 0, 0, 4, 0, 100, 10, 0);
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        for (int col = 0; col < 5; col++) {
            setCell(world.mapId(), 4, col, 1, 1);
        }

        Map<String, Object> action = data(postAction(duel.battleId(),
                body("actionType", "MOVE", "actorCampaignCharacterId", duel.actorCc(),
                        "toRowNo", 4, "toColNo", 4), world.token()));
        assertThat(action.get("actionType")).isEqualTo("MOVE");
        assertThat(action.get("toRowNo")).as("远端格照样能走（不引入邻格限制）").isEqualTo(4);
    }

    // ==================== （契约 §59）：距离按定义值判定 ====================

    /**
     * §59：`ITEM_USE` 的距离上限取**物品定义**的 `use_range`（不传 = 1）。
     *
     * 本用例把上限设为 2：距离 2 放行、距离 3 → `40949`；对自身使用恒合法。
     */
    @Test
    void batch55ItemUseRangeComesFromItemDefinition() {
        Board board = newDuelAt(null, 4914, 5, 6);
        World world = board.world();
        Duel duel = board.duel();
        // 双方生命 10：本用例验的是**距离**；行动者生命 0 会被鬼魂闸挡成 40916（契约 §75.4），
        // 目标生命 0 则普通物品加不了血——两者都会把判据从「距离」带偏。
        setVitals(duel.actorCharacter(), 10, 10, 10, 0, 0);
        setVitals(duel.targetCharacter(), 10, 10, 10, 0, 0);
        String itemId = newItemWithUseRange("远距药水", 10, 2);
        String rowId = addCharacterItem(duel.actorCharacter(), itemId, "HELD", 3);
        place(duel.actorCharacter(), world.mapId(), 1, 1);

        // 距离 2 = use_range(2) 边界 → 放行
        place(duel.targetCharacter(), world.mapId(), 1, 3);
        Map<String, Object> inRange = data(useItem(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), rowId));
        assertThat(inRange.get("actionType")).isEqualTo("ITEM_USE");

        // 距离 3 > use_range(2) → 40949
        moveTargetTo(world, duel, 1, 4);
        assertCode(useItem(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), rowId),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);

        // 对自身使用：目标 = 施放者本人 → 恒合法（跳过距离判定）
        Map<String, Object> self = data(useItem(world.token(), duel.battleId(),
                duel.actorCc(), duel.actorCc(), rowId));
        assertThat(self.get("actionType")).isEqualTo("ITEM_USE");
        assertThat(itemQuantityOf(rowId)).as("三次成功使用各消耗 1 件").isEqualTo(1);
    }

    /**
     * §59：`SKILL_CAST` / `SKILL_DAMAGE` 的距离上限取**技能定义**的 `use_range`（不传 = 1）。
     *
     * 上限 2：距离 2 边界两种技能行动都放行；距离 3 都 `40949`；对自身施放恒合法。
     */
    @Test
    void batch55SkillRangesComeFromSkillDefinition() {
        Board board = newDuelAt(null, 4915, 5, 6);
        World world = board.world();
        Duel duel = board.duel();
        String skillId = newSkillWithBuffAndRange("远距技能", 2);
        equip(duel.actorCharacter(), skillId);
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 5, 0, 100, 10, 10);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 1, 0, 100, 10, 0);
        place(duel.actorCharacter(), world.mapId(), 1, 1);

        // 距离 2 = use_range(2) 边界 → SKILL_CAST / SKILL_DAMAGE 都放行
        place(duel.targetCharacter(), world.mapId(), 1, 3);
        assertThat(castSkill(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), skillId)
                .getStatusCode()).as("距离 2 施放放行").isEqualTo(HttpStatus.OK);
        assertThat(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), skillId)
                .getStatusCode()).as("距离 2 技能伤害放行").isEqualTo(HttpStatus.OK);

        // 距离 3 > use_range(2) → 40949（两种行动都受同一上限约束）
        moveTargetTo(world, duel, 1, 4);
        assertCode(castSkill(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), skillId),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertCode(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), skillId),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);

        // 对自身施放：目标 = 施放者本人 → 恒合法（跳过距离判定）
        assertThat(castSkill(world.token(), duel.battleId(), duel.actorCc(), duel.actorCc(), skillId)
                .getStatusCode()).as("对自己施放恒合法").isEqualTo(HttpStatus.OK);
    }

    /**
     * §59：`WEAPON_DAMAGE` 的距离上限取**已装备武器**的 `attack_range`，**空手 = 1**。
     */
    @Test
    void batch55WeaponAttackRangeComesFromWeaponDefinition() {
        Board board = newDuelAt(null, 4916, 5, 6);
        World world = board.world();
        Duel duel = board.duel();
        setCharacter(duel.actorCharacter(), 1, 5, 0, 0, 5, 0, 100, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 1, 0, 100, 10, 0);
        String weaponItemId = newWeaponItem("长枪", 2);
        String weaponRowId = addEquippedWeapon(duel.actorCharacter(), weaponItemId, "LEFT_HAND");
        place(duel.actorCharacter(), world.mapId(), 1, 1);
        place(duel.targetCharacter(), world.mapId(), 1, 3);   // 距离 2

        // 长枪 attack_range = 2 → 距离 2 边界放行（行动记录 item_id = 武器定义）
        Map<String, Object> action = data(weaponAttack(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), weaponRowId));
        assertThat(action.get("actionType")).isEqualTo("WEAPON_DAMAGE");
        assertThat(action.get("itemId")).isEqualTo(weaponItemId);

        // 距离 3 > attack_range(2) → 40949
        moveTargetTo(world, duel, 1, 4);
        assertCode(weaponAttack(world.token(), duel.battleId(), duel.actorCc(),
                duel.targetCc(), weaponRowId), HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);

        // 空手 = 1：邻格放行、距离 2 → 40949
        // （批次 121）每角色每战役回合最多一次武器攻击：上面长枪那一击已用掉本回合，先推进一回合。
        nextRound(world.token(), duel.battleId());
        moveTargetTo(world, duel, 1, 2);
        assertThat(weaponAttack(world.token(), duel.battleId(), duel.actorCc(),
                duel.targetCc(), null).getStatusCode()).as("空手邻格放行").isEqualTo(HttpStatus.OK);
        moveTargetTo(world, duel, 1, 3);
        assertCode(weaponAttack(world.token(), duel.battleId(), duel.actorCc(),
                duel.targetCc(), null), HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
    }

    // ==================== 玩家操作自己的卡（§54.8） ====================

    /**
     * §54.8：玩家**能操作自己名下的参战者**；别人的卡 → `40302`；店家仍可操作全部。
     */
    @Test
    void playerMayActForOwnCardButNotForOthers() {
        World world = newWorld();
        String owner = createUserAndLogin("it_b49_owner_" + suffix, Roles.PLAYER);
        String stranger = createUserAndLogin("it_b49_stranger_" + suffix, Roles.PLAYER);
        joinCampaign(world, owner);
        joinCampaign(world, stranger);

        String ownerCard = newPlayerCard(owner, "玩家自己的卡");
        String npcCard = newNpcCard(world.token(), "系统的 NPC");
        String ownerCc = campaignCharacter(world.campaignId(), ownerCard);
        String npcCc = campaignCharacter(world.campaignId(), npcCard);
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId());
        addParticipant(world.token(), battleId, ownerCc);
        addParticipant(world.token(), battleId, npcCc);
        setCharacter(ownerCard, 1, 0, 0, 0, 5, 0, 100, 10, 0);
        setCharacter(npcCard, 1, 0, 0, 0, 1, 0, 100, 10, 0);
        // 先手未结算 → 谁都能动（这样这条用例只测权限，不掺回合顺序）

        // 卡主操作自己的卡 → 允许
        assertThat(say(owner, battleId, ownerCc, "我自己来", null).getStatusCode())
                .as("玩家操作自己的卡").isEqualTo(HttpStatus.OK);
        // 卡主操作 NPC 的卡 → 40302（不是他的卡）
        assertCode(say(owner, battleId, npcCc, "替他说话", null),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        // 别的玩家操作他的卡 → 40302
        assertCode(say(stranger, battleId, ownerCc, "我也来", null),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        // 店家可操作 NPC（也不受"不是卡主"影响）
        assertThat(say(world.token(), battleId, npcCc, "店家代打", null).getStatusCode())
                .as("店家仍可操作本战役全部 NPC").isEqualTo(HttpStatus.OK);
        // 匿名 → 401（Controller 层的 isAuthenticated 仍挡）
        assertCode(say(null, battleId, ownerCc, "游客", null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
    }

    /**
     * §54.8：只有 `POST /actions` 放宽；**其余战斗写端点仍 `SHOP_OR_ADMIN`**——
     * 玩家即使有卡也调不动（`40300`，在 Controller 层被挡）。
     */
    @Test
    void otherBattleWriteEndpointsRemainShopOnly() {
        World world = newWorld();
        String player = createUserAndLogin("it_b49_writeplayer_" + suffix, Roles.PLAYER);
        joinCampaign(world, player);
        String playerCard = newPlayerCard(player, "玩家的卡");
        // （批次 95 / 契约 §88.2）空值按 0 → 空生命即鬼魂态：下面要用这张卡真发 SAY，必须给合法数值。
        setCharacter(playerCard, 1, 0, 0, 0, 0, 0, 100, 10, 0);
        String playerCc = campaignCharacter(world.campaignId(), playerCard);
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId());
        addParticipant(world.token(), battleId, playerCc);

        // 加参战者 / 先手 / 回合推进 / 结束 / 挂增益 / 让参战者退出：全部 40300
        assertCode(post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", playerCc), player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertCode(post("/api/battles/" + battleId + "/initiative", null, player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertCode(post("/api/battles/" + battleId + "/rounds/next", null, player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertCode(post("/api/battles/" + battleId + "/finish", null, player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertCode(post("/api/battles/" + battleId + "/buffs", body(
                "targetCampaignCharacterId", playerCc, "attrCode", "STRENGTH", "modifierValue", 1,
                "sourceType", "SKILL", "sourceId", newSkill("玩家增益技能"), "remainingRounds", 1), player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertCode(post("/api/battles/" + battleId + "/participants/"
                + participantIdOf(battleId, playerCc) + "/leave", null, player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);

        // 对照：同一个玩家操作自己的卡是允许的（证明上面 40300 不是"他被整场排斥"）
        assertThat(say(player, battleId, playerCc, "我还是能动", null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    /**
     * §54.8 → （契约 §58）：玩家**看不到**这个战役时先落 `40411`（不承认它存在），
     * 而不是先报 40302——动作端点的可见性口径已改为「战役可见性」（与桌面同源）。
     */
    @Test
    void outsiderGets404BeforeAnyForbidden() {
        World world = newWorld();
        Duel duel = newDuel(world, 4915);
        String outsider = createUserAndLogin("it_b49_plain_" + suffix, Roles.PLAYER);

        assertCode(say(outsider, duel.battleId(), duel.actorCc(), "看不见", null),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
        // 别的店家：看得见"有一场战斗"，但不是他的战役 → 40302
        String otherShop = createShopAndLogin("it_b49_otherb_" + suffix);
        assertCode(say(otherShop, duel.battleId(), duel.actorCc(), "别人的团", null),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
    }

    // ==================== 战役桌面聚合（§54.5） ====================

    /**
     * §54.5：进度章节取自**已结束场次**里 `session_no` 最大的那一场的 `progress_chapter_id`；
     * 地图取该章的地图；格子 / 落位 / 角色（含行列）/ 战斗（含当前行动者）全部拼好。
     */
    @Test
    void boardAggregatesProgressMapCharactersAndOngoingBattle() {
        World world = newWorld();
        String chapter2 = data(post("/api/scenarios/" + world.scenarioId() + "/chapters", body(
                "chapterNo", 2, "chapterName", "第二章", "chapterContent", "正文"), world.token()))
                .get("chapterId").toString();
        post("/api/chapters/" + chapter2 + "/publish", null, world.token());
        // 第二章的画幅更大，用来区分「取的是不是这一章」
        String map2 = data(post("/api/maps", body(
                "chapterId", chapter2, "mapName", "第二章地图_" + suffix,
                "rowCount", 4, "colCount", 4, "mapType", "INDOOR"), world.token()))
                .get("mapId").toString();
        // 两场已结束场次：第 1 场停在第 1 章、第 2 场停在第 2 章 → 最新进度 = 第 2 章
        // （排场次要带 JSON body：该端点是 `@Valid @RequestBody`，空 body → 40000）
        String session1 = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();
        post("/api/sessions/" + session1 + "/finish", body("progressChapterId", world.chapterId()), world.token());
        String session2 = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();
        post("/api/sessions/" + session2 + "/finish", body("progressChapterId", chapter2), world.token());

        // 角色：一张在用的卡，放在第二章的图上
        String character = newNpcCard(world.token(), "桌面角色");
        String cc = campaignCharacter(world.campaignId(), character);
        place(character, map2, 2, 3);
        // 一张已停用的卡：不该出现在桌面上
        String retiredCharacter = newNpcCard(world.token(), "已停用角色");
        campaignCharacterOf(world.campaignId(), retiredCharacter, "INACTIVE");

        // 进行中的战斗：同一张图上，先手已结算
        String battleId = startBattle(world.token(), world.campaignId(), map2);
        addParticipant(world.token(), battleId, cc);
        setCharacter(character, 1, 0, 0, 0, 5, 0, 100, 10, 0);
        resolveInitiative(world.token(), battleId, cc);

        Map<String, Object> board = data(get("/api/campaigns/" + world.campaignId() + "/board", world.token()));

        assertThat(board.get("campaignId")).isEqualTo(world.campaignId());
        assertThat(board.get("campaignName")).isNotNull();
        assertThat(board.get("status")).isEqualTo("PREPARING");
        assertThat(board.get("progressChapterId")).as("最新进度 = 第 2 场停的章").isEqualTo(chapter2);
        assertThat(board.get("progressChapterName")).isEqualTo("第二章");
        assertThat(board.get("mapId")).as("取该章的地图").isEqualTo(map2);
        assertThat(board.get("mapName")).isEqualTo("第二章地图_" + suffix);
        assertThat(board.get("rowCount")).isEqualTo(4);
        assertThat(board.get("colCount")).isEqualTo(4);
        assertThat(board.get("mapType")).isEqualTo("INDOOR");

        List<Map<String, Object>> cells = listOfMap(board, "cells");
        assertThat(cells).as("4×4 = 16 格").hasSize(16);
        assertThat(cells.get(0)).containsKeys("rowNo", "colNo", "cellType", "passable", "moveCost");
        assertThat(cells.stream().map(row -> row.get("rowNo")).distinct().count()).isEqualTo(4);

        assertThat(listOfMap(board, "buildings")).as("这张图没有落位").isEmpty();

        List<Map<String, Object>> characters = listOfMap(board, "characters");
        assertThat(characters).as("只含在用的卡").hasSize(1);
        Map<String, Object> characterView = characters.get(0);
        assertThat(characterView.get("campaignCharacterId")).isEqualTo(cc);
        assertThat(characterView.get("characterName")).isEqualTo("桌面角色_" + suffix);
        assertThat(characterView.get("characterKind")).isEqualTo("NPC");
        assertThat(characterView.get("ownerUserId")).isEqualTo(userIdOf(world.token()));
        assertThat(characterView.get("combatStatus")).isEqualTo("FIGHTABLE");
        assertThat(characterView.get("status")).isEqualTo("ACTIVE");
        assertThat(characterView.get("rowNo")).as("在图上 → 有行列").isEqualTo(2);
        assertThat(characterView.get("colNo")).isEqualTo(3);

        @SuppressWarnings("unchecked")
        Map<String, Object> battle = (Map<String, Object>) board.get("battle");
        assertThat(battle).as("有进行中战斗").isNotNull();
        assertThat(battle.get("battleId")).isEqualTo(battleId);
        assertThat(battle.get("status")).isEqualTo("ONGOING");
        assertThat(battle.get("roundNo")).isEqualTo(1);
        assertThat(battle.get("currentActorParticipantId"))
                .as("当前行动者 = 回合引擎算出来的参战者").isEqualTo(participantIdOf(battleId, cc));
        List<Map<String, Object>> participants = listOfMap(battle, "participants");
        assertThat(participants).hasSize(1);
        assertThat(participants.get(0)).containsKeys("participantId", "campaignCharacterId",
                "characterName", "characterKind", "ownerUserId", "combatStatus", "participantStatus",
                "initiativeOrder", "rowNo", "colNo");
        assertThat(participants.get(0).get("initiativeOrder")).isEqualTo(1);
        assertThat(participants.get(0).get("rowNo")).isEqualTo(2);
        assertThat(participants.get(0).get("colNo")).isEqualTo(3);
    }

    /**
     * §54.5：该章**无地图** → `mapId = null`，且 `cells` / `buildings` 为空、角色行列全 `null`；
     * 没有进行中战斗 → `battle = null`。三种「没有」都要能被前端分开处理。
     */
    @Test
    void boardReturnsNullsWhenChapterHasNoMapAndNoBattle() {
        World world = newWorld();
        // 只用第 1 章（有图）建一场已结束场次；然后把那张图从章节上摘掉前先造"无图章节"的局面：
        // 改挂一张不存在的地图不现实，所以直接把进度章节指向一张新章节（它没有地图）。
        String emptyChapter = data(post("/api/scenarios/" + world.scenarioId() + "/chapters", body(
                "chapterNo", 2, "chapterName", "空章", "chapterContent", "正文"), world.token()))
                .get("chapterId").toString();
        post("/api/chapters/" + emptyChapter + "/publish", null, world.token());
        String session = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();
        post("/api/sessions/" + session + "/finish",
                body("progressChapterId", emptyChapter), world.token());
        String character = newNpcCard(world.token(), "无图角色");
        campaignCharacterOf(world.campaignId(), character, "ACTIVE");

        Map<String, Object> board = data(get("/api/campaigns/" + world.campaignId() + "/board", world.token()));

        assertThat(board.get("progressChapterId")).isEqualTo(emptyChapter);
        assertThat(board.get("progressChapterName")).isEqualTo("空章");
        assertThat(board.get("mapId")).as("该章无图 → mapId 为 null").isNull();
        assertThat(board.get("mapName")).isNull();
        assertThat(board.get("rowCount")).isNull();
        assertThat(board.get("colCount")).isNull();
        assertThat(board.get("mapType")).isNull();
        assertThat(listOfMap(board, "cells")).as("无图 → 无格子").isEmpty();
        assertThat(listOfMap(board, "buildings")).isEmpty();
        List<Map<String, Object>> characters = listOfMap(board, "characters");
        assertThat(characters).hasSize(1);
        assertThat(characters.get(0).get("rowNo")).as("无图 → 行列 null").isNull();
        assertThat(characters.get(0).get("colNo")).isNull();
        assertThat(board.get("battle")).as("没有进行中战斗 → null").isNull();
    }

    /**
     * §54.4 / §54.8：桌面的可见性——店家 / 在团玩家可读；**别的店家 `40302`**、其余 `40411`。
     */
    @Test
    void boardFollowsCampaignVisibility() {
        World world = newWorld();
        String member = createUserAndLogin("it_b49_boardmember_" + suffix, Roles.PLAYER);
        String outsider = createUserAndLogin("it_b49_boardoutsider_" + suffix, Roles.PLAYER);
        String otherShop = createShopAndLogin("it_b49_boardshop_" + suffix);
        joinCampaign(world, member);

        assertThat(data(get("/api/campaigns/" + world.campaignId() + "/board", world.token())))
                .as("店家可读").isNotNull();
        assertThat(data(get("/api/campaigns/" + world.campaignId() + "/board", member)))
                .as("在团玩家可读").isNotNull();
        assertCode(get("/api/campaigns/" + world.campaignId() + "/board", otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(get("/api/campaigns/" + world.campaignId() + "/board", outsider),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
        assertCode(get("/api/campaigns/" + world.campaignId() + "/board", null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        assertCode(get("/api/campaigns/it_no_such_campaign_" + suffix + "/board", world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
    }

    // ==================== 夹具 ====================

    /** 一套「店家 + 已发布且已上架的剧本 + 战役 + 5×5 地图」。 */
    private record World(String token, String campaignId, String scenarioId, String chapterId, String mapId) {
    }

    /** 一场最小战斗：两个 NPC 参战者 + 一个「行动者已装配」的技能。 */
    private record Duel(String battleId, String actorCc, String targetCc,
                        String actorCharacter, String targetCharacter, String skillId) {
    }

    /** 「一套 world + 它上面的一场 Duel」——大图用例要两者一起用，不能各建一份。 */
    private record Board(World world, Duel duel) {
    }

    private World newWorld() {
        return newWorldWith(3, 3);
    }

    /** 大一点的图（邻格 / 移动类用例要放得下非邻格目标）：用 `newDuelAt` 时**整场都在这张图上**。 */
    private World newWorldWith(int rows, int cols) {
        String token = createShopAndLogin("it_b49_shop_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "批次49剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "批次49书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "批次49团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "批次49地图_" + UUID.randomUUID(),
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        return new World(token, campaignId, scenarioId, chapterId, mapId);
    }

    private Duel newDuel(World world, int seed) {
        return newDuelIn(world, seed);
    }

    /**
     * 开一张 `rows × cols` 的新图并在其上建战斗，返回**新的 World**（调用方必须用它，
     * 否则 `world.mapId()` 指向的是那张 3×3 的旧图）。{@code seed} 只是保留既有夹具的调用形态，
     * 本批的用例都不依赖骰值序列。
     */
    private Board newDuelAt(World ignored, int seed, int rows, int cols) {
        return newBoard(rows, cols);
    }

    private Board newBoard(int rows, int cols) {
        World sized = newWorldWith(rows, cols);
        Duel duel = newDuelIn(sized, 0);
        return new Board(sized, duel);
    }

    /** 在给定 world 的地图上开一场甲乙对战（两个 NPC；技能双方都装配，方便互相打）。 */
    private Duel newDuelIn(World world, int seed) {
        String actorCharacter = newNpcCard(world.token(), "战斗者甲");
        String targetCharacter = newNpcCard(world.token(), "战斗者乙");
        // （批次 95 / 契约 §88.2）本批起数值空值按 0 → 空生命即鬼魂态（除结束回合外不能行动）、
        // 空体力走不动。给「不关心公式」的用例一份可行动基线；关心数值的用例随后覆盖。
        setCharacter(actorCharacter, 1, 0, 0, 0, 0, 0, 100, 10, 0);
        setCharacter(targetCharacter, 1, 0, 0, 0, 0, 0, 100, 10, 0);
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId());
        addParticipant(world.token(), battleId, actorCc);
        addParticipant(world.token(), battleId, targetCc);
        String skillId = newSkill("测试技能");
        equip(actorCharacter, skillId);
        equip(targetCharacter, skillId);
        return new Duel(battleId, actorCc, targetCc, actorCharacter, targetCharacter, skillId);
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters",
                body("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    private String newPlayerCard(String token, String name) {
        return data(post("/api/characters",
                body("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    /** 把玩家拉进战役（在团成员才能读战斗 / 桌面）。 */
    private void joinCampaign(World world, String memberToken) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/members",
                body("userId", userIdOf(memberToken)), world.token());
        assertThat(resp.getStatusCode()).as("拉人进战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 技能定义（直接落库：定义写接口由 `SkillFlowTest` 覆盖，这里造前置状态）。 */
    private String newSkill(String name) {
        String skillId = newId("sk");
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status,"
                        + " buff_duration_rounds, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                skillId, name + "_" + suffix, "ACTIVE", "ENABLED", 0,
                LocalDateTime.now(), LocalDateTime.now());
        return skillId;
    }

    /** 可在战斗内施放的技能（战斗内要求 `buff_duration_rounds ≥ 1` 且有可施放效果行）。 */
    private String newSkillWithBuff(String name) {
        String skillId = newId("sk");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status,"
                        + " buff_duration_rounds, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                skillId, name + "_" + suffix, "ACTIVE", "ENABLED", 2, now, now);
        jdbc.update("insert into public.t_attr_value (attr_value_id, owner_type, owner_id, attr_code,"
                        + " num_value, status, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("av"), "SKILL", skillId, "STRENGTH", 1, "ENABLED", now, now);
        return skillId;
    }

    /** 带释放距离的增益技能（契约 §59：`use_range` 决定技能行动的距离上限）。 */
    private String newSkillWithBuffAndRange(String name, int useRange) {
        String skillId = newId("sk");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status,"
                        + " buff_duration_rounds, use_range, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                skillId, name + "_" + suffix, "ACTIVE", "ENABLED", 2, useRange, now, now);
        jdbc.update("insert into public.t_attr_value (attr_value_id, owner_type, owner_id, attr_code,"
                        + " num_value, status, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("av"), "SKILL", skillId, "STRENGTH", 1, "ENABLED", now, now);
        return skillId;
    }

    private void equip(String characterId, String skillId) {
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                newId("cs"), characterId, skillId, "EQUIPPED", LocalDateTime.now(), LocalDateTime.now());
    }

    /** 物品定义（可堆叠消耗品，`healAmount` 治疗量）。 */
    private String newItem(String name, int healAmount, int stackable) {
        String itemId = newId("it");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, status, heal_amount,"
                        + " stackable, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                itemId, name + "_" + suffix, "CONSUMABLE", "ENABLED", healAmount,
                stackable, now, now);
        return itemId;
    }

    /** 角色物品行（`status` 取字典 `HOLD_STATUS`：HELD / REMOVED）。 */
    private String addCharacterItem(String characterId, String itemId, String status, int quantity) {
        String rowId = newId("ci");
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, quantity, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?)",
                rowId, characterId, itemId, quantity, status, LocalDateTime.now(), LocalDateTime.now());
        return rowId;
    }

    /** 带使用距离的消耗品（契约 §59：`use_range` 决定 ITEM_USE 的距离上限）。 */
    private String newItemWithUseRange(String name, int healAmount, int useRange) {
        String itemId = newId("it");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, status, heal_amount,"
                        + " stackable, use_range, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                itemId, name + "_" + suffix, "CONSUMABLE", "ENABLED", healAmount, 1, useRange, now, now);
        return itemId;
    }

    /** 武器定义（：`attack_range` 决定 WEAPON_DAMAGE 的距离上限）。 */
    private String newWeaponItem(String name, int attackRange) {
        String itemId = newId("it");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, status, weapon_damage,"
                        + " attack_range, stackable, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                itemId, name + "_" + suffix, "WEAPON", "ENABLED", 2, attackRange, 0, now, now);
        return itemId;
    }

    /** 已装备到某槽的武器持有行（`WEAPON_DAMAGE` 要求 HELD + 左右手槽）。 */
    private String addEquippedWeapon(String characterId, String itemId, String equipSlot) {
        String rowId = newId("ci");
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, quantity, equip_slot, status,"
                        + " created_at, updated_at) values (?, ?, ?, 1, ?, ?, ?, ?)",
                rowId, characterId, itemId, equipSlot, "HELD",
                LocalDateTime.now(), LocalDateTime.now());
        return rowId;
    }

    /** 战役角色卡（`status` 取字典 `CAMPAIGN_CHARACTER_STATUS`；`combat_status` 从「可战斗」起步）。 */
    private String campaignCharacter(String campaignId, String characterId) {
        return campaignCharacterOf(campaignId, characterId, "ACTIVE");
    }

    private String campaignCharacterOf(String campaignId, String characterId, String status) {
        String id = newId("cc");
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                id, campaignId, characterId, status, CombatStatuses.FIGHTABLE,
                LocalDateTime.now(), LocalDateTime.now());
        return id;
    }

    /** 数值列（建卡接口刻意不收，见 §5.2 / §14.2）。 */
    private void setCharacter(String characterId, int level, int strength, int constitution, int spirit,
                              int agility, int charm, int health, int stamina, int profession) {
        jdbc.update("update public.t_character set level = ?, strength = ?, constitution = ?, spirit = ?,"
                        + " agility = ?, charm = ?, health_point = ?, stamina_point = ?, profession_point = ?,"
                        + " updated_at = ? where character_id = ?",
                level, strength, constitution, spirit, agility, charm, health, stamina, profession,
                LocalDateTime.now(), characterId);
    }

    /** 生命 / 体力 / 职业点 / 心灵点（`ItemUseSkillCastFlowTest` 的同名夹具口径）。 */
    private void setVitals(String characterId, int maxHealth, int health, int stamina, int profession, int mind) {
        jdbc.update("update public.t_character set max_health_point = ?, health_point = ?,"
                        + " stamina_point = ?, profession_point = ?, mind_point = ?, updated_at = ?"
                        + " where character_id = ?",
                maxHealth, health, stamina, profession, mind, LocalDateTime.now(), characterId);
    }

    private void place(String characterId, String mapId, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo, "ON_MAP",
                LocalDateTime.now(), LocalDateTime.now());
    }

    /** 目标换格（位置行按 `(character_id, map_id)` 唯一，所以是 update 而不是再插一行）。 */
    private void moveTargetTo(World world, Duel duel, int rowNo, int colNo) {
        jdbc.update("update public.t_character_position set row_no = ?, col_no = ?"
                + " where character_id = ? and map_id = ?", rowNo, colNo, duel.targetCharacter(), world.mapId());
    }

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

    /** 结算先手并断言顺序（同时是「先手已结算」这个前置状态的唯一造法）。 */
    private void resolveInitiative(String token, String battleId, String... expectedCampaignCharacterIds) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/initiative", null, token);
        assertThat(resp.getStatusCode()).as("结算先手应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(dataList(resp).stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("先手顺序").containsExactly(expectedCampaignCharacterIds);
    }

    // ==================== ：一回合多动作 + 操作权（§55.2 / §55.4 / §55.5） ====================

    /**
     * §55.2（用户手测意见 ①）：**同一角色在一个回合里可以做多个动作**，
     * 直到他显式 `END_TURN` 才轮到下一位。
     *
     * 这条是的真缺陷回归判据：旧实现对「本回合有任何行动记录」就不再让他动，
     * 于是每个角色一回合只能做一个动作。
     */
    @Test
    void sameActorActsManyTimesInOneRoundUntilEndTurn() {
        World world = newWorld();
        Duel duel = newDuel(world, 4911);
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 9, 0, 500, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 1, 0, 500, 10, 0);
        resolveInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());

        // 同一个角色连打 3 次：全部 200，回合号始终 1
        for (int i = 1; i <= 3; i++) {
            assertThat(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), duel.skillId())
                    .getStatusCode()).as("第 %s 次行动", i).isEqualTo(HttpStatus.OK);
            assertThat(roundNoOf(duel.battleId())).as("第 %s 次行动后回合号不变", i).isEqualTo(1);
        }
        assertThat(actionCount(duel.battleId())).as("三次行动都落库").isEqualTo(3);

        // 一直不结束回合 → 乙永远不能动
        assertCode(attack(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc(), duel.skillId()),
                HttpStatus.CONFLICT, ErrorCode.NOT_YOUR_TURN);

        // 甲 END_TURN 之后乙才能动
        assertThat(endTurn(world.token(), duel.battleId(), duel.actorCc()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(attack(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc(), duel.skillId())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /**
     * §55.3：`END_TURN` **不消耗资源**——体力 / 职业点与结束前一致，且它本身落一条行动记录。
     */
    @Test
    void endTurnConsumesNoResourceAndIsRecorded() {
        World world = newWorld();
        Duel duel = newDuel(world, 4912);
        setCharacter(duel.actorCharacter(), 3, 0, 0, 0, 4, 0, 500, 10, 7);   // 体力 10 / 职业点 7
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 1, 0, 500, 10, 0);
        resolveInitiative(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc());

        Map<String, Object> action = data(endTurn(world.token(), duel.battleId(), duel.actorCc()));
        assertThat(action.get("actionType")).isEqualTo("END_TURN");
        assertThat(action.get("roundNo")).isEqualTo(1);
        assertThat(action.get("staminaCost")).as("END_TURN 不带体力消耗").isNull();

        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("体力不变").isEqualTo(10);
        assertThat(jdbc.queryForObject("select profession_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("职业点不变").isEqualTo(7);
        assertThat(actionCount(duel.battleId())).as("END_TURN 也落一条记录").isEqualTo(1);
    }

    /**
     * §55.4（用户手测意见 ②）：**店家不能替玩家操作玩家卡** → `40302`；
     * 但店家操作**自己名下的 NPC 卡**是本职 → 200。
     */
    @Test
    void shopCannotOperatePlayerCardButCanOperateOwnNpc() {
        World world = newWorld();
        String playerToken = createUserAndLogin("it_b50_owner_" + suffix, Roles.PLAYER);
        joinCampaign(world, playerToken);

        String npcCharacter = newNpcCard(world.token(), "店家NPC");
        String playerCharacter = newPlayerCard(playerToken, "玩家自己");
        String npcCc = campaignCharacter(world.campaignId(), npcCharacter);
        String playerCc = campaignCharacter(world.campaignId(), playerCharacter);
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId());
        addParticipant(world.token(), battleId, npcCc);
        addParticipant(world.token(), battleId, playerCc);
        String skillId = newSkill("双方技能");
        equip(npcCharacter, skillId);
        equip(playerCharacter, skillId);
        setCharacter(npcCharacter, 1, 0, 0, 0, 9, 0, 500, 10, 0);
        setCharacter(playerCharacter, 1, 5, 0, 0, 5, 5, 500, 10, 0);

        // 店家拿店家 token 去操作**玩家的卡** → 40302（这里是 200）
        assertCode(attack(world.token(), battleId, playerCc, npcCc, skillId),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        // 卡主自己操作 → 200
        assertThat(attack(playerToken, battleId, playerCc, npcCc, skillId).getStatusCode())
                .as("卡主操作自己的卡").isEqualTo(HttpStatus.OK);
        // 店家操作**自己名下的 NPC 卡** → 200（本职）
        assertThat(attack(world.token(), battleId, npcCc, playerCc, skillId).getStatusCode())
                .as("店家操作自己的 NPC").isEqualTo(HttpStatus.OK);
    }

    /**
     * §55.5：玩家缺席时店家可**代打**——必须显式 `hosting: true`，并写一条 `BATTLE_HOST_ACTION` 审计。
     */
    @Test
    void hostingLetsShopActForPlayerCardAndWritesAudit() {
        World world = newWorld();
        String playerToken = createUserAndLogin("it_b50_hosted_" + suffix, Roles.PLAYER);
        joinCampaign(world, playerToken);

        String npcCharacter = newNpcCard(world.token(), "店家NPC2");
        String playerCharacter = newPlayerCard(playerToken, "缺席玩家的卡");
        String npcCc = campaignCharacter(world.campaignId(), npcCharacter);
        String playerCc = campaignCharacter(world.campaignId(), playerCharacter);
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId());
        addParticipant(world.token(), battleId, npcCc);
        addParticipant(world.token(), battleId, playerCc);
        String skillId = newSkill("代打技能");
        equip(npcCharacter, skillId);
        equip(playerCharacter, skillId);
        setCharacter(npcCharacter, 1, 0, 0, 0, 9, 0, 500, 10, 0);
        setCharacter(playerCharacter, 1, 5, 0, 0, 5, 5, 500, 10, 0);

        Integer before = jdbc.queryForObject(
                "select count(*) from public.t_operation_log where action_type = ?",
                Integer.class, "BATTLE_HOST_ACTION");

        assertThat(postAction(battleId, body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", playerCc,
                "targetCampaignCharacterId", npcCc,
                "skillId", skillId,
                "hosting", true), world.token()).getStatusCode())
                .as("显式代打 → 放行").isEqualTo(HttpStatus.OK);

        Integer after = jdbc.queryForObject(
                "select count(*) from public.t_operation_log where action_type = ?",
                Integer.class, "BATTLE_HOST_ACTION");
        assertThat(after - before).as("代打写一条审计日志").isEqualTo(1);
    }

    private ResponseEntity<Map> attack(String token, String battleId, String actorCc,
                                       String targetCc, String skillId) {
        return postAction(battleId, body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId), token);
    }

    /**
     * 结束回合（契约 §55.3）：只有它能推进「轮到谁」。
     *
     * `hosting` 缺省不传 = 普通动作（不许代打）。
     */
    private ResponseEntity<Map> endTurn(String token, String battleId, String actorCc) {
        return postAction(battleId, body(
                "actionType", "END_TURN",
                "actorCampaignCharacterId", actorCc), token);
    }

    private ResponseEntity<Map> say(String token, String battleId, String actorCc,
                                    String sayText, String targetCc) {
        return postAction(battleId, body(
                "actionType", "SAY",
                "actorCampaignCharacterId", actorCc,
                "sayText", sayText,
                "targetCampaignCharacterId", targetCc), token);
    }

    private ResponseEntity<Map> useItem(String token, String battleId, String actorCc,
                                        String targetCc, String characterItemId) {
        return postAction(battleId, body(
                "actionType", "ITEM_USE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId), token);
    }

    private ResponseEntity<Map> castSkill(String token, String battleId, String actorCc,
                                          String targetCc, String skillId) {
        return postAction(battleId, body(
                "actionType", "SKILL_CAST",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId), token);
    }

    /** 武器伤害；`characterItemId = null` = 空手（不传该字段）。 */
    private ResponseEntity<Map> weaponAttack(String token, String battleId, String actorCc,
                                             String targetCc, String characterItemId) {
        return postAction(battleId, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId), token);
    }

    private ResponseEntity<Map> applyBuff(String token, String battleId, String targetCc,
                                          String attrCode, Object modifierValue, String sourceType,
                                          String sourceId, Object remainingRounds) {
        return post("/api/battles/" + battleId + "/buffs", body(
                "targetCampaignCharacterId", targetCc,
                "attrCode", attrCode,
                "modifierValue", modifierValue,
                "sourceType", sourceType,
                "sourceId", sourceId,
                "remainingRounds", remainingRounds), token);
    }

    private int actionCount(String battleId) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_action where battle_id = ?",
                Integer.class, battleId);
    }

    /** 推进一个战役回合（走真实端点 `POST /api/battles/{id}/rounds/next`）。 */
    private void nextRound(String token, String battleId) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/rounds/next", null, token);
        assertThat(resp.getStatusCode()).as("推进回合应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private Integer roundNoOf(String battleId) {
        return jdbc.queryForObject("select round_no from public.t_battle where battle_id = ?",
                Integer.class, battleId);
    }

    /**
     * 战役回合 +1（夹具手段）：批次 147 / 契约 §139 起「一回合只能说一次话」，
     * 需要「跨回合再说一句」时用它。为什么不用 {@link #nextRound}：那条路会真的推进回合引擎
     * （写 END_TURN、结算增减益），会顺带改掉本类其它判据要观察的状态；这里只改回合号。
     */
    private void bumpCampaignRound(World world) {
        jdbc.update("update public.t_campaign set round_no = round_no + 1 where campaign_id = ?",
                world.campaignId());
        jdbc.update("update public.t_battle set round_no = round_no + 1 where battle_id in"
                + " (select battle_id from public.t_battle where campaign_id = ?)",
                world.campaignId());
    }

    private Integer itemQuantityOf(String characterItemId) {
        return jdbc.queryForObject("select quantity from public.t_character_item"
                + " where character_item_id = ?", Integer.class, characterItemId);
    }

    private String participantIdOf(String battleId, String campaignCharacterId) {
        return jdbc.queryForObject("select participant_id from public.t_battle_participant"
                        + " where battle_id = ? and campaign_character_id = ?",
                String.class, battleId, campaignCharacterId);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOfMap(Map<String, Object> view, String key) {
        Object value = view.get(key);
        assertThat(value).as("应当有 %s 数组", key).isInstanceOf(List.class);
        return (List<Map<String, Object>>) value;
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
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }
}

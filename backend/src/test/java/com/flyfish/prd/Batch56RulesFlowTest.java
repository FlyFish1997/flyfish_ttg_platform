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
 * （契约 §60 / 业务规则 §21）的端到端测试：**8 邻方向 / 切比雪夫距离 / 斜走寻路 /
 * 体力上限取有效敏捷 / 桌面角色详情字段**。
 *
 * # 每个用例保护哪一条口径
 *
 * | 用例 | 口径 |
 * |---|---|
 * | `itemUseDistanceIsChebyshev` | §60.1 第 1、2 条：`ITEM_USE` 距离 = 切比雪夫；对角距离 1 合法、对角距离 2 = 2（边界）；距离 3 → `40949` |
 * | `skillAndWeaponDistanceAreChebyshev` | §60.1 第 1、2 条：`SKILL_CAST` / `SKILL_DAMAGE` / `WEAPON_DAMAGE` 同一切比雪夫口径；空手 = 1 |
 * | `campaignSayAdjacencyIsChebyshev` | §60.1 第 1 条 + §54.6：战役层 `SAY` 的邻格 = 8 邻（切比雪夫 = 1），距离 2 → `40949` |
 * | `diagonalMoveCostsOnlyTheTargetCell` | §60.1 第 2 条：斜走消耗 = 进入目标格的 `move_cost`（不额外加价） |
 * | `mixedDiagonalOrthogonalPathAccumulates` | §60.1 第 2 条 + §59：8 邻最短路径按进入格累计（斜 + 直混合） |
 * | `overdrawOnDiagonalPathIsRejectedWithTotal` | §59：体力不足按**总消耗** `40915`，message 带总消耗；拒绝不留痕 |
 * | `staminaCapAddsTalentPassiveSkillAndEquippedItemAgility` | §60.1 第 2 条 / §21.2：上限 = 等级×2 + 有效敏捷（天赋 + 被动技能 + 装备）；上限提高不补满当前值 |
 * | `temporaryStateDoesNotRaiseStaminaCap` | §21.2 第 2 条：临时状态不计入上限（但确实计入有效属性） |
 * | `boardCarriesCharacterStatusFields` | §60.1 第 3 条：`CharacterView` 15 个新字段一次给全（职业名 / 卡主昵称 / 资源值 / 上限） |
 * | `boardProfessionNameIsNullWithoutProfession` | §60.1 第 3 条：无职业卡 `professionName = null`（不猜） |
 * | `boardCarriesTalentsAndSkillsFromAbilitiesSource` | **§61**：board 的 `talents[]` / `skills[]` 含失效 / 未装配行，且与 abilities 端点**同源逐元素相等** |
 * | `boardReturnsEmptyTalentAndSkillArraysNotNull` | **§61**：没有能力行时返回**空数组**（不是 `null`） |
 *
 * # 夹具纪律
 *
 * 位置 / 天赋 / 技能 / 装备 / 状态仍然**没有对应的写接口**（属既有契约的效力边界），
 * 所以这些前置状态**直接落库**造；被断言的始终是被测接口与库里的真实结果。
 * 期望值由本类按契约自己推，不抄实现的输出。
 */
class Batch56RulesFlowTest extends AbstractApiTest {

    // ==================== 一、距离 = 切比雪夫（8 邻） ====================

    /**
     * §60.1 第 1、2 条：`ITEM_USE` 的距离判据 = **切比雪夫距离** ≤ 物品 `use_range`。
     *
     * 否证力：三条用例在旧的曼哈顿口径下全部相反——
     * 对角距离 1（旧算 2 > 1）会 `40949`、对角距离 2（旧算 4 > 2）会 `40949`。
     */
    @Test
    void itemUseDistanceIsChebyshev() {
        World world = newWorldWith(5, 6);
        Duel duel = newDuel(world);
        setVitals(duel.actorCharacter(), 100, 10, 100, 100, 0);
        setVitals(duel.targetCharacter(), 100, 1, 100, 0, 0);
        // 物品 A：没填 use_range → 缺省 1；物品 B：use_range = 2
        String defaultRangeItem = newItem("切比雪夫药水", 10, 1, null);
        String rangeTwoItem = newItem("两格药水", 10, 1, 2);
        String defaultRow = addHeldItem(duel.actorCharacter(), defaultRangeItem, 2);
        String rangeTwoRow = addHeldItem(duel.actorCharacter(), rangeTwoItem, 3);
        place(duel.actorCharacter(), world.mapId(), 1, 1);

        // ① 对角 (2,2)：切比雪夫距离 1 = 邻格 → 放行（旧曼哈顿口径是 2 > 1，会 40949）
        place(duel.targetCharacter(), world.mapId(), 2, 2);
        Map<String, Object> diagonalNeighbour = data(useItem(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), defaultRow));
        assertThat(diagonalNeighbour.get("actionType")).isEqualTo("ITEM_USE");
        assertThat(itemQuantityOf(defaultRow)).as("斜向相邻的使用真的消耗").isEqualTo(1);

        // ② 对角 (3,3)：切比雪夫距离 2 = use_range(2) 的**边界** → 放行
        //    （旧曼哈顿口径是 4 > 2；这条钉住"对角距离 2 算 2 而不是 4"）
        moveTargetTo(world, duel, 3, 3);
        Map<String, Object> boundary = data(useItem(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), rangeTwoRow));
        assertThat(boundary.get("actionType")).isEqualTo("ITEM_USE");
        assertThat(itemQuantityOf(rangeTwoRow)).as("对角 2 格（= 边界）真的消耗").isEqualTo(2);

        // ③ 对角 (4,4)：切比雪夫距离 3 > use_range(2) → 40949
        moveTargetTo(world, duel, 4, 4);
        assertCode(useItem(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), rangeTwoRow),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(itemQuantityOf(rangeTwoRow)).as("被拒的使用不消耗物品").isEqualTo(2);

        // ④ 正下方两格 (3,1)：切比雪夫 2 = 边界 → 放行（直走与斜走同口径）
        moveTargetTo(world, duel, 3, 1);
        assertThat(useItem(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), rangeTwoRow)
                .getStatusCode()).as("正交 2 格边界放行").isEqualTo(HttpStatus.OK);
        assertThat(itemQuantityOf(rangeTwoRow)).isEqualTo(1);
    }

    /**
     * §60.1 第 1、2 条：`SKILL_CAST` / `SKILL_DAMAGE` / `WEAPON_DAMAGE` 与物品**同一套切比雪夫口径**。
     *
     * 否证力：技能与武器在旧曼哈顿口径下对角距离 1 会被算成 2（> 1）而 `40949`；
     * 对角距离 2 会被算成 4（> 2）而 `40949`。
     */
    @Test
    void skillAndWeaponDistanceAreChebyshev() {
        World world = newWorldWith(5, 6);
        Duel duel = newDuel(world);
        setCharacter(duel.actorCharacter(), 1, 5, 0, 0, 5, 0, 200, 100, 100);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 1, 0, 200, 100, 0);
        String defaultRangeSkill = newSkill("邻格技能", 2, null);          // use_range 缺省 = 1
        String rangeTwoSkill = newSkill("两格技能", 2, 2);                 // use_range = 2
        equip(duel.actorCharacter(), defaultRangeSkill);
        equip(duel.actorCharacter(), rangeTwoSkill);
        String weaponItem = newWeapon("长剑", 2);                          // attack_range = 2
        String weaponRow = addEquippedWeapon(duel.actorCharacter(), weaponItem);
        place(duel.actorCharacter(), world.mapId(), 1, 1);

        // ① 对角 (2,2)：切比雪夫 1 → 技能施放 / 技能伤害 / 武器伤害全部放行
        place(duel.targetCharacter(), world.mapId(), 2, 2);
        assertThat(castSkill(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(),
                defaultRangeSkill).getStatusCode()).as("技能对角距离 1 合法").isEqualTo(HttpStatus.OK);
        assertThat(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(),
                defaultRangeSkill).getStatusCode()).as("技能伤害对角距离 1 合法").isEqualTo(HttpStatus.OK);
        assertThat(weaponAttack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(),
                weaponRow).getStatusCode()).as("武器对角距离 1 合法").isEqualTo(HttpStatus.OK);

        // ② 对角 (3,3)：切比雪夫 2 = use_range(2) / attack_range(2) 的边界 → 放行
        // （批次 121）每角色每战役回合最多一次武器攻击：① 已用掉本回合的武器攻击，先推进一回合。
        nextRound(world.token(), duel.battleId());
        moveTargetTo(world, duel, 3, 3);
        assertThat(castSkill(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(),
                rangeTwoSkill).getStatusCode()).as("技能对角距离 2 边界放行").isEqualTo(HttpStatus.OK);
        assertThat(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(),
                rangeTwoSkill).getStatusCode()).as("技能伤害对角距离 2 边界放行").isEqualTo(HttpStatus.OK);
        assertThat(weaponAttack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(),
                weaponRow).getStatusCode()).as("武器对角距离 2 边界放行").isEqualTo(HttpStatus.OK);

        // ③ 对角 (4,4)：切比雪夫 3 > 2 → 三种行动都 40949
        moveTargetTo(world, duel, 4, 4);
        assertCode(castSkill(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), rangeTwoSkill),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertCode(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), rangeTwoSkill),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertCode(weaponAttack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), weaponRow),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);

        // ④ 空手（未装备武器）= 1：对角邻格放行、距离 2 → 40949
        moveTargetTo(world, duel, 4, 3);   // 切比雪夫 max(3,2) = 3
        assertCode(weaponAttack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), null),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        // （批次 121）每角色每战役回合最多一次武器攻击：② 的武器攻击已用掉，推进一回合再打
        nextRound(world.token(), duel.battleId());
        moveTargetTo(world, duel, 2, 2);   // 对角邻格
        assertThat(weaponAttack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), null)
                .getStatusCode()).as("空手对角邻格放行").isEqualTo(HttpStatus.OK);
        moveTargetTo(world, duel, 1, 3);   // 切比雪夫 2
        assertCode(weaponAttack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), null),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
    }

    /**
     * §60.1 第 1 条 + §54.6：战役层（无进行中战斗）`SAY` 的邻格判定 = **8 邻**。
     *
     * 对角相邻（切比雪夫 1）合法；距离 2 → `40949`。旧曼哈顿口径下对角会被判成 2 而拒绝。
     */
    @Test
    void campaignSayAdjacencyIsChebyshev() {
        World world = newWorldWith(5, 6);
        String actorCard = newNpcCard(world.token(), "说书人甲");
        String targetCard = newNpcCard(world.token(), "说书人乙");
        // （批次 95 / 契约 §88.2）本批起数值空值按 0 → 空生命即鬼魂态（除结束回合外不能行动）：
        // SAY 也是战役层动作，夹具必须给生命值，否则会先撞 40916 而不是距离判据。
        setVitals(actorCard, 100, 10, 100, 100, 0);
        setVitals(targetCard, 100, 10, 100, 100, 0);
        String actorCc = campaignCharacter(world.campaignId(), actorCard);
        String targetCc = campaignCharacter(world.campaignId(), targetCard);
        place(actorCard, world.mapId(), 1, 1);
        place(targetCard, world.mapId(), 2, 2);   // 对角，切比雪夫 1
        finishSessionAtChapter(world);

        assertThat(campaignAction(world, "SAY", actorCc,
                body("sayText", "对角也听得见", "targetCampaignCharacterId", targetCc))
                .getStatusCode()).as("战役层对角相邻合法（8 邻）").isEqualTo(HttpStatus.OK);

        // 距离 2 → 40949
        jdbc.update("update public.t_character_position set row_no = 1, col_no = 3"
                + " where character_id = ? and map_id = ?", targetCard, world.mapId());
        assertCode(campaignAction(world, "SAY", actorCc,
                body("sayText", "够不着", "targetCampaignCharacterId", targetCc)),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
    }

    // ==================== 二、移动寻路：8 邻 / 斜走 ====================

    /** §60.1 第 2 条：**斜走 1 步**消耗 = 进入目标格的 `move_cost`（不额外加价、不按 2 格算）。 */
    @Test
    void diagonalMoveCostsOnlyTheTargetCell() {
        World world = newWorldWith(4, 4);
        Duel duel = newDuel(world);
        setCharacter(duel.actorCharacter(), 5, 0, 0, 0, 0, 0, 100, 10, 0);
        place(duel.actorCharacter(), world.mapId(), 1, 1);
        setCell(world.mapId(), 2, 2, 1, 4);

        Map<String, Object> action = data(move(world, duel, 2, 2));

        assertThat(action.get("actionType")).isEqualTo("MOVE");
        assertThat(action.get("staminaCost")).as("斜走消耗 = 目标格 move_cost = 4").isEqualTo(4);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("扣 4 点").isEqualTo(6);
        assertThat(jdbc.queryForObject("select row_no from public.t_character_position"
                        + " where character_id = ? and map_id = ?", Integer.class,
                duel.actorCharacter(), world.mapId())).as("位置到 (2,2)").isEqualTo(2);
    }

    /**
     * §60.1 第 2 条 + §59：最短路径的邻居是 **8 邻**，总消耗 = 逐格进入消耗之和。
     *
     * 从 (0,0) 到 (2,3)：只走正交最少 5 格（消耗 5）；允许斜走后
     * `(1,1) → (2,2) → (2,3)` 只进 3 格（消耗 3）——断言 3 证明实现真的按 8 邻求最短路。
     */
    @Test
    void mixedDiagonalOrthogonalPathAccumulates() {
        World world = newWorldWith(4, 5);
        Duel duel = newDuel(world);
        setCharacter(duel.actorCharacter(), 5, 0, 0, 0, 0, 0, 100, 10, 0);
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        setCell(world.mapId(), 1, 1, 1, 1);
        setCell(world.mapId(), 2, 2, 1, 1);
        setCell(world.mapId(), 2, 3, 1, 1);

        Map<String, Object> action = data(move(world, duel, 2, 3));

        assertThat(action.get("staminaCost"))
                .as("斜+直混合最短路径 = (1,1)+(2,2)+(2,3) = 3").isEqualTo(3);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("扣总消耗 3").isEqualTo(7);
        assertThat(jdbc.queryForObject("select row_no from public.t_character_position"
                        + " where character_id = ? and map_id = ?", Integer.class,
                duel.actorCharacter(), world.mapId())).isEqualTo(2);
        assertThat(jdbc.queryForObject("select col_no from public.t_character_position"
                        + " where character_id = ? and map_id = ?", Integer.class,
                duel.actorCharacter(), world.mapId())).isEqualTo(3);
    }

    /** §59：8 邻路径的**总消耗**超过剩余体力 → `40915`，message 带总消耗，且拒绝不留痕。 */
    @Test
    void overdrawOnDiagonalPathIsRejectedWithTotal() {
        World world = newWorldWith(4, 5);
        Duel duel = newDuel(world);
        setCharacter(duel.actorCharacter(), 5, 0, 0, 0, 0, 0, 100, 2, 0);   // 只剩 2 点
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        setCell(world.mapId(), 1, 1, 1, 1);
        setCell(world.mapId(), 2, 2, 1, 1);
        setCell(world.mapId(), 2, 3, 1, 1);

        ResponseEntity<Map> resp = move(world, duel, 2, 3);
        assertCode(resp, HttpStatus.CONFLICT, ErrorCode.STAMINA_NOT_ENOUGH);
        assertThat(String.valueOf(resp.getBody().get("message")))
                .as("message 带本次总消耗 3").contains("3");
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("被拒时体力不变").isEqualTo(2);
        assertThat(jdbc.queryForObject("select row_no from public.t_character_position"
                        + " where character_id = ? and map_id = ?", Integer.class,
                duel.actorCharacter(), world.mapId())).as("被拒时位置不变").isZero();
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where battle_id = ?",
                Integer.class, duel.battleId())).as("被拒不落行动记录").isZero();
    }

    // ==================== 三、体力上限 = 等级×2 + 有效敏捷 ====================

    /**
     * §60.1 第 2 条 / 业务规则 §21.2：`上限 = 等级 × 2 + 有效敏捷`
     * （基础 + 天赋 `EFFECTIVE` + 已装配**被动**技能 + 已装备物品）。
     *
     * 本用例：等级 2、基础敏捷 1，三路各 +1 → 上限 = 4 + 1 + 3 = **8**；
     * 同时把当前值改成 3，断言**上限提高不补满**（当前仍是 3）。
     * 角色卡详情与 `/board` 都应读到推导值（`max_stamina_point` 只是落点列）。
     */
    @Test
    void staminaCapAddsTalentPassiveSkillAndEquippedItemAgility() {
        World world = newWorldWith(4, 4);
        String card = newNpcCardWithNumbers(world.token(), "敏捷堆叠卡", 2, 1);
        String cc = campaignCharacter(world.campaignId(), card);
        jdbc.update("update public.t_character set stamina_point = 3 where character_id = ?", card);

        // 造数据前：上限 = 2×2 + 1 = 5，当前 = 3
        Map<String, Object> before = cardView(world.token(), card);
        assertThat(before.get("maxStaminaPoint")).as("基础公式").isEqualTo(5);
        assertThat(before.get("staminaPoint")).as("当前值取库存值").isEqualTo(3);

        // 三路各 +1 敏捷（常驻）：天赋 EFFECTIVE / 被动技能 EQUIPPED / 物品 HELD 且已装备
        grantTalent(card, "敏捷天赋", "AGILITY", 1);
        grantPassiveSkill(card, "敏捷被动", "AGILITY", 1);
        grantEquippedItem(card, "敏捷护甲", "AGILITY", 1, "BODY");

        Map<String, Object> after = cardView(world.token(), card);
        assertThat(after.get("maxStaminaPoint"))
                .as("等级 2×2 + 基础敏捷 1 + 天赋 1 + 被动 1 + 物品 1 = 8").isEqualTo(8);
        assertThat(after.get("staminaPoint")).as("上限提高不补满当前值").isEqualTo(3);

        // `/board` 的聚合读口给同一份推导值
        Map<String, Object> boardCharacter = boardCharacterOf(world, cc);
        assertThat(boardCharacter.get("maxStaminaPoint")).as("桌面读到同一份推导上限").isEqualTo(8);
        assertThat(boardCharacter.get("staminaPoint")).as("桌面读当前体力").isEqualTo(3);

        // 位置读口（`PositionView`）也是推导值——体力上限没有第二个真源
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("p"), card, world.mapId(), 0, 0, "ON_MAP",
                LocalDateTime.now(), LocalDateTime.now());
        Map<String, Object> position = data(get(
                "/api/characters/" + card + "/position?mapId=" + world.mapId(), world.token()));
        assertThat(position.get("maxStaminaPoint")).as("位置读口的上限同为推导值 8").isEqualTo(8);
        assertThat(position.get("staminaPoint")).as("位置读口当前体力").isEqualTo(3);
    }

    /**
     * §21.2 第 2 条：**临时状态不计入上限**（但确实计入有效属性）。
     *
     * 先造一条 `T_CHARACTER_STATE`（`ACTIVE`、剩 2 回合、敏捷 +5）：
     * - 有效属性接口的 `effective.agility` 变成 1 + 5 = 6（证明状态真的在生效）；
     * - 体力上限仍是 `2×2 + 基础敏捷 1 = 5`（证明上限公式**只取常驻三路**）。
     */
    @Test
    void temporaryStateDoesNotRaiseStaminaCap() {
        World world = newWorldWith(4, 4);
        String card = newNpcCardWithNumbers(world.token(), "临时状态卡", 2, 1);
        campaignCharacter(world.campaignId(), card);

        assertThat(cardView(world.token(), card).get("maxStaminaPoint"))
                .as("无状态时上限 = 2×2 + 1 = 5").isEqualTo(5);

        // 临时的角色状态（不在常驻三路里）
        jdbc.update("insert into public.t_character_state"
                        + " (state_id, character_id, attr_code, modifier_value, source_type, source_id,"
                        + " remaining_rounds, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                newId("st"), card, "AGILITY", 5, "SKILL", newSkillIdForState(), 2, "ACTIVE",
                LocalDateTime.now(), LocalDateTime.now());

        Map<String, Object> attrs = data(get("/api/characters/" + card + "/effective-attrs", world.token()));
        @SuppressWarnings("unchecked")
        Map<String, Object> effective = (Map<String, Object>) attrs.get("effective");
        assertThat(effective.get("agility")).as("临时状态计入有效属性：1 + 5 = 6").isEqualTo(6);
        assertThat(cardView(world.token(), card).get("maxStaminaPoint"))
                .as("临时状态**不计入**体力上限").isEqualTo(5);
    }

    // ==================== 四、/board 角色详情字段 ====================

    /**
     * §60.1 第 3 条：`CharacterView` 的 15 个新字段由 `/board` **一次查询**给全，
     * 不新增接口、前端不做多接口 join。
     */
    @Test
    void boardCarriesCharacterStatusFields() {
        World world = newWorldWith(4, 4);
        String admin = createUserAndLogin("it_b56_admin_" + suffix, Roles.ADMIN);
        String professionId = createProfession(admin, "桌面职业");
        String card = newNpcCardWithNumbers(world.token(), "桌面状态卡", 3, 2);
        // 数值列（职业等级 / 经验 / 资源点）没有写接口，夹具直接落库
        jdbc.update("update public.t_character set profession_id = ?, profession_level = ?,"
                        + " exp = ?, profession_exp = ?, health_point = ?, max_health_point = ?,"
                        + " spirit_point = ?, max_spirit_point = ?, profession_point = ?, mind_point = ?"
                        + " where character_id = ?",
                professionId, 2, 150, 80, 7, 12, 4, 9, 6, 2, card);
        String cc = campaignCharacter(world.campaignId(), card);

        Map<String, Object> view = boardCharacterOf(world, cc);

        assertThat(view).containsKeys(
                "ownerNickname", "level", "professionId", "professionName", "professionLevel",
                "exp", "professionExp", "healthPoint", "maxHealthPoint", "spiritPoint",
                "maxSpiritPoint", "professionPoint", "maxProfessionPoint", "mindPoint", "maxMindPoint",
                "staminaPoint", "maxStaminaPoint");
        assertThat(view.get("ownerNickname")).as("卡主昵称（T_USER.nickname）")
                .isEqualTo(me(world.token()).get("nickname"));
        assertThat(view.get("level")).isEqualTo(3);
        assertThat(view.get("professionId")).isEqualTo(professionId);
        assertThat(view.get("professionName")).as("职业名 join T_PROFESSION")
                .isEqualTo("桌面职业_" + suffix);
        assertThat(view.get("professionLevel")).isEqualTo(2);
        assertThat(view.get("exp")).isEqualTo(150);
        assertThat(view.get("professionExp")).isEqualTo(80);
        assertThat(view.get("healthPoint")).isEqualTo(7);
        assertThat(view.get("maxHealthPoint")).isEqualTo(12);
        assertThat(view.get("spiritPoint")).isEqualTo(4);
        assertThat(view.get("maxSpiritPoint")).isEqualTo(9);
        assertThat(view.get("professionPoint")).isEqualTo(6);
        assertThat(view.get("maxProfessionPoint")).as("职业点上限 = floor(职业等级 2 / 10) + 1 = 1（批次 121 起）")
                .isEqualTo(1);
        assertThat(view.get("mindPoint")).isEqualTo(2);
        assertThat(view.get("maxMindPoint")).as("心灵点上限 = floor(等级 / 10) = 3 / 10 = 0（批次 105 起）").isEqualTo(0);
        assertThat(view.get("maxStaminaPoint")).as("体力上限 = 3×2 + 敏捷 2 = 8").isEqualTo(8);
        assertThat(view.get("staminaPoint")).isEqualTo(8);
    }

    /** §60.1 第 3 条：无职业的卡 `professionId` / `professionName` 都是 `null`（不猜）。 */
    @Test
    void boardProfessionNameIsNullWithoutProfession() {
        World world = newWorldWith(4, 4);
        String card = newNpcCardWithNumbers(world.token(), "无职业卡", 2, 1);
        String cc = campaignCharacter(world.campaignId(), card);

        Map<String, Object> view = boardCharacterOf(world, cc);

        assertThat(view.get("professionId")).isNull();
        assertThat(view.get("professionName")).isNull();
        assertThat(view.get("maxProfessionPoint")).as("无职业 / 职业等级空按 0 → floor(0 / 10) + 1 = 1")
                .isEqualTo(1);
        assertThat(view.get("maxStaminaPoint")).as("2×2 + 1 = 5").isEqualTo(5);
    }

    // ==================== 五、（契约 §61）：board 的天赋 / 技能数组 ====================

    /**
     * §61：board 的 `talents[]` / `skills[]` **包含全部行**（失效天赋 `INVALID`、未装配技能
     * `UNEQUIPPED` 都返回，`status` 是行的真实状态），且与
     * `GET /api/characters/{id}/abilities` 的两个数组**同源同形状**——这里直接断言两个数组
     * 逐元素相等（同一个 DTO / 同一份读实现，形状不可能漂移）。
     *
     * 否证力：若 board 自己写一份 SQL 或过滤掉失效 / 未装配行，数量或 status 会先红；
     * 若另造了一种形状，逐元素相等也会红（多 / 少字段）。
     */
    @SuppressWarnings("unchecked")
    @Test
    void boardCarriesTalentsAndSkillsFromAbilitiesSource() {
        World world = newWorldWith(4, 4);
        String card = newNpcCardWithNumbers(world.token(), "能力面板卡", 2, 1);
        String cc = campaignCharacter(world.campaignId(), card);

        // 2 个天赋：1 生效 + 1 失效；2 个技能：1 已装配（被动）+ 1 已拆下。每条都带一条效果明细
        grantTalentWithStatus(card, "生效天赋", "AGILITY", 1, "EFFECTIVE");
        grantTalentWithStatus(card, "失效天赋", "STRENGTH", 2, "INVALID");
        grantSkillWithStatus(card, "装配被动", "PASSIVE", "EQUIPPED", "CONSTITUTION", 1);
        grantSkillWithStatus(card, "拆下技能", "ACTIVE", "UNEQUIPPED", "STRENGTH", 1);

        Map<String, Object> boardCharacter = boardCharacterOf(world, cc);
        List<Map<String, Object>> boardTalents = (List<Map<String, Object>>) boardCharacter.get("talents");
        List<Map<String, Object>> boardSkills = (List<Map<String, Object>>) boardCharacter.get("skills");

        assertThat(boardTalents).as("2 个天赋行（含失效行）").hasSize(2);
        assertThat(boardSkills).as("2 个技能行（含未装配行）").hasSize(2);
        assertThat(boardTalents.stream().map(row -> row.get("status")))
                .as("失效天赋也返回，status 是真实状态")
                .containsExactlyInAnyOrder("EFFECTIVE", "INVALID");
        assertThat(boardSkills.stream().map(row -> row.get("status")))
                .as("未装配技能也返回，status 是真实状态")
                .containsExactlyInAnyOrder("EQUIPPED", "UNEQUIPPED");
        assertThat(boardTalents).allSatisfy(row ->
                assertThat((List<?>) row.get("effects")).as("天赋效果明细非空").isNotEmpty());
        assertThat(boardSkills).allSatisfy(row ->
                assertThat((List<?>) row.get("effects")).as("技能效果明细非空").isNotEmpty());
        assertThat(boardTalents).extracting(row -> row.get("talentName"))
                .containsExactlyInAnyOrder("生效天赋_" + suffix, "失效天赋_" + suffix);
        assertThat(boardSkills).extracting(row -> row.get("skillName"))
                .containsExactlyInAnyOrder("装配被动_" + suffix, "拆下技能_" + suffix);

        // 同源：与 abilities 端点（卡主可读）的两个数组逐元素相等
        Map<String, Object> abilities = data(get("/api/characters/" + card + "/abilities", world.token()));
        assertThat(boardTalents).as("talents 与 abilities 端点同源同形状")
                .isEqualTo(abilities.get("talents"));
        assertThat(boardSkills).as("skills 与 abilities 端点同源同形状")
                .isEqualTo(abilities.get("skills"));
    }

    /** §61：没有天赋 / 技能的卡 → 两个字段是**空数组**（不是 `null`），前端不用判空态类型。 */
    @SuppressWarnings("unchecked")
    @Test
    void boardReturnsEmptyTalentAndSkillArraysNotNull() {
        World world = newWorldWith(4, 4);
        String card = newNpcCard(world.token(), "空白能力卡");
        String cc = campaignCharacter(world.campaignId(), card);

        Map<String, Object> view = boardCharacterOf(world, cc);

        assertThat(view).containsKeys("talents", "skills");
        assertThat(view.get("talents")).as("空数组而不是 null").isInstanceOf(List.class);
        assertThat((List<Object>) view.get("talents")).isEmpty();
        assertThat(view.get("skills")).as("空数组而不是 null").isInstanceOf(List.class);
        assertThat((List<Object>) view.get("skills")).isEmpty();
    }

    // ==================== 夹具：世界 / 战斗 / 桌面 ====================

    /** 一套「店家 + 已发布且已上架的剧本 + 战役 + 地图」。 */
    private record World(String token, String campaignId, String scenarioId, String chapterId, String mapId) {
    }

    /** 一场最小战斗：两个 NPC 参战者。 */
    private record Duel(String battleId, String actorCc, String targetCc,
                        String actorCharacter, String targetCharacter) {
    }

    private World newWorldWith(int rows, int cols) {
        String token = createShopAndLogin("it_b56_shop_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "批次56剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "批次56书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "批次56团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "批次56地图_" + UUID.randomUUID(),
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        return new World(token, campaignId, scenarioId, chapterId, mapId);
    }

    private Duel newDuel(World world) {
        String actorCharacter = newNpcCard(world.token(), "战斗者甲");
        String targetCharacter = newNpcCard(world.token(), "战斗者乙");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        String battleId = data(post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", world.mapId()), world.token())).get("battleId").toString();
        addParticipant(world.token(), battleId, actorCc);
        addParticipant(world.token(), battleId, targetCc);
        return new Duel(battleId, actorCc, targetCc, actorCharacter, targetCharacter);
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters",
                body("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    /**
     * 建一张带数值的 NPC 卡（等级 + 五项属性；体力两列由服务端按旧公式落点）。
     *
     * 五项属性受**额度**约束（批次 97 / 契约 §90.1 第 7 条：额度 = `10 + 5 × max(0, 等级 − 1)`，
     * 后端只拦超过）：这里固定力量 / 体质 / 精神各 1，魅力补足到 **10**，
     * **敏捷由参数给**——方便按等级×2+敏捷推上限。合计恒 10，在额度内
     * （等级 1 恰为 10、等级 2/3 额度更大，故不必按等级改夹具）。
     */
    private String newNpcCardWithNumbers(String token, String name, int level, int agility) {
        int charisma = 10 - 3 - agility;
        ResponseEntity<Map> resp = post("/api/npc-characters", body(
                "characterName", name + "_" + suffix,
                // 夹具种族没有 T_RACE_ATTR 行 → 五项种族值按 0 读，下面的分配合计正好 10 点（额度之内）
                "gender", "M", "raceId", fixtureRaceId(),
                "level", level,
                "strength", 1, "constitution", 1, "spirit", 1, "agility", agility, "charm", charisma), token);
        assertThat(resp.getStatusCode()).as("建卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    /** 角色卡详情（走真实接口；`maxStaminaPoint` 应已改为推导值）。 */
    private Map<String, Object> cardView(String token, String cardId) {
        return data(get("/api/npc-characters/" + cardId, token));
    }

    /** 建一栋建筑（单位形状，原点由落位决定）。 */
    private String newBuilding(String token, String name, List<Map<String, Object>> cells) {
        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", name + "_" + suffix, "buildingDesc", "批次129",
                "destructible", 1, "cells", cells), token);
        assertThat(resp.getStatusCode()).as("建建筑应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buildingId").toString();
    }

    private void placeBuilding(String token, String mapId, String buildingId, int originRow, int originCol) {
        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", originRow, "originCol", originCol), token);
        assertThat(resp.getStatusCode()).as("落位应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private static Map<String, Object> entranceCell(int rowNo, int colNo) {
        return Map.of("rowNo", rowNo, "colNo", colNo, "cellType", "GRASS",
                "passable", 1, "isEntrance", 1);
    }

    private static Map<String, Object> buildingCell(int rowNo, int colNo) {
        return Map.of("rowNo", rowNo, "colNo", colNo, "cellType", "GRASS",
                "passable", 1, "isEntrance", 0);
    }

    private String createProfession(String admin, String name) {
        return data(post("/api/professions",
                body("professionName", name + "_" + suffix), admin)).get("professionId").toString();
    }

    private String campaignCharacter(String campaignId, String characterId) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                id, campaignId, characterId, "ACTIVE", CombatStatuses.FIGHTABLE, now, now);
        return id;
    }

    private void addParticipant(String token, String battleId, String campaignCharacterId) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", campaignCharacterId), token);
        assertThat(resp.getStatusCode()).as("加参战者应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 战役层动作入口（不带 `battleId` → 落在战役层）。 */
    private ResponseEntity<Map> campaignAction(World world, String actionType, String actorCc,
                                               Map<String, Object> extra) {
        Map<String, Object> body = new HashMap<>(extra);
        body.put("actionType", actionType);
        body.put("actorCampaignCharacterId", actorCc);
        return post("/api/campaigns/" + world.campaignId() + "/actions", body, world.token());
    }

    /** 造一场已结束场次，把「最新进度章节」指到这张地图所在的章节（战役层移动 / 对话要看图）。 */
    private void finishSessionAtChapter(World world) {
        String sessionId = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();
        post("/api/sessions/" + sessionId + "/finish",
                body("progressChapterId", world.chapterId()), world.token());
    }

    /** `/board` 里该战役角色卡那一条（桌面聚合的读口就是被测接口）。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> boardCharacterOf(World world, String campaignCharacterId) {
        Map<String, Object> board = data(get("/api/campaigns/" + world.campaignId() + "/board", world.token()));
        List<Map<String, Object>> characters = (List<Map<String, Object>>) board.get("characters");
        return characters.stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("桌面上没有这一条角色：" + campaignCharacterId));
    }

    private Map<String, Object> me(String token) {
        return data(get("/api/users/me", token));
    }

    /**
     * D149（批次 129 / 契约 §122）：建筑内行动者的可交互对象。
     * 非入口格 → 只能交互本建筑内；入口格 → 本建筑内 + 入口格的建筑外邻格。
     */
    @Test
    void buildingInteractionRangeRestrictsSayAndWeaponAttack() {
        World world = newWorldWith(6, 6);
        finishSessionAtChapter(world);
        String actorCard = newNpcCard(world.token(), "建筑内行动者");
        String insideCard = newNpcCard(world.token(), "建筑内目标");
        String outsideCard = newNpcCard(world.token(), "建筑外邻格目标");
        String entranceNbrCard = newNpcCard(world.token(), "入口外邻格目标");
        String actorCc = campaignCharacter(world.campaignId(), actorCard);
        String insideCc = campaignCharacter(world.campaignId(), insideCard);
        String outsideCc = campaignCharacter(world.campaignId(), outsideCard);
        String entranceNbrCc = campaignCharacter(world.campaignId(), entranceNbrCard);
        setVitals(actorCard, 10, 10, 10, 0, 0);
        setVitals(insideCard, 10, 10, 10, 0, 0);
        setVitals(outsideCard, 10, 10, 10, 0, 0);
        setVitals(entranceNbrCard, 10, 10, 10, 0, 0);
        place(actorCard, world.mapId(), 3, 3);        // 建筑内非入口格
        place(insideCard, world.mapId(), 2, 3);       // 本建筑内（相邻）
        place(outsideCard, world.mapId(), 4, 4);      // 建筑外（与行动者相邻）
        place(entranceNbrCard, world.mapId(), 1, 1);  // 入口格 (2,2) 的建筑外邻格
        String buildingId = newBuilding(world.token(), "批次129建筑", List.of(
                entranceCell(0, 0), buildingCell(0, 1), buildingCell(1, 0), buildingCell(1, 1)));
        placeBuilding(world.token(), world.mapId(), buildingId, 2, 2);

        // ① 非入口格：本建筑内可对话
        assertThat(campaignAction(world, "SAY", actorCc,
                Map.of("sayText", "在屋里", "targetCampaignCharacterId", insideCc)).getStatusCode())
                .as("本建筑内对象应可对话").isEqualTo(HttpStatus.OK);
        // ② 非入口格：建筑外相邻目标（距离 1）也被建筑规则挡住
        ResponseEntity<Map> blockedSay = campaignAction(world, "SAY", actorCc,
                Map.of("sayText", "对外喊", "targetCampaignCharacterId", outsideCc));
        assertCode(blockedSay, HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(String.valueOf(blockedSay.getBody())).contains("建筑");
        // ③ 非入口格：武器攻击建筑外相邻目标 → 40949（距离够，建筑规则挡）
        assertCode(campaignAction(world, "WEAPON_DAMAGE", actorCc,
                Map.of("targetCampaignCharacterId", outsideCc)),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);

        // ④ 入口格：入口格的建筑外邻格可对话
        //
        // 先推进一个战役回合：批次 147 / 契约 §139 起一回合只能说一次话，同一 actorCc
        // 在同一回合连发第二句会先撞 40969，判据就不再指向建筑规则。推进回合是夹具手段
        // （无战斗时没有「下一回合」入口，与 BattleWeaponDamageFlowTest 同一做法），
        // 建筑落位与距离判据都不随回合变化。
        bumpCampaignRound(world);
        jdbc.update("update public.t_character_position set row_no = 2, col_no = 2"
                + " where character_id = ? and status = 'ON_MAP'", actorCard);
        assertThat(campaignAction(world, "SAY", actorCc,
                Map.of("sayText", "在门口", "targetCampaignCharacterId", entranceNbrCc)).getStatusCode())
                .as("入口格的建筑外邻格应可对话").isEqualTo(HttpStatus.OK);
        // ⑤ 入口格：本建筑内仍可对话（再推进一回合，原因同上）
        bumpCampaignRound(world);
        assertThat(campaignAction(world, "SAY", actorCc,
                Map.of("sayText", "回头", "targetCampaignCharacterId", insideCc)).getStatusCode())
                .as("入口格仍可对话本建筑内对象").isEqualTo(HttpStatus.OK);
    }

    /**
     * 2026-11-27 补充口径：① 建筑外的角色不能与建筑内（非入口格）的对象交互；
     * ③ 角色不能与非所处地图的对象交互（目标没有本图位置 → 40949）。
     */
    @Test
    void outsideActorCannotInteractWithDeepInsideBuildingOrOtherMap() {
        World world = newWorldWith(6, 6);
        finishSessionAtChapter(world);
        String actorCard = newNpcCard(world.token(), "建筑外行动者");
        String entranceCard = newNpcCard(world.token(), "入口格目标");
        String insideCard = newNpcCard(world.token(), "建筑内非入口格目标");
        String otherMapCard = newNpcCard(world.token(), "他图目标");
        String actorCc = campaignCharacter(world.campaignId(), actorCard);
        String entranceCc = campaignCharacter(world.campaignId(), entranceCard);
        String insideCc = campaignCharacter(world.campaignId(), insideCard);
        String otherMapCc = campaignCharacter(world.campaignId(), otherMapCard);
        setVitals(actorCard, 10, 10, 10, 0, 0);
        setVitals(entranceCard, 10, 10, 10, 0, 0);
        setVitals(insideCard, 10, 10, 10, 0, 0);
        setVitals(otherMapCard, 10, 10, 10, 0, 0);
        place(actorCard, world.mapId(), 3, 1);      // 建筑外，紧邻入口格 (2,2) 与建筑格 (3,2)
        place(entranceCard, world.mapId(), 2, 2);   // 入口格
        place(insideCard, world.mapId(), 3, 2);     // 建筑内非入口格
        // otherMapCard 在**别的地图**上有一行 ON_MAP：目标不在所处地图
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("p"), otherMapCard, "other_map_" + suffix, 0, 0, "ON_MAP",
                java.time.LocalDateTime.now(), java.time.LocalDateTime.now());
        String buildingId = newBuilding(world.token(), "批次129外建筑", List.of(
                entranceCell(0, 0), buildingCell(0, 1), buildingCell(1, 0), buildingCell(1, 1)));
        placeBuilding(world.token(), world.mapId(), buildingId, 2, 2);

        // ① 建筑外 ↔ 入口格：允许
        assertThat(campaignAction(world, "SAY", actorCc,
                Map.of("sayText", "门口", "targetCampaignCharacterId", entranceCc)).getStatusCode())
                .as("建筑外可与入口格对象交互").isEqualTo(HttpStatus.OK);
        // ② 建筑外 ↔ 建筑内非入口格：拒绝
        ResponseEntity<Map> deepInside = campaignAction(world, "SAY", actorCc,
                Map.of("sayText", "隔墙", "targetCampaignCharacterId", insideCc));
        assertCode(deepInside, HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(String.valueOf(deepInside.getBody())).contains("建筑");
        // ③ 目标不在本图（没有位置行）：拒绝
        ResponseEntity<Map> otherMap = campaignAction(world, "SAY", actorCc,
                Map.of("sayText", "跨图", "targetCampaignCharacterId", otherMapCc));
        assertCode(otherMap, HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(String.valueOf(otherMap.getBody())).contains("地图");
    }

    /**
     * 2026-11-28（用户手测）：战役桌面切到非行动者所在图后，行动者不能与本图任何对象交互。
     */
    @Test
    void actorOnAnotherMapCannotInteractWithThisMapTargets() {
        World world = newWorldWith(6, 6);
        finishSessionAtChapter(world);
        String actorCard = newNpcCard(world.token(), "他图行动者");
        String targetCard = newNpcCard(world.token(), "本图目标");
        String actorCc = campaignCharacter(world.campaignId(), actorCard);
        String targetCc = campaignCharacter(world.campaignId(), targetCard);
        setVitals(actorCard, 10, 10, 10, 0, 0);
        setVitals(targetCard, 10, 10, 10, 0, 0);
        // 行动者只站在**别的地图**上；本图（进度章节图）没有位置行
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("p"), actorCard, "other_map_" + suffix, 0, 0, "ON_MAP",
                java.time.LocalDateTime.now(), java.time.LocalDateTime.now());
        place(targetCard, world.mapId(), 2, 2);

        ResponseEntity<Map> say = campaignAction(world, "SAY", actorCc,
                Map.of("sayText", "跨图", "targetCampaignCharacterId", targetCc));
        assertCode(say, HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
        assertThat(String.valueOf(say.getBody())).contains("地图");
        assertCode(campaignAction(world, "WEAPON_DAMAGE", actorCc,
                Map.of("targetCampaignCharacterId", targetCc)),
                HttpStatus.CONFLICT, ErrorCode.TARGET_OUT_OF_RANGE);
    }

    // ==================== 夹具：位置 / 地形 / 数值 ====================

    private void place(String characterId, String mapId, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo, "ON_MAP",
                LocalDateTime.now(), LocalDateTime.now());
    }

    /**
     * 战役回合 +1（夹具手段）：无战斗时没有「下一回合」端点，与 {@code BattleWeaponDamageFlowTest}
     * 同一做法。批次 147 起「一回合只能说一次话」需要一个跨回合的夹具入口。
     */
    private void bumpCampaignRound(World world) {
        jdbc.update("update public.t_campaign set round_no = round_no + 1 where campaign_id = ?",
                world.campaignId());
    }

    private void moveTargetTo(World world, Duel duel, int rowNo, int colNo) {
        jdbc.update("update public.t_character_position set row_no = ?, col_no = ?"
                + " where character_id = ? and map_id = ?", rowNo, colNo, duel.targetCharacter(), world.mapId());
    }

    private void setCell(String mapId, int rowNo, int colNo, int passable, int moveCost) {
        jdbc.update("update public.t_map_cell set passable = ?, move_cost = ?"
                + " where map_id = ? and row_no = ? and col_no = ?", passable, moveCost, mapId, rowNo, colNo);
    }

    /** 通用数值夹具：等级 + 五属性 + 生命 / 体力 / 职业点。 */
    private void setCharacter(String characterId, int level, int strength, int constitution, int spirit,
                              int agility, int charm, int health, int stamina, int profession) {
        jdbc.update("update public.t_character set level = ?, strength = ?, constitution = ?, spirit = ?,"
                        + " agility = ?, charm = ?, health_point = ?, stamina_point = ?, profession_point = ?,"
                        + " updated_at = ? where character_id = ?",
                level, strength, constitution, spirit, agility, charm, health, stamina, profession,
                LocalDateTime.now(), characterId);
    }

    private void setVitals(String characterId, int maxHealth, int health, int stamina, int profession, int mind) {
        jdbc.update("update public.t_character set max_health_point = ?, health_point = ?,"
                        + " stamina_point = ?, profession_point = ?, mind_point = ?, updated_at = ?"
                        + " where character_id = ?",
                maxHealth, health, stamina, profession, mind, LocalDateTime.now(), characterId);
    }

    // ==================== 夹具：物品 / 技能 / 天赋 / 装备 / 状态 ====================

    /** 消耗品定义；`useRange = null` = 不填（缺省 1）。 */
    private String newItem(String name, int healAmount, int stackable, Integer useRange) {
        String itemId = newId("it");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, status, heal_amount,"
                        + " stackable, use_range, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                itemId, name + "_" + suffix, "CONSUMABLE", "ENABLED", healAmount, stackable, useRange, now, now);
        return itemId;
    }

    /** 武器定义（`attack_range` 决定 `WEAPON_DAMAGE` 的距离上限）。 */
    private String newWeapon(String name, int attackRange) {
        String itemId = newId("it");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, status, weapon_damage,"
                        + " attack_range, stackable, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                itemId, name + "_" + suffix, "WEAPON", "ENABLED", 2, attackRange, 0, now, now);
        return itemId;
    }

    /** 角色物品行（`status = HELD`，不占装备槽）。 */
    private String addHeldItem(String characterId, String itemId, int quantity) {
        String rowId = newId("ci");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, quantity, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?)",
                rowId, characterId, itemId, quantity, "HELD", now, now);
        return rowId;
    }

    private String addEquippedWeapon(String characterId, String itemId) {
        String rowId = newId("ci");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, equip_slot, quantity, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                rowId, characterId, itemId, "LEFT_HAND", 1, "HELD", now, now);
        return rowId;
    }

    /**
     * 技能定义（可施放的增益技能：`buff_duration_rounds ≥ 1` 且有一条效果行）。
     *
     * `useRange = null` = 不填（缺省 1）；`skillType = ACTIVE`（技能距离判定与装配类型无关，
     * 用 ACTIVE 是为了同一份定义也能被 `SKILL_CAST` 施放）。
     */
    private String newSkill(String name, int buffDurationRounds, Integer useRange) {
        String skillId = newId("sk");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status,"
                        + " buff_duration_rounds, use_range, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                skillId, name + "_" + suffix, "ACTIVE", "ENABLED", buffDurationRounds, useRange, now, now);
        jdbc.update("insert into public.t_attr_value (attr_value_id, owner_type, owner_id, attr_code,"
                        + " num_value, status, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("av"), "SKILL", skillId, "STRENGTH", 1, "ENABLED", now, now);
        return skillId;
    }

    private void equip(String characterId, String skillId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                newId("cs"), characterId, skillId, "EQUIPPED", now, now);
    }

    /** 天赋定义 + 属性行 + 角色持有一条 `EFFECTIVE` 行。 */
    private void grantTalent(String characterId, String name, String attrCode, int value) {
        grantTalentWithStatus(characterId, name, attrCode, value, "EFFECTIVE");
    }

    /**
     * 天赋定义 + 属性行 + 角色持有一行（状态由参数给，用来造 `INVALID` 失效行）。
     * 定义恒 `ENABLED`（只验 board 的读取口径，不在这里验定义的启停；批次 116 起没有类型 / 等级）。
     */
    private void grantTalentWithStatus(String characterId, String name, String attrCode, int value,
                                       String status) {
        String talentId = newId("tl");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_talent (talent_id, talent_name, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?)",
                talentId, name + "_" + suffix, "ENABLED", now, now);
        attrValue("TALENT", talentId, attrCode, value);
        jdbc.update("insert into public.t_character_talent"
                        + " (character_talent_id, character_id, talent_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                newId("ct"), characterId, talentId, status, now, now);
    }

    /** 被动技能定义（`skill_type = PASSIVE`）+ 属性行 + 角色已装配行。 */
    private void grantPassiveSkill(String characterId, String name, String attrCode, int value) {
        grantSkillWithStatus(characterId, name, "PASSIVE", "EQUIPPED", attrCode, value);
    }

    /**
     * 技能定义 + 属性行 + 角色持有一行（类型 / 状态由参数给，用来造
     * `UNEQUIPPED` 未装配行与 `ACTIVE` / `PASSIVE` 两种类型）。
     */
    private void grantSkillWithStatus(String characterId, String name, String skillType, String status,
                                      String attrCode, int value) {
        String skillId = newId("sk");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?)",
                skillId, name + "_" + suffix, skillType, "ENABLED", now, now);
        attrValue("SKILL", skillId, attrCode, value);
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                newId("cs"), characterId, skillId, status, now, now);
    }

    /** 物品定义 + 属性行 + 角色已装备行（`HELD` 且槽位非空 → 计入有效属性）。 */
    private void grantEquippedItem(String characterId, String name, String attrCode, int value,
                                   String equipSlot) {
        String itemId = newId("it");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, status,"
                        + " stackable, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                itemId, name + "_" + suffix, "ARMOR", "ENABLED", 0, now, now);
        attrValue("ITEM", itemId, attrCode, value);
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, equip_slot, quantity, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("ci"), characterId, itemId, equipSlot, 1, "HELD", now, now);
    }

    private void attrValue(String ownerType, String ownerId, String attrCode, int value) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_attr_value (attr_value_id, owner_type, owner_id, attr_code,"
                        + " num_value, status, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("av"), ownerType, ownerId, attrCode, value, "ENABLED", now, now);
    }

    /** 临时状态用一个不存在的技能 id 当来源（视图取不到来源名也没关系，判定只看状态本身）。 */
    private String newSkillIdForState() {
        String skillId = newId("sk");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?)",
                skillId, "临时状态来源技能_" + suffix, "ACTIVE", "ENABLED", now, now);
        return skillId;
    }

    // ==================== 夹具：动作请求 ====================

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

    private ResponseEntity<Map> attack(String token, String battleId, String actorCc,
                                       String targetCc, String skillId) {
        return postAction(battleId, body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId), token);
    }

    /** `characterItemId = null` = 空手（不传该字段）。 */
    private ResponseEntity<Map> weaponAttack(String token, String battleId, String actorCc,
                                             String targetCc, String characterItemId) {
        return postAction(battleId, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId), token);
    }

    private ResponseEntity<Map> move(World world, Duel duel, int rowNo, int colNo) {
        return postAction(duel.battleId(), body(
                "actionType", "MOVE",
                "actorCampaignCharacterId", duel.actorCc(),
                "toRowNo", rowNo,
                "toColNo", colNo), world.token());
    }

    // ==================== 小工具 ====================

    private Integer itemQuantityOf(String characterItemId) {
        return jdbc.queryForObject("select quantity from public.t_character_item"
                + " where character_item_id = ?", Integer.class, characterItemId);
    }

    /** 推进一个战役回合（`POST /api/battles/{id}/rounds/next`）：批次 121 起武器攻击每回合只能一次。 */
    private void nextRound(String token, String battleId) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/rounds/next", null, token);
        assertThat(resp.getStatusCode()).as("推进回合应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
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
}

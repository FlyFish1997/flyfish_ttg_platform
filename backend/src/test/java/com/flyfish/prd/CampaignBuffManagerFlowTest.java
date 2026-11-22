package com.flyfish.prd;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.campaign.CampaignStatuses;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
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
 * 批次 81 / D102（接口契约 §78.3~§78.6；业务规则 §35）：**增减益管理器**（{@code CampaignBuffManager}）
 * 的端到端测试。
 *
 * # 每个用例保护哪一条口径
 *
 * | 用例 | 规则 / 契约 |
 * |---|---|
 * | {@link #campaignStartHangsPassiveSelfBuffAsPermanentWithoutSettling} | 规则 2 / 3：战役开始挂被动自身行，`-1` 无限，不结算 |
 * | {@link #campaignStartSkipsUnequippedDisabledOrMissingBuffRows} | R3 判据：未装配 / 技能停用 / 增减益定义缺失都不挂、也不 500 |
 * | {@link #disabledBuffDefinitionIsNotMountedButExistingInstanceStillTicks} | 实现期口径：增减益定义停用 → 三处新挂载静默跳过，已存在实例照回合递减 |
 * | {@link #roundStartHangsPassiveAndHeldItemWithoutSettling} | 规则 3 / 9 + R2：回合开始挂被动与持有物品 `HOLD` 行，只挂不结算 |
 * | {@link #roundStartSkipsRemovedOrDisabledHeldItem} | R3 判据：`HELD` 才算持有；物品定义停用不挂 |
 * | {@link #turnStartSettlesAllCharacterBuffsAndRepeatsEachTrigger} | 用户拍板第 1 条 / R4：角色回合开始结算**全部**角色级行，重复触发重复结算 |
 * | {@link #turnStartIgnoresMapCellInstances} | R4 末条：地图格实例不参与回合开始结算 |
 * | {@link #skillCastSelfBuffHangsAndSettlesOnCaster} | 规则 4：施放时自身行挂施放者并立即结算一次 |
 * | {@link #skillCastSelfBuffSettlesEvenWhenTargetIsOther} | 规则 4：自身行与「作用目标是谁」无关 |
 * | {@link #skillCastTargetBuffHangsPrimaryTargetWithoutSpreading} | 规则 5：对角色施放只挂主目标一人，不扩散、不结算 |
 * | {@link #skillCastOnCellHangsReleaseCellAndCharactersInRange} | 规则 6：显式释放点 → 该格 + 作用距离内全部格与在用角色（含施放者），不结算 |
 * | {@link #skillCastOnCellWithZeroRangeHangsOnlyOccupiedCell} | 规则 6：`effect_range = 0` → 只有释放点那一格与格上角色 |
 * | {@link #itemUseSelfUseBuffHangsAndSettlesOnUser} | 规则 10：物品 `SELF + USE` 行挂使用者并立即结算一次 |
 * | {@link #itemUseSelfUseBuffSettlesUserEvenWhenTargetIsOther} | 规则 10 对称：自身行挂使用者、目标不被挂/结算（与作用目标无关） |
 * | {@link #itemUseHoldSelfBuffIsNotAppliedOnUse} | R5 末条：`SELF + HOLD` 行只在回合开始挂，使用时不挂 |
 * | {@link #itemUseTargetBuffHangsPrimaryTarget} | 规则 11：物品对角色只挂主目标，不结算 |
 * | {@link #itemUseOnCellHangsCellsAndCharactersInRange} | 规则 12：物品对地图格 → 格 + 范围内角色 |
 * | {@link #battleBranchSkillCastHangsAndSettlesSelfBuff} | 战斗内分支（`BattleService#skillCast`）同样走管理器 |
 * | {@link #battleBranchItemUseMountsCellAndCharacterRows} | 战斗内分支（`BattleService#itemUse`）对地图格扩散 |
 * | {@link #buffsAreIsolatedPerCampaign} | R6 末条 / §28 R7：管理器所有读写按战役隔离 |
 * | {@link #permanentRoundsAreNeverDecrementedOrDeletedWhileFiniteRowsExpire} | R8：`-1` 不递减不删除；有限行递减到 0 删除 |
 * | {@link #finiteHangDoesNotDowngradePermanentRow} | R8：有限回合挂到 `-1` 行不降级（店家手动施加同理） |
 * | {@link #zeroHealthSettlementClearsBuffsAndMarksUnfightable} | §32 R2 / R4：回合开始结算把生命打到 0 → 清空角色级行 + `UNFIGHTABLE` |
 * | {@link #unfightableCharacterIsNotRemountedButIsRemountedAfterRevive} | 实现期口径（P2-2）：0 血不可战斗者不新挂；复活后下一战役回合重挂 |
 * | {@link #pureBuffSkillIsCastableWhileEmptySkillStill40938} | R7：纯增减益技能可施放（`40938` 只对「两者都空」生效） |
 * | {@link #pureBuffItemIsUsableWhilePlainZeroHealItemStill40018} | R7：纯增减益物品可用；消耗品类型要求不变 |
 * | {@link #permanentAttrBuffStillCountsInCampaignEffectiveAttrs} | R8：有效属性存活判据 `remaining_rounds <> 0`（`-1` 计入） |
 * | {@link #npcSnapshotSettlesMultipleSelfRowsCumulativelyInOneAction} | SNAPSHOT 分支回归：NPC 副本同一动作内多条 SELF 即时效果累计生效 |
 *
 * # 夹具纪律
 *
 * - 技能 / 物品定义、`T_SKILL_BUFF` / `T_ITEM_BUFF`、角色卡 / 战役角色卡 / 位置行都**直接落库**
 *   （造前置状态）：定义层的保存与回读由另一个测试类覆盖，这里只关心运行时的挂载 / 结算；
 * - 增减益**定义**走真实接口（`POST /api/buffs`，要它生成 `T_BUFF_EFFECT` 效果行）；
 * - 走真实接口的动作 / 回合 / 先手 / 战役开始，确保测的是生产链路而不是直接调管理器；
 * - 所有数据用 {@link AbstractApiTest#suffix} 与独立战役隔离（同库共享）。
 */
class CampaignBuffManagerFlowTest extends AbstractApiTest {

    private static final String CHARACTER = "CHARACTER";
    private static final String MAP_CELL = "MAP_CELL";
    private static final String SKILL_CAST = "SKILL_CAST";
    private static final String ITEM_USE = "ITEM_USE";
    private static final String SELF = "SELF";
    private static final String CAST_TARGET = "CAST_TARGET";
    private static final String USE_TARGET = "USE_TARGET";
    private static final String HOLD = "HOLD";
    private static final String USE = "USE";
    private static final String PASSIVE = "PASSIVE";
    private static final String ACTIVE = "ACTIVE";

    // ==================== 1：战役开始挂被动自身行（无限 -1，不结算） ====================

    /**
     * 规则 2 / 3（契约 §78.4 第 1 条）：战役 `PREPARING → ONGOING` 时对全部在用角色挂载
     * 「已装配 PASSIVE 技能的 SELF 行」，实例剩余回合 = **`-1`**，且**不结算**（生命不变）。
     */
    @Test
    void campaignStartHangsPassiveSelfBuffAsPermanentWithoutSettling() {
        World world = newWorld("开场被动", 3, 3);
        String card = newNpcCard(world.token(), "被动者");
        String cc = campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);
        String buffId = createBuff(world.token(), "开场回血", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 2)));
        String skillId = newSkillDirect(PASSIVE, null, 1, 0);
        equipSkill(card, skillId);
        insertSkillBuff(skillId, buffId, -1, SELF);

        startCampaign(world);

        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, buffId))
                .as("被动技能自身行 → 无限回合哨兵值 -1").isEqualTo(-1);
        assertThat(healthOf(card)).as("只挂不结算：生命不变").isEqualTo(10);
        assertThat(countOf(world.campaignId(), CHARACTER)).isEqualTo(1);

        // （契约 §78.1 / 业务规则 §35 R8）list 端点原样返回 -1，前端据此显示「无限」
        Map<String, Object> listed = characterBuffs(world).stream()
                .filter(row -> buffId.equals(row.get("buffId")))
                .findFirst().orElseThrow(() -> new AssertionError("列表里应当有这条实例"));
        assertThat(listed.get("remainingRounds")).as("list 原样出参 -1").isEqualTo(-1);
    }

    // ==================== 2：R3 判据负控 ====================

    /**
     * R3 判据：技能**未装配**、技能定义**停用**、增减益定义**缺失**（脏 `T_SKILL_BUFF` 行）
     * 三种情况都不挂，也不让战役开始 500。
     */
    @Test
    void campaignStartSkipsUnequippedDisabledOrMissingBuffRows() {
        World world = newWorld("开场负控", 3, 3);
        String card = newNpcCard(world.token(), "负控者");
        campaignCharacterIn(world.campaignId(), card);

        String buffId = createBuff(world.token(), "不该挂上", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 1)));
        // ① 技能停用 → 不挂
        String disabledSkill = newSkillDirect(PASSIVE, null, 1, 0);
        jdbc.update("update public.t_skill set status = 'DISABLED' where skill_id = ?", disabledSkill);
        equipSkill(card, disabledSkill);
        insertSkillBuff(disabledSkill, buffId, -1, SELF);
        // ② 技能已装配但 PASSIVE + SELF 行指向不存在的增减益 → join 自然排除
        String missingBuffSkill = newSkillDirect(PASSIVE, null, 1, 0);
        equipSkill(card, missingBuffSkill);
        insertSkillBuff(missingBuffSkill, "buff_missing_" + suffix, -1, SELF);
        // ③ 明确未装配的技能 → 不挂
        String unequippedSkill = newSkillDirect(PASSIVE, null, 1, 0);
        insertSkillBuff(unequippedSkill, buffId, -1, SELF);

        startCampaign(world);

        assertThat(countOf(world.campaignId(), CHARACTER))
                .as("停用 / 定义缺失 / 未装配三种情况都不挂").isZero();
    }

    // ==================== 2b：停用增减益定义 → 不新挂，已存在实例照回合递减 ====================

    /**
     * 批次 81 实现期口径（Lead 2026-11-07 裁定）：三个「新挂载」入口都只挂**启用的**增减益定义——
     * 定义停用 → 回合开始挂载 / 技能施放 / 物品使用都**静默跳过**（动作照常成功、不报错、
     * 也不结算）；**已存在的实例行不受影响**，照回合递减（§70.4 第 6 条方向 / §78.8「不回溯」）。
     */
    @Test
    void disabledBuffDefinitionIsNotMountedButExistingInstanceStillTicks() {
        World world = newWorld("停用定义", 3, 3);
        String card = newNpcCard(world.token(), "停用定义使用者");
        String cc = campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);

        String disabledBuff = createBuff(world.token(), "已停用的增减益", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 2)));
        String tickingBuff = createBuff(world.token(), "已挂着的有限增减益", "BUFF", 3,
                List.of(effect("ATTR", "AGILITY", 5)));
        // ① 已存在的有限实例：定义停用**之前**手动施加 2 回合（之后照常递减）
        applyOk(world.token(), world.campaignId(), cc, tickingBuff, Map.of("durationRounds", 2));
        // ② 被动技能自身行（回合开始挂载入口）指向将被停用的定义
        String passiveSkill = newSkillDirect(PASSIVE, null, 1, 0);
        equipSkill(card, passiveSkill);
        insertSkillBuff(passiveSkill, disabledBuff, -1, SELF);
        // ③ 施放 / 使用入口也各挂一条指向同一停用定义的行
        String castSkill = newSkillDirect(ACTIVE, null, 1, 0);
        equipSkill(card, castSkill);
        insertSkillBuff(castSkill, disabledBuff, 2, SELF);
        String itemId = newItemDirect("CONSUMABLE", 0, 1, 0);
        insertItemBuff(itemId, disabledBuff, 2, SELF, USE);
        String itemRow = holdItem(card, itemId);

        disableBuff(world.token(), disabledBuff);
        disableBuff(world.token(), tickingBuff);
        startCampaign(world);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, disabledBuff))
                .as("回合开始挂载：停用定义不新挂").isNull();

        advanceRoundOk(world);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, tickingBuff))
                .as("已存在实例照回合递减（2 → 1）").isEqualTo(1);

        actionOk(world, Map.of("actionType", SKILL_CAST,
                "actorCampaignCharacterId", cc,
                "targetCampaignCharacterId", cc,
                "skillId", castSkill));
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, disabledBuff))
                .as("施放：停用定义不新挂").isNull();
        assertThat(healthOf(card)).as("施放：停用定义不结算").isEqualTo(10);

        actionOk(world, Map.of("actionType", ITEM_USE,
                "actorCampaignCharacterId", cc,
                "targetCampaignCharacterId", cc,
                "characterItemId", itemRow));
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, disabledBuff))
                .as("使用：停用定义不新挂").isNull();
        assertThat(healthOf(card)).as("使用：停用定义不结算").isEqualTo(10);
    }

    // ==================== 3：回合开始挂载（被动 + 持有物品 HOLD），只挂不结算 ====================

    /**
     * 规则 3 / 9 + R2：战役开始与每个战役回合开始都挂「被动技能自身行（`-1`）」+
     * 「持有物品 `SELF + HOLD` 行（行值）」，**只挂不结算**；等该角色自己的回合开始
     * （这里用先手结算端点触发）才逐行结算一次。
     */
    @Test
    void roundStartHangsPassiveAndHeldItemWithoutSettling() {
        World world = newWorld("回合挂载", 3, 3);
        String card = newNpcCard(world.token(), "挂载者");
        String cc = campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);
        setSpirit(card, 10, 100);

        String passiveBuff = createBuff(world.token(), "被动回血", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 2)));
        String skillId = newSkillDirect(PASSIVE, null, 1, 0);
        equipSkill(card, skillId);
        insertSkillBuff(skillId, passiveBuff, -1, SELF);

        String holdBuff = createBuff(world.token(), "持有回神", "BUFF", 3,
                List.of(effect("SPIRIT_POINT", null, 3)));
        String itemId = newItemDirect("CONSUMABLE", 0, 1, 0);
        insertItemBuff(itemId, holdBuff, 2, SELF, HOLD);
        holdItem(card, itemId);

        startCampaign(world);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, passiveBuff)).isEqualTo(-1);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, holdBuff)).as("持有物品行值").isEqualTo(2);
        assertThat(healthOf(card)).as("只挂不结算").isEqualTo(10);
        assertThat(spiritOf(card)).as("只挂不结算").isEqualTo(10);

        // 战役回合开始（BattleService#advanceCampaignRound）：挂载刷新，仍不结算
        advanceRoundOk(world);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, passiveBuff)).as("-1 不被降级").isEqualTo(-1);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, holdBuff)).as("回合开始刷新回行值").isEqualTo(2);
        assertThat(healthOf(card)).isEqualTo(10);
        assertThat(spiritOf(card)).isEqualTo(10);

        // 角色回合开始（先手结算写 turn_order 之后）：全部角色级行逐行结算一次
        settleInitiativeOk(world);
        assertThat(healthOf(card)).as("被动 +2 结算一次").isEqualTo(12);
        assertThat(spiritOf(card)).as("持有物品 +3 结算一次").isEqualTo(13);
    }

    // ==================== 4：持有物品的 R3 判据 ====================

    /** R3 判据：只有 `T_CHARACTER_ITEM.status = HELD` 且物品定义启用才挂（不分装备槽）。 */
    @Test
    void roundStartSkipsRemovedOrDisabledHeldItem() {
        World world = newWorld("持有判据", 3, 3);
        String card = newNpcCard(world.token(), "持有多件");
        String cc = campaignCharacterIn(world.campaignId(), card);

        String buffHeld = createBuff(world.token(), "持有中", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 1)));
        String buffRemoved = createBuff(world.token(), "已移除", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 1)));
        String buffDisabledItem = createBuff(world.token(), "物品停用", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 1)));

        String heldItem = newItemDirect("CONSUMABLE", 0, 1, 0);
        insertItemBuff(heldItem, buffHeld, 2, SELF, HOLD);
        holdItem(card, heldItem);

        String removedItem = newItemDirect("CONSUMABLE", 0, 1, 0);
        insertItemBuff(removedItem, buffRemoved, 2, SELF, HOLD);
        String removedRow = holdItem(card, removedItem);
        jdbc.update("update public.t_character_item set status = 'REMOVED' where character_item_id = ?", removedRow);

        String disabledItem = newItemDirect("CONSUMABLE", 0, 1, 0);
        insertItemBuff(disabledItem, buffDisabledItem, 2, SELF, HOLD);
        holdItem(card, disabledItem);
        jdbc.update("update public.t_item set status = 'DISABLED' where item_id = ?", disabledItem);

        startCampaign(world);

        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, buffHeld)).isEqualTo(2);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, buffRemoved)).as("已移除行不挂").isNull();
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, buffDisabledItem)).as("物品停用不挂").isNull();
    }

    // ==================== 5：角色回合开始结算全部（含重复结算） ====================

    /** 用户拍板第 1 条 / R4：全部 `CHARACTER` 级行逐行结算一次，重复触发重复结算（可做每回合掉血）。 */
    @Test
    void turnStartSettlesAllCharacterBuffsAndRepeatsEachTrigger() {
        World world = newWorld("重复结算", 3, 3);
        String card = newNpcCard(world.token(), "受术者");
        campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);
        setSpirit(card, 10, 100);

        String healBuff = createBuff(world.token(), "每回合回血", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 2)));
        String spBuff = createBuff(world.token(), "每回合回升", "BUFF", 3,
                List.of(effect("SPIRIT_POINT", null, 1)));
        String skillId = newSkillDirect(PASSIVE, null, 1, 0);
        equipSkill(card, skillId);
        insertSkillBuff(skillId, healBuff, -1, SELF);
        insertSkillBuff(skillId, spBuff, -1, SELF);

        startCampaign(world);
        assertThat(healthOf(card)).as("挂载不结算").isEqualTo(10);

        settleInitiativeOk(world);
        assertThat(healthOf(card)).isEqualTo(12);
        assertThat(spiritOf(card)).isEqualTo(11);

        settleInitiativeOk(world);
        assertThat(healthOf(card)).as("回合开始结算可重复生效").isEqualTo(14);
        assertThat(spiritOf(card)).isEqualTo(12);
    }

    // ==================== 6：地图格实例不参与回合开始结算 ====================

    /** R4 末条：地图格实例只在移动进入时结算（§31 R3），角色回合开始结算不碰它。 */
    @Test
    void turnStartIgnoresMapCellInstances() {
        World world = newWorld("格实例不结算", 3, 3);
        String card = newNpcCard(world.token(), "站位者");
        campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);
        String cellBuff = createBuff(world.token(), "地形伤害", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -5)));
        String cellId = cellIdAt(world.mapId(), 1, 1);
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_buff (campaign_buff_id, campaign_id, target_type,"
                        + " target_id, buff_id, remaining_rounds, created_at, updated_at)"
                        + " values (?, ?, 'MAP_CELL', ?, ?, ?, ?, ?)",
                newId("cb_"), world.campaignId(), cellId, cellBuff, 2, now, now);

        startCampaign(world);
        settleInitiativeOk(world);

        assertThat(healthOf(card)).as("格实例的即时效果不在角色回合开始结算").isEqualTo(10);
        assertThat(countOf(world.campaignId(), MAP_CELL)).isEqualTo(1);
    }

    // ==================== 7：施放自身行 → 挂施放者并立即结算 ====================

    /** 规则 4：`SELF` 行 → 施放者 upsert + **立即结算一次**（技能作用目标是自己）。 */
    @Test
    void skillCastSelfBuffHangsAndSettlesOnCaster() {
        World world = newWorld("施放自身", 3, 3);
        String card = newNpcCard(world.token(), "自施者");
        String cc = campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);
        String buffId = createBuff(world.token(), "自施回血", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 3)));
        String skillId = newSkillDirect(ACTIVE, null, 1, 0);
        equipSkill(card, skillId);
        insertSkillBuff(skillId, buffId, 2, SELF);

        startCampaign(world);
        actionOk(world, Map.of("actionType", SKILL_CAST,
                "actorCampaignCharacterId", cc,
                "targetCampaignCharacterId", cc,
                "skillId", skillId));

        assertThat(healthOf(card)).as("规则 4：施放时立即结算一次").isEqualTo(13);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, buffId)).as("实例 = 行值").isEqualTo(2);
    }

    // ==================== 8：自身行与作用目标无关 ====================

    /** 规则 4：作用于自身的行挂**施放者**，与「技能作用目标是别人还是自己」无关。 */
    @Test
    void skillCastSelfBuffSettlesEvenWhenTargetIsOther() {
        World world = newWorld("自施他人", 3, 3);
        String casterCard = newNpcCard(world.token(), "自施方");
        String targetCard = newNpcCard(world.token(), "被施方");
        String casterCc = campaignCharacterIn(world.campaignId(), casterCard);
        String targetCc = campaignCharacterIn(world.campaignId(), targetCard);
        setHealth(casterCard, 10, 100);
        setHealth(targetCard, 10, 100);
        String buffId = createBuff(world.token(), "施放者自回", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 4)));
        String skillId = newSkillDirect(ACTIVE, null, 1, 0);
        equipSkill(casterCard, skillId);
        insertSkillBuff(skillId, buffId, 2, SELF);

        startCampaign(world);
        actionOk(world, Map.of("actionType", SKILL_CAST,
                "actorCampaignCharacterId", casterCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId));

        assertThat(healthOf(casterCard)).as("自身行挂施放者并立即结算").isEqualTo(14);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, casterCc, buffId)).isEqualTo(2);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, targetCc, buffId))
                .as("目标身上不挂自身行").isNull();
        assertThat(healthOf(targetCard)).as("目标不被结算").isEqualTo(10);
    }

    // ==================== 9：对角色施放 → 只挂主目标 ====================

    /** 规则 5：未显式给释放点 → 只挂**主目标一人**，不扩散、不结算。 */
    @Test
    void skillCastTargetBuffHangsPrimaryTargetWithoutSpreading() {
        World world = newWorld("对角色施放", 4, 4);
        String casterCard = newNpcCard(world.token(), "施法者");
        String targetCard = newNpcCard(world.token(), "主目标");
        String bystanderCard = newNpcCard(world.token(), "旁观者");
        String casterCc = campaignCharacterIn(world.campaignId(), casterCard);
        String targetCc = campaignCharacterIn(world.campaignId(), targetCard);
        String bystanderCc = campaignCharacterIn(world.campaignId(), bystanderCard);
        setHealth(targetCard, 10, 100);
        place(casterCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        place(bystanderCard, world.mapId(), 1, 1);
        String buffId = createBuff(world.token(), "目标掉血", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));
        String skillId = newSkillDirect(ACTIVE, null, 2, 1);
        equipSkill(casterCard, skillId);
        insertSkillBuff(skillId, buffId, 2, CAST_TARGET);

        startCampaign(world);
        actionOk(world, Map.of("actionType", SKILL_CAST,
                "actorCampaignCharacterId", casterCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId));

        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, targetCc, buffId))
                .as("规则 5：主目标一人").isEqualTo(2);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, bystanderCc, buffId))
                .as("未显式释放点不扩散").isNull();
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, casterCc, buffId))
                .as("CAST_TARGET 行不挂施放者").isNull();
        assertThat(healthOf(targetCard)).as("规则 5 不结算").isEqualTo(10);
    }

    // ==================== 10：对地图格施放 → 该格 + 范围内角色与格 ====================

    /** 规则 6：显式释放点 → 该格 + 切比雪夫 ≤ effect_range 的全部格 + 范围内全部在用角色（含施放者），不结算。 */
    @Test
    void skillCastOnCellHangsReleaseCellAndCharactersInRange() {
        World world = newWorld("对格施放", 4, 4);
        String casterCard = newNpcCard(world.token(), "放法者");
        String nearCard = newNpcCard(world.token(), "范围内");
        String farCard = newNpcCard(world.token(), "范围外");
        String casterCc = campaignCharacterIn(world.campaignId(), casterCard);
        String nearCc = campaignCharacterIn(world.campaignId(), nearCard);
        String farCc = campaignCharacterIn(world.campaignId(), farCard);
        setMana(casterCard);
        setHealth(nearCard, 10, 100);
        setHealth(farCard, 10, 100);
        place(casterCard, world.mapId(), 1, 1);
        place(nearCard, world.mapId(), 2, 2);
        place(farCard, world.mapId(), 0, 3);      // 与 (1,1) 距离 2 > 1 → 不在范围

        String buffId = createBuff(world.token(), "格上减益", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));
        String skillId = newSkillDirect(ACTIVE, null, 2, 1);
        equipSkill(casterCard, skillId);
        insertSkillBuff(skillId, buffId, 2, CAST_TARGET);

        startCampaign(world);
        actionOk(world, body(
                "actionType", SKILL_CAST,
                "actorCampaignCharacterId", casterCc,
                "targetCampaignCharacterId", casterCc,
                "skillId", skillId,
                "releaseRowNo", 1,
                "releaseColNo", 1));

        assertThat(countOf(world.campaignId(), MAP_CELL)).as("4×4 地图、中心 (1,1)、range 1 → 9 格").isEqualTo(9);
        assertThat(remainingRoundsOf(world.campaignId(), MAP_CELL,
                cellIdAt(world.mapId(), 1, 1), buffId)).as("释放点那一格").isEqualTo(2);
        assertThat(countOf(world.campaignId(), CHARACTER)).as("范围内在用角色：施放者 + 近距离者").isEqualTo(2);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, casterCc, buffId))
                .as("规则 6：含施放者本人").isEqualTo(2);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, nearCc, buffId)).isEqualTo(2);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, farCc, buffId)).as("范围外角色不挂").isNull();
        assertThat(healthOf(nearCard)).as("规则 6 不结算").isEqualTo(10);
    }

    // ==================== 11：effect_range = 0 ====================

    /** 规则 6：`effect_range = 0` → 只有释放点那一格与该格上的角色。 */
    @Test
    void skillCastOnCellWithZeroRangeHangsOnlyOccupiedCell() {
        World world = newWorld("零距离格", 4, 4);
        String card = newNpcCard(world.token(), "原地放法");
        String cc = campaignCharacterIn(world.campaignId(), card);
        setMana(card);
        place(card, world.mapId(), 1, 1);
        String buffId = createBuff(world.token(), "原地增益", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 1)));
        String skillId = newSkillDirect(ACTIVE, null, 2, 0);
        // 契约 §109：要用地图格作为施放点，必须是范围技能（作用距离 0 的范围技能合法）
        jdbc.update("update public.t_skill set range_type = 'AREA' where skill_id = ?", skillId);
        equipSkill(card, skillId);
        insertSkillBuff(skillId, buffId, 2, CAST_TARGET);

        startCampaign(world);
        actionOk(world, body(
                "actionType", SKILL_CAST,
                "actorCampaignCharacterId", cc,
                "targetCampaignCharacterId", cc,
                "skillId", skillId,
                "releaseRowNo", 1,
                "releaseColNo", 1));

        assertThat(countOf(world.campaignId(), MAP_CELL)).as("range 0 → 只有释放点一格").isEqualTo(1);
        assertThat(countOf(world.campaignId(), CHARACTER)).isEqualTo(1);
        assertThat(healthOf(card)).as("不结算").isEqualTo(10);
    }

    // ==================== 12：使用物品自身 USE 行 ====================

    /** 规则 10：物品 `SELF + USE` 行 → 使用者 upsert + 立即结算一次（治疗量 0 也能用，R7）。 */
    @Test
    void itemUseSelfUseBuffHangsAndSettlesOnUser() {
        World world = newWorld("物品自身", 3, 3);
        String card = newNpcCard(world.token(), "用药者");
        String cc = campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);
        String buffId = createBuff(world.token(), "使用回血", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 2)));
        String itemId = newItemDirect("CONSUMABLE", 0, 1, 0);
        insertItemBuff(itemId, buffId, 2, SELF, USE);
        String itemRow = holdItem(card, itemId);

        startCampaign(world);
        actionOk(world, Map.of("actionType", ITEM_USE,
                "actorCampaignCharacterId", cc,
                "targetCampaignCharacterId", cc,
                "characterItemId", itemRow));

        assertThat(healthOf(card)).as("规则 10：使用时立即结算一次").isEqualTo(12);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, buffId)).isEqualTo(2);
        assertThat(itemStatusOf(itemRow)).as("物品照常消耗").isEqualTo("REMOVED");
    }

    // ==================== 12b：物品自身行与作用目标无关（技能对称用例） ====================

    /** 规则 10：`SELF + USE` 行挂**使用者**并立即结算，与「物品作用目标是别人还是自己」无关。 */
    @Test
    void itemUseSelfUseBuffSettlesUserEvenWhenTargetIsOther() {
        World world = newWorld("物品自身他人", 3, 3);
        String userCard = newNpcCard(world.token(), "用药者甲");
        String targetCard = newNpcCard(world.token(), "被用药者乙");
        String userCc = campaignCharacterIn(world.campaignId(), userCard);
        String targetCc = campaignCharacterIn(world.campaignId(), targetCard);
        setHealth(userCard, 10, 100);
        setHealth(targetCard, 10, 100);
        String buffId = createBuff(world.token(), "使用者自回", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 2)));
        String itemId = newItemDirect("CONSUMABLE", 0, 1, 0);
        insertItemBuff(itemId, buffId, 2, SELF, USE);
        String itemRow = holdItem(userCard, itemId);

        startCampaign(world);
        actionOk(world, Map.of("actionType", ITEM_USE,
                "actorCampaignCharacterId", userCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", itemRow));

        assertThat(healthOf(userCard)).as("自身行挂使用者并立即结算").isEqualTo(12);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, userCc, buffId)).isEqualTo(2);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, targetCc, buffId))
                .as("目标身上不挂自身行").isNull();
        assertThat(healthOf(targetCard)).as("目标不被结算").isEqualTo(10);
    }

    // ==================== 13：HOLD 行使用时不挂 ====================

    /** R5 末条：`SELF + HOLD` 行只在回合开始挂；使用物品时不重复挂、不结算。 */
    @Test
    void itemUseHoldSelfBuffIsNotAppliedOnUse() {
        World world = newWorld("持有不用的行", 3, 3);
        String card = newNpcCard(world.token(), "持有者");
        String cc = campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);
        // 物品本身可用（治疗量 1），但增减益行是 HOLD 时点
        String buffId = createBuff(world.token(), "持有才生效", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 5)));
        String itemId = newItemDirect("CONSUMABLE", 1, 1, 0);
        insertItemBuff(itemId, buffId, 2, SELF, HOLD);

        startCampaign(world);
        // 故意在「战役开始」之后才持有：这样本轮没有「回合开始挂载」，使用那一刻只看 USE 行。
        String itemRow = holdItem(card, itemId);
        actionOk(world, Map.of("actionType", ITEM_USE,
                "actorCampaignCharacterId", cc,
                "targetCampaignCharacterId", cc,
                "characterItemId", itemRow));

        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, buffId))
                .as("HOLD 行不在使用时挂载").isNull();
        assertThat(healthOf(card)).as("只有物品治疗量 +1 生效").isEqualTo(11);
    }

    // ==================== 14：物品对角色 → 只挂主目标 ====================

    /** 规则 11：物品对角色使用 → 只挂主目标一人，不结算。 */
    @Test
    void itemUseTargetBuffHangsPrimaryTarget() {
        World world = newWorld("物品对人", 4, 4);
        String userCard = newNpcCard(world.token(), "用药人");
        String targetCard = newNpcCard(world.token(), "用药目标");
        String userCc = campaignCharacterIn(world.campaignId(), userCard);
        String targetCc = campaignCharacterIn(world.campaignId(), targetCard);
        setHealth(targetCard, 10, 100);
        place(userCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        String buffId = createBuff(world.token(), "物品目标减益", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));
        String itemId = newItemDirect("CONSUMABLE", 1, 2, 1);
        insertItemBuff(itemId, buffId, 2, USE_TARGET, USE);
        String itemRow = holdItem(userCard, itemId);

        startCampaign(world);
        actionOk(world, Map.of("actionType", ITEM_USE,
                "actorCampaignCharacterId", userCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", itemRow));

        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, targetCc, buffId))
                .as("规则 11：主目标一人").isEqualTo(2);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, userCc, buffId))
                .as("USE_TARGET 行不挂使用者").isNull();
        assertThat(healthOf(targetCard)).as("治疗 +1，但增减益不结算").isEqualTo(11);
    }

    // ==================== 15：物品对地图格 ====================

    /** 规则 12：物品对地图格使用 → 该格 + 范围内全部角色（含使用者），不结算。 */
    @Test
    void itemUseOnCellHangsCellsAndCharactersInRange() {
        World world = newWorld("物品对格", 4, 4);
        String userCard = newNpcCard(world.token(), "道具手");
        String nearCard = newNpcCard(world.token(), "近处的人");
        String farCard = newNpcCard(world.token(), "远处的人");
        String userCc = campaignCharacterIn(world.campaignId(), userCard);
        String nearCc = campaignCharacterIn(world.campaignId(), nearCard);
        String farCc = campaignCharacterIn(world.campaignId(), farCard);
        setHealth(userCard, 10, 100);
        setHealth(nearCard, 10, 100);
        setHealth(farCard, 10, 100);
        place(userCard, world.mapId(), 1, 1);
        place(nearCard, world.mapId(), 2, 2);
        place(farCard, world.mapId(), 0, 3);
        String buffId = createBuff(world.token(), "物品格减益", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));
        String itemId = newItemDirect("CONSUMABLE", 0, 2, 1);
        insertItemBuff(itemId, buffId, 2, USE_TARGET, USE);
        String itemRow = holdItem(userCard, itemId);

        startCampaign(world);
        actionOk(world, body(
                "actionType", ITEM_USE,
                "actorCampaignCharacterId", userCc,
                "targetCampaignCharacterId", userCc,
                "characterItemId", itemRow,
                "releaseRowNo", 1,
                "releaseColNo", 1));

        assertThat(countOf(world.campaignId(), MAP_CELL)).as("range 1 → 9 格").isEqualTo(9);
        assertThat(countOf(world.campaignId(), CHARACTER)).as("范围内角色：使用者 + 近处者").isEqualTo(2);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, userCc, buffId)).isEqualTo(2);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, nearCc, buffId)).isEqualTo(2);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, farCc, buffId)).isNull();
        assertThat(healthOf(nearCard)).as("规则 12 不结算").isEqualTo(10);
    }

    // ==================== 16：战斗内分支（技能） ====================

    /** 战斗内分支：`BattleService#skillCast` 的多目标结算之后同样走管理器（自身行挂并立即结算）。 */
    @Test
    void battleBranchSkillCastHangsAndSettlesSelfBuff() {
        World world = newWorld("战斗内技能", 4, 4);
        String card = newNpcCard(world.token(), "战斗施法者");
        String cc = campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);
        place(card, world.mapId(), 0, 0);
        String buffId = createBuff(world.token(), "战斗自回", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 2)));
        String skillId = newSkillDirect(ACTIVE, null, 1, 0);
        equipSkill(card, skillId);
        insertSkillBuff(skillId, buffId, 2, SELF);

        startCampaign(world);
        String battleId = startBattle(world);
        addParticipant(world, battleId, cc);
        Map<String, Object> body = new HashMap<>();
        body.put("actionType", SKILL_CAST);
        body.put("actorCampaignCharacterId", cc);
        body.put("targetCampaignCharacterId", cc);
        body.put("skillId", skillId);
        ResponseEntity<Map> resp = postAction(battleId, body, world.token());
        assertThat(resp.getStatusCode()).as("战斗内施放应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("battleId")).as("战斗内分支").isEqualTo(battleId);

        assertThat(healthOf(card)).as("自身行立即结算").isEqualTo(12);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, buffId)).isEqualTo(2);
    }

    // ==================== 17：战斗内分支（物品对地图格） ====================

    /** 战斗内分支：`BattleService#itemUse` 的治疗之后同样走管理器（对格扩散，含使用者）。 */
    @Test
    void battleBranchItemUseMountsCellAndCharacterRows() {
        World world = newWorld("战斗内物品", 4, 4);
        String card = newNpcCard(world.token(), "战斗用药者");
        String cc = campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);
        place(card, world.mapId(), 1, 1);
        String buffId = createBuff(world.token(), "战斗物品增益", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 2)));
        String itemId = newItemDirect("CONSUMABLE", 0, 2, 0);
        insertItemBuff(itemId, buffId, 2, USE_TARGET, USE);
        String itemRow = holdItem(card, itemId);

        startCampaign(world);
        String battleId = startBattle(world);
        addParticipant(world, battleId, cc);
        Map<String, Object> body = new HashMap<>();
        body.put("actionType", ITEM_USE);
        body.put("actorCampaignCharacterId", cc);
        body.put("targetCampaignCharacterId", cc);
        body.put("characterItemId", itemRow);
        body.put("releaseRowNo", 1);
        body.put("releaseColNo", 1);
        ResponseEntity<Map> resp = postAction(battleId, body, world.token());
        assertThat(resp.getStatusCode()).as("战斗内使用应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);

        assertThat(countOf(world.campaignId(), MAP_CELL)).as("战斗内地图 effect_range 0 → 1 格").isEqualTo(1);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, buffId))
                .as("范围内角色（含使用者）").isEqualTo(2);
        assertThat(healthOf(card)).as("目标行不结算（物品本身治疗量 0）").isEqualTo(10);
    }

    // ==================== 18：战役隔离 ====================

    /** R6 末条 / §28 R7：管理器所有读写都带 `campaign_id`，其它战役的实例行不参与。 */
    @Test
    void buffsAreIsolatedPerCampaign() {
        World worldA = newWorld("隔离甲", 3, 3);
        World worldB = newWorld("隔离乙", 3, 3);
        String cardA = newNpcCard(worldA.token(), "隔离甲卡");
        String cardB = newNpcCard(worldB.token(), "隔离乙卡");
        String ccA = campaignCharacterIn(worldA.campaignId(), cardA);
        campaignCharacterIn(worldB.campaignId(), cardB);
        String buffA = createBuff(worldA.token(), "甲团增减益", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 1)));
        String skillA = newSkillDirect(PASSIVE, null, 1, 0);
        equipSkill(cardA, skillA);
        insertSkillBuff(skillA, buffA, -1, SELF);

        startCampaign(worldA);
        startCampaign(worldB);
        assertThat(remainingRoundsOf(worldA.campaignId(), CHARACTER, ccA, buffA)).isEqualTo(-1);
        assertThat(countOf(worldA.campaignId(), CHARACTER)).isEqualTo(1);
        assertThat(countOf(worldB.campaignId(), CHARACTER)).as("乙战役不受影响").isZero();

        advanceRoundOk(worldA);
        assertThat(countOf(worldB.campaignId(), CHARACTER)).as("推进甲战役回合不改乙战役").isZero();
        assertThat(jdbc.queryForObject("select campaign_id from public.t_campaign_buff where buff_id = ?",
                String.class, buffA)).as("实例行带甲战役 id").isEqualTo(worldA.campaignId());
    }

    // ==================== 19：-1 不递减不删除，有限行递减到 0 删除 ====================

    /** R8：`-1` 永不递减 / 永不删除；有限行每个战役回合 −1、归 0 物理删除。 */
    @Test
    void permanentRoundsAreNeverDecrementedOrDeletedWhileFiniteRowsExpire() {
        World world = newWorld("无限与有限", 3, 3);
        String card = newNpcCard(world.token(), "长短并存");
        String cc = campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);
        String permanentBuff = createBuff(world.token(), "无限属性", "BUFF", 3,
                List.of(effect("ATTR", "AGILITY", 5)));
        String finiteBuff = createBuff(world.token(), "有限属性", "BUFF", 3,
                List.of(effect("ATTR", "STRENGTH", 2)));
        String skillId = newSkillDirect(PASSIVE, null, 1, 0);
        equipSkill(card, skillId);
        insertSkillBuff(skillId, permanentBuff, -1, SELF);

        startCampaign(world);
        // 店家手动施加一条有限回合（2 回合）的同类型增减益，用来验递减 / 到期删除
        applyOk(world.token(), world.campaignId(), cc, finiteBuff, Map.of("durationRounds", 2));
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, finiteBuff)).isEqualTo(2);

        advanceRoundOk(world);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, permanentBuff))
                .as("-1 不递减").isEqualTo(-1);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, finiteBuff)).isEqualTo(1);

        advanceRoundOk(world);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, permanentBuff))
                .as("-1 不删除").isEqualTo(-1);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, finiteBuff))
                .as("归 0 物理删除").isNull();
    }

    // ==================== 20：有限回合不降级 -1 行 ====================

    /** R8：有限回合挂到一条 `-1` 行**不降级**（店家手动施加同一增减益同理）。 */
    @Test
    void finiteHangDoesNotDowngradePermanentRow() {
        World world = newWorld("不降级", 3, 3);
        String card = newNpcCard(world.token(), "无限属性者");
        String cc = campaignCharacterIn(world.campaignId(), card);
        String buffId = createBuff(world.token(), "无限敏捷", "BUFF", 3,
                List.of(effect("ATTR", "AGILITY", 5)));
        String skillId = newSkillDirect(PASSIVE, null, 1, 0);
        equipSkill(card, skillId);
        insertSkillBuff(skillId, buffId, -1, SELF);

        startCampaign(world);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, buffId)).isEqualTo(-1);

        applyOk(world.token(), world.campaignId(), cc, buffId, Map.of("durationRounds", 3));
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, buffId))
                .as("有限回合施加到 -1 行 → 保留无限").isEqualTo(-1);

        advanceRoundOk(world);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, cc, buffId))
                .as("回合递减跳过负值").isEqualTo(-1);
    }

    // ==================== 21：生命归 0 → 清空角色级行 + 不可战斗 ====================

    /** §32 R2 / R4：回合开始结算把生命打到 0 → `UNFIGHTABLE` 并在同一事务清空该角色全部角色级实例行。 */
    @Test
    void zeroHealthSettlementClearsBuffsAndMarksUnfightable() {
        World world = newWorld("归零清空", 3, 3);
        String card = newNpcCard(world.token(), "被清空者");
        String cc = campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);
        String buffId = createBuff(world.token(), "致命减益", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -20)));
        String skillId = newSkillDirect(PASSIVE, null, 1, 0);
        equipSkill(card, skillId);
        insertSkillBuff(skillId, buffId, -1, SELF);

        startCampaign(world);
        assertThat(countOf(world.campaignId(), CHARACTER)).isEqualTo(1);
        settleInitiativeOk(world);

        assertThat(healthOf(card)).isEqualTo(0);
        assertThat(combatStatusOf(cc)).as("生命 ≤ 0 → UNFIGHTABLE").isEqualTo(CombatStatuses.UNFIGHTABLE);
        assertThat(countOf(world.campaignId(), CHARACTER)).as("清空该角色全部角色级实例行").isZero();
    }

    // ==================== 21b：0 血不可战斗者不新挂，复活后下一回合重挂 ====================

    /**
     * 批次 81 实现期口径（Lead 2026-11-07 裁定，P2-2）：`combat_status = UNFIGHTABLE` 的角色
     * **一律不新挂**（回合开始 / 规则 6/12 范围角色 / 规则 5/11 主目标）——否则业务规则 §32 R2
     * 「生命值归 0 时增减益全部删除」会被新链路在下一回合撤销；**复活后从下一个战役回合开始
     * 按正常口径重挂**。
     */
    @Test
    void unfightableCharacterIsNotRemountedButIsRemountedAfterRevive() {
        World world = newWorld("0血不重挂", 4, 4);
        String targetCard = newNpcCard(world.token(), "0血角色");
        String targetCc = campaignCharacterIn(world.campaignId(), targetCard);
        setHealth(targetCard, 0, 100);
        setCombatStatus(targetCc, CombatStatuses.UNFIGHTABLE);
        place(targetCard, world.mapId(), 1, 1);
        String passiveBuff = createBuff(world.token(), "0血不重挂的被动", "BUFF", 3,
                List.of(effect("ATTR", "AGILITY", 5)));
        String passiveSkill = newSkillDirect(PASSIVE, null, 1, 0);
        equipSkill(targetCard, passiveSkill);
        insertSkillBuff(passiveSkill, passiveBuff, -1, SELF);

        String casterCard = newNpcCard(world.token(), "放法者");
        String casterCc = campaignCharacterIn(world.campaignId(), casterCard);
        setHealth(casterCard, 10, 100);
        place(casterCard, world.mapId(), 0, 0);
        String areaBuff = createBuff(world.token(), "范围目标减益", "DEBUFF", 3,
                List.of(effect("ATTR", "STRENGTH", 2)));
        String castSkill = newSkillDirect(ACTIVE, null, 2, 1);
        equipSkill(casterCard, castSkill);
        insertSkillBuff(castSkill, areaBuff, 2, CAST_TARGET);

        startCampaign(world);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, targetCc, passiveBuff))
                .as("战役开始：0 血角色不挂").isNull();
        advanceRoundOk(world);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, targetCc, passiveBuff))
                .as("战役回合开始：0 血角色不重挂").isNull();

        // 规则 6 范围施放：0 血角色在范围内也被过滤；同范围的施放者照常挂上（证明扩散本身没坏）
        actionOk(world, body(
                "actionType", SKILL_CAST,
                "actorCampaignCharacterId", casterCc,
                "targetCampaignCharacterId", casterCc,
                "skillId", castSkill,
                "releaseRowNo", 1,
                "releaseColNo", 1));
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, targetCc, areaBuff))
                .as("范围施放：0 血角色不挂").isNull();
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, casterCc, areaBuff))
                .as("范围内可战斗者照常挂上").isEqualTo(2);

        // 复活（生命 > 0 + 恢复可战斗）→ 下一个战役回合开始按正常口径重挂
        setHealth(targetCard, 10, 100);
        setCombatStatus(targetCc, CombatStatuses.FIGHTABLE);
        advanceRoundOk(world);
        assertThat(remainingRoundsOf(world.campaignId(), CHARACTER, targetCc, passiveBuff))
                .as("复活后下一个战役回合重新挂上（无限 -1）").isEqualTo(-1);
    }

    // ==================== 22：纯增减益技能可施放（40938 放宽） ====================

    /**
     * R7：技能**只有增减益行**、没有旧属性效果行 / `buff_duration_rounds` 时允许施放；
     * 两者都空的技能仍然 `40938`（旧口径逐字不变）。
     */
    @Test
    void pureBuffSkillIsCastableWhileEmptySkillStill40938() {
        World world = newWorld("纯增减益技能", 3, 3);
        String card = newNpcCard(world.token(), "纯增减益施法者");
        String cc = campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);
        String buffId = createBuff(world.token(), "纯增减益回血", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 2)));

        String pureSkill = newSkillDirect(ACTIVE, null, 1, 0);
        equipSkill(card, pureSkill);
        insertSkillBuff(pureSkill, buffId, 2, SELF);

        String emptySkill = newSkillDirect(ACTIVE, null, 1, 0);
        equipSkill(card, emptySkill);

        startCampaign(world);
        ResponseEntity<Map> ok = action(world, Map.of("actionType", SKILL_CAST,
                "actorCampaignCharacterId", cc,
                "targetCampaignCharacterId", cc,
                "skillId", pureSkill));
        assertThat(ok.getStatusCode()).as("纯增减益技能可施放：%s", ok.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(healthOf(card)).as("自身行立即结算").isEqualTo(12);

        assertError(action(world, Map.of("actionType", SKILL_CAST,
                "actorCampaignCharacterId", cc,
                "targetCampaignCharacterId", cc,
                "skillId", emptySkill)), HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);
    }

    // ==================== 23：纯增减益物品可用（40018 放宽） ====================

    /**
     * R7：消耗品治疗量为 0、但有 `timing_type = USE` 的增减益行时允许使用；
     * 没有该行的 0 治疗物品仍 `40018`；非消耗品即使挂了 USE 行也不放行（类型要求不变）。
     */
    @Test
    void pureBuffItemIsUsableWhilePlainZeroHealItemStill40018() {
        World world = newWorld("纯增减益物品", 3, 3);
        String card = newNpcCard(world.token(), "纯增减益用药者");
        String cc = campaignCharacterIn(world.campaignId(), card);
        setHealth(card, 10, 100);
        String buffId = createBuff(world.token(), "纯增减益回血", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 2)));

        String pureItem = newItemDirect("CONSUMABLE", 0, 1, 0);
        insertItemBuff(pureItem, buffId, 2, SELF, USE);
        String pureItemRow = holdItem(card, pureItem);

        String plainItem = newItemDirect("CONSUMABLE", 0, 1, 0);
        String plainItemRow = holdItem(card, plainItem);

        String weaponItem = newItemDirect("WEAPON", 0, 1, 0);
        insertItemBuff(weaponItem, buffId, 2, SELF, USE);
        String weaponItemRow = holdItem(card, weaponItem);

        startCampaign(world);
        ResponseEntity<Map> ok = action(world, Map.of("actionType", ITEM_USE,
                "actorCampaignCharacterId", cc,
                "targetCampaignCharacterId", cc,
                "characterItemId", pureItemRow));
        assertThat(ok.getStatusCode()).as("纯增减益物品可用：%s", ok.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(healthOf(card)).as("SELF + USE 行立即结算").isEqualTo(12);

        assertError(action(world, Map.of("actionType", ITEM_USE,
                "actorCampaignCharacterId", cc,
                "targetCampaignCharacterId", cc,
                "characterItemId", plainItemRow)), HttpStatus.BAD_REQUEST, ErrorCode.ITEM_NOT_USABLE);
        assertError(action(world, Map.of("actionType", ITEM_USE,
                "actorCampaignCharacterId", cc,
                "targetCampaignCharacterId", cc,
                "characterItemId", weaponItemRow)), HttpStatus.BAD_REQUEST, ErrorCode.ITEM_NOT_USABLE);
    }

    // ==================== 24：无限回合的 ATTR 行计入有效属性 ====================

    /**
     * R8：有效属性存活判据从 `remaining_rounds > 0` 改为 `<> 0`——被动技能挂上的 `-1` ATTR 行
     * 必须真的并入战役有效属性（否则「无限」等于不存在）。
     */
    @Test
    void permanentAttrBuffStillCountsInCampaignEffectiveAttrs() {
        World world = newWorld("无限属性并入", 3, 3);
        String attacker = newNpcCard(world.token(), "无限敏捷攻方");
        String defender = newNpcCard(world.token(), "命中守方");
        String attackerCc = campaignCharacterIn(world.campaignId(), attacker);
        String defenderCc = campaignCharacterIn(world.campaignId(), defender);
        jdbc.update("update public.t_character set agility = 3, strength = 2, charm = 1,"
                + " max_health_point = 100, health_point = 100, updated_at = ? where character_id = ?",
                LocalDateTime.now(), attacker);
        jdbc.update("update public.t_character set agility = 1, max_health_point = 100,"
                + " health_point = 100, updated_at = ? where character_id = ?",
                LocalDateTime.now(), defender);
        String attackSkill = newSkillDirect(ACTIVE, null, 1, 0);
        equipSkill(attacker, attackSkill);

        // ① 基准：还没有挂任何增减益
        int hitBase = hitValueOf(world, attackerCc, defenderCc, attackSkill);

        // ② 被动技能挂一条 `-1` 的 ATTR +5 敏捷
        String agiBuff = createBuff(world.token(), "无限敏捷", "BUFF", 3,
                List.of(effect("ATTR", "AGILITY", 5)));
        String passiveSkill = newSkillDirect(PASSIVE, null, 1, 0);
        equipSkill(attacker, passiveSkill);
        insertSkillBuff(passiveSkill, agiBuff, -1, SELF);
        startCampaign(world);

        assertThat(hitValueOf(world, attackerCc, defenderCc, attackSkill))
                .as("remaining_rounds = -1 的行仍计入有效属性").isEqualTo(hitBase + 5);
    }

    // ==================== 25：NPC 副本（SNAPSHOT 分支）多行 SELF 结算累计 ====================

    /**
     * 批次 81 实现期回归（**SNAPSHOT 分支**）：NPC 走真实「启用 → 拉卡进战役」（D95 拉卡即镜像），
     * 战役内数值在副本表；同一个动作里结算**多条 SELF 即时效果**必须**累计**，不能被后一条的旧值覆盖。
     *
     * 与 ACTUAL 分支的同类回归（{@link #roundStartHangsPassiveAndHeldItemWithoutSettling} /
     * {@link #turnStartSettlesAllCharacterBuffsAndRepeatsEachTrigger}——那两条暴露并钉住了
     * 「JPA 一级缓存把上一条结算写回旧值」的缺陷）配成一对：SNAPSHOT 分支写副本走 JPA `save`，
     * 下一条结算的查询会自动 flush 读到新值，所以两条 +2 / +3 应累计成 +5。
     *
     * 技能 / 物品行**不镜像**（D95 §29 R1）：装配技能仍插 `T_CHARACTER` 侧的表，这符合口径。
     */
    @Test
    void npcSnapshotSettlesMultipleSelfRowsCumulativelyInOneAction() {
        World world = newWorld("副本多行", 3, 3);
        String card = newNpcCard(world.token(), "副本多行受术");
        setHealth(card, 10, 100);
        setSpirit(card, 10, 100);
        // （批次 96，契约 §89.2）副本上限不再沿用实际卡的 max 列，而是按公式重算：
        // 体质 10 / 精神 10、等级 / 职业等级空按 0 → 生命上限 10×10 = 100、精神上限 10×10 = 100。
        jdbc.update("update public.t_character set constitution = 10, spirit = 10 where character_id = ?",
                card);
        enableNpc(world.token(), card);
        String cc = addCardToCampaign(world, card);
        assertThat(snapshotInt(cc, "health")).as("副本初值来自实际卡").isEqualTo(10);
        assertThat(snapshotInt(cc, "max_health"))
                .as("上限按 §89 公式重算（体质 10 → 100，不是照抄实际卡的 max 列）").isEqualTo(100);
        assertThat(snapshotInt(cc, "max_spirit"))
                .as("精神上限按 §89 公式重算（精神 10 → 100）").isEqualTo(100);

        String buffPlusTwo = createBuff(world.token(), "副本回血甲", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 2)));
        String buffPlusThree = createBuff(world.token(), "副本回血乙", "BUFF", 3,
                List.of(effect("HEALTH_POINT", null, 3)));
        String skillId = newSkillDirect(ACTIVE, null, 1, 0);
        equipSkill(card, skillId);
        insertSkillBuff(skillId, buffPlusTwo, 2, SELF);
        insertSkillBuff(skillId, buffPlusThree, 2, SELF);

        startCampaign(world);
        actionOk(world, Map.of("actionType", SKILL_CAST,
                "actorCampaignCharacterId", cc,
                "targetCampaignCharacterId", cc,
                "skillId", skillId));

        assertThat(snapshotInt(cc, "health"))
                .as("两条 SELF 即时效果累计 +5（不是最后一条覆盖）").isEqualTo(15);
        assertThat(columnOf(card, "health_point")).as("NPC 副本数值不写实际卡").isEqualTo(10);
    }

    /**
     * （批次 96，契约 §89.3 / 业务规则 §41 R3；批次 105 起公式改为按十取整）**NPC 副本（SNAPSHOT 分支）的心灵点上限**：
     * 上限 = **floor(副本行等级 / 10)**（不是实际卡的等级，也不是「无上限」），增加时封顶；
     * 副本侧结算不写实际卡。
     */
    @Test
    void npcSnapshotMindPointIncreaseIsCappedByMirrorLevel() {
        World world = newWorld("副本心灵上限", 3, 3);
        String card = newNpcCard(world.token(), "副本心灵受术");
        jdbc.update("update public.t_character set level = 12, mind_point = 1,"
                + " constitution = 3, spirit = 2 where character_id = ?", card);
        enableNpc(world.token(), card);
        String cc = addCardToCampaign(world, card);
        assertThat(snapshotInt(cc, "mind")).as("副本心灵点初值来自实际卡").isEqualTo(1);

        String buff = createBuff(world.token(), "副本心灵增", "BUFF", 1,
                List.of(effect("MIND_POINT", null, 5)));
        applyOk(world.token(), world.campaignId(), cc, buff, Map.of());

        assertThat(snapshotInt(cc, "mind"))
                .as("副本等级 12 → 心灵点上限 1；min(1, 1 + 5) = 1").isEqualTo(1);
        assertThat(columnOf(card, "mind_point")).as("副本结算不写实际卡").isEqualTo(1);
    }

    // ==================== 夹具：世界 ====================

    /** 一个「店家 + 已发布剧本 + 章节 + N×M 地图 + 战役」。 */
    private record World(String token, String scenarioId, String chapterId, String mapId,
                         String campaignId) {
    }

    private World newWorld(String label, int rows, int cols) {
        String token = createShopInGroup("it_cbm_" + label + "_" + suffix);
        String scenarioId = shelveNewScenario(token, "增减益运行剧本" + label);
        String chapterId = chapterIdOf(token, scenarioId);
        String mapId = createMap(token, chapterId, "增减益运行地图" + label, rows, cols);
        String campaignId = createCampaign(token, scenarioId, "团" + label);
        return new World(token, scenarioId, chapterId, mapId, campaignId);
    }

    private String createShopInGroup(String loginName) {
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName,
                Roles.SHOP, null);
        assertThat(user.getUserId()).as("造店家账号应当成功").isNotBlank();
        return login(loginName, DEFAULT_PASSWORD);
    }

    /** 建剧本 → 发布章节 → 发布剧本 → 建书架并上架（开团的前置，与既有夹具同一套）。 */
    private String shelveNewScenario(String token, String name) {
        String scenarioId = data(post("/api/scenarios",
                Map.of("scenarioName", name + "_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                Map.of("bookshelfName", "书架_" + suffix), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", Map.of("scenarioId", scenarioId), token);
        return scenarioId;
    }

    private String chapterIdOf(String token, String scenarioId) {
        List<Map<String, Object>> chapters = dataList(
                get("/api/scenarios/" + scenarioId + "/chapters", token));
        assertThat(chapters).as("剧本应当有第一章").isNotEmpty();
        return chapters.get(0).get("chapterId").toString();
    }

    private String createMap(String token, String chapterId, String name, int rows, int cols) {
        ResponseEntity<Map> resp = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", name + "_" + suffix,
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token);
        assertThat(resp.getStatusCode()).as("建图应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapId").toString();
    }

    private String createCampaign(String token, String scenarioId, String name) {
        ResponseEntity<Map> resp = post("/api/campaigns",
                Map.of("campaignName", name + "_" + suffix, "scenarioId", scenarioId), token);
        assertThat(resp.getStatusCode()).as("建战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignId").toString();
    }

    /** 排一场并「开始本场」→ 战役 `PREPARING → ONGOING`（契约 §78.4 第 1 条的入口）。 */
    private void startCampaign(World world) {
        ResponseEntity<Map> created = post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token());
        assertThat(created.getStatusCode()).as("排场次应当成功：%s", created.getBody()).isEqualTo(HttpStatus.OK);
        String sessionId = data(created).get("sessionId").toString();
        ResponseEntity<Map> started = post("/api/sessions/" + sessionId + "/start", null, world.token());
        assertThat(started.getStatusCode()).as("开始本场应当成功：%s", started.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject(
                "select status from public.t_campaign where campaign_id = ?", String.class, world.campaignId()))
                .as("战役应当已进行中").isEqualTo(CampaignStatuses.ONGOING);
    }

    // ==================== 夹具：角色卡 / 战役角色卡 / 位置 ====================

    private String newNpcCard(String token, String name) {
        ResponseEntity<Map> resp = post("/api/npc-characters", Map.of(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("造 NPC 卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        String characterId = data(resp).get("characterId").toString();
        jdbc.update("update public.t_character set max_health_point = 10, health_point = 10,"
                        + " max_spirit_point = 10, spirit_point = 10, max_stamina_point = 10,"
                        + " stamina_point = 10, mind_point = 0, profession_point = 0, updated_at = ?"
                        + " where character_id = ?", LocalDateTime.now(), characterId);
        return characterId;
    }

    private String campaignCharacterIn(String campaignId, String characterId) {
        String id = newId("cc_");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, 'ACTIVE', ?, ?, ?)",
                id, campaignId, characterId, CombatStatuses.FIGHTABLE, now, now);
        return id;
    }

    /** 启用 NPC 卡（`POST /api/npc-characters/{id}/enable`；拉卡进战役要求卡自身启用）。 */
    private void enableNpc(String token, String characterId) {
        ResponseEntity<Map> resp = post("/api/npc-characters/" + characterId + "/enable", null, token);
        assertThat(resp.getStatusCode()).as("启用 NPC 卡应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    /**
     * 走真实接口把 NPC 卡拉进战役（触发 D95「拉卡即镜像」：从这一刻起数值读写落在
     * `T_CAMPAIGN_CHARACTER_SNAPSHOT`）；返回 `campaignCharacterId`。
     */
    private String addCardToCampaign(World world, String characterId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/characters",
                Map.of("characterId", characterId), world.token());
        assertThat(resp.getStatusCode()).as("拉卡进战役应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignCharacterId").toString();
    }

    /** NPC 副本行的一列（战役内数值的读 / 写都该是这张表）。 */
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

    private void place(String characterId, String mapId, int rowNo, int colNo) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                newId("p_"), characterId, mapId, rowNo, colNo, now, now);
    }

    /** 直接改战役角色卡的战斗状态（造「0 血不可战斗」/「复活」现场；状态流转由战役角色卡接口覆盖）。 */
    private void setCombatStatus(String campaignCharacterId, String combatStatus) {
        jdbc.update("update public.t_campaign_character set combat_status = ?, updated_at = ?"
                + " where campaign_character_id = ?", combatStatus, LocalDateTime.now(), campaignCharacterId);
    }

    /** `GET /api/campaigns/{id}/buffs?targetType=CHARACTER` 的列表（list 端点原样出参判据用）。 */
    private List<Map<String, Object>> characterBuffs(World world) {
        return dataList(get("/api/campaigns/" + world.campaignId()
                + "/buffs?targetType=CHARACTER", world.token()));
    }

    // ==================== 夹具：增减益定义 ====================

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

    /** 停用增减益定义（`POST /api/buffs/{id}/disable`；创建者 = 当前店家）。 */
    private void disableBuff(String token, String buffId) {
        ResponseEntity<Map> resp = post("/api/buffs/" + buffId + "/disable", null, token);
        assertThat(resp.getStatusCode()).as("停用增减益应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    // ==================== 夹具：技能定义 / 增减益行 ====================

    private String newSkillDirect(String skillType, Integer buffDurationRounds,
                                  Integer useRange, Integer effectRange) {
        String skillId = newId("sk_");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status,"
                        + " buff_duration_rounds, use_range, effect_range, created_at, updated_at)"
                        + " values (?, ?, ?, 'ENABLED', ?, ?, ?, ?, ?)",
                skillId, "管理器技能_" + suffix, skillType, buffDurationRounds,
                useRange, effectRange, now, now);
        return skillId;
    }

    private void equipSkill(String characterId, String skillId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, 'EQUIPPED', ?, ?)",
                newId("cs_"), characterId, skillId, now, now);
    }

    private void insertSkillBuff(String skillId, String buffId, Integer durationRounds, String targetType) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill_buff (skill_buff_id, skill_id, buff_id, duration_rounds,"
                        + " target_type, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                newId("sb_"), skillId, buffId, durationRounds, targetType, now, now);
    }

    // ==================== 夹具：物品定义 / 持有行 / 增减益行 ====================

    private String newItemDirect(String itemType, Integer healAmount, Integer useRange,
                                 Integer effectRange) {
        String itemId = newId("it_");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, heal_amount,"
                        + " stackable, use_range, effect_range, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, 0, ?, ?, 'ENABLED', ?, ?)",
                itemId, "管理器物品_" + suffix, itemType, healAmount, useRange, effectRange, now, now);
        return itemId;
    }

    private String holdItem(String characterId, String itemId) {
        String characterItemId = newId("ci_");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_item (character_item_id, character_id, item_id,"
                        + " equip_slot, quantity, status, created_at, updated_at)"
                        + " values (?, ?, ?, null, 1, 'HELD', ?, ?)",
                characterItemId, characterId, itemId, now, now);
        return characterItemId;
    }

    private void insertItemBuff(String itemId, String buffId, Integer durationRounds,
                                String targetType, String timingType) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item_buff (item_buff_id, item_id, buff_id, duration_rounds,"
                        + " target_type, timing_type, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("ib_"), itemId, buffId, durationRounds, targetType, timingType, now, now);
    }

    // ==================== 夹具：动作 / 回合 / 先手 ====================

    private ResponseEntity<Map> action(World world, Map<String, Object> body) {
        return post("/api/campaigns/" + world.campaignId() + "/actions", body, world.token());
    }

    private Map<String, Object> actionOk(World world, Map<String, Object> body) {
        ResponseEntity<Map> resp = action(world, body);
        assertThat(resp.getStatusCode()).as("动作应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private String startBattle(World world) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/battles",
                Map.of("mapId", world.mapId()), world.token());
        assertThat(resp.getStatusCode()).as("建战斗应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("battleId").toString();
    }

    private void addParticipant(World world, String battleId, String campaignCharacterId) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/participants",
                Map.of("campaignCharacterId", campaignCharacterId), world.token());
        assertThat(resp.getStatusCode()).as("加参战者应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 推进一个战役回合（`POST /api/battles/{id}/rounds/next`，进 `advanceCampaignRound`）。 */
    private void advanceRoundOk(World world) {
        String battleId = jdbc.query(
                "select battle_id from public.t_battle where campaign_id = ? and status = 'ONGOING'"
                        + " order by created_at desc",
                rs -> rs.next() ? rs.getString("battle_id") : null, world.campaignId());
        if (battleId == null) {
            battleId = startBattle(world);
        }
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/rounds/next", null, world.token());
        assertThat(resp.getStatusCode()).as("推进回合应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 先手结算（战役层 `POST /api/campaigns/{id}/initiative`）：写 `turn_order` 后结算当前行动者。 */
    private void settleInitiativeOk(World world) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/initiative",
                null, world.token());
        assertThat(resp.getStatusCode()).as("先手结算应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 无战斗 `SKILL_DAMAGE` 的命中值（有效属性的确定读数，不依赖骰值）。 */
    private int hitValueOf(World world, String actorCc, String targetCc, String skillId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/actions",
                Map.of("actionType", "SKILL_DAMAGE",
                        "actorCampaignCharacterId", actorCc,
                        "targetCampaignCharacterId", targetCc,
                        "skillId", skillId), world.token());
        assertThat(resp.getStatusCode()).as("技能伤害应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return ((Number) data(resp).get("hitValue")).intValue();
    }

    /** 店家手动施加（`POST /campaigns/{id}/buffs`）——验「施加到 -1 行不降级」。 */
    private Map<String, Object> applyOk(String token, String campaignId, String campaignCharacterId,
                                        String buffId, Map<String, Object> extra) {
        Map<String, Object> request = new HashMap<>();
        request.put("campaignCharacterId", campaignCharacterId);
        request.put("buffId", buffId);
        request.putAll(extra);
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/buffs", request, token);
        assertThat(resp.getStatusCode()).as("施加增减益应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    // ==================== 查库 / 取数辅助 ====================

    private String cellIdAt(String mapId, int rowNo, int colNo) {
        return jdbc.queryForObject("select map_cell_id from public.t_map_cell"
                + " where map_id = ? and row_no = ? and col_no = ?", String.class, mapId, rowNo, colNo);
    }

    private Integer remainingRoundsOf(String campaignId, String targetType, String targetId, String buffId) {
        List<Integer> rounds = jdbc.queryForList("select remaining_rounds from public.t_campaign_buff"
                        + " where campaign_id = ? and target_type = ? and target_id = ? and buff_id = ?",
                Integer.class, campaignId, targetType, targetId, buffId);
        return rounds.isEmpty() ? null : rounds.get(0);
    }

    private int countOf(String campaignId, String targetType) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_buff"
                + " where campaign_id = ? and target_type = ?", Integer.class, campaignId, targetType);
    }

    private int healthOf(String characterId) {
        return jdbc.queryForObject("select coalesce(health_point, 0) from public.t_character"
                + " where character_id = ?", Integer.class, characterId);
    }

    private int spiritOf(String characterId) {
        return jdbc.queryForObject("select coalesce(spirit_point, 0) from public.t_character"
                + " where character_id = ?", Integer.class, characterId);
    }

    private String combatStatusOf(String campaignCharacterId) {
        return jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    private String itemStatusOf(String characterItemId) {
        return jdbc.queryForObject("select status from public.t_character_item"
                + " where character_item_id = ?", String.class, characterItemId);
    }

    private void setHealth(String characterId, int health, int maxHealth) {
        jdbc.update("update public.t_character set health_point = ?, max_health_point = ?,"
                + " updated_at = ? where character_id = ?", health, maxHealth, LocalDateTime.now(), characterId);
    }

    private void setSpirit(String characterId, int spirit, int maxSpirit) {
        jdbc.update("update public.t_character set spirit_point = ?, max_spirit_point = ?,"
                + " updated_at = ? where character_id = ?", spirit, maxSpirit, LocalDateTime.now(), characterId);
    }

    /** 施放 / 使用技能不扣点也要有点数池，避免「点数不足」干扰判据。 */
    private void setMana(String characterId) {
        jdbc.update("update public.t_character set profession_point = 50, mind_point = 50,"
                + " updated_at = ? where character_id = ?", LocalDateTime.now(), characterId);
    }

    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put(keyValues[i].toString(), keyValues[i + 1]);
        }
        return map;
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }
}

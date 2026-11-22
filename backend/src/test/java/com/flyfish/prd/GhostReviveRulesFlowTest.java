package com.flyfish.prd;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 战役生命值归 0（鬼魂态）规则的端到端判据（接口契约 §75.4；业务规则 §32 R1–R4）。
 *
 * 用户口径（逐字）：「战役中角色生命值归 0 时，角色立绘变成鬼魂立绘在战役桌面上展示。
 * 轮到生命值归 0 的角色行动时，它只可以结束回合，不可以进行其他操作。角色在生命值归零的时点
 * 将增减益全部删除。生命值为 0 的角色只可被拥有复活效果的技能和物品增加生命值，
 * 生命值不为 0 后鬼魂立绘变回角色立绘。」
 *
 * # 七组判据（契约 §75.4 第 1–5 条 / 业务规则 §32 R1–R4）
 *
 * | # | 判据 | 守的那一条 |
 * |---|---|---|
 * | ① | 伤害把生命打到 0 → 该角色**角色级**增减益全删（其它战役 / 格子行 / 定义行不动） | §32 R2 / §75.4 第 1 条 |
 * | ② | 0 血角色只可 `END_TURN`；`WEAPON_DAMAGE` / `MOVE` → `40916`（**战斗内**与**战役层**各一条） | §32 R3 / §75.4 第 2 条 |
 * | ③ | 0 血角色**仍被选为当前行动者**（不再被跳过），它结束回合后回合才推进 | §75.4 第 3 条 |
 * | ④ | 普通物品治疗 0 血目标 → 生命不变、`healAmount = 0`、仍 `UNFIGHTABLE` | §32 R4 / §75.4 第 4 条 |
 * | ⑤ | `revive_effect = 1` 的物品治疗 0 血目标 → 生命 > 0 且恢复 `FIGHTABLE` | §32 R4 |
 * | ⑥ | `/board` 的 `characters[]` 在生命 ≤ 0 时 `ghost = true` 且立绘是鬼魂图；复活后回原立绘 | §75.3 |
 * | ⑦ | 匿名 `GET /api/assets/defaults/portrait-ghost.png` → `200` + `image/png` | §75.1 |
 *
 * # 两处口径变更（旧夹具按旧口径写的都会红，这里是新口径的正本判据）
 *
 * 1. **0 血角色不再被回合顺序跳过**（契约 §75.4 第 3 条）：旧口径「不可战斗者跳过、不堵后位」废止；
 * 2. **治疗 0 血目标要 `revive_effect = 1`**（契约 §75.4 第 4 条）：普通物品照常消耗但**不加血**。
 *
 * # 夹具为什么直插库
 *
 * 被测行为是「伤害 / 行动 / 治疗 / 读侧派生」这四条链上的判定，所以：角色卡走**真实接口**建
 * （NPC 建卡校验由 `CharacterFlowTest` 覆盖）、战役角色卡行 / 生命值 / 战斗状态 / 增减益实例行
 * 直插库（它们是**前置状态**，各自写入口另有归属：加卡 `CampaignCharacterFlowTest`、
 * 施加增减益 `CampaignBuffFlowTest`、物品复活属性的写入口 `ReviveEffectFlagFlowTest`）。
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）。
 */
class GhostReviveRulesFlowTest extends AbstractApiTest {

    // ==================== ① 归 0 时点清空角色级增减益 ====================

    /**
     * 契约 §75.4 第 1 条 / 业务规则 §32 R2：伤害把生命打到 ≤ 0，**同一事务**删掉该战役该角色的
     * 全部**角色级**实例行（`T_CAMPAIGN_BUFF` + `target_type = CHARACTER`）。
     *
     * 三组「不该被删」的对照一起断言，因为最典型的坏实现是「按 buff_id 删」或「按 character_id 删」：
     *
     * - **另一个战役**里同一张卡的角色级行不动（增减益按战役隔离，§28 R7）；
     * - **同一战役的格子级行**不动（它不是你身上的增减益）；
     * - **增减益定义行**不动（定义是公共内容）。
     *
     * 生命归 0 的写入口这里走**战斗内技能伤害**（三条伤害路径的写库段是同一段口径，
     * 另外两条由既有 `BattleWeaponDamageFlowTest` / 战役层伤害用例覆盖伤害公式本身）。
     */
    @Test
    void damageToZeroClearsOnlyThatCharactersCampaignBuffs() {
        World world = newWorld("归零清增减益");
        String killerCard = newNpcCard(world.token(), "出手者");
        String killerCc = campaignCharacterIn(world.campaignId(), killerCard);
        String victimCard = newNpcCard(world.token(), "倒下者");
        String victimCc = campaignCharacterIn(world.campaignId(), victimCard);
        // 出手者：敏捷 30 + 力量 100 ⇒ 命中值 ≥ 20（1d20 必中）、伤害 100；被打者生命 5
        setCharacter(killerCard, 1, 100, 0, 0, 30, 0, 10, 10, 0);
        setVitals(victimCard, 10, 5, 10, 0, 0);
        String skillId = newSkill("清增减益技能");
        equip(killerCard, skillId);

        String battleId = startBattle(world.token(), world.campaignId(), world.mapId());
        addParticipant(world.token(), battleId, killerCc);
        addParticipant(world.token(), battleId, victimCc);

        // 被清空的目标：一条角色级实例行（走真实施加接口，附带即时结算一次）
        String mindBuff = createBuff(world.token(), "心灵增益", "BUFF", 3,
                List.of(effect("MIND_POINT", null, 1)));
        applyOk(world.token(), world.campaignId(), victimCc, mindBuff, null);
        assertThat(characterBuffRowCount(world.campaignId(), victimCc)).as("先有 1 条角色级行").isEqualTo(1);

        // 不该被删的三类对照：同战役格子级行 / 另一战役的角色级行
        insertCampaignBuff(world.campaignId(), "MAP_CELL", "cell_" + suffix, mindBuff, 3);
        String campaignB = createCampaign(world.token(), world.scenarioId(), "另一个团");
        String victimCcB = campaignCharacterIn(campaignB, victimCard);
        insertCampaignBuff(campaignB, "CHARACTER", victimCcB, mindBuff, 3);

        ResponseEntity<Map> resp = postAction(battleId, body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", killerCc,
                "targetCampaignCharacterId", victimCc,
                "skillId", skillId), world.token());
        Map<String, Object> action = ok(resp, "必中的技能伤害");
        // （批次 121）生命值不可为负：5 − 100 的结算值夹到 0（原 -95 已废止）
        assertThat(((Number) action.get("healthAfter")).intValue()).as("5 − 100 → 下限 0").isEqualTo(0);
        assertThat(jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, victimCard)).as("库里生命也不出现负数").isZero();
        assertThat(combatStatusOf(victimCc)).as("生命 ≤ 0 → 本战役不可战斗").isEqualTo(CombatStatuses.UNFIGHTABLE);

        assertThat(characterBuffRowCount(world.campaignId(), victimCc))
                .as("生命归 0 时点：该角色在本战役的角色级增减益全部删除（§32 R2）").isZero();
        assertThat(campaignBuffRowCount(world.campaignId(), "MAP_CELL"))
                .as("格子级实例行不是「角色身上的增减益」→ 不动").isEqualTo(1);
        assertThat(characterBuffRowCount(campaignB, victimCcB))
                .as("另一个战役里同一张卡的行不动（§28 R7 按战役隔离）").isEqualTo(1);
        assertThat(buffDefinitionCount(mindBuff)).as("增减益定义行是公共内容 → 不删").isEqualTo(1);
    }

    // ==================== ② 鬼魂闸：只可结束回合 ====================

    /**
     * 契约 §75.4 第 2 条 / 业务规则 §32 R3（**战斗内分支**）：0 血行动者
     * `WEAPON_DAMAGE` / `MOVE` → `409 / 40916`，`END_TURN` → `200`。
     *
     * 两个反例都拿「本来会走到别的分支」的请求去撞闸门：伤害给了合法的参战者目标、
     * 移动给了合法的目标坐标。若鬼魂闸不存在，前者会被当成一次正常行动写进流水、
     * 后者会落到移动校验（报坐标 / 站位类的错）——两者都拿 `40916` 才证明拦在**鬼魂态**这一关。
     * `END_TURN` 那一半是配套的：它必须**不受** `UNFIGHTABLE` 影响
     * （否则 0 血角色的回合永远结束不掉）。
     */
    @Test
    void ghostActorInBattleOnlyMayEndTurn() {
        GhostDuel duel = newGhostDuel("战斗内鬼魂闸");
        World world = duel.world();

        // 先让 0 血角色成为当前行动者：这样被拒的**唯一**理由只能落在鬼魂态上
        // （否则「不是你的回合」`40948` 会先把它挡掉，判据就测不到本规则了）。
        endTurnOk(world, duel.battleId(), duel.aliveCc());
        assertThat(boardActorOf(world)).isEqualTo(duel.ghostCc());

        assertCode(postAction(duel.battleId(), body(
                        "actionType", "WEAPON_DAMAGE",
                        "actorCampaignCharacterId", duel.ghostCc(),
                        "targetCampaignCharacterId", duel.aliveCc()), world.token()),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertCode(postAction(duel.battleId(), body(
                        "actionType", "MOVE",
                        "actorCampaignCharacterId", duel.ghostCc(),
                        "toRowNo", 0, "toColNo", 1), world.token()),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertThat(actionCount(world.campaignId())).as("被鬼魂闸拒绝的行动一条都不落库（只有前一条 END_TURN）")
                .isEqualTo(1);

        assertThat(endTurnOk(world, duel.battleId(), duel.ghostCc()).getStatusCode())
                .as("0 血角色也必须能结束自己的回合（END_TURN 不受鬼魂态影响）").isEqualTo(HttpStatus.OK);
        assertThat(campaignRoundNo(world.campaignId())).as("全员结束 → 回合 +1").isEqualTo(2);
    }

    /**
     * 同上，但走**战役层分支**（该战役没有进行中的战斗）：`WEAPON_DAMAGE` / `MOVE` → `40916`，
     * `END_TURN` → `200`（契约 §75.4 第 2 条明写「两个分支都要成立」）。
     *
     * 没有战斗时不会有先手结算，`turn_order` 全空 ⇒ 行动权不强制顺序（`40948` 不出现），
     * 所以这里唯一能挡住鬼魂态行动的就是鬼魂闸本身——判据比战斗内那一支更干净。
     */
    @Test
    void ghostActorWithoutBattleOnlyMayEndTurn() {
        World world = newWorld("战役层鬼魂闸");
        String ghostCard = newNpcCard(world.token(), "战役层鬼魂");
        String ghostCc = campaignCharacterIn(world.campaignId(), ghostCard);
        String otherCard = newNpcCard(world.token(), "战役层活人");
        String otherCc = campaignCharacterIn(world.campaignId(), otherCard);
        setVitals(ghostCard, 10, 0, 10, 0, 0);
        setCombatStatus(ghostCc, CombatStatuses.UNFIGHTABLE);

        assertCode(post(campaignActions(world.campaignId()), body(
                        "actionType", "WEAPON_DAMAGE",
                        "actorCampaignCharacterId", ghostCc,
                        "targetCampaignCharacterId", otherCc), world.token()),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertCode(post(campaignActions(world.campaignId()), body(
                        "actionType", "MOVE",
                        "actorCampaignCharacterId", ghostCc,
                        "toRowNo", 0, "toColNo", 1), world.token()),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertThat(actionCount(world.campaignId())).isZero();

        Map<String, Object> endTurn = ok(post(campaignActions(world.campaignId()), body(
                "actionType", "END_TURN",
                "actorCampaignCharacterId", ghostCc), world.token()), "战役层 END_TURN");
        assertThat(endTurn.get("battleId")).as("无进行中战斗 → battle_id 为 null").isNull();
        assertThat(actionCount(world.campaignId())).as("END_TURN 落一条行动流水").isEqualTo(1);
    }

    // ==================== ③ 0 血角色仍在回合顺序里 ====================

    /**
     * 契约 §75.4 第 3 条（口径变更）：`currentActorCampaignCharacterId` **不再跳过** `UNFIGHTABLE`。
     *
     * 判据落在可观察行为上：先手顺序 [活人, 鬼魂]，活人 `END_TURN` 之后 `/board` 的
     * `currentActorCampaignCharacterId` **必须是鬼魂**（旧实现会跳过它、直接返回 `null`）；
     * 鬼魂不结束回合则回合号不动；它 `END_TURN` 之后回合才 +1 并回到活人。
     *
     * 这条同时说明「跳过也会红」的坏实现：跳过时鬼魂那一侧的 `END_TURN` 会被 `40948` 拒，
     * 回合永远推不动——这正是用户口径要的「它必须自己结束回合」。
     */
    @Test
    void ghostStaysInTurnOrderAndMustEndOwnTurnToAdvanceRound() {
        GhostDuel duel = newGhostDuel("回合顺序");
        World world = duel.world();

        assertThat(boardActorOf(world)).as("先手第 1 位是活人").isEqualTo(duel.aliveCc());
        assertThat(campaignRoundNo(world.campaignId())).isEqualTo(1);

        endTurnOk(world, duel.battleId(), duel.aliveCc());
        assertThat(boardActorOf(world))
                .as("活人结束回合后，当前行动者是 0 血角色（旧口径会跳过它 → null）")
                .isEqualTo(duel.ghostCc());
        assertThat(campaignRoundNo(world.campaignId())).as("鬼魂没结束回合 → 回合不推进").isEqualTo(1);

        endTurnOk(world, duel.battleId(), duel.ghostCc());
        assertThat(campaignRoundNo(world.campaignId())).as("鬼魂结束回合 → 两人都结束 → 回合 +1").isEqualTo(2);
        assertThat(boardActorOf(world)).as("新回合回到第 1 位").isEqualTo(duel.aliveCc());
    }

    // ==================== ④ 普通物品不能给 0 血目标加血 ====================

    /**
     * 契约 §75.4 第 4 条 / 业务规则 §32 R4：目标处于鬼魂态时，**普通**物品（`revive_effect = 0`）
     * 不允许给它增加生命值。
     *
     * 三条一起判，缺一条都会漏掉一种坏实现：
     * - **生命值不变**（不是「从 0 起算加上去」）；
     * - 回执 `healAmount = 0`（与实际写入的生命增量一致）；
     * - 物品**照常消耗**、战斗状态仍 `UNFIGHTABLE`（「不许加血」不等于「这次使用失败」）。
     */
    @Test
    void normalItemDoesNotHealGhostTarget() {
        World world = newWorld("普通物品不复活");
        String casterCard = newNpcCard(world.token(), "用药者");
        String casterCc = campaignCharacterIn(world.campaignId(), casterCard);
        String ghostCard = newNpcCard(world.token(), "鬼魂受药者");
        String ghostCc = campaignCharacterIn(world.campaignId(), ghostCard);
        setVitals(casterCard, 10, 10, 10, 0, 0);
        setVitals(ghostCard, 10, 0, 10, 0, 0);
        setCombatStatus(ghostCc, CombatStatuses.UNFIGHTABLE);

        String itemId = createConsumable(adminToken(), "普通药水", 10);
        String itemRowId = addHeldItem(casterCard, itemId, 2);

        Map<String, Object> view = ok(campaignUse(world.token(), world.campaignId(), casterCc,
                itemRowId, ghostCc), "普通物品治疗 0 血目标");

        assertThat(view.get("healAmount")).as("回执 healAmount = 0（没有加血）").isEqualTo(0);
        assertThat(view.get("healthBefore")).isEqualTo(0);
        assertThat(view.get("healthAfter")).as("生命值不变").isEqualTo(0);
        assertThat(view.get("combatStatus")).as("仍不可战斗").isEqualTo(CombatStatuses.UNFIGHTABLE);
        assertThat(view.get("quantityLeft")).as("物品照常消耗 1 件").isEqualTo(1);
        assertThat(healthOf(ghostCard)).as("库里的生命值也没被改").isZero();
        assertThat(combatStatusOf(ghostCc)).isEqualTo(CombatStatuses.UNFIGHTABLE);
    }

    // ==================== ⑤ 复活效果物品可以给 0 血目标加血 ====================

    /**
     * 契约 §75.4 第 4 条：`revive_effect = 1` 的物品治疗 0 血目标 → 生命 > 0、恢复 `FIGHTABLE`。
     *
     * 与上一条成对：只验「普通物品不能加血」会让「任何物品都不能加血」的坏实现绿，
     * 所以这一条必须证明复活物品**真的**加了血，且回执 `healAmount` 与实际写入的生命增量一致。
     *
     * 物品定义先用真实接口建（图标 / 类型 / 治疗量照常校验），`revive_effect` 列直插：
     * 它的**写入口**（接口字段）由 `ReviveEffectFlagFlowTest` 覆盖，本类只消费它的读侧效果。
     */
    @Test
    void reviveItemHealsGhostTargetAndRestoresFightable() {
        World world = newWorld("复活物品");
        String casterCard = newNpcCard(world.token(), "复活施放者");
        String casterCc = campaignCharacterIn(world.campaignId(), casterCard);
        String ghostCard = newNpcCard(world.token(), "待复活者");
        String ghostCc = campaignCharacterIn(world.campaignId(), ghostCard);
        setVitals(casterCard, 10, 10, 10, 0, 0);
        setVitals(ghostCard, 10, 0, 10, 0, 0);
        setCombatStatus(ghostCc, CombatStatuses.UNFIGHTABLE);

        String itemId = createConsumable(adminToken(), "复活药水", 10);
        jdbc.update("update public.t_item set revive_effect = 1 where item_id = ?", itemId);
        String itemRowId = addHeldItem(casterCard, itemId, 1);

        Map<String, Object> view = ok(campaignUse(world.token(), world.campaignId(), casterCc,
                itemRowId, ghostCc), "复活物品治疗 0 血目标");

        assertThat(view.get("healAmount")).as("回执 healAmount = 物品治疗量（真的加了血）").isEqualTo(10);
        assertThat(view.get("healthBefore")).isEqualTo(0);
        assertThat(view.get("healthAfter")).as("max(0, 0) + 10 = 10").isEqualTo(10);
        assertThat(((Number) view.get("healthAfter")).intValue()
                - ((Number) view.get("healthBefore")).intValue())
                .as("healAmount 与实际写入的生命增量一致").isEqualTo(10);
        assertThat(view.get("combatStatus")).as("生命 > 0 → 本战役恢复可战斗").isEqualTo(CombatStatuses.FIGHTABLE);
        assertThat(healthOf(ghostCard)).isEqualTo(10);
        assertThat(combatStatusOf(ghostCc)).isEqualTo(CombatStatuses.FIGHTABLE);
    }

    // ==================== ⑥ 桌面立绘：鬼魂态与复原 ====================

    /**
     * 契约 §75.3 / 业务规则 §32 R1：`/board` 的 `characters[]` 以**生效生命值 ≤ 0** 派生
     * `ghost`，鬼魂态时 `portraitUrl` 恒为鬼魂图、`portraitIsDefault = false`；
     * 生命值 > 0 后三项**同时**变回来（读侧派生，不写库）。
     *
     * 夹具卡的种族是 `夹具种族`（不在「人类 / 精灵 / 矮人」映射里）、性别 `M`，
     * 所以**原立绘**是兜底图 `portrait-generic.png`——「回原立绘」有确定的判据，
     * 不必去猜一张种族立绘。
     */
    @Test
    void boardShowsGhostPortraitUntilRevived() {
        World world = newWorld("鬼魂立绘");
        String casterCard = newNpcCard(world.token(), "立绘施放者");
        String casterCc = campaignCharacterIn(world.campaignId(), casterCard);
        String ghostCard = newNpcCard(world.token(), "立绘鬼魂");
        String ghostCc = campaignCharacterIn(world.campaignId(), ghostCard);
        setVitals(casterCard, 10, 10, 10, 0, 0);
        setVitals(ghostCard, 10, 0, 10, 0, 0);
        setCombatStatus(ghostCc, CombatStatuses.UNFIGHTABLE);

        Map<String, Object> before = characterViewIn(world.campaignId(), world.token(), ghostCc);
        assertThat(before.get("healthPoint")).isEqualTo(0);
        assertThat(before.get("ghost")).as("生效生命值 ≤ 0 → ghost = true").isEqualTo(true);
        assertThat(String.valueOf(before.get("portraitUrl")))
                .as("鬼魂态立绘恒为那张通用鬼魂图").isEqualTo("/api/assets/defaults/portrait-ghost.png");
        assertThat(before.get("portraitIsDefault"))
                .as("正在展示的不是「默认立绘」→ portraitIsDefault = false").isEqualTo(false);

        String itemId = createConsumable(adminToken(), "立绘复活药水", 10);
        jdbc.update("update public.t_item set revive_effect = 1 where item_id = ?", itemId);
        String itemRowId = addHeldItem(casterCard, itemId, 1);
        ok(campaignUse(world.token(), world.campaignId(), casterCc, itemRowId, ghostCc), "复活");

        Map<String, Object> after = characterViewIn(world.campaignId(), world.token(), ghostCc);
        assertThat(after.get("healthPoint")).isEqualTo(10);
        assertThat(after.get("ghost")).as("生命 > 0 → ghost = false").isEqualTo(false);
        assertThat(String.valueOf(after.get("portraitUrl")))
                .as("回到原立绘（夹具种族 → 兜底立绘）")
                .isEqualTo("/api/assets/defaults/portrait-generic.png");
        assertThat(after.get("portraitIsDefault")).as("又用回默认立绘").isEqualTo(true);
    }

    // ==================== ⑦ 鬼魂立绘素材可匿名读 ====================

    /**
     * 契约 §75.1：鬼魂立绘必须在 `DefaultAssets.DEFAULT_FILE_NAMES` 白名单里、且真的打进包里。
     *
     * 失败形态特别隐蔽：`/board` 的 URL、库里的数据、接口响应全对，页面只是一张碎图
     * （读端点回 `404`）。所以这里匿名读真二进制、断言 `200` + `image/png` + 有实际内容。
     */
    @Test
    void ghostPortraitFileIsReadableAnonymously() {
        ResponseEntity<byte[]> resp = getBinary("/api/assets/defaults/portrait-ghost.png", null);
        assertThat(resp.getStatusCode())
                .as("鬼魂立绘必须匿名可读（<img> 带不上 Authorization 头；404 = 白名单漏加或资源没打包）")
                .isEqualTo(HttpStatus.OK);
        assertThat(resp.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
        assertThat(resp.getBody()).as("body 是真图，不是占位空 body").isNotNull();
        assertThat(resp.getBody().length).as("返回了真正的 PNG 二进制").isGreaterThan(1000);
    }

    // ==================== 夹具：世界 / 角色 / 战斗 ====================

    /** 一套「店家 + 已发布且已上架的剧本 + 战役 + 3×3 地图」。 */
    private record World(String token, String campaignId, String scenarioId, String chapterId, String mapId) {
    }

    /**
     * 一场「活人 vs 0 血角色」的最小战斗（判据 ②/③ 共用）。
     *
     * 先手顺序固定为 `[活人, 鬼魂]`：活人敏捷 9、鬼魂敏捷 1（先手第 2 步比五项属性，敏捷大者在前）。
     * 0 血角色在**先手结算之后**才被打成 0 血不是必要的——`campaignInitiativeRows` 只看「在用」，
     * 不看战斗状态，所以两条用例都先造好鬼魂态再结算先手，判据仍然成立。
     */
    private record GhostDuel(World world, String battleId, String aliveCc, String ghostCc) {
    }

    private GhostDuel newGhostDuel(String label) {
        World world = newWorld(label);
        String aliveCard = newNpcCard(world.token(), "活人");
        String aliveCc = campaignCharacterIn(world.campaignId(), aliveCard);
        String ghostCard = newNpcCard(world.token(), "鬼魂");
        String ghostCc = campaignCharacterIn(world.campaignId(), ghostCard);
        setCharacter(aliveCard, 1, 0, 0, 0, 9, 0, 10, 10, 0);
        setCharacter(ghostCard, 1, 0, 0, 0, 1, 0, 10, 10, 0);

        String battleId = startBattle(world.token(), world.campaignId(), world.mapId());
        addParticipant(world.token(), battleId, aliveCc);
        addParticipant(world.token(), battleId, ghostCc);

        setVitals(ghostCard, 10, 0, 10, 0, 0);
        setCombatStatus(ghostCc, CombatStatuses.UNFIGHTABLE);

        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/initiative", null, world.token());
        assertThat(resp.getStatusCode()).as("结算先手应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(dataList(resp).stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("先手顺序：活人（敏捷 9）在前").containsExactly(aliveCc, ghostCc);
        return new GhostDuel(world, battleId, aliveCc, ghostCc);
    }

    private World newWorld(String label) {
        String token = createShopAndLogin("it_ghost_" + label + "_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "鬼魂剧本_" + label + "_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves", body(
                "bookshelfName", "鬼魂书架_" + label + "_" + suffix), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "鬼魂地图_" + label + "_" + suffix,
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token)).get("mapId").toString();
        String campaignId = createCampaign(token, scenarioId, "鬼魂团_" + label);
        return new World(token, campaignId, scenarioId, chapterId, mapId);
    }

    private String createCampaign(String token, String scenarioId, String name) {
        ResponseEntity<Map> resp = post("/api/campaigns",
                body("campaignName", name + "_" + suffix, "scenarioId", scenarioId), token);
        assertThat(resp.getStatusCode()).as("建战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignId").toString();
    }

    private String newNpcCard(String token, String name) {
        ResponseEntity<Map> resp = post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("造 NPC 卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    /** 把一张卡放进战役（直插库：加卡的校验与状态由 `CampaignCharacterFlowTest` 覆盖）。 */
    private String campaignCharacterIn(String campaignId, String characterId) {
        String id = newId("cc_");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, 'ACTIVE', ?, ?, ?)",
                id, campaignId, characterId, CombatStatuses.FIGHTABLE, now, now);
        return id;
    }

    /** 五项属性 + 三个数值（等级 / 力量 / 体质 / 精神 / 敏捷 / 魅力 / 生命 / 体力 / 职业点）。 */
    private void setCharacter(String characterId, int level, int strength, int constitution, int spirit,
                              int agility, int charm, int health, int stamina, int profession) {
        jdbc.update("update public.t_character set level = ?, strength = ?, constitution = ?, spirit = ?,"
                        + " agility = ?, charm = ?, health_point = ?, stamina_point = ?, profession_point = ?,"
                        + " updated_at = ? where character_id = ?",
                level, strength, constitution, spirit, agility, charm, health, stamina, profession,
                LocalDateTime.now(), characterId);
    }

    /** 生命值与上限 + 体力 / 职业点 / 心灵点（「当前值」与「上限」分开给，判据才落得下去）。 */
    private void setVitals(String characterId, int maxHealth, int health, int stamina, int profession,
                           int mind) {
        jdbc.update("update public.t_character set max_health_point = ?, health_point = ?,"
                        + " stamina_point = ?, profession_point = ?, mind_point = ?, updated_at = ?"
                        + " where character_id = ?",
                maxHealth, health, stamina, profession, mind, LocalDateTime.now(), characterId);
    }

    private void setCombatStatus(String campaignCharacterId, String combatStatus) {
        jdbc.update("update public.t_campaign_character set combat_status = ?, updated_at = ?"
                        + " where campaign_character_id = ?",
                combatStatus, LocalDateTime.now(), campaignCharacterId);
    }

    private String newSkill(String name) {
        String skillId = newId("sk");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status,"
                        + " created_at, updated_at) values (?, ?, 'ACTIVE', 'ENABLED', ?, ?)",
                skillId, name + "_" + suffix, now, now);
        return skillId;
    }

    private void equip(String characterId, String skillId) {
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, 'EQUIPPED', ?, ?)",
                newId("cs"), characterId, skillId, LocalDateTime.now(), LocalDateTime.now());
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

    // ==================== 夹具：增减益 / 物品 ====================

    private String createBuff(String token, String name, String category, int durationRounds,
                              List<Map<String, Object>> effects) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("buffName", name + "_" + suffix);
        request.put("buffDesc", "自动化测试");
        request.put("buffCategory", category);
        request.put("durationRounds", durationRounds);
        request.put("effects", effects);
        ResponseEntity<Map> resp = post("/api/buffs", request, token);
        assertThat(resp.getStatusCode()).as("建增减益应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buffId").toString();
    }

    private Map<String, Object> effect(String target, String attrCode, int value) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("effectTarget", target);
        if (attrCode != null) {
            row.put("attrCode", attrCode);
        }
        row.put("effectValue", value);
        return row;
    }

    private void applyOk(String token, String campaignId, String campaignCharacterId, String buffId,
                         Map<String, Object> extra) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("campaignCharacterId", campaignCharacterId);
        request.put("buffId", buffId);
        if (extra != null) {
            request.putAll(extra);
        }
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/buffs", request, token);
        assertThat(resp.getStatusCode()).as("施加增减益应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /**
     * 直插一行战役增减益实例（`MAP_CELL` / 另一战役的 `CHARACTER` 行）。
     *
     * 为什么直插：这两类是**不该被删的对照组**，用真实接口建它们要么需要额外挂模板 + 物化，
     * 要么要在另一个战役里重复施加——都会把判据的夹具拖长，而它们的状态与「归 0 清空」无关。
     */
    private void insertCampaignBuff(String campaignId, String targetType, String targetId, String buffId,
                                    int remainingRounds) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_buff"
                        + " (campaign_buff_id, campaign_id, target_type, target_id, buff_id,"
                        + " remaining_rounds, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("cb_"), campaignId, targetType, targetId, buffId, remainingRounds, now, now);
    }

    /** 消耗品定义（治疗量 `healAmount`）；`revive_effect` 由用例按需直插。 */
    private String createConsumable(String admin, String name, int healAmount) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("itemName", name + "_" + suffix);
        request.put("itemType", "CONSUMABLE");
        request.put("volume", 0);
        request.put("stackable", 1);
        request.put("healAmount", healAmount);
        ResponseEntity<Map> resp = post("/api/items", request, admin);
        assertThat(resp.getStatusCode()).as("建消耗品应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("itemId").toString();
    }

    private String addHeldItem(String characterId, String itemId, int quantity) {
        String id = newId("ci_");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, quantity, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, 'HELD', ?, ?)",
                id, characterId, itemId, quantity, now, now);
        return id;
    }

    // ==================== 端点调用 ====================

    private String campaignActions(String campaignId) {
        return "/api/campaigns/" + campaignId + "/actions";
    }

    private ResponseEntity<Map> endTurnOk(World world, String battleId, String actorCc) {
        ResponseEntity<Map> resp = postAction(battleId, body(
                "actionType", "END_TURN", "actorCampaignCharacterId", actorCc), world.token());
        assertThat(resp.getStatusCode()).as("END_TURN 应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return resp;
    }

    /** 战役内给本战役角色卡使用物品（§41.3；返回 `ItemUseView`，带 `healAmount` 回执）。 */
    private ResponseEntity<Map> campaignUse(String token, String campaignId, String casterCcId,
                                            String characterItemId, String targetCcId) {
        return post("/api/campaigns/" + campaignId + "/characters/" + casterCcId
                + "/items/" + characterItemId + "/use",
                body("targetCampaignCharacterId", targetCcId), token);
    }

    private Map<String, Object> boardOf(World world) {
        return data(get("/api/campaigns/" + world.campaignId() + "/board", world.token()));
    }

    /** 桌面上那张卡的视图（按 `campaignCharacterId` 找，不靠顺序）。 */
    private Map<String, Object> characterViewIn(String campaignId, String token, String campaignCharacterId) {
        return listOfMap(data(get("/api/campaigns/" + campaignId + "/board", token)), "characters").stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("桌面上没有这张战役角色卡：" + campaignCharacterId));
    }

    /** 桌面的 `currentActorCampaignCharacterId`（回合引擎读口，契约 §57.3 / §75.4 第 3 条）。 */
    private String boardActorOf(World world) {
        Object value = boardOf(world).get("currentActorCampaignCharacterId");
        return value == null ? null : value.toString();
    }

    // ==================== 查库 / 断言辅助 ====================

    /** 某战役某角色身上的**角色级**增减益行数（`target_type = CHARACTER`）。 */
    private int characterBuffRowCount(String campaignId, String campaignCharacterId) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_buff"
                        + " where campaign_id = ? and target_type = 'CHARACTER' and target_id = ?",
                Integer.class, campaignId, campaignCharacterId);
    }

    /** 某战役某一类目标的实例行数。 */
    private int campaignBuffRowCount(String campaignId, String targetType) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_buff"
                + " where campaign_id = ? and target_type = ?", Integer.class, campaignId, targetType);
    }

    private int buffDefinitionCount(String buffId) {
        return jdbc.queryForObject("select count(*) from public.t_buff where buff_id = ?",
                Integer.class, buffId);
    }

    private int campaignRoundNo(String campaignId) {
        Integer roundNo = jdbc.queryForObject(
                "select round_no from public.t_campaign where campaign_id = ?", Integer.class, campaignId);
        return roundNo == null ? 1 : roundNo;
    }

    private int actionCount(String campaignId) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_action where campaign_id = ?",
                Integer.class, campaignId);
    }

    private int healthOf(String characterId) {
        return jdbc.queryForObject("select coalesce(health_point, 0) from public.t_character"
                + " where character_id = ?", Integer.class, characterId);
    }

    private String combatStatusOf(String campaignCharacterId) {
        return jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    private String adminToken() {
        return createUserAndLogin("it_ghost_admin_" + suffix, Roles.ADMIN);
    }

    /**
     * 匿名读一个**二进制**端点（照 `DefaultIconFlowTest#getBinary` 的同一口径）。
     *
     * 不能复用基座的 `get`：它固定 `Accept: application/json`，拿图片会先撞 `406`，
     * 测到的根本不是图片这条路。
     */
    private ResponseEntity<byte[]> getBinary(String url, String token) {
        RestClient.RequestHeadersSpec<?> spec = client.get().uri(url).accept(MediaType.ALL);
        if (token != null && !token.isBlank()) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return spec.retrieve()
                .onStatus(status -> true, (request, response) -> {
                    // 与基座同口径：4xx/5xx 也要原样拿回来做断言
                })
                .toEntity(byte[].class);
    }

    private Map<String, Object> ok(ResponseEntity<Map> resp, String what) {
        assertThat(resp.getStatusCode()).as("%s 应当成功：%s", what, resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }

    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOfMap(Map<String, Object> view, String key) {
        Object value = view.get(key);
        assertThat(value).as("视图里应当有 %s 数组", key).isInstanceOf(List.class);
        return new ArrayList<>((List<Map<String, Object>>) value);
    }
}

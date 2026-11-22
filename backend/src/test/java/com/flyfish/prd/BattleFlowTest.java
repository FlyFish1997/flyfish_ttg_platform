package com.flyfish.prd;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.common.ErrorCode;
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
 * 战斗模块端到端测试（契约 {@code docs/接口契约.md} §16；规则正本 {@code docs/业务规则契约.md} §3.5，
 * 用户 2026-10-12 逐字口径）。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | create / list | §16.2 的 {@code BattleView} 字段 + §16.3「种子两种都落库、且要进响应」 |
 * | initiative ×3 | §3.2 先手两步（此前「必然先手」四路已落地：天赋 / 技能 / 物品 / 增益；双方都有则继续逐项比较）+ §16.1「可重复调用」 |
 * | hitValue ×2 | §16.2 第 1 步的公式 + §16.4 格子加成 `HIT` / `DODGE` 真的被读 |
 * | damage ×2 | §16.2 第 3 步的公式（本批恒 0 的项按 0 计）+ 未命中不扣血 |
 * | health to zero | §3.3「生命归零 → 本场战役不可战斗」+ 校验第 39 条 `40916` |
 * | dice replay | §16.3「同种子同序列 / 不同种子不是恒等序列」+ `hit_roll` 真的落库 |
 * | 跨界引用 | 校验第 38 条（`40413` / `40400`，且**不落库**） |
 * | 生命值归零按战役记 | 决策 34（换一场战役仍可战斗） |
 * | 移动 ×2 | §16.2 / §16.4：起止格 + `staminaCost` + 越界 / 不可通行 / 同格 / 体力不足 |
 * | 回合边界 | §3.5「每回合回满」+ 体力 / 职业点上限公式 |
 * | 权限 | §16.1 三类判定（`40300` / `40302` / `40412`）+ 在团成员可读 |
 *
 * # （D42，契约 §38）新增用例保护哪一条
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 视图新字段 | §38.3：`result`（进行中 null）+ 参战者 `joinRound` / `participantStatus` / `leftRound` |
 * | 中途加入 ×2 | §38.3：无行动且第 1 回合 → `join_round = 0`；否则当前回合，本回合行动 → `40936` |
 * | 中途退出 ×2 | §38.3：`LEFT` + `left_round`、行动记录保留、重复退出 / 行动 / 被攻击 / 挂增益 → `40935` |
 * | 增益 ×6 | §38.3 / §38.4：施加校验（40000 / 40413 / 40423 / 40415 / 40917 / 40935）、当回合生效、回合递减、行保留 |
 * | 有效属性 ×3 | §38.6：已装备物品 `CHAR_ATTR` 修正 + 生效增益替换先手 / 命中 / 伤害里的五项属性 |
 * | 胜负自动判定 ×5 | §38.6：按 `CHARACTER_KIND` 分方、只算在战者、双方 ≥ 1、全 UNFIGHTABLE → 对方胜、LEFT 不计、只由 SKILL_DAMAGE 触发 |
 * | 结束战斗 ×6 | §38.3 / §38.7：可选 `result`（缺省 → `ABORTED` 不结算）、非法值 40000、只结算一次 |
 * | 经验结算 ×3 | §38.7：10 × 系数（15/10/5）+ 等级差修正夹 ±5、对手平均等级向下取整、每人一行 `BATTLE_EXP_GRANT` |
 * | 恢复可战斗 ×3 | §38.3：`FIGHTABLE` + 血量 ≤ 0 置 1、幂等、`BATTLE_COMBAT_RESTORE` 日志、权限 / 40414 |
 * | 经验补发 ×2 | §38.3 / §38.7 + **§45.6**：`amount` 必须是正整数（负数 → `40000`）、经验只加不夹取、`CHAR_EXP_ADJUST` 日志（含升级前后等级）、权限 / 40414 |
 * | 权限矩阵 | §38.3：读增益按战斗可见性；5 个写端点玩家 `40300`、别的店家 `40302`、匿名 `401` |
 *
 * # （D54，契约 §40）新增用例保护哪一条
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 天赋 / 被动技能进先手 / 命中 / 伤害 | §40.4 第 2–4 条：三类常驻来源都进有效属性；主动技能装配不并入（第 7 条） |
 * | 被动技能进先手 | §40.4 第 3、6 条：先手比较同样读「基础 + 被动技能」 |
 * | 状态变化立即生效 | §40.4 第 8 条：天赋行失效 / 技能拆下 / 定义停用后下一次计算立即不计入（无缓存） |
 * | 四路 + 增益叠加 | §40.4 第 5、6 条：基础 + 天赋 + 被动技能 + 物品 + 本场增益逐项求和 |
 * | 增益临时且不写角色卡 | §40.4 第 6 条 / §40.3 末条：`remaining_rounds > 0` 才参与，到期不再加成；端点不含本场增益 |
 * | 被动技能不得施放 | §40.4 第 7 条：战斗内 `SKILL_CAST` 与战斗外 cast 端点都 → `40938`；主动技能仍可施放 |
 *
 * # 夹具的一条纪律
 *
 * 「战役角色卡」（`T_CAMPAIGN_CHARACTER`）与「角色位置」本批**没有对应的写接口**
 * （玩家侧把卡放进战役、以及位置接口的变更分别属于别的任务），所以夹具**直接落库造数据**：
 * 造的是**前置状态**，不是被测行为。所有断言仍然打在被测接口 / 库里的真实结果上。
 *
 * 属性值同理：建卡接口**刻意不接收数值列**（§5.2 / §14.2），所以公式类用例用 `UPDATE` 造数值——
 * 期望值由**本用例自己按契约算**（不抄实现的输出），因此实现一旦偏离公式就会红。
 */
class BattleFlowTest extends AbstractApiTest {

    // ==================== 契约字段 / 种子落库 ====================

    /** §16.2 的 `BattleView` 字段齐全；`randomSeed` 注入与自动生成**两种都落库**（§16.3）。 */
    @Test
    void battleCreateAndListExposeContractFieldsAndPersistSeed() {
        World world = newWorld();

        Map<String, Object> injected = data(post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", world.mapId(), "randomSeed", 20261013), world.token()));
        assertThat(injected.get("battleId")).isNotNull();
        assertThat(injected.get("campaignId")).isEqualTo(world.campaignId());
        assertThat(injected.get("mapId")).isEqualTo(world.mapId());
        assertThat(injected.get("status")).isEqualTo("ONGOING");
        assertThat(injected.get("roundNo")).isEqualTo(1);
        assertThat(injected.get("randomSeed")).as("注入的种子要原样进响应").isEqualTo(20261013);
        assertThat(injected.get("startedAt")).isNotNull();
        assertThat(injected.get("endedAt")).isNull();
        assertThat(injected.get("createdAt")).isNotNull();
        assertThat(injected.get("updatedAt")).isNotNull();
        // 「可复现」不能只靠实现者自己说：种子必须真的落库
        assertThat(jdbc.queryForObject("select random_seed from public.t_battle where battle_id = ?",
                Integer.class, injected.get("battleId"))).isEqualTo(20261013);

        Map<String, Object> generated = data(post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", world.mapId()), world.token()));
        assertThat(generated.get("randomSeed")).as("不传种子由服务端生成").isNotNull();
        assertThat(jdbc.queryForObject("select random_seed from public.t_battle where battle_id = ?",
                Integer.class, generated.get("battleId"))).as("生成的种子同样要落库")
                .isEqualTo(generated.get("randomSeed"));

        List<String> ids = dataList(get("/api/campaigns/" + world.campaignId() + "/battles", world.token()))
                .stream().map(row -> row.get("battleId").toString()).toList();
        assertThat(ids).contains(injected.get("battleId").toString(), generated.get("battleId").toString());
    }

    // ==================== 先手 ====================

    /** §3.2 第 2 步：`agility` 先比——敏捷低的即使力量更高也排在后面。 */
    @Test
    void initiativeComparesAgilityBeforeStrength() {
        World world = newWorld();
        Duel duel = newDuel(world, 1);
        String agile = duel.actorCharacter();      // 敏捷高、力量低
        String strong = duel.targetCharacter();    // 敏捷低、力量高
        setCharacter(agile, 1, 0, 0, 0, 5, 0, 10, 10, 0);
        setCharacter(strong, 1, 9, 0, 0, 1, 0, 10, 10, 0);

        List<Map<String, Object>> order = dataList(
                post("/api/battles/" + duel.battleId() + "/initiative", null, world.token()));

        assertThat(order.stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("先比敏捷，力量再高也不能插队").containsExactly(duel.actorCc(), duel.targetCc());
        assertThat(order.stream().map(row -> row.get("initiativeOrder")).toList()).containsExactly(1, 2);
    }

    /** §3.2 第 2 步的**逐项**比较：体质 → 魅力 → 精神依次决定名次。 */
    @Test
    void initiativeFallsThroughConstitutionCharmAndSpirit() {
        World world = newWorld();
        World w = world;
        String c1 = campaignCharacter(w.campaignId(), newNpcCard(w.token(), "丁"), "ACTIVE");
        String c2 = campaignCharacter(w.campaignId(), newNpcCard(w.token(), "丙"), "ACTIVE");
        String c3 = campaignCharacter(w.campaignId(), newNpcCard(w.token(), "乙"), "ACTIVE");
        String c4 = campaignCharacter(w.campaignId(), newNpcCard(w.token(), "甲"), "ACTIVE");
        String battleId = startBattle(w.token(), w.campaignId(), w.mapId(), 7);
        for (String cc : List.of(c1, c2, c3, c4)) {
            addParticipant(w.token(), battleId, cc);
        }

        // 四项都在 agi / str 上打平：D 靠体质胜出；B 与 C 靠魅力胜出且 C 的精神更高；A 全平最低
        setCharacter(characterOf(c1), 1, 0, 1, 0, 0, 0, 10, 10, 0);   // D：体质 1
        setCharacter(characterOf(c2), 1, 0, 0, 2, 0, 1, 10, 10, 0);   // C：魅力 1、精神 2
        setCharacter(characterOf(c3), 1, 0, 0, 0, 0, 1, 10, 10, 0);   // B：魅力 1、精神 0
        setCharacter(characterOf(c4), 1, 0, 0, 0, 0, 0, 10, 10, 0);   // A：全平最低

        List<Map<String, Object>> order = dataList(post("/api/battles/" + battleId + "/initiative", null, w.token()));

        assertThat(order.stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("体质 → 魅力 → 精神 逐项比较").containsExactly(c1, c2, c3, c4);
    }

    /** 先手是**纯确定性**的：同一批参战者与属性必得同一顺序；且**可以重复调用**（重算覆盖，不报错）。 */
    @Test
    void initiativeIsDeterministicAndCanBeRecalculated() {
        World world = newWorld();
        Duel duel = newDuel(world, 2);
        // 五项全平：顺序只能靠确定性的兜底（加入时间 / 参战者 id），不能靠数据库返回顺序
        setCharacter(duel.actorCharacter(), 1, 1, 1, 1, 1, 1, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 1, 1, 1, 1, 1, 10, 10, 0);

        List<Map<String, Object>> first = dataList(
                post("/api/battles/" + duel.battleId() + "/initiative", null, world.token()));
        List<Map<String, Object>> second = dataList(
                post("/api/battles/" + duel.battleId() + "/initiative", null, world.token()));

        assertThat(second.stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("重算得到同一顺序（可重放）")
                .isEqualTo(first.stream().map(row -> row.get("campaignCharacterId").toString()).toList());
        assertThat(second.stream().map(row -> row.get("initiativeOrder")).toList()).containsExactly(1, 2);
        assertThat(jdbc.queryForList("select initiative_order from public.t_battle_participant"
                + " where battle_id = ? order by initiative_order", Integer.class, duel.battleId()))
                .containsExactly(1, 2);
    }

    // ==================== 命中值 ====================

    /** §16.2 第 1 步：命中值 = 10 + 敏捷 + 力量 + 魅力 − 目标敏捷 **+ 出手方格 HIT − 目标格 DODGE**。 */
    @Test
    void hitValueAddsCellHitAndSubtractsTargetCellDodge() {
        World world = newWorld();
        Duel duel = newDuel(world, 3);
        setCharacter(duel.actorCharacter(), 1, 2, 0, 0, 3, 1, 10, 10, 0);     // 敏捷 3 / 力量 2 / 魅力 1
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 1, 0, 10, 10, 0);   // 目标敏捷 1
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        place(duel.targetCharacter(), world.mapId(), 0, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 0, 0), "HIT", 2);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 0, 1), "DODGE", 1);

        Map<String, Object> action = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));

        // 由本用例按契约算出期望值：10 + 3 + 2 + 1 − 1 + 2 − 1 = 16
        assertThat(action.get("hitValue")).isEqualTo(16);
        int roll = ((Number) action.get("hitRoll")).intValue();
        assertThat(roll).as("1d20").isBetween(1, 20);
        assertThat(action.get("isHit")).as("hitRoll ≤ hitValue 即命中")
                .isEqualTo(roll <= 16 ? 1 : 0);
        // §16.3：骰值必须真的写进库（重放要能对账）
        assertThat(jdbc.queryForObject("select hit_roll from public.t_campaign_action where action_id = ?",
                Integer.class, action.get("actionId"))).isEqualTo(roll);
    }

    /**
     * §16.2 第 1 步的**符号方向**：目标敏捷修正与目标格 DODGE 都是**减项**，
     * 修正项为负可以直接把命中值压到 0 以下——那时 1d20（≥1）**永远打不中**。
     */
    @Test
    void negativeHitValueNeverHitsAndProvesSignDirection() {
        World world = newWorld();
        Duel duel = newDuel(world, 4);
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 0, 0, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 8, 0, 10, 10, 0);   // 目标敏捷 8
        // （契约 §59）：`SKILL_DAMAGE` 也受技能释放距离限制（默认 1），所以目标必须邻格
        // ——本条用例测的是命中公式的符号方向，与距离无关，保持邻格即可。
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        place(duel.targetCharacter(), world.mapId(), 0, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 0, 1), "DODGE", 3);

        Map<String, Object> action = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));

        // 10 + 0 + 0 + 0 − 8 + 0 − 3 = −1
        assertThat(action.get("hitValue")).isEqualTo(-1);
        assertThat(action.get("isHit")).isEqualTo(0);
    }

    // ==================== 伤害 ====================

    /**
     * §16.2 第 3 步：`damageValue = 技能基础伤害(0) + 天赋修正(0) + 武器修正(0) + 力量修正 + 精神修正
     * − 目标体质修正 − 目标魅力修正 − 目标减伤(0) + 出手方格 DAMAGE − 目标格 DAMAGE_REDUCTION`。
     *
     * 本例把命中值推到 20 以上（骰面最大值），让「命中」必然发生，于是伤害公式可以被精确钉住
     * ——**若有人把「天赋 / 武器 / 技能基础 / 目标减伤」写成非 0，这个期望值立刻对不上**。
     */
    @Test
    void skillDamageUsesOnlyStrengthSpiritMinusTargetDefencesAndCellDamage() {
        World world = newWorld();
        Duel duel = newDuel(world, 5);
        setCharacter(duel.actorCharacter(), 1, 4, 0, 6, 6, 11, 10, 10, 0);   // 力量 4 / 精神 6
        setCharacter(duel.targetCharacter(), 1, 0, 2, 0, 0, 1, 20, 10, 0);   // 体质 2 / 魅力 1，生命 20
        place(duel.actorCharacter(), world.mapId(), 1, 0);
        place(duel.targetCharacter(), world.mapId(), 1, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 0), "DAMAGE", 3);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 1, 1), "DAMAGE_REDUCTION", 1);

        Map<String, Object> action = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));

        assertThat(action.get("isHit")).as("命中值 10+6+4+11=31 ≥ 骰面上限，必中").isEqualTo(1);
        // 0 + 0 + 0 + 4 + 6 − 2 − 1 − 0 + 3 − 1 = 9
        assertThat(action.get("damageValue")).isEqualTo(9);
        assertThat(action.get("healthBefore")).isEqualTo(20);
        assertThat(action.get("healthAfter")).isEqualTo(11);
        assertThat(action.get("targetCampaignCharacterId")).as("行动记录指向目标的战役角色卡")
                .isEqualTo(duel.targetCc());
        assertThat(action.get("skillId")).isEqualTo(duel.skillId());
        assertThat(jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, duel.targetCharacter())).as("扣血要落库").isEqualTo(11);
    }

    /** §16.2 第 3 步的**未命中**：伤害相关字段全 `null`、**不扣生命**。 */
    @Test
    void missLeavesDamageFieldsNullAndHealthUntouched() {
        World world = newWorld();
        Duel duel = newDuel(world, 6);
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 0, 0, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 9, 0, 20, 10, 0);   // 目标敏捷 9
        place(duel.actorCharacter(), world.mapId(), 2, 0);
        place(duel.targetCharacter(), world.mapId(), 2, 1);
        setCellAttr("MAP_CELL", cellId(world.mapId(), 2, 1), "DODGE", 3);    // 命中值 10 − 9 − 3 = −2

        Map<String, Object> action = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));

        assertThat(action.get("isHit")).as("命中值 −2，1d20 永远打不中").isEqualTo(0);
        assertThat(action.get("damageValue")).isNull();
        assertThat(action.get("healthBefore")).isNull();
        assertThat(action.get("healthAfter")).isNull();
        assertThat(jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, duel.targetCharacter())).as("未命中不扣生命").isEqualTo(20);
        assertThat(jdbc.queryForObject("select damage_value from public.t_campaign_action where action_id = ?",
                Integer.class, action.get("actionId"))).as("未命中时库里也留空，不是 0").isNull();
    }

    /**
     * §3.3：生命值**恰好归零** ⇒ 该角色在**本场战役**进入「不可战斗」，且**不得再发起战斗行动**（`40916`）。
     * 同时钉住「不新增阵亡 / 退役」：`T_CHARACTER.status` 一个码值都不动。
     */
    @Test
    void healthExactlyZeroMarksUnfightableAndBlocksFurtherActions() {
        World world = newWorld();
        Duel duel = newDuel(world, 7);
        setCharacter(duel.actorCharacter(), 1, 5, 0, 0, 6, 10, 10, 10, 0);   // 必中
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 5, 10, 0);    // 生命 5，刚好等于这一击的伤害
        String targetStatusBefore = jdbc.queryForObject(
                "select status from public.t_character where character_id = ?", String.class, duel.targetCharacter());

        Map<String, Object> action = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));

        assertThat(action.get("damageValue")).isEqualTo(5);      // 力量修正 5
        assertThat(action.get("healthBefore")).isEqualTo(5);
        assertThat(action.get("healthAfter")).as("恰好归零也算不可战斗").isEqualTo(0);
        assertThat(jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, duel.targetCc()))
                .isEqualTo(CombatStatuses.UNFIGHTABLE);
        assertThat(jdbc.queryForObject("select status from public.t_character where character_id = ?",
                String.class, duel.targetCharacter())).as("角色卡自身的状态不动（没有阵亡 / 退役）")
                .isEqualTo(targetStatusBefore);

        // 先给目标一个**合法落点**：这样 MOVE 若被放行就会成功，
        // **唯一的拒绝理由只剩「不可战斗」**——「行动者没有位置记录」是本实现自己的额外守卫，
        // 契约里没有它（§16.2 的动作字段表只有 40413 / 40916 / 40917 与坐标地形体力那几条），
        // 所以不该让这道守卫的顺序成为这条判据的失败原因。
        place(duel.targetCharacter(), world.mapId(), 1, 1);

        // 已经不可战斗的角色再发起行动 → 40916，并且**不写行动记录**
        assertCode(move(world, duel, duel.targetCc(), 0, 1), HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertCode(attack(world, duel, duel.targetCc(), duel.actorCc(), duel.skillId()),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where battle_id = ?",
                Integer.class, duel.battleId())).as("被拒的行动不落库").isEqualTo(1);
    }

    /** 决策 34：「不可战斗」**按战役记**——同一张角色卡换一场战役仍然是可战斗的。 */
    @Test
    void unfightableIsRecordedPerCampaignNotPerCharacterCard() {
        World first = newWorld();
        Duel duel = newDuel(first, 8);
        setCharacter(duel.actorCharacter(), 1, 5, 0, 0, 6, 10, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 5, 10, 0);
        data(attack(first, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, duel.targetCc()))
                .isEqualTo(CombatStatuses.UNFIGHTABLE);

        // 另一个战役：同一张角色卡再入一场，combat_status 是另一行、仍是可战斗
        World second = newWorldFor(first.token(), 2, 2);
        String cc = campaignCharacter(second.campaignId(), duel.targetCharacter(), "ACTIVE");
        String battleId = startBattle(second.token(), second.campaignId(), second.mapId(), 9);
        Map<String, Object> participant = addParticipant(second.token(), battleId, cc);
        assertThat(participant.get("combatStatus")).isEqualTo(CombatStatuses.FIGHTABLE);

        String skillId = newSkill("第二场的技能");
        equip(duel.targetCharacter(), skillId);
        place(duel.targetCharacter(), second.mapId(), 0, 0);
        // 契约 §75.4 第 2 条 / 业务规则 §32 R1：**鬼魂态由生命值派生**（不看 combat_status），
        // 所以「换一场战役他还能行动」这条判据必须先把生命值恢复到 > 0——
        // 上一行的 `combatStatus = FIGHTABLE` 已经证明「不可战斗按战役记」（决策 34 的口径没变）；
        // 但同一张角色卡的生命值仍是上一场被打空的那一份（0），不恢复就处于鬼魂态、只能结束回合（40916）。
        // 这是本类唯一因新口径需要补的一句前置，不是把旧判据放宽。
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 5, 10, 0);
        assertThat(move(second, battleId, cc, 0, 1).getStatusCode())
                .as("在第二场战役里他还能行动").isEqualTo(HttpStatus.OK);
    }

    // ==================== 掷骰可复现 ====================

    /**
     * §16.3 的两半**必须同时成立**：同种子 → 同一串骰值；不同种子 → **不是**恒等序列
     * （否则"可复现"是假的：任何实现只要忽略种子都能满足前半句）。
     *
     * 同时验 `hit_roll` 真的落库：库里那串骰值与响应里的一模一样。
     */
    @Test
    void sameSeedReplaysSameHitRollSequenceAndDifferentSeedDoesNot() {
        World world = newWorld();
        Duel duel = newDuel(world, 424242);
        setCharacter(duel.actorCharacter(), 1, 1, 0, 1, 1, 1, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 100000, 10, 0);
        String replayBattle = startBattle(world.token(), world.campaignId(), world.mapId(), 424242);
        addParticipant(world.token(), replayBattle, duel.actorCc());
        addParticipant(world.token(), replayBattle, duel.targetCc());
        String otherSeedBattle = startBattle(world.token(), world.campaignId(), world.mapId(), 424243);
        addParticipant(world.token(), otherSeedBattle, duel.actorCc());
        addParticipant(world.token(), otherSeedBattle, duel.targetCc());

        List<Integer> firstRun = hitRolls(attackMany(world.token(), duel.battleId(),
                duel.actorCc(), duel.targetCc(), duel.skillId(), 6));
        List<Integer> replay = hitRolls(attackMany(world.token(), replayBattle,
                duel.actorCc(), duel.targetCc(), duel.skillId(), 6));
        List<Integer> otherSeed = hitRolls(attackMany(world.token(), otherSeedBattle,
                duel.actorCc(), duel.targetCc(), duel.skillId(), 6));

        assertThat(firstRun).as("同种子同序列").isEqualTo(replay);
        assertThat(otherSeed).as("不同种子不是恒等序列").isNotEqualTo(firstRun);
        assertThat(firstRun).hasSize(6);
        // 每次掷骰的骰值都写进库（重放 = 重放请求 + 对账历史）
        List<Integer> stored = jdbc.queryForList("select hit_roll from public.t_campaign_action"
                + " where battle_id = ? and hit_roll is not null", Integer.class, duel.battleId());
        assertThat(stored).containsExactlyInAnyOrderElementsOf(firstRun);
    }

    // ==================== 引用边界 ====================

    /**
     * 引用边界（契约 §58 新口径）：**同一战役里、别场战斗的参战者** → 动作按**战役层**执行
     * （`battle_id = null`，不再 `40413`）；**别场战役的角色卡** → `40414`，且不得落库。
     */
    @Test
    void crossBattleReferencesFallBackToCampaignLayerAndCrossCampaignIsRejected() {
        World world = newWorld();
        Duel duel = newDuel(world, 10);
        Duel other = newDuel(world, 11);   // 同一战役里的第二场战斗

        // 别场战斗的参战者：同战役 → 不是本场参战者，动作落战役层（§57 的回合口径）。
        // 每人用自己的技能定义（技能必须装配在**行动者自己的角色卡**上，40000）。
        Map<String, Object> crossActor =
                data(attack(world, duel, other.actorCc(), duel.targetCc(), other.skillId()));
        assertThat(crossActor.get("battleId")).as("非本场参战者的动作落战役层").isNull();
        // 反过来：**本场参战者**打别场的目标 → 仍按战斗内规则判（目标不是本场参战者 → 40413）
        assertCode(attack(world, duel, duel.actorCc(), other.targetCc(), duel.skillId()),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND);

        // 别场战役的角色卡：不属于这一场战役 → 40414
        World stranger = newWorldFor(world.token(), 2, 2);
        String strangerCc = campaignCharacter(stranger.campaignId(),
                newNpcCard(stranger.token(), "外团角色"), "ACTIVE");
        assertCode(attack(world, duel, strangerCc, duel.targetCc(), duel.skillId()),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);

        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where battle_id = ?",
                Integer.class, duel.battleId())).as("非本场参战者的动作不写 battle_id").isEqualTo(0);
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle_participant where battle_id = ?",
                Integer.class, duel.battleId())).isEqualTo(2);
    }

    /**
     * （契约 §58）：旧动作端点已删除——`POST` 与 `GET` 都必须 404。
     * 没有这条守卫，「两个入口」被悄悄加回来时测试与冒烟都会全绿（独立验证 P2-2）。
     */
    @Test
    void battleActionEndpointsAreGone() {
        World world = newWorld();
        Duel duel = newDuel(world, 98);
        assertCode(post("/api/battles/" + duel.battleId() + "/actions",
                body("actionType", "MOVE", "actorCampaignCharacterId", duel.actorCc(),
                        "toRowNo", 0, "toColNo", 0), world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND);
        assertCode(get("/api/battles/" + duel.battleId() + "/actions", world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND);
    }

    /** 参战者的两张卡校验：重复加 → `40918`；不存在 / 不是「在用」→ `40400`。 */
    @Test
    void duplicateParticipantAndUnusableCardAreRejected() {
        World world = newWorld();
        Duel duel = newDuel(world, 12);
        String battleId = duel.battleId();

        assertCode(post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", duel.actorCc()), world.token()),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_PARTICIPANT_EXISTS);

        assertCode(post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", "it_no_such_cc_" + suffix), world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND);

        String inactive = campaignCharacter(world.campaignId(), newNpcCard(world.token(), "停用卡"), "INACTIVE");
        assertCode(post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", inactive), world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND);
    }

    // ==================== 参数校验 ====================

    /**
     * `actionType` 只收契约里的五个码值；`WEAPON_DAMAGE` 缺目标 / 未知码值 / `MOVE` 缺坐标都是 `40000`；
     * `randomSeed` 必须是整数（§16.5 → `40000`）。
     */
    @Test
    void actionTypeAndRandomSeedAreValidated() {
        World world = newWorld();
        Duel duel = newDuel(world, 13);
        String path = actionPathOf(duel.battleId());

        // （契约 §44.3）：WEAPON_DAMAGE 已是真实行动，但 targetCampaignCharacterId 仍必填 → 40000
        Map<String, Object> weapon = body("actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", duel.actorCc());
        assertCode(post(path, weapon, world.token()), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        Map<String, Object> unknown = body("actionType", "TELEPORT", "actorCampaignCharacterId", duel.actorCc());
        assertCode(post(path, unknown, world.token()), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        Map<String, Object> moveWithoutCoords = body("actionType", "MOVE",
                "actorCampaignCharacterId", duel.actorCc());
        assertCode(post(path, moveWithoutCoords, world.token()), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        Map<String, Object> skillWithoutSkillId = body("actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", duel.actorCc(), "targetCampaignCharacterId", duel.targetCc());
        assertCode(post(path, skillWithoutSkillId, world.token()), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        assertCode(post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", world.mapId(), "randomSeed", "abc"), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    /** 战斗必须挂在该战役所用剧本下的地图上 → 别的战役的地图 / 不存在的地图都是 `40407`。 */
    @Test
    void mapMustBelongToTheCampaignScenario() {
        World world = newWorld();
        World other = newWorldFor(world.token(), 2, 2);

        assertCode(post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", other.mapId()), world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND);
        assertCode(post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", "it_no_such_map_" + suffix), world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND);
        // 不存在的地图不能建战斗：库里一场都没多出来
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle where campaign_id = ?",
                Integer.class, world.campaignId())).isEqualTo(0);
    }

    /**
     * 已结束的战斗（契约 §58）：**战斗管理端点**仍 `40917`；**动作不再是「战斗写」**——
     * 它按战役层执行（`battle_id = null`），所以照常 200。
     */
    @Test
    void finishedBattleKeepsManagementWritesRejectedAndActionsFallBackToCampaignLayer() {
        World world = newWorld();
        Duel duel = newDuel(world, 14);
        String battleId = duel.battleId();

        Map<String, Object> finished = data(post("/api/battles/" + battleId + "/finish", null, world.token()));
        assertThat(finished.get("status")).isEqualTo("FINISHED");
        assertThat(finished.get("endedAt")).isNotNull();

        assertCode(post("/api/battles/" + battleId + "/finish", null, world.token()),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_ENDED);
        assertCode(post("/api/battles/" + battleId + "/initiative", null, world.token()),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_ENDED);
        assertCode(post("/api/battles/" + battleId + "/rounds/next", null, world.token()),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_ENDED);
        assertCode(post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", campaignCharacter(world.campaignId(),
                        newNpcCard(world.token(), "迟到的人"), "ACTIVE")), world.token()),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_ENDED);

        // 动作归战役层：战斗结束后照常可发，且不写 battle_id（§57 的「无战斗也有回合」）
        Map<String, Object> afterFinish =
                data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(afterFinish.get("battleId")).as("战斗结束后的动作落战役层").isNull();

        // 读接口照常，且状态是终态
        assertThat(data(get("/api/battles/" + battleId, world.token())).get("status")).isEqualTo("FINISHED");
    }

    // ==================== 参战者视图 ====================

    /**
     * `BattleParticipantView` 的派生字段：`characterName` 从 `T_CHARACTER` 取、
     * `combatStatus` 从 `T_CAMPAIGN_CHARACTER` 取、`initiativeOrder` 结算前为 `null`。
     */
    @Test
    void participantViewDerivesNameAndCampaignCombatStatus() {
        World world = newWorld();
        Duel duel = newDuel(world, 15);

        Map<String, Object> before = participantOf(duel.battleId(), duel.actorCc(), world.token());
        assertThat(before.get("participantId")).isNotNull();
        assertThat(before.get("battleId")).isEqualTo(duel.battleId());
        assertThat(before.get("characterName")).as("角色名派生自 T_CHARACTER").isNotNull();
        assertThat(before.get("combatStatus")).isEqualTo(CombatStatuses.FIGHTABLE);
        assertThat(before.get("initiativeOrder")).as("结算先手前为 null").isNull();
        assertThat(before.get("createdAt")).isNotNull();

        // 库里改战役角色卡的 combat_status（模拟别场打完后进入不可战斗）→ 派生字段跟着变
        jdbc.update("update public.t_campaign_character set combat_status = ? where campaign_character_id = ?",
                CombatStatuses.UNFIGHTABLE, duel.targetCc());
        Map<String, Object> after = participantOf(duel.battleId(), duel.targetCc(), world.token());
        assertThat(after.get("combatStatus")).as("派生自 T_CAMPAIGN_CHARACTER，前端一眼看出谁倒下了")
                .isEqualTo(CombatStatuses.UNFIGHTABLE);
    }

    /**
     * **加参战者不回满体力**（2026-11-16 用户重申「回合在战役层、不区分战斗与非战斗」后反转）。
     *
     * <p>旧用例叫 `addingParticipantRefillsStaminaToCap`，钉的是批次 8 的「进入战斗时回满」
     * （§16.2 第 6 步）——那条已被 §18.1 推翻：回合与资源回满都只挂在**战役回合推进**一个时点上。
     * 保留旧行为等于「打一场仗凭空多一次回满」，把「有没有开战」重新变成资源规则的前提。
     *
     * <p>本用例用**同一个夹具**（被扣到只剩 2 点的角色）钉住相反的事实：
     * 加进战斗之后体力**仍是 2**；只有推动战役回合才回到上限（下半段验这一条）。
     */
    @Test
    void addingParticipantDoesNotRefillStamina() {
        World world = newWorld();
        String card = newNpcCard(world.token(), "扣过体力的角色");
        // 等级 3、敏捷 4 → 上限 10；先扣到只剩 2
        setCharacter(card, 3, 0, 0, 0, 4, 0, 10, 2, 0);
        String cc = campaignCharacter(world.campaignId(), card, "ACTIVE");
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), 22);

        addParticipant(world.token(), battleId, cc);

        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, card)).as("加参战者不得回满（回满只发生在战役回合推进）").isEqualTo(2);
        // 上限是读侧推导值（等级 3 × 2 + 敏捷 4 = 10），与「是否参战」无关
        assertThat(data(get("/api/npc-characters/" + card, world.token())).get("maxStaminaPoint"))
                .as("体力上限仍按公式推导 = 10（不因加入战斗而变化）").isEqualTo(10);
    }

    // ==================== 战斗移动 ====================

    /** 战斗中的移动：写 `T_CAMPAIGN_ACTION`（起止格 + `staminaCost`）、扣体力、位置跟着走。 */
    @Test
    void battleMoveRecordsStartEndAndDeductsStamina() {
        World world = newWorld();
        Duel duel = newDuel(world, 16);
        setCharacter(duel.actorCharacter(), 1, 1, 1, 1, 1, 1, 10, 5, 0);
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        setCell(world.mapId(), 0, 1, 1, 3);

        Map<String, Object> action = data(move(world, duel, duel.actorCc(), 0, 1));

        assertThat(action.get("actionType")).isEqualTo("MOVE");
        assertThat(action.get("fromRowNo")).isEqualTo(0);
        assertThat(action.get("fromColNo")).isEqualTo(0);
        assertThat(action.get("toRowNo")).isEqualTo(0);
        assertThat(action.get("toColNo")).isEqualTo(1);
        assertThat(action.get("staminaCost")).isEqualTo(3);
        assertThat(action.get("hitValue")).isNull();
        assertThat(action.get("hitRoll")).isNull();
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("扣该格的 move_cost").isEqualTo(2);
        assertThat(jdbc.queryForObject("select stamina_cost from public.t_campaign_action where action_id = ?",
                Integer.class, action.get("actionId"))).as("移动也写行动记录").isEqualTo(3);
        assertThat(jdbc.queryForObject("select col_no from public.t_character_position"
                + " where character_id = ? and map_id = ?", Integer.class, duel.actorCharacter(), world.mapId()))
                .isEqualTo(1);
    }

    /**
     * 移动的四条负向守卫，各自打在**具体错误码**上：
     * 越界 `40003`、不可通行 `40009`、同格已有角色 `40913`、体力不足 `40915`；
     * 并证明**体力不会被扣成负数**、被拒的移动不落行动记录。
     */
    @Test
    void moveRejectsOutOfRangeImpassableOccupiedAndUnaffordable() {
        World world = newWorld();
        Duel duel = newDuel(world, 17);
        setCharacter(duel.actorCharacter(), 1, 1, 1, 1, 1, 1, 10, 3, 0);
        place(duel.actorCharacter(), world.mapId(), 0, 0);

        // ① 越界
        assertCode(move(world, duel, duel.actorCc(), 9, 9), HttpStatus.BAD_REQUEST, ErrorCode.CELL_COORD_OUT_OF_RANGE);
        // ② 不可通行
        setCell(world.mapId(), 0, 1, 0, 1);
        assertCode(move(world, duel, duel.actorCc(), 0, 1), HttpStatus.BAD_REQUEST,
                ErrorCode.TARGET_CELL_NOT_PASSABLE);
        // ③ 同格已有别的角色（应用层校验第 35 条）
        setCell(world.mapId(), 1, 1, 1, 1);
        place(duel.targetCharacter(), world.mapId(), 1, 1);
        assertCode(move(world, duel, duel.actorCc(), 1, 1), HttpStatus.CONFLICT,
                ErrorCode.CELL_OCCUPIED_BY_CHARACTER);
        // ④ 体力不足：move_cost 10 > 体力 3
        setCell(world.mapId(), 2, 2, 1, 10);
        assertCode(move(world, duel, duel.actorCc(), 2, 2), HttpStatus.CONFLICT, ErrorCode.STAMINA_NOT_ENOUGH);

        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("体力不能被扣成负数").isEqualTo(3);
        assertThat(jdbc.queryForObject("select row_no from public.t_character_position"
                + " where character_id = ? and map_id = ?", Integer.class, duel.actorCharacter(), world.mapId()))
                .as("被拒的移动不改变位置").isEqualTo(0);
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where battle_id = ?",
                Integer.class, duel.battleId())).as("被拒的移动不落库").isEqualTo(0);
    }

    /**
     * **批次 95 / 契约 §88.2 新口径**：体力 `stamina_point` 为 NULL 时按 **0** 读
     * （原「NULL = 未初始化 → 视为满值」口径已废止）。
     *
     * 所以未初始化体力的角色**走不动**（`40915`，且被拒时一列都不写）；显式给了 2 点体力后，
     * 扣减才把**当前值与上限一并落库**（上限仍按 §4.2 公式：等级×2 + 敏捷）。
     */
    @Test
    void nullStaminaReadsAsZeroAndDeductWritesCurrentWithCap() {
        World world = newWorld();
        Duel duel = newDuel(world, 20);
        // 等级 3、敏捷 4 → 上限 = 3×2 + 4 = 10；体力两列都是 NULL → 当前值读 0
        setCharacter(duel.actorCharacter(), 3, 0, 0, 0, 4, 0, 10, 0, 0);
        jdbc.update("update public.t_character set stamina_point = null, max_stamina_point = null"
                + " where character_id = ?", duel.actorCharacter());
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        setCell(world.mapId(), 0, 1, 1, 3);

        assertCode(move(world, duel, duel.actorCc(), 0, 1), HttpStatus.CONFLICT, ErrorCode.STAMINA_NOT_ENOUGH);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("被拒时不落库（仍是 NULL）").isNull();

        // 显式给 2 点体力：够走 2 点消耗的一格，扣减把当前值与上限一起落库
        setCell(world.mapId(), 0, 1, 1, 2);
        jdbc.update("update public.t_character set stamina_point = 2 where character_id = ?",
                duel.actorCharacter());
        Map<String, Object> action = data(move(world, duel, duel.actorCc(), 0, 1));

        assertThat(action.get("staminaCost")).isEqualTo(2);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("显式 2 点 − 消耗 2 = 0").isEqualTo(0);
        assertThat(jdbc.queryForObject("select max_stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("扣减时上限一并落库").isEqualTo(10);
    }

    /**
     * （契约 §59 / 批次 95 §88.2）：体力按**最短路径**累计；`level` / `agility` 为 NULL 时
     * 上限按 **0** 读（原按 1 / 0 → 2 点，本批废止）。
     *
     * 所以上限 = 0×2 + 0 = 0：消耗 3 的一格 → `40915` 且一列都不写（仍是 NULL）；
     * 消耗 0 的一格 → 放行，并把当前值 / 上限都落成 0；之后没有体力，再走 → `40915` 且不得为负。
     */
    @Test
    void nullLevelAndAgilityFallBackToZeroAndOverdrawIsRejected() {
        World world = newWorld();
        Duel duel = newDuel(world, 21);
        jdbc.update("update public.t_character set level = null, agility = null,"
                + " stamina_point = null, max_stamina_point = null where character_id = ?", duel.actorCharacter());
        place(duel.actorCharacter(), world.mapId(), 0, 0);

        // 上限 0 < 3 → 40915，且被拒时一列都不写（仍是 NULL）
        setCell(world.mapId(), 0, 1, 1, 3);
        assertCode(move(world, duel, duel.actorCc(), 0, 1), HttpStatus.CONFLICT, ErrorCode.STAMINA_NOT_ENOUGH);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("被拒时不落库").isNull();

        // 单格消耗恰好 0 = 上限 0 → 允许，落 0 / 0（路径总消耗 = 进入 (0,1) 的 0）
        setCell(world.mapId(), 0, 1, 1, 0);
        assertThat(move(world, duel, duel.actorCc(), 0, 1).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).isEqualTo(0);
        assertThat(jdbc.queryForObject("select max_stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).isEqualTo(0);

        // 已经没有体力了：再走一格 → 40915，且**不得为负**
        setCell(world.mapId(), 0, 2, 1, 1);
        assertCode(move(world, duel, duel.actorCc(), 0, 2), HttpStatus.CONFLICT, ErrorCode.STAMINA_NOT_ENOUGH);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("体力不得为负").isEqualTo(0);
    }

    // ==================== （契约 §59）：体力按最短路径累计 ====================

    /**
     * §59：从当前位置到目标格按最短路径累计 `move_cost`（不是只扣目标格）。
     *
     * 造两条路：经 (0,1) → (1,2) 的**直 + 斜混合路**（进入格消耗各 1，总 3）
     * 与经 (1,1)[消耗 5] 的**斜穿路**（总 6）；期望取**最便宜**的 3。
     * （契约 §60.1）起邻居扩到 8 邻，所以 (0,1)→(1,2) 是斜走（消耗仍按进入格）；
     * 这条同时证明实现真的在求最短路，而不是"按目标格一扣了事"（那只会是 1）。
     */
    @Test
    void batch55MoveStaminaAccumulatesAlongShortestPath() {
        World world = newWorld();
        Duel duel = newDuel(world, 551);
        setCharacter(duel.actorCharacter(), 5, 0, 0, 0, 0, 0, 100, 10, 0);   // 体力 10
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        setCell(world.mapId(), 0, 1, 1, 1);
        setCell(world.mapId(), 0, 2, 1, 1);
        setCell(world.mapId(), 1, 2, 1, 1);
        setCell(world.mapId(), 2, 2, 1, 1);
        setCell(world.mapId(), 1, 0, 1, 1);
        setCell(world.mapId(), 1, 1, 1, 5);   // 斜穿路更贵

        Map<String, Object> action = data(move(world, duel, duel.actorCc(), 2, 2));

        assertThat(action.get("staminaCost")).as("最短路径总消耗 = 1（直）+1（斜）+1（斜）").isEqualTo(3);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("扣的是总消耗").isEqualTo(7);
        assertThat(jdbc.queryForObject("select stamina_cost from public.t_campaign_action where action_id = ?",
                Integer.class, action.get("actionId"))).as("行动记录里落总消耗").isEqualTo(3);
        assertThat(jdbc.queryForObject("select row_no from public.t_character_position"
                        + " where character_id = ? and map_id = ?", Integer.class,
                duel.actorCharacter(), world.mapId())).isEqualTo(2);
    }

    /** §59：「两格路径消耗 = 2」——进入 (0,1) 与 (0,2) 各 1，总消耗正好 2。 */
    @Test
    void batch55TwoCellPathCostIsSumOfCells() {
        World world = newWorld();
        Duel duel = newDuel(world, 552);
        setCharacter(duel.actorCharacter(), 5, 0, 0, 0, 0, 0, 100, 10, 0);
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        setCell(world.mapId(), 0, 1, 1, 1);
        setCell(world.mapId(), 0, 2, 1, 1);

        Map<String, Object> action = data(move(world, duel, duel.actorCc(), 0, 2));

        assertThat(action.get("staminaCost")).isEqualTo(2);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).isEqualTo(8);
    }

    /**
     * §59：**消耗为 0 的格子也正确**——0 权路径总消耗 0，体力不变。
     * 纯 BFS 按"步数"算会把 0 权格当成 1，这条用例专门盯 Dijkstra 的正确性。
     */
    @Test
    void batch55ZeroWeightCellsCostNothing() {
        World world = newWorld();
        Duel duel = newDuel(world, 553);
        setCharacter(duel.actorCharacter(), 5, 0, 0, 0, 0, 0, 100, 10, 0);
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        setCell(world.mapId(), 0, 1, 1, 0);
        setCell(world.mapId(), 0, 2, 1, 0);

        Map<String, Object> action = data(move(world, duel, duel.actorCc(), 0, 2));

        assertThat(action.get("staminaCost")).isEqualTo(0);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("0 消耗不扣体力").isEqualTo(10);
    }

    /**
     * §59：体力不足按**总消耗**判——单格看着够、路上加起来不够也要 `40915`，且拒绝不留痕。
     *
     * 否证力：旧实现只看目标格（消耗 1 ≤ 体力 1）会放行；新口径总消耗 2 > 1 必须拒绝。
     */
    @Test
    void batch55PathTotalDecidesStaminaAndRejectsWithoutSideEffects() {
        World world = newWorld();
        Duel duel = newDuel(world, 554);
        setCharacter(duel.actorCharacter(), 5, 0, 0, 0, 0, 0, 100, 1, 0);   // 体力只有 1
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        setCell(world.mapId(), 0, 1, 1, 1);
        setCell(world.mapId(), 0, 2, 1, 1);

        assertCode(move(world, duel, duel.actorCc(), 0, 2), HttpStatus.CONFLICT, ErrorCode.STAMINA_NOT_ENOUGH);

        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("被拒时体力不变").isEqualTo(1);
        assertThat(jdbc.queryForObject("select col_no from public.t_character_position"
                        + " where character_id = ? and map_id = ?", Integer.class,
                duel.actorCharacter(), world.mapId())).as("被拒时位置不变").isEqualTo(0);
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where battle_id = ?",
                Integer.class, duel.battleId())).as("被拒的移动不落行动记录").isZero();
    }

    /** §59：目标不可达（没有可通行路径）→ `40000`（不是 40915 / 40009）。 */
    @Test
    void batch55UnreachableTargetIsParamInvalid() {
        World world = newWorld();
        Duel duel = newDuel(world, 555);
        setCharacter(duel.actorCharacter(), 5, 0, 0, 0, 0, 0, 100, 10, 0);
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        // 把 (0,0) 的**全部 8 邻出口**堵死（3×3 图上只有 (0,1)/(1,0)/(1,1) 三个）：
        // 目标在网格里、也可通行，但走不到。此前邻居是 8 邻，只堵两条正交边不够。
        setCell(world.mapId(), 0, 1, 0, 1);
        setCell(world.mapId(), 1, 0, 0, 1);
        setCell(world.mapId(), 1, 1, 0, 1);

        assertCode(move(world, duel, duel.actorCc(), 2, 2),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("不可达不扣体力").isEqualTo(10);
    }

    /**
     * §59：**战役层（无进行中战斗）的移动也按最短路径累计体力**——两处实现同一口径。
     *
     * 无战斗移动的地图取「最新进度章节」：造一场已结束场次，把进度指到这张图所在的章节。
     * 覆盖：边界总消耗（2）、行动记录 `battleId = null` + 总消耗、体力不足 `40915`、不可达 `40000`。
     */
    @Test
    void batch55CampaignLayerMoveAlsoAccumulatesPath() {
        World world = newWorld();
        String character = newNpcCard(world.token(), "战役层行者");
        String cc = campaignCharacter(world.campaignId(), character, "ACTIVE");
        setCharacter(character, 5, 0, 0, 0, 0, 0, 100, 10, 0);
        place(character, world.mapId(), 0, 0);
        setCell(world.mapId(), 0, 1, 1, 1);
        setCell(world.mapId(), 0, 2, 1, 1);
        String chapterId = jdbc.queryForObject(
                "select chapter_id from public.t_map where map_id = ?", String.class, world.mapId());
        String sessionId = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();
        post("/api/sessions/" + sessionId + "/finish",
                body("progressChapterId", chapterId), world.token());

        // 两格路径：总消耗 2
        Map<String, Object> action = data(post("/api/campaigns/" + world.campaignId() + "/actions",
                body("actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 0, "toColNo", 2), world.token()));
        assertThat(action.get("actionType")).isEqualTo("MOVE");
        assertThat(action.get("battleId")).as("无进行中战斗 → 落在战役层").isNull();
        assertThat(action.get("staminaCost")).as("战役层同样记总消耗").isEqualTo(2);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, character)).as("扣总消耗").isEqualTo(8);

        // 体力不足按**总消耗**判：站在 (0,2)、只剩 1 点，走到 (2,2) 无论直走（经 (1,2)）还是
        // 斜走（经 (1,1)）总消耗都是 2 点 → 40915（旧实现只看目标格 1 ≤ 1，会放行——这条就是否证）
        jdbc.update("update public.t_character set stamina_point = 1 where character_id = ?", character);
        assertCode(post("/api/campaigns/" + world.campaignId() + "/actions",
                body("actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 2, "toColNo", 2), world.token()),
                HttpStatus.CONFLICT, ErrorCode.STAMINA_NOT_ENOUGH);

        // 不可达：把 (0,2) 的**全部 8 邻出口**都堵上（3×3 图上只有 (0,1)/(1,1)/(1,2) 三个）→ 40000
        jdbc.update("update public.t_character set stamina_point = 10 where character_id = ?", character);
        setCell(world.mapId(), 0, 1, 0, 1);
        setCell(world.mapId(), 1, 1, 0, 1);
        setCell(world.mapId(), 1, 2, 0, 1);
        assertCode(post("/api/campaigns/" + world.campaignId() + "/actions",
                body("actionType", "MOVE", "actorCampaignCharacterId", cc,
                        "toRowNo", 2, "toColNo", 2), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    // ==================== 回合边界 ====================

    /**
     * §3.5「每回合回满」：`round_no + 1`，体力点与职业点回满到**上限公式**
     * （体力 = 等级×2 + 敏捷修正；职业点 = `floor(职业等级 / 10) + 1`，批次 121 起；
     * 两张夹具卡都没有职业 → 职业等级空按 0 → 上限 1）；
     * **心灵点不回满**（店家手动发放）。
     */
    @Test
    void roundBoundaryRefillsStaminaAndProfessionPointsButNotMindPoints() {
        World world = newWorld();
        Duel duel = newDuel(world, 18);
        // 等级 3、敏捷 4 → 体力上限 = 3×2 + 4 = 10；职业点上限 = floor(职业等级空按 0 / 10) + 1 = 1
        setCharacter(duel.actorCharacter(), 3, 0, 0, 0, 4, 0, 10, 0, 0);
        jdbc.update("update public.t_character set mind_point = 7 where character_id = ?", duel.actorCharacter());
        setCharacter(duel.targetCharacter(), 2, 0, 0, 0, 1, 0, 10, 0, 0);

        Map<String, Object> battle = data(post("/api/battles/" + duel.battleId() + "/rounds/next", null, world.token()));

        assertThat(battle.get("roundNo")).isEqualTo(2);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).isEqualTo(10);
        assertThat(jdbc.queryForObject("select max_stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("上限落点列与公式一致").isEqualTo(10);
        assertThat(jdbc.queryForObject("select profession_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("职业点上限 = floor(0 / 10) + 1 = 1").isEqualTo(1);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.targetCharacter())).as("全体参战者都回满").isEqualTo(5);
        assertThat(jdbc.queryForObject("select mind_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("心灵点不回满").isEqualTo(7);
    }

    /**
     * **`level` 为 NULL 一律按 0**（批次 95 / 契约 §88.2：原「NULL 按 1 读」已废止）——
     * 体力上限 = `0 × 2 + 敏捷 4 = 4`；职业点上限看的是**职业等级**（批次 121 起），
     * 夹具卡无职业 → 职业等级空按 0 → `floor(0 / 10) + 1 = 1`（不再是 `等级 × 10`）。
     *
     * 本批不再区分「等级未初始化（NULL）」与「等级真的是 0」。
     */
    @Test
    void nullLevelMeansZeroForStaminaAndBaseOneForProfessionCap() {
        World world = newWorld();
        Duel duel = newDuel(world, 23);
        jdbc.update("update public.t_character set level = null, agility = 4, stamina_point = 1,"
                + " profession_point = 1, max_stamina_point = 1 where character_id = ?", duel.actorCharacter());

        data(post("/api/battles/" + duel.battleId() + "/rounds/next", null, world.token()));

        assertThat(jdbc.queryForObject("select profession_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("无职业 → 职业等级空按 0 → 上限 floor(0 / 10) + 1 = 1")
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select stamina_point from public.t_character where character_id = ?",
                Integer.class, duel.actorCharacter())).as("体力上限 = 0×2 + 敏捷 4 = 4").isEqualTo(4);
    }

    // ==================== 权限 ====================

    /**
     * §16.1 的三类判定 + §14.1 的战役可见性：
     * 玩家调写接口 → `40300`；别的店家 → `40302`；不在团的人读 → `40412` / `40411`；
     * **在团成员（参战玩家）读得到**；未登录 → `401`。
     */
    @Test
    void writeIsShopOnlyAndReadFollowsCampaignVisibility() {
        World world = newWorld();
        Duel duel = newDuel(world, 19);
        String otherShop = createShopAndLogin("it_bt_other_" + suffix);
        String member = createUserAndLogin("it_bt_member_" + suffix, Roles.PLAYER);
        String outsider = createUserAndLogin("it_bt_outsider_" + suffix, Roles.PLAYER);

        // 在团成员：拉进战役 + 把他的卡放进参战名单（"参战玩家"）
        post("/api/campaigns/" + world.campaignId() + "/members",
                body("userId", userIdOf(member)), world.token());
        String memberCard = data(post("/api/characters",
                body("characterName", "参战玩家的卡",
                        "gender", "M", "raceId", fixtureRaceId()), member))
                .get("characterId").toString();
        String memberCc = campaignCharacter(world.campaignId(), memberCard, "ACTIVE");
        addParticipant(world.token(), duel.battleId(), memberCc);

        // 在团的玩家调战斗写端点：（契约 §54.8）起**不再**是角色守卫的 40300——
        // `POST /battles/{id}/actions` 对登录玩家放行，由服务层判「行动者是不是他的卡」，
        // 所以这里（行动者是店家的 NPC 卡）应得 40302。
        assertCode(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId(), member),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        // 建战斗端点仍是纯 `SHOP_OR_ADMIN`（本批未放宽）→ 40300
        assertCode(post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", world.mapId()), member), HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);

        // 别的店家：是店家但不是这个战役的店家 → 40302
        assertCode(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId(), otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(get("/api/campaigns/" + world.campaignId() + "/battles", otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(get("/api/battles/" + duel.battleId(), otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 不在团的玩家：不可见 → 战斗详情 40412、战役战斗列表 40411
        assertCode(get("/api/battles/" + duel.battleId(), outsider),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_NOT_FOUND);
        assertCode(get("/api/campaigns/" + world.campaignId() + "/battles", outsider),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);

        // 参战玩家（在团成员）读得到，并且能看到参战名单
        Map<String, Object> detail = data(get("/api/battles/" + duel.battleId(), member));
        assertThat(detail.get("battleId")).isEqualTo(duel.battleId());
        assertThat((List<?>) detail.get("participants")).hasSize(3);
        assertThat(get("/api/campaigns/" + world.campaignId() + "/battles", member).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 未登录 → 401（统一响应包装）
        assertCode(get("/api/battles/" + duel.battleId(), null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
    }

    // ==================== （D42 契约 §38）：视图新字段 ====================

    /**
     * `BattleView` / `BattleDetailView` 加 `result`（进行中 `null`）；
     * `BattleParticipantView` 加 `joinRound` / `participantStatus` / `leftRound`（未退出 `null`）。
     */
    @Test
    void battleAndParticipantViewsExposeResultAndJoinState() {
        World world = newWorld();
        Duel duel = newDuel(world, 101);

        Map<String, Object> detail = detailOf(duel.battleId(), world.token());
        assertThat(detail.get("result")).as("进行中 result 为 null").isNull();
        Map<String, Object> actor = participantsOfDetail(detail).stream()
                .filter(row -> duel.actorCc().equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow();
        assertThat(actor.get("joinRound")).as("战斗开始前的初始名单 join_round = 0").isEqualTo(0);
        assertThat(actor.get("participantStatus")).isEqualTo("ACTIVE");
        assertThat(actor.get("leftRound")).as("未退出时 leftRound 为 null").isNull();

        assertThat(dataList(get("/api/campaigns/" + world.campaignId() + "/battles", world.token()))
                .get(0).get("result")).as("列表视图同样加 result").isNull();

        Map<String, Object> finished = data(finish(world.token(), duel.battleId(), null));
        assertThat(finished.get("result")).as("结束不带 result → ABORTED").isEqualTo("ABORTED");
        assertThat(dataList(get("/api/campaigns/" + world.campaignId() + "/battles", world.token()))
                .get(0).get("result")).as("结束后 result 落库并在列表可见").isEqualTo("ABORTED");
    }

    // ==================== ：中途加入（join_round / 40936） ====================

    /**
     * 契约 §38.3：战斗**尚未产生任何行动记录且 round_no = 1** → `join_round = 0`；
     * 否则 = 当前回合号，本回合发起行动 → `40936`，下一回合起可行动。
     */
    @Test
    void midRoundJoinUsesCurrentRoundAndCannotActUntilNextRound() {
        World world = newWorld();
        String actorCharacter = newNpcCard(world.token(), "先手方");
        String targetCharacter = newNpcCard(world.token(), "靶子");
        String lateCharacter = newNpcCard(world.token(), "中途加入者");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter, "ACTIVE");
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter, "ACTIVE");
        String lateCc = campaignCharacter(world.campaignId(), lateCharacter, "ACTIVE");
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), 111);

        assertThat(addParticipant(world.token(), battleId, actorCc).get("joinRound"))
                .as("无行动记录且第 1 回合 → 初始名单 0").isEqualTo(0);
        assertThat(addParticipant(world.token(), battleId, targetCc).get("joinRound")).isEqualTo(0);

        setCharacter(actorCharacter, 1, 5, 0, 0, 5, 5, 10, 10, 0);
        setCharacter(targetCharacter, 1, 0, 0, 0, 0, 0, 1000, 10, 0);
        // （批次 95 / §88.2）空生命 = 鬼魂态：中途加入者要有数值才能在下回合真的行动
        setCharacter(lateCharacter, 1, 0, 0, 0, 0, 0, 10, 10, 0);
        String skillId = newSkill("中途加入测试技能");
        equip(actorCharacter, skillId);   // 同一技能装配到多张卡不冲突：上面 equip 逐卡写行
        assertThat(attack(world.token(), battleId, actorCc, targetCc, skillId).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        Map<String, Object> late = addParticipant(world.token(), battleId, lateCc);
        assertThat(late.get("joinRound")).as("第 1 回合已产生行动记录 → join_round = 当前回合").isEqualTo(1);
        assertThat(late.get("participantStatus")).isEqualTo("ACTIVE");
        assertThat(late.get("leftRound")).isNull();

        equip(lateCharacter, skillId);
        assertCode(attack(world.token(), battleId, lateCc, targetCc, skillId),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_PARTICIPANT_NOT_YET_ACTABLE);   // 40936

        data(nextRound(world.token(), battleId));
        assertThat(attack(world.token(), battleId, lateCc, targetCc, skillId).getStatusCode())
                .as("下一回合起可行动").isEqualTo(HttpStatus.OK);
    }

    /** 没有行动记录、但回合已经推进过（`round_no > 1`）→ `join_round = 当前回合`，仍要到下一回合才能行动。 */
    @Test
    void joinRoundIsCurrentRoundWhenRoundsAdvancedWithoutActions() {
        World world = newWorld();
        String firstCharacter = newNpcCard(world.token(), "先入者");
        String lateCharacter = newNpcCard(world.token(), "后入者");
        String firstCc = campaignCharacter(world.campaignId(), firstCharacter, "ACTIVE");
        String lateCc = campaignCharacter(world.campaignId(), lateCharacter, "ACTIVE");
        // （批次 95 / §88.2）空生命 = 鬼魂态：后入者要有数值才能在下一回合真的行动
        setCharacter(firstCharacter, 1, 0, 0, 0, 0, 0, 10, 10, 0);
        setCharacter(lateCharacter, 1, 0, 0, 0, 0, 0, 10, 10, 0);
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), 112);
        addParticipant(world.token(), battleId, firstCc);
        data(nextRound(world.token(), battleId));
        data(nextRound(world.token(), battleId));   // round_no = 3、始终没有行动记录

        Map<String, Object> late = addParticipant(world.token(), battleId, lateCc);
        assertThat(late.get("joinRound")).isEqualTo(3);

        String skillId = newSkill("后入者技能");
        equip(lateCharacter, skillId);
        assertCode(attack(world.token(), battleId, lateCc, firstCc, skillId),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_PARTICIPANT_NOT_YET_ACTABLE);
        data(nextRound(world.token(), battleId));
        assertThat(attack(world.token(), battleId, lateCc, firstCc, skillId).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    // ==================== ：中途退出（LEFT / 40935） ====================

    /** 退出：`LEFT` + `left_round`；行动记录保留；行动者 / 目标 / 增益目标 / 重复退出全部 `40935`。 */
    @Test
    void leavingMarksParticipantLeftKeepsActionsAndBlocksEveryInteraction() {
        World world = newWorld();
        Duel duel = newDuel(world, 121);
        setCharacter(duel.actorCharacter(), 1, 5, 0, 0, 5, 5, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 100, 10, 0);
        data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        String targetParticipant = participantIdOf(duel.battleId(), duel.targetCc());

        Map<String, Object> left = data(leave(world.token(), duel.battleId(), targetParticipant));
        assertThat(left.get("participantId")).isEqualTo(targetParticipant);
        assertThat(left.get("participantStatus")).isEqualTo("LEFT");
        assertThat(left.get("leftRound")).as("left_round = 当前回合").isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where battle_id = ?",
                Integer.class, duel.battleId())).as("行动记录保留不删").isEqualTo(1);

        assertCode(attack(world.token(), duel.battleId(), duel.targetCc(), duel.actorCc(), duel.skillId()),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_PARTICIPANT_LEFT);   // 已退出者作行动者
        assertCode(attack(world.token(), duel.battleId(), duel.actorCc(), duel.targetCc(), duel.skillId()),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_PARTICIPANT_LEFT);   // 已退出者作目标
        assertCode(leave(world.token(), duel.battleId(), targetParticipant),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_PARTICIPANT_LEFT);   // 重复退出
        assertCode(applyBuff(world.token(), duel.battleId(), duel.targetCc(), "STRENGTH", 1,
                        "SKILL", duel.skillId(), 1),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_PARTICIPANT_LEFT);   // 已退出者挂增益
    }

    /** 退出的三类拒绝：参战者不属于本战斗 `40413`、已结束 `40917`、玩家 `40300`、别的店家 `40302`。 */
    @Test
    void leaveRejectsForeignParticipantFinishedBattleAndNonShop() {
        World world = newWorld();
        Duel duel = newDuel(world, 122);
        Duel other = newDuel(world, 123);
        String foreignParticipant = participantIdOf(other.battleId(), other.actorCc());
        String ownParticipant = participantIdOf(duel.battleId(), duel.actorCc());

        assertCode(leave(world.token(), duel.battleId(), foreignParticipant),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND);
        assertCode(leave(world.token(), duel.battleId(), "no_such_participant_" + suffix),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND);

        String player = createUserAndLogin("it_bt_leave_p_" + suffix, Roles.PLAYER);
        assertCode(leave(player, duel.battleId(), ownParticipant),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        String otherShop = createShopAndLogin("it_bt_leave_s_" + suffix);
        assertCode(leave(otherShop, duel.battleId(), ownParticipant),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        data(finish(world.token(), duel.battleId(), null));
        assertCode(leave(world.token(), duel.battleId(), ownParticipant),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_ENDED);
    }

    // ==================== ：增益（T_BATTLE_BUFF） ====================

    /** 施加增益：返回契约 §38.3 的 `BattleBuffView` 全字段；列表按 `createdAt` 升序（含已到期行）。 */
    @Test
    void applyBuffReturnsContractViewAndListsInCreationOrder() {
        World world = newWorld();
        Duel duel = newDuel(world, 131);
        Map<String, Object> first = data(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                "STRENGTH", 3, "SKILL", duel.skillId(), 2));

        assertThat(first.get("buffId")).isNotNull();
        assertThat(first.get("battleId")).isEqualTo(duel.battleId());
        assertThat(first.get("participantId")).isEqualTo(participantIdOf(duel.battleId(), duel.actorCc()));
        assertThat(first.get("campaignCharacterId")).isEqualTo(duel.actorCc());
        assertThat(first.get("characterName")).as("派生字段：参战者角色名").isNotNull();
        assertThat(first.get("attrCode")).isEqualTo("STRENGTH");
        assertThat(first.get("modifierValue")).isEqualTo(3);
        assertThat(first.get("sourceType")).isEqualTo("SKILL");
        assertThat(first.get("sourceId")).isEqualTo(duel.skillId());
        assertThat(first.get("remainingRounds")).isEqualTo(2);
        assertThat(first.get("createdAt")).isNotNull();

        Map<String, Object> second = data(applyBuff(world.token(), duel.battleId(), duel.targetCc(),
                "CHARM", -2, "SKILL", duel.skillId(), 1));

        // 让时间戳确定（同一毫秒内创建时不能依赖插入顺序）：
        jdbc.update("update public.t_battle_buff set created_at = ? where buff_id = ?",
                LocalDateTime.now().minusMinutes(2), first.get("buffId"));
        jdbc.update("update public.t_battle_buff set created_at = ? where buff_id = ?",
                LocalDateTime.now().minusMinutes(1), second.get("buffId"));

        List<Map<String, Object>> buffs = dataList(get("/api/battles/" + duel.battleId() + "/buffs", world.token()));
        assertThat(buffs).hasSize(2);
        assertThat(buffs.get(0).get("buffId")).isEqualTo(first.get("buffId"));
        assertThat(buffs.get(1).get("buffId")).isEqualTo(second.get("buffId"));
    }

    /**
     * 增益**当回合立即生效**（本回合不递减）并进入有效属性；`nextRound` 递减；
     * 到期（0）后不生效但**行保留**（约定 2）。
     */
    @Test
    void buffAffectsHitAndDamageImmediatelyAndExpiresAfterDecrement() {
        World world = newWorld();
        Duel duel = newDuel(world, 132);
        setCharacter(duel.actorCharacter(), 1, 1, 0, 0, 5, 5, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 100000, 10, 0);
        data(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                "STRENGTH", 5, "SKILL", duel.skillId(), 2));

        Map<String, Object> withBuff = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(withBuff.get("hitValue")).as("10 + 敏捷5 + 力量(1+5) + 魅力5 = 26").isEqualTo(26);
        assertThat(withBuff.get("damageValue")).as("力量(1+5) + 精神0 = 6").isEqualTo(6);
        assertThat(jdbc.queryForObject("select remaining_rounds from public.t_battle_buff where battle_id = ?",
                Integer.class, duel.battleId())).as("当回合立即生效、本回合不递减").isEqualTo(2);

        data(nextRound(world.token(), duel.battleId()));
        Map<String, Object> stillActive = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(stillActive.get("hitValue")).as("剩余回合 1：仍生效").isEqualTo(26);

        data(nextRound(world.token(), duel.battleId()));
        Map<String, Object> expired = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(expired.get("hitValue")).as("到期后 10 + 5 + 1 + 5 = 21").isEqualTo(21);
        assertThat(expired.get("damageValue")).as("到期后力量 1").isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle_buff where battle_id = ?",
                Integer.class, duel.battleId())).as("到期行保留、不物理删除").isEqualTo(1);
        assertThat(jdbc.queryForObject("select remaining_rounds from public.t_battle_buff where battle_id = ?",
                Integer.class, duel.battleId())).as("递减下限 0").isEqualTo(0);
    }

    /** 多条增益按 `attr_code` 求和（可为负）；这是有效属性里的「本场生效增益」那一段。 */
    @Test
    void multipleBuffsSumIntoEffectiveAttributes() {
        World world = newWorld();
        Duel duel = newDuel(world, 133);
        setCharacter(duel.actorCharacter(), 1, 1, 0, 0, 5, 5, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 1000, 10, 0);
        data(applyBuff(world.token(), duel.battleId(), duel.actorCc(), "STRENGTH", 5, "SKILL", duel.skillId(), 3));
        data(applyBuff(world.token(), duel.battleId(), duel.actorCc(), "STRENGTH", -2, "SKILL", duel.skillId(), 3));

        Map<String, Object> action = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(action.get("hitValue")).as("力量 1 + 5 − 2 = 4 → 10 + 5 + 4 + 5 = 24").isEqualTo(24);
        assertThat(action.get("damageValue")).isEqualTo(4);
    }

    /** 施加增益的校验逐条：目标 40413、属性码 / 修正值 / 来源类别 / 剩余回合 40000、已结束 40917。 */
    @Test
    void applyBuffValidatesTargetAndPayload() {
        World world = newWorld();
        Duel duel = newDuel(world, 134);
        String path = "/api/battles/" + duel.battleId() + "/buffs";
        String skillId = duel.skillId();

        // 目标必须是本战斗参战者 → 40413
        assertCode(applyBuff(world.token(), duel.battleId(), "no_such_cc_" + suffix,
                        "STRENGTH", 1, "SKILL", skillId, 1),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND);
        Duel other = newDuel(world, 135);
        assertCode(applyBuff(world.token(), duel.battleId(), other.actorCc(),
                        "STRENGTH", 1, "SKILL", skillId, 1),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND);

        // attrCode 必须是字典 CHAR_ATTR 的启用项（HIT 属于 MAP_ATTR）→ 40000
        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "HIT", 1, "SKILL", skillId, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(post(path, body("targetCampaignCharacterId", duel.actorCc(),
                        "modifierValue", 1, "sourceType", "SKILL", "sourceId", skillId, "remainingRounds", 1),
                        world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // modifierValue 非 0 且 |v| ≤ 999
        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", 0, "SKILL", skillId, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", 1000, "SKILL", skillId, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", -1000, "SKILL", skillId, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", "abc", "SKILL", skillId, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // sourceType ∈ BATTLE_BUFF_SOURCE
        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", 1, "TALENT", skillId, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // remainingRounds 1 ~ 99
        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", 1, "SKILL", skillId, 0),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", 1, "SKILL", skillId, 100),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", 1, "SKILL", skillId, "2"),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 已结束 → 40917
        data(finish(world.token(), duel.battleId(), null));
        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", 1, "SKILL", skillId, 1),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_ENDED);
    }

    /**
     * 来源定义必须**真实存在且启用**：技能 → `40423`，物品 → `40415`
     * （契约 §38.3 冻结稿把技能写成 40422；§38.5 已订正为 40423——40422 是 TALENT_NOT_FOUND）。
     */
    @Test
    void applyBuffRequiresEnabledSkillOrItemSource() {
        World world = newWorld();
        Duel duel = newDuel(world, 136);

        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", 1, "SKILL", "no_such_skill_" + suffix, 1),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);
        String disabledSkill = newSkill("已停用技能", "DISABLED");
        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", 1, "SKILL", disabledSkill, 1),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);

        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", 1, "ITEM", "no_such_item_" + suffix, 1),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND);
        String disabledItem = newItem("已停用物品", "DISABLED");
        assertCode(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", 1, "ITEM", disabledItem, 1),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND);

        String enabledItem = newItem("启用物品", "ENABLED");
        assertThat(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                        "STRENGTH", 1, "ITEM", enabledItem, 1).getStatusCode())
                .as("启用物品可作为来源").isEqualTo(HttpStatus.OK);
    }

    /** 读增益按战斗可见性（在团玩家可读、外人 40412、别的店家 40302）；写增益玩家 40300。 */
    @Test
    void buffEndpointsFollowBattleVisibilityAndShopWriteRule() {
        World world = newWorld();
        Duel duel = newDuel(world, 137);
        data(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                "STRENGTH", 1, "SKILL", duel.skillId(), 1));

        String member = createUserAndLogin("it_bt_buff_p_" + suffix, Roles.PLAYER);
        joinCampaign(world, member);
        assertThat(dataList(get("/api/battles/" + duel.battleId() + "/buffs", member)))
                .as("在团成员可读增益").hasSize(1);

        String outsider = createUserAndLogin("it_bt_buff_o_" + suffix, Roles.PLAYER);
        assertCode(get("/api/battles/" + duel.battleId() + "/buffs", outsider),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_NOT_FOUND);

        String otherShop = createShopAndLogin("it_bt_buff_s_" + suffix);
        assertCode(get("/api/battles/" + duel.battleId() + "/buffs", otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(applyBuff(otherShop, duel.battleId(), duel.actorCc(),
                        "STRENGTH", 1, "SKILL", duel.skillId(), 1),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        assertCode(applyBuff(member, duel.battleId(), duel.actorCc(),
                        "STRENGTH", 1, "SKILL", duel.skillId(), 1),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertCode(leave(member, duel.battleId(),
                        participantIdOf(duel.battleId(), duel.actorCc())),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertCode(restoreCombat(member, world.campaignId(), duel.actorCc()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertCode(adjustExp(member, world.campaignId(), duel.actorCc(), 1, null),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);

        assertCode(get("/api/battles/" + duel.battleId() + "/buffs", null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
    }

    // ==================== ：有效属性（物品 CHAR_ATTR 与增益） ====================

    /**
     * 已装备物品的 `CHAR_ATTR` 修正并进有效属性（契约 §38.6）：
     * **只有「持有中 + equip_slot 非空 + 属性行启用」的行计入**——
     * 散放物品 / 已移除物品 / 停用效果全部不算。
     */
    @Test
    void equippedItemCharAttrBonusesFeedEffectiveAttributes() {
        World world = newWorld();
        Duel duel = newDuel(world, 141);
        setCharacter(duel.actorCharacter(), 1, 1, 0, 0, 5, 5, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 1000, 10, 0);

        String weapon = newItem("力量武器", "ENABLED");
        addItemAttr(weapon, "STRENGTH", 3, "ENABLED");
        addCharacterItem(duel.actorCharacter(), weapon, "LEFT_HAND", "HELD");

        String loose = newItem("散放物品", "ENABLED");
        addItemAttr(loose, "STRENGTH", 7, "ENABLED");
        addCharacterItem(duel.actorCharacter(), loose, null, "HELD");

        String disabledEffect = newItem("停用效果物品", "ENABLED");
        addItemAttr(disabledEffect, "STRENGTH", 9, "DISABLED");
        addCharacterItem(duel.actorCharacter(), disabledEffect, "RIGHT_HAND", "HELD");

        String removed = newItem("已移除物品", "ENABLED");
        addItemAttr(removed, "STRENGTH", 11, "ENABLED");
        addCharacterItem(duel.actorCharacter(), removed, null, "REMOVED");

        Map<String, Object> action = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(action.get("hitValue"))
                .as("10 + 敏捷5 + 力量(1+3) + 魅力5 = 24（只计已装备、持有中、启用的物品）").isEqualTo(24);
        assertThat(action.get("damageValue")).as("力量(1+3) + 精神0 = 4").isEqualTo(4);
    }

    /** 先手比较也读有效属性：物品修正与增益都能改变次序（契约 §38.6）。 */
    @Test
    void initiativeComparesEffectiveAttributesFromItemsAndBuffs() {
        World world = newWorld();
        Duel duel = newDuel(world, 142);
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 5, 0, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 1, 0, 10, 10, 0);

        assertThat(dataList(post("/api/battles/" + duel.battleId() + "/initiative", null, world.token()))
                .stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("基础敏捷 5 > 1").containsExactly(duel.actorCc(), duel.targetCc());

        String charm = newItem("敏捷护符", "ENABLED");
        addItemAttr(charm, "AGILITY", 5, "ENABLED");
        addCharacterItem(duel.targetCharacter(), charm, "HEAD", "HELD");
        assertThat(dataList(post("/api/battles/" + duel.battleId() + "/initiative", null, world.token()))
                .stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("目标有效敏捷 1+5 = 6 > 5 → 反超").containsExactly(duel.targetCc(), duel.actorCc());

        data(applyBuff(world.token(), duel.battleId(), duel.actorCc(), "AGILITY", 10,
                "SKILL", duel.skillId(), 2));
        assertThat(dataList(post("/api/battles/" + duel.battleId() + "/initiative", null, world.token()))
                .stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("行动者有效敏捷 5+10 = 15 > 6 → 再反超").containsExactly(duel.actorCc(), duel.targetCc());
    }

    /** `nextRound` 递减**本场全部**增益（含其他参战者的行），下限 0。 */
    @Test
    void nextRoundDecrementsAllBuffsOfBattle() {
        World world = newWorld();
        Duel duel = newDuel(world, 143);
        data(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                "STRENGTH", 1, "SKILL", duel.skillId(), 3));
        data(applyBuff(world.token(), duel.battleId(), duel.targetCc(),
                "CHARM", 1, "SKILL", duel.skillId(), 1));

        data(nextRound(world.token(), duel.battleId()));

        List<Integer> remaining = jdbc.queryForList(
                "select remaining_rounds from public.t_battle_buff where battle_id = ? order by created_at",
                Integer.class, duel.battleId());
        assertThat(remaining).as("全体增益同事务递减、下限 0").containsExactly(2, 0);
    }

    // ==================== ：胜负自动判定 + 经验结算 ====================

    /**
     * 最后一名玩家方在战者倒下 → 自动 `FINISHED` + `NPC_WIN` +
     * **同事务**按 §38.7 结算经验（NPC 13 / 玩家 7，逐人一行 `BATTLE_EXP_GRANT`）。
     */
    @Test
    void killingLastPlayerParticipantAutoFinishesAndSettlesExperience() {
        World world = newWorld();
        String playerToken = createUserAndLogin("it_bt_auto_p_" + suffix, Roles.PLAYER);
        Mixed mixed = newMixedBattle(world, playerToken, 151);
        setCharacter(mixed.npcCharacter(), 3, 5, 0, 0, 5, 5, 100, 10, 0);
        setCharacter(mixed.playerCharacter(), 1, 0, 0, 0, 0, 0, 5, 10, 0);

        Map<String, Object> action = data(attack(world.token(), mixed.battleId(),
                mixed.npcCc(), mixed.playerCc(), mixed.skillId()));
        assertThat(action.get("healthAfter")).isEqualTo(0);

        Map<String, Object> detail = detailOf(mixed.battleId(), world.token());
        assertThat(detail.get("status")).as("玩家方在战者全部不可战斗 → 自动结束").isEqualTo("FINISHED");
        assertThat(detail.get("result")).isEqualTo("NPC_WIN");
        assertThat(detail.get("endedAt")).isNotNull();

        // NPC：胜 15 + clamp(对手平均等级 1 − 本人等级 3) = 13；玩家：负 5 + clamp(3 − 1) = 7
        assertThat(expOf(mixed.npcCharacter())).isEqualTo(13);
        assertThat(expOf(mixed.playerCharacter())).isEqualTo(7);
        assertThat(logCount("BATTLE_EXP_GRANT", mixed.npcCharacter())).isEqualTo(1);
        assertThat(lastLogDetail("BATTLE_EXP_GRANT", mixed.npcCharacter()))
                .contains("\"battleId\":\"" + mixed.battleId() + "\"")
                .contains("\"result\":\"NPC_WIN\"")
                .contains("\"expAwarded\":13")
                .contains("\"levelDiff\":-2")
                .contains("\"expAfter\":13");

        // （契约 §58）：战斗结束后动作归战役层——不再是「战斗写」，所以不撞 40917
        Map<String, Object> afterFinishAction = data(attack(world.token(), mixed.battleId(),
                mixed.npcCc(), mixed.playerCc(), mixed.skillId()));
        assertThat(afterFinishAction.get("battleId")).as("终局后的动作落战役层").isNull();
    }

    /** 最后一名 NPC 方在战者倒下 → `PLAYER_WIN`；双方等级相同 → 胜方 15 / 负方 5。 */
    @Test
    void killingLastNpcParticipantAutoFinishesWithPlayerWin() {
        World world = newWorld();
        String playerToken = createUserAndLogin("it_bt_auto_p2_" + suffix, Roles.PLAYER);
        // （契约 §55.4）：玩家要**自己操作**自己的卡，就必须先是在团成员
        // （`execute` 的第一层是 `requireBattleReadable`，不在团 → 40412）。
        joinCampaign(world, playerToken);
        Mixed mixed = newMixedBattle(world, playerToken, 152);
        String playerSkill = newSkill("玩家侧技能");
        equip(mixed.playerCharacter(), playerSkill);
        setCharacter(mixed.playerCharacter(), 1, 5, 0, 0, 5, 5, 100, 10, 0);
        setCharacter(mixed.npcCharacter(), 1, 0, 0, 0, 0, 0, 5, 10, 0);

        // （契约 §55.4）：店家**不能**再操作玩家的卡（否则 40302）。
        // 这里打的是「玩家自己的卡」→ 必须用玩家自己的 token。
        data(attack(playerToken, mixed.battleId(), mixed.playerCc(), mixed.npcCc(), playerSkill));

        Map<String, Object> detail = detailOf(mixed.battleId(), world.token());
        assertThat(detail.get("status")).isEqualTo("FINISHED");
        assertThat(detail.get("result")).as("NPC 方全灭 → 玩家方胜").isEqualTo("PLAYER_WIN");
        assertThat(expOf(mixed.playerCharacter())).as("胜 15 + (1 − 1)").isEqualTo(15);
        assertThat(expOf(mixed.npcCharacter())).as("负 5 + (1 − 1)").isEqualTo(5);
    }

    /** 一方**无在战参战者**（这里全是 NPC 对 NPC）时**不自动判**——效力边界 ⑥。 */
    @Test
    void autoJudgementIsSkippedWhenOneSideHasNoActiveParticipant() {
        World world = newWorld();
        Duel duel = newDuel(world, 153);   // 双方都是 NPC 卡 → 只有 NPC 一方
        setCharacter(duel.actorCharacter(), 1, 5, 0, 0, 5, 5, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 5, 10, 0);

        data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));

        Map<String, Object> detail = detailOf(duel.battleId(), world.token());
        assertThat(detail.get("status")).as("玩家方 0 人 → 不自动判").isEqualTo("ONGOING");
        assertThat(detail.get("result")).isNull();
        assertThat(expOf(duel.targetCharacter())).as("未结算经验").isNull();
    }

    /** **已退出者**不参与胜负判定、也不结算经验；若未排除 LEFT，这条必红（玩家方仍有人在战）。 */
    @Test
    void leftParticipantsAreExcludedFromJudgementAndExperience() {
        World world = newWorld();
        String playerToken = createUserAndLogin("it_bt_left_p_" + suffix, Roles.PLAYER);
        String npcCharacter = newNpcCard(world.token(), "混战 NPC");
        String aliveCharacter = newPlayerCard(playerToken, "仍在场的玩家");
        String leftCharacter = newPlayerCard(playerToken, "先离场的玩家");
        String npcCc = campaignCharacter(world.campaignId(), npcCharacter, "ACTIVE");
        String aliveCc = campaignCharacter(world.campaignId(), aliveCharacter, "ACTIVE");
        String leftCc = campaignCharacter(world.campaignId(), leftCharacter, "ACTIVE");
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), 154);
        addParticipant(world.token(), battleId, npcCc);
        addParticipant(world.token(), battleId, aliveCc);
        addParticipant(world.token(), battleId, leftCc);
        String leftParticipant = participantIdOf(battleId, leftCc);
        data(leave(world.token(), battleId, leftParticipant));

        String skillId = newSkill("混战技能二");
        equip(npcCharacter, skillId);
        setCharacter(npcCharacter, 1, 5, 0, 0, 5, 5, 100, 10, 0);
        setCharacter(aliveCharacter, 1, 0, 0, 0, 0, 0, 5, 10, 0);
        setCharacter(leftCharacter, 1, 0, 0, 0, 0, 0, 50, 10, 0);

        data(attack(world.token(), battleId, npcCc, aliveCc, skillId));

        Map<String, Object> detail = detailOf(battleId, world.token());
        assertThat(detail.get("result")).as("已退出者不计入玩家方在战者").isEqualTo("NPC_WIN");
        assertThat(expOf(npcCharacter)).isEqualTo(15);
        assertThat(expOf(aliveCharacter)).isEqualTo(5);
        assertThat(expOf(leftCharacter)).as("已退出者不结算经验").isNull();
        assertThat(logCount("BATTLE_EXP_GRANT", leftCharacter)).isZero();
    }

    /**
     * 自动判定的**触发点**只在实际结算了一次伤害行动之后（`MOVE` 不触发；此前
     * 「伤害行动」= `SKILL_DAMAGE` ∪ `WEAPON_DAMAGE`，§38.6 / §44.3 第 6 步）。
     */
    @Test
    void autoJudgementOnlyTriggersAfterSkillDamageAction() {
        World world = newWorld();
        String playerToken = createUserAndLogin("it_bt_trigger_p_" + suffix, Roles.PLAYER);
        Mixed mixed = newMixedBattle(world, playerToken, 155);
        setCharacter(mixed.npcCharacter(), 1, 0, 0, 0, 0, 0, 10, 10, 0);
        setCharacter(mixed.playerCharacter(), 1, 0, 0, 0, 0, 0, 0, 10, 0);
        // 玩家方已在战者全部不可战斗（前置状态用夹具造）
        jdbc.update("update public.t_campaign_character set combat_status = ? where campaign_character_id = ?",
                CombatStatuses.UNFIGHTABLE, mixed.playerCc());
        place(mixed.npcCharacter(), world.mapId(), 0, 0);
        setCell(world.mapId(), 0, 1, 1, 1);

        assertThat(move(world, mixed.battleId(), mixed.npcCc(), 0, 1).getStatusCode())
                .as("MOVE 不是判定触发点，正常执行").isEqualTo(HttpStatus.OK);
        assertThat(detailOf(mixed.battleId(), world.token()).get("status"))
                .as("只有 MOVE 时不自动判").isEqualTo("ONGOING");

        data(attack(world.token(), mixed.battleId(), mixed.npcCc(), mixed.playerCc(), mixed.skillId()));
        Map<String, Object> detail = detailOf(mixed.battleId(), world.token());
        assertThat(detail.get("status")).as("一次伤害行动（这里是 SKILL_DAMAGE）结算后触发判定")
                .isEqualTo("FINISHED");
        assertThat(detail.get("result")).isEqualTo("NPC_WIN");
    }

    // ==================== ：结束战斗（可选 result + 经验） ====================

    /** `finish` 无 body → `ABORTED`：`status = FINISHED`、`expAwards` 空数组、**不结算经验**。 */
    @Test
    void finishWithoutBodyAbortsAndSkipsExperience() {
        World world = newWorld();
        Duel duel = newDuel(world, 161);
        setCharacter(duel.actorCharacter(), 2, 0, 0, 0, 0, 0, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 2, 0, 0, 0, 0, 0, 10, 10, 0);

        Map<String, Object> finished = data(finish(world.token(), duel.battleId(), null));
        assertThat(finished.get("status")).isEqualTo("FINISHED");
        assertThat(finished.get("result")).as("缺省 → ABORTED").isEqualTo("ABORTED");
        assertThat(finished.get("endedAt")).isNotNull();
        assertThat(expAwardsOf(finished)).as("ABORTED 不结算").isEmpty();
        assertThat(expOf(duel.actorCharacter())).isNull();
        assertThat(logCount("BATTLE_EXP_GRANT", duel.actorCharacter())).isZero();

        // 空 body `{}` 同样是缺省 → ABORTED
        Duel second = newDuel(world, 162);
        Map<String, Object> emptyBody = data(finish(world.token(), second.battleId(), new HashMap<>()));
        assertThat(emptyBody.get("result")).isEqualTo("ABORTED");
        assertThat(expAwardsOf(emptyBody)).isEmpty();
    }

    /** `result` ∈ 四值以外 → `40000`，且**不得改状态**（战斗仍进行中）。 */
    @Test
    void finishRejectsInvalidResultAndKeepsBattleOngoing() {
        World world = newWorld();
        Duel duel = newDuel(world, 163);

        assertCode(finish(world.token(), duel.battleId(), body("result", "WIN")),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(finish(world.token(), duel.battleId(), body("result", 123)),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        Map<String, Object> detail = detailOf(duel.battleId(), world.token());
        assertThat(detail.get("status")).as("非法 result 不得结束战斗").isEqualTo("ONGOING");
        assertThat(detail.get("result")).isNull();

        Map<String, Object> finished = data(finish(world.token(), duel.battleId(), body("result", "DRAW")));
        assertThat(finished.get("result")).isEqualTo("DRAW");
    }

    /** 一场战斗只能结束一次：带 body 的第二次 `finish` → `40917`（§38.7 只自动结算一次）。 */
    @Test
    void secondFinishIsRejected() {
        World world = newWorld();
        Duel duel = newDuel(world, 164);
        data(finish(world.token(), duel.battleId(), body("result", "DRAW")));
        assertCode(finish(world.token(), duel.battleId(), body("result", "DRAW")),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_ENDED);
    }

    /** 平局经验：双方各 `10 + clamp(对手方平均等级 − 本人等级, ±5)`；`expAwards` / 日志全字段。 */
    @Test
    void finishWithDrawSettlesExperienceWithLevelDifferenceClamp() {
        World world = newWorld();
        String playerToken = createUserAndLogin("it_bt_draw_p_" + suffix, Roles.PLAYER);
        String npcCharacter = newNpcCard(world.token(), "平局 NPC");
        String playerCharacter = newPlayerCard(playerToken, "平局玩家");
        String npcCc = campaignCharacter(world.campaignId(), npcCharacter, "ACTIVE");
        String playerCc = campaignCharacter(world.campaignId(), playerCharacter, "ACTIVE");
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), 165);
        addParticipant(world.token(), battleId, npcCc);
        addParticipant(world.token(), battleId, playerCc);
        setCharacter(npcCharacter, 1, 0, 0, 0, 0, 0, 10, 10, 0);
        setCharacter(playerCharacter, 9, 0, 0, 0, 0, 0, 10, 10, 0);

        Map<String, Object> finished = data(finish(world.token(), battleId, body("result", "DRAW")));
        assertThat(finished.get("result")).isEqualTo("DRAW");
        List<Map<String, Object>> awards = expAwardsOf(finished);
        assertThat(awards).hasSize(2);
        Map<String, Object> npcAward = awardOf(awards, npcCc);
        Map<String, Object> playerAward = awardOf(awards, playerCc);
        assertThat(npcAward.get("expAwarded")).as("10 + clamp(9 − 1, ±5) = 15").isEqualTo(15);
        assertThat(playerAward.get("expAwarded")).as("10 + clamp(1 − 9, ±5) = 5").isEqualTo(5);
        assertThat(npcAward.get("campaignCharacterId")).isEqualTo(npcCc);
        assertThat(npcAward.get("characterId")).isEqualTo(npcCharacter);
        assertThat(npcAward.get("characterName")).isNotNull();
        assertThat(npcAward.get("expNow")).isEqualTo(15);
        assertThat(playerAward.get("expNow")).isEqualTo(5);
        assertThat(expOf(npcCharacter)).isEqualTo(15);
        assertThat(expOf(playerCharacter)).isEqualTo(5);
        assertThat(logCount("BATTLE_EXP_GRANT", npcCharacter)).isEqualTo(1);
    }

    /** 对手方平均等级**向下取整**：玩家方 1 级 + 2 级 → 平均 1；等级差逐人计算。 */
    @Test
    void finishPlayerWinUsesOpponentAverageLevelFloored() {
        World world = newWorld();
        String playerToken = createUserAndLogin("it_bt_avg_p_" + suffix, Roles.PLAYER);
        String npcCharacter = newNpcCard(world.token(), "平均等级 NPC");
        String lowPlayer = newPlayerCard(playerToken, "一级玩家");
        String highPlayer = newPlayerCard(playerToken, "二级玩家");
        String npcCc = campaignCharacter(world.campaignId(), npcCharacter, "ACTIVE");
        String lowCc = campaignCharacter(world.campaignId(), lowPlayer, "ACTIVE");
        String highCc = campaignCharacter(world.campaignId(), highPlayer, "ACTIVE");
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), 166);
        for (String cc : List.of(npcCc, lowCc, highCc)) {
            addParticipant(world.token(), battleId, cc);
        }
        setCharacter(npcCharacter, 1, 0, 0, 0, 0, 0, 10, 10, 0);
        setCharacter(lowPlayer, 1, 0, 0, 0, 0, 0, 10, 10, 0);
        setCharacter(highPlayer, 2, 0, 0, 0, 0, 0, 10, 10, 0);

        List<Map<String, Object>> awards = expAwardsOf(
                data(finish(world.token(), battleId, body("result", "PLAYER_WIN"))));
        assertThat(awardOf(awards, npcCc).get("expAwarded"))
                .as("负 5 + clamp(floor((1+2)/2) − 1 = 0)").isEqualTo(5);
        assertThat(awardOf(awards, lowCc).get("expAwarded"))
                .as("胜 15 + clamp(1 − 1 = 0)").isEqualTo(15);
        assertThat(awardOf(awards, highCc).get("expAwarded"))
                .as("胜 15 + clamp(1 − 2 = −1)").isEqualTo(14);
    }

    /** 显式 `result = ABORTED`（有 body）同样不结算经验。 */
    @Test
    void explicitAbortedResultSkipsExperience() {
        World world = newWorld();
        Duel duel = newDuel(world, 167);
        setCharacter(duel.actorCharacter(), 1, 0, 0, 0, 0, 0, 10, 10, 0);
        Map<String, Object> finished = data(finish(world.token(), duel.battleId(), body("result", "ABORTED")));
        assertThat(finished.get("result")).isEqualTo("ABORTED");
        assertThat(expAwardsOf(finished)).isEmpty();
        assertThat(expOf(duel.actorCharacter())).isNull();
    }

    // ==================== ：恢复可战斗 / 经验补发（战役角色卡侧） ====================

    /**
     * 恢复可战斗：`combat_status = FIGHTABLE`、生命值 `≤ 0`（含 NULL）置 1、
     * 写 `BATTLE_COMBAT_RESTORE` 日志（`target_type = CAMPAIGN_CHARACTER`）；幂等。
     */
    @Test
    void restoreCombatSetsFightableAndFloorsHealthWithLog() {
        World world = newWorld();
        Duel duel = newDuel(world, 171);
        setCharacter(duel.actorCharacter(), 1, 5, 0, 0, 5, 5, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 5, 10, 0);
        data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(combatStatusOf(duel.targetCc())).isEqualTo(CombatStatuses.UNFIGHTABLE);
        assertThat(healthOf(duel.targetCharacter())).isEqualTo(0);

        Map<String, Object> restored = data(restoreCombat(world.token(), world.campaignId(), duel.targetCc()));
        assertThat(restored.get("campaignCharacterId")).isEqualTo(duel.targetCc());
        assertThat(restored.get("combatStatus")).as("恢复可战斗").isEqualTo(CombatStatuses.FIGHTABLE);
        assertThat(healthOf(duel.targetCharacter())).as("生命 ≤ 0 → 置 1").isEqualTo(1);
        assertThat(logCount("BATTLE_COMBAT_RESTORE", duel.targetCc())).isEqualTo(1);
        assertThat(lastLogDetail("BATTLE_COMBAT_RESTORE", duel.targetCc()))
                .contains("\"healthBefore\":0").contains("\"healthAfter\":1");
        assertThat(jdbc.queryForObject("select target_type from public.t_operation_log"
                        + " where action_type = ? and target_id = ?", String.class,
                        "BATTLE_COMBAT_RESTORE", duel.targetCc()))
                .as("契约 §38.3 明写 target_type = CAMPAIGN_CHARACTER").isEqualTo("CAMPAIGN_CHARACTER");

        // 幂等：再调 200、状态与血量不再变
        Map<String, Object> again = data(restoreCombat(world.token(), world.campaignId(), duel.targetCc()));
        assertThat(again.get("combatStatus")).isEqualTo(CombatStatuses.FIGHTABLE);
        assertThat(healthOf(duel.targetCharacter())).isEqualTo(1);

        // 负生命值同样置 1
        jdbc.update("update public.t_character set health_point = -3 where character_id = ?", duel.targetCharacter());
        jdbc.update("update public.t_campaign_character set combat_status = ? where campaign_character_id = ?",
                CombatStatuses.UNFIGHTABLE, duel.targetCc());
        data(restoreCombat(world.token(), world.campaignId(), duel.targetCc()));
        assertThat(healthOf(duel.targetCharacter())).isEqualTo(1);
    }

    /** 恢复可战斗的归属校验：别的店家 `40302`、玩家 `40300`、匿名 `401`、别战役角色卡 `40414`、无战役 `40411`。 */
    @Test
    void restoreCombatRequiresCampaignShopAndCampaignCharacter() {
        World world = newWorld();
        Duel duel = newDuel(world, 172);

        String otherShop = createShopAndLogin("it_bt_restore_s_" + suffix);
        assertCode(restoreCombat(otherShop, world.campaignId(), duel.actorCc()),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        String player = createUserAndLogin("it_bt_restore_p_" + suffix, Roles.PLAYER);
        assertCode(restoreCombat(player, world.campaignId(), duel.actorCc()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertCode(restoreCombat(null, world.campaignId(), duel.actorCc()),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);

        World other = newWorldFor(world.token(), 3, 3);
        String foreignCc = campaignCharacter(other.campaignId(),
                newNpcCard(world.token(), "外团角色"), "ACTIVE");
        assertCode(restoreCombat(world.token(), world.campaignId(), foreignCc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
        assertCode(restoreCombat(world.token(), "no_such_campaign_" + suffix, duel.actorCc()),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
    }

    /** 恢复可战斗只判「属于本战役」：**已停用的战役角色卡行**同样可以恢复（Lead 裁定）。 */
    @Test
    void restoreCombatWorksForInactiveCampaignCharacterRow() {
        World world = newWorld();
        Duel duel = newDuel(world, 173);
        jdbc.update("update public.t_campaign_character set status = ?, combat_status = ?"
                        + " where campaign_character_id = ?",
                "INACTIVE", CombatStatuses.UNFIGHTABLE, duel.targetCc());

        Map<String, Object> restored = data(restoreCombat(world.token(), world.campaignId(), duel.targetCc()));
        assertThat(restored.get("combatStatus")).isEqualTo(CombatStatuses.FIGHTABLE);
        assertThat(restored.get("status")).as("恢复可战斗不改动战役角色卡自身的在用 / 停用状态").isEqualTo("INACTIVE");
    }

    /**
     * 经验补发（契约 §45.6 收紧）：**只加不减**，`exp = expBefore + amount`（不再 `max(0)` 夹取）；
     * `expAwarded` 恒等于请求的 `amount`；写 `CHAR_EXP_ADJUST` 日志，detail 追加两轨升级前后等级；
     * 负数 → `40000`，且经验一个字不改（旧口径「扣到 0」已按 §45.6 撤销）。
     */
    @Test
    void expAdjustAddsOnlyAndWritesAuditLog() {
        World world = newWorld();
        Duel duel = newDuel(world, 174);
        jdbc.update("update public.t_character set exp = 10 where character_id = ?", duel.actorCharacter());

        Map<String, Object> adjusted = data(adjustExp(world.token(), world.campaignId(), duel.actorCc(), 5, "补发奖励"));
        assertThat(adjusted.get("campaignCharacterId")).isEqualTo(duel.actorCc());
        assertThat(adjusted.get("characterId")).isEqualTo(duel.actorCharacter());
        assertThat(adjusted.get("characterName")).isNotNull();
        assertThat(adjusted.get("expAwarded")).as("§45.6：恒等于请求的 amount").isEqualTo(5);
        assertThat(adjusted.get("expNow")).isEqualTo(15);
        assertThat(adjusted.get("levelAfter")).as("15 经验不够升 2 级（门槛 100）").isEqualTo(1);
        assertThat(adjusted.get("levelsGained")).isEqualTo(0);
        assertThat(adjusted.get("professionLevelAfter")).as("无职业").isNull();
        assertThat(adjusted.get("professionLevelsGained")).as("无职业").isNull();
        assertThat(expOf(duel.actorCharacter())).isEqualTo(15);
        assertThat(logCount("CHAR_EXP_ADJUST", duel.actorCc())).isEqualTo(1);
        assertThat(lastLogDetail("CHAR_EXP_ADJUST", duel.actorCc()))
                .contains("\"amount\":5")
                .contains("\"reason\":\"补发奖励\"")
                .contains("\"expBefore\":10")
                .contains("\"expAfter\":15")
                .contains("\"levelBefore\":1")
                .contains("\"levelAfter\":1");

        // （契约 §45.6）：负数不再扣经验 → 40000，且经验一个字不改
        assertCode(adjustExp(world.token(), world.campaignId(), duel.actorCc(), -100, "扣回"),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(expOf(duel.actorCharacter())).as("被拒的负数补发不改经验").isEqualTo(15);
        assertThat(logCount("CHAR_EXP_ADJUST", duel.actorCc())).as("被拒的补发不写日志").isEqualTo(1);

        // exp 未初始化（NULL）按 0 读
        jdbc.update("update public.t_character set exp = null where character_id = ?", duel.actorCharacter());
        Map<String, Object> fromNull = data(adjustExp(world.token(), world.campaignId(), duel.actorCc(), 7, null));
        assertThat(fromNull.get("expAwarded")).isEqualTo(7);
        assertThat(fromNull.get("expNow")).isEqualTo(7);
    }

    /** 经验补发的校验：`amount` 缺失 / 非整数 / **0 / 负数** → `40000`；别战役角色卡 `40414`；权限矩阵。 */
    @Test
    void expAdjustRejectsInvalidAmountAndForeignTarget() {
        World world = newWorld();
        Duel duel = newDuel(world, 175);

        assertCode(adjustExp(world.token(), world.campaignId(), duel.actorCc(), null, null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(adjustExp(world.token(), world.campaignId(), duel.actorCc(), 0, null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // 契约 §45.6：负数不再合法（旧口径「可为负、夹到 0」已撤销）
        assertCode(adjustExp(world.token(), world.campaignId(), duel.actorCc(), -1, null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(adjustExp(world.token(), world.campaignId(), duel.actorCc(), "abc", null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(adjustExp(world.token(), world.campaignId(), duel.actorCc(), 1.5, null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        World other = newWorldFor(world.token(), 3, 3);
        String foreignCc = campaignCharacter(other.campaignId(),
                newNpcCard(world.token(), "外团补发角色"), "ACTIVE");
        assertCode(adjustExp(world.token(), world.campaignId(), foreignCc, 1, null),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);

        String otherShop = createShopAndLogin("it_bt_exp_s_" + suffix);
        assertCode(adjustExp(otherShop, world.campaignId(), duel.actorCc(), 1, null),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        String player = createUserAndLogin("it_bt_exp_p_" + suffix, Roles.PLAYER);
        assertCode(adjustExp(player, world.campaignId(), duel.actorCc(), 1, null),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
    }

    // ==================== ：有效属性扩四路（天赋 / 被动技能 / 物品 / 增益） ====================

    /**
     * 天赋 + 被动技能参与**先手 / 命中 / 伤害**；主动技能装配后**不并入**（§40.4 第 2–4、7 条）。
     *
     * 构造：行动者敏捷 5 / 力量 1 / 魅力 20；目标敏捷 6 / 力量 0。
     * - 初始敏捷 6 > 5 → 目标先手；
     * - 授予天赋「敏捷 +2」→ 行动者有效敏捷 7 > 6 → **反超**（天赋进先手比较）；
     * - 装配被动技能「精神 +3」→ 命中 / 伤害读它；
     * - 再装配主动技能「精神 +10」→ **不得计入**（否则伤害会多 10）。
     *
     * 命中值刻意 > 20（骰面上限）保证必中，伤害期望值由本用例按 §3.5 公式自己算，不抄实现输出。
     */
    @Test
    void talentAndPassiveSkillFeedInitiativeHitAndDamageButActiveSkillDoesNot() {
        World world = newWorld();
        Duel duel = newDuel(world, 331);
        setCharacter(duel.actorCharacter(), 1, 1, 0, 0, 5, 20, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 6, 0, 100000, 10, 0);

        assertThat(dataList(post("/api/battles/" + duel.battleId() + "/initiative", null, world.token()))
                .stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("基础敏捷 5 < 6 → 目标先手").containsExactly(duel.targetCc(), duel.actorCc());

        // 天赋「敏捷 +2」：有效敏捷 5+2 = 7 > 6 → 反超（只改有效属性，不改基础列）
        String talentId = newTalent("先手天赋");
        addTalentAttr(talentId, "AGILITY", 2);
        grantTalentRow(duel.actorCharacter(), talentId);
        assertThat(dataList(post("/api/battles/" + duel.battleId() + "/initiative", null, world.token()))
                .stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("天赋 +2 敏捷 → 有效敏捷 7 > 6，反超").containsExactly(duel.actorCc(), duel.targetCc());

        // 被动技能「精神 +3」：装配即生效
        String passiveId = newTypedSkill("被动精神", "PASSIVE");
        addSkillAttr(passiveId, "SPIRIT", 3);
        equip(duel.actorCharacter(), passiveId);

        // 主动技能「精神 +10」：装配后**不并入**有效属性（其效果只走施放增益）
        String activeId = newTypedSkill("主动精神", "ACTIVE");
        addSkillAttr(activeId, "SPIRIT", 10);
        equip(duel.actorCharacter(), activeId);

        Map<String, Object> action =
                data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));

        // 命中 = 10 + 有效敏捷(5+2) + 力量 1 + 魅力 20 − 目标敏捷 6 = 32
        assertThat(action.get("hitValue")).as("10 + 7 + 1 + 20 − 6 = 32").isEqualTo(32);
        assertThat(action.get("isHit")).as("命中值 32 ≥ 骰面上限，必中").isEqualTo(1);
        // 伤害 = 力量 1 + 精神(0+3) − 目标体质 0 − 目标魅力 0 = 4（主动技能的 +10 不得进来）
        assertThat(action.get("damageValue")).as("力量 1 + 被动精神 3 = 4（主动技能不常驻）").isEqualTo(4);
    }

    /**
     * 本场增益是**临时**来源：当回合进战斗有效属性，`nextRound` 到期后不再参与；
     * 而角色卡有效属性端点**不含**本场增益（§40.3 末条 / §40.4 第 6 条）。
     *
     * 命中值刻意 > 20 保证必中；增益 `remaining_rounds = 1`，一次 `nextRound` 即归零。
     */
    @Test
    void battleBuffFeedsBattleEffectiveAttrsButExpiresAndStaysOutOfTheCardEndpoint() {
        World world = newWorld();
        Duel duel = newDuel(world, 332);
        setCharacter(duel.actorCharacter(), 1, 1, 0, 0, 5, 20, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 100000, 10, 0);

        Map<String, Object> before = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(before.get("hitValue")).as("10 + 5 + 1 + 20 = 36").isEqualTo(36);
        assertThat(before.get("damageValue")).as("力量 1").isEqualTo(1);

        data(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                "STRENGTH", 3, "SKILL", duel.skillId(), 1));

        Map<String, Object> withBuff = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(withBuff.get("hitValue")).as("力量 1+3 → 10 + 5 + 4 + 20 = 39").isEqualTo(39);
        assertThat(withBuff.get("damageValue")).as("力量 4").isEqualTo(4);

        // 角色卡有效属性端点不含本场增益（增益是临时来源，只在战斗公式里）
        Map<String, Object> cardView = data(get("/api/characters/" + duel.actorCharacter()
                + "/effective-attrs", world.token()));
        assertThat(((Map<?, ?>) cardView.get("effective")).get("strength"))
                .as("端点不含战斗增益：有效力量 = 基础 1（没有任何常驻来源）").isEqualTo(1);
        assertThat((List<?>) cardView.get("modifiers")).as("没有常驻来源 → 明细为空").isEmpty();

        // 到期（remaining_rounds 0）后立即不再参与
        data(nextRound(world.token(), duel.battleId()));
        assertThat(jdbc.queryForObject("select remaining_rounds from public.t_battle_buff where battle_id = ?",
                Integer.class, duel.battleId())).as("回合边界递减到 0").isZero();
        Map<String, Object> expired = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(expired.get("hitValue")).as("到期后回到 36").isEqualTo(36);
        assertThat(expired.get("damageValue")).as("到期后力量回到 1").isEqualTo(1);
    }

    /**
     * **被动技能不得施放**（§40.4 第 7 条）：战斗内 `SKILL_CAST` 与战斗外 cast 端点都 → `40938`；
     * 且失败整笔回滚（不生成增益、不扣点）。主动技能仍可施放（旧行为不回归）。
     */
    @Test
    void passiveSkillCastIsRejectedWith40938WhileActiveSkillStillWorks() {
        World world = newWorld();
        Duel duel = newDuel(world, 333);
        setCharacter(duel.actorCharacter(), 1, 10, 0, 0, 10, 0, 10, 10, 10);

        String passiveId = newTypedSkill("不可施放被动", "PASSIVE");
        jdbc.update("update public.t_skill set buff_duration_rounds = ? where skill_id = ?", 2, passiveId);
        addSkillAttr(passiveId, "STRENGTH", 1);
        equip(duel.actorCharacter(), passiveId);

        assertCode(postAction(duel.battleId(), body(
                        "actionType", "SKILL_CAST",
                        "actorCampaignCharacterId", duel.actorCc(),
                        "targetCampaignCharacterId", duel.targetCc(),
                        "skillId", passiveId), world.token()),
                HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle_buff where battle_id = ?",
                Integer.class, duel.battleId())).as("被动施放失败不生成增益").isZero();
        assertThat(professionOf(duel.actorCharacter())).as("失败整笔回滚、不扣点").isEqualTo(10);

        // 战斗外施放端点同一判据 → 40938
        String passiveRowId = jdbc.queryForObject(
                "select character_skill_id from public.t_character_skill"
                        + " where character_id = ? and skill_id = ?",
                String.class, duel.actorCharacter(), passiveId);
        assertCode(post("/api/characters/" + duel.actorCharacter() + "/skills/" + passiveRowId + "/cast",
                null, world.token()),
                HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);

        // 旧行为不回归：主动技能（有持续回合 + 效果行）仍可施放并生成增益
        String activeId = newTypedSkill("仍可施放主动", "ACTIVE");
        jdbc.update("update public.t_skill set buff_duration_rounds = ? where skill_id = ?", 2, activeId);
        addSkillAttr(activeId, "STRENGTH", 1);
        equip(duel.actorCharacter(), activeId);
        Map<String, Object> cast = data(postAction(duel.battleId(), body(
                "actionType", "SKILL_CAST",
                "actorCampaignCharacterId", duel.actorCc(),
                "targetCampaignCharacterId", duel.targetCc(),
                "skillId", activeId), world.token()));
        assertThat(cast.get("actionType")).isEqualTo("SKILL_CAST");
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle_buff where battle_id = ?",
                Integer.class, duel.battleId())).as("主动技能按效果行生成增益").isEqualTo(1);
    }

    /**
     * 被动技能也参与**先手比较**（§40.4 第 3、6 条）：基础敏捷 5 < 6 → 目标先手；
     * 装配「敏捷 +1」的被动技能后有效敏捷打平 6，再按力量 3 > 0 反超（不靠基础列改写）。
     */
    @Test
    void passiveSkillFeedsInitiativeOrder() {
        World world = newWorld();
        Duel duel = newDuel(world, 334);
        setCharacter(duel.actorCharacter(), 1, 3, 0, 0, 5, 0, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 6, 0, 1000, 10, 0);

        assertThat(dataList(post("/api/battles/" + duel.battleId() + "/initiative", null, world.token()))
                .stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("基础敏捷 5 < 6 → 目标先手").containsExactly(duel.targetCc(), duel.actorCc());

        String passiveId = newTypedSkill("先手被动", "PASSIVE");
        addSkillAttr(passiveId, "AGILITY", 1);
        equip(duel.actorCharacter(), passiveId);
        assertThat(dataList(post("/api/battles/" + duel.battleId() + "/initiative", null, world.token()))
                .stream().map(row -> row.get("campaignCharacterId").toString()).toList())
                .as("被动 +1 敏捷 → 有效敏捷打平 6，再按力量 3 > 0 反超")
                .containsExactly(duel.actorCc(), duel.targetCc());
    }

    /**
     * 天赋行失效 / 被动技能拆下后，**下一次战斗计算立即不再计入**（§40.4 第 8 条，无缓存）：
     * 命中值从 41 回到 36、伤害从 10 回到 1。
     */
    @Test
    void talentInvalidAndPassiveUnequippedDropOutOfBattleImmediately() {
        World world = newWorld();
        Duel duel = newDuel(world, 335);
        setCharacter(duel.actorCharacter(), 1, 1, 0, 0, 5, 20, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 100000, 10, 0);

        String talentId = newTalent("失效天赋");
        addTalentAttr(talentId, "STRENGTH", 5);
        grantTalentRow(duel.actorCharacter(), talentId);
        String passiveId = newTypedSkill("被拆被动", "PASSIVE");
        addSkillAttr(passiveId, "SPIRIT", 4);
        equip(duel.actorCharacter(), passiveId);

        Map<String, Object> withSources =
                data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(withSources.get("hitValue")).as("10 + 5 + (1+5) + 20 = 41").isEqualTo(41);
        assertThat(withSources.get("damageValue")).as("(1+5) + 4 = 10").isEqualTo(10);

        // 前置状态变化：天赋行失效、技能行拆下（本批没有从这份战斗夹具里走接口的必要）
        jdbc.update("update public.t_character_talent set status = ? where character_id = ? and talent_id = ?",
                "INVALID", duel.actorCharacter(), talentId);
        jdbc.update("update public.t_character_skill set status = ? where character_id = ? and skill_id = ?",
                "UNEQUIPPED", duel.actorCharacter(), passiveId);

        Map<String, Object> withoutSources =
                data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(withoutSources.get("hitValue")).as("失效后 10 + 5 + 1 + 20 = 36").isEqualTo(36);
        assertThat(withoutSources.get("damageValue")).as("失效后只剩力量 1").isEqualTo(1);
    }

    /** 被动技能的**定义停用**后也不再计入战斗有效属性（§40.4 第 3 条要求定义启用）。 */
    @Test
    void disabledPassiveSkillDefinitionDropsOutOfBattleEffectiveAttrs() {
        World world = newWorld();
        Duel duel = newDuel(world, 336);
        setCharacter(duel.actorCharacter(), 1, 1, 0, 0, 5, 20, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 100000, 10, 0);

        String passiveId = newTypedSkill("将被停用的被动", "PASSIVE");
        addSkillAttr(passiveId, "SPIRIT", 4);
        equip(duel.actorCharacter(), passiveId);
        assertThat(data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()))
                .get("damageValue")).as("力量 1 + 精神(0+4) = 5").isEqualTo(5);

        jdbc.update("update public.t_skill set status = ? where skill_id = ?", "DISABLED", passiveId);
        assertThat(data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()))
                .get("damageValue")).as("定义停用 → 只剩力量 1").isEqualTo(1);
    }

    /**
     * 四路同时起作用（§40.4 第 5、6 条）：基础 1 ＋ 天赋 2 ＋ 被动 3 ＋ 物品 4 ＝ 力量 10，
     * 再叠本场增益 1 → 11；增益到期后回到 10。命中 / 伤害都按有效属性算。
     */
    @Test
    void talentPassiveItemAndBuffStackInOneBattleFormula() {
        World world = newWorld();
        Duel duel = newDuel(world, 337);
        setCharacter(duel.actorCharacter(), 1, 1, 0, 0, 5, 20, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 100000, 10, 0);

        String talentId = newTalent("叠加力量天赋");
        addTalentAttr(talentId, "STRENGTH", 2);
        grantTalentRow(duel.actorCharacter(), talentId);
        String passiveId = newTypedSkill("叠加精神被动", "PASSIVE");
        addSkillAttr(passiveId, "SPIRIT", 3);
        equip(duel.actorCharacter(), passiveId);
        String itemId = newItem("叠加力量武器", "ENABLED");
        addItemAttr(itemId, "STRENGTH", 4, "ENABLED");
        addCharacterItem(duel.actorCharacter(), itemId, "LEFT_HAND", "HELD");
        data(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                "STRENGTH", 1, "SKILL", duel.skillId(), 1));

        Map<String, Object> buffed = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        // 有效力量 = 1 + 2 + 4 + 1(增益) = 8；有效精神 = 3
        assertThat(buffed.get("hitValue")).as("10 + 敏捷5 + 力量8 + 魅力20 = 43").isEqualTo(43);
        assertThat(buffed.get("damageValue")).as("力量 8 + 精神 3 = 11").isEqualTo(11);

        data(nextRound(world.token(), duel.battleId()));   // 增益 remaining 1 → 0
        Map<String, Object> expired = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(expired.get("hitValue")).as("增益到期：10 + 5 + 力量7 + 20 = 42").isEqualTo(42);
        assertThat(expired.get("damageValue")).as("增益到期：7 + 3 = 10").isEqualTo(10);
    }

    // ==================== ：跨战斗角色状态（D56 / 契约 §41） ====================

    /**
     * §41.4 第 2、3 条：角色状态并入**战斗有效属性**，且随**战役回合**（`rounds/next` 现语义）递减、到期（EXPIRED）
     * 后立即不再参与；到期行保留。
     */
    @Test
    void characterStateFeedsBattleEffectiveAttrsAndExpiresOnNextRound() {
        World world = newWorld();
        Duel duel = newDuel(world, 3401);
        setCharacter(duel.actorCharacter(), 1, 1, 0, 0, 5, 20, 10, 10, 0);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 100000, 10, 0);
        String stateSkill = newTypedSkill("跨战斗状态来源", "ACTIVE");
        insertCharacterState(duel.actorCharacter(), "STRENGTH", 2, 2, "ACTIVE", stateSkill);

        Map<String, Object> first = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(first.get("hitValue")).as("力量 1 + 状态 2 → 10 + 5 + 3 + 20 = 38").isEqualTo(38);
        assertThat(first.get("damageValue")).as("有效力量 3").isEqualTo(3);

        data(nextRound(world.token(), duel.battleId()));
        assertThat(jdbc.queryForObject("select remaining_rounds from public.t_character_state"
                + " where character_id = ?", Integer.class, duel.actorCharacter())).isEqualTo(1);
        Map<String, Object> still = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(still.get("hitValue")).as("剩余 1 回合仍生效").isEqualTo(38);

        data(nextRound(world.token(), duel.battleId()));
        assertThat(jdbc.queryForObject("select status from public.t_character_state"
                        + " where character_id = ?", String.class, duel.actorCharacter()))
                .as("减到 0 → EXPIRED、行保留").isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("select remaining_rounds from public.t_character_state"
                + " where character_id = ?", Integer.class, duel.actorCharacter())).isZero();
        Map<String, Object> expired = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(expired.get("hitValue")).as("到期后回到 36").isEqualTo(36);
        assertThat(expired.get("damageValue")).as("到期后力量回到 1").isEqualTo(1);
    }

    /**
     * §41.4 第 2、5 条：角色状态与**战斗增益**并存（两套来源都叠加、不封顶）；
     * 战斗内 `SKILL_CAST` 只写 `T_BATTLE_BUFF`，**不写角色状态**。
     */
    @Test
    void characterStateStacksWithBattleBuffAndBattleCastWritesBuffOnly() {
        World world = newWorld();
        Duel duel = newDuel(world, 3402);
        setCharacter(duel.actorCharacter(), 1, 1, 0, 0, 5, 20, 10, 10, 10);
        setCharacter(duel.targetCharacter(), 1, 0, 0, 0, 0, 0, 100000, 10, 0);
        String stateSkill = newTypedSkill("叠加来源状态", "ACTIVE");
        insertCharacterState(duel.actorCharacter(), "STRENGTH", 2, 2, "ACTIVE", stateSkill);
        data(applyBuff(world.token(), duel.battleId(), duel.actorCc(),
                "STRENGTH", 3, "SKILL", duel.skillId(), 2));

        Map<String, Object> both = data(attack(world, duel, duel.actorCc(), duel.targetCc(), duel.skillId()));
        assertThat(both.get("hitValue")).as("力量 1 + 状态 2 + 增益 3 = 6 → 41").isEqualTo(41);
        assertThat(both.get("damageValue")).as("有效力量 6").isEqualTo(6);

        String castSkill = newTypedSkill("战斗内施放主动", "ACTIVE");
        jdbc.update("update public.t_skill set buff_duration_rounds = ? where skill_id = ?", 2, castSkill);
        addSkillAttr(castSkill, "AGILITY", 1);
        equip(duel.actorCharacter(), castSkill);
        data(postAction(duel.battleId(), body(
                "actionType", "SKILL_CAST",
                "actorCampaignCharacterId", duel.actorCc(),
                "targetCampaignCharacterId", duel.targetCc(),
                "skillId", castSkill), world.token()));
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle_buff"
                        + " where battle_id = ? and source_id = ?", Integer.class,
                duel.battleId(), castSkill)).as("战斗内写战斗增益").isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from public.t_character_state"
                        + " where character_id = ? and source_id = ?", Integer.class,
                duel.actorCharacter(), castSkill)).as("战斗内施放不写角色状态").isZero();
    }

    // ==================== 夹具 ====================

    /** 一套"店家 + 已发布且已上架的剧本 + 战役 + n×m 地图"。 */
    private record World(String token, String campaignId, String mapId) {
    }

    /**
     * 一场最小战斗：两个参战者 + 一个「行动者已装配」的技能。
     *
     * 两个参战者的角色卡分别记在 {@code actorCharacter} / {@code targetCharacter} 上，
     * 战役角色卡 id 记在 {@code actorCc} / {@code targetCc} 上（公式类用例要按 id 写属性 / 位置）。
     */
    private record Duel(String battleId, String actorCc, String targetCc,
                        String actorCharacter, String targetCharacter, String skillId) {
    }

    private World newWorld() {
        return newWorldFor(createShopAndLogin("it_bt_shop_" + suffix), 3, 3);
    }

    private World newWorldFor(String token, int rows, int cols) {
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "战斗剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        // （契约 §34.2 第 1 行）：章节先发布，剧本才能发布（否则 40930）
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "战斗团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "战斗地图_" + UUID.randomUUID(),
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        return new World(token, campaignId, mapId);
    }

    private Duel newDuel(World world, int seed) {
        String actorCharacter = newNpcCard(world.token(), "战斗者甲");
        String targetCharacter = newNpcCard(world.token(), "战斗者乙");
        // （批次 95 / 契约 §88.2）本批起角色数值空值一律按 0 → 空生命即鬼魂态（除结束回合外不能行动），
        // 空体力也走不动。给「不关心公式」的用例一份可行动基线；关心公式的用例随后用 setCharacter 覆盖。
        setCharacter(actorCharacter, 1, 0, 0, 0, 0, 0, 10, 10, 0);
        setCharacter(targetCharacter, 1, 0, 0, 0, 0, 0, 10, 10, 0);
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter, "ACTIVE");
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter, "ACTIVE");
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), seed);
        addParticipant(world.token(), battleId, actorCc);
        addParticipant(world.token(), battleId, targetCc);
        String skillId = newSkill("测试技能");
        equip(actorCharacter, skillId);
        return new Duel(battleId, actorCc, targetCc, actorCharacter, targetCharacter, skillId);
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters",
                body("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    /** 建玩家角色卡（的自动判定 / 经验用例需要 `CHARACTER_KIND = PLAYER` 的一方）。 */
    private String newPlayerCard(String token, String name) {
        return data(post("/api/characters",
                body("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    /** 把玩家拉进战役（在团成员才能读战斗 / 增益）。 */
    private void joinCampaign(World world, String memberToken) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/members",
                body("userId", userIdOf(memberToken)), world.token());
        assertThat(resp.getStatusCode()).as("拉人进战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String newSkill(String name) {
        return newSkill(name, "ENABLED");
    }

    private String newSkill(String name, String status) {
        String skillId = newId("s");
        jdbc.update("insert into public.t_skill (skill_id, skill_name, status, created_at, updated_at)"
                + " values (?, ?, ?, ?, ?)", skillId, name + "_" + suffix, status,
                LocalDateTime.now(), LocalDateTime.now());
        return skillId;
    }

    /** 物品定义（有效属性夹具：直接落库造前置状态，物品写接口由 ItemDefinitionFlowTest 覆盖）。 */
    private String newItem(String name, String status) {
        String itemId = newId("it");
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                itemId, name + "_" + suffix, "WEAPON", status, LocalDateTime.now(), LocalDateTime.now());
        return itemId;
    }

    private void addItemAttr(String itemId, String attrCode, int value, String status) {
        jdbc.update("insert into public.t_attr_value"
                        + " (attr_value_id, owner_type, owner_id, attr_code, num_value, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("av"), "ITEM", itemId, attrCode, value, status,
                LocalDateTime.now(), LocalDateTime.now());
    }

    /** 角色物品行：`equipSlot = null` = 散放；`status` 取字典 `HOLD_STATUS`（HELD / REMOVED）。 */
    private void addCharacterItem(String characterId, String itemId, String equipSlot, String status) {
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, equip_slot, quantity, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("ci"), characterId, itemId, equipSlot, 1, status,
                LocalDateTime.now(), LocalDateTime.now());
    }

    /** 一套「NPC 一方 + 玩家一方」的战斗（自动判定 / 经验用例的夹具）。 */
    private record Mixed(String battleId, String npcCc, String playerCc,
                         String npcCharacter, String playerCharacter, String skillId) {
    }

    private Mixed newMixedBattle(World world, String playerToken, int seed) {
        String npcCharacter = newNpcCard(world.token(), "混战 NPC");
        String playerCharacter = newPlayerCard(playerToken, "混战玩家");
        String npcCc = campaignCharacter(world.campaignId(), npcCharacter, "ACTIVE");
        String playerCc = campaignCharacter(world.campaignId(), playerCharacter, "ACTIVE");
        String battleId = startBattle(world.token(), world.campaignId(), world.mapId(), seed);
        addParticipant(world.token(), battleId, npcCc);
        addParticipant(world.token(), battleId, playerCc);
        String skillId = newSkill("混战技能");
        equip(npcCharacter, skillId);
        return new Mixed(battleId, npcCc, playerCc, npcCharacter, playerCharacter, skillId);
    }

    private void equip(String characterId, String skillId) {
        jdbc.update("insert into public.t_character_skill"
                + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                + " values (?, ?, ?, ?, ?, ?)",
                newId("cs"), characterId, skillId, "EQUIPPED", LocalDateTime.now(), LocalDateTime.now());
    }

    /**
     * 战役角色卡（`T_CAMPAIGN_CHARACTER`）。**直接落库是有意的**：本批没有"把角色卡放进战役"的
     * 写接口（属玩家侧的后续批次），夹具造的是前置状态。
     *
     * 第三个参数是 `CAMPAIGN_CHARACTER_STATUS`（在用 / 已停用）；`combat_status` 一律从
     * 「可战斗」起步——「不可战斗」由被测的战斗结算去写。
     */
    private String campaignCharacter(String campaignId, String characterId, String campaignCharacterStatus) {
        String id = newId("cc");
        jdbc.update("insert into public.t_campaign_character"
                + " (campaign_character_id, campaign_id, character_id, status, combat_status, created_at, updated_at)"
                + " values (?, ?, ?, ?, ?, ?, ?)",
                id, campaignId, characterId, campaignCharacterStatus, CombatStatuses.FIGHTABLE,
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

    private void place(String characterId, String mapId, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo, "ON_MAP",
                LocalDateTime.now(), LocalDateTime.now());
    }

    private String cellId(String mapId, int rowNo, int colNo) {
        return jdbc.queryForObject("select map_cell_id from public.t_map_cell"
                + " where map_id = ? and row_no = ? and col_no = ?", String.class, mapId, rowNo, colNo);
    }

    private void setCell(String mapId, int rowNo, int colNo, int passable, int moveCost) {
        jdbc.update("update public.t_map_cell set passable = ?, move_cost = ?"
                + " where map_id = ? and row_no = ? and col_no = ?", passable, moveCost, mapId, rowNo, colNo);
    }

    /** 格子加成（`T_ATTR_VALUE`，校验第 36 条）。 */
    private void setCellAttr(String ownerType, String ownerId, String attrCode, int value) {
        jdbc.update("insert into public.t_attr_value"
                        + " (attr_value_id, owner_type, owner_id, attr_code, num_value, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("av"), ownerType, ownerId, attrCode, value, "ENABLED",
                LocalDateTime.now(), LocalDateTime.now());
    }

    // ---------- ：天赋 / 被动技能的有效属性夹具 ----------

    /**
     * 天赋定义（夹具）：定义走**直接落库**（本批的写接口由 `TalentFlowTest` / 契约 §36 覆盖），
     * 造的是「已启用、带效果」的前置状态；被断言的始终是战斗公式与有效属性端点的读数。
     */
    private String newTalent(String name) {
        String talentId = newId("tal");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_talent"
                        + " (talent_id, talent_name, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?)",
                talentId, name + "_" + suffix, "ENABLED", now, now);
        return talentId;
    }

    /** 天赋定义的效果行（`T_ATTR_VALUE`，`owner_type = TALENT`）。 */
    private void addTalentAttr(String talentId, String attrCode, int value) {
        addOwnerAttr("TALENT", talentId, attrCode, value);
    }

    /** 角色天赋行：`EFFECTIVE`（生效）。 */
    private void grantTalentRow(String characterId, String talentId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_talent"
                        + " (character_talent_id, character_id, talent_id, source_type, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                newId("ct"), characterId, talentId, "MANUAL", "EFFECTIVE", now, now);
    }

    /** 技能定义（带 `skill_type`；需要区分 PASSIVE / ACTIVE）。 */
    private String newTypedSkill(String name, String skillType) {
        String skillId = newId("s");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill"
                        + " (skill_id, skill_name, skill_type, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                skillId, name + "_" + suffix, skillType, "ENABLED", now, now);
        return skillId;
    }

    /** 技能定义的效果行（`T_ATTR_VALUE`，`owner_type = SKILL`）。 */
    private void addSkillAttr(String skillId, String attrCode, int value) {
        addOwnerAttr("SKILL", skillId, attrCode, value);
    }

    /**
     * 角色状态行（契约 §41.2）：直接落库造「跨战斗状态已存在」的前置状态；
     * 被断言的始终是战斗有效属性与**战役回合**（`rounds/next` 现语义）递减的结果。
     */
    private void insertCharacterState(String characterId, String attrCode, int modifierValue,
                                      int remainingRounds, String status, String sourceId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_state"
                        + " (state_id, character_id, attr_code, modifier_value, source_type, source_id,"
                        + " remaining_rounds, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                newId("st"), characterId, attrCode, modifierValue, "SKILL", sourceId,
                remainingRounds, status, now, now);
    }

    private void addOwnerAttr(String ownerType, String ownerId, String attrCode, int value) {
        jdbc.update("insert into public.t_attr_value"
                        + " (attr_value_id, owner_type, owner_id, attr_code, num_value, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("av"), ownerType, ownerId, attrCode, value, "ENABLED",
                LocalDateTime.now(), LocalDateTime.now());
    }

    private String characterOf(String campaignCharacterId) {
        return jdbc.queryForObject("select character_id from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    /** 从战斗详情里取一个参战者（派生字段用例用）。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> participantOf(String battleId, String campaignCharacterId, String token) {
        Map<String, Object> detail = data(get("/api/battles/" + battleId, token));
        return ((List<Map<String, Object>>) detail.get("participants")).stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow(() -> new AssertionError("参战名单里没有 " + campaignCharacterId));
    }

    private String startBattle(String token, String campaignId, String mapId, Integer seed) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/battles",
                body("mapId", mapId, "randomSeed", seed), token);
        assertThat(resp.getStatusCode()).as("建战斗应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("battleId").toString();
    }

    private Map<String, Object> addParticipant(String token, String battleId, String campaignCharacterId) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", campaignCharacterId), token);
        assertThat(resp.getStatusCode()).as("加参战者应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> attack(World world, Duel duel, String actorCc, String targetCc, String skillId) {
        return attack(world, duel, actorCc, targetCc, skillId, world.token());
    }

    private ResponseEntity<Map> attack(World world, Duel duel, String actorCc, String targetCc,
                                       String skillId, String token) {
        return attack(token, duel.battleId(), actorCc, targetCc, skillId);
    }

    private ResponseEntity<Map> attack(String token, String battleId, String actorCc,
                                       String targetCc, String skillId) {
        return postAction(battleId, body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId), token);
    }

    private ResponseEntity<Map> nextRound(String token, String battleId) {
        return post("/api/battles/" + battleId + "/rounds/next", null, token);
    }

    private ResponseEntity<Map> finish(String token, String battleId, Map<String, Object> body) {
        return post("/api/battles/" + battleId + "/finish", body, token);
    }

    private ResponseEntity<Map> applyBuff(String token, String battleId, String targetCampaignCharacterId,
                                          String attrCode, Object modifierValue, String sourceType,
                                          String sourceId, Object remainingRounds) {
        return post("/api/battles/" + battleId + "/buffs", body(
                "targetCampaignCharacterId", targetCampaignCharacterId,
                "attrCode", attrCode,
                "modifierValue", modifierValue,
                "sourceType", sourceType,
                "sourceId", sourceId,
                "remainingRounds", remainingRounds), token);
    }

    private ResponseEntity<Map> leave(String token, String battleId, String participantId) {
        return post("/api/battles/" + battleId + "/participants/" + participantId + "/leave", null, token);
    }

    private ResponseEntity<Map> restoreCombat(String token, String campaignId, String campaignCharacterId) {
        return post("/api/campaigns/" + campaignId + "/characters/" + campaignCharacterId + "/restore-combat",
                null, token);
    }

    private ResponseEntity<Map> adjustExp(String token, String campaignId, String campaignCharacterId,
                                          Object amount, String reason) {
        return post("/api/campaigns/" + campaignId + "/characters/" + campaignCharacterId + "/exp",
                body("amount", amount, "reason", reason), token);
    }

    private Map<String, Object> detailOf(String battleId, String token) {
        return data(get("/api/battles/" + battleId, token));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> participantsOfDetail(Map<String, Object> detailView) {
        Object participants = detailView.get("participants");
        assertThat(participants).as("战斗详情应当有 participants").isInstanceOf(List.class);
        return (List<Map<String, Object>>) participants;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> expAwardsOf(Map<String, Object> finishView) {
        Object awards = finishView.get("expAwards");
        assertThat(awards).as("finish 响应应当有 expAwards 数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) awards;
    }

    private Map<String, Object> awardOf(List<Map<String, Object>> awards, String campaignCharacterId) {
        return awards.stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("expAwards 里没有 " + campaignCharacterId));
    }

    private String participantIdOf(String battleId, String campaignCharacterId) {
        return jdbc.queryForObject("select participant_id from public.t_battle_participant"
                        + " where battle_id = ? and campaign_character_id = ?",
                String.class, battleId, campaignCharacterId);
    }

    private Integer expOf(String characterId) {
        return jdbc.queryForObject("select exp from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer healthOf(String characterId) {
        return jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer professionOf(String characterId) {
        return jdbc.queryForObject("select profession_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private String combatStatusOf(String campaignCharacterId) {
        return jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    private int logCount(String actionType, String targetId) {
        return jdbc.queryForObject("select count(*) from public.t_operation_log"
                + " where action_type = ? and target_id = ?", Integer.class, actionType, targetId);
    }

    private String lastLogDetail(String actionType, String targetId) {
        List<String> details = jdbc.queryForList("select detail from public.t_operation_log"
                        + " where action_type = ? and target_id = ? order by created_at desc, log_id desc",
                String.class, actionType, targetId);
        return details.isEmpty() ? null : details.get(0);
    }

    private ResponseEntity<Map> move(World world, Duel duel, String actorCc, int rowNo, int colNo) {
        return move(world, duel.battleId(), actorCc, rowNo, colNo);
    }

    private ResponseEntity<Map> move(World world, String battleId, String actorCc, int rowNo, int colNo) {
        return postAction(battleId, body(
                "actionType", "MOVE",
                "actorCampaignCharacterId", actorCc,
                "toRowNo", rowNo,
                "toColNo", colNo), world.token());
    }

    /** 连打 N 次技能伤害，返回每次的响应（用于骰值序列）。 */
    private List<Map<String, Object>> attackMany(String token, String battleId, String actorCc,
                                                 String targetCc, String skillId, int times) {
        List<Map<String, Object>> results = new ArrayList<>();
        for (int i = 0; i < times; i++) {
            ResponseEntity<Map> resp = postAction(battleId, body(
                    "actionType", "SKILL_DAMAGE",
                    "actorCampaignCharacterId", actorCc,
                    "targetCampaignCharacterId", targetCc,
                    "skillId", skillId), token);
            assertThat(resp.getStatusCode()).as("第 %d 次攻击应当成功：%s", i + 1, resp.getBody())
                    .isEqualTo(HttpStatus.OK);
            results.add(data(resp));
        }
        return results;
    }

    private List<Integer> hitRolls(List<Map<String, Object>> actions) {
        return actions.stream().map(action -> ((Number) action.get("hitRoll")).intValue()).toList();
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

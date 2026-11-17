package com.flyfish.prd;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.campaignbuff.MapCellBuffManager;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
 * 战役增减益的端到端测试（接口契约 §70.7 / §70.8 / §70.9；业务规则 §28 R2 / R4 / R6 / R7；）。
 *
 * 守四条判据，每条都成对做（正控 + 负控），因为最典型的坏实现是「一律放行」或「一律拒绝」：
 *
 * 1. **R2 两类效果语义**：即时结算（封顶 / 不低于 0 / 生命归零 → 不可战斗）真的写了角色卡；
 *    属性类**不落列**；
 * 2. **R4 同目标恒一份**：重复施加只刷新剩余回合、不新增行，但**即时效果每次都结算**；
 * 3. **R6 / §70.8 回合生命周期**：`advanceCampaignRound` 里**先**递减、**再** `round_no + 1`，
 *    归零的行**物理删除**；
 * 4. **R7 按战役隔离 + §70.8 物化幂等**：同一增减益在两个战役里是两行、互不影响；
 *    物化重复调用不多出行、也不重置剩余回合。
 *
 * ## 回合推进走哪条路（夹具的关键决定）
 *
 * 「战役回合推进」没有独立端点——它是「全员 `END_TURN` 后自动推进」与
 * `POST /api/battles/{battleId}/rounds/next` 两条路的**共同落点**（契约 §58：
 * 回合引擎只剩战役层一份）。造「全员结束回合」这个前置要建战斗 / 加参战者 / 结算先手 /
 * 逐个 `END_TURN` 四步，那是 {@link BattleTurnFlowTest} 的判据范围；本类只守增减益自身的行为，
 * 所以走 `rounds/next` 这条一步到位的入口——它内部调用的正是
 * `BattleService#advanceCampaignRound`，判据仍落在生产上真正被调用的那条 lane 上。
 *
 * ## 夹具为什么直插库
 *
 * 战役角色卡直插（加卡的校验由 `CampaignCharacterFlowTest` 覆盖）；增减益定义与地图挂靠走**真实接口**
 * （它们是本批的被测行为，直插等于测自己）。数据用 {@link AbstractApiTest#suffix} 隔离
 * （所有子类共用一个库）。
 */
class CampaignBuffFlowTest extends AbstractApiTest {

    /**
     * 物化入口（契约 §70.8 的唯一实现）。只在「重复物化是否幂等」那条用例里直接调：
     * 那次调用**就是被测行为**（幂等判据），走接口做不到重复触发同一章。
     */
    @Autowired
    private MapCellBuffManager mapCellBuffManager;

    // ==================== R2：即时结算 ====================

    /**
     * **即时结算写角色卡、封顶、不低于 0**（契约 §70.7 行为第 1 条）。
     *
     * 一条增减益带四条效果，一次施加同时改四项——正好验「同一次施加的多条同类效果累加后一次落库」：
     * - 生命 `+999` 但当前 5 / 上限 20 → **封顶到 20**（不是 1004）；
     * - 精神 `-999` 但当前 3 → **夹到 0**（不是 -996）；
     * - 心灵点 `+4`：上限是推导值 `floor(等级 / 10)`（批次 105 起）——夹具等级 5 → 上限 0，
     *   但**当前值 1 已高于新上限，不回溯夹取**（§41 R3），所以封顶按 `max(当前, 上限) = 1`，结果仍是 1；
     * - 职业点 `-999` → 夹到 0；体力点根本没被这条改到 → 保持原值。
     */
    @Test
    void instantEffectsClampToCapAndFloorAtZero() {
        World world = newWorld("即时结算");
        String card = newNpcCard(world.token(), "受术者甲");
        String cc = campaignCharacterIn(world.campaignId(), card);
        // 等级 5（心灵点上限 = floor(5 / 10) = 0）；生命 5 / 上限 20；精神 3 / 上限 12；体力 30 / 上限 30；心灵 1；职业 7
        jdbc.update("update public.t_character set level = 5, max_health_point = 20, health_point = 5,"
                        + " max_spirit_point = 12, spirit_point = 3, max_stamina_point = 30,"
                        + " stamina_point = 30, mind_point = 1, profession_point = 7, updated_at = ?"
                        + " where character_id = ?", LocalDateTime.now(), card);

        String buffId = createBuff(world.token(), "四重结算", "BUFF", 2, List.of(
                effect("HEALTH_POINT", null, 999),
                effect("SPIRIT_POINT", null, -999),
                effect("MIND_POINT", null, 4),
                effect("PROFESSION_POINT", null, -999)));

        Map<String, Object> view = applyOk(world.token(), world.campaignId(), cc, buffId, null);
        assertThat(view.get("campaignId")).isEqualTo(world.campaignId());
        assertThat(view.get("targetType")).isEqualTo("CHARACTER");
        assertThat(view.get("targetId")).isEqualTo(cc);
        assertThat(view.get("targetLabel")).as("角色名回显（契约 §70.7）").isEqualTo("受术者甲_" + suffix);
        assertThat(view.get("buffName")).isEqualTo("四重结算_" + suffix);
        assertThat(view.get("buffCategory")).isEqualTo("BUFF");
        assertThat(view.get("remainingRounds")).as("缺省取定义值 2").isEqualTo(2);
        assertThat(view.get("createdAt")).isNotNull();
        assertThat(view.get("updatedAt")).isNotNull();
        assertThat(listOfMap(view, "effects")).as("效果按定义展开（实例行不存效果数值）").hasSize(4);

        Map<String, Integer> points = pointsOf(card);
        assertThat(points.get("HEALTH_POINT")).as("生命封顶到上限 20").isEqualTo(20);        assertThat(points.get("SPIRIT_POINT")).as("精神夹到 0").isEqualTo(0);
        assertThat(points.get("MIND_POINT")).as("心灵点 1 + 4 → 上限 0 但当前 1 不回溯，保持 1").isEqualTo(1);
        assertThat(points.get("PROFESSION_POINT")).as("职业点夹到 0").isEqualTo(0);
        assertThat(points.get("STAMINA_POINT")).as("没被这条改到的项保持不变").isEqualTo(30);
    }

    /**
     * （批次 96，契约 §89.3 / 业务规则 §41 R3；批次 105 起公式 = floor(等级 / 10)）
     * **心灵点上限按十取整**（推导值、不建列）：
     *
     * - 增加时封顶 `min(上限, max(0, 新值))`：等级 19 → 上限 1，当前 0 + 5 → **1**（不是 5）；
     * - 扣减不低于 0：1 − 9 → **0**（不是 −8）；
     * - **0 就是 0**（不表示无上限）：等级 9 → 上限 0，增加也按契约公式 `min(0, 新值)` 压到 0；
     * - 等级 20 → 上限 2：0 + 1 → **1**（没到上限，证明是除以 10 不是取余）。
     */
    @Test
    void instantMindPointEffectIsCappedByLevelDivTenAndFlooredAtZero() {
        World world = newWorld("心灵上限");
        String card = newNpcCard(world.token(), "心灵受术");
        String cc = campaignCharacterIn(world.campaignId(), card);
        jdbc.update("update public.t_character set level = 19, mind_point = 0, updated_at = ?"
                + " where character_id = ?", LocalDateTime.now(), card);

        String plus = createBuff(world.token(), "心灵五增", "BUFF", 1,
                List.of(effect("MIND_POINT", null, 5)));
        applyOk(world.token(), world.campaignId(), cc, plus, null);
        assertThat(pointsOf(card).get("MIND_POINT"))
                .as("等级 19 → 上限 1；min(1, 0 + 5) = 1，不能刷成 5").isEqualTo(1);

        String minus = createBuff(world.token(), "心灵九减", "DEBUFF", 1,
                List.of(effect("MIND_POINT", null, -9)));
        applyOk(world.token(), world.campaignId(), cc, minus, null);
        assertThat(pointsOf(card).get("MIND_POINT")).as("扣减不低于 0（1 − 9 → 0）").isZero();

        // 等级 9 → 上限 0：0 就是 0，增加同样只能落在 0（不是「无上限」）
        jdbc.update("update public.t_character set level = 9, mind_point = 0, updated_at = ?"
                + " where character_id = ?", LocalDateTime.now(), card);
        String plusOne = createBuff(world.token(), "心灵一增", "BUFF", 1,
                List.of(effect("MIND_POINT", null, 1)));
        applyOk(world.token(), world.campaignId(), cc, plusOne, null);
        assertThat(pointsOf(card).get("MIND_POINT"))
                .as("等级 9 → 上限 0（0 就是 0）：增加也压到 0").isZero();

        // 等级 20 → 上限 2：0 + 1 = 1（没到上限；若还是「等级 % 10」这里会是 0）
        jdbc.update("update public.t_character set level = 20, mind_point = 0, updated_at = ?"
                + " where character_id = ?", LocalDateTime.now(), card);
        String plusOneAt20 = createBuff(world.token(), "心灵一增二十级", "BUFF", 1,
                List.of(effect("MIND_POINT", null, 1)));
        applyOk(world.token(), world.campaignId(), cc, plusOneAt20, null);
        assertThat(pointsOf(card).get("MIND_POINT"))
                .as("等级 20 → 上限 2：0 + 1 = 1").isEqualTo(1);
    }

    /**
     * **生命值被降到 0 及以下 → 该战役该角色 `UNFIGHTABLE`**（契约 §70.7 行为第 2 条）。
     *
     * 两半都验：生命 1 时被扣 1 → 归零并置不可战斗；另一个角色只被加了属性 →
     * 生命不动、战斗状态不动、**属性列也不动**（属性类不落列，契约 §70.9）。
     */
    @Test
    void healthDroppedToZeroMarksCampaignCharacterUnfightable() {
        World world = newWorld("生命归零");
        String doomed = newNpcCard(world.token(), "将死之卡");
        String doomedCc = campaignCharacterIn(world.campaignId(), doomed);
        String healthy = newNpcCard(world.token(), "健康之卡");
        String healthyCc = campaignCharacterIn(world.campaignId(), healthy);

        jdbc.update("update public.t_character set max_health_point = 10, health_point = 1, updated_at = ?"
                + " where character_id = ?", LocalDateTime.now(), doomed);
        assertThat(combatStatusOf(doomedCc)).isEqualTo(CombatStatuses.FIGHTABLE);

        String lethal = createBuff(world.token(), "致命一击", "DEBUFF", 1,
                List.of(effect("HEALTH_POINT", null, -1)));
        applyOk(world.token(), world.campaignId(), doomedCc, lethal, null);
        assertThat(healthOf(doomed)).as("生命降到 0").isZero();
        assertThat(combatStatusOf(doomedCc)).as("生命 ≤ 0 → 该战役该角色不可战斗")
                .isEqualTo(CombatStatuses.UNFIGHTABLE);

        String attrBuff = createBuff(world.token(), "属性加成", "BUFF", 3,
                List.of(effect("ATTR", "STRENGTH", 2)));
        applyOk(world.token(), world.campaignId(), healthyCc, attrBuff, null);
        assertThat(healthOf(healthy)).as("属性类不落列、不动生命").isEqualTo(10);
        assertThat(combatStatusOf(healthyCc)).isEqualTo(CombatStatuses.FIGHTABLE);
        assertThat(strengthOf(healthy)).as("ATTR 类不写 T_CHARACTER.strength").isZero();
    }

    // ==================== R4：同目标恒一份 ====================

    /**
     * **重复施加 = 刷新剩余回合、不新增行；但即时效果每次都结算**（契约 §70.7 行为第 4 条 /
     * §70.14 第 1 条）。
     *
     * 这条口径是本批**明确取下的**（不是遗漏），所以判据要同时钉住两件事：
     * 行数不变、血量真的被再扣一次。只验行数的话，「第二次静默不结算」的坏实现也能绿。
     */
    @Test
    void reapplyingRefreshesRoundsWithoutAddingRowButSettlesAgain() {
        World world = newWorld("重复施加");
        String card = newNpcCard(world.token(), "重复受术");
        String cc = campaignCharacterIn(world.campaignId(), card);
        jdbc.update("update public.t_character set max_health_point = 100, health_point = 50, updated_at = ?"
                + " where character_id = ?", LocalDateTime.now(), card);

        String buffId = createBuff(world.token(), "持续放血", "DEBUFF", 2,
                List.of(effect("HEALTH_POINT", null, -5)));

        applyOk(world.token(), world.campaignId(), cc, buffId, Map.of("durationRounds", 3));
        assertThat(healthOf(card)).as("第一次结算 -5").isEqualTo(45);
        String rowId = characterBuffRowId(world.campaignId(), cc, buffId);
        assertThat(rowId).isNotNull();
        assertThat(campaignBuffRowCount(world.campaignId())).isEqualTo(1);

        Map<String, Object> second = applyOk(world.token(), world.campaignId(), cc, buffId,
                Map.of("durationRounds", 7));
        assertThat(second.get("campaignBuffId")).as("同一角色同一增减益恒一行（R4）").isEqualTo(rowId);
        assertThat(second.get("remainingRounds")).as("刷新为新值").isEqualTo(7);
        assertThat(campaignBuffRowCount(world.campaignId())).as("行数不变").isEqualTo(1);
        assertThat(healthOf(card)).as("即时效果每次都结算（§70.14 第 1 条）").isEqualTo(40);
    }

    // ==================== R6 / §70.8：回合生命周期 ====================

    /**
     * **战役回合推进：`remaining_rounds − 1`、归零的行被物理删除**（契约 §70.8 / 业务规则 §28 R6）。
     *
     * 递减与 `round_no + 1` 的**先后顺序**是判据：反过来的话「刚施加 1 回合的增减益」
     * 会在同一回合内就被扣掉，等于一施加就过期。所以夹具让两条行的持续回合分别是 1 与 2：
     * 推进一次之后，1 回合的**必须消失**、2 回合的**必须剩 1**。
     *
     * 到期删除是本表**唯一**的「删行而不是留墓碑」口径（业务规则 §28 R6），所以这里直接查行数，
     * 不查状态列——本表根本没有状态列。
     */
    @Test
    void advancingCampaignRoundDecrementsAndDeletesExpiredRows() {
        World world = newWorld("回合递减");
        String card = newNpcCard(world.token(), "递减受术");
        String cc = campaignCharacterIn(world.campaignId(), card);

        String shortBuff = createBuff(world.token(), "一回合", "DEBUFF", 1,
                List.of(effect("MIND_POINT", null, -1)));
        String longBuff = createBuff(world.token(), "两回合", "BUFF", 2,
                List.of(effect("MIND_POINT", null, 1)));
        applyOk(world.token(), world.campaignId(), cc, shortBuff, null);
        applyOk(world.token(), world.campaignId(), cc, longBuff, null);
        assertThat(campaignBuffRowCount(world.campaignId())).isEqualTo(2);
        int roundBefore = campaignRoundNo(world.campaignId());

        advanceRoundOk(world);

        assertThat(campaignRoundNo(world.campaignId())).as("回合号 +1").isEqualTo(roundBefore + 1);
        assertThat(campaignBuffRowCount(world.campaignId()))
                .as("1 回合的到期物理删除，2 回合的还在").isEqualTo(1);
        assertThat(characterBuffRowId(world.campaignId(), cc, shortBuff))
                .as("到期的行被删掉（不是留一条 remaining_rounds = 0 的墓碑）").isNull();
        assertThat(remainingRoundsOf(world.campaignId(), cc, longBuff)).as("2 − 1 = 1").isEqualTo(1);

        // 再推进一次：2 回合的也到期 → 表里一行不剩
        advanceRoundOk(world);
        assertThat(campaignBuffRowCount(world.campaignId())).isZero();
    }

    // ==================== R7：按战役隔离 ====================

    /**
     * **两个战役同一条增减益互不影响**（业务规则 §28 R7）。
     *
     * 唯一可观测的落点就是唯一键带 `campaign_id`、两行并存：推进 A 战役的回合不该动 B 战役的行。
     * 两个战役由**同一个店家**开（同一剧本可以开多个团），否则第二关会被归属判定先挡掉，
     * 判据就测不到隔离这件事了。
     */
    @Test
    void buffsAreIsolatedPerCampaign() {
        World worldA = newWorld("隔离甲");
        String campaignB = createCampaign(worldA.token(), worldA.scenarioId(), "隔离团乙");

        String card = newNpcCard(worldA.token(), "跨界卡");
        String ccA = campaignCharacterIn(worldA.campaignId(), card);
        String ccB = campaignCharacterIn(campaignB, card);

        String buffId = createBuff(worldA.token(), "共享减益", "DEBUFF", 2,
                List.of(effect("MIND_POINT", null, -1)));
        applyOk(worldA.token(), worldA.campaignId(), ccA, buffId, Map.of("durationRounds", 3));
        applyOk(worldA.token(), campaignB, ccB, buffId, Map.of("durationRounds", 3));

        assertThat(campaignBuffRowCount(worldA.campaignId())).isEqualTo(1);
        assertThat(campaignBuffRowCount(campaignB)).isEqualTo(1);

        advanceRoundOk(worldA);
        assertThat(remainingRoundsOf(worldA.campaignId(), ccA, buffId)).as("A 战役 −1").isEqualTo(2);
        assertThat(remainingRoundsOf(campaignB, ccB, buffId))
                .as("B 战役不受 A 的回合推进影响（R7）").isEqualTo(3);
    }

    // ==================== §70.8：物化 ====================

    /**
     * **物化幂等**（契约 §70.8 第 1 条）：建战役时物化第 1 章；对同一章再物化一次
     * **不新增行、也不重置剩余回合**。
     *
     * 「不重置」是重点：把「已经物化过」当成「覆盖写入」会让一条快过期的毒沼凭空续命。
     * 幂等的判据是唯一键 `(campaign_id, target_type, target_id, buff_id)` 命中即跳过——
     * 所以重复调用**不新增**、**不改剩余回合**。
     *
     * 另验 **R8 模板与副本分离**：删掉模板行，已物化的实例行原封不动
     * （实例行不反向引用模板，业务规则 §28 R1）。
     *
     * 夹具顺序是判据：**先建图 → 挂模板 → 再建战役**（物化发生在建战役那一刻）。
     */
    @Test
    void materializeIsIdempotentAndTemplateChangesDoNotAffectCopies() {
        World shell = newWorldShell("物化幂等");
        String cellId = cellIdAt(shell.token(), shell.mapId(), 1, 1);
        String buffId = createBuff(shell.token(), "地图双减益", "DEBUFF", 4,
                List.of(effect("HEALTH_POINT", null, -1)));
        attachOk(shell.token(), shell.mapId(), cellId, buffId, Map.of("durationRounds", 4));

        World world = withCampaign(shell, createCampaign(shell.token(), shell.scenarioId(), "物化团"));
        assertThat(campaignBuffRowCount(world.campaignId())).as("建战役 → 物化第 1 章").isEqualTo(1);
        assertThat(mapCellBuffRowsOf(world.campaignId())).as("物化的是 MAP_CELL 类").isEqualTo(1);

        Map<String, Object> row = dataList(
                get("/api/campaigns/" + world.campaignId() + "/buffs", world.token())).get(0);
        assertThat(row.get("targetType")).isEqualTo("MAP_CELL");
        assertThat(row.get("targetId")).isEqualTo(cellId);
        assertThat(row.get("targetLabel")).as("存储从 0 起、显示从 1 起（契约 §70.7）")
                .isEqualTo("第 2 行第 2 列");
        assertThat(row.get("remainingRounds")).as("= 模板 duration_rounds").isEqualTo(4);

        advanceRoundOk(world);
        assertThat(remainingRoundsOf(world.campaignId(), cellId, buffId)).isEqualTo(3);

        // 手工再物化同一章：不新增行、不重置剩余回合
        mapCellBuffManager.materializeChapter(world.campaignId(), 1);
        assertThat(campaignBuffRowCount(world.campaignId())).as("幂等：唯一键命中即跳过").isEqualTo(1);
        assertThat(remainingRoundsOf(world.campaignId(), cellId, buffId))
                .as("幂等不重置剩余回合（重置等于让快过期的毒沼续命）").isEqualTo(3);

        // **R8 模板改动只向前生效**：把模板删掉，已物化的实例行**不变**
        // （实例行不反向引用模板，业务规则 §28 R1；这也是 §70.13「模板与副本分离」）。
        // ⚠️ 这里刻意**不**用「再物化一次看新挂的模板会不会进来」来验：那是**幂等的边界**而不是
        // R8 的判据——生产上 materializeChapter 只在该章开放那一刻被调一次，之后不会再调，
        // 所以「已开放的章再物化」根本不是会发生的事件。
        assertThat(post("/api/maps/" + shell.mapId() + "/cells/" + cellId + "/buffs/" + buffId + "/remove",
                null, shell.token()).getStatusCode()).as("删模板应当成功").isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject("select count(*) from public.t_map_cell_buff where map_id = ?",
                Integer.class, shell.mapId())).as("模板行已物理删除").isZero();
        assertThat(campaignBuffRowCount(world.campaignId())).as("删模板不影响已物化的实例行（R8）")
                .isEqualTo(1);
        assertThat(remainingRoundsOf(world.campaignId(), cellId, buffId)).isEqualTo(3);
    }

    // ==================== 施加的判序与负控 ====================

    /**
     * 施加判序（契约 §70.7）：**战役不存在 / 已结束 `40411` → 不是该战役店家 `40411` →
     * 目标不属于该战役 / 不是 `ACTIVE` `40414` → 增减益不存在 `40432` / 停用 `40000` →
     * `durationRounds` 越界 `40000`**。
     *
     * 每一关都必须**一行都不落、一点血都不扣**：判序错时最常见的坏实现是「先结算再校验」。
     */
    @Test
    void applyValidatesCampaignOwnershipTargetBuffThenDuration() {
        World world = newWorld("施加判序");
        String card = newNpcCard(world.token(), "判序受术");
        String cc = campaignCharacterIn(world.campaignId(), card);
        String buffId = createBuff(world.token(), "判序减益", "DEBUFF", 2,
                List.of(effect("HEALTH_POINT", null, -1)));

        // ① 战役不存在 → 40411
        assertError(apply(world.token(), "it_no_such_campaign_" + suffix, cc, buffId, null),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);

        // ② 别的店家 → 40411（对非归属方不可见，不承认它存在）
        String otherShop = createShopInGroup("it_cbf_other_" + suffix, null);
        assertError(apply(otherShop, world.campaignId(), cc, buffId, null),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);

        // ③ 目标不属于本战役 / 已停用 → 40414（不属于就当不存在，不承认别的战役有哪些卡）
        assertError(apply(world.token(), world.campaignId(), "it_no_such_cc_" + suffix, buffId, null),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
        String inactiveCard = newNpcCard(world.token(), "停用之卡");
        String inactiveCc = campaignCharacterIn(world.campaignId(), inactiveCard);
        jdbc.update("update public.t_campaign_character set status = 'INACTIVE'"
                + " where campaign_character_id = ?", inactiveCc);
        assertError(apply(world.token(), world.campaignId(), inactiveCc, buffId, null),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
        // 拿一张「角色卡 id」当战役角色卡 id 传：同样 40414
        assertError(apply(world.token(), world.campaignId(), card, buffId, null),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);

        // ④ 增减益不存在 → 40432；停用 → 40000
        assertError(apply(world.token(), world.campaignId(), cc, "it_no_such_buff_" + suffix, null),
                HttpStatus.NOT_FOUND, ErrorCode.BUFF_NOT_FOUND);
        String disabled = createBuff(world.token(), "施加停用", "DEBUFF", 1,
                List.of(effect("HEALTH_POINT", null, -1)));
        post("/api/buffs/" + disabled + "/disable", null, world.token());
        assertError(apply(world.token(), world.campaignId(), cc, disabled, null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // ⑤ durationRounds 越界 → 40000
        for (Object bad : List.of(0, 100, -3)) {
            assertError(apply(world.token(), world.campaignId(), cc, buffId,
                    Map.of("durationRounds", bad)), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        }

        assertThat(campaignBuffRowCount(world.campaignId())).as("五关全部拒绝 → 一行都没落").isZero();
        assertThat(healthOf(card)).as("被拒掉的施加不许结算即时效果").isEqualTo(10);
    }

    /**
     * **战役已结束 / 已取消 → 不能施加**（契约 §70.7 判序第 1 条：
     * 「状态不在 `PREPARING` / `ONGOING` 内 → `40411`」）。
     *
     * 两个终态各验一次：只验一个的话，「只拦 COMPLETED」的坏实现能绿。
     */
    @Test
    void cannotApplyToTerminalCampaign() {
        for (String action : List.of("finish", "cancel")) {
            World world = newWorld("终态" + action);
            String card = newNpcCard(world.token(), "终态受术" + action);
            String cc = campaignCharacterIn(world.campaignId(), card);
            String buffId = createBuff(world.token(), "终态减益" + action, "DEBUFF", 1,
                    List.of(effect("HEALTH_POINT", null, -1)));

            assertThat(post("/api/campaigns/" + world.campaignId() + "/" + action, null, world.token())
                    .getStatusCode()).isEqualTo(HttpStatus.OK);
            assertError(apply(world.token(), world.campaignId(), cc, buffId, null),
                    HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
            assertThat(campaignBuffRowCount(world.campaignId())).isZero();
            assertThat(healthOf(card)).as("终态战役不许扣血").isEqualTo(10);
        }
    }

    /**
     * 移除（契约 §70.7 末段 + Lead 2026-11-04 裁定）：**物理删除**；
     * **查不到 → 幂等成功**；**查到了但不属于本战役 → `40433`**。
     *
     * 三个分支合起来才是完整口径：合并成「一律幂等」等于放行越权删除；
     * 合并成「一律 40433」会让重复点按钮报错。
     *
     * 跨战役那一支必须**同一个店家开两个团**：换成「店家 A 删店家 B 的行」会先被归属判定
     * 挡住（`40411`），`40433` 那一支根本走不到。
     */
    @Test
    void removeIsPhysicalIdempotentAndRejectsCrossCampaign() {
        World world = newWorld("移除");
        String campaignB = createCampaign(world.token(), world.scenarioId(), "移除另一个团");

        String card = newNpcCard(world.token(), "移除受术");
        String cc = campaignCharacterIn(world.campaignId(), card);
        String buffId = createBuff(world.token(), "可移除减益", "DEBUFF", 3,
                List.of(effect("MIND_POINT", null, -1)));
        applyOk(world.token(), world.campaignId(), cc, buffId, null);
        String rowId = characterBuffRowId(world.campaignId(), cc, buffId);
        assertThat(rowId).isNotNull();

        // 正常移除 → 物理删除
        assertThat(remove(world.token(), world.campaignId(), rowId).getStatusCode())
                .as("移除应当成功").isEqualTo(HttpStatus.OK);
        assertThat(campaignBuffRowCount(world.campaignId())).as("物理删除").isZero();
        // 再点一次 → 幂等成功
        assertThat(remove(world.token(), world.campaignId(), rowId).getStatusCode())
                .as("对不存在的行幂等成功").isEqualTo(HttpStatus.OK);

        // 跨战役：B 战役的行用 A 战役的路径删 → 40433，且 B 的行还在
        String cardB = newNpcCard(world.token(), "另一团受术");
        String ccB = campaignCharacterIn(campaignB, cardB);
        applyOk(world.token(), campaignB, ccB, buffId, null);
        String rowIdB = characterBuffRowId(campaignB, ccB, buffId);
        assertThat(rowIdB).isNotNull();
        assertError(remove(world.token(), world.campaignId(), rowIdB),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_BUFF_NOT_FOUND);
        assertThat(campaignBuffRowCount(campaignB)).as("跨战役删除被拒，行还在").isEqualTo(1);
        assertThat(characterBuffRowId(campaignB, ccB, buffId)).isEqualTo(rowIdB);
    }

    /**
     * 列表端点：**店家与在团玩家可见，其余人 `40411`**（契约 §70.7 第 1 行：
     * `isAuthenticated()` + 服务层判定），且 `?targetType=` 过滤真的生效。
     */
    @Test
    void listIsVisibleToShopAndMembersAndFiltersByTargetType() {
        World world = newWorld("列表可见");
        String card = newNpcCard(world.token(), "列表受术");
        String cc = campaignCharacterIn(world.campaignId(), card);
        String buffId = createBuff(world.token(), "列表减益", "DEBUFF", 2,
                List.of(effect("MIND_POINT", null, -1)));
        applyOk(world.token(), world.campaignId(), cc, buffId, null);

        // 在团玩家可见
        String player = createUserAndLogin("it_cbf_player_" + suffix, Roles.PLAYER);
        post("/api/campaigns/" + world.campaignId() + "/members",
                Map.of("userId", userIdOf(player)), world.token());
        assertThat(get("/api/campaigns/" + world.campaignId() + "/buffs", player).getStatusCode())
                .as("在团玩家可见（战役桌面要显示我身上的增减益）").isEqualTo(HttpStatus.OK);

        // 不在团的玩家 → 40411
        String outsider = createUserAndLogin("it_cbf_outsider_" + suffix, Roles.PLAYER);
        assertError(get("/api/campaigns/" + world.campaignId() + "/buffs", outsider),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);

        // 过滤：CHARACTER 1 行、MAP_CELL 0 行
        assertThat(dataList(get("/api/campaigns/" + world.campaignId() + "/buffs?targetType=CHARACTER",
                world.token()))).hasSize(1);
        assertThat(dataList(get("/api/campaigns/" + world.campaignId() + "/buffs?targetType=MAP_CELL",
                world.token()))).isEmpty();
        assertThat(dataList(get("/api/campaigns/" + world.campaignId() + "/buffs", world.token())))
                .as("不传过滤 → 全部").hasSize(1);
    }

    /**
     * **§70.9：ATTR 类增减益叠加进战役层有效属性**，用可观测的落点验：
     * 无战斗 `SKILL_DAMAGE` 的命中值 = 10 + 攻方(敏捷+力量+魅力) − 守方敏捷 + 格加成。
     *
     * ## 为什么用「三次独立测量」而不是「同一角色一次」
     *
     * 先取一次**基准**（无增减益），再给攻方挂 `+5 敏捷` 量一次、再给守方挂 `+2 敏捷` 量一次，
     * 三次的**差值**就是要验的并入量。同一角色可以连续发起多个动作（契约 §55.2：
     * 一回合多动作，`END_TURN` 才轮换），所以三次测量不会触发回合推进——
     * 这一点很重要：一旦推进回合，增减益的剩余回合会被扣掉，判据就被污染了。
     * 夹具里 `turn_order` 全为 NULL，`maybeAdvanceCampaignRound` 会因「先手未结算」直接返回。
     *
     * ## 为什么只断言「差值」不断言绝对值
     *
     * `campaignEffectiveAttrs` 目前**只返回常驻路、缺基础五项**——这是待办 D87 的既有问题，
     * 本批**刻意不修**（契约 §70.9 只要求同比叠加增减益）。所以 `hitValue` 的绝对值里
     * 不含 `T_CHARACTER` 的基础属性；能如实断言的是**差值**。
     * 这也正是「同比叠加」的含义：不管 D87 修不修，增减益贡献的量都不变。
     *
     * 跨战役读口不含它是**另一条**边界（契约 §70.13 第 5 条），不在本类判据里。
     */
    @Test
    void attrBuffIsMergedIntoCampaignEffectiveAttrs() {
        World world = newWorld("有效属性并入");
        String attacker = newNpcCard(world.token(), "并入攻方");
        String defender = newNpcCard(world.token(), "并入守方");
        String attackerCc = campaignCharacterIn(world.campaignId(), attacker);
        String defenderCc = campaignCharacterIn(world.campaignId(), defender);
        jdbc.update("update public.t_character set agility = 3, strength = 2, charm = 1,"
                + " max_health_point = 100, health_point = 100, updated_at = ? where character_id = ?",
                LocalDateTime.now(), attacker);
        jdbc.update("update public.t_character set agility = 1, max_health_point = 100, health_point = 100,"
                + " updated_at = ? where character_id = ?", LocalDateTime.now(), defender);
        String skillId = newEquippedSkill(attacker);

        // ① 基准：没有任何增减益
        int hitBase = hitValueOf(world, attackerCc, defenderCc, skillId);

        // ② 攻方 +5 敏捷 → 命中值 +5（攻方敏捷进命中公式是加项）
        String agiBuff = createBuff(world.token(), "敏捷加成", "BUFF", 3,
                List.of(effect("ATTR", "AGILITY", 5)));
        applyOk(world.token(), world.campaignId(), attackerCc, agiBuff, null);
        assertThat(hitValueOf(world, attackerCc, defenderCc, skillId))
                .as("攻方 ATTR +5 敏捷 → 命中值 +5").isEqualTo(hitBase + 5);

        // ③ 守方 +2 敏捷 → 命中值再 −2（守方敏捷是减项）
        String defBuff = createBuff(world.token(), "守方敏捷", "BUFF", 3,
                List.of(effect("ATTR", "AGILITY", 2)));
        applyOk(world.token(), world.campaignId(), defenderCc, defBuff, null);
        assertThat(hitValueOf(world, attackerCc, defenderCc, skillId))
                .as("守方 ATTR +2 敏捷 → 命中值 −2").isEqualTo(hitBase + 5 - 2);
    }

    // ==================== 夹具：世界 ====================

    /**
     * 一个「店家 + 已发布剧本 + 章节 + 3×3 地图（+ 可选战役）」的世界。
     *
     * `campaignId` 可空：物化用例必须**先挂模板、后建战役**，所以分两步造世界
     * （{@link #newWorldShell} → 挂模板 → {@link #withCampaign}）。
     */
    private record World(String token, String scenarioId, String chapterId, String mapId, String campaignId) {
    }

    /** 完整世界：建完地图顺带开一个团。 */
    private World newWorld(String label) {
        World shell = newWorldShell(label);
        return withCampaign(shell, createCampaign(shell.token(), shell.scenarioId(), "团" + label));
    }

    /** 半成品世界：有店 / 剧本 / 章节 / 地图，**还没有战役**。 */
    private World newWorldShell(String label) {
        String token = createShopInGroup("it_cbf_" + label + "_" + suffix, null);
        String scenarioId = shelveNewScenario(token, "增减益剧本" + label);
        String chapterId = chapterIdOf(token, scenarioId);
        String mapId = createMap(token, chapterId, "增减益地图" + label, 3, 3);
        return new World(token, scenarioId, chapterId, mapId, null);
    }

    private World withCampaign(World shell, String campaignId) {
        return new World(shell.token(), shell.scenarioId(), shell.chapterId(), shell.mapId(), campaignId);
    }

    private String createShopInGroup(String loginName, String groupId) {
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, Roles.SHOP, groupId);
        assertThat(user.getUserId()).as("造店家账号应当成功").isNotBlank();
        return login(loginName, DEFAULT_PASSWORD);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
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

    // ==================== 夹具：角色卡与战役角色卡 ====================

    /**
     * NPC 卡，并把五个当前值初始化成夹具口径（生命 10 / 精神 10 / 体力 10 / 心灵 0 / 职业 0）。
     *
     * 为什么要初始化：`T_CHARACTER` 的数值列在没做过属性分配时**全是 NULL**
     * （`CharacterService#applyNumbers` 第 6 条），而即时结算要把它们读出来加减——
     * 不初始化的话判据里"当前值是多少"就无从表达。
     */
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

    /** 攻方装配一个技能（无战斗 `SKILL_DAMAGE` 要求"技能存在且已装配"，掷骰与命中的判据在 battle 包）。 */
    private String newEquippedSkill(String characterId) {
        String skillId = newId("sk_");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status,"
                        + " created_at, updated_at) values (?, ?, 'ACTIVE', 'ENABLED', ?, ?)",
                skillId, "并入技能_" + suffix, now, now);
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, 'EQUIPPED', ?, ?)",
                newId("cs_"), characterId, skillId, now, now);
        return skillId;
    }

    // ==================== 夹具：增减益定义与地图挂靠 ====================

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

    private String cellIdAt(String token, String mapId, int rowNo, int colNo) {
        List<Map<String, Object>> cells = dataList(get("/api/maps/" + mapId + "/cells", token));
        return cells.stream()
                .filter(cell -> Integer.valueOf(rowNo).equals(cell.get("rowNo"))
                        && Integer.valueOf(colNo).equals(cell.get("colNo")))
                .map(cell -> cell.get("mapCellId").toString())
                .findFirst()
                .orElseThrow(() -> new AssertionError("地图 " + mapId + " 上没有 (" + rowNo + "," + colNo + ")"));
    }

    private void attachOk(String token, String mapId, String mapCellId, String buffId,
                          Map<String, Object> body) {
        ResponseEntity<Map> resp = put(
                "/api/maps/" + mapId + "/cells/" + mapCellId + "/buffs/" + buffId, body, token);
        assertThat(resp.getStatusCode()).as("挂靠应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    // ==================== 夹具：端点调用 ====================

    private ResponseEntity<Map> apply(String token, String campaignId, String campaignCharacterId,
                                      String buffId, Map<String, Object> extra) {
        Map<String, Object> body = new HashMap<>();
        body.put("campaignCharacterId", campaignCharacterId);
        body.put("buffId", buffId);
        if (extra != null) {
            body.putAll(extra);
        }
        return post("/api/campaigns/" + campaignId + "/buffs", body, token);
    }

    private Map<String, Object> applyOk(String token, String campaignId, String campaignCharacterId,
                                        String buffId, Map<String, Object> extra) {
        ResponseEntity<Map> resp = apply(token, campaignId, campaignCharacterId, buffId, extra);
        assertThat(resp.getStatusCode()).as("施加应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> remove(String token, String campaignId, String campaignBuffId) {
        return post("/api/campaigns/" + campaignId + "/buffs/" + campaignBuffId + "/remove", null, token);
    }

    /**
     * 推进一个战役回合：走 `POST /api/battles/{battleId}/rounds/next`。
     *
     * 这条是 `advanceCampaignRound` 的**一步到位入口**（契约 §58 保留路径），
     * 与「全员 END_TURN 自动推进」进的是同一个方法；选它是因为造前置只要一场进行中的战斗，
     * 不牵进先手与行动权判定（那是 {@link BattleTurnFlowTest} 的判据范围）。
     *
     * 战斗只是**引入口**：增减益行的递减不依赖战斗里发生了什么。
     */
    private void advanceRoundOk(World world) {
        String battleId = jdbc.query(
                "select battle_id from public.t_battle where campaign_id = ? order by created_at desc",
                rs -> rs.next() ? rs.getString("battle_id") : null, world.campaignId());
        if (battleId == null) {
            battleId = startBattle(world);
        }
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/rounds/next", null, world.token());
        assertThat(resp.getStatusCode()).as("推进回合应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String startBattle(World world) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/battles",
                Map.of("mapId", world.mapId()), world.token());
        assertThat(resp.getStatusCode()).as("建战斗应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("battleId").toString();
    }

    /**
     * 一次无战斗 `SKILL_DAMAGE` 的**命中值**（`hitValue` 是响应里的确定值，不是骰值）。
     *
     * 用无战斗动作而不是战斗内动作：它不需要先手 / 参战者 / 行动权，一步就能读到
     * 「有效属性并进去了多少」——契约 §70.9 要求两处入口都叠加，先验这一处。
     */
    private int hitValueOf(World world, String actorCc, String targetCc, String skillId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/actions",
                Map.of("actionType", "SKILL_DAMAGE",
                        "actorCampaignCharacterId", actorCc,
                        "targetCampaignCharacterId", targetCc,
                        "skillId", skillId), world.token());
        assertThat(resp.getStatusCode()).as("动作应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return ((Number) data(resp).get("hitValue")).intValue();
    }

    // ==================== 查库辅助 ====================

    private int campaignBuffRowCount(String campaignId) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_buff where campaign_id = ?",
                Integer.class, campaignId);
    }

    private int mapCellBuffRowsOf(String campaignId) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_buff"
                + " where campaign_id = ? and target_type = 'MAP_CELL'", Integer.class, campaignId);
    }

    /** 角色类实例行的 id（`CHARACTER` 目标）；不存在返回 null。 */
    private String characterBuffRowId(String campaignId, String targetId, String buffId) {
        List<String> ids = jdbc.queryForList("select campaign_buff_id from public.t_campaign_buff"
                        + " where campaign_id = ? and target_type = 'CHARACTER' and target_id = ? and buff_id = ?",
                String.class, campaignId, targetId, buffId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private Integer remainingRoundsOf(String campaignId, String targetId, String buffId) {
        List<Integer> rounds = jdbc.queryForList("select remaining_rounds from public.t_campaign_buff"
                        + " where campaign_id = ? and target_id = ? and buff_id = ?",
                Integer.class, campaignId, targetId, buffId);
        return rounds.isEmpty() ? null : rounds.get(0);
    }

    private int campaignRoundNo(String campaignId) {
        Integer roundNo = jdbc.queryForObject(
                "select round_no from public.t_campaign where campaign_id = ?", Integer.class, campaignId);
        return roundNo == null ? 1 : roundNo;
    }

    private String combatStatusOf(String campaignCharacterId) {
        return jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    private int healthOf(String characterId) {
        return jdbc.queryForObject("select coalesce(health_point, 0) from public.t_character"
                + " where character_id = ?", Integer.class, characterId);
    }

    private int strengthOf(String characterId) {
        return jdbc.queryForObject("select coalesce(strength, 0) from public.t_character"
                + " where character_id = ?", Integer.class, characterId);
    }

    /**
     * 五个当前值一次读回来（判据要同时看四项，逐项读会让断言散开）。
     *
     * `queryForMap` 返回的是 Spring 的**大小写不敏感** Map（`ColumnMapRowMapper`），
     * 所以小写列名取得出来——不必和 H2 把未加引号列名折成大写的习惯打交道。
     */
    private Map<String, Integer> pointsOf(String characterId) {
        Map<String, Object> row = jdbc.queryForMap(
                "select health_point, spirit_point, stamina_point, mind_point, profession_point"
                        + " from public.t_character where character_id = ?", characterId);
        Map<String, Integer> points = new HashMap<>();
        points.put("HEALTH_POINT", intOf(row, "health_point"));
        points.put("SPIRIT_POINT", intOf(row, "spirit_point"));
        points.put("STAMINA_POINT", intOf(row, "stamina_point"));
        points.put("MIND_POINT", intOf(row, "mind_point"));
        points.put("PROFESSION_POINT", intOf(row, "profession_point"));
        return points;
    }

    /** 列可能是 NULL（没做过属性分配）：按 0 读，与生产侧 `coalesce` 同一条口径。 */
    private static Integer intOf(Map<String, Object> row, String column) {
        Object value = row.get(column);
        return value == null ? 0 : ((Number) value).intValue();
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

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }
}

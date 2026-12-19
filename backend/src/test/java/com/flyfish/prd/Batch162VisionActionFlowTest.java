package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 162（契约 §152；业务规则 §92）：角色不能对视野外的对象行动 + 不能走进未探索区域。
 *
 * <h2>用户原话（逐字）</h2>
 *
 * <p>①「角色不能对不在视野中的对象使用物品、施放技能、对话、攻击。如果是范围技能、物品
 * 覆盖到了超视野区域是允许的（此时也对超视野区域结算伤害与增减益）。」
 * <p>②「角色不能移动到超视野区域。」
 *
 * <h2>用户后续拍板</h2>
 *
 * <ul>
 *   <li>视野基准 = 按行动的角色分阵营：玩家角色取全体玩家卡视野并集，NPC 取全体 NPC 视野并集；</li>
 *   <li>移动闸门只认未探索：已探索但当前不可见可以走；</li>
 *   <li>移动闸门覆盖整条路径，不是只判落点；</li>
 *   <li>店家代操作受同样限制（按被操作角色的阵营取视野）；</li>
 *   <li>范围技能 / 物品：释放点必须在视野内，溢出到的超视野目标照常结算。</li>
 * </ul>
 *
 * <h2>夹具纪律</h2>
 *
 * <p>与 {@code CampaignAttackDamageFlowTest} 同一做法：战役角色卡用 {@link #campaignCharacter} 直插
 * （本类只验战役层规则，不需要镜像），位置 / 数值直插库。判「目标看不见」时**目标自己被排除在
 * 观察者之外**（{@code VisionService#isCellVisible} 的 exclude 参数）——否则角色永远看得见自己，
 * 闸门对同阵营目标形同虚设。
 */
class Batch162VisionActionFlowTest extends AbstractCampaignActionTest {

    // ==================== 1. 移动：不能走进未探索区域 ====================

    /**
     * 判据 ①：不能移动到未探索的格（契约 §152.2）。
     *
     * <p>NPC 在 (0,0)、视野 5。目标 (0,7) 距离 7，既不在探索记忆里也不在视野里 → 40973。
     */
    @Test
    void cannotMoveIntoUnexploredCell() {
        World world = newWorld(8, 8);
        startCampaign(world);
        String card = newNpc(world.token(), "视野移动NPC");
        readyForAction(card);
        String cc = campaignCharacter(world, card);
        place(card, world.mapId(), 0, 0);

        ResponseEntity<Map> resp = act(world, body(
                "actionType", "MOVE",
                "actorCampaignCharacterId", cc,
                "toRowNo", 0,
                "toColNo", 7));
        assertCode(resp, HttpStatus.CONFLICT, ErrorCode.MOVE_TO_UNEXPLORED_DENIED);
    }

    /**
     * 判据 ②：视野内的格可以走（正控，防止「一律拒绝」也能过判据 ①）。
     */
    @Test
    void canMoveToCellInVision() {
        World world = newWorld(8, 8);
        startCampaign(world);
        String card = newNpc(world.token(), "视野移动正控");
        readyForAction(card);
        String cc = campaignCharacter(world, card);
        place(card, world.mapId(), 0, 0);

        actOk(world, body(
                "actionType", "MOVE",
                "actorCampaignCharacterId", cc,
                "toRowNo", 0,
                "toColNo", 4));
        assertThat(jdbc.queryForObject("select col_no from public.t_character_position"
                + " where character_id = ? and map_id = ?", Integer.class, card, world.mapId()))
                .as("移动成功后位置必须真的更新到 (0,4)")
                .isEqualTo(4);
    }

    /**
     * 判据 ③：整条路径都要判（用户 2026-12-10 追加确认）。
     *
     * <p>构造：起点 (0,0)、体力给 30；显式上送一条「先沿 row 0 走到 (0,5)、再折返到 (5,5)」的
     * 连续路径。落点 (5,5) 距离 5 **在视野内**（所以不是落点判据触发的），
     * 但路径中段走到 (6,0) 时距离 6 已超出视野且未探索 → 必须 40973。
     *
     * <p>如果实现只判落点，这条会绿——这正是它存在的意义。
     */
    @Test
    void moveRejectsWhenPathCrossesUnexploredCell() {
        World world = newWorld(12, 12);
        startCampaign(world);
        String card = newNpc(world.token(), "视野路径负控");
        readyForAction(card);
        setChar(card, "stamina_point", 40);
        setChar(card, "max_stamina_point", 40);
        String cc = campaignCharacter(world, card);
        place(card, world.mapId(), 0, 0);

        // 连续路径：(1,0)…(6,0) 再横移到 (6,5) 再上折到 (5,5)。
        // (6,x) 距离 6 > 视野 5 且未探索 → 中段越界。
        List<Map<String, Object>> path = new ArrayList<>();
        for (int row = 1; row <= 6; row++) {
            path.add(Map.of("rowNo", row, "colNo", 0));
        }
        for (int col = 1; col <= 5; col++) {
            path.add(Map.of("rowNo", 6, "colNo", col));
        }
        path.add(Map.of("rowNo", 5, "colNo", 5));

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("actionType", "MOVE");
        request.put("actorCampaignCharacterId", cc);
        request.put("toRowNo", 5);
        request.put("toColNo", 5);
        request.put("pathCells", path);
        assertCode(act(world, request), HttpStatus.CONFLICT, ErrorCode.MOVE_TO_UNEXPLORED_DENIED);
    }

    // ==================== 2. 看不见的对象不能交互 ====================

    /**
     * 判据 ④：看不见的目标不能对话（40972，不是 40949 超距）。
     *
     * <p>A 在 (0,0)、B 在 (0,6)：距离 6 既超视野也超邻格。视野闸排在邻格闸之前，
     * 所以必须报「看不见」——两个码分开的理由就在这条。
     */
    @Test
    void cannotSayToTargetOutOfVision() {
        World world = newWorld(8, 8);
        startCampaign(world);
        String speaker = newNpc(world.token(), "视野对话A");
        String far = newNpc(world.token(), "视野对话B");
        readyForAction(speaker);
        readyForAction(far);
        String speakerCc = campaignCharacter(world, speaker);
        String farCc = campaignCharacter(world, far);
        place(speaker, world.mapId(), 0, 0);
        place(far, world.mapId(), 0, 6);

        ResponseEntity<Map> resp = act(world, body(
                "actionType", "SAY",
                "actorCampaignCharacterId", speakerCc,
                "sayText", "你看得到我吗",
                "targetCampaignCharacterId", farCc));
        assertCode(resp, HttpStatus.CONFLICT, ErrorCode.TARGET_NOT_IN_VISION);
    }

    /**
     * 判据 ⑤：看不见的目标不能攻击，即便距离够（40972）。
     *
     * <p>A 持 attack_range = 7 的武器、B 在 6 格外：距离闸放行，视野闸拦下。
     * 这是用户原话「不能对不在视野中的对象攻击」的直译。
     */
    @Test
    void cannotAttackTargetOutOfVisionEvenIfInRange() {
        World world = newWorld(8, 8);
        startCampaign(world);
        String attacker = newNpc(world.token(), "视野攻击A");
        String victim = newNpc(world.token(), "视野攻击B");
        readyForAction(attacker);
        readyForAction(victim);
        makeAlwaysHit(attacker, victim);
        String attackerCc = campaignCharacter(world, attacker);
        String victimCc = campaignCharacter(world, victim);
        place(attacker, world.mapId(), 0, 0);
        place(victim, world.mapId(), 0, 6);
        String weaponId = newWeapon("远视武器", 3, 7);
        String weaponCi = giveItem(attacker, weaponId, 1, "RIGHT_HAND");

        ResponseEntity<Map> resp = act(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", attackerCc,
                "targetCampaignCharacterId", victimCc,
                "characterItemId", weaponCi));
        assertCode(resp, HttpStatus.CONFLICT, ErrorCode.TARGET_NOT_IN_VISION);
        assertThat(healthOf(victim)).as("被拒的攻击不得扣血").isEqualTo(20);
    }

    // ==================== 3. 范围溢出允许 ====================

    /**
     * 判据 ⑥：范围技能溢出到超视野目标仍照常结算伤害（用户原话后半句）。
     *
     * <p>施法者 (0,0) 视野 5；目标 (0,6) 在视野外。技能 AREA、use_range 5、effect_range 3；
     * 释放点 (0,4) 在视野内，效果圈覆盖 (0,6) → 目标必须掉血、动作成功。
     *
     * <p>本批最容易写错的一条：把溢出目标也过一道视野闸，功能就做死了。
     */
    @Test
    void areaEffectStillSettlesOnOutOfVisionTarget() {
        World world = newWorld(8, 8);
        startCampaign(world);
        String caster = newNpc(world.token(), "视野范围A");
        String victim = newNpc(world.token(), "视野范围B");
        readyForAction(caster);
        readyForAction(victim);
        makeAlwaysHit(caster, victim);
        String casterCc = campaignCharacter(world, caster);
        campaignCharacter(world, victim);
        place(caster, world.mapId(), 0, 0);
        place(victim, world.mapId(), 0, 6);
        String skillId = newSkill("视野范围技能", 5, 3, 5, 0, 0, "AREA", "ACTIVE");
        equipSkill(caster, skillId);
        int before = healthOf(victim);

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("actionType", "SKILL_CAST");
        request.put("actorCampaignCharacterId", casterCc);
        request.put("skillId", skillId);
        request.put("releaseRowNo", 0);
        request.put("releaseColNo", 4);
        ResponseEntity<Map> resp = act(world, request);
        assertThat(resp.getStatusCode())
                .as("释放点在视野内的范围技能应当成功（溢出目标不拦）：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(healthOf(victim))
                .as("超视野的溢出目标必须照常结算伤害")
                .isLessThan(before);
    }

    /**
     * 判据 ⑦：释放点本身在视野外 → 拒绝（40972）。
     *
     * <p>use_range 给 7 让距离闸放行；释放点 (0,7) 距起点 7 > 视野 5 → 必须 40972。
     */
    @Test
    void rejectsReleasePointOutOfVision() {
        World world = newWorld(8, 8);
        startCampaign(world);
        String caster = newNpc(world.token(), "视野释放点A");
        readyForAction(caster);
        String casterCc = campaignCharacter(world, caster);
        place(caster, world.mapId(), 0, 0);
        String skillId = newSkill("视野释放点技能", 7, 1, 1, 0, 0, "AREA", "ACTIVE");
        equipSkill(caster, skillId);

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("actionType", "SKILL_CAST");
        request.put("actorCampaignCharacterId", casterCc);
        request.put("skillId", skillId);
        request.put("releaseRowNo", 0);
        request.put("releaseColNo", 7);
        assertCode(act(world, request), HttpStatus.CONFLICT, ErrorCode.TARGET_NOT_IN_VISION);
    }

    // ==================== 4. 阵营视野 ====================

    /**
     * 判据 ⑧：玩家角色**不能用 NPC 的视野**（用户口径「玩家用全体玩家视野」）。
     *
     * <p>夹具：NPC 观察者紧贴目标（(0,5)，看得见 (0,6) 的目标）；玩家角色在 (0,0)，
     * 到目标 (0,6) 距离 6 > 5。玩家角色行动时必须被拒——
     * 若实现错误地取「全体任意角色视野」，NPC 看得见就会放行，这条会翻红。
     */
    @Test
    void playerActingCannotBorrowNpcVision() {
        World world = newWorld(8, 8);
        startCampaign(world);
        // NPC 观察者贴着目标站：它一定能看见 (0,6)
        String npcWatcher = newNpc(world.token(), "视野阵营NPC");
        readyForAction(npcWatcher);
        campaignCharacter(world, npcWatcher);
        place(npcWatcher, world.mapId(), 0, 5);
        // 玩家角色：在 (0,0)，视野 5，看不到 (0,6)
        String playerToken = loginPlayer("vision_faction");
        addMember(world, userIdOf(playerToken));
        String playerCard = newPlayerCard(playerToken, "阵营玩家卡");
        ResponseEntity<Map> added = post("/api/campaigns/" + world.campaignId() + "/characters",
                Map.of("characterId", playerCard), world.token());
        assertThat(added.getStatusCode()).as("店家把玩家的卡拉进战役（用户 2026-12-19）：%s", added.getBody())
                .isEqualTo(HttpStatus.OK);
        String playerCc = data(added).get("campaignCharacterId").toString();
        place(playerCard, world.mapId(), 0, 0);
        // 目标：另一个 NPC 在 (0,6)
        String target = newNpc(world.token(), "视野阵营目标");
        readyForAction(target);
        String targetCc = campaignCharacter(world, target);
        place(target, world.mapId(), 0, 6);

        ResponseEntity<Map> resp = act(world, body(
                "actionType", "SAY",
                "actorCampaignCharacterId", playerCc,
                "sayText", "看得见吗",
                "targetCampaignCharacterId", targetCc), playerToken);
        assertCode(resp, HttpStatus.CONFLICT, ErrorCode.TARGET_NOT_IN_VISION);
    }
}

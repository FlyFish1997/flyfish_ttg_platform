package com.flyfish.prd;

import com.flyfish.prd.ai.decision.AiDecisionContext;
import com.flyfish.prd.ai.decision.AiDecisionContextBuilder;
import com.flyfish.prd.ai.decision.AiDecisionToolCatalogBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 决策协议 v2.0 第三步（PRD-04 至 PRD-07）的真实 Spring + H2 集成测试。
 * 覆盖状态取数、视野、近 5 回合历史、基础工具动态裁剪、物品与技能工具合法取值。
 */
class AiDecisionPerceptionAndToolsFlowTest extends AbstractCampaignActionTest {

    @Autowired
    AiDecisionContextBuilder contextBuilder;

    @Autowired
    AiDecisionToolCatalogBuilder toolCatalogBuilder;

    private String uid() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private String bindValidPersona(String campaignCharacterId, String characterId, String ownerUserId, String suffix) {
        String worldviewId = "aiwv-" + suffix;
        String personaId = "aiper-" + suffix;
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_worldview (worldview_id, worldview_title, creator_id, status, ai_center_worldview_id, created_at, updated_at) "
                + "values (?, ?, ?, 'ENABLED', ?, ?, ?)", worldviewId, "AI世界观-" + suffix, ownerUserId, "awv-" + suffix, now, now);
        jdbc.update("insert into public.t_persona (persona_id, persona_name, worldview_id, status, ai_center_persona_id, creator_id, created_at, updated_at) "
                + "values (?, ?, ?, 'ENABLED', ?, ?, ?, ?)", personaId, "AI人格-" + suffix, worldviewId, "aip-" + suffix, ownerUserId, now, now);
        jdbc.update("update public.t_character set persona_id = ? where character_id = ?", personaId, characterId);
        return personaId;
    }

    private String createBoundNpc(World world, String label, Map<String, Object> numbers, String suffix) {
        String characterId = newNpc(world.token(), label, numbers);
        String ccId = addCard(world, characterId);
        String ownerId = jdbc.queryForObject("select user_id from public.t_character where character_id = ?", String.class, characterId);
        bindValidPersona(ccId, characterId, ownerId, suffix);
        return ccId;
    }

    private String createBoundNpc(World world, String label, String suffix) {
        return createBoundNpc(world, label, null, suffix);
    }

    private void setOwnerPersonaForOtherNpc(String characterId, String ownerId, String suffix) {
        bindValidPersona(null, characterId, ownerId, suffix);
    }

    // ==================== PRD-04 状态 ====================

    @Test
    void stateReadsEffectiveCampaignMirrorAndAllHeldCapabilities() {
        World world = newWorld(5, 5);
        Map<String, Object> numbers = new LinkedHashMap<>();
        numbers.put("level", 3);
        numbers.put("strength", 2);
        numbers.put("constitution", 4);
        numbers.put("spirit", 2);
        numbers.put("agility", 1);
        numbers.put("charm", 3);
        String actorId = createBoundNpc(world, "状态取数守门人", numbers, suffix);
        String characterId = jdbc.queryForObject("select character_id from public.t_campaign_character where campaign_character_id = ?", String.class, actorId);
        String personaId = jdbc.queryForObject("select persona_id from public.t_character where character_id = ?", String.class, characterId);

        String professionId = "prof-" + uid().substring(0, 20);
        jdbc.update("insert into public.t_profession (profession_id, profession_name, status) values (?, ?, 'ENABLED')", professionId, "AI职业");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("update public.t_campaign_character_snapshot set level=3, profession_id=?, profession_level=4, strength=2, constitution=4, spirit_attr=2, agility=1, charm=3,"
                + " health=15, max_health=30, spirit=7, max_spirit=12, stamina=8, profession_point=5, mind=9 where campaign_character_id=?",
                professionId, actorId);

        // 装备 + 背包
        String weaponDef = uid();
        insertItem(weaponDef, "青锋长剑", "WEAPON", null, null, 1, 0, 0);
        String equipRow = uid();
        insertSnapshotItem(actorId, equipRow, weaponDef, "RIGHT_HAND", 1);
        String potionDef = uid();
        insertItem(potionDef, "疗伤药", "CONSUMABLE", 6, 1, 1, 0, 0);
        String potionRow = uid();
        insertSnapshotItem(actorId, potionRow, potionDef, null, 3);

        // 技能 / 天赋
        String skillId = uid();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, skill_desc, status, created_at, updated_at) values (?, ?, 'ACTIVE', ?, 'ENABLED', ?, ?)",
                skillId, "破甲斩", "造成伤害的主动技能", now, now);
        jdbc.update("insert into public.t_character_skill (character_skill_id, character_id, skill_id, status, created_at, updated_at) values (?, ?, ?, 'EQUIPPED', ?, ?)",
                uid(), characterId, skillId, now, now);
        jdbc.update("insert into public.t_campaign_character_skill_snapshot (campaign_character_skill_snapshot_id, campaign_character_id, source_character_skill_id, skill_id, status, created_at, updated_at) values (?, ?, ?, ?, 'EQUIPPED', ?, ?)",
                uid(), actorId, uid(), skillId, now, now);
        String talentId = uid();
        jdbc.update("insert into public.t_talent (talent_id, talent_name, talent_desc, status, created_at, updated_at) values (?, ?, ?, 'ENABLED', ?, ?)",
                talentId, "铁壁", "体质更坚韧", now, now);
        jdbc.update("insert into public.t_campaign_character_talent_snapshot (campaign_character_talent_snapshot_id, campaign_character_id, source_character_talent_id, talent_id, status, created_at, updated_at) values (?, ?, ?, ?, 'EFFECTIVE', ?, ?)",
                uid(), actorId, uid(), talentId, now, now);

        // 战役增减益：类别 DEBUFF，永久回合 -1，并带 ATTR +3 力量（应并入五维有效值）。
        String buffId = uid();
        jdbc.update("insert into public.t_buff (buff_id, buff_name, buff_desc, buff_category, duration_rounds, effect_desc, status, created_at, updated_at) values (?, ?, ?, 'DEBUFF', 2, ?, 'DISABLED', ?, ?)",
                buffId, "虚弱诅咒", "身体变得虚弱", "力量变化", now, now);
        jdbc.update("insert into public.t_buff_effect (buff_effect_id, buff_id, effect_target, attr_code, effect_value, created_at, updated_at) values (?, ?, 'ATTR', 'STRENGTH', 3, ?, ?)",
                uid(), buffId, now, now);
        jdbc.update("insert into public.t_campaign_buff (campaign_buff_id, campaign_id, target_type, target_id, buff_id, remaining_rounds, created_at, updated_at) values (?, ?, 'CHARACTER', ?, ?, -1, ?, ?)",
                uid(), world.campaignId(), actorId, buffId, now, now);

        AiDecisionContext ctx = contextBuilder.build(world.campaignId(), actorId);

        assertThat(ctx.roundNo()).isEqualTo(1);
        assertThat(ctx.npc().campaignCharacterId()).isEqualTo(actorId);
        assertThat(ctx.npc().characterId()).isEqualTo(characterId);
        assertThat(ctx.npc().characterName()).isEqualTo("状态取数守门人_" + suffix);
        assertThat(ctx.npc().personaId()).isEqualTo("aip-" + suffix);

        AiDecisionContext.State s = ctx.state();
        assertThat(s.name()).isEqualTo(ctx.npc().characterName());
        assertThat(s.level()).isEqualTo(3);
        assertThat(s.profession()).isEqualTo("AI职业");
        assertThat(s.professionLevel()).isEqualTo(4);
        assertThat(s.healthPoint()).isEqualTo(15);
        assertThat(s.maxHealthPoint()).isEqualTo(30);
        assertThat(s.spiritPoint()).isEqualTo(7);
        assertThat(s.maxSpiritPoint()).isEqualTo(12);
        assertThat(s.staminaPoint()).isEqualTo(8);
        assertThat(s.professionPoint()).isEqualTo(5);
        assertThat(s.mindPoint()).isEqualTo(9);
        assertThat(s.attributes().strength()).isEqualTo(5); // 基础 2 + 增减益 ATTR +3
        assertThat(s.attributes().constitution()).isEqualTo(4);
        assertThat(s.attributes().spirit()).isEqualTo(2);
        assertThat(s.attributes().agility()).isEqualTo(1);
        assertThat(s.attributes().charm()).isEqualTo(3);
        assertThat(s.attacked()).isFalse();
        assertThat(s.dialogued()).isFalse();
        assertThat(s.explored()).isFalse();

        assertThat(s.equipment()).singleElement().satisfies(e -> {
            assertThat(e.characterItemId()).isEqualTo(equipRow);
            assertThat(e.equipSlot()).isEqualTo("RIGHT_HAND");
            assertThat(e.equipSlotName()).isEqualTo("右手武器");
            assertThat(e.itemType()).isEqualTo("WEAPON");
            assertThat(e.itemTypeName()).isEqualTo("武器");
            assertThat(e.name()).isEqualTo("青锋长剑");
            assertThat(e.description()).isNull();
        });
        assertThat(s.items()).singleElement().satisfies(i -> {
            assertThat(i.characterItemId()).isEqualTo(potionRow);
            assertThat(i.name()).isEqualTo("疗伤药");
            assertThat(i.quantity()).isEqualTo(3);
        });
        assertThat(s.skills()).singleElement().satisfies(k -> {
            assertThat(k.skillId()).isEqualTo(skillId);
            assertThat(k.name()).isEqualTo("破甲斩");
            assertThat(k.type()).isEqualTo("ACTIVE");
            assertThat(k.typeName()).isEqualTo("主动");
            assertThat(k.description()).isEqualTo("造成伤害的主动技能");
        });
        assertThat(s.talents()).singleElement().satisfies(t -> {
            assertThat(t.name()).isEqualTo("铁壁");
            assertThat(t.description()).isEqualTo("体质更坚韧");
        });
        assertThat(s.buffs()).singleElement().satisfies(b -> {
            assertThat(b.name()).isEqualTo("虚弱诅咒");
            assertThat(b.category()).isEqualTo("DEBUFF");
            assertThat(b.categoryName()).isEqualTo("减益");
            assertThat(b.remainingRounds()).isEqualTo(-1);
            assertThat(b.description()).isEqualTo("身体变得虚弱");
        });
    }

    // ==================== PRD-05 视野 + 历史 ====================

    @Test
    void visionUsesActorFactionReachAndHistoryCoversLastFiveRoundsOnly() {
        World world = newWorld(8, 8);
        String actorId = createBoundNpc(world, "历史守门人", suffix);
        String actorChar = jdbc.queryForObject("select character_id from public.t_campaign_character where campaign_character_id=?", String.class, actorId);
        String nearId = createBoundNpc(world, "近处旅客", suffix + "n");
        String farId = createBoundNpc(world, "远处旅客", suffix + "f");
        String thirdId = createBoundNpc(world, "旁观者", suffix + "t");
        place(actorChar, world.mapId(), 2, 2);
        place(charOf(nearId), world.mapId(), 2, 4);
        place(charOf(farId), world.mapId(), 6, 6);
        place(charOf(thirdId), world.mapId(), 1, 1);
        jdbc.update("update public.t_campaign_character_snapshot set vision_range = 2 where campaign_character_id in (?, ?, ?, ?)",
                actorId, nearId, farId, thirdId);
        jdbc.update("update public.t_campaign set round_no = 7 where campaign_id = ?", world.campaignId());

        // 历史：round2 太旧；round8 尚未发生，均应排除；round3..7 在窗口内。
        LocalDateTime base = LocalDateTime.of(2026, 1, 1, 10, 0);
        String moveId = uid(), attackId = uid(), hitMeId = uid(), healId = uid(), giftId = uid(), sayId = uid();
        insertMoveAction(moveId, world.campaignId(), 3, actorId, 2, 2, base.plusMinutes(1));
        insertAttackAction(attackId, world.campaignId(), 4, actorId, nearId, 1, 4, 10, 6, base.plusMinutes(2));
        insertAttackAction(hitMeId, world.campaignId(), 5, nearId, actorId, 1, 3, 10, 7, base.plusMinutes(3));
        insertItemUseAction(healId, world.campaignId(), 6, actorId, actorId, "potion-x", 7, 12, base.plusMinutes(4));
        insertGiftAction(giftId, world.campaignId(), 7, actorId, nearId, "potion-x", base.plusMinutes(5));
        insertSayAction(sayId, world.campaignId(), 7, actorId, nearId, "城门还开着吗？", base.plusMinutes(6));
        insertExploreAction(uid(), world.campaignId(), 2, actorId, base);
        insertExploreAction(uid(), world.campaignId(), 8, actorId, base.plusMinutes(9));
        jdbc.update("insert into public.t_campaign_character_event (campaign_event_id, campaign_id, round_no, action_id, action_type, character_role, campaign_character_id, counterpart_campaign_character_id, health_before, health_after, effect_text, created_at, updated_at) values (?, ?, 5, ?, 'WEAPON_DAMAGE', 'ACTOR', ?, ?, null, null, ?, ?, ?)",
                uid(), world.campaignId(), hitMeId, nearId, actorId, "发起武器攻击", base.plusMinutes(3), base.plusMinutes(3));
        jdbc.update("insert into public.t_campaign_character_event (campaign_event_id, campaign_id, round_no, action_id, action_type, character_role, campaign_character_id, counterpart_campaign_character_id, health_before, health_after, effect_text, created_at, updated_at) values (?, ?, 5, ?, 'WEAPON_DAMAGE', 'AFFECTED', ?, ?, 10, 7, ?, ?, ?)",
                uid(), world.campaignId(), hitMeId, actorId, nearId, "受到 3 点伤害（生命 10 → 7）", base.plusMinutes(3), base.plusMinutes(3));
        jdbc.update("insert into public.t_campaign_character_event (campaign_event_id, campaign_id, round_no, action_id, action_type, character_role, campaign_character_id, counterpart_campaign_character_id, health_before, health_after, effect_text, created_at, updated_at) values (?, ?, 7, ?, 'GIVE_ITEM', 'ACTOR', ?, ?, null, null, ?, ?, ?)",
                uid(), world.campaignId(), giftId, actorId, nearId, "赠予物品给目标角色：疗伤药×2", base.plusMinutes(5), base.plusMinutes(5));
        // 其它人的行动（既非发起也未被波及）不进入行动历史
        insertAttackAction(uid(), world.campaignId(), 5, thirdId, nearId, 1, 1, 10, 9, base.plusMinutes(3).plusSeconds(1));

        // 对话：round3 自己说；round4 对自己说；round5 旁听；round6 未听且非参与者 -> 排除；round2 太旧 -> 排除。
        insertDialogue(uid(), world.campaignId(), 3, uid(), actorId, nearId, "旅人，你从哪里来？", base.plusMinutes(1));
        insertDialogue(uid(), world.campaignId(), 4, uid(), nearId, actorId, "我从北方来。", base.plusMinutes(2));
        String heardDialogue = uid();
        insertDialogue(heardDialogue, world.campaignId(), 5, uid(), thirdId, nearId, "今晚城门会关。", base.plusMinutes(3));
        jdbc.update("insert into public.t_campaign_dialogue_heard (dialogue_heard_id, campaign_id, dialogue_id, round_no, hearer_campaign_character_id, created_at, updated_at) values (?, ?, ?, 5, ?, ?, ?)",
                uid(), world.campaignId(), heardDialogue, actorId, base.plusMinutes(3), base.plusMinutes(3));
        insertDialogue(uid(), world.campaignId(), 6, uid(), thirdId, nearId, "悄悄话不该被守门人听见。", base.plusMinutes(4));
        insertDialogue(uid(), world.campaignId(), 2, uid(), actorId, nearId, "太旧的话。", base);

        AiDecisionContext ctx = contextBuilder.build(world.campaignId(), actorId);
        AiDecisionContext.State s = ctx.state();
        assertThat(s.visionCells()).isNotEmpty();
        assertThat(s.visionCells()).anySatisfy(c -> assertThat(c.row()).isEqualTo(2));
        // 按行、列升序
        List<AiDecisionContext.VisionCell> cells = s.visionCells();
        for (int i = 1; i < cells.size(); i++) {
            AiDecisionContext.VisionCell prev = cells.get(i - 1), cur = cells.get(i);
            assertThat(prev.row() < cur.row() || (prev.row() == cur.row() && prev.col() < cur.col())).isTrue();
        }
        assertThat(cells).anySatisfy(c -> {
            if (c.row() == 2 && c.col() == 2) {
                assertThat(c.passable()).isTrue();
                assertThat(c.terrainCode()).isNotNull();
            }
        });
        assertThat(s.visibleCharacters()).extracting(AiDecisionContext.VisibleCharacter::campaignCharacterId)
                .contains(nearId, thirdId).doesNotContain(actorId, farId);
        AiDecisionContext.VisibleCharacter visibleNear = s.visibleCharacters().stream()
                .filter(c -> c.campaignCharacterId().equals(nearId)).findFirst().orElseThrow();
        assertThat(visibleNear.name()).isEqualTo("近处旅客_" + suffix);
        assertThat(visibleNear.kind()).isEqualTo("NPC");
        assertThat(visibleNear.row()).isEqualTo(2);
        assertThat(visibleNear.col()).isEqualTo(4);

        assertThat(ctx.history().actions()).hasSize(6);
        List<Integer> rounds = ctx.history().actions().stream().map(AiDecisionContext.HistoryAction::roundNo).toList();
        assertThat(rounds).containsExactly(3, 4, 5, 6, 7, 7);
        String allActions = String.join("\n", ctx.history().actions().stream().map(AiDecisionContext.HistoryAction::text).toList());
        assertThat(allActions).contains("第3回合，历史守门人_" + suffix + "移动到 (2, 2)，消耗体力");
        assertThat(allActions).contains("第4回合，历史守门人_" + suffix + "空手攻击近处旅客_" + suffix + "：命中，造成 4 点伤害（目标生命 10 → 6）");
        assertThat(allActions).contains("第5回合，近处旅客_" + suffix + "发起武器攻击，波及历史守门人_" + suffix + "：受到 3 点伤害（生命 10 → 7）");
        assertThat(allActions).contains("第6回合，历史守门人_" + suffix + "使用未知物品对历史守门人_" + suffix + "：恢复 5 点生命（目标生命 7 → 12）");
        assertThat(allActions).contains("第7回合，历史守门人_" + suffix + "向近处旅客_" + suffix + "赠予了疗伤药×2");
        assertThat(allActions).contains("第7回合，历史守门人_" + suffix + "对近处旅客_" + suffix + "说：“城门还开着吗？”");
        assertThat(allActions).doesNotContain("探索了地图", "悄悄话", "太旧的话");

        assertThat(ctx.history().dialogues()).hasSize(3);
        String allDialogues = String.join("\n", ctx.history().dialogues().stream().map(AiDecisionContext.HistoryDialogue::text).toList());
        assertThat(allDialogues).contains("第3回合，历史守门人_" + suffix + "对近处旅客_" + suffix + "说：“旅人，你从哪里来？”");
        assertThat(allDialogues).contains("第4回合，近处旅客_" + suffix + "对历史守门人_" + suffix + "说：“我从北方来。”");
        assertThat(allDialogues).contains("第5回合，旁观者_" + suffix + "对近处旅客_" + suffix + "说：“今晚城门会关。”");
        assertThat(allDialogues).doesNotContain("悄悄话不该被守门人听见", "太旧的话");
    }

    // ==================== PRD-06 基础工具 ====================

    @Test
    void toolsCropByStateHpZeroOnlyEndTurnAndBaseToolsUseLegalEnums() {
        World world = newWorld(5, 5);
        String actorId = createBoundNpc(world, "工具守门人", suffix);
        String actorChar = charOf(actorId);
        String targetId = createBoundNpc(world, "邻格目标", suffix + "t");
        String targetChar = charOf(targetId);
        place(actorChar, world.mapId(), 2, 2);
        place(targetChar, world.mapId(), 2, 3);
        jdbc.update("update public.t_campaign_character_snapshot set level=3, strength=3, constitution=3, spirit=2, agility=2, charm=2, health=20, max_health=20, stamina=10, max_stamina=10, profession_point=10 where campaign_character_id in (?, ?)", actorId, targetId);

        List<Map<String, Object>> tools = toolCatalogBuilder.build(world.campaignId(), actorId);
        Map<String, Map<String, Object>> byName = byName(tools);
        assertThat(byName.keySet()).containsExactly("move", "attack", "dialogue", "explore", "end_turn");
        assertThat(names(tools)).containsExactly("move", "attack", "dialogue", "explore", "end_turn");
        // move 合法格为行 / 列的枚举且不含原地
        Map<String, Object> moveProps = props(byName.get("move"));
        assertThat(enumStrings(child(moveProps, "toRowNo"))).isNotEmpty();
        assertThat(enumStrings(child(moveProps, "toColNo"))).isNotEmpty();
        assertThat((String) child(byName.get("move"), "description")).contains("可移动格");
        // attack 目标枚举 = 邻格目标；无已装备武器时省略 characterItemId
        assertThat(enumStrings(child(props(byName.get("attack")), "targetCampaignCharacterId"))).containsExactly(targetId);
        assertThat(props(byName.get("attack"))).doesNotContainKey("characterItemId");
        // dialogue 合法对象 = 邻格目标
        assertThat(enumStrings(child(props(byName.get("dialogue")), "targetCampaignCharacterId"))).containsExactly(targetId);
        assertThat(props(byName.get("explore"))).isEmpty();
        assertThat(props(byName.get("end_turn"))).isEmpty();

        // 武器进入 attack.characterItemId 枚举（已装备且启用）
        String weaponDef = uid();
        insertItem(weaponDef, "长弓", "WEAPON", null, null, 2, 0, 1);
        String weaponRow = uid();
        insertSnapshotItem(actorId, weaponRow, weaponDef, "LEFT_HAND", 1);
        Map<String, Object> attackAfterWeapon = byName(toolCatalogBuilder.build(world.campaignId(), actorId)).get("attack");
        assertThat(enumStrings(child(props(attackAfterWeapon), "characterItemId"))).containsExactly(weaponRow);

        // 本回合已用三种基础动作 → attack / dialogue / explore 裁剪；move 仍在
        String roundNow = jdbc.queryForObject("select coalesce(round_no, 1) from public.t_campaign where campaign_id=?", String.class, world.campaignId());
        insertAttackAction(uid(), world.campaignId(), Integer.parseInt(roundNow), actorId, targetId, 1, 0, 20, 20, LocalDateTime.now());
        insertSayAction(uid(), world.campaignId(), Integer.parseInt(roundNow), actorId, targetId, "说过", LocalDateTime.now());
        insertExploreAction(uid(), world.campaignId(), Integer.parseInt(roundNow), actorId, LocalDateTime.now());
        Map<String, Map<String, Object>> afterUsed = byName(toolCatalogBuilder.build(world.campaignId(), actorId));
        assertThat(afterUsed.keySet()).containsExactly("move", "end_turn");

        // 0 血：只剩 end_turn
        setSnapshot(actorId, "health", 0);
        List<Map<String, Object>> ghostTools = toolCatalogBuilder.build(world.campaignId(), actorId);
        assertThat(names(ghostTools)).containsExactly("end_turn");
    }

    // ==================== PRD-07 物品与技能工具 ====================

    @Test
    void itemAndSkillToolsListOnlyUsableChoicesAndRequireCostItemsWhenAmbiguous() {
        World world = newWorld(6, 6);
        String actorId = createBoundNpc(world, "物品技能守门人", suffix);
        String actorChar = charOf(actorId);
        String targetId = createBoundNpc(world, "物品技能目标", suffix + "t");
        place(actorChar, world.mapId(), 2, 2);
        place(charOf(targetId), world.mapId(), 2, 3);
        jdbc.update("update public.t_campaign_character_snapshot set level=3, strength=3, constitution=3, spirit_attr=3, agility=2, charm=2, health=20, max_health=20, spirit=10, max_spirit=10, stamina=10, max_stamina=10, profession_point=10, mind=10 where campaign_character_id in (?, ?)", actorId, targetId);
        jdbc.update("update public.t_campaign set round_no = 4 where campaign_id = ?", world.campaignId());

        // 物品：治疗药水×2（可用），魔力药水×1（可用，物品消耗的另一候选），石块×1（不可用消耗品，不进 use_item）。
        String healDef = uid();
        insertItem(healDef, "治疗药水", "CONSUMABLE", 5, 1, 1, 0, 0);
        String healRow = uid();
        insertSnapshotItem(actorId, healRow, healDef, null, 2);
        String manaDef = uid();
        insertItem(manaDef, "魔力药水", "CONSUMABLE", 3, 1, 1, 0, 0);
        String manaRow = uid();
        insertSnapshotItem(actorId, manaRow, manaDef, null, 1);
        String rockDef = uid();
        insertItem(rockDef, "普通石块", "CONSUMABLE", 0, 1, 1, 0, 0);
        String rockRow = uid();
        insertSnapshotItem(actorId, rockRow, rockDef, null, 1);

        // 技能 1：祝福（ACTIVE，属性状态，资源够，无冷却）
        String blessId = uid();
        insertSkill(blessId, "祝福术", "ACTIVE", 2, 0, "SINGLE", 0, 2);
        insertSkillAttrEffect(blessId);
        insertCharacterSkill(actorChar, blessId, "EQUIPPED");

        // 技能 2：火球术（ACTIVE，伤害>0，存在物品消耗且候选 >1 → 必须 costItems）
        String fireId = uid();
        insertSkill(fireId, "火球术", "ACTIVE", 2, 0, "SINGLE", 8, 0);
        insertCharacterSkill(actorChar, fireId, "EQUIPPED");
        String costId = uid();
        jdbc.update("insert into public.t_skill_cost (skill_cost_id, skill_id, cost_type, cost_amount, amount_mode, item_type, sort_no, created_at, updated_at) values (?, ?, 'ITEM', 1, 'FIXED', 'CONSUMABLE', 0, current_timestamp, current_timestamp)", costId, fireId);

        // 技能 3：冷却中（即使可放也不出现）
        String coolId = uid();
        insertSkill(coolId, "冷却技能", "ACTIVE", 2, 0, "SINGLE", 0, 2);
        insertSkillAttrEffect(coolId);
        insertCharacterSkill(actorChar, coolId, "EQUIPPED");
        jdbc.update("insert into public.t_campaign_skill_cooldown (campaign_skill_cooldown_id, campaign_id, campaign_character_id, skill_id, ready_round_no, created_at, updated_at) values (?, ?, ?, ?, 6, current_timestamp, current_timestamp)", uid(), world.campaignId(), actorId, coolId);

        // 技能 4：被动（不出现）
        String passiveId = uid();
        insertSkill(passiveId, "被动护甲", "PASSIVE", 2, 0, "SINGLE", 0, 2);
        insertSkillAttrEffect(passiveId);
        insertCharacterSkill(actorChar, passiveId, "EQUIPPED");

        // 技能 5：资源不足（职业点 999 > 10，不出现）
        String poorId = uid();
        insertSkill(poorId, "穷者禁术", "ACTIVE", 2, 0, "SINGLE", 0, 2);
        insertSkillAttrEffect(poorId);
        insertCharacterSkill(actorChar, poorId, "EQUIPPED");
        jdbc.update("insert into public.t_skill_cost (skill_cost_id, skill_id, cost_type, cost_amount, amount_mode, sort_no, created_at, updated_at) values (?, ?, 'PROFESSION', 999, 'FIXED', 0, current_timestamp, current_timestamp)", uid(), poorId);

        // 技能 6：范围技能（AREA，合法释放点应产生 releaseRowNo / releaseColNo）
        String areaId = uid();
        insertSkill(areaId, "烈焰风暴", "ACTIVE", 3, 1, "AREA", 4, 0);
        insertSkillAttrEffect(areaId);
        insertCharacterSkill(actorChar, areaId, "EQUIPPED");

        Map<String, Map<String, Object>> byName = byName(toolCatalogBuilder.build(world.campaignId(), actorId));
        assertThat(byName.keySet()).contains("use_item", "use_skill", "give_item");
        Map<String, Object> useItemProps = props(byName.get("use_item"));
        assertThat(enumStrings(child(useItemProps, "characterItemId"))).containsExactlyInAnyOrder(healRow, manaRow);
        assertThat(enumStrings(child(useItemProps, "characterItemId"))).doesNotContain(rockRow);
        assertThat(enumStrings(child(useItemProps, "targetCampaignCharacterId"))).contains(actorId, targetId);

        Map<String, Object> useSkill = byName.get("use_skill");
        Map<String, Object> skillProps = props(useSkill);
        assertThat(enumStrings(child(skillProps, "skillId"))).containsExactlyInAnyOrder(blessId, fireId, areaId);
        assertThat(enumStrings(child(skillProps, "skillId"))).doesNotContain(coolId, passiveId, poorId);
        assertThat((List<String>) child(useSkill, "required")).contains("skillId", "costItems");
        assertThat(skillProps).containsKey("costItems");
        assertThat((String) child(child(skillProps, "costItems"), "description"))
                .contains(costId).contains(healRow).contains(manaRow).contains("火球术");
        assertThat(skillProps).containsKeys("releaseRowNo", "releaseColNo");
        assertThat(enumStrings(child(skillProps, "targetCampaignCharacterId"))).contains(actorId, targetId);
        assertThat((String) child(useSkill, "description")).contains("范围").contains("单体").contains("冷却");

        // 赠予物品包含全部背包物品（石块也可赠），不可堆叠数量上限按说明约束。
        Map<String, Object> giveProps = props(byName.get("give_item"));
        assertThat(enumStrings(child(giveProps, "characterItemId"))).containsExactlyInAnyOrder(healRow, manaRow, rockRow);
        assertThat(enumStrings(child(giveProps, "targetCampaignCharacterId"))).containsExactly(targetId);
        Map<String, Object> giveQuantity = child(giveProps, "quantity");
        assertThat(giveQuantity.get("minimum")).isEqualTo(1);

        // 用掉赠予次数后 give_item 消失，其它物品 / 技能工具不受影响。
        insertGiftAction(uid(), world.campaignId(), 4, actorId, targetId, null, LocalDateTime.now());
        assertThat(names(toolCatalogBuilder.build(world.campaignId(), actorId)))
                .contains("use_item", "use_skill").doesNotContain("give_item");

        // 把祝福术也加入冷却后，技能列表不再包含它。
        jdbc.update("insert into public.t_campaign_skill_cooldown (campaign_skill_cooldown_id, campaign_id, campaign_character_id, skill_id, ready_round_no, created_at, updated_at) values (?, ?, ?, ?, 5, current_timestamp, current_timestamp)", uid(), world.campaignId(), actorId, blessId);
        assertThat(enumStrings(child(props(byName(toolCatalogBuilder.build(world.campaignId(), actorId)).get("use_skill")), "skillId")))
                .containsExactlyInAnyOrder(fireId, areaId);
    }

    // ==================== 测试夹具 ====================

    private String charOf(String campaignCharacterId) {
        return jdbc.queryForObject("select character_id from public.t_campaign_character where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    private void insertItem(String itemId, String name, String type, Integer heal, Integer stackable,
                            Integer useRange, Integer effectRange, Integer armorPart) {
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, volume, heal_amount, stackable, use_range, effect_range, status, created_at, updated_at) "
                        + "values (?, ?, ?, 1, ?, ?, ?, ?, 'ENABLED', current_timestamp, current_timestamp)",
                itemId, name, type, heal, stackable, useRange, effectRange);
    }

    private void insertSnapshotItem(String campaignCharacterId, String rowId, String itemId, String equipSlot, int quantity) {
        jdbc.update("insert into public.t_campaign_character_item_snapshot (campaign_character_item_snapshot_id, campaign_character_id, source_character_item_id, item_id, equip_slot, quantity, status, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, 'HELD', current_timestamp, current_timestamp)",
                uid(), campaignCharacterId, rowId, itemId, equipSlot, quantity);
    }

    private void insertSkill(String skillId, String name, String type, Integer useRange, Integer effectRange,
                             String rangeType, Integer damageValue, Integer buffDuration) {
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, damage_value, buff_duration_rounds, cooldown_rounds, use_range, effect_range, range_type, status, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, 0, ?, ?, ?, 'ENABLED', current_timestamp, current_timestamp)",
                skillId, name, type, damageValue, buffDuration, useRange, effectRange, rangeType);
    }

    private void insertSkillAttrEffect(String skillId) {
        jdbc.update("insert into public.t_attr_value (attr_value_id, owner_type, owner_id, attr_code, num_value, status, created_at, updated_at) values (?, 'SKILL', ?, 'STRENGTH', 2, 'ENABLED', current_timestamp, current_timestamp)",
                uid(), skillId);
    }

    private void insertCharacterSkill(String characterId, String skillId, String status) {
        jdbc.update("insert into public.t_character_skill (character_skill_id, character_id, skill_id, status, created_at, updated_at) values (?, ?, ?, ?, current_timestamp, current_timestamp)",
                uid(), characterId, skillId, status);
    }

    private void insertAction(String actionId, String campaignId, int roundNo, String type, String actor, String target,
                              String itemId, String skillId, Integer fromRow, Integer fromCol, Integer toRow, Integer toCol,
                              Integer hit, Integer damage, Integer hpBefore, Integer hpAfter, String sayText, LocalDateTime at) {
        jdbc.update("insert into public.t_campaign_action (action_id, campaign_id, round_no, action_type, actor_campaign_character_id, target_campaign_character_id, item_id, skill_id, from_row_no, from_col_no, to_row_no, to_col_no, stamina_cost, is_hit, damage_value, health_before, health_after, say_text, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                actionId, campaignId, roundNo, type, actor, target, itemId, skillId, fromRow, fromCol, toRow, toCol,
                "MOVE".equals(type) ? 1 : null, hit, damage, hpBefore, hpAfter, sayText, at, at);
    }

    private void insertMoveAction(String id, String campaignId, int round, String actor, int toRow, int toCol, LocalDateTime at) {
        insertAction(id, campaignId, round, "MOVE", actor, null, null, null, null, null, toRow, toCol, null, null, null, null, null, at);
    }

    private void insertAttackAction(String id, String campaignId, int round, String actor, String target, int hit, int damage,
                                    int hpBefore, int hpAfter, LocalDateTime at) {
        insertAction(id, campaignId, round, "WEAPON_DAMAGE", actor, target, null, null, null, null, null, null,
                hit, damage, hpBefore, hpAfter, null, at);
    }

    private void insertItemUseAction(String id, String campaignId, int round, String actor, String target, String itemId,
                                     int hpBefore, int hpAfter, LocalDateTime at) {
        insertAction(id, campaignId, round, "ITEM_USE", actor, target, itemId, null, null, null, null, null,
                null, null, hpBefore, hpAfter, null, at);
    }

    private void insertGiftAction(String id, String campaignId, int round, String actor, String target, String itemId, LocalDateTime at) {
        insertAction(id, campaignId, round, "GIVE_ITEM", actor, target, itemId, null, null, null, null, null,
                null, null, null, null, null, at);
    }

    private void insertSayAction(String id, String campaignId, int round, String actor, String target, String text, LocalDateTime at) {
        insertAction(id, campaignId, round, "SAY", actor, target, null, null, null, null, null, null,
                null, null, null, null, text, at);
    }

    private void insertExploreAction(String id, String campaignId, int round, String actor, LocalDateTime at) {
        insertAction(id, campaignId, round, "EXPLORE", actor, null, null, null, null, null, null, null,
                null, null, null, null, null, at);
    }

    private void insertDialogue(String dialogueId, String campaignId, int roundNo, String actionId, String speaker,
                                String listener, String sayText, LocalDateTime at) {
        jdbc.update("insert into public.t_campaign_dialogue (dialogue_id, campaign_id, round_no, action_id, speaker_campaign_character_id, listener_campaign_character_id, say_text, heard_count, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?, 0, ?, ?)",
                dialogueId, campaignId, roundNo, actionId, speaker, listener, sayText, at, at);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Map<String, Object>> byName(List<Map<String, Object>> tools) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (Map<String, Object> tool : tools) {
            result.put((String) child(tool, "name"), tool);
        }
        return result;
    }

    private List<String> names(List<Map<String, Object>> tools) {
        return tools.stream().map(t -> (String) child(t, "name")).toList();
    }

    @SuppressWarnings("unchecked")
    private <T> T child(Map<String, Object> tool, String key) {
        if (tool.containsKey("function")) {
            Map<String, Object> function = (Map<String, Object>) tool.get("function");
            if ("name".equals(key) || "description".equals(key)) {
                return (T) function.get(key);
            }
            Map<String, Object> parameters = (Map<String, Object>) function.get("parameters");
            if ("parameters".equals(key)) {
                return (T) parameters;
            }
            if ("properties".equals(key)) {
                return (T) parameters.get("properties");
            }
            if ("required".equals(key)) {
                return (T) parameters.get("required");
            }
        }
        return (T) tool.get(key);
    }

    private Map<String, Object> props(Map<String, Object> tool) {
        Map<?, ?> function = (Map<?, ?>) tool.get("function");
        Map<?, ?> parameters = (Map<?, ?>) function.get("parameters");
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) parameters.get("properties");
        return properties;
    }

    @SuppressWarnings("unchecked")
    private List<String> enumStrings(Map<String, Object> prop) {
        Object values = prop == null ? null : prop.get("enum");
        assertThat(values).isInstanceOf(List.class);
        return ((List<Object>) values).stream().map(String::valueOf).toList();
    }
}

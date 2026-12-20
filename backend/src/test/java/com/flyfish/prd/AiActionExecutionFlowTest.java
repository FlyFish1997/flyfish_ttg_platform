package com.flyfish.prd;

import com.flyfish.prd.ai.decision.AiDecisionActionExecutor;
import com.flyfish.prd.ai.decision.AiDecisionActionExecutor.AiActionResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PRD-08：内部 AI 行动执行入口。覆盖 8 种工具经同一引擎真实执行与业务拒绝整体回滚。
 */
class AiActionExecutionFlowTest extends AbstractCampaignActionTest {

    @Autowired
    AiDecisionActionExecutor executor;

    private String uid() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private void seedStats(String characterId, int health) {
        setChar(characterId, "level", 3);
        setChar(characterId, "health_point", health);
        setChar(characterId, "max_health_point", health);
        setChar(characterId, "spirit_point", 20);
        setChar(characterId, "max_spirit_point", 20);
        setChar(characterId, "stamina_point", 100);
        setChar(characterId, "max_stamina_point", 100);
        setChar(characterId, "profession_point", 10);
        setChar(characterId, "mind_point", 10);
    }

    private String insertItem(String name, String type, Integer heal, Integer stackable) {
        String itemId = uid();
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, volume, heal_amount, stackable, use_range, effect_range, status, created_at, updated_at) "
                        + "values (?, ?, ?, 1, ?, ?, 0, 0, 'ENABLED', current_timestamp, current_timestamp)",
                itemId, name, type, heal, stackable);
        return itemId;
    }

    private void insertHeldItem(String rowId, String campaignCharacterId, String characterId, String itemId, int quantity, String slot) {
        jdbc.update("insert into public.t_character_item (character_item_id, character_id, item_id, equip_slot, quantity, status, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, 'HELD', current_timestamp, current_timestamp)",
                rowId, characterId, itemId, slot, quantity);
        jdbc.update("insert into public.t_campaign_character_item_snapshot (campaign_character_item_snapshot_id, campaign_character_id, source_character_item_id, item_id, equip_slot, quantity, status, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, 'HELD', current_timestamp, current_timestamp)",
                uid(), campaignCharacterId, rowId, itemId, slot, quantity);
    }

    private void insertSkill(String skillId, String name, String type, int damageValue, int useRange, int effectRange) {
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, damage_value, buff_duration_rounds, cooldown_rounds, use_range, effect_range, range_type, status, created_at, updated_at) "
                        + "values (?, ?, ?, ?, 2, 0, ?, ?, 'SINGLE', 'ENABLED', current_timestamp, current_timestamp)",
                skillId, name, type, damageValue, useRange, effectRange);
    }

    private void linkSkill(String characterId, String skillId) {
        jdbc.update("insert into public.t_character_skill (character_skill_id, character_id, skill_id, status, created_at, updated_at) values (?, ?, ?, 'EQUIPPED', current_timestamp, current_timestamp)",
                uid(), characterId, skillId);
    }

    private Map<String, Object> args(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }

    @Test
    void allEightToolsExecuteThroughRealEngineWithNormalSideEffectsAndSystemAudit() {
        World world = newWorld(5, 5);
        String actorChar = newNpc(world.token(), "AI执行者", null);
        String targetChar = newNpc(world.token(), "AI目标", null);
        seedStats(actorChar, 100);
        seedStats(targetChar, 100);
        String actor = addCard(world, actorChar);
        String target = addCard(world, targetChar);
        place(actorChar, world.mapId(), 2, 2);
        place(targetChar, world.mapId(), 2, 3);
        jdbc.update("update public.t_campaign_character_snapshot set level=3, strength=3, constitution=3, spirit_attr=3, agility=2, charm=2, health=15, max_health=100, spirit=20, max_spirit=20, stamina=100, max_stamina=100, profession_point=10, mind=10, vision_range=5 where campaign_character_id in (?, ?)", actor, target);

        // 武器 + 治疗药水（实际持有行与副本行都存在）
        String bagId = uid();
        jdbc.update("insert into public.t_item (item_id, item_name, item_type, volume, capacity, status, created_at, updated_at) "
                + "values (?, 'AI背包', 'BACKPACK', 1, 10, 'ENABLED', current_timestamp, current_timestamp)", bagId);
        insertHeldItem(uid(), actor, actorChar, bagId, 1, "BACKPACK");
        insertHeldItem(uid(), target, targetChar, bagId, 1, "BACKPACK");
        String swordId = insertItem("AI长剑", "WEAPON", null, null);
        String swordRow = uid();
        insertHeldItem(swordRow, actor, actorChar, swordId, 1, "RIGHT_HAND");
        String potionId = insertItem("AI治疗药水", "CONSUMABLE", 5, 1);
        String potionRow = uid();
        insertHeldItem(potionRow, actor, actorChar, potionId, 3, null);

        // 两个技能：状态型祝福走 SKILL_CAST；纯伤害火球走 SKILL_DAMAGE
        String blessId = uid();
        insertSkill(blessId, "AI祝福术", "ACTIVE", 0, 2, 0);
        jdbc.update("insert into public.t_attr_value (attr_value_id, owner_type, owner_id, attr_code, num_value, status, created_at, updated_at) values (?, 'SKILL', ?, 'STRENGTH', 2, 'ENABLED', current_timestamp, current_timestamp)", uid(), blessId);
        linkSkill(actorChar, blessId);
        String fireId = uid();
        insertSkill(fireId, "AI火球术", "ACTIVE", 5, 4, 0);
        linkSkill(actorChar, fireId);

        // 1 attack（带已装备武器）
        AiActionResult attack = executor.execute(world.campaignId(), actor, "attack", args("targetCampaignCharacterId", target, "characterItemId", swordRow));
        assertThat(attack.success()).as(attack.message()).isTrue();
        assertThat(attack.actionType()).isEqualTo("WEAPON_DAMAGE");

        // 2 dialogue（真实进入对话表与气泡派生数据）
        AiActionResult say = executor.execute(world.campaignId(), actor, "dialogue", args("sayText", "AI 向你问好", "targetCampaignCharacterId", target));
        assertThat(say.success()).as(say.message()).isTrue();
        assertThat(say.actionType()).isEqualTo("SAY");
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_dialogue where campaign_id=? and speaker_campaign_character_id=? and say_text='AI 向你问好'", Integer.class, world.campaignId(), actor)).isEqualTo(1);

        // 3 explore
        assertThat(executor.execute(world.campaignId(), actor, "explore", Map.of()).success()).isTrue();

        // 4 give_item：背包物品转给邻格目标
        AiActionResult give = executor.execute(world.campaignId(), actor, "give_item", args("characterItemId", potionRow, "targetCampaignCharacterId", target, "quantity", 1));
        assertThat(give.success()).as(give.message()).isTrue();
        assertThat(give.actionType()).isEqualTo("GIVE_ITEM");
        assertThat(jdbc.queryForObject("select coalesce(sum(quantity),0) from public.t_campaign_character_item_snapshot where campaign_character_id=? and item_id=?", Integer.class, target, potionId)).isEqualTo(1);

        // 5 use_item：对自己使用治疗药水
        AiActionResult useItem = executor.execute(world.campaignId(), actor, "use_item", args("characterItemId", potionRow));
        assertThat(useItem.success()).as(useItem.message()).isTrue();
        assertThat(useItem.actionType()).isEqualTo("ITEM_USE");
        List<Map<String, Object>> itemActions = jdbc.queryForList("select health_before, health_after from public.t_campaign_action where action_id=?", useItem.actionId());
        assertThat(itemActions.get(0).get("HEALTH_BEFORE")).isEqualTo(15);
        assertThat(itemActions.get(0).get("HEALTH_AFTER")).isEqualTo(20);

        // 6 use_skill：状态技能（SKILL_CAST）
        AiActionResult bless = executor.execute(world.campaignId(), actor, "use_skill", args("skillId", blessId));
        assertThat(bless.success()).as(bless.message()).isTrue();
        assertThat(bless.actionType()).isEqualTo("SKILL_CAST");
        // 7 use_skill：纯伤害技能（SKILL_DAMAGE）
        AiActionResult fire = executor.execute(world.campaignId(), actor, "use_skill", args("skillId", fireId, "targetCampaignCharacterId", target));
        assertThat(fire.success()).as(fire.message()).isTrue();
        assertThat(fire.actionType()).isEqualTo("SKILL_DAMAGE");

        // 8 move
        AiActionResult move = executor.execute(world.campaignId(), actor, "move", args("toRowNo", 1, "toColNo", 1));
        assertThat(move.success()).as(move.message()).isTrue();
        assertThat(move.actionType()).isEqualTo("MOVE");
        // 9 end_turn
        AiActionResult end = executor.execute(world.campaignId(), actor, "end_turn", Map.of());
        assertThat(end.success()).as(end.message()).isTrue();
        assertThat(end.actionType()).isEqualTo("END_TURN");

        List<String> types = jdbc.queryForList("select action_type from public.t_campaign_action where campaign_id=? order by created_at, action_id", String.class, world.campaignId());
        assertThat(types).contains("WEAPON_DAMAGE", "SAY", "EXPLORE", "GIVE_ITEM", "ITEM_USE", "SKILL_CAST", "SKILL_DAMAGE", "MOVE", "END_TURN");
        // 角色事件也正常产生
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_character_event where campaign_id=? and action_id=?", Integer.class, world.campaignId(), useItem.actionId())).isGreaterThanOrEqualTo(1);
        // AI 动作的操作日志记为 SYSTEM，而不是店家代打
        Integer systemLogs = jdbc.queryForObject("select count(*) from public.t_operation_log where operator_id='SYSTEM' and action_type='ITEM_USE'", Integer.class);
        assertThat(systemLogs).isGreaterThanOrEqualTo(1);
    }

    @Test
    void nonCurrentPausedGhostAndIllegalToolCallsRejectAndRollbackWithoutResiduals() {
        World world = newWorld(5, 5);
        String actorChar = newNpc(world.token(), "AI规则者", null);
        String otherChar = newNpc(world.token(), "另一角色", null);
        seedStats(actorChar, 20);
        seedStats(otherChar, 20);
        String actor = addCard(world, actorChar);
        String other = addCard(world, otherChar);
        place(actorChar, world.mapId(), 2, 2);
        place(otherChar, world.mapId(), 2, 4);
        jdbc.update("update public.t_campaign_character_snapshot set level=3, strength=3, constitution=3, spirit_attr=3, agility=2, charm=2, health=20, max_health=20, spirit=10, max_spirit=10, stamina=10, max_stamina=10, profession_point=10, mind=10, vision_range=5 where campaign_character_id in (?, ?)", actor, other);
        jdbc.update("update public.t_campaign set status='ONGOING' where campaign_id=?", world.campaignId());
        setTurnOrder(actor, 1);
        setTurnOrder(other, 2);

        int beforeActions = jdbc.queryForObject("select count(*) from public.t_campaign_action where campaign_id=?", Integer.class, world.campaignId());

        // 非当前行动者：即使绕过人类权限也不得行动
        AiActionResult wrongTurn = executor.execute(world.campaignId(), other, "move", args("toRowNo", 2, "toColNo", 3));
        assertThat(wrongTurn.success()).isFalse();
        assertThat(wrongTurn.errorCode()).isEqualTo(40948);

        // 暂停中：所有动作拒绝
        jdbc.update("update public.t_campaign set status='PAUSED' where campaign_id=?", world.campaignId());
        AiActionResult paused = executor.execute(world.campaignId(), actor, "explore", Map.of());
        assertThat(paused.success()).isFalse();
        assertThat(paused.errorCode()).isEqualTo(40902);
        jdbc.update("update public.t_campaign set status='ONGOING' where campaign_id=?", world.campaignId());

        // 非法工具/参数与规则拒绝：整体回滚，无行动记录、无状态变化
        String oldStamina = jdbc.queryForObject("select cast(stamina as varchar) from public.t_campaign_character_snapshot where campaign_character_id=?", String.class, actor);
        AiActionResult badTool = executor.execute(world.campaignId(), actor, "teleport", Map.of());
        assertThat(badTool.success()).isFalse();
        AiActionResult badArgs = executor.execute(world.campaignId(), actor, "move", args("toRowNo", 99, "toColNo", 99, "extra", 1));
        assertThat(badArgs.success()).isFalse();
        AiActionResult badRule = executor.execute(world.campaignId(), actor, "move", args("toRowNo", 99, "toColNo", 99));
        assertThat(badRule.success()).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_action where campaign_id=?", Integer.class, world.campaignId())).isEqualTo(beforeActions);
        assertThat(jdbc.queryForObject("select cast(stamina as varchar) from public.t_campaign_character_snapshot where campaign_character_id=?", String.class, actor)).isEqualTo(oldStamina);

        // 0 血：除 end_turn 外全部拒绝；end_turn 仍可执行
        setSnapshot(actor, "health", 0);
        AiActionResult ghostMove = executor.execute(world.campaignId(), actor, "move", args("toRowNo", 1, "toColNo", 1));
        assertThat(ghostMove.success()).isFalse();
        assertThat(ghostMove.errorCode()).isEqualTo(40916);
        AiActionResult ghostEnd = executor.execute(world.campaignId(), actor, "end_turn", Map.of());
        assertThat(ghostEnd.success()).as(ghostEnd.message()).isTrue();
    }
}

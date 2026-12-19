package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 战役层动作测试的公共夹具（**本批新增**，只写新文件，不改既有测试基建）。
 *
 * <p>背景：2026-12-05 用户裁定删除整个战斗功能（界面 / 对外接口 / 依赖战斗的测试），
 * 动作的唯一入口只剩 {@code POST /api/campaigns/{campaignId}/actions}（六类 + END_TURN）。
 * 被删掉的 23 个测试里覆盖的**仍存在的功能**由 {@code Campaign*ActionFlowTest} 系列补回。
 *
 * <p>本类只复用 {@link AbstractApiTest} 已有能力（{@code post/get/data/dataList/jdbc/suffix/login}
 * 与 {@code createShopAndLogin/createUserAndLogin/fixtureRaceId}），**不自建 HTTP 客户端**；
 * 不引用战斗表（{@code T_BATTLE*}）与战斗实体，动作上下文一律按「无进行中战斗的战役层分支」走。
 *
 * <p>数据自包含：每个用例通过 {@link #newWorld()} 自己造 店家 → 剧本 → 章节 → 书架 → 地图 → 战役，
 * 名称都带 {@link AbstractApiTest#suffix}，同库并发执行不冲突。
 */
abstract class AbstractCampaignActionTest extends AbstractApiTest {

    protected static final String FIGHTABLE = "FIGHTABLE";
    protected static final String UNFIGHTABLE = "UNFIGHTABLE";
    protected static final String ACTIVE = "ACTIVE";

    /** 一套夹具世界：店家令牌 + 剧本 / 章节 / 地图 / 战役（战役在建图之后建，地图镜像与格增减益模板才会物化）。 */
    protected record World(String token, String scenarioId, String chapterId, String mapId,
                           String campaignId, int rowCount, int colCount) {

        World withCampaign(String newCampaignId) {
            return new World(token, scenarioId, chapterId, mapId, newCampaignId, rowCount, colCount);
        }
    }

    /** 同一用例里可能造多个世界（负控要独立账号），登录名用自增序号隔离。 */
    private int worldSeq;

    // ==================== 世界 ====================

    protected World newWorld() {
        return newWorld(3, 3);
    }

    protected World newWorld(int rows, int cols) {
        return openCampaign(newShell(rows, cols));
    }

    /** 半成品世界：只有店家 / 剧本 / 章节 / 地图，**还没有战役**（建筑与格增减益模板要在建战役之前挂）。 */
    protected World newShell(int rows, int cols) {
        int seq = worldSeq++;
        String token = createShopAndLogin("it_ca_shop_" + seq + "_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "战役动作剧本_" + seq + "_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "战役动作书架_" + seq + "_" + suffix), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "战役动作地图_" + seq + "_" + suffix,
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token)).get("mapId").toString();
        return new World(token, scenarioId, chapterId, mapId, null, rows, cols);
    }

    /** 建战役（地图已存在 → 建团时物化地图镜像与 T_MAP_CELL_BUFF 模板）。 */
    protected World openCampaign(World shell) {
        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "战役动作团_" + suffix + "_" + newId("c"),
                "scenarioId", shell.scenarioId()), shell.token())).get("campaignId").toString();
        return shell.withCampaign(campaignId);
    }

    /** 开始一场把战役推到 ONGOING（战役层动作与行动顺序结算的前置闸门）。 */
    protected void startCampaign(World world) {
        String status = jdbc.queryForObject("select status from public.t_campaign where campaign_id = ?",
                String.class, world.campaignId());
        if ("ONGOING".equals(status)) {
            return;
        }
        String sessionId = data(post("/api/campaigns/" + world.campaignId() + "/sessions",
                Map.of(), world.token())).get("sessionId").toString();
        assertThat(post("/api/sessions/" + sessionId + "/start", null, world.token()).getStatusCode())
                .as("开始场次应当成功").isEqualTo(HttpStatus.OK);
    }

    /** 结算行动顺序（POST /api/campaigns/{id}/initiative，契约 §1.1）。 */
    protected Map<String, Object> settleInitiative(World world) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/initiative",
                null, world.token());
        assertThat(resp.getStatusCode()).as("结算行动顺序应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    // ==================== 角色卡与战役角色卡 ====================

    /** 建 NPC 卡并启用（启用后才有资格被拉进战役）。 */
    protected String newNpc(String token, String label) {
        return newNpc(token, label, null);
    }

    /** 建 NPC 卡并启用；可带建卡数值（等级 / 五属性，建卡接口收这些字段）。 */
    protected String newNpc(String token, String label, Map<String, Object> numbers) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("characterName", label + "_" + suffix);
        request.put("gender", "M");
        request.put("raceId", fixtureRaceId());
        if (numbers != null) {
            request.putAll(numbers);
        }
        String characterId = data(post("/api/npc-characters", request, token)).get("characterId").toString();
        ResponseEntity<Map> enabled = post("/api/npc-characters/" + characterId + "/enable", null, token);
        assertThat(enabled.getStatusCode()).as("启用 NPC 卡应当成功：%s", enabled.getBody())
                .isEqualTo(HttpStatus.OK);
        return characterId;
    }

    /** 建固定物建筑卡（NPC 新建口 + characterKind）。 */
    protected String newFixedBuildingCard(String token, String label) {
        return data(post("/api/npc-characters", body(
                "characterName", label + "_" + suffix, "characterKind", "FIXED_BUILDING"), token))
                .get("characterId").toString();
    }

    /** 建玩家卡并启用。 */
    protected String newPlayerCard(String playerToken, String label) {
        String characterId = data(post("/api/characters", body(
                "characterName", label + "_" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1), playerToken))
                .get("characterId").toString();
        post("/api/characters/" + characterId + "/enable", null, playerToken);
        return characterId;
    }

    /** 拉卡进战役（真实接口，NPC 会镜像）→ 战役角色卡 ID。 */
    protected String addCard(World world, String characterId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/characters",
                Map.of("characterId", characterId), world.token());
        assertThat(resp.getStatusCode()).as("拉卡进战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        String id = data(resp).get("campaignCharacterId").toString();
        designateNpcForLegacyTurnTests(id, characterId);
        return id;
    }

    /** 战役角色卡直插库（不镜像；数值读写都落实际卡，适合只验战役层规则的用例）。 */
    protected String campaignCharacter(World world, String characterId) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                id, world.campaignId(), characterId, ACTIVE, FIGHTABLE, now, now);
        designateNpcForLegacyTurnTests(id, characterId);
        return id;
    }

    /**
     * 旧用例只需验证回合 / 动作机制（不是行动排序范围）：把夹具里的 NPC 记为「主持人指定参与」，
     * 使它在没有玩家同图时仍参与排序。用户 2026-12-19 的新默认口径由
     * {@code Batch125TurnScopeFlowTest} 专门覆盖（那里不经本辅助，保持未指定）。
     */
    private void designateNpcForLegacyTurnTests(String campaignCharacterId, String characterId) {
        Integer npc = jdbc.queryForObject(
                "select count(*) from public.t_character where character_id = ? and character_kind = 'NPC'",
                Integer.class, characterId);
        if (npc != null && npc > 0) {
            jdbc.update("update public.t_campaign_character set turn_designated = 1"
                    + " where campaign_character_id = ?", campaignCharacterId);
        }
    }

    protected void setTurnOrder(String campaignCharacterId, int turnOrder) {
        jdbc.update("update public.t_campaign_character set turn_order = ?, updated_at = ?"
                + " where campaign_character_id = ?", turnOrder, LocalDateTime.now(), campaignCharacterId);
    }

    protected Integer turnOrderOf(String campaignCharacterId) {
        return jdbc.queryForObject("select turn_order from public.t_campaign_character"
                + " where campaign_character_id = ?", Integer.class, campaignCharacterId);
    }

    protected String combatStatusOf(String campaignCharacterId) {
        return jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    // ==================== 数值 / 位置 ====================

    /** 写实际角色卡的一个数值列（列名只由测试代码写死；夹具直插是仓库既有做法）。 */
    protected void setChar(String characterId, String column, Object value) {
        jdbc.update("update public.t_character set " + column + " = ?, updated_at = ? where character_id = ?",
                value, LocalDateTime.now(), characterId);
    }

    protected int charInt(String characterId, String column) {
        Integer value = jdbc.queryForObject("select " + column + " from public.t_character where character_id = ?",
                Integer.class, characterId);
        return value == null ? 0 : value;
    }

    /** 写 NPC 镜像副本的一个数值列。 */
    protected void setSnapshot(String campaignCharacterId, String column, Object value) {
        jdbc.update("update public.t_campaign_character_snapshot set " + column + " = ?, updated_at = ?"
                + " where campaign_character_id = ?", value, LocalDateTime.now(), campaignCharacterId);
    }

    protected int snapshotInt(String campaignCharacterId, String column) {
        Integer value = jdbc.queryForObject("select coalesce(" + column + ", 0)"
                + " from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, campaignCharacterId);
        return value == null ? 0 : value;
    }

    /** 给「只关心公式」的角色一份可行动基线：1 级、属性全 0、生命 20 / 体力 10 / 职业点 10。 */
    protected void readyForAction(String characterId) {
        setChar(characterId, "level", 1);
        setChar(characterId, "strength", 0);
        setChar(characterId, "constitution", 0);
        setChar(characterId, "spirit", 0);
        setChar(characterId, "agility", 0);
        setChar(characterId, "charm", 0);
        setChar(characterId, "health_point", 20);
        setChar(characterId, "max_health_point", 100);
        setChar(characterId, "stamina_point", 10);
        setChar(characterId, "max_stamina_point", 10);
        setChar(characterId, "profession_point", 10);
        setChar(characterId, "mind_point", 10);
        setChar(characterId, "action_point", 1);
    }

    /**
     * 保证命中：命中值 = max(0, 守方三项 − 攻方三项) = 0，1d20 恒 ≥ 0。
     * 抬攻方敏捷 / 魅力并把守方三项清零；**不碰攻方力量**（伤害公式要用）。
     */
    protected void makeAlwaysHit(String attackerId, String defenderId) {
        setChar(attackerId, "agility", 30);
        setChar(attackerId, "charm", 30);
        setChar(defenderId, "strength", 0);
        setChar(defenderId, "agility", 0);
        setChar(defenderId, "charm", 0);
    }

    /** 保证不中（除 20 大成功）：命中值 = max(0, 守方三项 − 攻方三项) = 20，仅 20 必中。 */
    protected void makeAlwaysMiss(String attackerId, String defenderId) {
        setChar(attackerId, "agility", 0);
        setChar(attackerId, "strength", 0);
        setChar(attackerId, "charm", 0);
        setChar(defenderId, "agility", 30);
        setChar(defenderId, "strength", 0);
        setChar(defenderId, "charm", 0);
    }

    /** 保证不中且不受 20 大成功影响：命中值 = 21。 */
    protected void makeNeverHit(String attackerId, String defenderId) {
        setChar(attackerId, "strength", 0);
        setChar(attackerId, "agility", 0);
        setChar(attackerId, "charm", 0);
        setChar(defenderId, "strength", 7);
        setChar(defenderId, "agility", 7);
        setChar(defenderId, "charm", 7);
    }

    protected void place(String characterId, String mapId, int rowNo, int colNo) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo, now, now);
    }

    protected void movePosition(String characterId, String mapId, int rowNo, int colNo) {
        jdbc.update("update public.t_character_position set row_no = ?, col_no = ?, updated_at = ?"
                + " where character_id = ? and map_id = ?", rowNo, colNo, LocalDateTime.now(), characterId, mapId);
    }

    protected int healthOf(String characterId) {
        return charInt(characterId, "health_point");
    }

    // ==================== 战役 / 回合 ====================

    protected void setCampaignSeed(World world, int seed) {
        jdbc.update("update public.t_campaign set random_seed = ? where campaign_id = ?",
                seed, world.campaignId());
    }

    protected void setCampaignRound(World world, int roundNo) {
        jdbc.update("update public.t_campaign set round_no = ? where campaign_id = ?",
                roundNo, world.campaignId());
    }

    protected int campaignRound(World world) {
        return jdbc.queryForObject("select coalesce(round_no, 0) from public.t_campaign where campaign_id = ?",
                Integer.class, world.campaignId());
    }

    protected int actionCount(World world) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_action where campaign_id = ?",
                Integer.class, world.campaignId());
    }

    protected int actionCountOfType(World world, String actionType) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_action"
                + " where campaign_id = ? and action_type = ?", Integer.class, world.campaignId(), actionType);
    }

    // ==================== 技能 / 物品 / 增减益定义（夹具直插） ====================

    protected String newSkill(String label, int damageValue) {
        return newSkill(label, 1, 0, damageValue, 0, 0, "SINGLE", "ACTIVE");
    }

    protected String newSkill(String label, int useRange, int effectRange, int damageValue,
                              int buffDurationRounds, int cooldownRounds, String rangeType, String skillType) {
        String skillId = newId("s");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill"
                        + " (skill_id, skill_name, skill_type, damage_value, use_range, effect_range,"
                        + " buff_duration_rounds, cooldown_rounds, range_type, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, 'ENABLED', ?, ?)",
                skillId, label + "_" + suffix, skillType, damageValue, useRange, effectRange,
                buffDurationRounds, cooldownRounds, rangeType, now, now);
        return skillId;
    }

    protected void setSkill(String skillId, String column, Object value) {
        jdbc.update("update public.t_skill set " + column + " = ? where skill_id = ?", value, skillId);
    }

    /** 装配技能（t_character_skill，status = EQUIPPED）。 */
    protected void equipSkill(String characterId, String skillId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, 'EQUIPPED', ?, ?)", newId("cs"), characterId, skillId, now, now);
    }

    protected String newItem(String label, String itemType, Integer healAmount, Integer weaponDamage,
                             Integer attackRange, Integer useRange, Integer effectRange,
                             int stackable, int reviveEffect) {
        String itemId = newId("it");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item"
                        + " (item_id, item_name, item_type, volume, heal_amount, weapon_damage, attack_range,"
                        + " use_range, effect_range, stackable, revive_effect, status, created_at, updated_at)"
                        + " values (?, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?, 'ENABLED', ?, ?)",
                itemId, label + "_" + suffix, itemType, healAmount, weaponDamage, attackRange,
                useRange, effectRange, stackable, reviveEffect, now, now);
        return itemId;
    }

    protected String newConsumable(String label, int healAmount) {
        return newItem(label, "CONSUMABLE", healAmount, null, null, 1, 0, 1, 0);
    }

    protected String newReviveConsumable(String label, int healAmount) {
        return newItem(label, "CONSUMABLE", healAmount, null, null, 1, 0, 1, 1);
    }

    protected String newWeapon(String label, int weaponDamage, int attackRange) {
        return newItem(label, "WEAPON", null, weaponDamage, attackRange, null, null, 0, 0);
    }

    /** 给角色一条持有行，返回 character_item_id（请求里传它）。 */
    protected String giveItem(String characterId, String itemId, int quantity, String equipSlot) {
        String id = newId("ci");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, equip_slot, quantity, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, 'HELD', ?, ?)",
                id, characterId, itemId, equipSlot, quantity, now, now);
        return id;
    }

    protected String giveItem(String characterId, String itemId, int quantity) {
        return giveItem(characterId, itemId, quantity, null);
    }

    protected int itemQuantity(String characterItemId) {
        Integer quantity = jdbc.queryForObject("select quantity from public.t_character_item"
                + " where character_item_id = ?", Integer.class, characterItemId);
        return quantity == null ? 0 : quantity;
    }

    protected String itemStatus(String characterItemId) {
        return jdbc.queryForObject("select status from public.t_character_item"
                + " where character_item_id = ?", String.class, characterItemId);
    }

    /** 建增减益定义（真实接口；effects = [{effectTarget, attrCode?, effectValue}]）。 */
    protected String newBuff(World world, String label, String category, int durationRounds,
                             List<Map<String, Object>> effects, Integer affectBuilding) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("buffName", label + "_" + suffix);
        request.put("buffCategory", category);
        request.put("durationRounds", durationRounds);
        request.put("effects", effects);
        if (affectBuilding != null) {
            request.put("affectBuilding", affectBuilding);
        }
        ResponseEntity<Map> resp = post("/api/buffs", request, world.token());
        assertThat(resp.getStatusCode()).as("建增减益应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buffId").toString();
    }

    /** 一条属性类效果（effect_target = ATTR）。 */
    protected Map<String, Object> attrEffect(String attrCode, int value) {
        return Map.of("effectTarget", "ATTR", "attrCode", attrCode, "effectValue", value);
    }

    /** 一条即时效果（effect_target = HEALTH_POINT 等）。 */
    protected Map<String, Object> instantEffect(String effectTarget, int value) {
        return Map.of("effectTarget", effectTarget, "effectValue", value);
    }

    /** 技能增减益行（t_skill_buff）：target_type = SELF / CAST_TARGET。 */
    protected void skillBuff(String skillId, String buffId, int durationRounds, String targetType) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill_buff"
                        + " (skill_buff_id, skill_id, buff_id, duration_rounds, target_type,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                newId("sb"), skillId, buffId, durationRounds, targetType, now, now);
    }

    /** 物品增减益行（t_item_buff）：target_type = SELF / USE_TARGET；timing_type 用 USE。 */
    protected void itemBuff(String itemId, String buffId, int durationRounds, String targetType) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_item_buff"
                        + " (item_buff_id, item_id, buff_id, duration_rounds, target_type, timing_type,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, 'USE', ?, ?)",
                newId("ib"), itemId, buffId, durationRounds, targetType, now, now);
    }

    /** 技能属性效果行（t_attr_value，owner_type = SKILL）：SKILL_CAST 按每行生成一条角色状态。 */
    protected void skillEffect(String skillId, String attrCode, int value) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_attr_value"
                        + " (attr_value_id, owner_type, owner_id, attr_code, num_value, status,"
                        + " created_at, updated_at) values (?, 'SKILL', ?, ?, ?, 'ENABLED', ?, ?)",
                newId("av"), skillId, attrCode, value, now, now);
    }

    /** 技能消耗行（t_skill_cost）：costType ∈ PROFESSION / MIND / SPIRIT / STAMINA / HEALTH / ITEM。 */
    protected void skillCost(String skillId, String costType, int amount) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill_cost"
                        + " (skill_cost_id, skill_id, cost_type, cost_amount, amount_mode, sort_no,"
                        + " created_at, updated_at) values (?, ?, ?, ?, 'FIXED', 0, ?, ?)",
                newId("sc"), skillId, costType, amount, now, now);
    }

    /** 技能按物品类型消耗的行（costType = ITEM，自动选一件候选）。 */
    protected void skillItemCost(String skillId, String itemType) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill_cost"
                        + " (skill_cost_id, skill_id, cost_type, cost_amount, amount_mode, item_type,"
                        + " sort_no, created_at, updated_at) values (?, ?, 'ITEM', 1, 'FIXED', ?, 0, ?, ?)",
                newId("sc"), skillId, itemType, now, now);
    }

    /** 角色状态行（t_character_state，按创建顺序）。 */
    protected List<Map<String, Object>> characterStates(String characterId) {
        return jdbc.queryForList("select * from public.t_character_state"
                + " where character_id = ? order by created_at, state_id", characterId);
    }

    /** 战役增减益实例（GET /api/campaigns/{id}/buffs）。 */
    protected List<Map<String, Object>> campaignBuffs(World world) {
        return dataList(get("/api/campaigns/" + world.campaignId() + "/buffs", world.token()));
    }

    /** 地图格模板挂靠（PUT /api/maps/{mapId}/cells/{mapCellId}/buffs/{buffId}）。 */
    protected void attachCellBuff(World shell, String mapCellId, String buffId, int durationRounds) {
        ResponseEntity<Map> resp = put("/api/maps/" + shell.mapId() + "/cells/" + mapCellId
                + "/buffs/" + buffId, body("durationRounds", durationRounds), shell.token());
        assertThat(resp.getStatusCode()).as("地图格挂增减益应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    protected String cellId(String mapId, int rowNo, int colNo) {
        return jdbc.queryForObject("select map_cell_id from public.t_map_cell"
                + " where map_id = ? and row_no = ? and col_no = ?", String.class, mapId, rowNo, colNo);
    }

    protected void setCell(String mapId, int rowNo, int colNo, int passable, int moveCost) {
        jdbc.update("update public.t_map_cell set passable = ?, move_cost = ?"
                + " where map_id = ? and row_no = ? and col_no = ?", passable, moveCost, mapId, rowNo, colNo);
    }

    // ==================== 动作 / 读接口 ====================

    protected ResponseEntity<Map> act(World world, Map<String, Object> body) {
        return act(world, body, world.token());
    }

    protected ResponseEntity<Map> act(World world, Map<String, Object> body, String token) {
        return post("/api/campaigns/" + world.campaignId() + "/actions", body, token);
    }

    protected Map<String, Object> actOk(World world, Map<String, Object> body) {
        ResponseEntity<Map> resp = act(world, body);
        assertThat(resp.getStatusCode()).as("动作应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    protected List<Map<String, Object>> actions(World world) {
        return dataList(get("/api/campaigns/" + world.campaignId() + "/actions", world.token()));
    }

    protected List<Map<String, Object>> actionsOf(World world, String actionType) {
        List<Map<String, Object>> matched = new ArrayList<>();
        for (Map<String, Object> row : actions(world)) {
            if (actionType.equals(row.get("actionType"))) {
                matched.add(row);
            }
        }
        return matched;
    }

    protected Map<String, Object> board(World world) {
        return board(world, world.token());
    }

    protected Map<String, Object> board(World world, String token) {
        return data(get("/api/campaigns/" + world.campaignId() + "/board", token));
    }

    protected List<Map<String, Object>> boardCharacters(World world) {
        Object value = board(world).get("characters");
        assertThat(value).as("桌面响应应当有 characters 数组").isInstanceOf(List.class);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Object row : (List<?>) value) {
            rows.add(castMap(row));
        }
        return rows;
    }

    // ==================== 身份 ====================

    protected String loginPlayer(String label) {
        return createUserAndLogin("it_ca_player_" + label + "_" + suffix, Roles.PLAYER);
    }

    protected String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    protected void addMember(World world, String userId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/members",
                body("userId", userId), world.token());
        assertThat(resp.getStatusCode()).as("拉人进战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    protected String adminToken() {
        return createUserAndLogin("it_ca_admin_" + worldSeq++ + "_" + suffix, Roles.ADMIN);
    }

    // ==================== 断言 / 工具 ====================

    protected Map<String, Object> ok(ResponseEntity<Map> resp, String what) {
        assertThat(resp.getStatusCode()).as("%s 应当成功：%s", what, resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    protected void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("业务码（期望 %s，body=%s）", code.code(), resp.getBody())
                .isEqualTo(code.code());
    }

    protected int intOf(Map<String, Object> view, String key) {
        Object value = view.get(key);
        assertThat(value).as("字段 %s 应当是数字：%s", key, view).isInstanceOf(Number.class);
        return ((Number) value).intValue();
    }

    protected Integer nullableIntOf(Map<String, Object> view, String key) {
        Object value = view.get(key);
        return value == null ? null : ((Number) value).intValue();
    }

    @SuppressWarnings("unchecked")
    protected static Map<String, Object> castMap(Object value) {
        assertThat(value).as("应当是 JSON 对象").isInstanceOf(Map.class);
        return (Map<String, Object>) value;
    }

    /** 可变 body：{@code Map.of} 不收 null，而"不传某个可选字段"正是这里要表达的东西。 */
    protected Map<String, Object> body(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
            }
        }
        return map;
    }

    protected String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }
}

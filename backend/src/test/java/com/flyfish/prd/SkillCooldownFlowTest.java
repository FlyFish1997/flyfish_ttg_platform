package com.flyfish.prd;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 技能**冷却时长**（cooldown_rounds）与战役内**按角色独立**的冷却控制（批次 135，契约 §128 / 业务规则 §75）。
 *
 * | 用例 | 保护的口径 |
 * |---|---|
 * | skillDefinitionStoresValidatesAndReplacesCooldownRounds | 定义字段落库 / 视图回显 / 0~99 / 缺省 0 / PUT 整体替换；角色技能行视图也带定义值 |
 * | campaignCastStartsCooldownAndRecoversOnLaterRound | 施放成功后按战役回合号起冷却；同回合第二次 40965；下一回合仍拦（冷却 2）；到 ready 回合放行 |
 * | cooldownIsPerCharacterNotPerSkill | **角色维度**：A 在冷却时 B 用同一技能照常施放；两人各一行冷却 |
 * | zeroCooldownAllowsConsecutiveCasts | 冷却 0 = 不落行、可连续施放 |
 * | skillDamageActionSharesTheCooldownGate | SKILL_DAMAGE 也是「使用技能」，与 SKILL_CAST 共用冷却闸（不能换入口绕过） |
 *
 * 夹具纪律：战役 / 角色卡 / 技能定义等**前置状态**直接走既有接口或直接落库（与 SkillCastDamageFlowTest 同一条做法）；
 * 被断言的写行为一律打在真实动作接口上。冷却的读侧断言打在新增查询端点上，同时读库交叉验证。
 */
class SkillCooldownFlowTest extends AbstractApiTest {

    private static final String SKILL_CAST = "SKILL_CAST";
    private static final String SKILL_DAMAGE = "SKILL_DAMAGE";

    // ==================== 一、定义层 ====================

    @Test
    void skillDefinitionStoresValidatesAndReplacesCooldownRounds() {
        String admin = adminToken();

        Map<String, Object> created = createSkill(admin, "冷却技能_" + suffix, 3);
        assertThat(created.get("cooldownRounds")).as("SkillView 回显 cooldownRounds").isEqualTo(3);
        String skillId = created.get("skillId").toString();
        assertThat(jdbc.queryForObject(
                "select cooldown_rounds from public.t_skill where skill_id = ?", Integer.class, skillId))
                .as("新列必须真的落库").isEqualTo(3);

        assertThat(createSkill(admin, "冷却缺省_" + suffix, null).get("cooldownRounds"))
                .as("缺省按 0 读（= 不冷却）").isEqualTo(0);
        assertThat(createSkill(admin, "冷却上限_" + suffix, 99).get("cooldownRounds"))
                .as("99 是合法上界").isEqualTo(99);

        assertCode(createSkillResponse(admin, "冷却负数_" + suffix, -1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(createSkillResponse(admin, "冷却超界_" + suffix, 100),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        Map<String, Object> update = new HashMap<>();
        update.put("skillName", "改名冷却_" + suffix);
        update.put("skillType", "ACTIVE");
        update.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)));
        Map<String, Object> replaced = ok(put("/api/skills/" + skillId, update, admin), "PUT 整体替换");
        assertThat(replaced.get("cooldownRounds")).as("PUT 不传 = 0").isEqualTo(0);
        assertThat(jdbc.queryForObject(
                "select cooldown_rounds from public.t_skill where skill_id = ?", Integer.class, skillId))
                .as("库里也回 0").isEqualTo(0);

        String shop = createShopAndLogin("it_b135_def_shop_" + suffix);
        String cardId = createNpc(shop, "冷却面板角色_" + suffix);
        String skillWithCooldown = createSkill(admin, "冷却面板技能_" + suffix, 2).get("skillId").toString();
        ok(post("/api/characters/" + cardId + "/skills", Map.of("skillId", skillWithCooldown), shop),
                "授予技能");
        List<Map<String, Object>> skills = (List<Map<String, Object>>) data(
                get("/api/characters/" + cardId + "/abilities", shop)).get("skills");
        assertThat(skills).hasSize(1);
        assertThat(skills.get(0).get("cooldownRounds"))
                .as("CharacterSkillView.cooldownRounds = 定义值").isEqualTo(2);
    }

    // ==================== 二、战役内冷却（角色维度 + 回合恢复） ====================

    @Test
    void campaignCastStartsCooldownAndRecoversOnLaterRound() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "冷却甲");
        String targetCharacter = newNpcCard(world.token(), "冷却靶");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        ready(actorCharacter);
        ready(targetCharacter);
        place(actorCharacter, world.mapId(), 0, 0);
        place(targetCharacter, world.mapId(), 0, 1);
        String skillId = newSkill("冷却二回合技能", 2, 5);
        equip(actorCharacter, skillId);

        ok(campaignAction(world, castBody(actorCc, targetCc, skillId)), "第一次施放应当成功");
        assertThat(actionsOf(world, SKILL_CAST)).hasSize(1);

        assertCode(campaignAction(world, castBody(actorCc, targetCc, skillId)),
                HttpStatus.CONFLICT, ErrorCode.SKILL_ON_COOLDOWN);
        assertThat(actionsOf(world, SKILL_CAST)).as("被冷却拦下的施放不落行动").hasSize(1);

        Map<String, Object> cooldowns = ok(cooldownList(world, actorCc), "读冷却清单");
        assertThat(cooldowns.get("roundNo")).isEqualTo(1);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) cooldowns.get("cooldowns");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("skillId")).isEqualTo(skillId);
        assertThat(rows.get(0).get("cooldownRounds")).isEqualTo(2);
        assertThat(rows.get(0).get("readyRoundNo")).isEqualTo(3);
        assertThat(rows.get(0).get("remainingRounds")).isEqualTo(2);
        assertThat((List<?>) ok(cooldownList(world, targetCc), "读目标冷却清单").get("cooldowns")).isEmpty();

        setCampaignRound(world, 2);
        assertCode(campaignAction(world, castBody(actorCc, targetCc, skillId)),
                HttpStatus.CONFLICT, ErrorCode.SKILL_ON_COOLDOWN);
        List<Map<String, Object>> stillCooling = (List<Map<String, Object>>) ok(
                cooldownList(world, actorCc), "第 2 回合冷却清单").get("cooldowns");
        assertThat(stillCooling).hasSize(1);
        assertThat(stillCooling.get(0).get("remainingRounds")).isEqualTo(1);

        setCampaignRound(world, 3);
        ok(campaignAction(world, castBody(actorCc, targetCc, skillId)), "ready 回合应当放行");
        assertThat(actionsOf(world, SKILL_CAST)).hasSize(2);
        List<Map<String, Object>> refreshed = (List<Map<String, Object>>) ok(
                cooldownList(world, actorCc), "重新起冷却").get("cooldowns");
        assertThat(refreshed).hasSize(1);
        assertThat(refreshed.get(0).get("readyRoundNo")).as("再次施放会刷新 ready 回合").isEqualTo(5);

        assertCode(get("/api/campaigns/" + world.campaignId() + "/characters/" + newId("cc") + "/skill-cooldowns",
                world.token()), HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
    }

    @Test
    void cooldownIsPerCharacterNotPerSkill() {
        World world = newWorld(3, 3);
        String firstCharacter = newNpcCard(world.token(), "冷却甲");
        String secondCharacter = newNpcCard(world.token(), "冷却乙");
        String firstCc = campaignCharacter(world.campaignId(), firstCharacter);
        String secondCc = campaignCharacter(world.campaignId(), secondCharacter);
        ready(firstCharacter);
        ready(secondCharacter);
        place(firstCharacter, world.mapId(), 0, 0);
        // 两人相邻：单体技能释放距离 1，互相作为目标都在范围内
        place(secondCharacter, world.mapId(), 0, 1);
        String skillId = newSkill("共享冷却技能", 1, 5);
        equip(firstCharacter, skillId);
        equip(secondCharacter, skillId);

        ok(campaignAction(world, castBody(firstCc, secondCc, skillId)), "A 施放");
        ok(campaignAction(world, castBody(secondCc, firstCc, skillId)), "B 用同一技能应当照常施放");
        assertCode(campaignAction(world, castBody(firstCc, secondCc, skillId)),
                HttpStatus.CONFLICT, ErrorCode.SKILL_ON_COOLDOWN);

        assertThat((List<?>) ok(cooldownList(world, firstCc), "A 冷却").get("cooldowns")).hasSize(1);
        assertThat((List<?>) ok(cooldownList(world, secondCc), "B 冷却").get("cooldowns")).hasSize(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_campaign_skill_cooldown where skill_id = ?",
                Integer.class, skillId)).as("两个角色各一行冷却").isEqualTo(2);

        setCampaignRound(world, 2);
        ok(campaignAction(world, castBody(firstCc, secondCc, skillId)), "A 下一回合恢复");
        ok(campaignAction(world, castBody(secondCc, firstCc, skillId)), "B 下一回合恢复");
    }

    @Test
    void zeroCooldownAllowsConsecutiveCasts() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "零冷却甲");
        String targetCharacter = newNpcCard(world.token(), "零冷却靶");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        ready(actorCharacter);
        ready(targetCharacter);
        place(actorCharacter, world.mapId(), 0, 0);
        place(targetCharacter, world.mapId(), 0, 1);
        String skillId = newSkill("零冷却技能", 0, 1);
        equip(actorCharacter, skillId);

        ok(campaignAction(world, castBody(actorCc, targetCc, skillId)), "第一次");
        ok(campaignAction(world, castBody(actorCc, targetCc, skillId)), "同一回合第二次（冷却 0 可连续）");
        assertThat(actionsOf(world, SKILL_CAST)).hasSize(2);
        assertThat((List<?>) ok(cooldownList(world, actorCc), "零冷却清单").get("cooldowns"))
                .as("冷却 0 不落行").isEmpty();
    }

    @Test
    void skillDamageActionSharesTheCooldownGate() {
        World world = newWorld(3, 3);
        String actorCharacter = newNpcCard(world.token(), "冷却伤害甲");
        String targetCharacter = newNpcCard(world.token(), "冷却伤害靶");
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter);
        ready(actorCharacter);
        ready(targetCharacter);
        place(actorCharacter, world.mapId(), 0, 0);
        place(targetCharacter, world.mapId(), 0, 1);
        String skillId = newSkill("冷却伤害技能", 1, 5);
        equip(actorCharacter, skillId);

        ok(campaignAction(world, damageBody(actorCc, targetCc, skillId)), "第一次 SKILL_DAMAGE");
        assertCode(campaignAction(world, damageBody(actorCc, targetCc, skillId)),
                HttpStatus.CONFLICT, ErrorCode.SKILL_ON_COOLDOWN);
        setCampaignRound(world, 2);
        ok(campaignAction(world, damageBody(actorCc, targetCc, skillId)), "下一回合恢复");
        assertThat(actionsOf(world, SKILL_DAMAGE)).hasSize(2);
    }

    // ==================== 夹具 ====================

    private record World(String token, String campaignId, String mapId) {
    }

    private int worldCount;

    private World newWorld(int rows, int cols) {
        String token = createShopAndLogin("it_b135_shop_" + worldCount++ + "_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "冷却剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "冷却书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        // （批次 159 冻结口径）先建地图、再建战役：建战役冻结章节地图镜像。
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "冷却地图_" + UUID.randomUUID(),
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "冷却团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        return new World(token, campaignId, mapId);
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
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

    private void place(String characterId, String mapId, int rowNo, int colNo) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo, "ON_MAP", now, now);
    }

    private void ready(String characterId) {
        jdbc.update("update public.t_character set level = 1, profession_level = 1, strength = 0,"
                        + " constitution = 0, spirit = 0, agility = 0, charm = 0,"
                        + " health_point = 20, max_health_point = 100,"
                        + " profession_point = 5, mind_point = 5, updated_at = ?"
                        + " where character_id = ?",
                LocalDateTime.now(), characterId);
    }

    private String newSkill(String name, int cooldownRounds, int damageValue) {
        String skillId = newId("s");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill (skill_id, skill_name, skill_type, status,"
                        + " cooldown_rounds, damage_value, use_range, effect_range,"
                        + " buff_duration_rounds, range_type, created_at, updated_at)"
                        + " values (?, ?, 'ACTIVE', 'ENABLED', ?, ?, 1, 0, 0, 'SINGLE', ?, ?)",
                skillId, name + "_" + suffix, cooldownRounds, damageValue, now, now);
        return skillId;
    }

    private void equip(String characterId, String skillId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, 'EQUIPPED', ?, ?)",
                newId("cs"), characterId, skillId, now, now);
    }

    private Map<String, Object> castBody(String actorCc, String targetCc, String skillId) {
        return body("actionType", SKILL_CAST, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc, "skillId", skillId);
    }

    private Map<String, Object> damageBody(String actorCc, String targetCc, String skillId) {
        return body("actionType", SKILL_DAMAGE, "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc, "skillId", skillId);
    }

    private ResponseEntity<Map> campaignAction(World world, Map<String, Object> body) {
        return post("/api/campaigns/" + world.campaignId() + "/actions", body, world.token());
    }

    private ResponseEntity<Map> cooldownList(World world, String campaignCharacterId) {
        return get("/api/campaigns/" + world.campaignId() + "/characters/" + campaignCharacterId
                + "/skill-cooldowns", world.token());
    }

    private void setCampaignRound(World world, int roundNo) {
        jdbc.update("update public.t_campaign set round_no = ? where campaign_id = ?",
                roundNo, world.campaignId());
    }

    private List<Map<String, Object>> actionsOf(World world, String actionType) {
        return dataList(get("/api/campaigns/" + world.campaignId() + "/actions", world.token())).stream()
                .filter(row -> actionType.equals(row.get("actionType")))
                .toList();
    }

    // ---------- 通用辅助 ----------

    private String adminToken() {
        return createUserAndLogin("it_b135_admin_" + suffix, Roles.ADMIN);
    }

    private String createNpc(String token, String name) {
        return data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    private Map<String, Object> createSkill(String admin, String name, Integer cooldownRounds) {
        return ok(createSkillResponse(admin, name, cooldownRounds), "建技能应当成功");
    }

    private ResponseEntity<Map> createSkillResponse(String admin, String name, Integer cooldownRounds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("skillName", name);
        body.put("skillType", "ACTIVE");
        body.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)));
        if (cooldownRounds != null) {
            body.put("cooldownRounds", cooldownRounds);
        }
        return post("/api/skills", body, admin);
    }

    private Map<String, Object> ok(ResponseEntity<Map> resp, String what) {
        assertThat(resp.getStatusCode()).as("%s 应当成功：%s", what, resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态：%s", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).isNotNull();
        // ApiResponse 的错误形状是顶层 {code, message, data}（不是嵌套 error 对象）
        assertThat(resp.getBody().get("code"))
                .as("业务码：%s", resp.getBody()).isEqualTo(code.code());
    }

    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int index = 0; index < keyValues.length; index += 2) {
            map.put(String.valueOf(keyValues[index]), keyValues[index + 1]);
        }
        return map;
    }

    private String newId(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}

package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 2026-11-25 用户反馈：战役桌面「查看角色」切到本战役的**玩家卡**时，
 * 背包 / 装备 / 技能 / 天赋要能读；此前读入口只认卡主，店家一选玩家卡就 40406。
 *
 * <p>本类锁定两条边界：
 * <ul>
 *   <li>**读放宽**：卡主，或该角色**未结束战役**（`PREPARING / ONGOING`）的店家 / 管理员 → 200；
 *       其它人保持原口径（物品读 `40406`，能力读 `40302`）；战役结束后店家不再放行；</li>
 *   <li>**写不放宽**：装备 / 授予天赋仍只认卡主（`40302`）。</li>
 * </ul>
 *
 * <p>夹具纪律：战役 / 战役角色卡行直接落库（与 EffectiveAttrsFlowTest 同一条做法），造的是前置状态；
 * 断言全打在两个读端点上。
 */
class CampaignShopReadPlayerCardTest extends AbstractApiTest {

    @Test
    void shopOfOpenCampaignReadsPlayerCardItemsAndAbilities() {
        World world = newWorld();
        String player = createUserAndLogin("it_r_own_" + suffix, Roles.PLAYER);
        String playerCard = newPlayerCard(player, "读玩家卡");
        campaignCharacter(world.campaignId(), playerCard);

        // 背包 / 装备：同一个读端点 → 200（旧实现 40406）
        Map<String, Object> items = ok(get(itemsPath(playerCard), world.token()));
        assertThat(items).as("物品列表形状（CharacterItemsView）")
                .containsKeys("backpackCapacity", "looseVolume", "items");

        // 天赋 / 技能：读端点 → 200（旧实现 40302）
        Map<String, Object> abilities = ok(get(abilitiesPath(playerCard), world.token()));
        assertThat(abilities.get("characterId")).isEqualTo(playerCard);
        assertThat(abilities.get("talents")).as("新卡没有天赋").isInstanceOf(java.util.List.class);
        assertThat(abilities.get("skills")).as("新卡没有技能").isInstanceOf(java.util.List.class);
    }

    @Test
    void outsidersAndFinishedCampaignShopsStayDenied() {
        World world = newWorld();
        String player = createUserAndLogin("it_r_own2_" + suffix, Roles.PLAYER);
        String playerCard = newPlayerCard(player, "读玩家卡二");
        campaignCharacter(world.campaignId(), playerCard);

        String otherShop = createShopAndLogin("it_r_shop_" + suffix);
        String otherPlayer = createUserAndLogin("it_r_p_" + suffix, Roles.PLAYER);

        // 别人仍按原口径：物品读 40406（不可见）、能力读 40302
        assertError(get(itemsPath(playerCard), otherShop),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertError(get(itemsPath(playerCard), otherPlayer),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertError(get(abilitiesPath(playerCard), otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(get(abilitiesPath(playerCard), otherPlayer),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 战役结束后，原店家不再放行（「未结束」= PREPARING / ONGOING）
        jdbc.update("update public.t_campaign set status = ? where campaign_id = ?",
                "COMPLETED", world.campaignId());
        assertError(get(itemsPath(playerCard), world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertError(get(abilitiesPath(playerCard), world.token()),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
    }

    @Test
    void readRelaxationDoesNotRelaxWrites() {
        World world = newWorld();
        String player = createUserAndLogin("it_r_own3_" + suffix, Roles.PLAYER);
        String playerCard = newPlayerCard(player, "读玩家卡三");
        campaignCharacter(world.campaignId(), playerCard);

        // 装备 / 加物品：仍只认卡主（写入口第一关就是归属）
        assertError(post("/api/characters/" + playerCard + "/items",
                        body("itemId", "it_missing_" + suffix, "quantity", 1), world.token()),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        // 授予天赋：同上（定义要真实存在——定义缺失会先回 40400，那是另一条校验）
        String admin = createUserAndLogin("it_r_admin_" + suffix, Roles.ADMIN);
        String talentId = createTalent(admin, "读玩家卡天赋_" + suffix);
        assertError(post("/api/characters/" + playerCard + "/talents",
                        body("talentId", talentId), world.token()),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
    }

    // ==================== 夹具 ====================

    private record World(String token, String campaignId) {
    }

    private String itemsPath(String characterId) {
        return "/api/characters/" + characterId + "/items";
    }

    private String abilitiesPath(String characterId) {
        return "/api/characters/" + characterId + "/abilities";
    }

    private Map<String, Object> ok(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).as("应成功（body=%s）", resp.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        return data(resp);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("业务码（body=%s）", resp.getBody())
                .isEqualTo(code.code());
    }

    /** 一套「店家 + 已发布且已上架的剧本 + 战役（默认 PREPARING）」；读视图不需要地图。 */
    private World newWorld() {
        String token = createShopAndLogin("it_r_wshop_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "读玩家卡剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves", body(
                "bookshelfName", "读玩家卡书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "读玩家卡团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        return new World(token, campaignId);
    }

    private String newPlayerCard(String token, String name) {
        return data(post("/api/characters",
                body("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    /** 战役角色卡行：本批没有写接口，直接落库造前置状态。 */
    private String campaignCharacter(String campaignId, String characterId) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                id, campaignId, characterId, "ACTIVE", "FIGHTABLE", now, now);
        return id;
    }

    private String createTalent(String admin, String name) {
        ResponseEntity<Map> resp = post("/api/talents", body(
                "talentName", name, "talentType", "GENERAL", "talentLevel", 1), admin);
        assertThat(resp.getStatusCode()).as("建天赋应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("talentId").toString();
    }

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

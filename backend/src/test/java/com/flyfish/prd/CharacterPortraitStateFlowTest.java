package com.flyfish.prd;

import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 角色卡**三态立绘**（D165 / 契约 §135）的端到端测试。
 *
 * <p>用户口径：「新建角色卡时，支持为角色卡上传三种立绘，分别是正常状态、残血状态
 * （生命值低于最大值的 20%）、死亡状态（生命值归零），战役中要按对应状态显示立绘。
 * 生成默认立绘，如未上传立绘则按默认展示。」
 *
 * <p>判据分三组：
 * 1. 未上传 → 三种状态各自回默认图；
 * 2. 战役桌面按**生效生命值**切换（19/100 残血、20/100 仍是正常、0 死亡）；
 * 3. NPC 的三张图按 D95 镜像（拉卡后改实际卡，战役内不变）。
 */
class CharacterPortraitStateFlowTest extends AbstractApiTest {

    @Test
    void emptyPortraitsFallBackToDefaults() {
        World world = newWorld("defaults");

        Map<String, Object> view = data(post("/api/npc-characters", body(
                "characterName", "默认立绘_" + suffix, "gender", "M", "raceId", fixtureRaceId()),
                world.token));

        assertThat(view.get("portraitUrl"))
                .as("没上传正常立绘 → 默认立绘（夹具种族没有专属图 → 通用兜底）")
                .isEqualTo("/api/assets/defaults/portrait-generic.png");
        assertThat(view.get("portraitIsDefault")).isEqualTo(true);
        assertThat(view.get("portraitLowUrl")).as("残血默认图")
                .isEqualTo("/api/assets/defaults/portrait-low.png");
        assertThat(view.get("portraitLowIsDefault")).isEqualTo(true);
        assertThat(view.get("portraitDeadUrl")).as("死亡默认图沿用鬼魂图")
                .isEqualTo("/api/assets/defaults/portrait-ghost.png");
        assertThat(view.get("portraitDeadIsDefault")).isEqualTo(true);

        // 默认图必须存在且在白名单里（漏加的表现就是碎图；图片响应不是 JSON，这里查静态事实）
        for (String file : List.of("portrait-low.png", "portrait-ghost.png", "portrait-generic.png")) {
            assertThat(com.flyfish.prd.asset.DefaultAssets.DEFAULT_FILE_NAMES)
                    .as("默认图 %s 必须在匿名读白名单里", file).contains(file);
            assertThat(getClass().getResource("/assets/defaults/" + file))
                    .as("默认图 %s 必须随程序分发（classpath）", file).isNotNull();
        }
    }

    @Test
    void boardSwitchesPortraitByEffectiveHealth() {
        World world = newWorld("states");
        String customNormal = "/uploads/portrait-normal.png";
        String customLow = "/uploads/portrait-low.png";
        String customDead = "/uploads/portrait-dead.png";
        String characterId = data(post("/api/npc-characters", body(
                "characterName", "三态_" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "portraitUrl", customNormal,
                "portraitLowUrl", customLow,
                "portraitDeadUrl", customDead), world.token)).get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, world.token);
        String ccid = ccidOf(post("/api/campaigns/" + world.campaignId + "/characters",
                Map.of("characterId", characterId), world.token));

        // 满血 → 正常立绘
        setSnapshotHealth(ccid, 100, 100);
        assertThat(boardPortrait(world, characterId))
                .as("满血用正常立绘").isEqualTo(customNormal);

        // 19/100（严格低于 20%）→ 残血
        setSnapshotHealth(ccid, 19, 100);
        assertThat(boardPortrait(world, characterId))
                .as("生命值低于上限 20% 用残血立绘").isEqualTo(customLow);

        // 20/100 是边界：**不低于** 20% → 仍正常
        setSnapshotHealth(ccid, 20, 100);
        assertThat(boardPortrait(world, characterId))
                .as("恰好 20% 仍算正常（口径是严格低于）").isEqualTo(customNormal);

        // 0 → 死亡
        setSnapshotHealth(ccid, 0, 100);
        assertThat(boardPortrait(world, characterId))
                .as("生命值归零用死亡立绘").isEqualTo(customDead);

        // 镜像：改实际卡的立绘 → 战役内不变（D95）
        put("/api/npc-characters/" + characterId, body(
                "portraitLowUrl", "/uploads/portrait-low-NEW.png"), world.token);
        setSnapshotHealth(ccid, 10, 100);
        assertThat(boardPortrait(world, characterId))
                .as("镜像后改实际卡不影响战役内的三态立绘").isEqualTo(customLow);
    }

    @Test
    void playerCardUsesItsOwnPortraits() {
        World world = newWorld("player");
        String characterId = data(post("/api/characters", body(
                "characterName", "玩家三态_" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "portraitLowUrl", "/uploads/player-low.png"), world.player))
                .get("characterId").toString();
        post("/api/characters/" + characterId + "/enable", null, world.player);
        ccidOf(post("/api/campaigns/" + world.campaignId + "/characters",
                Map.of("characterId", characterId), world.player));

        // 玩家卡不镜像：直接改实际卡的生命值即可
        jdbc.update("update public.t_character set health_point = 10, max_health_point = 100"
                + " where character_id = ?", characterId);
        assertThat(boardPortrait(world, characterId))
                .as("玩家卡同样按生效生命值切残血立绘").isEqualTo("/uploads/player-low.png");

        // 没上传死亡图 → 死亡默认图
        jdbc.update("update public.t_character set health_point = 0 where character_id = ?", characterId);
        assertThat(boardPortrait(world, characterId))
                .as("玩家卡死亡用默认死亡立绘")
                .isEqualTo("/api/assets/defaults/portrait-ghost.png");
    }

    // ==================== 夹具 ====================

    private record World(String token, String player, String campaignId, String mapId) {
    }

    private World newWorld(String label) {
        String token = createShopAndLogin("it_pt_shop_" + label + "_" + suffix);
        String playerToken = createUserAndLogin("it_pt_player_" + label + "_" + suffix, Roles.PLAYER);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "三态立绘剧本_" + label + "_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "三态立绘书架_" + label + "_" + suffix), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        // （批次 159 冻结口径）先建地图、再建战役：建战役冻结章节地图镜像。
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "三态立绘图_" + label + "_" + suffix,
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token)).get("mapId").toString();
        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "三态立绘团_" + label + "_" + suffix, "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        post("/api/campaigns/" + campaignId + "/members",
                body("userId", userIdOf(playerToken)), token);
        return new World(token, playerToken, campaignId, mapId);
    }

    private void setSnapshotHealth(String campaignCharacterId, int health, int maxHealth) {
        jdbc.update("update public.t_campaign_character_snapshot set health = ?, max_health = ?"
                + " where campaign_character_id = ?", health, maxHealth, campaignCharacterId);
    }

    /** 读战役桌面聚合里这张卡的**生效立绘**。 */
    private Object boardPortrait(World world, String characterId) {
        Map<String, Object> board = data(get("/api/campaigns/" + world.campaignId + "/board", world.token()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> characters = (List<Map<String, Object>>) board.get("characters");
        return characters.stream()
                .filter(row -> characterId.equals(row.get("characterId")))
                .findFirst()
                .map(row -> row.get("portraitUrl"))
                .orElseThrow(() -> new AssertionError("桌面上找不到这张卡：" + characterId));
    }

    private String ccidOf(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).as("拉卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignCharacterId").toString();
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private static Map<String, Object> body(Object... keyValues) {
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(keyValues[i].toString(), keyValues[i + 1]);
        }
        return map;
    }
}

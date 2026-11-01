package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 6 §14.1 **权限矩阵**的落地测试：店家专属模块的**读接口也拒玩家**（`40300`）。
 *
 * 为什么单开一个文件而不是塞进各模块的 FlowTest：这次收紧**横跨 6 个模块**
 * （剧本 / 章节 / NPC / 地图 / 建筑 / 落位），摆在同一个文件里才看得出"矩阵"的形状——
 * 哪 15 个读接口被收紧、哪些接口**故意没收紧**，一屏就能对完。
 * 另外各模块的 FlowTest 归不同成员在改，集中一处也少一些并发改文件的麻烦。
 *
 * 三条用例分工：
 * 1. {@link #playerIsRejectedOnEveryShopOnlyReadEndpoint()}：**矩阵正面**——15 个读接口逐个 40300；
 * 2. {@link #shopStillReadsEverything()}：**正对照**——同一个夹具下店家全部 200，
 *    证明那些 403 来自角色、不是路径写错或夹具坏了（路径写错会两边都 404，第一条会当场红）；
 * 3. {@link #sharedEndpointsAreNotRestricted()}：**反对照**——`/api/users/me`、`/api/dicts`、
 *    `/api/health` 这类全站共用的口子**故意没收紧**，玩家照常能用；顺带钉住"未登录是 401、
 *    登录了角色不对才是 40300"。
 *
 * > **MCP 那条入口**（同一份数据的第二个出口，权限必须同源）不在这里测：
 * > `McpFlowTest` 已经有 JSON-RPC 客户端的工具方法，把"玩家调 MCP 读工具被拒"放那边
 * > 不必在这里再抄一遍协议细节。见 `McpFlowTest.playerTokenIsRejectedByEveryReadTool`。
 */
class ReadPermissionFlowTest extends AbstractApiTest {

    private String shop;
    private String player;

    private String chapterId;
    private String scenarioId;
    private String npcId;
    private String mapId;
    private String buildingId;

    /** 造齐 6 个模块的夹具（都由同一个店家建），并把玩家账号准备好。 */
    private void prepareFixtures() {
        shop = createShopAndLogin("it_perm_shop_" + suffix);
        player = createUserAndLogin("it_perm_player_" + suffix, Roles.PLAYER);

        // 章节（独立章节）/ 剧本
        ResponseEntity<Map> chapter = post("/api/chapters",
                Map.of("chapterName", "权限用例章节", "chapterContent", "正文"), shop);
        assertThat(chapter.getStatusCode()).isEqualTo(HttpStatus.OK);
        chapterId = data(chapter).get("chapterId").toString();

        ResponseEntity<Map> scenario = post("/api/scenarios",
                Map.of("scenarioName", "权限用例剧本"), shop);
        assertThat(scenario.getStatusCode()).isEqualTo(HttpStatus.OK);
        scenarioId = data(scenario).get("scenarioId").toString();

        // NPC 角色卡
        ResponseEntity<Map> npc = post("/api/npc-characters",
                Map.of("characterName", "权限用例NPC",
                        "gender", "M", "raceId", fixtureRaceId()), shop);
        assertThat(npc.getStatusCode()).isEqualTo(HttpStatus.OK);
        npcId = data(npc).get("characterId").toString();

        // 地图（挂在那张章节上）
        ResponseEntity<Map> map = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", "权限用例地图",
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), shop);
        assertThat(map.getStatusCode()).isEqualTo(HttpStatus.OK);
        mapId = data(map).get("mapId").toString();

        // 建筑（§13.1 的最小合法形状：门口 + 一格可通行内室）+ 落位
        ResponseEntity<Map> building = post("/api/buildings", Map.of(
                "buildingName", "权限用例建筑",
                "buildingDesc", "权限用例",
                "cells", List.of(
                        Map.of("rowNo", 0, "colNo", 0, "cellType", "FLOOR", "isEntrance", 1),
                        Map.of("rowNo", 0, "colNo", 1, "cellType", "FLOOR", "isEntrance", 0))), shop);
        assertThat(building.getStatusCode()).isEqualTo(HttpStatus.OK);
        buildingId = data(building).get("buildingId").toString();

        ResponseEntity<Map> placement = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", 0, "originCol", 0), shop);
        assertThat(placement.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /** 店家专属模块的**全部 15 个读接口**（§14.1：剧本/章节/NPC/地图/建筑/落位）。 */
    private List<String> shopOnlyReadEndpoints() {
        return List.of(
                // 剧本 / 章节
                "/api/scenarios/mine",
                "/api/scenarios/" + scenarioId,
                "/api/scenarios/" + scenarioId + "/chapters",
                "/api/chapters/mine",
                "/api/chapters/" + chapterId,
                // NPC 角色卡
                "/api/npc-characters",
                "/api/npc-characters/" + npcId,
                // 地图
                "/api/maps/mine",
                "/api/maps/" + mapId,
                "/api/maps/" + mapId + "/cells",
                // 建筑
                "/api/buildings/mine",
                "/api/buildings/copyable",
                "/api/buildings/" + buildingId,
                "/api/buildings/" + buildingId + "/shares",
                // 落位
                "/api/maps/" + mapId + "/buildings");
    }

    /**
     * **玩家调这 15 个读接口一律 `40300`**（2026-10-11 用户要求「玩家不能有这些权限」）。
     *
     * 注意断言的是"角色不允许"（40300），不是"不是归属方"（40407/40302/40408）：
     * 玩家连"这东西存不存在"都不该知道。
     */
    @Test
    void playerIsRejectedOnEveryShopOnlyReadEndpoint() {
        prepareFixtures();

        for (String path : shopOnlyReadEndpoints()) {
            ResponseEntity<Map> resp = get(path, player);
            assertThat(resp.getStatusCode()).as("%s 应当对玩家 403", path).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(resp.getBody().get("code")).as("%s 的 code", path)
                    .isEqualTo(ErrorCode.FORBIDDEN.code());
        }
    }

    /**
     * **正对照**：同一套夹具下，店家（这些资源的主人）逐个读都是 200。
     *
     * 没有这一条，上面那条可能因为"路径写错"而假绿——路径不存在时 Spring 给 404，
     * 但若某天有人把断言放宽成"不是 200 就算过"，正对照就是唯一的刹车。
     */
    @Test
    void shopStillReadsEverything() {
        prepareFixtures();

        for (String path : shopOnlyReadEndpoints()) {
            ResponseEntity<Map> resp = get(path, shop);
            assertThat(resp.getStatusCode()).as("%s 店家应当能读", path).isEqualTo(HttpStatus.OK);
        }
    }

    /**
     * **反对照（防误伤）**：全站共用的口子故意不收——玩家照常能用；
     * 未登录则仍是 **401**（而不是 403），两者分得开。
     */
    @Test
    void sharedEndpointsAreNotRestricted() {
        player = createUserAndLogin("it_perm_player2_" + suffix, Roles.PLAYER);

        // 自己的账号信息：玩家必须能用（前端要用它渲染"我是谁"）
        assertThat(get("/api/users/me", player).getStatusCode()).isEqualTo(HttpStatus.OK);
        // 字典：全站共用（前端选项、码值标签）
        assertThat(get("/api/dicts", player).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/api/dicts/GENDER", player).getStatusCode()).isEqualTo(HttpStatus.OK);
        // 健康检查：连登录都不需要
        assertThat(get("/api/health", null).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 边界：没带凭据是 401，带了但角色不对才是 40300
        ResponseEntity<Map> anonymous = get("/api/scenarios/mine", null);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(anonymous.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }
}

package com.flyfish.prd;

import com.flyfish.prd.campaign.VisionService;
import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 148（D167 / 契约 §140；业务规则 §84）：**角色视野距离 + 战役桌面迷雾 + 视野共享**。
 *
 * <h2>本批必须成立的口径</h2>
 *
 * <ol>
 *   <li><b>视野距离恒为缺省 5</b>：建卡不填、改卡不收、详情只读展示；（q6）</li>
 *   <li><b>主持人看全图</b>：{@code /board.vision.enabled = false}，不画迷雾；（q1）</li>
 *   <li><b>玩家看观察者并集</b>：本战役全部玩家卡 ∪ 店家开共享的 NPC；可见格按切比雪夫距离 ≤ 5；（q1 / q3）</li>
 *   <li><b>固定物建筑遮挡后方视线</b>：用户原话「正前方两格有固定物建筑，则两格后的视野获取不到」；
 *       遮挡物自身格可见；生命归 0 后不再遮挡；（q4）</li>
 *   <li><b>探索记忆落库且幂等</b>：重复写入第二次 {@code newlyExplored = 0}；已探索 = 记忆 ∪ 本次可见；（q2）</li>
 *   <li><b>共享开关</b>：店家可开；玩家调 {@code 40300}；对玩家卡开 → {@code 40000}；开了之后玩家的可见集合变大。（q7 / q8）</li>
 * </ol>
 *
 * <h2>为什么遮挡用例直接调服务而不是走 HTTP</h2>
 *
 * 遮挡是**纯几何判定**，它的输入是「观察者位置 + 视野距离 + 遮挡格」——这三样里只有遮挡格需要夹具
 * （固定物建筑卡放到某格），观察者位置可以直接构造。走 HTTP 反而要额外造一个玩家账号 + 玩家卡 + 入团
 * 才能拿到玩家视角，那已经是 {@link #playerBoardHasFogAndSeesOnlyItsOwnUnion()} 的判据，
 * 在这里只会让失败原因变模糊。
 *
 * <h2>夹具纪律</h2>
 *
 * 世界（店家 / 剧本 / 章节 / 地图 / 战役）与角色卡全部走真实接口；只有 {@code T_CHARACTER_POSITION}
 * 直插（站位写入是位置模块的判据，本类只需要「已经站在某格」这个结果，与既有批次同一做法）。
 */
class Batch148VisionFlowTest extends AbstractApiTest {

    /** 视野判定的被测实现（遮挡 / 分区判定的唯一实现）。 */
    @Autowired
    private VisionService visionService;

    // ==================== 1. 视野距离恒为 5、只读 ====================

    /**
     * 判据 ①：视野距离**恒为缺省 5**，建卡时传了也不生效、详情页只读展示。
     *
     * <p>为什么要在建卡请求里故意传 {@code visionRange = 99}：只验「默认值 5」时，
     * 一个「接受入参并写库」的坏实现同样会给缺省 5（不传就是 5）——那样「不可修改」这条根本没有判据。
     */
    @Test
    void visionRangeIsAlwaysFiveAndWriteRequestIsIgnored() {
        World world = newWorld(6, 6);
        ResponseEntity<Map> created = post("/api/npc-characters", body(
                "characterName", "视野卡_" + suffix,
                "gender", "M",
                "raceId", fixtureRaceId(),
                // 故意带一个非法值：契约 §140.1「建卡不填」，实现必须忽略它
                "visionRange", 99), world.shopToken());
        assertThat(created.getStatusCode()).as("建 NPC 应当成功：%s", created.getBody()).isEqualTo(HttpStatus.OK);
        String characterId = data(created).get("characterId").toString();

        // 建卡回执就是只读的详情视图：必须是 5，而不是 99
        assertThat(data(created).get("visionRange")).as("建卡时传的 visionRange 必须被忽略（恒缺省 5）")
                .isEqualTo(5);

        post("/api/npc-characters/" + characterId + "/enable", null, world.shopToken());
        assertThat(data(get("/api/npc-characters/" + characterId, world.shopToken())).get("visionRange"))
                .as("详情页只读展示 5").isEqualTo(5);

        // 改卡请求同样不收：传 7 之后仍是 5
        ResponseEntity<Map> updated = put("/api/npc-characters/" + characterId,
                body("characterName", "视野卡改了名_" + suffix, "visionRange", 7), world.shopToken());
        assertThat(updated.getStatusCode()).as("改 NPC 应当成功：%s", updated.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(updated).get("visionRange")).as("改卡不收 visionRange（不可修改）").isEqualTo(5);

        // 桌面上也带出 5
        post("/api/campaigns/" + world.campaignId() + "/characters",
                body("characterId", characterId), world.shopToken());
        Map<String, Object> board = boardOf(world, world.shopToken());
        Map<String, Object> row = characterRow(board, characterId);
        assertThat(row.get("visionRange")).as("/board 的 characters[] 带出 visionRange").isEqualTo(5);
    }

    // ==================== 2. 主持人不受限 ====================

    /**
     * 判据 ②：主持人（本战役店家）{@code vision.enabled = false}，两个掩码数组都是空数组。
     *
     * <p>这条同时是「玩家一定会画迷雾」的反证：如果实现把 {@code enabled} 写死成 {@code true}，
     * 主持人的桌面就会多一层黑幕，而这个用例会翻红。
     */
    @Test
    void hostBoardHasNoFog() {
        World world = newWorld(6, 6);
        Map<String, Object> board = boardOf(world, world.shopToken());
        Map<String, Object> vision = visionOf(board);
        assertThat(vision.get("enabled")).as("主持人看全图、不受限").isEqualTo(false);
        assertThat((List<?>) vision.get("visibleRows")).as("主持人视角没有可见掩码").isEmpty();
        assertThat((List<?>) vision.get("exploredRows")).as("主持人视角没有探索掩码").isEmpty();
    }

    // ==================== 3. 玩家视角：迷雾 + 距离 ====================

    /**
     * 判据 ③：玩家看**自己名下全部角色的并集**，可见范围 = 切比雪夫距离 ≤ 5。
     *
     * <p>7×7 图、玩家卡在 (0,0)：可见 6×6 = 36 格；第 6 行 / 第 6 列（距离 6）不可见 → 隐藏 13 格。
     * 三个数字一起钉，才能排除「整张图都可���」「全黑」「距离算成圆形」三类坏实现。
     */
    @Test
    void playerBoardHasFogAndSeesOnlyItsOwnUnion() {
        World world = newWorld(7, 7);
        place(world, world.playerCharacterId(), 0, 0);

        Map<String, Object> board = boardOf(world, world.playerToken());
        Map<String, Object> vision = visionOf(board);
        assertThat(vision.get("enabled")).as("玩家视角要画迷雾").isEqualTo(true);
        assertThat(vision.get("visionRange")).as("视野距离恒 5").isEqualTo(5);

        int visible = maskCount((List<?>) vision.get("visibleRows"));
        assertThat(visible).as("(0,0) 视野 5 → 6×6 = 36 格可见").isEqualTo(36);
        // 第 0 行：列 0~5 可见、列 6 不可见（距离 6）
        assertThat(maskAt((List<?>) vision.get("visibleRows"), 0, 6)).as("第 0 行第 6 列距离 6，必须不可见").isFalse();
        assertThat(maskAt((List<?>) vision.get("visibleRows"), 0, 5)).as("第 0 行第 5 列距离 5，必须可见").isTrue();
        assertThat(maskAt((List<?>) vision.get("visibleRows"), 6, 0)).as("第 6 行第 0 列距离 6，必须不可见").isFalse();
    }

    // ==================== 4. 固定物建筑遮挡 ====================

    /**
     * 判据 ④（用户示例逐字）：**视野距离 5、正前方第 2 格有固定物建筑 → 第 3~5 格不可见**。
     *
     * <p>观察者 (2,1)、遮挡物 (2,3)：可见 (2,2) 与遮挡物自身 (2,3)，
     * 不可见 (2,4) / (2,5) / (2,6)。斜向 (4,3) 的视线不过 (2,3) → 仍可见（证明不是「整行封死」）。
     */
    @Test
    void fixedBuildingBlocksCellsBehindIt() {
        World world = newWorld(7, 7);
        FixedBuilding building = newFixedBuilding(world, "石墙");
        place(world, building.characterId(), 2, 3);

        Set<VisionService.Cell> visible = visionService.visibleCells(world.campaignId(), world.mapId(), 7, 7,
                List.of(new VisionService.Observer("observer", 2, 1, 5)));

        assertThat(visible).as("遮挡物自身格必须可见").contains(new VisionService.Cell(2, 3));
        assertThat(visible).as("遮挡物前方一格必须可见").contains(new VisionService.Cell(2, 2));
        assertThat(visible).as("遮挡物后方第 1 格（距离 4）不可见").doesNotContain(new VisionService.Cell(2, 4));
        assertThat(visible).as("遮挡物后方第 2 格（距离 5）不可见").doesNotContain(new VisionService.Cell(2, 5));
        assertThat(visible).as("遮挡物后方第 3 格（距离 6，本来也超距）不可见").doesNotContain(new VisionService.Cell(2, 6));
        assertThat(visible).as("斜向视线不过遮挡物 → 仍可见").contains(new VisionService.Cell(4, 3));
    }

    /**
     * 判据 ④ 的第二半：**固定物建筑生命归 0（不可战斗、格可通行）后不再遮挡**（q4 已定）。
     *
     * <p>与上一条同一几何，唯一差别是把生命调到 0；三个「被挡」的格必须全部转为可见。
     * 只验「挡住」不验「不挡」，会把「任何固定物建筑always挡」的坏实现放绿。
     */
    @Test
    void fixedBuildingWithZeroHealthStopsBlocking() {
        World world = newWorld(7, 7);
        FixedBuilding building = newFixedBuilding(world, "残墙");
        String campaignCharacterId = building.campaignCharacterId();
        place(world, building.characterId(), 2, 3);

        // 先确认生命 > 0 时确实挡（前置断言，否则本条可能因为「压根没挡」而假绿）
        Set<VisionService.Cell> before = visionService.visibleCells(world.campaignId(), world.mapId(), 7, 7,
                List.of(new VisionService.Observer("observer", 2, 1, 5)));
        assertThat(before).as("前置：生命 > 0 时挡后方").doesNotContain(new VisionService.Cell(2, 4));

        ResponseEntity<Map> health = post("/api/campaigns/" + world.campaignId() + "/characters/"
                + campaignCharacterId + "/fixed-building-health", body("healthPoint", 0), world.shopToken());
        assertThat(health.getStatusCode()).as("调生命值应当成功：%s", health.getBody()).isEqualTo(HttpStatus.OK);

        Set<VisionService.Cell> after = visionService.visibleCells(world.campaignId(), world.mapId(), 7, 7,
                List.of(new VisionService.Observer("observer", 2, 1, 5)));
        assertThat(after).as("生命归 0 → 不再遮挡，后方格恢复可见").contains(
                new VisionService.Cell(2, 4), new VisionService.Cell(2, 5));
    }

    // ==================== 5. 探索记忆 ====================

    /**
     * 判据 ⑤：探索记忆**落库且幂等**。
     *
     * <p>玩家调两次 {@code /vision/explore}：第一次写入本次可见格（36 格），第二次 {@code newlyExplored = 0}；
     * 然后把玩家移走（位置改到 (6,6)）再读 {@code /board}——旧区域必须仍在 {@code exploredRows} 里
     * （这就是「已探索保留轮廓」的落库证据），而 {@code visibleRows} 只包含新位置周围。
     */
    @Test
    void exploreIsIdempotentAndPersistsMemory() {
        World world = newWorld(7, 7);
        place(world, world.playerCharacterId(), 0, 0);

        Map<String, Object> first = data(post("/api/campaigns/" + world.campaignId() + "/vision/explore",
                body("mapId", world.mapId()), world.playerToken()));
        assertThat(first.get("newlyExplored")).as("第一次至少写入可见的 36 格").isEqualTo(36);
        assertThat(first.get("exploredCount")).as("已探索总数 = 36").isEqualTo(36);

        Map<String, Object> second = data(post("/api/campaigns/" + world.campaignId() + "/vision/explore",
                body("mapId", world.mapId()), world.playerToken()));
        assertThat(second.get("newlyExplored")).as("幂等：第二次不重复写").isEqualTo(0);
        assertThat(second.get("exploredCount")).as("已探索总数保持不变").isEqualTo(36);

        // 把玩家挪到 (6,6)：可见集合换成右下角，但已探索记忆必须同时保留左上角
        jdbc.update("update public.t_character_position set row_no = 6, col_no = 6"
                + " where character_id = ? and map_id = ?", world.playerCharacterId(), world.mapId());
        Map<String, Object> board = boardOf(world, world.playerToken());
        Map<String, Object> vision = visionOf(board);
        assertThat(maskCount((List<?>) vision.get("visibleRows")))
                .as("新位置 (6,6) 视野 5 → 第 1~6 行 × 第 1~6 列 = 36 格").isEqualTo(36);
        assertThat(maskAt((List<?>) vision.get("exploredRows"), 0, 0))
                .as("已探索记忆保留旧区域（(0,0) 仍算已探索）").isTrue();
        assertThat(maskAt((List<?>) vision.get("visibleRows"), 0, 0))
                .as("但 (0,0) 当前不可见（否则就不是迷雾而是记忆不分）").isFalse();
    }

    // ==================== 6. 共享开关 ====================

    /**
     * 判据 ⑥：店家开 / 关 NPC 视野共享的**权限**与**效果**。
     *
     * <ul>
     *   <li>默认关：玩家的可见集合只有自己那张玩家卡的范围；</li>
     *   <li>店家开共享 → 玩家的可见集合变大（NPC 的视野并进来）；</li>
     *   <li>玩家调共享端点 → {@code 40300}（角色注解拦在服务层之前）；</li>
     *   <li>对**玩家卡**开共享 → {@code 40000}（只有 NPC / 固定物建筑可共享）。</li>
     * </ul>
     */
    @Test
    void visionShareIsShopOnlyAndWidensPlayerVision() {
        World world = newWorld(9, 9);
        // 玩家卡在左上角、NPC 在右下角：两者的可见集合几乎不重叠，开共享才看得出来
        place(world, world.playerCharacterId(), 0, 0);
        String npcId = newNpcCard(world, "共享NPC");
        ResponseEntity<Map> added = post("/api/campaigns/" + world.campaignId() + "/characters",
                body("characterId", npcId), world.shopToken());
        String npcCampaignCharacterId = data(added).get("campaignCharacterId").toString();
        place(world, npcId, 8, 8);

        int before = maskCount((List<?>) visionOf(boardOf(world, world.playerToken())).get("visibleRows"));
        assertThat(before).as("默认不共享：玩家只看自己卡的范围（5 → 6×6 = 36）").isEqualTo(36);

        // 店家开共享
        ResponseEntity<Map> shared = post("/api/campaigns/" + world.campaignId() + "/characters/"
                + npcCampaignCharacterId + "/vision-share", body("shared", true), world.shopToken());
        assertThat(shared.getStatusCode()).as("店家开共享应当成功：%s", shared.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(shared).get("visionSharedToPlayers")).as("回执带出共享状态").isEqualTo(1);

        Map<String, Object> board = boardOf(world, world.playerToken());
        Map<String, Object> vision = visionOf(board);
        assertThat(maskCount((List<?>) vision.get("visibleRows")))
                .as("共享后玩家可见集合变大（NPC 的 36 格并进来）").isGreaterThan(before);
        assertThat(maskAt((List<?>) vision.get("visibleRows"), 8, 8))
                .as("NPC 所在格对玩家变为可见").isTrue();
        assertThat((List<Object>) (List<?>) vision.get("sharedCampaignCharacterIds"))
                .as("玩家的 vision 块带出已共享的战役角色卡").contains(npcCampaignCharacterId);

        // 关回去：可见集合恢复
        post("/api/campaigns/" + world.campaignId() + "/characters/" + npcCampaignCharacterId
                + "/vision-share", body("shared", false), world.shopToken());
        assertThat(maskCount((List<?>) visionOf(boardOf(world, world.playerToken())).get("visibleRows")))
                .as("关掉共享后可见集合恢复").isEqualTo(before);

        // 玩家调 → 40300（角色注解）
        assertError(post("/api/campaigns/" + world.campaignId() + "/characters/" + npcCampaignCharacterId
                        + "/vision-share", body("shared", true), world.playerToken()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.code());

        // 对玩家卡开 → 40000
        ResponseEntity<Map> onPlayer = post("/api/campaigns/" + world.campaignId() + "/characters/"
                        + world.playerCampaignCharacterId() + "/vision-share",
                body("shared", true), world.shopToken());
        assertError(onPlayer, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
    }

    // ==================== 通用小工具 ====================

    /** 用可变的 LinkedHashMap 拼请求体：Map.of 不收 null（「不给目标」这类省略项要靠它）。 */
    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> bodyMap = new java.util.LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            bodyMap.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return bodyMap;
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, int code) {
        assertThat(resp.getStatusCode()).as("错误响应的 HTTP 状态：%s", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody() == null ? null : resp.getBody().get("code"))
                .as("错误响应的业务码：%s", resp.getBody()).isEqualTo(code);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    // ==================== 夹具 ====================

    /** 一套「店家 + 玩家（在团、带玩家卡）+ 剧本 + 章节 + 地图 + 战役」。 */
    private record World(String shopToken, String playerToken, String playerId,
                         String campaignId, String playerCharacterId, String playerCampaignCharacterId,
                         String mapId) {
    }

    private World newWorld(int rows, int cols) {
        String label = UUID.randomUUID().toString().substring(0, 6);
        String shopToken = createShopAndLogin("it_b148_shop_" + suffix + "_" + label);

        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "视野剧本_" + suffix + "_" + label, "scenarioSummary", "自动化测试"), shopToken))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), shopToken))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, shopToken);
        post("/api/scenarios/" + scenarioId + "/publish", null, shopToken);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "视野书架_" + suffix + "_" + label), shopToken))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), shopToken);

        // 地图必须在战役之前建：建战役时会镜像第 1 章地图（与既有批次同一顺序要求）
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "视野地图_" + suffix + "_" + label,
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), shopToken))
                .get("mapId").toString();
        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "视野团_" + suffix + "_" + label, "scenarioId", scenarioId), shopToken))
                .get("campaignId").toString();

        // 玩家：账号 → 拉进战役 → 玩家卡 → 卡进团
        String playerToken = createUserAndLogin("it_b148_ply_" + suffix + "_" + label, com.flyfish.prd.security.Roles.PLAYER);
        String playerId = userIdOf(playerToken);
        assertThat(post("/api/campaigns/" + campaignId + "/members",
                body("userId", playerId), shopToken).getStatusCode())
                .as("拉玩家进战役应当成功").isEqualTo(HttpStatus.OK);
        String playerCharacterId = data(post("/api/characters", body(
                "characterName", "视野玩家_" + suffix + "_" + label,
                "gender", "M", "raceId", fixtureRaceId()), playerToken)).get("characterId").toString();
        post("/api/characters/" + playerCharacterId + "/enable", null, playerToken);
        // 用户 2026-12-19：玩家不能自助放卡，由店家拉卡进战役
        String playerCampaignCharacterId = data(post("/api/campaigns/" + campaignId + "/characters",
                body("characterId", playerCharacterId), shopToken)).get("campaignCharacterId").toString();
        return new World(shopToken, playerToken, playerId, campaignId,
                playerCharacterId, playerCampaignCharacterId, mapId);
    }

    private String newNpcCard(World world, String name) {
        String characterId = data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()),
                world.shopToken())).get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, world.shopToken());
        return characterId;
    }

    /** 一张已引入本战役的固定物建筑：`characterId` = **实例**卡（站位 / 遮挡判定都读它）。 */
    private record FixedBuilding(String characterId, String campaignCharacterId) {
    }

    /**
     * 建一张**固定物建筑**模板卡（D162 / 契约 §134），并把它**引入本战役**。
     *
     * <p>两步不能省：批次 145（D164 追加 / 契约 §137）起「引入」会为模板**新建一个实例**
     * （独立 `character_id`，`source_character_id` 指回模板），镜像与站位都落在实例上。
     * 直接用模板卡的 id 落位会得到「模板在图上、但本战役没有它的镜像」这种脏状态——
     * 生命值读的是实际卡、调生命值写的是实例副本，两边对不上。
     *
     * <p>必须给数值：批次 95 起「空值按 0」，空数值的卡进战役后生效生命值 = 0，
     * 而**生命为 0 的固定物建筑不遮挡**（契约 §140.2 R4）——那样遮挡用例会变成「因为压根不挡而假绿」。
     * 等级 10、体质 2 → 生命上限 = 2 × 10 + 10 = 30 > 0。
     */
    private FixedBuilding newFixedBuilding(World world, String name) {
        String templateId = data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "characterKind", "FIXED_BUILDING",
                "gender", "M", "raceId", fixtureRaceId(),
                "level", 10, "strength", 2, "constitution", 2,
                "spirit", 2, "agility", 2, "charm", 2),
                world.shopToken())).get("characterId").toString();
        post("/api/npc-characters/" + templateId + "/enable", null, world.shopToken());
        Map<String, Object> added = data(post("/api/campaigns/" + world.campaignId() + "/characters",
                body("characterId", templateId), world.shopToken()));
        return new FixedBuilding(added.get("characterId").toString(),
                added.get("campaignCharacterId").toString());
    }

    /**
     * 把角色卡放到地图某格（直插 {@code T_CHARACTER_POSITION}）。
     *
     * <p>站位写入是位置模块的判据（体力 / 占格 / 建筑内外），本类只关心「已经站在哪儿」；
     * 与 {@code Batch147SpeechBubbleFlowTest#place} 同一做法。注意入参是**实际卡 id**。
     */
    private void place(World world, String characterId, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                "p" + UUID.randomUUID().toString().replace("-", "").substring(0, 31),
                characterId, world.mapId(), rowNo, colNo, LocalDateTime.now(), LocalDateTime.now());
    }

    private Map<String, Object> boardOf(World world, String token) {
        return data(get("/api/campaigns/" + world.campaignId() + "/board", token));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> visionOf(Map<String, Object> board) {
        Object vision = board.get("vision");
        assertThat(vision).as("/board 必须带 vision 块（契约 §140.3）").isNotNull();
        return (Map<String, Object>) vision;
    }

    private Map<String, Object> characterRow(Map<String, Object> board, String characterId) {
        List<Map<String, Object>> characters = (List<Map<String, Object>>) board.get("characters");
        return characters.stream()
                .filter(row -> characterId.equals(row.get("characterId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("桌面上应有这张卡：" + characterId));
    }

    /** 掩码总格数（所有行的 '1' 计数）。 */
    private static int maskCount(List<?> rows) {
        int count = 0;
        for (Object row : rows) {
            String mask = String.valueOf(((Map<?, ?>) row).get("mask"));
            for (int i = 0; i < mask.length(); i++) {
                if (mask.charAt(i) == '1') {
                    count++;
                }
            }
        }
        return count;
    }

    /** 读某一格的位（该行不在掩码表里 = 未命中）。 */
    private static boolean maskAt(List<?> rows, int rowNo, int colNo) {
        for (Object row : rows) {
            Map<?, ?> map = (Map<?, ?>) row;
            if (((Number) map.get("rowNo")).intValue() == rowNo) {
                String mask = String.valueOf(map.get("mask"));
                return colNo < mask.length() && mask.charAt(colNo) == '1';
            }
        }
        return false;
    }
}

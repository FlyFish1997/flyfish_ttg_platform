package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 角色位置与「建筑内外行动」的端到端测试（契约 §12.4，应用层校验第 33 条）。
 *
 * 固定场景（{@link #newFixture()}，一张 5×5 的图，两栋楼）：
 *
 * ```
 *   col →   0     1     2     3     4
 * row 0     .     .     .     .     .
 * row 1     .   [A内] [A门] [B门] [B内]
 * row 2     .     .     .     .     .
 * ```
 *
 * - **楼 A**：形状 2×1 摆在 (1,1) → (1,1) 普通格、(1,2) 出入口；
 * - **楼 B**：形状 2×1 摆在 (1,3) → (1,3) 出入口、(1,4) 普通格；
 * - 于是 A 门 (1,2) 与 B 门 (1,3) **相邻**——规则 5「门口对门口」就发生在这一对上。
 *
 * 两栋楼都用**真接口**建（建图 → 建建筑 → 落位），不用 jdbc 假装：万一 building 模块的物化
 * 没落进 `T_MAP_BUILDING_CELL`，这里第一条用例就会红，而不是被一个假 fixture 掩盖。
 * 只有"把**单独一格**改成废墟"用 jdbc——§12.3 的逐格 `ruin` 端点属同批另一块工作，
 * 本测试**不依赖同批未完成的东西**。
 */
class PositionFlowTest extends AbstractApiTest {

    /** 位置出参的完整字段集——多一个少一个都要被这条哨兵看见。 */
    private static final Set<String> POSITION_FIELDS = Set.of(
            "positionId", "characterId", "mapId", "rowNo", "colNo", "mapBuildingId",
            "insideBuilding", "status", "enteredAt", "createdAt", "updatedAt");

    // ---------- 放置：新行 / 唯一约束 ----------

    @Test
    void placingCreatesAnOnMapRowWhenThereWasNone() {
        Fixture f = newFixture();

        Map<String, Object> view = moveOk(f.token, f.characterId, f.mapId, 0, 0);

        assertThat(view.get("status")).isEqualTo("ON_MAP");
        assertThat(view.get("insideBuilding")).isEqualTo(false);
        assertThat(view.get("mapBuildingId")).isNull();
        assertThat(view.get("positionId")).isNotNull();
        assertThat(view.get("createdAt")).isNotNull();
    }

    /** 唯一约束 `(character_id, map_id)`：一张图一行，再走一步是**改**不是**插**。 */
    @Test
    void positionIsOneRowPerCharacterAndMap() {
        String token = createShopAndLogin(login("onerow"));
        String map1 = newMap(token, "图一", 3, 3);
        String map2 = newMap(token, "图二", 3, 3);
        String npc = newNpc(token, "跨图NPC");

        String firstId = moveOk(token, npc, map1, 0, 0).get("positionId").toString();
        moveOk(token, npc, map2, 1, 1);
        String againId = moveOk(token, npc, map1, 2, 2).get("positionId").toString();

        assertThat(againId).as("同一张图再走一步必须复用同一行").isEqualTo(firstId);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position where character_id = ?",
                Integer.class, npc)).as("两张图两行").isEqualTo(2);
        assertThat(data(readPosition(token, npc, map1)).get("rowNo")).isEqualTo(2);
        assertThat(data(readPosition(token, npc, map2)).get("rowNo")).isEqualTo(1);
    }

    @Test
    void readingPositionWithoutRecordIs40410() {
        Fixture f = newFixture();

        ResponseEntity<Map> resp = readPosition(f.token, f.characterId, f.mapId);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.POSITION_NOT_FOUND.code());
    }

    // ---------- 规则 1：未在建筑内，不得踩在建筑格上 ----------

    @Test
    void rule1_outsideCannotStepOntoABuildingCell() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 0, 0);

        ResponseEntity<Map> resp = move(f.token, f.characterId, f.mapId, 1, 1);   // A 的普通格

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.OUTSIDE_CANNOT_WALK_BUILDING.code());
        // 失败不留痕：位置还在 (0,0)
        Map<String, Object> still = data(readPosition(f.token, f.characterId, f.mapId));
        assertThat(still.get("rowNo")).isEqualTo(0);
        assertThat(still.get("colNo")).isEqualTo(0);
        assertThat(still.get("insideBuilding")).isEqualTo(false);
    }

    // ---------- 规则 2：建筑内，同一落位内自由走 ----------

    /**
     * ⚠️ 比 `enteredAt` 必须**同源同精度**，这条用例踩过：
     *
     * 第一次"进门"的**响应**是内存里的纳秒值（`...4446776`），而第二次移动的响应是**从库里
     * 读回**的行、H2 的 `timestamp` 是微秒（`...444678`）——两种表示会在小数第 7 位差 400ns。
     * 直接拿"响应比响应"就会稳定地红，而那不是产品缺陷。
     *
     * 所以基准改成**也从库里读回**（同样的 API，只是多读一次），再截到毫秒比较；
     * 另外在**库层**直接断言 `entered_at` 那一列一个字都没变。两条一起，既避开精度噪音，
     * 又不会退化成"只断言非空"：真把 `enteredAt` 重置了，库那一列会变、出参也会晚一个
     * HTTP 往返（毫秒以上），两条断言都会红。
     */
    @Test
    void rule2_canWalkFreelyInsideTheSamePlacement() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 1, 2);   // 进 A（门口）

        // 基准：与后面那次移动的出参同一来源、同一精度（都是库里的微秒值）
        Map<String, Object> afterEnter = data(readPosition(f.token, f.characterId, f.mapId));
        String enteredAtInDbBefore = enteredAtInDb(f.characterId, f.mapId);
        assertThat(afterEnter.get("insideBuilding")).isEqualTo(true);
        assertThat(enteredAtInDbBefore).isNotNull();

        Map<String, Object> moved = moveOk(f.token, f.characterId, f.mapId, 1, 1);   // 同一栋的普通格

        assertThat(moved.get("insideBuilding")).isEqualTo(true);
        assertThat(moved.get("mapBuildingId")).isEqualTo(f.placementA);
        // ① 库层：同栋内换一格，**进门时间那一列不变**（真被重置必然不同）
        assertThat(enteredAtInDb(f.characterId, f.mapId))
                .as("同栋内换格不该重置 entered_at").isEqualTo(enteredAtInDbBefore);
        // ② 响应层：出参给的还是那次进门的时间
        assertThat(moved.get("enteredAt")).isNotNull();
        assertThat(toMillis(moved.get("enteredAt")))
                .as("出参也该是原来那次进门的时间").isEqualTo(toMillis(afterEnter.get("enteredAt")));
    }

    // ---------- 规则 3：进出必须走出入口格 ----------

    @Test
    void rule3_walkingOntoAnEntranceEntersTheBuilding() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 0, 0);

        Map<String, Object> view = moveOk(f.token, f.characterId, f.mapId, 1, 2);   // A 的门口

        assertThat(view.get("status")).isEqualTo("ON_MAP");
        assertThat(view.get("insideBuilding")).as("到达出入口格即视为进入（规则 8）").isEqualTo(true);
        assertThat(view.get("mapBuildingId")).isEqualTo(f.placementA);
        assertThat(view.get("enteredAt")).isNotNull();

        // 落地也要对：库里的 map_building_id 真的写上了
        assertThat(jdbc.queryForObject(
                "select map_building_id from public.t_character_position "
                        + "where character_id = ? and map_id = ?", String.class, f.characterId, f.mapId))
                .isEqualTo(f.placementA);
    }

    @Test
    void rule3_walkingOutFromAnEntranceLeavesTheBuilding() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 1, 2);   // 进 A（站在门口）

        Map<String, Object> out = moveOk(f.token, f.characterId, f.mapId, 0, 0);   // 门口 → 建筑外

        assertThat(out.get("insideBuilding")).isEqualTo(false);
        assertThat(out.get("mapBuildingId")).isNull();
        assertThat(out.get("enteredAt")).isNull();
    }

    @Test
    void rule3_leavingFromANonEntranceCellIs40910() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 1, 2);   // 进 A（门口）
        moveOk(f.token, f.characterId, f.mapId, 1, 1);   // 走到 A 的普通格

        ResponseEntity<Map> resp = move(f.token, f.characterId, f.mapId, 0, 0);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.INSIDE_CANNOT_LEAVE_BUILDING.code());
    }

    // ---------- 规则 4：RUINS 格不算建筑格 ----------

    @Test
    void rule4_ruinsCellIsJustGround() {
        Fixture f = newFixture();
        ruinOneCell(f.placementA, 1, 1);   // A 的普通格变废墟

        Map<String, Object> view = moveOk(f.token, f.characterId, f.mapId, 1, 1);

        assertThat(view.get("insideBuilding")).as("踩在废墟上不算进了楼").isEqualTo(false);
        assertThat(view.get("mapBuildingId")).isNull();
    }

    @Test
    void rule4_ruinsCellUnderFeetMeansNotInside() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 1, 2);   // 进 A
        ruinOneCell(f.placementA, 1, 2);                 // 脚下那一格变废墟

        // 派生口径立刻认为"不在建筑内"——不用等服务端去修数据
        assertThat(data(readPosition(f.token, f.characterId, f.mapId)).get("insideBuilding"))
                .isEqualTo(false);
        // 于是可以直接走到建筑外（规则 4：站在废墟上不触发规则 3）
        Map<String, Object> out = moveOk(f.token, f.characterId, f.mapId, 0, 0);
        assertThat(out.get("insideBuilding")).isEqualTo(false);
        assertThat(out.get("mapBuildingId")).isNull();
    }

    @Test
    void rule4_wholeBuildingDestroyedFreesWhoeverWasInside() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 1, 2);   // 进 A
        destroyPlacement(f.token, f.mapId, f.placementA);

        assertThat(data(readPosition(f.token, f.characterId, f.mapId)).get("insideBuilding"))
                .as("整栋变废墟 → 那栋楼对移动规则整体消失").isEqualTo(false);
        assertThat(moveOk(f.token, f.characterId, f.mapId, 0, 0).get("status")).isEqualTo("ON_MAP");

        // 曾经的门口现在只是废墟：可以踩，但**不算进入**
        Map<String, Object> onRuinsEntrance = moveOk(f.token, f.characterId, f.mapId, 1, 2);
        assertThat(onRuinsEntrance.get("insideBuilding")).isEqualTo(false);
        assertThat(onRuinsEntrance.get("mapBuildingId")).isNull();
    }

    /**
     * 已撤下的落位**不算建筑格**——这条只能靠"看落位状态"才判得出来：
     * 撤下不动格子数据，所以那些格子的 `cell_type` 还是 FLOOR，光看格子会误判成楼里。
     */
    @Test
    void rule4_removedPlacementDoesNotCountAsBuilding() {
        Fixture f = newFixture();
        removePlacement(f.token, f.mapId, f.placementA);

        Map<String, Object> view = moveOk(f.token, f.characterId, f.mapId, 1, 1);   // A 原来的普通格

        assertThat(view.get("insideBuilding")).isEqualTo(false);
        assertThat(view.get("mapBuildingId")).isNull();
    }

    // ---------- 规则 5：门口对门口可以楼间互走 ----------

    @Test
    void rule5_entranceToEntranceWalksBetweenTwoBuildings() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 1, 2);   // 进 A（A 门）

        Map<String, Object> view = moveOk(f.token, f.characterId, f.mapId, 1, 3);   // B 门

        assertThat(view.get("insideBuilding")).isEqualTo(true);
        assertThat(view.get("mapBuildingId")).isEqualTo(f.placementB);
        assertThat(view.get("mapBuildingId")).isNotEqualTo(f.placementA);
    }

    @Test
    void rule5_buildingToBuildingWithoutBothEntrancesIs40911() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 1, 2);   // 进 A（A 门）

        // ① 我在门口，但目标是 B 的普通格 → 不算"门对门"
        ResponseEntity<Map> toNormalCell = move(f.token, f.characterId, f.mapId, 1, 4);
        assertThat(toNormalCell.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(toNormalCell.getBody().get("code")).isEqualTo(ErrorCode.MUST_USE_ENTRANCE.code());

        // ② 我走到 A 的普通格，目标虽然是 B 的门 → 我这边没站在门上，也不行
        moveOk(f.token, f.characterId, f.mapId, 1, 1);
        ResponseEntity<Map> toEntrance = move(f.token, f.characterId, f.mapId, 1, 3);
        assertThat(toEntrance.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(toEntrance.getBody().get("code")).isEqualTo(ErrorCode.MUST_USE_ENTRANCE.code());
    }

    // ---------- 规则 6：只有角色归属方能读写 ----------

    @Test
    void otherShopCannotReadOrWriteMyCharacterPosition() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 0, 0);
        String other = createShopAndLogin(login("other"));

        // 别人的卡**看不见** → 读 40406（不泄露存在性）
        ResponseEntity<Map> read = readPosition(other, f.characterId, f.mapId);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(read.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());

        // 可见但非归属方 → 写 40302
        ResponseEntity<Map> write = move(other, f.characterId, f.mapId, 1, 2);
        assertThat(write.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(write.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());

        ResponseEntity<Map> leave = post(
                "/api/characters/" + f.characterId + "/position/leave", null, other);
        assertThat(leave.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(leave.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    /**
     * 玩家账号走这两个接口拿到的也是 **40406 / 40302**，不是 40300——
     * §12.4 的错误码表里**没有**这个模块的 40300，所以这里刻意不挂
     * `@PreAuthorize(SHOP_OR_ADMIN)`（❓已报 Lead 待确认）。
     * 实际上玩家也没有 NPC 卡可用（建卡就要店家），所以这两个码就是它的答案。
     */
    @Test
    void playerCannotReadOrWriteSomeoneElsesPosition() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 0, 0);
        String player = createUserAndLogin(login("player"), Roles.PLAYER);

        assertThat(readPosition(player, f.characterId, f.mapId).getBody().get("code"))
                .isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());
        assertThat(move(player, f.characterId, f.mapId, 0, 0).getBody().get("code"))
                .isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    @Test
    void unknownCharacterIs40406() {
        Fixture f = newFixture();
        String ghost = "it_no_such_char_" + suffix;

        ResponseEntity<Map> read = readPosition(f.token, ghost, f.mapId);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(read.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());

        ResponseEntity<Map> write = move(f.token, ghost, f.mapId, 0, 0);
        assertThat(write.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(write.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());
    }

    // ---------- 规则 7：地图 / 坐标 ----------

    /** 角色是我的、地图是别人的 → **40407**；"不存在"与"不是我的"给同一个答案。 */
    @Test
    void mapMustBeMineToo() {
        String mine = createShopAndLogin(login("m1"));
        String otherShop = createShopAndLogin(login("m2"));
        String otherMap = newMap(otherShop, "别人的图", 3, 3);
        String myNpc = newNpc(mine, "我的NPC");

        ResponseEntity<Map> write = move(mine, myNpc, otherMap, 0, 0);
        assertThat(write.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(write.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());

        assertThat(readPosition(mine, myNpc, otherMap).getBody().get("code"))
                .isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
        // 陌生的 mapId 也一样是 40407（不区分）
        assertThat(move(mine, myNpc, "it_no_such_map_" + suffix, 0, 0).getBody().get("code"))
                .isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
    }

    /** 缺 mapId 要的是 **40000**（参数不合法），不是 50000。 */
    @Test
    void missingMapIdIsRejectedAsParamInvalid() {
        Fixture f = newFixture();

        ResponseEntity<Map> read = get("/api/characters/" + f.characterId + "/position", f.token);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(read.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        ResponseEntity<Map> write = put("/api/characters/" + f.characterId + "/position",
                Map.of("rowNo", 0, "colNo", 0), f.token);
        assertThat(write.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(write.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    @Test
    void outOfRangeCoordinatesAreRejected() {
        Fixture f = newFixture();   // 5×5

        ResponseEntity<Map> beyond = move(f.token, f.characterId, f.mapId, 5, 0);
        assertThat(beyond.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(beyond.getBody().get("code")).isEqualTo(ErrorCode.CELL_COORD_OUT_OF_RANGE.code());

        ResponseEntity<Map> negative = move(f.token, f.characterId, f.mapId, -1, 0);
        assertThat(negative.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(negative.getBody().get("code")).isEqualTo(ErrorCode.CELL_COORD_OUT_OF_RANGE.code());
    }

    // ---------- 离场 ----------

    @Test
    void leaveKeepsTheRowAndMarksOffMap() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 1, 2);   // 先进楼

        ResponseEntity<Map> leave = post(
                "/api/characters/" + f.characterId + "/position/leave", null, f.token);
        assertThat(leave.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> left = dataList(leave);
        assertThat(left).hasSize(1);
        assertThat(left.get(0).get("status")).isEqualTo("OFF_MAP");
        assertThat(left.get(0).get("insideBuilding")).isEqualTo(false);
        assertThat(left.get(0).get("mapBuildingId")).isNull();

        // **行还在**（约定 2：不物理删除）——再查得到，只是已离场
        Map<String, Object> after = data(readPosition(f.token, f.characterId, f.mapId));
        assertThat(after.get("status")).isEqualTo("OFF_MAP");
        assertThat(after.get("insideBuilding")).isEqualTo(false);
        assertThat(after.get("mapBuildingId")).isNull();
        assertThat(after.get("positionId")).isEqualTo(left.get(0).get("positionId"));
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position where character_id = ? and map_id = ?",
                Integer.class, f.characterId, f.mapId)).as("离场不删行").isEqualTo(1);
    }

    /** 离场幂等：行还在，所以再离场一次照样成功（不是 40410）。 */
    @Test
    void leavingTwiceIsIdempotent() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 0, 0);

        post("/api/characters/" + f.characterId + "/position/leave", null, f.token);
        ResponseEntity<Map> again = post(
                "/api/characters/" + f.characterId + "/position/leave", null, f.token);

        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dataList(again).get(0).get("status")).isEqualTo("OFF_MAP");
    }

    @Test
    void leaveWithoutAnyRowIs40410() {
        Fixture f = newFixture();

        ResponseEntity<Map> resp = post(
                "/api/characters/" + f.characterId + "/position/leave", null, f.token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.POSITION_NOT_FOUND.code());
    }

    /** 传了 `mapId` 就只离那一张图（可选参数，见 Controller 注释与汇报里的存疑点）。 */
    @Test
    void leaveWithMapIdNarrowsToThatMap() {
        String token = createShopAndLogin(login("leave1"));
        String map1 = newMap(token, "图一", 3, 3);
        String map2 = newMap(token, "图二", 3, 3);
        String npc = newNpc(token, "两图NPC");
        moveOk(token, npc, map1, 0, 0);
        moveOk(token, npc, map2, 1, 1);

        ResponseEntity<Map> leave = post(
                "/api/characters/" + npc + "/position/leave?mapId=" + map1, null, token);

        assertThat(leave.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dataList(leave)).hasSize(1);
        assertThat(data(readPosition(token, npc, map1)).get("status")).isEqualTo("OFF_MAP");
        assertThat(data(readPosition(token, npc, map2)).get("status")).as("另一张图不受影响")
                .isEqualTo("ON_MAP");
    }

    /** 不带 `mapId` 时，该角色在所有图上的行都离场。 */
    @Test
    void leaveWithoutMapIdLeavesEveryMap() {
        String token = createShopAndLogin(login("leave2"));
        String map1 = newMap(token, "图一", 3, 3);
        String map2 = newMap(token, "图二", 3, 3);
        String npc = newNpc(token, "两图NPC");
        moveOk(token, npc, map1, 0, 0);
        moveOk(token, npc, map2, 1, 1);

        ResponseEntity<Map> leave = post("/api/characters/" + npc + "/position/leave", null, token);

        assertThat(leave.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dataList(leave)).hasSize(2);
        assertThat(data(readPosition(token, npc, map1)).get("status")).isEqualTo("OFF_MAP");
        assertThat(data(readPosition(token, npc, map2)).get("status")).isEqualTo("OFF_MAP");
    }

    // ---------- 规则 8：本批不扣体力 ----------

    /**
     * 「移动扣体力」（应用层校验第 27 条 = Q-67）**明确不在本批**。这条用例是它的**否证对象**：
     *
     * 1. 来回进出 5 次（10 步）一次都不该被拒——真扣体力且体力有限的话，这里迟早会红；
     * 2. 出参字段集固定，没有 `cost` / `stamina` 这类"消耗"字段；
     * 3. 角色卡的数值列一行都没被写——体力若落库，最可能落在 `T_CHARACTER` 的那些列上。
     */
    @Test
    void movingDoesNotDeductStamina() {
        Fixture f = newFixture();

        for (int i = 0; i < 5; i++) {
            moveOk(f.token, f.characterId, f.mapId, 1, 2);   // 从门口进
            moveOk(f.token, f.characterId, f.mapId, 0, 0);   // 从门口出
        }

        assertThat(data(readPosition(f.token, f.characterId, f.mapId)).keySet())
                .containsExactlyInAnyOrderElementsOf(POSITION_FIELDS);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character where character_id = ? and ("
                        + " level is not null or exp is not null or health_point is not null"
                        + " or stamina_point is not null or max_stamina_point is not null"
                        + " or strength is not null or agility is not null)",
                Integer.class, f.characterId)).as("移动不该往角色卡上写数值").isZero();
    }

    // ---------- 批次 7：玩家角色的位置可用性（契约 §15.1 / §15.2）----------
    //
    // 这一节只盯"**谁能调**、**能在哪张图上调**"。玩法判定不在这里重验（它在上面那批规则用例里），
    // 唯一例外是最后一条 ⑨：§15.3 要求玩家与 NPC **同规则**，所以用玩家卡再验一次"未进门踩建筑格"，
    // 防止"开放入口时把玩法判定一起放过了"。

    /** §15.1：**玩家卡（kind=PLAYER）也能用位置**——批次 4 时这里会因为"卡不是 NPC"而 40406。 */
    @Test
    void playerCardWorksOnMapOwnedByCaller() {
        String shop = createShopAndLogin(login("p7own"));
        String playerCard = newPlayerCard(shop, "店家名下的玩家卡");
        String mapId = newMap(shop, "店家自己的图", 5, 5);

        Map<String, Object> view = moveOk(shop, playerCard, mapId, 0, 0);

        assertThat(view.get("characterId")).isEqualTo(playerCard);
        assertThat(view.get("status")).isEqualTo("ON_MAP");
    }

    /** §15.2 玩家侧：**在团战役所挂剧本的章节下的地图**能用（这是本批新开的那条路）。 */
    @Test
    void playerCanUsePositionOnTheirCampaignScenarioMap() {
        CampaignAccess access = newCampaignAccess();

        Map<String, Object> view = moveOk(access.playerToken(), access.playerCard(), access.mapId(), 0, 0);

        assertThat(view.get("status")).isEqualTo("ON_MAP");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position where character_id = ? and map_id = ?",
                Integer.class, access.playerCard(), access.mapId())).as("位置真的落库了").isEqualTo(1);
    }

    /** 同一个店家的**别的图**（不在参战剧本下）→ 40407。 */
    @Test
    void playerCannotUseMapsOutsideTheirCampaign() {
        CampaignAccess access = newCampaignAccess();
        String unrelatedMap = newMap(access.shopToken(), "不参战的图", 3, 3);

        ResponseEntity<Map> resp = move(access.playerToken(), access.playerCard(), unrelatedMap, 0, 0);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
    }

    /** **已退团**（`LEFT`）不再授予图上权限（与批次 6 的 D5b 同口径）。 */
    @Test
    void leftMemberLosesMapAccess() {
        CampaignAccess access = newCampaignAccess();
        post("/api/campaigns/" + access.campaignId() + "/members/" + access.memberId() + "/remove",
                null, access.shopToken());

        ResponseEntity<Map> resp = move(access.playerToken(), access.playerCard(), access.mapId(), 0, 0);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
    }

    /** **战役已结束**（已完结 / 已取消）也不授予图上权限——保守取法，避免"历史权限"长期挂着。 */
    @Test
    void finishedCampaignDoesNotGrantMapAccess() {
        CampaignAccess access = newCampaignAccess();
        ResponseEntity<Map> finished = post(
                "/api/campaigns/" + access.campaignId() + "/finish", null, access.shopToken());
        assertThat(finished.getStatusCode()).as("结束战役应当成功：%s", finished.getBody())
                .isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> resp = move(access.playerToken(), access.playerCard(), access.mapId(), 0, 0);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
    }

    /** 店家的判法**照旧**：自己的图 200、别人的图 40407（本批没有放松店家那一侧）。 */
    @Test
    void shopAccessIsUnchangedByBatch7() {
        String mine = createShopAndLogin(login("p7m1"));
        String other = createShopAndLogin(login("p7m2"));
        String myCard = newNpc(mine, "我的NPC");
        String myMap = newMap(mine, "我的图", 3, 3);
        String otherMap = newMap(other, "别人的图", 3, 3);

        assertThat(moveOk(mine, myCard, myMap, 0, 0).get("status")).isEqualTo("ON_MAP");

        ResponseEntity<Map> denied = move(mine, myCard, otherMap, 0, 0);
        assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(denied.getBody().get("code")).isEqualTo(ErrorCode.MAP_NOT_FOUND.code());
    }

    /** §15.1 的两个错误码在**玩家卡**上同样成立：读不可见 → 40406；可见但非卡主 → 40302。 */
    @Test
    void otherPlayerCannotReadOrWriteMyPlayerCardsPosition() {
        CampaignAccess access = newCampaignAccess();
        String stranger = createUserAndLogin("it_pos_p7s_" + suffix, Roles.PLAYER);
        moveOk(access.playerToken(), access.playerCard(), access.mapId(), 0, 0);

        ResponseEntity<Map> read = readPosition(stranger, access.playerCard(), access.mapId());
        assertThat(read.getStatusCode()).as("别人的卡不可见 → 40406").isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(read.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());

        // 写：卡存在、但不是他的 → 40302（**在取图之前**判，所以不是 40407）
        ResponseEntity<Map> write = move(stranger, access.playerCard(), access.mapId(), 0, 0);
        assertThat(write.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(write.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    /**
     * ⑨ §15.3：**玩法规则对玩家同一条**——开放入口不等于放过玩法判定。
     *
     * 先验"未进门踩建筑格 → 40909"，再验整条链对玩家是通的（从门口进去会被判定为"在建筑内"）；
     * 只验前者的话，"把玩法判定整个跳过"也能通过，所以两条一起才说明问题。
     */
    @Test
    void buildingRulesStillApplyToPlayerCards() {
        CampaignAccess access = newCampaignAccess();
        // 店家在自己的参战图上摆一栋楼：形状 2×1 —— (1,1) 普通格、(1,2) 出入口
        String building = newBuilding(access.shopToken(), "参战图上的楼",
                List.of(shapeCell(0, 0, 0), shapeCell(0, 1, 1)));
        placeBuilding(access.shopToken(), access.mapId(), building, 1, 1);
        moveOk(access.playerToken(), access.playerCard(), access.mapId(), 0, 0);

        ResponseEntity<Map> ontoBuildingCell = move(
                access.playerToken(), access.playerCard(), access.mapId(), 1, 1);
        assertThat(ontoBuildingCell.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(ontoBuildingCell.getBody().get("code"))
                .isEqualTo(ErrorCode.OUTSIDE_CANNOT_WALK_BUILDING.code());

        Map<String, Object> entered = moveOk(
                access.playerToken(), access.playerCard(), access.mapId(), 1, 2);
        assertThat(entered.get("insideBuilding")).as("从门口进去照样自动判定进入").isEqualTo(true);
        assertThat(entered.get("mapBuildingId")).isNotNull();
    }

    /** §15.2 的玩家侧场景：剧本（已上架）→ 战役（玩家在团）→ 章节 → 图，外加玩家自己的卡。 */
    private record CampaignAccess(String shopToken, String playerToken, String playerId,
                                  String campaignId, String memberId, String scenarioId,
                                  String mapId, String playerCard) {
    }

    private CampaignAccess newCampaignAccess() {
        String shop = createShopAndLogin(login("cf"));
        String player = createUserAndLogin("it_pos_cfp_" + suffix, Roles.PLAYER);
        String playerId = userIdOf(player);

        // 剧本 → 发布 → 挂上自己的书架（建战役的前置是校验 2「剧本必须在本店家书架上」）
        String scenarioId = newScenario(shop, "参战剧本");
        post("/api/scenarios/" + scenarioId + "/publish", null, shop);
        shelveScenario(shop, scenarioId, "参战书架");

        // 章节 + 图：图挂在**该剧本下的章节**上，§15.2 的链路才成立
        String chapterId = newChapter(shop, scenarioId, 1, "参战章节");
        String mapId = newMapForChapter(shop, chapterId, "参战图", 5, 5);

        // 战役 + 拉人（在团 = ACTIVE），玩家自己的卡
        String campaignId = newCampaign(shop, scenarioId, "参战战役");
        String memberId = addMember(shop, campaignId, playerId);
        String playerCard = newPlayerCard(player, "玩家的卡");

        return new CampaignAccess(shop, player, playerId, campaignId, memberId, scenarioId, mapId, playerCard);
    }

    // ---------- 固定场景 ----------

    /** 一个「一图两栋楼」的场景。 */
    private record Fixture(String token, String mapId, String characterId,
                           String placementA, String placementB) {
    }

    /**
     * 建固定场景（见类注释的图）：5×5 的图，楼 A 在 (1,1)-(1,2)、楼 B 在 (1,3)-(1,4)，
     * 两栋楼的门分别在 (1,2) 与 (1,3) —— **相邻**。
     */
    private Fixture newFixture() {
        String token = createShopAndLogin(login("fx"));
        String mapId = newMap(token, "两栋楼", 5, 5);
        String buildingA = newBuilding(token, "楼A", List.of(shapeCell(0, 0, 0), shapeCell(0, 1, 1)));
        String buildingB = newBuilding(token, "楼B", List.of(shapeCell(0, 0, 1), shapeCell(0, 1, 0)));
        String placementA = placeBuilding(token, mapId, buildingA, 1, 1);
        String placementB = placeBuilding(token, mapId, buildingB, 1, 3);
        String characterId = newNpc(token, "位置测试NPC");
        return new Fixture(token, mapId, characterId, placementA, placementB);
    }

    // ---------- 发请求 ----------

    private ResponseEntity<Map> move(String token, String characterId, String mapId, int rowNo, int colNo) {
        return put("/api/characters/" + characterId + "/position",
                Map.of("mapId", mapId, "rowNo", rowNo, "colNo", colNo), token);
    }

    private Map<String, Object> moveOk(String token, String characterId, String mapId, int rowNo, int colNo) {
        ResponseEntity<Map> resp = move(token, characterId, mapId, rowNo, colNo);
        assertThat(resp.getStatusCode()).as("移动应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> readPosition(String token, String characterId, String mapId) {
        return get("/api/characters/" + characterId + "/position?mapId=" + mapId, token);
    }

    private void destroyPlacement(String token, String mapId, String placementId) {
        ResponseEntity<Map> resp = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/destroy", null, token);
        assertThat(resp.getStatusCode()).as("摧毁应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private void removePlacement(String token, String mapId, String placementId) {
        ResponseEntity<Map> resp = post(
                "/api/maps/" + mapId + "/buildings/" + placementId + "/remove", null, token);
        assertThat(resp.getStatusCode()).as("撤下应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    // ---------- 造数据 ----------

    private String login(String label) {
        return "it_pos_" + label + "_" + suffix;
    }

    private Map<String, Object> shapeCell(int rowNo, int colNo, int isEntrance) {
        return Map.of("rowNo", rowNo, "colNo", colNo, "cellType", MapCellTypes.FLOOR,
                "passable", 1, "moveCost", 1, "isEntrance", isEntrance);
    }

    /** 建一张图：**独立章节 + 地图**（章节名不需要唯一，只有剧本内序号才需要）。 */
    private String newMap(String token, String label, int rowCount, int colCount) {
        ResponseEntity<Map> chapter = post("/api/chapters",
                Map.of("chapterName", "位置测试_" + label + "_" + suffix, "chapterContent", "正文"), token);
        assertThat(chapter.getStatusCode()).as("建章节应当成功").isEqualTo(HttpStatus.OK);
        String chapterId = data(chapter).get("chapterId").toString();

        ResponseEntity<Map> resp = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", "位置测试图_" + label + "_" + suffix,
                "rowCount", rowCount, "colCount", colCount, "mapType", "INDOOR"), token);
        assertThat(resp.getStatusCode()).as("建图应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapId").toString();
    }

    private String newBuilding(String token, String label, List<Map<String, Object>> cells) {
        ResponseEntity<Map> resp = post("/api/buildings", Map.of(
                "buildingName", label + "_" + suffix,
                "buildingDesc", "位置规则用例",
                "destructible", 1,
                "cells", cells), token);
        assertThat(resp.getStatusCode()).as("建建筑应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buildingId").toString();
    }

    private String placeBuilding(String token, String mapId, String buildingId, int originRow, int originCol) {
        ResponseEntity<Map> resp = post("/api/maps/" + mapId + "/buildings",
                Map.of("buildingId", buildingId, "originRow", originRow, "originCol", originCol), token);
        assertThat(resp.getStatusCode()).as("落位应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapBuildingId").toString();
    }

    private String newNpc(String token, String name) {
        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", name + "_" + suffix), token);
        assertThat(resp.getStatusCode()).as("建 NPC 应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    /**
     * 把**单独一格**物化格改成废墟。
     *
     * 为什么用 jdbc 而不是接口：§12.3 的逐格 `ruin` 端点属同批另一块工作，
     * 本测试**不依赖同批未完成的东西**，所以这里直接改库造出"一格废墟"这个状态。
     */
    private void ruinOneCell(String mapBuildingId, int rowNo, int colNo) {
        int updated = jdbc.update("update public.t_map_building_cell set cell_type = ? "
                        + "where map_building_id = ? and row_no = ? and col_no = ?",
                MapCellTypes.RUINS, mapBuildingId, rowNo, colNo);
        assertThat(updated).as("应当恰好改到一格物化格").isEqualTo(1);
    }

    /** 直接读库里那一行的 `entered_at`（用字符串读，避开 Timestamp → 纳秒/微秒的转换噪音）。 */
    private String enteredAtInDb(String characterId, String mapId) {
        return jdbc.queryForObject(
                "select entered_at from public.t_character_position where character_id = ? and map_id = ?",
                String.class, characterId, mapId);
    }

    /** 把 API 出的 ISO 时间戳截到**毫秒**——两侧必须同源同精度再比，理由见规则 2 用例的注释。 */
    private String toMillis(Object isoLocalDateTime) {
        return LocalDateTime.parse(isoLocalDateTime.toString())
                .truncatedTo(ChronoUnit.MILLIS)
                .toString();
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    /** 建玩家卡（§14.2）：店家与玩家都能建，卡主就是调用者。 */
    private String newPlayerCard(String token, String name) {
        ResponseEntity<Map> resp = post("/api/characters",
                Map.of("characterName", name + "_" + suffix), token);
        assertThat(resp.getStatusCode()).as("建玩家卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    private String newScenario(String token, String label) {
        ResponseEntity<Map> resp = post("/api/scenarios",
                Map.of("scenarioName", "位置测试剧本_" + label + "_" + suffix), token);
        assertThat(resp.getStatusCode()).as("建剧本应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("scenarioId").toString();
    }

    /** 建**剧本下的**章节（与 {@link #newMap} 的独立章节不同——§15.2 的链路需要它挂在剧本上）。 */
    private String newChapter(String token, String scenarioId, int chapterNo, String label) {
        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", chapterNo, "chapterName", "位置测试章节_" + label + "_" + suffix,
                        "chapterContent", "正文"), token);
        assertThat(resp.getStatusCode()).as("建章节应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("chapterId").toString();
    }

    private String newMapForChapter(String token, String chapterId, String label, int rowCount, int colCount) {
        ResponseEntity<Map> resp = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", "位置测试图_" + label + "_" + suffix,
                "rowCount", rowCount, "colCount", colCount, "mapType", "INDOOR"), token);
        assertThat(resp.getStatusCode()).as("建图应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapId").toString();
    }

    /** 把剧本挂上自己的书架——建战役的前置（§14.3 校验 2）。 */
    private void shelveScenario(String token, String scenarioId, String label) {
        ResponseEntity<Map> shelf = post("/api/bookshelves",
                Map.of("bookshelfName", "位置测试书架_" + label + "_" + suffix), token);
        assertThat(shelf.getStatusCode()).as("建书架应当成功：%s", shelf.getBody()).isEqualTo(HttpStatus.OK);
        String bookshelfId = data(shelf).get("bookshelfId").toString();

        ResponseEntity<Map> shelve = post("/api/bookshelves/" + bookshelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), token);
        assertThat(shelve.getStatusCode()).as("上架应当成功：%s", shelve.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String newCampaign(String token, String scenarioId, String label) {
        ResponseEntity<Map> resp = post("/api/campaigns", Map.of(
                "campaignName", "位置测试战役_" + label + "_" + suffix, "scenarioId", scenarioId), token);
        assertThat(resp.getStatusCode()).as("建战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignId").toString();
    }

    /** 店家拉人进战役（玩家自己报名不做）——返回 memberId，退团用例要用。 */
    private String addMember(String shopToken, String campaignId, String userId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", userId), shopToken);
        assertThat(resp.getStatusCode()).as("拉人应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("memberId").toString();
    }
}

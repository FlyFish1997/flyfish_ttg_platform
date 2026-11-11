package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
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

    /**
     * 位置出参的完整字段集——多一个少一个都要被这条哨兵看见。
     *
     * 追加 `staminaPoint` / `maxStaminaPoint` 两列（§16.4：移动会扣体力，
     * 扣了就得让调用方看得见）。这两列取自 `T_CHARACTER`，是**派生值**。
     */
    private static final Set<String> POSITION_FIELDS = Set.of(
            "positionId", "characterId", "mapId", "rowNo", "colNo", "mapBuildingId",
            "insideBuilding", "status", "enteredAt", "createdAt", "updatedAt",
            "staminaPoint", "maxStaminaPoint");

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

    /**
     * 唯一约束 `(character_id, map_id)`：一张图一行，再走一步是**改**不是**插**。
     *
     * ⚠️ **（契约 §64.3 / ③.1）改写了这条的跨图那一半**：一个角色在任一时刻只有一行生效落位，
     * 目标图与当前所在图不同时旧端点直接 `40953`（跨章换位只能走主持人的「换章」操作）。
     * 所以这里只验「同图复用同一行」，跨图那半见下一条用例。
     */
    @Test
    void positionIsOneRowPerCharacterAndMap() {
        String token = createShopAndLogin(login("onerow"));
        String map1 = newMap(token, "图一", 3, 3);
        String map2 = newMap(token, "图二", 3, 3);
        String npc = newNpc(token, "跨图NPC");

        String firstId = moveOk(token, npc, map1, 0, 0).get("positionId").toString();
        String againId = moveOk(token, npc, map1, 2, 2).get("positionId").toString();

        assertThat(againId).as("同一张图再走一步必须复用同一行").isEqualTo(firstId);
        assertThat(data(readPosition(token, npc, map1)).get("rowNo")).isEqualTo(2);

        // ：跨图放置被拒，且**一行都不写**（旧图那一行原样保留）
        assertThat(move(token, npc, map2, 1, 1).getStatusCode())
                .as("跨章节换位不能走旧端点").isEqualTo(HttpStatus.CONFLICT);
        assertThat(move(token, npc, map2, 1, 1).getBody().get("code"))
                .isEqualTo(ErrorCode.CROSS_CHAPTER_PLACE_FORBIDDEN.code());
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position where character_id = ?",
                Integer.class, npc)).as("拒绝后仍然只有一行").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select map_id from public.t_character_position where character_id = ?",
                String.class, npc)).as("旧行仍在图一").isEqualTo(map1);
    }

    /**
     * （契约 §64.2 / ③.1）：**全局站位唯一**——写新行后删掉该角色在其它地图上的 `ON_MAP` 行。
     *
     * 正常 `place` 路径已经产生不了多行（跨图直接 `40953`），所以这里用**直接落库**复现
     * 「历史库里本来就有两张图的行」这个状态：老版本允许同一张卡在多张图上各留一行。
     * 这类数据必须在服务层被收敛成一行，否则桌面上会把一个角色同时画在两张图上。
     *
     * 判据：在同图（B）上再放一次 → 成功，且 A 图那行**被删掉**（不是置 `OFF_MAP`），
     * 该角色只剩一行、`map_id = B`。
     */
    @Test
    void placingRemovesOnMapRowsOnOtherMaps() {
        String token = createShopAndLogin(login("globaluniq"));
        String map1 = newMap(token, "历史图一", 3, 3);
        String map2 = newMap(token, "历史图二", 3, 3);
        String npc = newNpc(token, "历史多行NPC");
        insertOnMapRow(npc, map1, 0, 0);
        insertOnMapRow(npc, map2, 2, 1);

        moveOk(token, npc, map2, 0, 1);

        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position where character_id = ? and status = 'ON_MAP'",
                Integer.class, npc)).as("全局只能剩一行 ON_MAP").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select map_id from public.t_character_position where character_id = ?",
                String.class, npc)).as("剩的是目标图那一行").isEqualTo(map2);
        // 旧图那一行是**删除**（用户选①：不写 LEFT、不保留历史），不是置成 OFF_MAP
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_position where character_id = ? and map_id = ?",
                Integer.class, npc, map1)).as("旧图那一行被删掉").isZero();
    }

    /** 首次落位不受约束（契约 §64.3 / ③.3 第 1 条）：本来就没有 `ON_MAP` 行时，随便放哪张图都行。 */
    @Test
    void firstPlacementOnAnyMapIsAllowed() {
        String token = createShopAndLogin(login("firstplace"));
        String map1 = newMap(token, "首落图一", 3, 3);
        String map2 = newMap(token, "首落图二", 3, 3);
        String npc = newNpc(token, "首落NPC");

        // 一个角色只有一次"首次落位"：放到图一之后，图二就是跨图了。
        // 所以用两张卡分别证明"没有任何 ON_MAP 行时放任意图都行"，而不是让同一张卡放两次。
        moveOk(token, npc, map1, 0, 0);
        String otherNpc = newNpc(token, "首落NPC2");
        moveOk(token, otherNpc, map2, 0, 0);

        assertThat(data(readPosition(token, npc, map1)).get("status")).isEqualTo("ON_MAP");
        assertThat(data(readPosition(token, otherNpc, map2)).get("status")).isEqualTo("ON_MAP");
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

    /**
     * 传了 `mapId` 就只离那一张图（可选参数，见 Controller 注释与汇报里的存疑点）。
     *
     * ⚠️ 此前「同一张卡在两图上各有 `ON_MAP` 行」**正常路径已经造不出来**（`place` 跨图 → `40953`），
     * 这两条 leave 用例改为**直接落库**复现历史数据——`leave` 的多图分支就是为老库保留的兼容分支
     * （不清理会让一个已离场的人继续画在图上，见 `PositionService#leave` 的注释）。
     */
    @Test
    void leaveWithMapIdNarrowsToThatMap() {
        String token = createShopAndLogin(login("leave1"));
        String map1 = newMap(token, "图一", 3, 3);
        String map2 = newMap(token, "图二", 3, 3);
        String npc = newNpc(token, "两图NPC");
        insertOnMapRow(npc, map1, 0, 0);
        insertOnMapRow(npc, map2, 1, 1);

        ResponseEntity<Map> leave = post(
                "/api/characters/" + npc + "/position/leave?mapId=" + map1, null, token);

        assertThat(leave.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dataList(leave)).hasSize(1);
        assertThat(data(readPosition(token, npc, map1)).get("status")).isEqualTo("OFF_MAP");
        assertThat(data(readPosition(token, npc, map2)).get("status")).as("另一张图不受影响")
                .isEqualTo("ON_MAP");
    }

    /** 不带 `mapId` 时，该角色在所有图上的行都离场（同上：多图状态由历史数据夹具提供）。 */
    @Test
    void leaveWithoutMapIdLeavesEveryMap() {
        String token = createShopAndLogin(login("leave2"));
        String map1 = newMap(token, "图一", 3, 3);
        String map2 = newMap(token, "图二", 3, 3);
        String npc = newNpc(token, "两图NPC");
        insertOnMapRow(npc, map1, 0, 0);
        insertOnMapRow(npc, map2, 1, 1);

        ResponseEntity<Map> leave = post("/api/characters/" + npc + "/position/leave", null, token);

        assertThat(leave.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dataList(leave)).hasSize(2);
        assertThat(data(readPosition(token, npc, map1)).get("status")).isEqualTo("OFF_MAP");
        assertThat(data(readPosition(token, npc, map2)).get("status")).isEqualTo("OFF_MAP");
    }

    // ---------- 规则 8：移动写哪些数值列（改写）----------

    /**
     * ⚠️ **本用例是`movingDoesNotDeductStamina` 的改写版**：那条口径（"本批不扣体力"）
     * 已被 §16.4 明文推翻——此前**探索移动按格扣体力**。这里保留它**仍然成立的那一半**：
     * 移动**只**动体力那两列（`stamina_point` / `max_stamina_point`），角色卡上别的数值列一行都不碰
     * （"移动顺手把角色卡改了"仍然是要防的越界）。
     *
     * 夹具（{@link #newNpc}）给角色写上 `level=10 / agility=0 / 体力 20/20` → 上限 20。
     * 三条断言各有分工：
     * 1. 出参字段集固定（哨兵：多一个少一个都要被看见）；
     * 2. `stamina_point` 真的被扣了（不是"响应里算了个数、库里没写"）；
     * 3. `exp / health_point / spirit_point / strength / constitution / spirit / charm` **一个都没写**，
     *    `level` / `agility` / `max_stamina_point` 保持夹具给的值。
     */
    @Test
    void movingTouchesOnlyStaminaAmongNumericColumns() {
        Fixture f = newFixture();

        moveOk(f.token, f.characterId, f.mapId, 0, 0);

        assertThat(data(readPosition(f.token, f.characterId, f.mapId)).keySet())
                .containsExactlyInAnyOrderElementsOf(POSITION_FIELDS);
        assertThat(staminaInDb(f.characterId)).as("走一步扣该格的 move_cost（默认 1）").isEqualTo(19);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character where character_id = ? and ("
                        + " exp is not null or health_point is not null or spirit_point is not null"
                        + " or strength is not null or constitution is not null"
                        + " or spirit is not null or charm is not null)",
                Integer.class, f.characterId)).as("移动只该动体力那两列").isZero();
        assertThat(maxStaminaInDb(f.characterId)).as("上限不该被移动改掉").isEqualTo(20);
    }

    /**
     * **批次 95 / 契约 §88.2 新口径**：体力 `stamina_point` 为 NULL 时按 **0** 读
     * （原「未初始化 = 满值」口径已废止，本批不再区分「未初始化」与「显式 0」）。
     *
     * 一条用例钉三件事：① 出厂状态（数值列全 NULL）的角色**走不动**（`40915`），且**一列都不写**；
     * ② 显式给 2 点体力后，扣减时**当前值与上限两列一起落库**（上限 = 等级 × 2 + 敏捷 = 1×2+0 = 2）；
     * ③ 扣到 0 之后再走一步才 `40915`，且**不会被扣成负数**。
     */
    @Test
    void uninitializedStaminaReadsAsZeroAndBothColumnsAreWritten() {
        Fixture f = newFixture();
        clearStamina(f.characterId);   // 数值列全清空 = 出厂状态

        ResponseEntity<Map> rejected = move(f.token, f.characterId, f.mapId, 0, 0);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(rejected.getBody().get("code")).isEqualTo(ErrorCode.STAMINA_NOT_ENOUGH.code());
        assertThat(staminaInDb(f.characterId)).as("空值按 0 → 走不动，且一行不写").isNull();
        assertThat(maxStaminaInDb(f.characterId)).isNull();
        assertThat(countPositions(f.characterId, f.mapId)).as("拒绝不留痕").isZero();

        seedStamina(f.characterId, 2, 1, 0);   // 当前 2、等级 1、敏捷 0 → 上限 = 2
        Map<String, Object> first = moveOk(f.token, f.characterId, f.mapId, 0, 0);

        assertThat(first.get("staminaPoint")).as("2 − 1 = 1").isEqualTo(1);
        assertThat(first.get("maxStaminaPoint")).as("上限也在这一次扣减里落库了").isEqualTo(2);
        assertThat(staminaInDb(f.characterId)).isEqualTo(1);
        assertThat(maxStaminaInDb(f.characterId)).as("两列一起写").isEqualTo(2);

        Map<String, Object> second = moveOk(f.token, f.characterId, f.mapId, 0, 1);
        assertThat(second.get("staminaPoint")).isEqualTo(0);

        ResponseEntity<Map> third = move(f.token, f.characterId, f.mapId, 0, 2);
        assertThat(third.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(third.getBody().get("code")).isEqualTo(ErrorCode.STAMINA_NOT_ENOUGH.code());
        assertThat(staminaInDb(f.characterId)).as("拒绝时一行不写，更不可能是负数").isEqualTo(0);
    }

    // ---------- ：按格扣体力（§16.4 / 应用层校验第 27 条）----------

    /**
     * 进入目标格扣**该格** `move_cost`，且**不回满**（探索与战斗的区别，kickoff §3.4）。
     *
     * "不回满"是用**连续两步的读数**证明的：走完第一步是 8，第二步扣 1 之后必须是 7——
     * 只要服务端在每次移动后回满，读数就会是 10。
     */
    @Test
    void enterCellDeductsItsMoveCostAndExplorationDoesNotRefill() {
        Fixture f = newFixture();
        seedStamina(f.characterId, 10, 5, 0);   // 上限 = 5×2+0 = 10
        setCellTraits(f.token, f.mapId, 0, 0, null, 2);

        Map<String, Object> first = moveOk(f.token, f.characterId, f.mapId, 0, 0);

        assertThat(first.get("staminaPoint")).as("出参看得见扣完的体力").isEqualTo(8);
        assertThat(first.get("maxStaminaPoint")).isEqualTo(10);
        assertThat(staminaInDb(f.characterId)).as("落库也要是 8").isEqualTo(8);
        assertThat(maxStaminaInDb(f.characterId)).as("上限同一次落库").isEqualTo(10);

        Map<String, Object> second = moveOk(f.token, f.characterId, f.mapId, 0, 1);   // 默认格 cost=1

        assertThat(second.get("staminaPoint")).as("探索移动不回满：8-1=7，而不是 10").isEqualTo(7);
        assertThat(staminaInDb(f.characterId)).isEqualTo(7);
    }

    /** 边界：体力**恰好等于**消耗 → 允许，扣到 0（不是负数，也不是"差一点点就拒绝"）。 */
    @Test
    void staminaExactlyEqualToCostIsAcceptedAndLandsOnZero() {
        Fixture f = newFixture();
        seedStamina(f.characterId, 2, 1, 0);   // 上限 = 1×2+0 = 2
        setCellTraits(f.token, f.mapId, 0, 0, null, 2);

        Map<String, Object> view = moveOk(f.token, f.characterId, f.mapId, 0, 0);

        assertThat(view.get("staminaPoint")).isEqualTo(0);
        assertThat(staminaInDb(f.characterId)).as("恰好够就是 0，不是负数").isEqualTo(0);
        assertThat(maxStaminaInDb(f.characterId)).isEqualTo(2);
        assertThat(view.get("rowNo")).isEqualTo(0);
    }

    /**
     * 边界：体力**差 1** → `40915`，且**拒绝不留痕**（体力原样、上限仍是未写、没有位置行）。
     * 这条同时钉住"不得扣成负数"：真扣了的话库里会看到 -1。
     */
    @Test
    void staminaOneShortIs40915AndNothingIsWritten() {
        Fixture f = newFixture();
        seedStamina(f.characterId, 1, 1, 0);   // 上限 2、当前 1；目标格要 2
        setCellTraits(f.token, f.mapId, 0, 0, null, 2);

        ResponseEntity<Map> resp = move(f.token, f.characterId, f.mapId, 0, 0);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.STAMINA_NOT_ENOUGH.code());
        assertThat(staminaInDb(f.characterId)).as("拒绝时体力不该被扣成负数").isEqualTo(1);
        assertThat(maxStaminaInDb(f.characterId)).as("拒绝时上限也不写（一行都不写）").isNull();
        assertThat(countPositions(f.characterId, f.mapId)).as("拒绝不留痕").isZero();
    }

    /** 目标格 `passable = 0` → **40009**（校验第 27 条的前半句）。 */
    @Test
    void impassableTargetCellIs40009() {
        Fixture f = newFixture();
        setCellTraits(f.token, f.mapId, 0, 0, 0, null);

        ResponseEntity<Map> resp = move(f.token, f.characterId, f.mapId, 0, 0);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.TARGET_CELL_NOT_PASSABLE.code());
        assertThat(countPositions(f.characterId, f.mapId)).isZero();
    }

    /** `passable = 0` 在**建筑格**上同样先报 `40009`：地形先于建筑内外规则（§16.2 的字段顺序）。 */
    @Test
    void impassableBuildingCellIs40009BeforeBuildingRules() {
        Fixture f = newFixture();
        // 楼 A 的 (1,1) 是一格墙：把它的物化格改成不可通行（这是逐格废墟端点之外的注入，
        // 只为把"两个判定谁先谁后"逼出来）
        jdbc.update("update public.t_map_building_cell set passable = 0 "
                + "where map_building_id = ? and row_no = ? and col_no = ?", f.placementA, 1, 1);

        ResponseEntity<Map> resp = move(f.token, f.characterId, f.mapId, 1, 1);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).as("先判能不能走，再判建筑内外").isEqualTo(40009);
    }

    // ---------- ：同格占位唯一（§16.4 / 应用层校验第 35 条）----------

    /** 一格只能站一个角色：第二个人被 `40913` 拒绝，**且不留痕、不静默丢人**。 */
    @Test
    void secondCharacterOnTheSameCellIs40913() {
        Fixture f = newFixture();
        String second = newNpc(f.token, "第二个人");
        moveOk(f.token, f.characterId, f.mapId, 0, 0);

        ResponseEntity<Map> resp = move(f.token, second, f.mapId, 0, 0);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.CELL_OCCUPIED_BY_CHARACTER.code());
        assertThat(countPositions(second, f.mapId)).as("被拒的人不该有位置行（不得静默丢人）").isZero();
        assertThat(data(readPosition(f.token, f.characterId, f.mapId)).get("rowNo")).as("先到的人不动")
                .isEqualTo(0);
    }

    /** 占位判定要**排除自己**：原地重放一次 PUT 不该把自己判成"这一格已经有角色了"。 */
    @Test
    void reenteringMyOwnCellIsNotASelfConflict() {
        Fixture f = newFixture();
        moveOk(f.token, f.characterId, f.mapId, 0, 0);

        Map<String, Object> again = moveOk(f.token, f.characterId, f.mapId, 0, 0);

        assertThat(again.get("rowNo")).isEqualTo(0);
        assertThat(countPositions(f.characterId, f.mapId)).as("还是一行").isEqualTo(1);
    }

    /** 占位只数**在图上**（`ON_MAP`）的行：离场的人不占格。 */
    @Test
    void offMapCharacterDoesNotOccupyTheCell() {
        Fixture f = newFixture();
        String second = newNpc(f.token, "第二个人");
        moveOk(f.token, f.characterId, f.mapId, 0, 0);
        post("/api/characters/" + f.characterId + "/position/leave?mapId=" + f.mapId, null, f.token);

        Map<String, Object> view = moveOk(f.token, second, f.mapId, 0, 0);

        assertThat(view.get("rowNo")).isEqualTo(0);
        assertThat(data(readPosition(f.token, f.characterId, f.mapId)).get("status"))
                .as("先到的人仍是离场").isEqualTo("OFF_MAP");
    }

    // ---------- ：废墟格的通行性（F1 / 应用层校验第 37 条）----------
    //
    // 这里**不**再自造废墟格："逐格 ruin（缺省 0 / 显式 1）→ 移动读不读它"这条端到端契约
    // 由 MapFlowTest 的两个用例 own（`ruinedCellDefaultsToImpassableAndCannotBeEntered` /
    // `ruinedCellWithPassableOneCanBeWalkedInto`）。同一契约不留两个 owner。
    //
    // 本类只留既有的 `rule4_*`：它们盯的是**位置规则**怎么读废墟格（`cellType = RUINS` 不算建筑格），
    // 用 jdbc 造状态正是为了不把两件事耦在一起。

    // ---------- ：探索移动不是战斗行动 ----------

    /** §16.4：探索移动**不写** `T_CAMPAIGN_ACTION`（那是战斗中 `MOVE` 的事）。 */
    @Test
    void explorationMoveWritesNoBattleAction() {
        Fixture f = newFixture();
        long before = countBattleActions();

        moveOk(f.token, f.characterId, f.mapId, 0, 0);
        moveOk(f.token, f.characterId, f.mapId, 0, 1);

        assertThat(countBattleActions()).as("探索移动不该写战斗行动记录").isEqualTo(before);
    }

    // ---------- ：玩家角色的位置可用性（契约 §15.1 / §15.2）----------
    //
    // 这一节只盯"**谁能调**、**能在哪张图上调**"。玩法判定不在这里重验（它在上面那批规则用例里），
    // 唯一例外是最后一条 ⑨：§15.3 要求玩家与 NPC **同规则**，所以用玩家卡再验一次"未进门踩建筑格"，
    // 防止"开放入口时把玩法判定一起放过了"。

    /** §15.1：**玩家卡（kind=PLAYER）也能用位置**——时这里会因为"卡不是 NPC"而 40406。 */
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

    /** **已退团**（`LEFT`）不再授予图上权限（与的 D5b 同口径）。 */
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

        // 剧本 → 章节 → 发布章节 → 发布剧本 → 挂上自己的书架
        // （建战役的前置是校验 2「剧本必须在本店家书架上」；此前发布剧本还要求章节全部已发布）
        String scenarioId = newScenario(shop, "参战剧本");

        // 章节 + 图：图挂在**该剧本下的章节**上，§15.2 的链路才成立
        String chapterId = newChapter(shop, scenarioId, 1, "参战章节");
        // （契约 §34.2 第 1 行）：先发布章节，再发布剧本（否则 40930）
        post("/api/chapters/" + chapterId + "/publish", null, shop);
        post("/api/scenarios/" + scenarioId + "/publish", null, shop);
        shelveScenario(shop, scenarioId, "参战书架");
        String mapId = newMapForChapter(shop, chapterId, "参战图", 5, 5);

        // 战役 + 拉人（在团 = ACTIVE），玩家自己的卡
        String campaignId = newCampaign(shop, scenarioId, "参战战役");
        String memberId = addMember(shop, campaignId, playerId);
        String playerCard = newPlayerCard(player, "玩家的卡");

        return new CampaignAccess(shop, player, playerId, campaignId, memberId, scenarioId, mapId, playerCard);
    }

    // ==================== （D16）：只读的「站位界面」数据 ====================

    /**
     * 店家视角的可选地图列表（§33.2 第一行）：**自己名下的图**，按 `createdAt` 升序。
     *
     * 独立章节的图没有剧本名、店家的图没有战役上下文 → 两个 `null` 字段各验一次；
     * 字段集合逐字钉住（前端下拉按这 9 个字段取值）。
     */
    @Test
    void availableMapsForShopListsOwnMapsInCreatedOrder() {
        String token = createShopAndLogin(login("amshop"));
        String map1 = newMap(token, "可选图一", 3, 3);
        String map2 = newMap(token, "可选图二", 4, 2);
        String npc = newNpc(token, "可选地图NPC");

        List<Map<String, Object>> rows = availableMapsOf(token, npc);
        assertThat(rows).hasSize(2);
        assertThat(mapIdsOf(rows)).as("按 createdAt 升序 = 创建顺序").containsExactly(map1, map2);

        Map<String, Object> first = rows.get(0);
        assertThat(first.keySet()).as("字段与 §33.2 冻结形状一致")
                .containsExactlyInAnyOrder("mapId", "mapName", "rowCount", "colCount",
                        "chapterId", "chapterName", "scenarioName", "campaignId", "campaignName");
        assertThat(first.get("mapName")).isEqualTo("位置测试图_可选图一_" + suffix);
        assertThat(first.get("rowCount")).isEqualTo(3);
        assertThat(first.get("colCount")).isEqualTo(3);
        assertThat(first.get("chapterId")).isNotNull();
        assertThat(first.get("chapterName")).isEqualTo("位置测试_可选图一_" + suffix);
        assertThat(first.get("scenarioName")).as("独立章节的图没有剧本名").isNull();
        assertThat(first.get("campaignId")).as("店家的图没有战役上下文").isNull();
        assertThat(first.get("campaignName")).isNull();
    }

    /**
     * 玩家视角的可选地图列表：只出**在团（ACTIVE）且战役未结束（OPEN）**的战役所挂剧本的章节下的图。
     *
     * 两类"不该出现"都构造出来：同一店家但不在玩家战役下的图、**已结束战役**的图；
     * 命中的那条要带 `campaignId` / `campaignName` / `scenarioName`。
     */
    @Test
    void availableMapsForPlayerShowsOnlyOpenCampaignScenarioMaps() {
        String shop = createShopAndLogin(login("amshop2"));
        String player = createUserAndLogin("it_pos_amp_" + suffix, Roles.PLAYER);
        String playerId = userIdOf(player);

        // 在团 + 未结束：剧本 → 章节 → 发布章节 → 发布剧本 → 图 → 战役 → 拉人
        // （此前「发布剧本」要求章节全部已发布，所以章节要先建、先发布）
        String scenario = newScenario(shop, "可选剧本A");
        String chapter = newChapter(shop, scenario, 1, "可选章节A");
        post("/api/chapters/" + chapter + "/publish", null, shop);
        post("/api/scenarios/" + scenario + "/publish", null, shop);
        shelveScenario(shop, scenario, "可选书架A");
        String campaignMap = newMapForChapter(shop, chapter, "可选图A", 4, 4);
        String campaign = newCampaign(shop, scenario, "可选战役");
        addMember(shop, campaign, playerId);
        String playerCard = newPlayerCard(player, "可选地图玩家卡");

        // 不出现的两类：不在玩家战役下的图；已结束战役的图
        String outsideMap = newMap(shop, "非参战图", 3, 3);
        String scenario2 = newScenario(shop, "可选剧本B");
        String chapter2 = newChapter(shop, scenario2, 1, "可选章节B");
        post("/api/chapters/" + chapter2 + "/publish", null, shop);
        post("/api/scenarios/" + scenario2 + "/publish", null, shop);
        shelveScenario(shop, scenario2, "可选书架B");
        String finishedMap = newMapForChapter(shop, chapter2, "已结束战役图", 2, 2);
        String finishedCampaign = newCampaign(shop, scenario2, "已结束战役");
        addMember(shop, finishedCampaign, playerId);
        post("/api/campaigns/" + finishedCampaign + "/finish", null, shop);

        List<Map<String, Object>> rows = availableMapsOf(player, playerCard);
        assertThat(mapIdsOf(rows)).containsExactly(campaignMap);
        Map<String, Object> row = rows.get(0);
        assertThat(row.get("campaignId")).isEqualTo(campaign);
        assertThat(row.get("campaignName")).isEqualTo("位置测试战役_可选战役_" + suffix);
        assertThat(row.get("scenarioName")).isEqualTo("位置测试剧本_可选剧本A_" + suffix);
        assertThat(row.get("chapterName")).isEqualTo("位置测试章节_可选章节A_" + suffix);
        assertThat(mapIdsOf(rows)).doesNotContain(outsideMap, finishedMap);
    }

    /** 两个新端点都是**卡主可见**才算数：别人的卡 / 不存在的卡 → `40406`。 */
    @Test
    void availableMapsRequiresCardVisible() {
        String owner = createShopAndLogin(login("amown"));
        String other = createShopAndLogin(login("amoth"));
        String npc = newNpc(owner, "可选地图归属NPC");

        assertError(readAvailableMaps(other, npc),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND.code());
        assertError(readAvailableMaps(owner, "it_missing_" + suffix),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND.code());
    }

    /**
     * 定位面板：地图元信息 + **5×5 地形格**（行列升序）+ 两栋生效落位（含建筑名与出入口标记）。
     *
     * 数据是**两份并列**的（§33.3）：地形格原样、落位格原样，服务端不合并——所以这里分别断言。
     */
    @Test
    void positionPanelReturnsMapCellsAndEffectivePlacements() {
        Fixture f = newFixture();
        Map<String, Object> panel = panelOf(f.token, f.characterId, f.mapId);

        Map<String, Object> map = mapOf(panel);
        assertThat(map.keySet()).containsExactlyInAnyOrder(
                "mapId", "mapName", "rowCount", "colCount", "mapType");
        assertThat(map.get("mapId")).isEqualTo(f.mapId);
        assertThat(map.get("mapName")).isEqualTo("位置测试图_两栋楼_" + suffix);
        assertThat(map.get("rowCount")).isEqualTo(5);
        assertThat(map.get("colCount")).isEqualTo(5);
        assertThat(map.get("mapType")).isEqualTo("INDOOR");

        List<Map<String, Object>> cells = cellsOfPanel(panel);
        assertThat(cells).as("5×5 地形格全部返回").hasSize(25);
        assertThat(cells.get(0).keySet()).containsExactlyInAnyOrder(
                "rowNo", "colNo", "cellType", "passable", "moveCost", "effectDesc");
        assertThat(cells.get(0).get("rowNo")).isEqualTo(0);
        assertThat(cells.get(0).get("colNo")).isEqualTo(0);
        assertThat(cells.get(cells.size() - 1).get("rowNo")).isEqualTo(4);
        assertThat(cells.get(cells.size() - 1).get("colNo")).isEqualTo(4);
        for (int i = 1; i < cells.size(); i++) {
            int prevRow = (Integer) cells.get(i - 1).get("rowNo");
            int prevCol = (Integer) cells.get(i - 1).get("colNo");
            int row = (Integer) cells.get(i).get("rowNo");
            int col = (Integer) cells.get(i).get("colNo");
            assertThat(row > prevRow || (row == prevRow && col > prevCol))
                    .as("cells 必须按行列升序：(%s,%s) 之后是 (%s,%s)", prevRow, prevCol, row, col)
                    .isTrue();
        }
        assertThat(cells.get(0).get("cellType")).isEqualTo(MapCellTypes.FLOOR);
        assertThat(cells.get(0).get("passable")).isEqualTo(1);
        assertThat(cells.get(0).get("moveCost")).isEqualTo(1);

        List<Map<String, Object>> placements = placementsOfPanel(panel);
        assertThat(placements).as("两栋生效落位都在").hasSize(2);
        Map<String, Object> placementA = placementByMapBuildingId(panel, f.placementA);
        assertThat(placementA.keySet()).containsExactlyInAnyOrder(
                "mapBuildingId", "buildingName", "status", "cells");
        assertThat(placementA.get("buildingName")).isEqualTo("楼A_" + suffix);
        assertThat(placementA.get("status")).isEqualTo("INTACT");
        List<Map<String, Object>> cellsA = placementCells(placementA);
        assertThat(cellsA).hasSize(2);
        assertThat(cellsA.get(0).keySet()).containsExactlyInAnyOrder(
                "rowNo", "colNo", "cellType", "isEntrance", "passable");
        // 楼 A 形状 2×1 摆在 (1,1)：(1,1) 普通格、(1,2) 出入口
        assertThat(cellsA.get(0).get("rowNo")).isEqualTo(1);
        assertThat(cellsA.get(0).get("colNo")).isEqualTo(1);
        assertThat(cellsA.get(0).get("isEntrance")).isEqualTo(0);
        assertThat(cellsA.get(1).get("rowNo")).isEqualTo(1);
        assertThat(cellsA.get(1).get("colNo")).isEqualTo(2);
        assertThat(cellsA.get(1).get("isEntrance")).isEqualTo(1);

        assertThat(positionOfPanel(panel)).as("还没放位 → position 为 null").isNull();
    }

    /** 生效落位 = `INTACT` ∪ `DESTROYED`；**`REMOVED` 不画**（撤下就是让位，§33.3）。 */
    @Test
    void positionPanelHidesRemovedPlacementsButKeepsDestroyed() {
        Fixture f = newFixture();
        destroyPlacement(f.token, f.mapId, f.placementA);
        removePlacement(f.token, f.mapId, f.placementB);

        List<Map<String, Object>> placements = placementsOfPanel(
                panelOf(f.token, f.characterId, f.mapId));
        assertThat(placements).hasSize(1);
        assertThat(placements.get(0).get("mapBuildingId")).isEqualTo(f.placementA);
        assertThat(placements.get(0).get("status")).isEqualTo("DESTROYED");
        assertThat(placements.get(0).get("buildingName")).isEqualTo("楼A_" + suffix);
        assertThat(placementCells(placements.get(0))).hasSize(2);
    }

    /**
     * 定位面板里的 `position`：没放位是 `null`，放位后与 `GET position` **同形同口径**
     * （`insideBuilding` 复用同一个派生帮手）；并且两个只读端点**不改任何数据**。
     */
    @Test
    void positionPanelShowsCurrentPositionAndIsReadOnly() {
        Fixture f = newFixture();
        assertThat(positionOfPanel(panelOf(f.token, f.characterId, f.mapId))).isNull();

        moveOk(f.token, f.characterId, f.mapId, 0, 0);
        Map<String, Object> ground = positionOfPanel(panelOf(f.token, f.characterId, f.mapId));
        assertThat(ground.keySet()).as("与 GET position 同形").containsExactlyInAnyOrderElementsOf(POSITION_FIELDS);
        assertThat(ground.get("status")).isEqualTo("ON_MAP");
        assertThat(ground.get("rowNo")).isEqualTo(0);
        assertThat(ground.get("colNo")).isEqualTo(0);
        assertThat(ground.get("insideBuilding")).isEqualTo(false);
        assertThat(ground.get("mapBuildingId")).isNull();

        moveOk(f.token, f.characterId, f.mapId, 1, 2);   // 从楼 A 的出入口进去
        Map<String, Object> inside = positionOfPanel(panelOf(f.token, f.characterId, f.mapId));
        assertThat(inside.get("rowNo")).isEqualTo(1);
        assertThat(inside.get("colNo")).isEqualTo(2);
        assertThat(inside.get("insideBuilding")).as("读出来与移动判定同一口径").isEqualTo(true);
        assertThat(inside.get("mapBuildingId")).isEqualTo(f.placementA);
        assertThat(inside.get("staminaPoint")).isNotNull();

        // 只读：两个端点跑完，位置行与四张地图相关表一个字节都没变
        String positionBefore = positionSignature(f.characterId, f.mapId);
        int mapCount = countRows("t_map");
        int cellCount = countRows("t_map_cell");
        int placementCount = countRows("t_map_building");
        int placementCellCount = countRows("t_map_building_cell");
        availableMapsOf(f.token, f.characterId);
        panelOf(f.token, f.characterId, f.mapId);
        assertThat(positionSignature(f.characterId, f.mapId))
                .as("位置行未被改动（status / 坐标 / 建筑 / updated_at）").isEqualTo(positionBefore);
        assertThat(countRows("t_map")).isEqualTo(mapCount);
        assertThat(countRows("t_map_cell")).isEqualTo(cellCount);
        assertThat(countRows("t_map_building")).isEqualTo(placementCount);
        assertThat(countRows("t_map_building_cell")).isEqualTo(placementCellCount);
    }

    /**
     * 定位面板的否定答案：卡不可见 `40406`（先卡后图）、地图不在允许范围 `40407`、
     * `mapId` 缺失 `40000`；玩家侧还要验「参战图可看、非参战图 `40407`」。
     */
    @Test
    void positionPanelChecksCardVisibilityMapScopeAndMissingMapId() {
        String owner = createShopAndLogin(login("pmown"));
        String other = createShopAndLogin(login("pmoth"));
        String ownerMap = newMap(owner, "权限图", 3, 3);
        String otherMap = newMap(other, "别人的图", 3, 3);
        String npc = newNpc(owner, "权限NPC");
        String otherNpc = newNpc(other, "别人的NPC");

        // 先卡后图：别人的卡 + 我的图 → 40406（不暴露图的信息）
        assertError(readPositionPanel(owner, otherNpc, ownerMap),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND.code());
        // 自己的卡 + 别人的图 / 不存在的图 → 40407
        assertError(readPositionPanel(owner, npc, otherMap),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND.code());
        assertError(readPositionPanel(owner, npc, "it_missing_map_" + suffix),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND.code());
        // mapId 缺失（`/maps/` 空末段）→ 40000
        assertError(get("/api/characters/" + npc + "/position/maps/", owner),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());

        // 玩家：参战图可看；同一店家但不在战役下的图 → 40407，且不在可选列表里
        CampaignAccess access = newCampaignAccess();
        String outsideMap = newMap(access.shopToken(), "玩家非参战图", 3, 3);
        assertThat(readPositionPanel(access.playerToken(), access.playerCard(), access.mapId())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertError(readPositionPanel(access.playerToken(), access.playerCard(), outsideMap),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND.code());
        assertThat(mapIdsOf(availableMapsOf(access.playerToken(), access.playerCard())))
                .doesNotContain(outsideMap);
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

    /**
     * 直接落一条 `ON_MAP` 位置行——**只为复现历史数据**（此前同一张卡可以在多张图上各留一行）。
     *
     * 正常路径不再用得到它：`place` 跨图会 `40953`，换章端点会删旧行。用它造出的多图状态
     * 是"老库里的样子"，用来验证 `leave` / `place` 的兼容分支能把它收敛掉。
     */
    private void insertOnMapRow(String characterId, String mapId, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                "it_pos_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 24),
                characterId, mapId, rowNo, colNo,
                java.time.LocalDateTime.now(), java.time.LocalDateTime.now());
    }

    private ResponseEntity<Map> readPosition(String token, String characterId, String mapId) {
        return get("/api/characters/" + characterId + "/position?mapId=" + mapId, token);
    }

    // ---------- （D16）：只读端点辅助 ----------

    private ResponseEntity<Map> readAvailableMaps(String token, String characterId) {
        return get("/api/characters/" + characterId + "/position/maps", token);
    }

    private List<Map<String, Object>> availableMapsOf(String token, String characterId) {
        ResponseEntity<Map> resp = readAvailableMaps(token, characterId);
        assertThat(resp.getStatusCode()).as("可选地图列表应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return dataList(resp);
    }

    private ResponseEntity<Map> readPositionPanel(String token, String characterId, String mapId) {
        return get("/api/characters/" + characterId + "/position/maps/" + mapId, token);
    }

    private Map<String, Object> panelOf(String token, String characterId, String mapId) {
        ResponseEntity<Map> resp = readPositionPanel(token, characterId, mapId);
        assertThat(resp.getStatusCode()).as("定位面板应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapOf(Map<String, Object> panel) {
        return (Map<String, Object>) panel.get("map");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> cellsOfPanel(Map<String, Object> panel) {
        return (List<Map<String, Object>>) panel.get("cells");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> placementsOfPanel(Map<String, Object> panel) {
        return (List<Map<String, Object>>) panel.get("placements");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> placementCells(Map<String, Object> placement) {
        return (List<Map<String, Object>>) placement.get("cells");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> positionOfPanel(Map<String, Object> panel) {
        return (Map<String, Object>) panel.get("position");
    }

    private Map<String, Object> placementByMapBuildingId(Map<String, Object> panel, String placementId) {
        return placementsOfPanel(panel).stream()
                .filter(row -> placementId.equals(row.get("mapBuildingId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("面板里没有落位 " + placementId));
    }

    private List<String> mapIdsOf(List<Map<String, Object>> rows) {
        return rows.stream().map(row -> row.get("mapId").toString()).toList();
    }

    /** 位置行的可比较签名（status / 坐标 / 建筑 / updated_at）——只读用例的前后对照。 */
    private String positionSignature(String characterId, String mapId) {
        return jdbc.queryForObject(
                "select status || '|' || row_no || '|' || col_no || '|' || coalesce(map_building_id, '-') "
                        + "|| '|' || cast(updated_at as varchar) from public.t_character_position "
                        + "where character_id = ? and map_id = ?",
                String.class, characterId, mapId);
    }

    private int countRows(String table) {
        return jdbc.queryForObject("select count(*) from public." + table, Integer.class);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, int code) {
        assertThat(resp.getStatusCode()).as("错误响应的 HTTP 状态").isEqualTo(status);
        assertThat(resp.getBody().get("code")).as("错误响应的业务码").isEqualTo(code);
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

    /**
     * 建 NPC 角色卡。**顺手给它写上数值列**（`level=10 / agility=0 / 体力 20/20` → 上限 20）。
     *
     * 为什么要给：此前"未初始化 = 满值"，而 `level`/`agility` 都为 NULL 时满值只有 **2**——
     * 位置规则用例（同格、进出建筑、废墟……）本来就不该被体力边界干扰。体力口径由专门的用例负责，
     * 需要"出厂状态"的那条自己 {@link #clearStamina}。
     */
    private String newNpc(String token, String name) {
        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("建 NPC 应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        String characterId = data(resp).get("characterId").toString();
        seedFullStamina(characterId);
        return characterId;
    }

    /**
     * 把**单独一格**物化格改成废墟。
     *
     * 为什么用 jdbc 而不是（已经做好的）`ruin` 端点：本类要验的是**位置规则怎么读**废墟格
     * （`cellType = RUINS` 不算建筑格），不是 `ruin` 端点本身——`ruin` 的契约由 MapFlowTest 的
     * 端到端用例与 BuildingFlowTest 的两条 own。用 jdbc 造状态，两件事就不互相绑架。
     */
    private void ruinOneCell(String mapBuildingId, int rowNo, int colNo) {
        int updated = jdbc.update("update public.t_map_building_cell set cell_type = ? "
                        + "where map_building_id = ? and row_no = ? and col_no = ?",
                MapCellTypes.RUINS, mapBuildingId, rowNo, colNo);
        assertThat(updated).as("应当恰好改到一格物化格").isEqualTo(1);
    }

    // ---------- 的夹具 ----------

    /**
     * 给角色写上"够用"的数值：`level=10 / agility=0 / stamina_point=20 / max_stamina_point=20`
     * （上限 = 等级 × 2 + 敏捷 = 20）。见 {@link #newNpc} 的理由。
     */
    private void seedFullStamina(String characterId) {
        int updated = jdbc.update(
                "update public.t_character set level = 10, agility = 0, "
                        + "stamina_point = 20, max_stamina_point = 20 where character_id = ?",
                characterId);
        assertThat(updated).as("应当恰好写到一张角色卡").isEqualTo(1);
    }

    /**
     * 给角色写上**具体数值**（当前体力 + 上限的原料：等级 / 敏捷）。
     *
     * 为什么是"原料"而不是直接给上限：上限 = 等级 × 2 + 敏捷修正**由公式算**（决策 35：
     * 上限能算出来就不存第二份），所以夹具只能给等级与敏捷，`max_stamina_point` 由被测代码落。
     * 本批没有任何写角色数值列的接口，所以这一步只能走 jdbc——它是**夹具**，不是被测行为。
     */
    private void seedStamina(String characterId, int current, int level, int agility) {
        int updated = jdbc.update(
                "update public.t_character set stamina_point = ?, level = ?, agility = ?, "
                        + "max_stamina_point = null where character_id = ?",
                current, level, agility, characterId);
        assertThat(updated).as("应当恰好写到一张角色卡").isEqualTo(1);
    }

    /** 清空角色的数值列 = **出厂状态**（未初始化：`stamina_point` 为 NULL）。 */
    private void clearStamina(String characterId) {
        jdbc.update("update public.t_character set stamina_point = null, max_stamina_point = null, "
                + "level = null, agility = null where character_id = ?", characterId);
    }

    private Integer staminaInDb(String characterId) {
        return jdbc.queryForObject(
                "select stamina_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer maxStaminaInDb(String characterId) {
        return jdbc.queryForObject(
                "select max_stamina_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    /**
     * 改一格地形（`passable` / `moveCost`，`null` = 不改）。
     *
     * 走**真实端点** `PUT /api/maps/{mapId}/cells`：地形是被测行为要读的输入，
     * 用接口造它才能证明"读的是落库的那一列"。
     */
    private void setCellTraits(String token, String mapId, int rowNo, int colNo,
                               Integer passable, Integer moveCost) {
        Map<String, Object> cell = new HashMap<>();
        cell.put("rowNo", rowNo);
        cell.put("colNo", colNo);
        if (passable != null) {
            cell.put("passable", passable);
        }
        if (moveCost != null) {
            cell.put("moveCost", moveCost);
        }
        ResponseEntity<Map> resp = put("/api/maps/" + mapId + "/cells",
                Map.of("cells", List.of(cell)), token);
        assertThat(resp.getStatusCode()).as("改格子应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private int countPositions(String characterId, String mapId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_character_position where character_id = ? and map_id = ?",
                Integer.class, characterId, mapId);
    }

    private long countBattleActions() {
        return jdbc.queryForObject("select count(*) from public.t_campaign_action", Long.class);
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

    /** 建玩家卡（§14.2）：店家与玩家都能建，卡主就是调用者；数值列同样给足（见 {@link #newNpc}）。 */
    private String newPlayerCard(String token, String name) {
        ResponseEntity<Map> resp = post("/api/characters",
                Map.of("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("建玩家卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        String characterId = data(resp).get("characterId").toString();
        seedFullStamina(characterId);
        return characterId;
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

package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 地图格增减益挂靠的端到端测试（接口契约 §70.6，业务规则 §28 R4 / R5 / R8；批次 71 / D74）。
 *
 * 与 {@link MapFlowTest} 的分工：那个类守地图 / 格子本身的 6 个既有端点与建图口径，
 * 本类只守本批新增的三个挂靠端点与它们的两条规则：
 *
 * - **第 85 条（组闸）**：店家只能把**同组**的增减益挂到自己的地图格上（`40311`）；
 * - **R4 同目标恒一份**：重复挂靠 = 刷新持续回合，不新增行（由唯一键
 *   `uq_t_map_cell_buff (map_cell_id, buff_id)` 兜底）。
 *
 * 每条判据都成对做（正控 + 负控）：只想验「能挂上」的话，一个`一律放行`的坏实现也能绿；
 * 只想验「挂不上」的话，一个`一律拒绝`的坏实现也能绿。
 *
 * ## 夹具
 *
 * 地图走真实接口（`POST /api/maps` 是建图 + 铺格子的唯一入口，直插库会让「格子属于该图」
 * 这类判定失去意义）；增减益定义走真实接口（`POST /api/buffs`，归属 = 调用者，
 * 正是组闸要读的那一列）。两者都是**被测行为的前置**，所以用接口而不是直插。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）。
 */
class MapCellBuffFlowTest extends AbstractApiTest {

    // ==================== 挂靠的正控 ====================

    /**
     * 挂靠成功 + 列表读回 12 项 + **upsert 幂等**（同格同一增减益只有一行）。
     *
     * 两次 `PUT` 用**不同的持续回合**：只验"第二次也 200"是不够的——必须证明它改的是
     * **同一行**（`mapCellBuffId` 不变、`durationRounds` 更新、库里只有 1 行），
     * 否则"每次 PUT 插一行 + 唯一键没生效"这种坏实现也能绿。
     */
    @Test
    void attachIsUpsertAndSameCellSameBuffKeepsOneRow() {
        World world = newWorld("挂靠幂等");
        String buffId = createBuff(world.token(), "毒沼", "DEBUFF", 3,
                List.of(effect("HEALTH_POINT", null, -2)));
        String cellId = cellIdAt(world.token(), world.mapId(), 1, 2);

        Map<String, Object> first = attachOk(world.token(), world.mapId(), cellId, buffId,
                Map.of("durationRounds", 5));
        String rowId = first.get("mapCellBuffId").toString();
        assertThat(first.get("mapId")).isEqualTo(world.mapId());
        assertThat(first.get("mapCellId")).isEqualTo(cellId);
        assertThat(first.get("rowNo")).as("坐标来自 T_MAP_CELL，从 0 起").isEqualTo(1);
        assertThat(first.get("colNo")).isEqualTo(2);
        assertThat(first.get("buffId")).isEqualTo(buffId);
        assertThat(first.get("buffName")).isEqualTo("毒沼_" + suffix);
        assertThat(first.get("buffCategory")).isEqualTo("DEBUFF");
        assertThat(first.get("durationRounds")).isEqualTo(5);
        assertThat(first.get("buffStatus")).as("定义自身状态，用来标「已停用」角标").isEqualTo("ENABLED");
        assertThat(first.get("createdAt")).isNotNull();
        assertThat(first.get("updatedAt")).isNotNull();

        // 第二次挂同一个：**只改持续回合、不新增行**
        Map<String, Object> second = attachOk(world.token(), world.mapId(), cellId, buffId,
                Map.of("durationRounds", 9));
        assertThat(second.get("mapCellBuffId")).as("同一格同一增减益恒一行（R4）").isEqualTo(rowId);
        assertThat(second.get("durationRounds")).isEqualTo(9);
        assertThat(countCellBuffs(world.mapId())).as("库里只能有一行").isEqualTo(1);

        // 列表端点读回来就是这一行，12 项齐全
        List<Map<String, Object>> listed = dataList(
                get("/api/maps/" + world.mapId() + "/cell-buffs", world.token()));
        assertThat(listed).hasSize(1);
        assertThat(listed.get(0).get("mapCellBuffId")).isEqualTo(rowId);
        assertThat(listed.get(0).get("durationRounds")).isEqualTo(9);
    }

    /**
     * `durationRounds` **缺省取定义值**（契约 §70.6 末条）；给了就必须 1..99，越界 `40000`。
     *
     * 两半都要：只验缺省的话，「越界也照样落库」的坏实现能绿；
     * 只验越界的话，「缺省固定写 1 而不是取定义值」的坏实现能绿。
     */
    @Test
    void durationRoundsDefaultsToDefinitionValueAndIsRangeChecked() {
        World world = newWorld("缺省回合");
        String buffId = createBuff(world.token(), "慢毒", "DEBUFF", 7,
                List.of(effect("HEALTH_POINT", null, -1)));
        String cellId = cellIdAt(world.token(), world.mapId(), 0, 0);

        // 请求体整体缺省（前端只想挂一条默认回合的）→ 取 T_BUFF.duration_rounds = 7
        ResponseEntity<Map> noBody = put(
                attachPath(world.mapId(), cellId, buffId), null, world.token());
        assertThat(noBody.getStatusCode()).as("请求体可缺省：%s", noBody.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(noBody).get("durationRounds")).as("缺省取定义值 7").isEqualTo(7);

        // 显式给空 body（`{}`）也是缺省 → 仍是定义值
        Map<String, Object> empty = attachOk(world.token(), world.mapId(), cellId, buffId, Map.of());
        assertThat(empty.get("durationRounds")).isEqualTo(7);

        // 越界：0 / 100 / 负数 都是 40000，且**一行都不该被改**
        for (Object bad : List.of(0, 100, -1)) {
            assertError(attach(world.token(), world.mapId(), cellId, buffId, Map.of("durationRounds", bad)),
                    HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        }
        assertThat(durationOf(world.mapId(), cellId, buffId)).as("越界的请求不许改动已存在的行").isEqualTo(7);
    }

    /**
     * 取消挂靠：**物理删除模板行**（契约 §70.6 第 3 行），且**对不存在的挂靠幂等成功**。
     *
     * 幂等那一半是这一条的重点：前端「取消挂靠」按钮重复点不该报错（契约明写）。
     */
    @Test
    void removeDeletesTemplateRowAndIsIdempotent() {
        World world = newWorld("取消挂靠");
        String buffId = createBuff(world.token(), "瘴气", "DEBUFF", 2,
                List.of(effect("HEALTH_POINT", null, -1)));
        String cellId = cellIdAt(world.token(), world.mapId(), 2, 2);

        attachOk(world.token(), world.mapId(), cellId, buffId, Map.of("durationRounds", 4));
        assertThat(countCellBuffs(world.mapId())).isEqualTo(1);

        assertThat(remove(world.token(), world.mapId(), cellId, buffId).getStatusCode())
                .as("取消挂靠应当成功").isEqualTo(HttpStatus.OK);
        assertThat(countCellBuffs(world.mapId())).as("模板行被物理删除").isZero();

        // 再点一次：幂等成功（不新增错误码）
        assertThat(remove(world.token(), world.mapId(), cellId, buffId).getStatusCode())
                .as("对不存在的挂靠幂等成功").isEqualTo(HttpStatus.OK);
        assertThat(countCellBuffs(world.mapId())).isZero();

        // 点一条从没挂过的：同样 200
        String other = createBuff(world.token(), "别的减益", "DEBUFF", 1,
                List.of(effect("SPIRIT_POINT", null, -1)));
        assertThat(remove(world.token(), world.mapId(), cellId, other).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    // ==================== 判序的负控 ====================

    /**
     * 判序（契约 §70.6）：**地图归属 `40407` → 格子属于该图 `40407` → 增减益存在 `40432` →
     * 增减益启用 `40000` → 组闸 `40311` → 持续回合 `40000`**。
     *
     * 这里逐关断一次，并把「前关先命中」也钉住：判序错的话错误码会先报后面那一关，
     * 前端提示与测试一起偏（契约把顺序本身当判据）。
     */
    @Test
    void attachChecksMapCellBuffExistenceEnableGroupThenDuration() {
        World world = newWorld("判序");
        String otherShop = createShopInGroup("it_cb_other_" + suffix, null);
        String cellId = cellIdAt(world.token(), world.mapId(), 0, 1);
        String enabled = createBuff(world.token(), "正常增益", "BUFF", 2,
                List.of(effect("MIND_POINT", null, 1)));

        // ① 别人的图 → 40407（不是我的图也是 40407，不承认它存在）
        assertError(attach(otherShop, world.mapId(), cellId, enabled, Map.of()),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND);

        // ② 格子不属于这张图 → 40407；不存在的格子同样 40407
        World other = newWorld("判序另一张图");
        String foreignCell = cellIdAt(other.token(), other.mapId(), 0, 0);
        assertError(attach(world.token(), world.mapId(), foreignCell, enabled, Map.of()),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND);
        assertError(attach(world.token(), world.mapId(), "it_no_such_cell_" + suffix, enabled, Map.of()),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND);

        // ③ 增减益不存在 → 40432
        assertError(attach(world.token(), world.mapId(), cellId, "it_no_such_buff_" + suffix, Map.of()),
                HttpStatus.NOT_FOUND, ErrorCode.BUFF_NOT_FOUND);

        // ④ 增减益停用 → 40000（停用后不能**新**挂靠，§70.4 第 6 条）
        String disabled = createBuff(world.token(), "已停用", "DEBUFF", 1,
                List.of(effect("HEALTH_POINT", null, -1)));
        assertThat(post("/api/buffs/" + disabled + "/disable", null, world.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertError(attach(world.token(), world.mapId(), cellId, disabled, Map.of()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(countCellBuffs(world.mapId())).as("四关全部拒绝 → 一行都没落").isZero();

        // ⑤ 前关优先于后关：停用的定义 + 越界的回合数 → 报的是**启用那一关**，不是回合数那一关。
        //    两关都是 40000（同一个码），所以只能靠 message 区分顺序——这里断言它**不含**回合数的
        //    提示，而不是逐字匹配"未启用"：那样会把判据绑死在 buff 包的错误文案上
        //    （文案是那边的事，本类要证明的只是「启用先于回合数」这个顺序）。
        ResponseEntity<Map> both = attach(world.token(), world.mapId(), cellId, disabled,
                Map.of("durationRounds", 100));
        assertThat(both.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(both.getBody().get("message").toString())
                .as("判序：启用先于回合数（不该报回合数越界）").doesNotContain("durationRounds");
    }

    /**
     * **组闸（应用层校验第 85 条 / 契约 §70.5 / 业务规则 §28 R5）**：异组店家的增减益挂不上 → `40311`；
     * 同组店家的挂得上。
     *
     * 判定基准是**地图归属方**的组（不是操作者的组）——所以这里让地图属于 A 组店家，
     * 用 B 组的定义去挂。两半都做，否则「一律拒绝」与「一律放行」两种坏实现各能绿一半。
     *
     * 另验两条放行分支（契约 §70.5 第 1 / 2 条）：`creator_id` 为空的历史定义、管理员建的定义。
     */
    @Test
    void crossGroupBuffCannotBeAttachedButSameGroupCan() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "挂靠组A-" + suffix);
        String groupB = createShopGroup(admin, "挂靠组B-" + suffix);

        // 地图属于 A 组店家
        String shopA = createShopInGroup("it_cb_a_" + suffix, groupA);
        String scenarioId = shelveNewScenario(shopA, "挂靠剧本");
        String chapterId = chapterIdOf(shopA, scenarioId);
        String mapId = createMap(shopA, chapterId, "挂靠地图", 3, 3);
        String cellId = cellIdAt(shopA, mapId, 1, 1);

        // 同组（A 组）店家的定义 → 挂得上
        String shopA2 = createShopInGroup("it_cb_a2_" + suffix, groupA);
        String sameGroupBuff = createBuff(shopA2, "同组增益", "BUFF", 2,
                List.of(effect("MIND_POINT", null, 2)));
        Map<String, Object> ok = attachOk(shopA, mapId, cellId, sameGroupBuff, Map.of("durationRounds", 3));
        assertThat(ok.get("buffId")).isEqualTo(sameGroupBuff);

        // 异组（B 组）店家的定义 → 40311
        String shopB = createShopInGroup("it_cb_b_" + suffix, groupB);
        String crossGroupBuff = createBuff(shopB, "异组减益", "DEBUFF", 2,
                List.of(effect("HEALTH_POINT", null, -2)));
        assertError(attach(shopA, mapId, cellId, crossGroupBuff, Map.of("durationRounds", 3)),
                HttpStatus.FORBIDDEN, ErrorCode.BUFF_GROUP_MISMATCH);
        assertThat(countCellBuffs(mapId)).as("被组闸拒掉的不许留下行").isEqualTo(1);

        // 放行分支 ①：creator_id 为空的历史 / 官方定义
        String legacy = insertLegacyBuff("官方定义");
        attachOk(shopA, mapId, cellId, legacy, Map.of("durationRounds", 2));

        // 放行分支 ②：管理员建的定义
        String adminBuff = createBuff(admin, "管理员定义", "BUFF", 1,
                List.of(effect("PROFESSION_POINT", null, 1)));
        attachOk(shopA, mapId, cellId, adminBuff, Map.of("durationRounds", 1));

        assertThat(countCellBuffs(mapId)).as("同组 + 空归属 + 管理员 → 三行都在").isEqualTo(3);
    }

    /**
     * **模板改动只向前生效**（业务规则 §28 R8）：取消挂靠不碰别的格子；同一张图上
     * 挂两格互不影响；不同增减益在同一格可以共存（业务规则 §28 R4 末条：本批不设叠加上限）。
     */
    @Test
    void attachAndRemoveOnlyTouchTheirOwnCell() {
        World world = newWorld("按格隔离");
        String buffA = createBuff(world.token(), "减益甲", "DEBUFF", 2,
                List.of(effect("HEALTH_POINT", null, -1)));
        String buffB = createBuff(world.token(), "减益乙", "DEBUFF", 2,
                List.of(effect("SPIRIT_POINT", null, -1)));
        String cell1 = cellIdAt(world.token(), world.mapId(), 0, 0);
        String cell2 = cellIdAt(world.token(), world.mapId(), 2, 1);

        attachOk(world.token(), world.mapId(), cell1, buffA, Map.of("durationRounds", 2));
        attachOk(world.token(), world.mapId(), cell1, buffB, Map.of("durationRounds", 2));
        attachOk(world.token(), world.mapId(), cell2, buffA, Map.of("durationRounds", 2));
        assertThat(countCellBuffs(world.mapId())).as("一格可挂多条不同增减益").isEqualTo(3);

        // 列表按 row_no, col_no 升序（cell1 = (0,0) 在 cell2 = (2,1) 之前）
        List<Map<String, Object>> listed = dataList(
                get("/api/maps/" + world.mapId() + "/cell-buffs", world.token()));
        assertThat(listed.stream().map(row -> row.get("rowNo") + "," + row.get("colNo")).toList())
                .containsExactly("0,0", "0,0", "2,1");

        // 取消 cell1 上的 buffA：只删那一行
        assertThat(remove(world.token(), world.mapId(), cell1, buffA).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(countCellBuffs(world.mapId())).as("只删掉被取消的那一行").isEqualTo(2);
        assertThat(countCellBuffsAt(world.mapId(), cell1)).as("同格另一条不受影响").isEqualTo(1);
        assertThat(countCellBuffsAt(world.mapId(), cell2)).as("另一格的挂靠不受影响").isEqualTo(1);
    }

    /**
     * 读端点的两个负控：**玩家 / 匿名**调是 `40300` / `401`（契约 §70.6 权限 `SHOP_OR_ADMIN`），
     * 别人的图是 `40407`。
     *
     * 为什么读也要管：玩家能读挂靠等于能看到「这张图上设了什么陷阱」——
     * 与「玩家不能看剧本内容」是同一条收紧口径。
     */
    @Test
    void readAndWriteRequireShopRoleAndMapOwnership() {
        World world = newWorld("权限");
        String buffId = createBuff(world.token(), "权限校验", "BUFF", 1,
                List.of(effect("MIND_POINT", null, 1)));
        String cellId = cellIdAt(world.token(), world.mapId(), 0, 0);
        String player = createUserAndLogin("it_cb_player_" + suffix, Roles.PLAYER);
        String otherShop = createShopInGroup("it_cb_shop2_" + suffix, null);

        // 玩家：三个端点都是 40300
        assertError(get("/api/maps/" + world.mapId() + "/cell-buffs", player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertError(attach(player, world.mapId(), cellId, buffId, Map.of()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertError(remove(player, world.mapId(), cellId, buffId),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);

        // 别的店家：三个端点都是 40407（不是 403——不承认这张图存在）
        assertError(get("/api/maps/" + world.mapId() + "/cell-buffs", otherShop),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND);
        assertError(attach(otherShop, world.mapId(), cellId, buffId, Map.of()),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND);
        assertError(remove(otherShop, world.mapId(), cellId, buffId),
                HttpStatus.NOT_FOUND, ErrorCode.MAP_NOT_FOUND);

        // 匿名：401
        assertThat(get("/api/maps/" + world.mapId() + "/cell-buffs", null).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    // ==================== 夹具：世界与身份 ====================

    /**
     * 一个「店家 + 已发布剧本 + 章节 + 3×3 地图」的世界。
     *
     * 只留这两个字段：地图格挂靠**与战役无关**（模板层在地图编辑期存在，物化才牵进战役），
     * 所以夹具不建战役——建了也只是摆设。
     */
    private record World(String token, String mapId) {
    }

    private World newWorld(String label) {
        String token = createShopInGroup("it_cb_" + label + "_" + suffix, null);
        String scenarioId = shelveNewScenario(token, "挂靠剧本" + label);
        String chapterId = chapterIdOf(token, scenarioId);
        String mapId = createMap(token, chapterId, "挂靠地图" + label, 3, 3);
        return new World(token, mapId);
    }

    private String adminToken() {
        return createUserAndLogin("it_cb_admin_" + suffix, Roles.ADMIN);
    }

    private String createShopInGroup(String loginName, String groupId) {
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, Roles.SHOP, groupId);
        assertThat(user.getUserId()).as("造店家账号应当成功").isNotBlank();
        return login(loginName, DEFAULT_PASSWORD);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    /** 建剧本 → 发布章节 → 发布剧本 → 建书架并上架（开团的前置，与既有夹具同一套）。 */    private String shelveNewScenario(String token, String name) {
        String scenarioId = data(post("/api/scenarios",
                Map.of("scenarioName", name + "_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                Map.of("bookshelfName", "书架_" + suffix), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", Map.of("scenarioId", scenarioId), token);
        return scenarioId;
    }

    private String chapterIdOf(String token, String scenarioId) {
        List<Map<String, Object>> chapters = dataList(
                get("/api/scenarios/" + scenarioId + "/chapters", token));
        assertThat(chapters).as("剧本应当有第一章").isNotEmpty();
        return chapters.get(0).get("chapterId").toString();
    }

    private String createMap(String token, String chapterId, String name, int rows, int cols) {
        ResponseEntity<Map> resp = post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", name + "_" + suffix,
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token);
        assertThat(resp.getStatusCode()).as("建图应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("mapId").toString();
    }

    /** 某坐标的格子 id（走真实读接口，`row_no` / `col_no` **从 0 起**）。 */
    private String cellIdAt(String token, String mapId, int rowNo, int colNo) {
        List<Map<String, Object>> cells = dataList(get("/api/maps/" + mapId + "/cells", token));
        return cells.stream()
                .filter(cell -> Integer.valueOf(rowNo).equals(cell.get("rowNo"))
                        && Integer.valueOf(colNo).equals(cell.get("colNo")))
                .map(cell -> cell.get("mapCellId").toString())
                .findFirst()
                .orElseThrow(() -> new AssertionError("地图 " + mapId + " 上没有 (" + rowNo + "," + colNo + ")"));
    }

    // ==================== 夹具：增减益定义 ====================

    private String createBuff(String token, String name, String category, Object durationRounds,
                              List<Map<String, Object>> effects) {
        Map<String, Object> body = new HashMap<>();
        body.put("buffName", name + "_" + suffix);
        body.put("buffDesc", "自动化测试");
        body.put("buffCategory", category);
        if (durationRounds != null) {
            body.put("durationRounds", durationRounds);
        }
        body.put("effects", effects);
        ResponseEntity<Map> resp = post("/api/buffs", body, token);
        assertThat(resp.getStatusCode()).as("建增减益应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("buffId").toString();
    }

    private Map<String, Object> effect(String target, String attrCode, int value) {
        Map<String, Object> row = new HashMap<>();
        row.put("effectTarget", target);
        if (attrCode != null) {
            row.put("attrCode", attrCode);
        }
        row.put("effectValue", value);
        return row;
    }

    /** `creator_id` 为空的历史 / 官方定义（直插库：接口建出来的定义归属恒为调用者）。 */
    private String insertLegacyBuff(String name) {
        String buffId = newId("legacy_buff_");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_buff"
                        + " (buff_id, creator_id, buff_name, buff_category, duration_rounds, status,"
                        + " created_at, updated_at) values (?, null, ?, 'BUFF', 1, 'ENABLED', ?, ?)",
                buffId, name + "_" + suffix, now, now);
        jdbc.update("insert into public.t_buff_effect"
                        + " (buff_effect_id, buff_id, effect_target, attr_code, effect_value,"
                        + " created_at, updated_at) values (?, ?, 'MIND_POINT', null, 1, ?, ?)",
                newId("legacy_eff_"), buffId, now, now);
        return buffId;
    }

    // ==================== 夹具：三个端点 ====================

    private String attachPath(String mapId, String mapCellId, String buffId) {
        return "/api/maps/" + mapId + "/cells/" + mapCellId + "/buffs/" + buffId;
    }

    private ResponseEntity<Map> attach(String token, String mapId, String mapCellId, String buffId,
                                       Map<String, Object> body) {
        return put(attachPath(mapId, mapCellId, buffId), body, token);
    }

    private Map<String, Object> attachOk(String token, String mapId, String mapCellId, String buffId,
                                         Map<String, Object> body) {
        ResponseEntity<Map> resp = attach(token, mapId, mapCellId, buffId, body);
        assertThat(resp.getStatusCode()).as("挂靠应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> remove(String token, String mapId, String mapCellId, String buffId) {
        return post(attachPath(mapId, mapCellId, buffId) + "/remove", null, token);
    }

    // ==================== 查库辅助 ====================

    private int countCellBuffs(String mapId) {
        return jdbc.queryForObject("select count(*) from public.t_map_cell_buff where map_id = ?",
                Integer.class, mapId);
    }

    private int countCellBuffsAt(String mapId, String mapCellId) {
        return jdbc.queryForObject("select count(*) from public.t_map_cell_buff"
                + " where map_id = ? and map_cell_id = ?", Integer.class, mapId, mapCellId);
    }

    private Integer durationOf(String mapId, String mapCellId, String buffId) {
        return jdbc.queryForObject("select duration_rounds from public.t_map_cell_buff"
                + " where map_id = ? and map_cell_id = ? and buff_id = ?",
                Integer.class, mapId, mapCellId, buffId);
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }
}

package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 玩家间交易（P2P）的端到端测试（契约 §32.4 第 6–10 行、§32.5 P2P 判序、§32.9 判据）。
 *
 * | 判据（§32.5 / §32.9） | 用例 |
 * |---|---|
 * | 发起 = PENDING、**不预扣**；确认后双方各扣各加 → COMPLETED | {@link #createThenConfirmTransfersBothSides()} |
 * | 纯赠予（一侧为空）同样可发起 / 确认 | {@link #pureGiftTransfersOnlyOneDirection()} |
 * | 拒绝 → REJECTED 且不转移；重复拒绝幂等；拒绝后确认 → `40902` | {@link #rejectKeepsItemsAndIsIdempotent()} |
 * | 不能与自己交易 → `40929` | {@link #selfTradeForbidden()} |
 * | 跨组 → `40925`（双 NULL 视为同组、单 NULL 不同组） | {@link #crossGroupForbiddenExceptBothNull()} |
 * | 对方不存在 `40400` / 不是玩家 `40000` | {@link #counterpartyMustExistAndBePlayer()} |
 * | 明细非法（两侧都空 / 同侧重复 / qty<1 / 物品不存在或停用）→ `40000` / `40415` | {@link #invalidDetailsRejected()} |
 * | 确认时发起人已不持有 give → `40928`，整笔不转移 | {@link #confirmRollsBackWhenInitiatorNoLongerHoldsGive()} |
 * | 确认时确认人已不持有 receive → `40928`，整笔不转移 | {@link #confirmRollsBackWhenCounterpartyNoLongerHoldsReceive()} |
 * | 确认时接收后体积超容量 → `40017`，整笔不转移 | {@link #confirmRollsBackWhenCapacityInsufficient()} |
 * | 只有对方能确认 / 拒绝 `40302`；状态机（已完成不能再操作）`40902` | {@link #onlyCounterpartyCanConfirmOrReject()} |
 * | 待确认列表方向（默认 incoming）与只看 PENDING；非法 direction `40000` | {@link #requestsListRespectsDirectionAndPendingOnly()} |
 * | 交易记录：双方都能看到、含明细 | {@link #tradesListVisibleToBothParticipantsWithDetails()} |
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离；账号走服务层造（可指定分组）；
 * 断言既看接口响应，也直查 `T_TRADE` / `T_TRADE_DETAIL` / `T_WAREHOUSE_ITEM`。
 */
class TradeP2PFlowTest extends AbstractApiTest {

    // ==================== 发起 → 确认：双方转移 ====================

    @Test
    void createThenConfirmTransfersBothSides() {
        Fixture f = fixture("ok");
        String aId = userIdOf(f.aLogin());
        String bId = userIdOf(f.bLogin());
        String itemX = createItem(f.admin(), goodsBody("P2P 货X-", 1));
        String itemY = createItem(f.admin(), goodsBody("P2P 货Y-", 1));
        grant(f.admin(), aId, itemX, 3);
        grant(f.admin(), bId, itemY, 2);

        // A 给 B 2 个 X，向 B 要 1 个 Y
        ResponseEntity<Map> created = createTrade(f.a(), bId,
                List.of(itemLine(itemX, 2)), List.of(itemLine(itemY, 1)));
        assertThat(created.getStatusCode()).as("发起应当成功：%s", created.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> trade = data(created);
        String tradeId = trade.get("tradeId").toString();
        assertThat(trade.get("tradeType")).isEqualTo("P2P");
        assertThat(trade.get("status")).as("发起是待确认").isEqualTo("PENDING");
        assertThat(trade.get("initiatorUserId")).isEqualTo(aId);
        assertThat(trade.get("counterpartyUserId")).isEqualTo(bId);
        assertThat(detailOf(trade, "OUT").get("itemId")).as("give → OUT（相对发起人）").isEqualTo(itemX);
        assertThat(detailOf(trade, "OUT").get("quantity")).isEqualTo(2);
        assertThat(detailOf(trade, "IN").get("itemId")).as("receive → IN").isEqualTo(itemY);
        assertThat(detailOf(trade, "IN").get("quantity")).isEqualTo(1);

        // 发起**不预扣**：双方仓库都没动
        assertThat(warehouseHeldQuantity(itemX)).as("发起不预扣 A 的 X").isEqualTo(3);
        assertThat(warehouseHeldQuantity(itemY)).as("发起不预扣 B 的 Y").isEqualTo(2);
        assertThat(tradeStatus(tradeId)).isEqualTo("PENDING");

        // 双方各自能在待确认列表里看到对方昵称
        List<Map<String, Object>> incomingB = requestList(f.b(), null);
        Map<String, Object> seenByB = incomingB.stream()
                .filter(row -> tradeId.equals(row.get("tradeId"))).findFirst()
                .orElseThrow(() -> new AssertionError("B 的 incoming 列表里没有这笔交易：" + incomingB));
        assertThat(seenByB.get("initiatorNickname")).as("含对方昵称").isEqualTo(f.aLogin());
        List<Map<String, Object>> outgoingA = requestList(f.a(), "outgoing");
        assertThat(outgoingA.stream().map(row -> row.get("tradeId")))
                .as("A 的 outgoing 列表里有这笔").contains(tradeId);

        // B 确认 → COMPLETED，双方各扣各加
        ResponseEntity<Map> confirmed = post("/api/trade/requests/" + tradeId + "/confirm", null, f.b());
        assertThat(confirmed.getStatusCode()).as("确认应当成功：%s", confirmed.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> confirmedTrade = data(confirmed);
        assertThat(confirmedTrade.get("status")).isEqualTo("COMPLETED");
        assertThat(tradeStatus(tradeId)).isEqualTo("COMPLETED");
        assertThat(warehouseHeldQuantity(itemX)).as("X 总数守恒：A 剩 1 + B 收到 2 = 3").isEqualTo(3);
        assertThat(jdbc.queryForObject(
                "select coalesce(sum(quantity),0) from public.t_warehouse_item "
                        + "where item_id = ? and status = 'HELD'", Integer.class, itemX))
                .as("X 总数守恒：1(A) + 2(B)").isEqualTo(3);
        assertThat(warehouseHeldQuantity(itemY)).as("Y 总数守恒：1(A) + 1(B)").isEqualTo(2);
        assertThat(heldQuantityOf(bId, itemX)).as("B 收到 2 个 X").isEqualTo(2);
        assertThat(heldQuantityOf(aId, itemY)).as("A 收到 1 个 Y").isEqualTo(1);
    }

    // ==================== 纯赠予 ====================

    @Test
    void pureGiftTransfersOnlyOneDirection() {
        Fixture f = fixture("gift");
        String aId = userIdOf(f.aLogin());
        String bId = userIdOf(f.bLogin());
        String itemX = createItem(f.admin(), goodsBody("P2P 赠品-", 1));
        grant(f.admin(), aId, itemX, 2);

        // receive 一侧为空 = 纯赠予
        Map<String, Object> trade = data(createTrade(f.a(), bId,
                List.of(itemLine(itemX, 2)), List.of()));
        assertThat(rowsOf(trade)).as("纯赠予只有 OUT 一行明细").hasSize(1);
        assertThat(detailOf(trade, "OUT").get("quantity")).isEqualTo(2);

        post("/api/trade/requests/" + trade.get("tradeId") + "/confirm", null, f.b());
        assertThat(heldQuantityOf(aId, itemX)).isZero();
        assertThat(heldQuantityOf(bId, itemX)).isEqualTo(2);
        assertThat(tradeStatus(trade.get("tradeId").toString())).isEqualTo("COMPLETED");
    }

    // ==================== 拒绝：REJECTED、不转移、幂等、状态机 ====================

    @Test
    void rejectKeepsItemsAndIsIdempotent() {
        Fixture f = fixture("reject");
        String aId = userIdOf(f.aLogin());
        String bId = userIdOf(f.bLogin());
        String itemX = createItem(f.admin(), goodsBody("P2P 拒收-", 1));
        grant(f.admin(), aId, itemX, 1);

        String tradeId = data(createTrade(f.a(), bId,
                List.of(itemLine(itemX, 1)), List.of())).get("tradeId").toString();

        ResponseEntity<Map> rejected = post("/api/trade/requests/" + tradeId + "/reject", null, f.b());
        assertThat(rejected.getStatusCode()).as("拒绝应当成功：%s", rejected.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(rejected).get("status")).isEqualTo("REJECTED");
        assertThat(tradeStatus(tradeId)).isEqualTo("REJECTED");
        // 没有发生任何转移
        assertThat(heldQuantityOf(aId, itemX)).isEqualTo(1);
        assertThat(heldQuantityOf(bId, itemX)).isZero();

        // 重复拒绝：幂等 200，不新增记录
        ResponseEntity<Map> again = post("/api/trade/requests/" + tradeId + "/reject", null, f.b());
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(again).get("status")).isEqualTo("REJECTED");
        assertThat(tradeCount(aId)).isEqualTo(1);
        // 已拒绝的交易不能再确认 → 40902
        assertError(post("/api/trade/requests/" + tradeId + "/confirm", null, f.b()),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertThat(warehouseHeldQuantity(itemX)).isEqualTo(1);
    }

    // ==================== 自己交易 40929 ====================

    @Test
    void selfTradeForbidden() {
        Fixture f = fixture("self");
        String aId = userIdOf(f.aLogin());
        String itemX = createItem(f.admin(), goodsBody("P2P 自交-", 1));
        grant(f.admin(), aId, itemX, 1);

        assertError(createTrade(f.a(), aId, List.of(itemLine(itemX, 1)), List.of()),
                HttpStatus.CONFLICT, ErrorCode.TRADE_SELF_FORBIDDEN);
        assertThat(tradeCount(aId)).isZero();
    }

    // ==================== 同组 40925（双 NULL 视为同组） ====================

    @Test
    void crossGroupForbiddenExceptBothNull() {
        Fixture f = fixture("group");
        String aId = userIdOf(f.aLogin());
        String itemX = createItem(f.admin(), goodsBody("P2P 跨组-", 1));
        grant(f.admin(), aId, itemX, 1);

        // 另一个组的玩家 → 40925
        String otherGroupId = createShopGroup(f.admin(), "p2p_other_g_" + suffix);
        createUserWithGroup("p2p_grp2_" + suffix, Roles.PLAYER, otherGroupId);
        String otherGroupPlayerId = userIdOf("p2p_grp2_" + suffix);
        assertError(createTrade(f.a(), otherGroupPlayerId, List.of(itemLine(itemX, 1)), List.of()),
                HttpStatus.CONFLICT, ErrorCode.SHOP_GROUP_MISMATCH);

        // 单 NULL（A 有组、D 无组）→ 不同组
        String noGroupLogin = "p2p_nogroup_" + suffix;
        createUserWithGroup(noGroupLogin, Roles.PLAYER, null);
        assertError(createTrade(f.a(), userIdOf(noGroupLogin), List.of(itemLine(itemX, 1)), List.of()),
                HttpStatus.CONFLICT, ErrorCode.SHOP_GROUP_MISMATCH);

        // 双 NULL → 视为同组：允许发起（发起人 E 持有要给的物品）
        String eLogin = "p2p_e_" + suffix;
        String dLogin = "p2p_d_" + suffix;
        createUserWithGroup(dLogin, Roles.PLAYER, null);
        String e = createUserWithGroup(eLogin, Roles.PLAYER, null);
        grant(f.admin(), userIdOf(eLogin), itemX, 1);
        ResponseEntity<Map> allowed = createTrade(e, userIdOf(dLogin), List.of(itemLine(itemX, 1)), List.of());
        assertThat(allowed.getStatusCode()).as("双 NULL 视为同组，应当允许：%s", allowed.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(allowed).get("status")).isEqualTo("PENDING");
    }

    // ==================== 对方存在性 / 类型 ====================

    @Test
    void counterpartyMustExistAndBePlayer() {
        Fixture f = fixture("target");
        String itemX = createItem(f.admin(), goodsBody("P2P 目标-", 1));
        grant(f.admin(), userIdOf(f.aLogin()), itemX, 1);

        // 不存在 → 40400
        assertError(createTrade(f.a(), "it_missing_user_" + suffix,
                        List.of(itemLine(itemX, 1)), List.of()),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND);
        // 用户存在但不是 PLAYER（店家）→ 40000
        String shopLogin = "p2p_shop_" + suffix;
        createUserWithGroup(shopLogin, Roles.SHOP, f.groupId());
        assertError(createTrade(f.a(), userIdOf(shopLogin),
                        List.of(itemLine(itemX, 1)), List.of()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(tradeCount(userIdOf(f.aLogin()))).isZero();
    }

    // ==================== 明细非法 ====================

    @Test
    void invalidDetailsRejected() {
        Fixture f = fixture("badline");
        String aId = userIdOf(f.aLogin());
        String bId = userIdOf(f.bLogin());
        String itemX = createItem(f.admin(), goodsBody("P2P 明细-", 1));
        grant(f.admin(), aId, itemX, 2);

        // 两侧都空 → 40000
        assertError(createTrade(f.a(), bId, List.of(), List.of()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // 同侧同一物品出现两次 → 40000
        assertError(createTrade(f.a(), bId,
                        List.of(itemLine(itemX, 1), itemLine(itemX, 1)), List.of()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // quantity = 0 → 40000
        assertError(createTrade(f.a(), bId, List.of(itemLine(itemX, 0)), List.of()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // 物品不存在 → 40415
        assertError(createTrade(f.a(), bId, List.of(itemLine("it_missing_item_" + suffix, 1)), List.of()),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND);
        // 物品停用 → 40000
        String disabled = createItem(f.admin(), goodsBody("P2P 停用-", 1));
        post("/api/items/" + disabled + "/disable", null, f.admin());
        assertError(createTrade(f.a(), bId, List.of(itemLine(disabled, 1)), List.of()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // 全都被拒：没有留下任何交易
        assertThat(tradeCount(aId)).isZero();
    }

    // ==================== 确认时发起人不再持有 give → 40928 回滚 ====================

    @Test
    void confirmRollsBackWhenInitiatorNoLongerHoldsGive() {
        Fixture f = fixture("lostgive");
        String aId = userIdOf(f.aLogin());
        String bId = userIdOf(f.bLogin());
        String itemX = createItem(f.admin(), goodsBody("P2P 失守-", 1));
        grant(f.admin(), aId, itemX, 2);

        // 两张请求都声明「A 给 B 2 个 X」——发起不预扣，所以两张都能建
        String firstId = data(createTrade(f.a(), bId, List.of(itemLine(itemX, 2)), List.of()))
                .get("tradeId").toString();
        String secondId = data(createTrade(f.a(), bId, List.of(itemLine(itemX, 2)), List.of()))
                .get("tradeId").toString();
        assertThat(tradeCount(aId)).isEqualTo(2);

        // B 确认第二张：X 全部转到 B
        assertThat(post("/api/trade/requests/" + secondId + "/confirm", null, f.b()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(heldQuantityOf(aId, itemX)).isZero();
        assertThat(heldQuantityOf(bId, itemX)).isEqualTo(2);

        // B 再确认第一张：发起人已不持有 give → 40928，整笔不转移
        assertError(post("/api/trade/requests/" + firstId + "/confirm", null, f.b()),
                HttpStatus.CONFLICT, ErrorCode.TRADE_ITEM_INSUFFICIENT);
        assertThat(heldQuantityOf(aId, itemX)).isZero();
        assertThat(heldQuantityOf(bId, itemX)).as("失败确认不动仓库").isEqualTo(2);
        assertThat(tradeStatus(firstId)).as("失败确认后仍是待确认").isEqualTo("PENDING");
    }

    // ==================== 确认时确认人不再持有 receive → 40928 回滚 ====================

    @Test
    void confirmRollsBackWhenCounterpartyNoLongerHoldsReceive() {
        Fixture f = fixture("lostreceive");
        String aId = userIdOf(f.aLogin());
        String bId = userIdOf(f.bLogin());
        String itemX = createItem(f.admin(), goodsBody("P2P 收失X-", 1));
        String itemY = createItem(f.admin(), goodsBody("P2P 收失Y-", 1));
        grant(f.admin(), aId, itemX, 1);
        grant(f.admin(), bId, itemY, 1);

        // 请求 1：A 给 B 1 个 X、A 收 B 1 个 Y
        String tradeOne = data(createTrade(f.a(), bId,
                List.of(itemLine(itemX, 1)), List.of(itemLine(itemY, 1)))).get("tradeId").toString();
        // 请求 2：B 把 Y 送给 A（B 发起），A 确认 → B 手上没有 Y 了
        String giftY = data(createTrade(f.b(), aId, List.of(itemLine(itemY, 1)), List.of()))
                .get("tradeId").toString();
        assertThat(post("/api/trade/requests/" + giftY + "/confirm", null, f.a()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(heldQuantityOf(bId, itemY)).isZero();
        assertThat(heldQuantityOf(aId, itemY)).isEqualTo(1);

        // B 确认请求 1：确认人已不持有 receive（Y）→ 40928，整笔不转移
        assertError(post("/api/trade/requests/" + tradeOne + "/confirm", null, f.b()),
                HttpStatus.CONFLICT, ErrorCode.TRADE_ITEM_INSUFFICIENT);
        assertThat(heldQuantityOf(aId, itemX)).as("失败确认不动 A 的 X").isEqualTo(1);
        assertThat(heldQuantityOf(bId, itemX)).isZero();
        assertThat(tradeStatus(tradeOne)).isEqualTo("PENDING");
    }

    // ==================== 确认时容量不足 → 40017 回滚 ====================

    @Test
    void confirmRollsBackWhenCapacityInsufficient() {
        Fixture f = fixture("capacity");
        String bId = userIdOf(f.bLogin());
        String bigItem = createItem(f.admin(), goodsBody("P2P 大件-", 60));
        String filler = createItem(f.admin(), goodsBody("P2P 填充-", 50));
        grant(f.admin(), userIdOf(f.aLogin()), bigItem, 1);

        // 发起时 B 的仓库是空的（0 + 60 ≤ 100）→ 允许
        String tradeId = data(createTrade(f.a(), bId,
                List.of(itemLine(bigItem, 1)), List.of())).get("tradeId").toString();
        // 之后 B 的仓库被填充到 50：确认后 50 + 60 = 110 > 100 → 40017
        grant(f.admin(), bId, filler, 1);

        assertError(post("/api/trade/requests/" + tradeId + "/confirm", null, f.b()),
                HttpStatus.BAD_REQUEST, ErrorCode.WAREHOUSE_CAPACITY_EXCEEDED);
        assertThat(heldQuantityOf(userIdOf(f.aLogin()), bigItem)).as("失败确认不动发起人仓库").isEqualTo(1);
        assertThat(heldQuantityOf(bId, bigItem)).isZero();
        assertThat(heldQuantityOf(bId, filler)).isEqualTo(1);
        assertThat(tradeStatus(tradeId)).isEqualTo("PENDING");
    }

    // ==================== 只有对方能操作 + 状态机 ====================

    @Test
    void onlyCounterpartyCanConfirmOrReject() {
        Fixture f = fixture("perm");
        String aId = userIdOf(f.aLogin());
        String bId = userIdOf(f.bLogin());
        String outsider = createUserWithGroup("p2p_outsider_" + suffix, Roles.PLAYER, f.groupId());
        String itemX = createItem(f.admin(), goodsBody("P2P 权限-", 1));
        grant(f.admin(), aId, itemX, 1);
        String tradeId = data(createTrade(f.a(), bId,
                List.of(itemLine(itemX, 1)), List.of())).get("tradeId").toString();

        // 发起人自己、路人：都不能确认 / 拒绝 → 40302
        assertError(post("/api/trade/requests/" + tradeId + "/confirm", null, f.a()),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/trade/requests/" + tradeId + "/reject", null, f.a()),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/trade/requests/" + tradeId + "/confirm", null, outsider),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 对方确认后：不能再确认（40902），也不能再拒绝（40902）
        assertThat(post("/api/trade/requests/" + tradeId + "/confirm", null, f.b()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertError(post("/api/trade/requests/" + tradeId + "/confirm", null, f.b()),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertError(post("/api/trade/requests/" + tradeId + "/reject", null, f.b()),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertThat(heldQuantityOf(bId, itemX)).isEqualTo(1);
    }

    // ==================== 待确认列表：方向 + 只看 PENDING ====================

    @Test
    void requestsListRespectsDirectionAndPendingOnly() {
        Fixture f = fixture("lists");
        String aId = userIdOf(f.aLogin());
        String bId = userIdOf(f.bLogin());
        String itemX = createItem(f.admin(), goodsBody("P2P 列表X-", 1));
        String itemY = createItem(f.admin(), goodsBody("P2P 列表Y-", 1));
        grant(f.admin(), aId, itemX, 1);
        grant(f.admin(), bId, itemY, 1);

        String aToB = data(createTrade(f.a(), bId, List.of(itemLine(itemX, 1)), List.of()))
                .get("tradeId").toString();
        String bToA = data(createTrade(f.b(), aId, List.of(itemLine(itemY, 1)), List.of()))
                .get("tradeId").toString();

        // 默认 incoming：只看到「别人发给我的」
        List<Map<String, Object>> aIncoming = requestList(f.a(), null);
        assertThat(aIncoming.stream().map(row -> row.get("tradeId")))
                .as("A 的 incoming 只有 B 发来的").contains(bToA).doesNotContain(aToB);
        // outgoing：只看到「我发出去的」
        assertThat(requestList(f.a(), "outgoing").stream().map(row -> row.get("tradeId")))
                .contains(aToB).doesNotContain(bToA);
        // 非法 direction → 40000
        assertError(get("/api/trade/requests?direction=sideways", f.a()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 确认掉一笔后，它不再出现在 outgoing / incoming 里
        assertThat(post("/api/trade/requests/" + bToA + "/confirm", null, f.a()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(requestList(f.a(), null).stream().map(row -> row.get("tradeId")))
                .doesNotContain(bToA);
        assertThat(requestList(f.a(), "outgoing").stream().map(row -> row.get("tradeId")))
                .contains(aToB);
        assertThat(tradeCountInvolving(aId)).as("A 参与两笔（一笔发起、一笔被发起）").isEqualTo(2);
    }

    // ==================== 交易记录：双方可见、含明细 ====================

    @Test
    void tradesListVisibleToBothParticipantsWithDetails() {
        Fixture f = fixture("records");
        String aId = userIdOf(f.aLogin());
        String bId = userIdOf(f.bLogin());
        String itemX = createItem(f.admin(), goodsBody("P2P 记录X-", 1));
        String itemY = createItem(f.admin(), goodsBody("P2P 记录Y-", 1));
        grant(f.admin(), aId, itemX, 1);
        grant(f.admin(), bId, itemY, 1);

        String tradeId = data(createTrade(f.a(), bId,
                List.of(itemLine(itemX, 1)), List.of(itemLine(itemY, 1)))).get("tradeId").toString();
        post("/api/trade/requests/" + tradeId + "/confirm", null, f.b());

        // 双方都能看到同一笔记录，且带明细 / 状态
        for (String token : List.of(f.a(), f.b())) {
            List<Map<String, Object>> trades = dataList(get("/api/trades", token));
            Map<String, Object> seen = trades.stream()
                    .filter(row -> tradeId.equals(row.get("tradeId"))).findFirst()
                    .orElseThrow(() -> new AssertionError("交易记录里没有这笔：" + trades));
            assertThat(seen.get("status")).isEqualTo("COMPLETED");
            assertThat(seen.get("tradeType")).isEqualTo("P2P");
            assertThat(rowsOf(seen)).as("记录含明细").hasSize(2);
        }
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_trade_detail where trade_id = ?", Integer.class, tradeId))
                .isEqualTo(2);
    }

    // ==================== 辅助 ====================

    /** 一套账号：管理员 + 同组两个玩家。 */
    private record Fixture(String admin, String groupId, String a, String aLogin, String b, String bLogin) {
    }

    private Fixture fixture(String tag) {
        String admin = createUserAndLogin("it_tp_admin_" + suffix, Roles.ADMIN);
        String groupId = createShopGroup(admin, "it_tp_g_" + tag + "_" + suffix);
        String aLogin = "it_tp_a_" + tag + "_" + suffix;
        String a = createUserWithGroup(aLogin, Roles.PLAYER, groupId);
        String bLogin = "it_tp_b_" + tag + "_" + suffix;
        String b = createUserWithGroup(bLogin, Roles.PLAYER, groupId);
        return new Fixture(admin, groupId, a, aLogin, b, bLogin);
    }

    /** 造一个**可指定分组**的账号并登录（`groupId = null` = 无组；走服务层造数据）。 */
    private String createUserWithGroup(String loginName, String userType, String groupId) {
        userService.createUser(loginName, DEFAULT_PASSWORD, loginName, userType, groupId);
        return login(loginName, DEFAULT_PASSWORD);
    }

    private String userIdOf(String loginName) {
        return jdbc.queryForObject(
                "select user_id from public.t_user where login_name = ?", String.class, loginName);
    }

    private Map<String, Object> goodsBody(String namePrefix, int volume) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", namePrefix + suffix);
        // 可堆叠商品：发放 / 交易按数量扣加需要多件；不可堆叠物品的发放数量恒 1（§31.4）
        body.put("itemType", "CONSUMABLE");
        body.put("volume", volume);
        body.put("stackable", 1);
        return body;
    }

    private String createItem(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/items", body, admin);
        assertThat(resp.getStatusCode()).as("建物品应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("itemId").toString();
    }

    private Map<String, Object> itemLine(String itemId, int quantity) {
        Map<String, Object> line = new HashMap<>();
        line.put("itemId", itemId);
        line.put("quantity", quantity);
        return line;
    }

    private ResponseEntity<Map> createTrade(String token, String counterpartyUserId,
                                            List<Map<String, Object>> give,
                                            List<Map<String, Object>> receive) {
        Map<String, Object> body = new HashMap<>();
        body.put("counterpartyUserId", counterpartyUserId);
        body.put("give", give);
        body.put("receive", receive);
        return post("/api/trade/requests", body, token);
    }

    private List<Map<String, Object>> requestList(String token, String direction) {
        String path = direction == null
                ? "/api/trade/requests"
                : "/api/trade/requests?direction=" + direction;
        ResponseEntity<Map> resp = get(path, token);
        assertThat(resp.getStatusCode()).as("待确认列表应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return dataList(resp);
    }

    private void grant(String admin, String playerId, String itemId, int quantity) {
        ResponseEntity<Map> resp = post("/api/warehouse/" + playerId + "/items",
                Map.of("itemId", itemId, "quantity", quantity), admin);
        assertThat(resp.getStatusCode()).as("发放应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> rowsOf(Map<String, Object> trade) {
        return (List<Map<String, Object>>) trade.get("details");
    }

    private Map<String, Object> detailOf(Map<String, Object> trade, String direction) {
        return rowsOf(trade).stream()
                .filter(row -> direction.equals(row.get("direction")))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "交易响应里没有 direction=" + direction + " 的明细：" + trade));
    }

    private String tradeStatus(String tradeId) {
        return jdbc.queryForObject(
                "select status from public.t_trade where trade_id = ?", String.class, tradeId);
    }

    private int tradeCount(String initiatorUserId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_trade where initiator_user_id = ?",
                Integer.class, initiatorUserId);
    }

    /** 某玩家**参与**（发起或被发起）的交易总数。 */
    private int tradeCountInvolving(String userId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_trade "
                        + "where initiator_user_id = ? or counterparty_user_id = ?",
                Integer.class, userId, userId);
    }

    /** 某玩家仓库里该物品的 HELD 数量。 */
    private int heldQuantityOf(String userId, String itemId) {
        return jdbc.queryForObject(
                "select coalesce(sum(wi.quantity), 0) from public.t_warehouse_item wi "
                        + "join public.t_warehouse w on w.warehouse_id = wi.warehouse_id "
                        + "where w.user_id = ? and wi.item_id = ? and wi.status = 'HELD'",
                Integer.class, userId, itemId);
    }

    private int warehouseHeldQuantity(String itemId) {
        return jdbc.queryForObject(
                "select coalesce(sum(quantity), 0) from public.t_warehouse_item "
                        + "where item_id = ? and status = 'HELD'",
                Integer.class, itemId);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("错误状态码：%s", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码：%s", resp.getBody()).isEqualTo(code.code());
    }
}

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
 * 购买 / 出售的端到端测试（契约 §32.4 第 4–5 行、§32.5 判序、§32.9 判据）。
 *
 * | 判据（§32.5 / §32.9） | 用例 |
 * |---|---|
 * | 购买：按本组最低价扣货币、物品入仓库、写 COMPLETED/BUY + 明细（OUT 货币 / IN 物品） | {@link #buyDeductsLowestPriceCurrencyAndDeliversItem()} |
 * | 购买货币不足 → `40927`，仓库与记录都不动 | {@link #buyRejectsWhenCurrencyInsufficient()} |
 * | 购买入库体积超容量 → `40017`，仓库与记录都不动 | {@link #buyRejectsWhenWarehouseCapacityInsufficient()} |
 * | 未定价 → `40000`「该物品未定价」 | {@link #buyRejectsUnpricedItem()} |
 * | `quantity` 必填且 ≥ 1 → `40000` | {@link #buyRejectsInvalidQuantity()} |
 * | 出售：回收价 = floor(最低价 / 2)、物品扣、货币入仓、明细（OUT 物品 / IN 货币） | {@link #sellConvertsItemToFloorHalfPriceCurrency()} |
 * | 出售奇数价向下取整 | {@link #sellUsesFloorWhenPriceIsOdd()} |
 * | 回收价为 0 → `40000` | {@link #sellRejectsWhenRecyclePriceIsZero()} |
 * | 出售物品不足 → `40928` | {@link #sellRejectsWhenItemInsufficient()} |
 * | 非 PLAYER 调用 → `40300` | {@link #nonPlayerCannotBuyOrSell()} |
 * | 同组多家店 → 取最低价成交 | {@link #buyPaysLowestPriceAcrossGroupShops()} |
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离；账号走服务层造（带分组），价格走店家接口，
 * 货币 / 物品走管理员接口——断言既看接口响应，也直查 `T_TRADE` / `T_TRADE_DETAIL` / `T_WAREHOUSE_ITEM`。
 */
class TradeBuySellFlowTest extends AbstractApiTest {

    // ==================== 购买：成功（最低价 + 扣币 + 入仓 + 记录） ====================

    @Test
    void buyDeductsLowestPriceCurrencyAndDeliversItem() {
        Fixture f = fixture("buyok");
        String currency = createCurrency(f.admin(), "TB 币-");
        String goods = createGoods(f.admin(), "TB 货-", 1);
        String shopId = userIdOf(f.shopLogin());
        setPrice(f.shop(), shopId, goods, currency, 10);
        String playerId = userIdOf(f.playerLogin());
        grant(f.admin(), playerId, currency, 100);

        ResponseEntity<Map> resp = buy(f.player(), goods, 3, currency);
        assertThat(resp.getStatusCode()).as("购买应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> trade = data(resp);
        assertThat(trade.get("tradeType")).isEqualTo("BUY");
        assertThat(trade.get("status")).isEqualTo("COMPLETED");
        assertThat(trade.get("initiatorUserId")).isEqualTo(playerId);
        assertThat(trade.get("counterpartyUserId")).as("购买 = 系统方，counterparty 为空").isNull();
        assertThat(detailOf(trade, "OUT").get("itemId")).as("OUT 是付出的货币").isEqualTo(currency);
        assertThat(detailOf(trade, "OUT").get("quantity")).isEqualTo(30);
        assertThat(detailOf(trade, "IN").get("itemId")).isEqualTo(goods);
        assertThat(detailOf(trade, "IN").get("quantity")).isEqualTo(3);
        assertThat(detailOf(trade, "IN").get("itemName")).isEqualTo("TB 货-" + suffix);

        // 仓库双源：货币 100 − 30 = 70；物品 +3
        assertThat(warehouseHeldQuantity(currency)).as("购买付出 30 货币").isEqualTo(70);
        assertThat(warehouseHeldQuantity(goods)).as("购买收到 3 件物品").isEqualTo(3);
        assertThat(warehouseUsedVolume(f.player())).as("物品体积 1 × 3").isEqualTo(3);

        // 记录双源：主记录 COMPLETED/BUY、明细两行方向正确
        String tradeId = trade.get("tradeId").toString();
        assertThat(jdbc.queryForObject(
                "select status from public.t_trade where trade_id = ?", String.class, tradeId))
                .isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject(
                "select trade_type from public.t_trade where trade_id = ?", String.class, tradeId))
                .isEqualTo("BUY");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_trade_detail where trade_id = ?", Integer.class, tradeId))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "select quantity from public.t_trade_detail where trade_id = ? and direction = 'OUT'",
                Integer.class, tradeId)).isEqualTo(30);
    }

    // ==================== 购买：货币不足 40927 ====================

    @Test
    void buyRejectsWhenCurrencyInsufficient() {
        Fixture f = fixture("buyno");
        String currency = createCurrency(f.admin(), "TB 少币-");
        String goods = createGoods(f.admin(), "TB 少币货-", 1);
        setPrice(f.shop(), userIdOf(f.shopLogin()), goods, currency, 10);
        String playerId = userIdOf(f.playerLogin());
        grant(f.admin(), playerId, currency, 15);

        // 需要 10 × 2 = 20 > 15 → 40927；仓库与交易记录都不动
        assertError(buy(f.player(), goods, 2, currency),
                HttpStatus.CONFLICT, ErrorCode.TRADE_CURRENCY_INSUFFICIENT);
        assertThat(warehouseHeldQuantity(currency)).as("失败不扣币").isEqualTo(15);
        assertThat(warehouseHeldQuantity(goods)).as("失败不入货").isZero();
        assertThat(tradeCount(playerId)).isZero();
    }

    // ==================== 购买：容量不足 40017 ====================

    @Test
    void buyRejectsWhenWarehouseCapacityInsufficient() {
        Fixture f = fixture("buycap");
        String currency = createCurrency(f.admin(), "TB 容币-");
        // 单件体积 60，仓库默认容量 100 → 买 2 件 = 120 > 100
        String goods = createGoods(f.admin(), "TB 大货-", 60);
        setPrice(f.shop(), userIdOf(f.shopLogin()), goods, currency, 1);
        String playerId = userIdOf(f.playerLogin());
        grant(f.admin(), playerId, currency, 100);

        assertError(buy(f.player(), goods, 2, currency),
                HttpStatus.BAD_REQUEST, ErrorCode.WAREHOUSE_CAPACITY_EXCEEDED);
        assertThat(warehouseHeldQuantity(currency)).as("容量拒绝时货币不扣").isEqualTo(100);
        assertThat(warehouseHeldQuantity(goods)).isZero();
        assertThat(tradeCount(playerId)).isZero();
    }

    // ==================== 购买：未定价 40000 ====================

    @Test
    void buyRejectsUnpricedItem() {
        Fixture f = fixture("buynotp");
        String currency = createCurrency(f.admin(), "TB 未定价币-");
        String goods = createGoods(f.admin(), "TB 未定价货-", 1);
        String playerId = userIdOf(f.playerLogin());
        grant(f.admin(), playerId, currency, 100);
        // 不调 setPrice：本组没有任何价

        ResponseEntity<Map> resp = buy(f.player(), goods, 1, currency);
        assertError(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(resp.getBody().get("message").toString()).contains("该物品未定价");
        assertThat(tradeCount(playerId)).isZero();
        assertThat(warehouseHeldQuantity(currency)).isEqualTo(100);
    }

    // ==================== 购买：数量非法 40000 ====================

    @Test
    void buyRejectsInvalidQuantity() {
        Fixture f = fixture("buyqty");
        String currency = createCurrency(f.admin(), "TB 数量币-");
        String goods = createGoods(f.admin(), "TB 数量货-", 1);
        setPrice(f.shop(), userIdOf(f.shopLogin()), goods, currency, 1);
        String playerId = userIdOf(f.playerLogin());
        grant(f.admin(), playerId, currency, 100);

        assertError(buy(f.player(), goods, 0, currency),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // quantity 缺省不按 1 读（契约 §32.5 判序 ④ 要求 ≥ 1）
        assertError(buy(f.player(), goods, null, currency),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(tradeCount(playerId)).isZero();
    }

    // ==================== 出售：成功（floor 50% + 扣物 + 加币） ====================

    @Test
    void sellConvertsItemToFloorHalfPriceCurrency() {
        Fixture f = fixture("sellok");
        String currency = createCurrency(f.admin(), "TB 售币-");
        String goods = createGoods(f.admin(), "TB 售货-", 1);
        setPrice(f.shop(), userIdOf(f.shopLogin()), goods, currency, 10);
        String playerId = userIdOf(f.playerLogin());
        grant(f.admin(), playerId, goods, 5);

        ResponseEntity<Map> resp = sell(f.player(), goods, 3, currency);
        assertThat(resp.getStatusCode()).as("出售应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> trade = data(resp);
        assertThat(trade.get("tradeType")).isEqualTo("SELL");
        assertThat(trade.get("status")).isEqualTo("COMPLETED");
        assertThat(trade.get("counterpartyUserId")).isNull();
        // 回收价 = floor(10 / 2) = 5 → 3 件 = 15
        assertThat(detailOf(trade, "OUT").get("itemId")).as("OUT 是付出的物品").isEqualTo(goods);
        assertThat(detailOf(trade, "OUT").get("quantity")).isEqualTo(3);
        assertThat(detailOf(trade, "IN").get("itemId")).isEqualTo(currency);
        assertThat(detailOf(trade, "IN").get("quantity")).isEqualTo(15);

        assertThat(warehouseHeldQuantity(goods)).as("出售扣掉 3 件").isEqualTo(2);
        assertThat(warehouseHeldQuantity(currency)).as("回收 5 × 3 = 15 货币").isEqualTo(15);
        String tradeId = trade.get("tradeId").toString();
        assertThat(jdbc.queryForObject(
                "select trade_type from public.t_trade where trade_id = ?", String.class, tradeId))
                .isEqualTo("SELL");
        assertThat(tradeCount(playerId)).isEqualTo(1);
    }

    // ==================== 出售：奇数价向下取整 ====================

    @Test
    void sellUsesFloorWhenPriceIsOdd() {
        Fixture f = fixture("sellfloor");
        String currency = createCurrency(f.admin(), "TB 奇数币-");
        String goods = createGoods(f.admin(), "TB 奇数货-", 1);
        // floor(11 / 2) = 5（不是 5.5、不是 6）
        setPrice(f.shop(), userIdOf(f.shopLogin()), goods, currency, 11);
        String playerId = userIdOf(f.playerLogin());
        grant(f.admin(), playerId, goods, 2);

        Map<String, Object> trade = data(sell(f.player(), goods, 2, currency));
        assertThat(detailOf(trade, "IN").get("quantity")).as("floor(11/2) × 2 = 10").isEqualTo(10);
        assertThat(warehouseHeldQuantity(currency)).isEqualTo(10);
        assertThat(warehouseHeldQuantity(goods)).isZero();
        String tradeId = trade.get("tradeId").toString();
        assertThat(jdbc.queryForObject(
                "select quantity from public.t_trade_detail where trade_id = ? and direction = 'IN'",
                Integer.class, tradeId)).isEqualTo(10);
    }

    // ==================== 出售：回收价为 0 → 40000 ====================

    @Test
    void sellRejectsWhenRecyclePriceIsZero() {
        Fixture f = fixture("sellzero");
        String currency = createCurrency(f.admin(), "TB 零价币-");
        String goods = createGoods(f.admin(), "TB 零价货-", 1);
        // floor(1 / 2) = 0 → 不能卖
        setPrice(f.shop(), userIdOf(f.shopLogin()), goods, currency, 1);
        String playerId = userIdOf(f.playerLogin());
        grant(f.admin(), playerId, goods, 2);

        ResponseEntity<Map> resp = sell(f.player(), goods, 1, currency);
        assertError(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(resp.getBody().get("message").toString()).contains("回收价为 0");
        assertThat(warehouseHeldQuantity(goods)).as("失败不扣物品").isEqualTo(2);
        assertThat(warehouseHeldQuantity(currency)).isZero();
        assertThat(tradeCount(playerId)).isZero();
    }

    // ==================== 出售：物品不足 40928 ====================

    @Test
    void sellRejectsWhenItemInsufficient() {
        Fixture f = fixture("sellno");
        String currency = createCurrency(f.admin(), "TB 缺货币-");
        String goods = createGoods(f.admin(), "TB 缺货-", 1);
        setPrice(f.shop(), userIdOf(f.shopLogin()), goods, currency, 10);
        String playerId = userIdOf(f.playerLogin());
        grant(f.admin(), playerId, goods, 1);

        assertError(sell(f.player(), goods, 2, currency),
                HttpStatus.CONFLICT, ErrorCode.TRADE_ITEM_INSUFFICIENT);
        assertThat(warehouseHeldQuantity(goods)).as("失败不扣物品").isEqualTo(1);
        assertThat(warehouseHeldQuantity(currency)).isZero();
        assertThat(tradeCount(playerId)).isZero();
    }

    // ==================== 权限：非 PLAYER 40300 ====================

    @Test
    void nonPlayerCannotBuyOrSell() {
        Fixture f = fixture("perm");
        String currency = createCurrency(f.admin(), "TB 权限币-");
        String goods = createGoods(f.admin(), "TB 权限货-", 1);
        setPrice(f.shop(), userIdOf(f.shopLogin()), goods, currency, 10);

        // 店家调购买 / 出售 → 40300（§32.3 仅 PLAYER）
        assertError(buy(f.shop(), goods, 1, currency), HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertError(sell(f.shop(), goods, 1, currency), HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
    }

    // ==================== 购买：同组多店取最低价 ====================

    @Test
    void buyPaysLowestPriceAcrossGroupShops() {
        Fixture f = fixture("lowest");
        String secondShopLogin = "it_tb_shop2_" + suffix;
        String secondShop = createUserWithGroup(secondShopLogin, Roles.SHOP, f.groupId());
        String currency = createCurrency(f.admin(), "TB 低价币-");
        String goods = createGoods(f.admin(), "TB 低价货-", 1);
        // 同组两家店：12 与 7 → 成交价取 7
        setPrice(f.shop(), userIdOf(f.shopLogin()), goods, currency, 12);
        setPrice(secondShop, userIdOf(secondShopLogin), goods, currency, 7);
        String playerId = userIdOf(f.playerLogin());
        grant(f.admin(), playerId, currency, 100);

        Map<String, Object> trade = data(buy(f.player(), goods, 2, currency));
        assertThat(detailOf(trade, "OUT").get("quantity")).as("按最低价 7 × 2 付款").isEqualTo(14);
        assertThat(warehouseHeldQuantity(currency)).isEqualTo(86);
        assertThat(warehouseHeldQuantity(goods)).isEqualTo(2);
    }

    // ==================== 辅助 ====================

    /** 一套账号：管理员 / 店家 / 玩家（店家与玩家同组，价格可见）。 */
    private record Fixture(String admin, String shop, String shopLogin, String player, String playerLogin,
                           String groupId) {
    }

    private Fixture fixture(String tag) {
        String admin = createUserAndLogin("it_tb_admin_" + suffix, Roles.ADMIN);
        String groupId = createShopGroup(admin, "it_tb_g_" + tag + "_" + suffix);
        String shopLogin = "it_tb_shop_" + tag + "_" + suffix;
        String shop = createUserWithGroup(shopLogin, Roles.SHOP, groupId);
        String playerLogin = "it_tb_ply_" + tag + "_" + suffix;
        String player = createUserWithGroup(playerLogin, Roles.PLAYER, groupId);
        return new Fixture(admin, shop, shopLogin, player, playerLogin, groupId);
    }

    /** 造一个**带分组**的账号并登录（走服务层造数据，不属于本批被测端点）。 */
    private String createUserWithGroup(String loginName, String userType, String groupId) {
        userService.createUser(loginName, DEFAULT_PASSWORD, loginName, userType, groupId);
        return login(loginName, DEFAULT_PASSWORD);
    }

    private String userIdOf(String loginName) {
        return jdbc.queryForObject(
                "select user_id from public.t_user where login_name = ?", String.class, loginName);
    }

    /** 货币物品：`CURRENCY` + 体积 0 + 可堆叠 + `isCurrency = 1`（应用层校验第 47 条）。 */
    private Map<String, Object> currencyBody(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "CURRENCY");
        body.put("volume", 0);
        body.put("stackable", 1);
        body.put("isCurrency", 1);
        return body;
    }

    private Map<String, Object> goodsBody(String name, int volume) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        // 可堆叠商品：交易 / 发放按数量扣加需要多件；不可堆叠物品的发放数量恒 1（§31.4）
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

    private String createCurrency(String admin, String namePrefix) {
        return createItem(admin, currencyBody(namePrefix + suffix));
    }

    private String createGoods(String admin, String namePrefix, int volume) {
        return createItem(admin, goodsBody(namePrefix + suffix, volume));
    }

    private void setPrice(String shopToken, String shopId, String itemId, String currencyItemId, int price) {
        ResponseEntity<Map> resp = put(
                "/api/shop/" + shopId + "/prices/" + itemId + "/" + currencyItemId,
                Map.of("price", price), shopToken);
        assertThat(resp.getStatusCode()).as("定价应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private void grant(String admin, String playerId, String itemId, int quantity) {
        ResponseEntity<Map> resp = post("/api/warehouse/" + playerId + "/items",
                Map.of("itemId", itemId, "quantity", quantity), admin);
        assertThat(resp.getStatusCode()).as("发放应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<Map> buy(String token, String itemId, Integer quantity, String currencyItemId) {
        return post("/api/trade/buy", buySellBody(itemId, quantity, currencyItemId), token);
    }

    private ResponseEntity<Map> sell(String token, String itemId, Integer quantity, String currencyItemId) {
        return post("/api/trade/sell", buySellBody(itemId, quantity, currencyItemId), token);
    }

    private Map<String, Object> buySellBody(String itemId, Integer quantity, String currencyItemId) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemId", itemId);
        if (quantity != null) {
            body.put("quantity", quantity);
        }
        body.put("currencyItemId", currencyItemId);
        return body;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> detailOf(Map<String, Object> trade, String direction) {
        List<Map<String, Object>> details = (List<Map<String, Object>>) trade.get("details");
        return details.stream()
                .filter(row -> direction.equals(row.get("direction")))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "交易响应里没有 direction=" + direction + " 的明细：" + details));
    }

    private int tradeCount(String initiatorUserId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_trade where initiator_user_id = ?",
                Integer.class, initiatorUserId);
    }

    /** 仓库里该物品 HELD 行的数量合计。 */
    private int warehouseHeldQuantity(String itemId) {
        return jdbc.queryForObject(
                "select coalesce(sum(quantity), 0) from public.t_warehouse_item "
                        + "where item_id = ? and status = 'HELD'",
                Integer.class, itemId);
    }

    private long warehouseUsedVolume(String playerToken) {
        ResponseEntity<Map> resp = get("/api/warehouse", playerToken);
        assertThat(resp.getStatusCode()).as("查仓库应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Number used = (Number) data(resp).get("usedVolume");
        return used == null ? 0L : used.longValue();
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("错误状态码：%s", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码：%s", resp.getBody()).isEqualTo(code.code());
    }
}

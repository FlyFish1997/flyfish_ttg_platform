package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.trade.ItemPriceService;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 价格表与玩家商店的端到端测试（批次 25 / D41，契约 §32.2–§32.4、§32.7 校验 47 / 48）。
 *
 * 覆盖（与 task-12 的验收项一一对应）：
 *
 * | 判据 | 用例 |
 * |---|---|
 * | 店家设价 / 改价 upsert（同一对只有一行） | {@link #shopUpsertsOwnPriceAndSeesItInList()} |
 * | `price` 1..999999 边界与缺省 → `40000` | {@link #priceRangeIsValidated()} |
 * | 店家只能维护自己的价（`40302`）/ 管理员任意 SHOP（`40000` / `40400`） | {@link #shopCanOnlyMaintainOwnPrices()} |
 * | 玩家商店按本组取**最低价**、跨组不可见、NULL 组为空 | {@link #playerCatalogShowsGroupLowestPrice()} |
 * | 商店只含启用物品 / 启用货币、无价不出现 | {@link #catalogExcludesDisabledAndUnpricedItems()} |
 * | 冻结签名 `lowestPriceForPlayer` 的口径（含组停用 → empty） | {@link #lowestPriceForPlayerUsesPlayerGroup()} |
 * | 定价要求物品 / 货币存在且启用、货币 `is_currency = 1` | {@link #priceRequiresEnabledItemAndCurrencyItem()} |
 * | 端点角色分工：玩家商店仅 PLAYER，店家 / 管理员端点非其角色 `40300` | {@link #shopEndpointsAreRoleSeparated()} |
 *
 * 断言都能区分「成功」与「没生效」：每个成功用例回查 `T_ITEM_PRICE`；每个失败用例断言库里没有新行
 * （或原值未变）。数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）。
 */
class ItemPriceFlowTest extends AbstractApiTest {

    @Autowired
    private ItemPriceService itemPriceService;

    // ==================== 设价 / 改价 / 列表 ====================

    @Test
    void shopUpsertsOwnPriceAndSeesItInList() {
        String admin = adminToken();
        String group = createShopGroup(admin, "价格组A-" + suffix);
        UserRef shop = createShop("it_ip_shop_" + suffix, group);
        String item = createItem(admin, weaponBody("价格商品-" + suffix, 1));
        String gold = createItem(admin, currencyBody("价格金币-" + suffix));

        // 首次设价 → 新行
        Map<String, Object> first = putPriceOk(shop.token(), shop.userId(), item, gold, 10);
        String priceId = first.get("priceId").toString();
        assertThat(first.get("price")).isEqualTo(10);
        assertThat(first.get("itemId")).isEqualTo(item);
        assertThat(first.get("currencyItemId")).isEqualTo(gold);
        assertThat(first.get("itemName")).isEqualTo("价格商品-" + suffix);
        assertThat(first.get("currencyName")).isEqualTo("价格金币-" + suffix);
        assertThat(priceInDb(shop.userId(), item, gold)).isEqualTo(10);

        // 第二次设价 → upsert 同一行（priceId 不变、库里仍 1 行、值已改）
        Map<String, Object> second = putPriceOk(shop.token(), shop.userId(), item, gold, 25);
        assertThat(second.get("priceId")).as("改价不新建行").isEqualTo(priceId);
        assertThat(second.get("price")).isEqualTo(25);
        assertThat(priceRowCount(shop.userId(), item, gold)).isEqualTo(1);
        assertThat(priceInDb(shop.userId(), item, gold)).isEqualTo(25);

        // 店家价格列表：一行、名字与价格都在
        List<Map<String, Object>> rows = dataList(listShopPrices(shop.token(), shop.userId()));
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("priceId")).isEqualTo(priceId);
        assertThat(rows.get(0).get("price")).isEqualTo(25);
        assertThat(rows.get(0).get("itemName")).isEqualTo("价格商品-" + suffix);
        assertThat(rows.get(0).get("currencyName")).isEqualTo("价格金币-" + suffix);
    }

    @Test
    void priceRangeIsValidated() {
        String admin = adminToken();
        String group = createShopGroup(admin, "价格组B-" + suffix);
        UserRef shop = createShop("it_ip_range_" + suffix, group);
        String item = createItem(admin, weaponBody("边界商品-" + suffix, 1));
        String gold = createItem(admin, currencyBody("边界金币-" + suffix));

        // 缺 price / 0 / 负 / 超上限 → 40000，且一行都没落
        assertError(putPrice(shop.token(), shop.userId(), item, gold, null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(putPrice(shop.token(), shop.userId(), item, gold, 0),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(putPrice(shop.token(), shop.userId(), item, gold, -1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(putPrice(shop.token(), shop.userId(), item, gold, 1_000_000),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertThat(priceRowCount(shop.userId(), item, gold)).isZero();

        // 边界值 1 与 999999 都合法
        assertThat(putPriceOk(shop.token(), shop.userId(), item, gold, 1).get("price")).isEqualTo(1);
        assertThat(putPriceOk(shop.token(), shop.userId(), item, gold, 999_999).get("price"))
                .isEqualTo(999_999);
        assertThat(priceInDb(shop.userId(), item, gold)).isEqualTo(999_999);
    }

    @Test
    void shopCanOnlyMaintainOwnPrices() {
        String admin = adminToken();
        String group = createShopGroup(admin, "价格组C-" + suffix);
        UserRef shopA = createShop("it_ip_shopa_" + suffix, group);
        UserRef shopB = createShop("it_ip_shopb_" + suffix, group);
        UserRef player = createPlayer("it_ip_ownerplayer_" + suffix, group);
        String item = createItem(admin, weaponBody("归属商品-" + suffix, 1));
        String gold = createItem(admin, currencyBody("归属金币-" + suffix));

        putPriceOk(shopA.token(), shopA.userId(), item, gold, 10);
        putPriceOk(shopB.token(), shopB.userId(), item, gold, 20);

        // 店家看 / 改别人的店 → 40302（不暴露对方有没有价格表）
        assertError(get("/api/shop/" + shopB.userId() + "/prices", shopA.token()),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER.code());
        assertError(putPrice(shopA.token(), shopB.userId(), item, gold, 5),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER.code());
        assertThat(priceInDb(shopB.userId(), item, gold)).as("40302 不得改库").isEqualTo(20);

        // 管理员：可以看 / 改任意 SHOP 的价
        assertThat(dataList(get("/api/shop/" + shopB.userId() + "/prices", admin))).hasSize(1);
        assertThat(putPriceOk(admin, shopB.userId(), item, gold, 30).get("price")).isEqualTo(30);
        assertThat(priceInDb(shopB.userId(), item, gold)).isEqualTo(30);

        // 目标不是 SHOP（玩家 / 管理员自己）→ 40000；不存在 → 40400
        assertError(get("/api/shop/" + player.userId() + "/prices", admin),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(putPrice(admin, player.userId(), item, gold, 10),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(get("/api/shop/" + adminUserId() + "/prices", admin),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(get("/api/shop/it_ip_no_such_shop_" + suffix + "/prices", admin),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND.code());
    }

    // ==================== 玩家商店（本组最低价） ====================

    @Test
    void playerCatalogShowsGroupLowestPrice() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "价格组D1-" + suffix);
        String groupB = createShopGroup(admin, "价格组D2-" + suffix);
        UserRef shopA1 = createShop("it_ip_d_shopa1_" + suffix, groupA);
        UserRef shopA2 = createShop("it_ip_d_shopa2_" + suffix, groupA);
        UserRef shopB = createShop("it_ip_d_shopb_" + suffix, groupB);
        UserRef playerA = createPlayer("it_ip_d_playera_" + suffix, groupA);
        UserRef playerB = createPlayer("it_ip_d_playerb_" + suffix, groupB);
        UserRef playerNoGroup = createPlayer("it_ip_d_playern_" + suffix, null);

        String item = createItem(admin, weaponBody("商店商品-" + suffix, 2));
        String gold = createItem(admin, currencyBody("商店金币-" + suffix));
        String silver = createItem(admin, currencyBody("商店银币-" + suffix));

        // 同组两家店：gold 10 / 7；silver 3 / 5；跨组那家店故意标 1（不该被同组玩家看到）
        putPriceOk(shopA1.token(), shopA1.userId(), item, gold, 10);
        putPriceOk(shopA2.token(), shopA2.userId(), item, gold, 7);
        putPriceOk(shopA1.token(), shopA1.userId(), item, silver, 3);
        putPriceOk(shopA2.token(), shopA2.userId(), item, silver, 5);
        putPriceOk(shopB.token(), shopB.userId(), item, gold, 1);

        // 组 A 的玩家：gold 取 7、silver 取 3；同一物品的多货币按单价升序（silver 3 在 gold 7 前）
        Map<String, Object> itemA = catalogItem(playerA.token(), item);
        assertThat(itemA.get("itemName")).isEqualTo("商店商品-" + suffix);
        assertThat(itemA.get("itemType")).isEqualTo("WEAPON");
        assertThat(itemA.get("volume")).isEqualTo(2);
        List<Map<String, Object>> pricesA = currencyPrices(itemA);
        assertThat(pricesA).hasSize(2);
        assertThat(pricesA.get(0).get("currencyItemId")).isEqualTo(silver);
        assertThat(pricesA.get(0).get("unitPrice")).isEqualTo(3);
        assertThat(pricesA.get(1).get("currencyItemId")).isEqualTo(gold);
        assertThat(pricesA.get(1).get("unitPrice")).as("本组最低价，不是别的组那家店的 1")
                .isEqualTo(7);

        // 组 B 的玩家只看到自己组（1）
        Map<String, Object> itemB = catalogItem(playerB.token(), item);
        assertThat(currencyPrices(itemB)).hasSize(1);
        assertThat(currencyPrices(itemB).get(0).get("unitPrice")).isEqualTo(1);

        // 没有组的玩家：本组最低价没有定义 → 空商店（不是报错）
        assertThat(dataList(get("/api/shop/prices", playerNoGroup.token()))).isEmpty();
    }

    @Test
    void catalogExcludesDisabledAndUnpricedItems() {
        String admin = adminToken();
        String group = createShopGroup(admin, "价格组E-" + suffix);
        UserRef shop = createShop("it_ip_e_shop_" + suffix, group);
        UserRef player = createPlayer("it_ip_e_player_" + suffix, group);

        String item = createItem(admin, weaponBody("可停用商品-" + suffix, 1));
        String gold = createItem(admin, currencyBody("可停用金币-" + suffix));
        String unpriced = createItem(admin, weaponBody("未定价商品-" + suffix, 1));

        putPriceOk(shop.token(), shop.userId(), item, gold, 9);

        // 有价时能看到
        assertThat(catalogItem(player.token(), item).get("itemId")).isEqualTo(item);
        // 未定价的物品不出现
        assertThat(catalogItemIds(player.token())).doesNotContain(unpriced);

        // 停用商品 → 从商店消失（价格行还在库里，只是读侧过滤）
        post("/api/items/" + item + "/disable", null, admin);
        assertThat(catalogItemIds(player.token())).doesNotContain(item);
        assertThat(priceRowCount(shop.userId(), item, gold)).as("价格行不因停用而删除").isEqualTo(1);

        // 重新启用 → 又出现
        post("/api/items/" + item + "/enable", null, admin);
        assertThat(catalogItemIds(player.token())).contains(item);

        // 停用货币 → 该货币的价格项消失（物品本身还有别的货币时仍在；这里只有一种货币，故整项消失）
        post("/api/items/" + gold + "/disable", null, admin);
        assertThat(catalogItemIds(player.token())).doesNotContain(item);
        post("/api/items/" + gold + "/enable", null, admin);
        assertThat(catalogItemIds(player.token())).contains(item);
    }

    @Test
    void lowestPriceForPlayerUsesPlayerGroup() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "价格组F1-" + suffix);
        String groupB = createShopGroup(admin, "价格组F2-" + suffix);
        UserRef shopA = createShop("it_ip_f_shopa_" + suffix, groupA);
        UserRef shopB = createShop("it_ip_f_shopb_" + suffix, groupB);
        UserRef playerA = createPlayer("it_ip_f_playera_" + suffix, groupA);
        UserRef playerB = createPlayer("it_ip_f_playerb_" + suffix, groupB);
        UserRef playerNoGroup = createPlayer("it_ip_f_playern_" + suffix, null);

        String item = createItem(admin, weaponBody("签名商品-" + suffix, 1));
        String gold = createItem(admin, currencyBody("签名金币-" + suffix));
        String otherCurrency = createItem(admin, currencyBody("签名银币-" + suffix));

        putPriceOk(shopA.token(), shopA.userId(), item, gold, 12);
        putPriceOk(shopB.token(), shopB.userId(), item, gold, 4);

        // 冻结签名的语义：本组最低价；无价 empty；无组 empty
        Optional<Integer> priceA = itemPriceService.lowestPriceForPlayer(playerA.userId(), item, gold);
        assertThat(priceA).as("组 A 只看到自己组店家的 12").contains(12);
        assertThat(itemPriceService.lowestPriceForPlayer(playerB.userId(), item, gold))
                .contains(4);
        assertThat(itemPriceService.lowestPriceForPlayer(playerA.userId(), item, otherCurrency))
                .as("没有这个货币的价 → empty").isEmpty();
        assertThat(itemPriceService.lowestPriceForPlayer(playerNoGroup.userId(), item, gold))
                .as("没有组的玩家 → empty").isEmpty();

        // 组停用 → 本组不可买：签名返回 empty（不是 40902；交易侧会按「未定价」40000 报）
        post("/api/admin/shop-groups/" + groupA + "/disable", null, admin);
        assertThat(itemPriceService.lowestPriceForPlayer(playerA.userId(), item, gold))
                .as("组停用后本组最低价没有定义").isEmpty();
        assertThat(dataList(get("/api/shop/prices", playerA.token())))
                .as("商店同样为空").isEmpty();
    }

    // ==================== D46-①：停用店家 / 停用组不计入最低价 ====================

    /**
     * 批次 26 D46-①（契约 §33.6）：**停用店家 / 停用组的价格不计入最低价**。
     *
     * 实现（`ItemPriceService.activeShopIdsOfPlayer`）本来就只取「本组 + 状态正常」的店家、
     * 且组必须启用；本批把它变成自动化判据。两层否定各打一次，且都断言**价格行仍留在库里**——
     * 证明是「读侧过滤」而不是「停用时删了价」。
     */
    @Test
    void disabledShopAndDisabledGroupAreExcludedFromLowestPrice() {
        String admin = adminToken();
        String group = createShopGroup(admin, "价格组I-" + suffix);
        UserRef shopActive = createShop("it_ip_i_active_" + suffix, group);
        UserRef shopDisabled = createShop("it_ip_i_disabled_" + suffix, group);
        UserRef player = createPlayer("it_ip_i_player_" + suffix, group);
        String item = createItem(admin, weaponBody("停用店家商品-" + suffix, 1));
        String gold = createItem(admin, currencyBody("停用店家金币-" + suffix));

        putPriceOk(shopActive.token(), shopActive.userId(), item, gold, 9);
        putPriceOk(shopDisabled.token(), shopDisabled.userId(), item, gold, 3);

        // 两家店都正常时：更便宜的 3 生效
        assertThat(itemPriceService.lowestPriceForPlayer(player.userId(), item, gold)).contains(3);
        assertThat(currencyPrices(catalogItem(player.token(), item)).get(0).get("unitPrice"))
                .isEqualTo(3);

        // 停用更便宜的那家店 → 它不再计入（最低价变 9），但价格行还在库里
        post("/api/admin/users/" + shopDisabled.userId() + "/disable", null, admin);
        assertThat(itemPriceService.lowestPriceForPlayer(player.userId(), item, gold))
                .as("停用的店家不计入最低价").contains(9);
        assertThat(currencyPrices(catalogItem(player.token(), item)).get(0).get("unitPrice"))
                .isEqualTo(9);
        assertThat(priceRowCount(shopDisabled.userId(), item, gold))
                .as("店家停用不是删价格行（读侧过滤）").isEqualTo(1);

        // 组停用 → 本组没有任何可买项：商店空、签名 empty
        post("/api/admin/shop-groups/" + group + "/disable", null, admin);
        assertThat(dataList(get("/api/shop/prices", player.token())))
                .as("组停用后商店为空").isEmpty();
        assertThat(itemPriceService.lowestPriceForPlayer(player.userId(), item, gold))
                .as("组停用后最低价没有定义").isEmpty();
        assertThat(priceRowCount(shopActive.userId(), item, gold))
                .as("组停用同样不是删价格行").isEqualTo(1);
    }

    // ==================== 定价的物品 / 货币前置 ====================

    @Test
    void priceRequiresEnabledItemAndCurrencyItem() {
        String admin = adminToken();
        String group = createShopGroup(admin, "价格组G-" + suffix);
        UserRef shop = createShop("it_ip_g_shop_" + suffix, group);
        String item = createItem(admin, weaponBody("前置商品-" + suffix, 1));
        String gold = createItem(admin, currencyBody("前置金币-" + suffix));
        String plainItem = createItem(admin, weaponBody("非货币物品-" + suffix, 1));

        // 物品 / 货币不存在 → 40415
        assertError(putPrice(shop.token(), shop.userId(),
                        "it_ip_missing_item_" + suffix, gold, 10),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND.code());
        assertError(putPrice(shop.token(), shop.userId(), item,
                        "it_ip_missing_currency_" + suffix, 10),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND.code());

        // 货币物品必须是 is_currency = 1 的启用项
        assertError(putPrice(shop.token(), shop.userId(), item, plainItem, 10),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());

        // 停用货币 → 40000；停用商品 → 40000；失败都不落行
        post("/api/items/" + gold + "/disable", null, admin);
        assertError(putPrice(shop.token(), shop.userId(), item, gold, 10),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        post("/api/items/" + gold + "/enable", null, admin);
        post("/api/items/" + item + "/disable", null, admin);
        assertError(putPrice(shop.token(), shop.userId(), item, gold, 10),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertThat(priceRowCount(shop.userId(), item, gold)).isZero();
    }

    // ==================== 角色分工 ====================

    @Test
    void shopEndpointsAreRoleSeparated() {
        String admin = adminToken();
        String group = createShopGroup(admin, "价格组H-" + suffix);
        UserRef shop = createShop("it_ip_h_shop_" + suffix, group);
        UserRef player = createPlayer("it_ip_h_player_" + suffix, group);
        String item = createItem(admin, weaponBody("角色商品-" + suffix, 1));
        String gold = createItem(admin, currencyBody("角色金币-" + suffix));

        // 玩家商店：仅 PLAYER（店家 / 管理员调用 → 40300）
        assertThat(get("/api/shop/prices", player.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertError(get("/api/shop/prices", shop.token()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.code());
        assertError(get("/api/shop/prices", admin),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.code());

        // 店家 / 管理员价格端点：玩家调用 → 40300
        assertError(get("/api/shop/" + shop.userId() + "/prices", player.token()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.code());
        assertError(putPrice(player.token(), shop.userId(), item, gold, 10),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.code());
        assertThat(priceRowCount(shop.userId(), item, gold)).isZero();
    }

    // ==================== 辅助：造数据 ====================

    private String adminToken() {
        return createUserAndLogin("it_ip_admin_" + suffix, Roles.ADMIN);
    }

    private String adminUserId() {
        return jdbc.queryForObject(
                "select user_id from public.t_user where login_name = ?",
                String.class, "it_ip_admin_" + suffix);
    }

    private UserRef createShop(String loginName, String groupId) {
        UserEntity user = userService.createUser(
                loginName, DEFAULT_PASSWORD, loginName, Roles.SHOP, groupId);
        return new UserRef(user.getUserId(), login(loginName, DEFAULT_PASSWORD));
    }

    private UserRef createPlayer(String loginName, String groupId) {
        UserEntity user = userService.createUser(
                loginName, DEFAULT_PASSWORD, loginName, Roles.PLAYER, groupId);
        return new UserRef(user.getUserId(), login(loginName, DEFAULT_PASSWORD));
    }

    private String createItem(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/items", body, admin);
        assertThat(resp.getStatusCode()).as("建物品应当成功：%s", body).isEqualTo(HttpStatus.OK);
        return data(resp).get("itemId").toString();
    }

    private Map<String, Object> weaponBody(String name, int volume) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "WEAPON");
        body.put("volume", volume);
        return body;
    }

    /** 合法货币物品：CURRENCY + isCurrency=1 + volume=0 + stackable=1（校验第 47 条）。 */
    private Map<String, Object> currencyBody(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "CURRENCY");
        body.put("isCurrency", 1);
        body.put("volume", 0);
        body.put("stackable", 1);
        return body;
    }

    // ==================== 辅助：发请求 ====================

    private ResponseEntity<Map> putPrice(String token, String shopId, String itemId,
                                         String currencyItemId, Integer price) {
        Map<String, Object> body = new HashMap<>();
        if (price != null) {
            body.put("price", price);
        }
        return put("/api/shop/" + shopId + "/prices/" + itemId + "/" + currencyItemId, body, token);
    }

    private Map<String, Object> putPriceOk(String token, String shopId, String itemId,
                                           String currencyItemId, Integer price) {
        ResponseEntity<Map> resp = putPrice(token, shopId, itemId, currencyItemId, price);
        assertThat(resp.getStatusCode()).as("设价应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> listShopPrices(String token, String shopId) {
        return get("/api/shop/" + shopId + "/prices", token);
    }

    // ==================== 辅助：读响应 / 查库 ====================

    @SuppressWarnings("unchecked")
    private List<String> catalogItemIds(String playerToken) {
        return dataList(get("/api/shop/prices", playerToken)).stream()
                .map(row -> row.get("itemId").toString())
                .toList();
    }

    private Map<String, Object> catalogItem(String playerToken, String itemId) {
        return dataList(get("/api/shop/prices", playerToken)).stream()
                .filter(row -> itemId.equals(row.get("itemId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("商店里没有物品 " + itemId));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> currencyPrices(Map<String, Object> catalogRow) {
        return (List<Map<String, Object>>) catalogRow.get("prices");
    }

    private int priceRowCount(String shopId, String itemId, String currencyItemId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_item_price "
                        + "where shop_id = ? and item_id = ? and currency_item_id = ?",
                Integer.class, shopId, itemId, currencyItemId);
    }

    private int priceInDb(String shopId, String itemId, String currencyItemId) {
        return jdbc.queryForObject(
                "select price from public.t_item_price "
                        + "where shop_id = ? and item_id = ? and currency_item_id = ?",
                Integer.class, shopId, itemId, currencyItemId);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, int code) {
        assertThat(resp.getStatusCode()).as("错误响应的 HTTP 状态").isEqualTo(status);
        assertThat(resp.getBody().get("code")).as("错误响应的业务码").isEqualTo(code);
    }

    /** 造出来的账号：user_id + 登录令牌。 */
    private record UserRef(String userId, String token) {
    }
}

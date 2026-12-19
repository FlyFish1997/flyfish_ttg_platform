package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 技能天赋商城全链路的端到端测试（接口契约 §68.6 / §68.7、业务规则 §26 R6）。
 *
 * 覆盖（一条判据一个用例，与 §68.7 的判序逐条对应）：
 *
 * | 判据 | 用例 |
 * |---|---|
 * | 定价权 = 定义写权：自己的定义 200 / 别人的 `40302` / 管理员任意 200 | {@link #priceFollowsDefinitionOwnership()} |
 * | `price` 越界、货币不是 `is_currency = 1` → `40000` | {@link #priceRangeAndCurrencyAreValidated()} |
 * | 下架再上架：状态变、行数不增（`40431` 边界） | {@link #disableAndEnableReuseTheSameRow()} |
 * | 商城只出本组 + 有价的项 | {@link #catalogShowsOnlyOwnGroupAndPriced()} |
 * | 购买：扣货币、`T_TRADE` 类型对、待授予行 `PENDING` | {@link #buyDeductsCurrencyAndCreatesPendingGrant()} |
 * | 货币不足 `40927` / 未定价 `40000` | {@link #buyRejectsInsufficientCurrencyAndUnpriced()} |
 * | 授予到自己的卡：行 `GRANTED` 且卡上出现该能力 | {@link #grantPutsAbilityOnOwnCard()} |
 * | 同一凭据授予第二张卡成功 / 同一张卡重复 `40934` / 授到别人的卡 `40302` | {@link #grantReusesCredentialAndRejectsForeignCard()} |
 * | 清单的 `grantedCards` 只列本人名下、现在仍拥有的卡（按 `characterId` 升序） | {@link #grantedCardsFollowsLiveAbilityRows()} |
 * | 跨组授予 `40308` | {@link #grantRejectsCrossGroupTarget()} |
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：断言只针对本用例现造的 id，
 * 不假设列表里只有自己的数据。
 */
class AbilityShopFlowTest extends AbstractApiTest {

    // ==================== ① 定价权 = 定义写权 ====================

    /**
     * 店家给自己创建的定义定价 200 → 成功；给**别人**创建的 `40302`；管理员给任意定义 200 → 成功。
     *
     * 三个分支都回查 `T_SKILL_PRICE` / `T_TALENT_PRICE`：`40302` 那一条断言**库里没有新行**，
     * 否则"报了错却已经写进去了"也会通过。
     */
    @Test
    void priceFollowsDefinitionOwnership() {
        String admin = adminToken();
        String group = createShopGroup(admin, "定价组A-" + suffix);
        UserRef shopA = createShop("it_ash_a_" + suffix, group);
        UserRef shopB = createShop("it_ash_b_" + suffix, group);
        String gold = createItem(admin, currencyBody("定价货币A-" + suffix));

        String skillOfA = createSkill(shopA.token(), "店家A的技能-" + suffix);
        String talentOfA = createTalent(shopA.token(), "店家A的天赋-" + suffix);

        // ① 店家给自己创建的定义定价 → 200，且库里就是 200
        Map<String, Object> own = putSkillPriceOk(shopA, skillOfA, gold, 200);
        assertThat(own.get("skillId")).isEqualTo(skillOfA);
        assertThat(own.get("price")).isEqualTo(200);
        assertThat(own.get("status")).isEqualTo("ENABLED");
        assertThat(own.get("currencyName")).isEqualTo("定价货币A-" + suffix);
        assertThat(priceInDb("t_skill_price", "skill_id", shopA.userId(), skillOfA, gold))
                .isEqualTo(200);
        assertThat(putTalentPriceOk(shopA, talentOfA, gold, 200).get("price")).isEqualTo(200);

        // ② 店家给**别人**创建的定义定价 → 40302，且一行都没落
        assertError(putSkillPrice(shopB.token(), skillOfA, gold, 200),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER.code());
        assertError(putTalentPrice(shopB.token(), talentOfA, gold, 200),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER.code());
        assertThat(priceRowCount("t_skill_price", "skill_id", shopB.userId(), skillOfA, gold)).isZero();
        assertThat(priceRowCount("t_talent_price", "talent_id", shopB.userId(), talentOfA, gold))
                .isZero();
        // 启停同样要过写权：别人的定义 /enable、/disable 也 40302
        assertError(post("/api/skills/" + skillOfA + "/prices/" + gold + "/disable", null, shopB.token()),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER.code());
        assertThat(priceInDb("t_skill_price", "skill_id", shopA.userId(), skillOfA, gold))
                .as("40302 不得改库").isEqualTo(200);

        // ③ 管理员给任意定义定价（含店家建的定义）→ 200
        assertThat(putSkillPriceOk(admin, skillOfA, gold, 200).get("price")).isEqualTo(200);
        assertThat(putTalentPriceOk(admin, talentOfA, gold, 200).get("price")).isEqualTo(200);

        // ④ 定义不存在 → 40423 / 40422（先于写权，先于字段）
        assertError(putSkillPrice(shopA.token(), "it_ash_no_skill_" + suffix, gold, 200),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND.code());
        assertError(putTalentPrice(shopA.token(), "it_ash_no_talent_" + suffix, gold, 200),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND.code());

        // ⑤ 玩家不能定价（角色闸在控制器，玩家 → 40300）
        UserRef player = createPlayer("it_ash_p_" + suffix, group);
        assertError(putSkillPrice(player.token(), skillOfA, gold, 200),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.code());
    }

    // ==================== ② 价格与货币校验 ====================

    /** `price` 缺省 / 0 / 负 / 超上限 → `40000`；非货币物品、停用货币 → `40000`；失败都不落行。 */
    @Test
    void priceRangeAndCurrencyAreValidated() {
        String admin = adminToken();
        String group = createShopGroup(admin, "定价组B-" + suffix);
        UserRef shop = createShop("it_ash_range_" + suffix, group);
        String skill = createSkill(shop.token(), "边界技能-" + suffix);
        String gold = createItem(admin, currencyBody("边界货币-" + suffix));
        String plainItem = createItem(admin, weaponBody("非货币物品-" + suffix));

        assertError(putSkillPrice(shop.token(), skill, gold, null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(putSkillPrice(shop.token(), skill, gold, 0),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(putSkillPrice(shop.token(), skill, gold, -1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(putSkillPrice(shop.token(), skill, gold, 1_000_000),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertThat(priceRowCount("t_skill_price", "skill_id", shop.userId(), skill, gold)).isZero();

        // 边界值 1 与 999999 都合法
        assertThat(putSkillPriceOk(shop, skill, gold, 1).get("price")).isEqualTo(1);
        assertThat(putSkillPriceOk(shop, skill, gold, 999_999).get("price")).isEqualTo(999_999);

        // 货币不是 is_currency = 1 → 40000；不存在 → 40415
        assertError(putSkillPrice(shop.token(), skill, plainItem, 10),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(putSkillPrice(shop.token(), skill, "it_ash_no_item_" + suffix, 10),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND.code());

        // 停用货币 → 40000（写价要求货币启用）
        assertThat(post("/api/items/" + gold + "/disable", null, admin).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertError(putSkillPrice(shop.token(), skill, gold, 10),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
    }

    // ==================== ③ 下架 / 上架 幂等且不增行 ====================

    /**
     * 下架 → 状态 `DISABLED`、行还在；再上架 → 复用同一行（行数恒 1）；重复下架幂等；
     * 价格行不存在时 `/enable` `/disable` → `40431`。能区分「下架 = 删行」这种实现。
     */
    @Test
    void disableAndEnableReuseTheSameRow() {
        String admin = adminToken();
        String group = createShopGroup(admin, "定价组C-" + suffix);
        UserRef shop = createShop("it_ash_toggle_" + suffix, group);
        String skill = createSkill(shop.token(), "上下架技能-" + suffix);
        String gold = createItem(admin, currencyBody("上下架货币-" + suffix));

        putSkillPriceOk(shop, skill, gold, 30);
        assertThat(priceRowCount("t_skill_price", "skill_id", shop.userId(), skill, gold)).isEqualTo(1);

        // 下架 → DISABLED，行数不变
        Map<String, Object> disabled = data(post(
                "/api/skills/" + skill + "/prices/" + gold + "/disable", null, shop.token()));
        assertThat(disabled.get("status")).isEqualTo("DISABLED");
        assertThat(priceRowCount("t_skill_price", "skill_id", shop.userId(), skill, gold))
                .as("下架不是删行").isEqualTo(1);
        assertThat(priceInDb("t_skill_price", "skill_id", shop.userId(), skill, gold))
                .as("下架不动价格").isEqualTo(30);

        // 重复下架 → 幂等 200，仍是 1 行
        assertThat(post("/api/skills/" + skill + "/prices/" + gold + "/disable", null, shop.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(priceRowCount("t_skill_price", "skill_id", shop.userId(), skill, gold)).isEqualTo(1);

        // 上架 → ENABLED，仍是同一行
        Map<String, Object> enabled = data(post(
                "/api/skills/" + skill + "/prices/" + gold + "/enable", null, shop.token()));
        assertThat(enabled.get("status")).isEqualTo("ENABLED");
        assertThat(priceRowCount("t_skill_price", "skill_id", shop.userId(), skill, gold))
                .as("上架复用同一行").isEqualTo(1);

        // 列表：全部行（含停用）都在，只 1 行
        List<Map<String, Object>> rows = dataList(get("/api/skills/" + skill + "/prices", shop.token()));
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("status")).isEqualTo("ENABLED");

        // 价格行不存在 → 40431（enable / disable 都是）
        String otherGold = createItem(admin, currencyBody("未定价货币-" + suffix));
        assertError(post("/api/skills/" + skill + "/prices/" + otherGold + "/enable", null, shop.token()),
                HttpStatus.NOT_FOUND, ErrorCode.ABILITY_PRICE_NOT_FOUND.code());
        assertError(post("/api/skills/" + skill + "/prices/" + otherGold + "/disable", null, shop.token()),
                HttpStatus.NOT_FOUND, ErrorCode.ABILITY_PRICE_NOT_FOUND.code());
    }

    // ==================== ④ 商城浏览 ====================

    /**
     * 商城只出**本组 + 有价**的项：跨组的定义不出现、未定价的不出现、下架的价不出现、
     * 同一 `(定义, 货币)` 取最低单价。
     */
    @Test
    void catalogShowsOnlyOwnGroupAndPriced() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "商城组A-" + suffix);
        String groupB = createShopGroup(admin, "商城组B-" + suffix);
        UserRef shopA1 = createShop("it_ash_cat_s1_" + suffix, groupA);
        UserRef shopA2 = createShop("it_ash_cat_s2_" + suffix, groupA);
        UserRef shopB = createShop("it_ash_cat_s3_" + suffix, groupB);
        UserRef playerA = createPlayer("it_ash_cat_pa_" + suffix, groupA);
        UserRef playerB = createPlayer("it_ash_cat_pb_" + suffix, groupB);

        String gold = createItem(admin, currencyBody("商城货币-" + suffix));
        String skillOfA1 = createSkill(shopA1.token(), "A1技能-" + suffix);
        String skillOfA2 = createSkill(shopA2.token(), "A2技能-" + suffix);
        String skillOfB = createSkill(shopB.token(), "B店技能-" + suffix);
        String unpriced = createSkill(shopA1.token(), "未定价技能-" + suffix);
        String offShelf = createSkill(shopA1.token(), "下架技能-" + suffix);

        putSkillPriceOk(shopA1, skillOfA1, gold, 50);
        putSkillPriceOk(shopA2, skillOfA2, gold, 30);
        putSkillPriceOk(shopB, skillOfB, gold, 1);
        // offShelf 定完价后下架：不应出现在商城
        putSkillPriceOk(shopA1, offShelf, gold, 10);
        post("/api/skills/" + offShelf + "/prices/" + gold + "/disable", null, shopA1.token());

        // 组 A 的玩家：只看到 A 组店家的、有价的（未定价 / 下架 / 跨组都不出现）
        List<Map<String, Object>> catalogA = dataList(get("/api/ability-shop/prices", playerA.token()));
        List<String> idsA = idsOf(catalogA);
        assertThat(idsA).contains(skillOfA1, skillOfA2);
        assertThat(idsA).as("未定价 / 下架 / 跨组都不出现")
                .doesNotContain(unpriced, offShelf, skillOfB);

        // 各项的形状与内容
        Map<String, Object> first = catalogA.stream()
                .filter(row -> skillOfA1.equals(row.get("abilityId"))).findFirst().orElseThrow();
        assertThat(first.get("abilityType")).isEqualTo("SKILL");
        assertThat(first.get("abilityName")).isEqualTo("A1技能-" + suffix);
        assertThat(first.keySet()).as("商城项不再有 abilityLevel（批次 116）").doesNotContain("abilityLevel");
        assertThat(first.get("typeCode")).isEqualTo("ACTIVE");
        assertThat(first.get("iconUrl")).isNotNull();
        assertThat(first.get("iconIsDefault")).isEqualTo(true);
        assertThat(currencyPricesOf(first)).hasSize(1);
        assertThat(currencyPricesOf(first).get(0).get("currencyItemId")).isEqualTo(gold);
        assertThat(currencyPricesOf(first).get(0).get("unitPrice")).isEqualTo(50);
        assertThat(currencyPricesOf(first).get(0).get("currencyName")).isEqualTo("商城货币-" + suffix);

        // 组 B 的玩家只看到 B 店的
        assertThat(idsOf(dataList(get("/api/ability-shop/prices", playerB.token()))))
                .containsExactly(skillOfB);
    }

    // ==================== ⑤ 购买 ====================

    /**
     * 购买成功：仓库货币减少、`T_TRADE` 类型/状态/对方对、两条明细的轴对、待授予行 `PENDING`。
     *
     * 每条都回查库：只断言 HTTP 200 会让「扣了钱没写交易」也通过。
     */
    @Test
    void buyDeductsCurrencyAndCreatesPendingGrant() {
        String admin = adminToken();
        String group = createShopGroup(admin, "购买组A-" + suffix);
        UserRef shop = createShop("it_ash_buy_s_" + suffix, group);
        UserRef player = createPlayer("it_ash_buy_p_" + suffix, group);
        String gold = createItem(admin, currencyBody("购买货币-" + suffix));
        String skill = createSkill(shop.token(), "可买技能-" + suffix);

        putSkillPriceOk(shop, skill, gold, 40);
        grantCurrency(admin, player.userId(), gold, 100);
        assertThat(currencyHeld(player.userId(), gold)).isEqualTo(100);

        Map<String, Object> resp = data(post("/api/ability-shop/buy", Map.of(
                "abilityType", "SKILL", "abilityId", skill, "currencyItemId", gold), player.token()));

        // 响应 7 项（§68.7 BuyAbilityResponse）
        assertThat(resp.keySet()).containsExactlyInAnyOrder(
                "tradeId", "grantId", "abilityType", "abilityId", "currencyItemId",
                "paidAmount", "amount");
        assertThat(resp.get("abilityType")).isEqualTo("SKILL");
        assertThat(resp.get("abilityId")).isEqualTo(skill);
        assertThat(resp.get("currencyItemId")).isEqualTo(gold);
        assertThat(resp.get("paidAmount")).isEqualTo(40);
        assertThat(resp.get("amount")).isEqualTo(40);

        String tradeId = resp.get("tradeId").toString();
        String grantId = resp.get("grantId").toString();

        // ① 仓库货币真的少了（100 - 40 = 60）
        assertThat(currencyHeld(player.userId(), gold)).isEqualTo(60);

        // ② T_TRADE：类型 SKILL_BUY / 状态 COMPLETED / 对方为空 / 发起人是买家
        Map<String, Object> trade = jdbcRow("t_trade", "trade_id", tradeId);
        assertThat(trade.get("TRADE_TYPE")).isEqualTo("SKILL_BUY");
        assertThat(trade.get("STATUS")).isEqualTo("COMPLETED");
        assertThat(trade.get("INITIATOR_USER_ID")).isEqualTo(player.userId());
        assertThat(trade.get("COUNTERPARTY_USER_ID")).as("系统方 → 空").isNull();

        // ③ 两条明细：OUT 货币行走 item_id、IN 能力行走 ability_type + ability_id
        List<Map<String, Object>> details = jdbcRows(
                "select direction, item_id, ability_type, ability_id, quantity "
                        + "from public.t_trade_detail where trade_id = ? order by direction", tradeId);
        assertThat(details).hasSize(2);
        Map<String, Object> out = details.stream()
                .filter(row -> "OUT".equals(row.get("DIRECTION"))).findFirst().orElseThrow();
        Map<String, Object> in = details.stream()
                .filter(row -> "IN".equals(row.get("DIRECTION"))).findFirst().orElseThrow();
        assertThat(out.get("ITEM_ID")).isEqualTo(gold);
        assertThat(out.get("ABILITY_TYPE")).as("货币行走物品轴").isNull();
        assertThat(out.get("QUANTITY")).isEqualTo(40);
        assertThat(in.get("ITEM_ID")).as("能力行走能力轴，item_id 留空").isNull();
        assertThat(in.get("ABILITY_TYPE")).isEqualTo("SKILL");
        assertThat(in.get("ABILITY_ID")).isEqualTo(skill);
        assertThat(in.get("QUANTITY")).isEqualTo(1);

        // ④ 待授予行 PENDING、归属本人、来源交易对
        Map<String, Object> grant = jdbcRow("t_ability_grant", "grant_id", grantId);
        assertThat(grant.get("OWNER_USER_ID")).isEqualTo(player.userId());
        assertThat(grant.get("ABILITY_TYPE")).isEqualTo("SKILL");
        assertThat(grant.get("ABILITY_ID")).isEqualTo(skill);
        assertThat(grant.get("STATUS")).isEqualTo("PENDING");
        assertThat(grant.get("TRADE_ID")).isEqualTo(tradeId);
        assertThat(grant.get("GRANTED_CHARACTER_ID")).as("还没授予").isNull();

        // ⑤ 我的待授予清单里能看到这一条，且定义字段已摊平
        List<Map<String, Object>> mine = dataList(get("/api/ability-grants", player.token()));
        Map<String, Object> mineRow = mine.stream()
                .filter(row -> grantId.equals(row.get("grantId"))).findFirst().orElseThrow();
        assertThat(mineRow.get("status")).isEqualTo("PENDING");
        assertThat(mineRow.get("abilityName")).isEqualTo("可买技能-" + suffix);
        assertThat(mineRow.get("typeCode")).isEqualTo("ACTIVE");
        assertThat(mineRow.get("tradeId")).isEqualTo(tradeId);
        assertThat(mineRow.keySet()).containsExactlyInAnyOrder(
                "grantId", "abilityType", "abilityId", "abilityName", "iconUrl",
                "typeCode", "status", "grantedCharacterId", "grantedAt", "tradeId", "createdAt",
                "grantedCards");
        // §98.2 第 12 项：还没授予过任何卡 → 空数组（不是 null，前端不必判空）
        assertThat(grantedCardIdsOf(mineRow)).as("PENDING 凭据的 grantedCards 应为空数组").isEmpty();
    }

    // ==================== ⑥ 购买的两条拒绝 ====================

    /** 货币不足 → `40927`；未定价 → `40000`；两者都不扣钱、不建凭据。 */
    @Test
    void buyRejectsInsufficientCurrencyAndUnpriced() {
        String admin = adminToken();
        String group = createShopGroup(admin, "购买组B-" + suffix);
        UserRef shop = createShop("it_ash_buy2_s_" + suffix, group);
        UserRef player = createPlayer("it_ash_buy2_p_" + suffix, group);
        String gold = createItem(admin, currencyBody("缺钱货币-" + suffix));
        String priced = createSkill(shop.token(), "定价了但买不起-" + suffix);
        String unpriced = createSkill(shop.token(), "完全没定价-" + suffix);

        putSkillPriceOk(shop, priced, gold, 500);
        grantCurrency(admin, player.userId(), gold, 10);

        // 未定价 → 40000「未定价」（判序第 ② 步先于余额）
        assertError(post("/api/ability-shop/buy", Map.of(
                        "abilityType", "SKILL", "abilityId", unpriced, "currencyItemId", gold),
                player.token()), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());

        // 货币不足 → 40927
        assertError(post("/api/ability-shop/buy", Map.of(
                        "abilityType", "SKILL", "abilityId", priced, "currencyItemId", gold),
                player.token()), HttpStatus.CONFLICT, ErrorCode.TRADE_CURRENCY_INSUFFICIENT.code());

        // 两次失败都不该扣钱、不该建凭据
        assertThat(currencyHeld(player.userId(), gold)).as("失败的购买不扣钱").isEqualTo(10);
        assertThat(grantCount(player.userId())).isZero();

        // 定义不存在 → 40423
        assertError(post("/api/ability-shop/buy", Map.of(
                        "abilityType", "SKILL", "abilityId", "it_ash_no_such_" + suffix,
                        "currencyItemId", gold),
                player.token()), HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND.code());
    }

    // ==================== ⑦ 授予到自己的卡 ====================

    /** 授予到自己的卡：行 → `GRANTED` + 卡 id + 时间；角色卡能力面板出现该技能。 */
    @Test
    void grantPutsAbilityOnOwnCard() {
        String admin = adminToken();
        String group = createShopGroup(admin, "授予组A-" + suffix);
        UserRef shop = createShop("it_ash_g_s_" + suffix, group);
        UserRef player = createPlayer("it_ash_g_p_" + suffix, group);
        String gold = createItem(admin, currencyBody("授予货币-" + suffix));
        String skill = createSkill(shop.token(), "待授予技能-" + suffix);
        putSkillPriceOk(shop, skill, gold, 20);
        grantCurrency(admin, player.userId(), gold, 50);

        String grantId = buySkill(player, skill, gold);
        String cardId = createPlayerCard(player.token(), "我的接收卡-" + suffix);

        Map<String, Object> granted = data(post(
                "/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", cardId), player.token()));
        assertThat(granted.get("grantId")).isEqualTo(grantId);
        assertThat(granted.get("status")).isEqualTo("GRANTED");
        assertThat(granted.get("grantedCharacterId")).isEqualTo(cardId);
        assertThat(granted.get("grantedAt")).as("授予时间必须落库").isNotNull();

        // 库里也是 GRANTED
        Map<String, Object> row = jdbcRow("t_ability_grant", "grant_id", grantId);
        assertThat(row.get("STATUS")).isEqualTo("GRANTED");
        assertThat(row.get("GRANTED_CHARACTER_ID")).isEqualTo(cardId);
        assertThat(row.get("GRANTED_AT")).isNotNull();

        // 角色卡上真的出现了这个技能（走能力面板读，不是查表）
        Map<String, Object> abilities = data(get("/api/characters/" + cardId + "/abilities", player.token()));
        assertThat(skillsOf(abilities).stream().map(s -> s.get("skillId").toString()))
                .containsExactly(skill);

        // 清单按状态筛：GRANTED 有、PENDING 没有
        assertThat(dataList(get("/api/ability-grants?status=GRANTED", player.token())))
                .anyMatch(r -> grantId.equals(r.get("grantId")));
        assertThat(dataList(get("/api/ability-grants?status=PENDING", player.token())))
                .noneMatch(r -> grantId.equals(r.get("grantId")));
    }

    // ==================== ⑧ 一份凭据授予多张卡 / 同一张卡重复 / 别人的卡 ====================

    /**
     * 一份凭据**可反复授予自己名下不同的卡**（契约 §98.2，批次 106 的核心动作）：
     *
     * 1. 授到**别人**的卡 → `40302`（卡的归属先于组闸与「已拥有」判），且凭据仍是 `PENDING`；
     * 2. 授予卡 A → `GRANTED`，`grantedCards` = [A]，卡 A 上有一行角色能力；
     * 3. **同一张卡 A 再授予 → `40934`**（不再是旧的 `40954`），且不改凭据的最近一次的卡；
     * 4. **换成卡 B 再授予 → 成功**，`grantedCharacterId` 翻到 B（记最近一次），
     *    `grantedCards` 含 A、B 两张（按 `characterId` 升序）；
     * 5. 别人的凭据 / 不存在的凭据 → `40430`。
     *
     * 第 3 步与第 4 步是本用例的关键对照：若实现还留着「行已 `GRANTED` 就拒绝」，
     * 第 4 步会得到 `40954`；若实现没判「这张卡已拥有」，第 3 步会多出一行或被静默吞掉。
     */
    @Test
    void grantReusesCredentialAndRejectsForeignCard() {
        String admin = adminToken();
        String group = createShopGroup(admin, "授予组B-" + suffix);
        UserRef shop = createShop("it_ash_g2_s_" + suffix, group);
        UserRef player = createPlayer("it_ash_g2_p_" + suffix, group);
        UserRef other = createPlayer("it_ash_g2_o_" + suffix, group);
        String gold = createItem(admin, currencyBody("重复货币-" + suffix));
        String skill = createSkill(shop.token(), "重复授予技能-" + suffix);
        putSkillPriceOk(shop, skill, gold, 20);
        grantCurrency(admin, player.userId(), gold, 50);

        String grantId = buySkill(player, skill, gold);
        String cardA = createPlayerCard(player.token(), "接收卡1-" + suffix);
        String cardB = createPlayerCard(player.token(), "接收卡2-" + suffix);
        String othersCard = createPlayerCard(other.token(), "别人的卡-" + suffix);

        // 1) 授到别人的卡 → 40302（卡的归属先于组闸判）
        assertError(post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", othersCard), player.token()),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER.code());
        assertThat(jdbcRow("t_ability_grant", "grant_id", grantId).get("STATUS"))
                .as("失败不得改状态").isEqualTo("PENDING");

        // 2) 授予卡 A
        Map<String, Object> first = data(post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", cardA), player.token()));
        assertThat(first.get("status")).isEqualTo("GRANTED");
        assertThat(first.get("grantedCharacterId")).isEqualTo(cardA);
        assertThat(grantedCardIdsOf(first)).as("grantedCards 只应有刚才那张卡")
                .containsExactly(cardA);
        assertThat(skillRowCount(cardA)).isEqualTo(1);

        // 3) 同一张卡 A 再授予 → 40934（不是 40954），且不改凭据的最近一次落点
        assertError(post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", cardA), player.token()),
                HttpStatus.CONFLICT, ErrorCode.ABILITY_ALREADY_GRANTED.code());
        Map<String, Object> afterDuplicate = jdbcRow("t_ability_grant", "grant_id", grantId);
        assertThat(afterDuplicate.get("STATUS")).isEqualTo("GRANTED");
        assertThat(afterDuplicate.get("GRANTED_CHARACTER_ID"))
                .as("40934 不得把最近一次落点改掉").isEqualTo(cardA);
        assertThat(skillRowCount(cardA)).as("同一张卡只能有一行角色能力").isEqualTo(1);

        // 4) 换成卡 B 再授予 → 成功（这一条就是「一份凭据可授予多张卡」）
        Map<String, Object> second = data(post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", cardB), player.token()));
        assertThat(second.get("status")).isEqualTo("GRANTED");
        assertThat(second.get("grantedCharacterId"))
                .as("grantedCharacterId 记最近一次").isEqualTo(cardB);
        assertThat(grantedCardIdsOf(second)).as("两张卡都要在 grantedCards 里（按 characterId 升序）")
                .containsExactlyInAnyOrder(cardA, cardB).isSorted();
        assertThat(skillRowCount(cardB)).isEqualTo(1);
        assertThat(jdbcRow("t_ability_grant", "grant_id", grantId).get("GRANTED_CHARACTER_ID"))
                .isEqualTo(cardB);

        // 卡 A 上的能力没被后来的授予动掉
        assertThat(skillsOf(data(get("/api/characters/" + cardA + "/abilities", player.token())))
                .stream().map(s -> s.get("skillId").toString()))
                .containsExactly(skill);
        // 而且清单里的同一条凭据也带两张卡
        Map<String, Object> listRow = dataList(get("/api/ability-grants", player.token())).stream()
                .filter(row -> grantId.equals(row.get("grantId"))).findFirst().orElseThrow();
        assertThat(grantedCardIdsOf(listRow)).containsExactlyInAnyOrder(cardA, cardB).isSorted();

        // 5) 别人的凭据 → 40430（不存在与不是本人的同一个答案）
        assertError(post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", othersCard), other.token()),
                HttpStatus.NOT_FOUND, ErrorCode.ABILITY_GRANT_NOT_FOUND.code());
        assertError(post("/api/ability-grants/it_ash_no_grant_" + suffix + "/grant",
                Map.of("characterId", cardA), player.token()),
                HttpStatus.NOT_FOUND, ErrorCode.ABILITY_GRANT_NOT_FOUND.code());
    }

    // ==================== ⑨ grantedCards 的「现在仍拥有」口径 ====================

    /**
     * `grantedCards` 只列**该卡现在仍拥有**这条能力行的卡（契约 §98.2 + §94.2）：
     *
     * - 授予到 A、B 两张卡 → 两项；
     * - 在 B 上**解除授予**（技能行 → `UNEQUIPPED`）→ 只剩 A（B 不再算「已授予到」）；
     * - 再授予回 B → 又能成功（不会 `40934`，因为 B 已经不再拥有它），两项回来；
     * - 另造一条从没授予过的凭据 → `grantedCards` 是空数组而不是 `null`，也不串到别人身上。
     *
     * 判的是「视图的口径来自角色能力行，而不是凭据行的状态」——只把凭据置 `GRANTED` 而不看行，
     * 第 2 步之后仍会显示两张卡；只看凭据最近一次落点，第 1 步就只能显示一张卡。
     */
    @Test
    void grantedCardsFollowsLiveAbilityRows() {
        String admin = adminToken();
        String group = createShopGroup(admin, "授予组C-" + suffix);
        UserRef shop = createShop("it_ash_g3_s_" + suffix, group);
        UserRef player = createPlayer("it_ash_g3_p_" + suffix, group);
        String gold = createItem(admin, currencyBody("卡片口径货币-" + suffix));
        String skill = createSkill(shop.token(), "卡片口径技能-" + suffix);
        String otherSkill = createSkill(shop.token(), "未授予技能-" + suffix);
        putSkillPriceOk(shop, skill, gold, 20);
        putSkillPriceOk(shop, otherSkill, gold, 20);
        grantCurrency(admin, player.userId(), gold, 100);

        String grantId = buySkill(player, skill, gold);
        String untouchedGrantId = buySkill(player, otherSkill, gold);
        String cardA = createPlayerCard(player.token(), "口径卡A-" + suffix);
        String cardB = createPlayerCard(player.token(), "口径卡B-" + suffix);

        // 没授予过的那条：空数组
        Map<String, Object> untouched = dataList(get("/api/ability-grants", player.token())).stream()
                .filter(row -> untouchedGrantId.equals(row.get("grantId"))).findFirst().orElseThrow();
        assertThat(untouched.get("grantedCards")).as("没授予过 → 空数组（不是 null）")
                .isInstanceOf(List.class);
        assertThat(grantedCardIdsOf(untouched)).isEmpty();

        // 授予到 A、B 两张卡
        data(post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", cardA), player.token()));
        data(post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", cardB), player.token()));
        assertThat(grantedCardIdsOf(grantRow(grantId, player))).containsExactlyInAnyOrder(cardA, cardB);

        // 在 B 上解除授予 → B 不再「现在仍有」，grantedCards 只剩 A
        String skillRowIdOnB = skillsOf(data(get("/api/characters/" + cardB + "/abilities",
                player.token()))).stream()
                .filter(row -> skill.equals(row.get("skillId").toString()))
                .map(row -> row.get("characterSkillId").toString())
                .findFirst().orElseThrow();
        assertThat(post("/api/characters/" + cardB + "/skills/" + skillRowIdOnB + "/revoke",
                null, player.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(grantedCardIdsOf(grantRow(grantId, player)))
                .as("解除授予之后这张卡不再算「已授予到」（§98.2 与 §94.2 一致）")
                .containsExactly(cardA);

        // 再授予回 B → 成功（B 已经不拥有它），两项回来
        assertThat(post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", cardB), player.token()).getStatusCode())
                .as("已解除的卡可以重新授予").isEqualTo(HttpStatus.OK);
        assertThat(grantedCardIdsOf(grantRow(grantId, player)))
                .containsExactlyInAnyOrder(cardA, cardB).isSorted();
    }

    // ==================== ⑩ 跨组授予 ====================

    /**
     * 跨组授予 → `40308`：**定义创建者在 A 组、卡主在 B 组**。
     *
     * 判据怎么构造的（这是本用例唯一需要解释的地方）：凭据只能在**卡主本人**的卡上授予
     * （「别人的卡」先被 `40302` 挡住，见 {@link #grantReusesCredentialAndRejectsForeignCard}），
     * 所以「跨组」不能靠换卡来构造——只能让**卡主的组**与**定义创建者的组**不相等。
     * 做法是：正常路径买下 A 组店家建的定义（A 组玩家 + A 组的卡），然后由管理员把该玩家
     * **改组到 B 组**（走真实改组接口，不是改库）。卡主仍是他、卡仍是他的，
     * 于是判序能一路走到组闸，`40308` 才是这条用例唯一可能的拒绝理由。
     *
     * 后半段是对照：改组回 A 组 → 同组 → 授予成功。没有这条对照，「40308」可能只是
     * 「授予整体不通」的另一种表现。
     */
    @Test
    void grantRejectsCrossGroupTarget() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "组闸组A-" + suffix);
        String groupB = createShopGroup(admin, "组闸组B-" + suffix);
        UserRef shopA = createShop("it_ash_gate_sa_" + suffix, groupA);
        UserRef playerA = createPlayer("it_ash_gate_pa_" + suffix, groupA);
        UserRef playerB = createPlayer("it_ash_gate_pb_" + suffix, groupB);
        String gold = createItem(admin, currencyBody("组闸货币-" + suffix));
        String skill = createSkill(shopA.token(), "A组技能-" + suffix);
        putSkillPriceOk(shopA, skill, gold, 20);
        grantCurrency(admin, playerA.userId(), gold, 50);

        String grantId = buySkill(playerA, skill, gold);
        String cardId = createPlayerCard(playerA.token(), "组闸卡-" + suffix);

        // 把卡主改组到 B 组：卡仍是他的卡（归属那一关能过），但组的判定输入变了
        assignUserGroup(admin, playerA.userId(), groupB);

        assertError(post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", cardId), playerA.token()),
                HttpStatus.FORBIDDEN, ErrorCode.ABILITY_GROUP_MISMATCH.code());
        assertThat(jdbcRow("t_ability_grant", "grant_id", grantId).get("STATUS"))
                .as("组闸拦下时不得改状态").isEqualTo("PENDING");
        assertThat(skillRowCount(cardId)).as("组闸拦下时不得落角色能力行").isZero();

        // 对照：改回 A 组 → 同组 → 授予成功（证明上面失败的原因就是组闸）
        assignUserGroup(admin, playerA.userId(), groupA);
        assertThat(post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", cardId), playerA.token()).getStatusCode())
                .as("同组时应成功").isEqualTo(HttpStatus.OK);
        assertThat(skillRowCount(cardId)).isEqualTo(1);

        // B 组玩家看不到 A 组店家的定义（浏览口径），自然也买不到
        assertThat(idsOf(dataList(get("/api/ability-shop/prices", playerB.token()))))
                .doesNotContain(skill);
    }

    // ==================== ⑪ 战役中的卡：商城「授予到卡」被锁 ====================

    /**
     * 玩家卡在**未结束战役**里 `ACTIVE` 时，「授予到卡」属于「战役外调整技能 / 天赋」——
     * 这是业务规则 §43 R2 的锁项（契约 §91.9 / §101）：→ `409 / 40960`。
     *
     * <p>本端点**没有**战役上下文参数（商城页就是战役外的管理界面），所以按「不带上下文」判锁。
     * 判据要同时证明三件事，缺一件就说明拒绝的理由可能不是战役锁：
     * <ol>
     *   <li>被拒时凭据仍是 `PENDING`、卡上**没有**角色能力行（不是只回了个错误码）；</li>
     *   <li>战役结束后**同一个请求**放行（证明唯一的拦路条件就是战役锁）；</li>
     *   <li>放行后与正常授予同一形态：凭据 `GRANTED`、卡上出现该技能行。</li>
     * </ol>
     * 对照用例：不在战役中的卡授予成功见 {@link #grantPutsAbilityOnOwnCard()}。
     */
    @Test
    void grantToCampaignLockedCardIsRejected() {
        String admin = adminToken();
        String group = createShopGroup(admin, "战役锁组-" + suffix);
        UserRef shop = createShop("it_ash_lock_s_" + suffix, group);
        UserRef player = createPlayer("it_ash_lock_p_" + suffix, group);
        String gold = createItem(admin, currencyBody("战役锁货币-" + suffix));
        String skill = createSkill(shop.token(), "战役锁技能-" + suffix);
        putSkillPriceOk(shop, skill, gold, 20);
        grantCurrency(admin, player.userId(), gold, 50);

        String grantId = buySkill(player, skill, gold);
        String cardId = createPlayerCard(player.token(), "战役锁卡-" + suffix);
        assertThat(post("/api/characters/" + cardId + "/enable", null, player.token()).getStatusCode())
                .as("玩家卡要启用后才能拉进战役").isEqualTo(HttpStatus.OK);

        // 店家开团 → 拉玩家进战役 → 玩家卡进团（ACTIVE）
        String campaignId = newCampaign(shop.token(), "战役锁");
        assertThat(post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", player.userId()), shop.token()).getStatusCode())
                .as("拉玩家进战役应当成功").isEqualTo(HttpStatus.OK);
        assertThat(post("/api/campaigns/" + campaignId + "/characters",
                Map.of("characterId", cardId), shop.token()).getStatusCode())
                .as("店家拉玩家卡进团应当成功（用户 2026-12-19）").isEqualTo(HttpStatus.OK);
        assertThat(data(get("/api/characters/" + cardId, player.token())).get("campaignLocked"))
                .as("在未结束战役里 ACTIVE → campaignLocked = true").isEqualTo(true);

        // ① 战役中（且不带上下文）→ 409 / 40960；凭据与角色能力行都不动
        ResponseEntity<Map> locked = post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", cardId), player.token());
        assertThat(locked.getStatusCode()).as("战役中授予到卡应被锁：%s", locked.getBody())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(locked.getBody().get("code")).as("业务码（body=%s）", locked.getBody())
                .isEqualTo(ErrorCode.CHARACTER_IN_CAMPAIGN_LOCKED.code());
        assertThat(jdbcRow("t_ability_grant", "grant_id", grantId).get("STATUS"))
                .as("被拒时凭据仍是 PENDING").isEqualTo("PENDING");
        assertThat(skillRowCount(cardId)).as("被拒时不得落角色能力行").isZero();

        // ② 战役结束 → 同一个请求放行（唯一拦路条件就是战役锁）
        assertThat(post("/api/campaigns/" + campaignId + "/finish", null, shop.token()).getStatusCode())
                .as("结束战役应当成功").isEqualTo(HttpStatus.OK);
        assertThat(data(get("/api/characters/" + cardId, player.token())).get("campaignLocked"))
                .as("战役结束后 campaignLocked = false").isEqualTo(false);
        Map<String, Object> granted = data(post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", cardId), player.token()));
        assertThat(granted.get("status")).isEqualTo("GRANTED");
        assertThat(skillRowCount(cardId)).isEqualTo(1);
    }

    // ==================== ⑫ 战役中的卡：解除授予被锁 ====================

    /**
     * 玩家卡在**未结束战役**里 `ACTIVE` 时，**解除授予**也不放行（批次 110 / 业务规则 §43 R2 + §54 /
     * 契约 §102）：即使带上**匹配的** `campaignId`（战役桌面「技能 / 天赋」页签本来就是战役内上下文）
     * → 仍 `409 / 40960`，且角色能力行不动。
     *
     * <p>战役结束后同一个请求（不带上下文）放行——证明拒绝的唯一原因就是战役锁。
     * 这条补的是 §43 R2 的「拆下」一侧：批次 99 的拦截器把「带匹配 campaignId」一律放行，
     * 于是玩家能在战役里把天赋 / 技能解除掉（用户 2026-11-19 截图指出）。
     */
    @Test
    void revokeIsRejectedForCampaignLockedCard() {
        String admin = adminToken();
        String group = createShopGroup(admin, "解除锁组-" + suffix);
        UserRef shop = createShop("it_ash_rev_s_" + suffix, group);
        UserRef player = createPlayer("it_ash_rev_p_" + suffix, group);
        String gold = createItem(admin, currencyBody("解除锁货币-" + suffix));
        String skill = createSkill(shop.token(), "解除锁技能-" + suffix);
        putSkillPriceOk(shop, skill, gold, 20);
        grantCurrency(admin, player.userId(), gold, 50);

        String grantId = buySkill(player, skill, gold);
        String cardId = createPlayerCard(player.token(), "解除锁卡-" + suffix);
        assertThat(post("/api/characters/" + cardId + "/enable", null, player.token()).getStatusCode())
                .as("玩家卡要启用后才能拉进战役").isEqualTo(HttpStatus.OK);
        // 战役外先正常授予到卡（合法），拿到技能行 id
        data(post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", cardId), player.token()));
        String skillRowId = skillsOf(data(get("/api/characters/" + cardId + "/abilities",
                player.token()))).stream()
                .filter(row -> skill.equals(row.get("skillId").toString()))
                .map(row -> row.get("characterSkillId").toString())
                .findFirst().orElseThrow(() -> new AssertionError("授予后卡上应有该技能行"));

        // 店家开团 → 拉玩家 → 卡进团（ACTIVE）
        String campaignId = newCampaign(shop.token(), "解除锁");
        assertThat(post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", player.userId()), shop.token()).getStatusCode())
                .as("拉玩家进战役应当成功").isEqualTo(HttpStatus.OK);
        assertThat(post("/api/campaigns/" + campaignId + "/characters",
                Map.of("characterId", cardId), shop.token()).getStatusCode())
                .as("店家拉玩家卡进团应当成功（用户 2026-12-19）").isEqualTo(HttpStatus.OK);
        assertThat(data(get("/api/characters/" + cardId, player.token())).get("campaignLocked"))
                .as("在未结束战役里 ACTIVE → campaignLocked = true").isEqualTo(true);

        // ① 战役内（带匹配 campaignId）解除授予 → 仍 409 / 40960，行不动
        assertError(post("/api/characters/" + cardId + "/skills/" + skillRowId
                        + "/revoke?campaignId=" + campaignId, null, player.token()),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_IN_CAMPAIGN_LOCKED.code());
        assertThat(skillsOf(data(get("/api/characters/" + cardId + "/abilities", player.token())))
                .stream().anyMatch(row -> skill.equals(row.get("skillId")) && "EQUIPPED".equals(row.get("status"))))
                .as("被拒时技能行必须仍是 EQUIPPED（不是只回了个错误码）").isTrue();
        // 不带上下文同样 40960
        assertError(post("/api/characters/" + cardId + "/skills/" + skillRowId + "/revoke",
                null, player.token()),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_IN_CAMPAIGN_LOCKED.code());

        // ② 战役结束 → 同一请求放行
        assertThat(post("/api/campaigns/" + campaignId + "/finish", null, shop.token()).getStatusCode())
                .as("结束战役应当成功").isEqualTo(HttpStatus.OK);
        assertThat(post("/api/characters/" + cardId + "/skills/" + skillRowId + "/revoke",
                null, player.token()).getStatusCode())
                .as("战役结束后解除授予应放行").isEqualTo(HttpStatus.OK);
        assertThat(skillsOf(data(get("/api/characters/" + cardId + "/abilities", player.token())))
                .stream().noneMatch(row -> skill.equals(row.get("skillId")) && "EQUIPPED".equals(row.get("status"))))
                .as("放行后技能行不再是 EQUIPPED").isTrue();
    }

    // ==================== 辅助：战役（战役锁用例用） ====================

    /** 店家开一个「已上架剧本 + 未结束战役」，返回 `campaignId`（与 §43 / §91.9 的用例同一套造法）。 */
    private String newCampaign(String shopToken, String label) {
        String scenarioId = data(post("/api/scenarios",
                Map.of("scenarioName", "战役锁剧本" + label + "_" + suffix, "scenarioSummary", "自动化测试创建"),
                shopToken)).get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), shopToken))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, shopToken);
        post("/api/scenarios/" + scenarioId + "/publish", null, shopToken);
        String bookshelfId = data(post("/api/bookshelves",
                Map.of("bookshelfName", "战役锁书架_" + suffix), shopToken)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", Map.of("scenarioId", scenarioId), shopToken);
        return data(post("/api/campaigns",
                Map.of("campaignName", "战役锁团" + label + "_" + suffix, "scenarioId", scenarioId),
                shopToken)).get("campaignId").toString();
    }

    // ==================== 辅助：造身份 ====================

    private String adminToken() {
        return createUserAndLogin("it_ash_admin_" + suffix, Roles.ADMIN);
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

    // ==================== 辅助：造定义与物品 ====================

    private String createSkill(String token, String skillName) {
        Map<String, Object> body = new HashMap<>();
        body.put("skillName", skillName);
        body.put("skillType", "ACTIVE");
        body.put("skillLevel", 1);
        body.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)));
        ResponseEntity<Map> resp = post("/api/skills", body, token);
        assertThat(resp.getStatusCode()).as("建技能应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("skillId").toString();
    }

    private String createTalent(String token, String talentName) {
        Map<String, Object> body = new HashMap<>();
        body.put("talentName", talentName);
        body.put("talentType", "GENERAL");
        body.put("talentLevel", 1);
        ResponseEntity<Map> resp = post("/api/talents", body, token);
        assertThat(resp.getStatusCode()).as("建天赋应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("talentId").toString();
    }

    private String createItem(String admin, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/items", body, admin);
        assertThat(resp.getStatusCode()).as("建物品应当成功：%s", body).isEqualTo(HttpStatus.OK);
        return data(resp).get("itemId").toString();
    }

    private Map<String, Object> weaponBody(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "WEAPON");
        body.put("volume", 1);
        return body;
    }

    /** 合法货币物品：CURRENCY + isCurrency=1 + volume=0 + stackable=1（应用层校验）。 */
    private Map<String, Object> currencyBody(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name);
        body.put("itemType", "CURRENCY");
        body.put("isCurrency", 1);
        body.put("volume", 0);
        body.put("stackable", 1);
        return body;
    }

    private String createPlayerCard(String token, String name) {
        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", name, "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("建玩家卡应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    /** 管理员发货币到玩家仓库（走真实接口，顺带证明仓库懒建）。 */
    private void grantCurrency(String admin, String userId, String currencyItemId, int quantity) {
        ResponseEntity<Map> resp = post("/api/warehouse/" + userId + "/items",
                Map.of("itemId", currencyItemId, "quantity", quantity), admin);
        assertThat(resp.getStatusCode()).as("发放货币应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    // ==================== 辅助：发请求 ====================

    private ResponseEntity<Map> putSkillPrice(String token, String skillId, String currencyItemId,
                                              Integer price) {
        return put("/api/skills/" + skillId + "/prices/" + currencyItemId, priceBody(price), token);
    }

    private Map<String, Object> putSkillPriceOk(UserRef shop, String skillId, String currencyItemId,
                                                Integer price) {
        return putSkillPriceOk(shop.token(), skillId, currencyItemId, price);
    }

    private Map<String, Object> putSkillPriceOk(String token, String skillId, String currencyItemId,
                                                Integer price) {
        ResponseEntity<Map> resp = putSkillPrice(token, skillId, currencyItemId, price);
        assertThat(resp.getStatusCode()).as("设技能价应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> putTalentPrice(String token, String talentId, String currencyItemId,
                                               Integer price) {
        return put("/api/talents/" + talentId + "/prices/" + currencyItemId, priceBody(price), token);
    }

    private Map<String, Object> putTalentPriceOk(UserRef shop, String talentId, String currencyItemId,
                                                 Integer price) {
        return putTalentPriceOk(shop.token(), talentId, currencyItemId, price);
    }

    private Map<String, Object> putTalentPriceOk(String token, String talentId, String currencyItemId,
                                                 Integer price) {
        ResponseEntity<Map> resp = putTalentPrice(token, talentId, currencyItemId, price);
        assertThat(resp.getStatusCode()).as("设天赋价应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private static Map<String, Object> priceBody(Integer price) {
        Map<String, Object> body = new HashMap<>();
        if (price != null) {
            body.put("price", price);
        }
        return body;
    }

    /** 买一件技能，返回 `grantId`。 */
    private String buySkill(UserRef player, String skillId, String currencyItemId) {
        ResponseEntity<Map> resp = post("/api/ability-shop/buy", Map.of(
                "abilityType", "SKILL", "abilityId", skillId, "currencyItemId", currencyItemId),
                player.token());
        assertThat(resp.getStatusCode()).as("购买应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("grantId").toString();
    }

    // ==================== 辅助：读响应 ====================

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> currencyPricesOf(Map<String, Object> row) {
        Object prices = row.get("prices");
        assertThat(prices).as("商城项应带 prices 数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) prices;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> skillsOf(Map<String, Object> abilitiesView) {
        Object skills = abilitiesView.get("skills");
        assertThat(skills).as("能力面板应带 skills 数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) skills;
    }

    private static List<String> idsOf(List<Map<String, Object>> rows) {
        return rows.stream().map(row -> row.get("abilityId").toString()).toList();
    }

    /** `grantedCards`（§98.2 第 13 项）里的卡 id，保持视图给的顺序（契约要求按 `characterId` 升序）。 */
    @SuppressWarnings("unchecked")
    private static List<String> grantedCardIdsOf(Map<String, Object> grantView) {
        Object cards = grantView.get("grantedCards");
        assertThat(cards).as("凭据视图应带 grantedCards 数组：%s", grantView).isInstanceOf(List.class);
        return ((List<Map<String, Object>>) cards).stream()
                .map(card -> card.get("characterId").toString())
                .toList();
    }

    /** 从清单接口重新读某条凭据的视图（清单与授予回执必须同一份口径）。 */
    private Map<String, Object> grantRow(String grantId, UserRef player) {
        return dataList(get("/api/ability-grants", player.token())).stream()
                .filter(row -> grantId.equals(row.get("grantId"))).findFirst().orElseThrow();
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, int code) {
        assertThat(resp.getStatusCode()).as("错误响应的 HTTP 状态（body=%s）", resp.getBody())
                .isEqualTo(status);
        assertThat(resp.getBody().get("code")).as("错误响应的业务码").isEqualTo(code);
    }

    // ==================== 辅助：查库 ====================

    /**
     * 价格行的「列名参数化」查库：技能表与天赋表同构，用一张表名 + 定义列名的组合复用同一段 SQL，
     * 避免为两张表各写三个几乎一样的私有方法。
     */
    private int priceRowCount(String table, String definitionColumn, String shopId,
                              String definitionId, String currencyItemId) {
        return jdbc.queryForObject(
                "select count(*) from public." + table + " where shop_id = ? and " + definitionColumn
                        + " = ? and currency_item_id = ?",
                Integer.class, shopId, definitionId, currencyItemId);
    }

    private int priceInDb(String table, String definitionColumn, String shopId,
                          String definitionId, String currencyItemId) {
        return jdbc.queryForObject(
                "select price from public." + table + " where shop_id = ? and " + definitionColumn
                        + " = ? and currency_item_id = ?",
                Integer.class, shopId, definitionId, currencyItemId);
    }

    private int currencyHeld(String playerUserId, String currencyItemId) {
        Integer sum = jdbc.queryForObject(
                "select coalesce(sum(wi.quantity), 0) from public.t_warehouse_item wi "
                        + "join public.t_warehouse w on w.warehouse_id = wi.warehouse_id "
                        + "where w.user_id = ? and wi.item_id = ? and wi.status = 'HELD'",
                Integer.class, playerUserId, currencyItemId);
        return sum == null ? 0 : sum;
    }

    private int grantCount(String ownerUserId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_ability_grant where owner_user_id = ?",
                Integer.class, ownerUserId);
    }

    private int skillRowCount(String characterId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_character_skill where character_id = ?",
                Integer.class, characterId);
    }

    /** 按主键取一行（列名保持库里的大写形态，断言直接读 `TRADE_TYPE` 这种写法）。 */
    private Map<String, Object> jdbcRow(String table, String idColumn, String id) {
        List<Map<String, Object>> rows = jdbcRows(
                "select * from public." + table + " where " + idColumn + " = ?", id);
        assertThat(rows).as("库里应当有这一行：%s/%s", table, id).hasSize(1);
        return rows.get(0);
    }

    private List<Map<String, Object>> jdbcRows(String sql, Object... args) {
        return jdbc.queryForList(sql, args);
    }

    /** 造出来的账号：user_id + 登录令牌。 */
    private record UserRef(String userId, String token) {
    }
}

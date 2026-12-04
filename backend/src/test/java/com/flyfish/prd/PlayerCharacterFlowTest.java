package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 玩家角色卡（`/api/characters`，契约 §14.2）的端到端测试。
 *
 * 这一批的由来是用户的验收原话：「**玩家不能有这些权限**，玩家只能新建自己的角色卡、转让角色卡」——
 * 所以这里盯的不只是功能，还有**权限轴只有一条**：归属方。玩家卡不走
 * `@PreAuthorize(SHOP_OR_ADMIN)`（那是 `/api/npc-characters` 的事，§14.1），
 * 玩家与店家**都能建自己的卡**，而别人的卡一律看不到（40406）。
 *
 * 三处与 NPC 模块的镜像断言（同一张 `T_CHARACTER`，靠 `character_kind` 分流）：
 * 玩家卡走 NPC 接口看不到、NPC 卡走玩家接口也看不到、`mine` 只出自己那一类。
 */
class PlayerCharacterFlowTest extends AbstractApiTest {

    /**
     * 角色卡视图的完整字段集合——**多一个少一个都要被这条哨兵看见**。
     *
     * （契约 §25.4）起是「身份类 12 + 数值 17」；（契约 §45.3）再加**派生 3 项**
     * （`attrCap` / `expToNextLevel` / `professionExpToNextLevel`，只读、不落库）。
     * （契约 §4.2）再加 `portraitIsDefault`——两类卡共用同一个视图，所以玩家卡这边也要补。
     * （契约 §28.2 / D35）起玩家卡建卡**也能带数值**，
     * 所以数值项不再恒为 `null`——但字段本身**始终在响应形状里**，精确集合的断言仍然有意义：
     * 它守的是「不多出一个来路不明的字段」。给不给数值由 {@link PlayerCharacterNumericFlowTest} 覆盖。
     *
     * （批次 86，契约 §83.3）末尾再加**行动点 2 项**（`actionPoint` / `actionPointCap`）。
     * （批次 96，契约 §89.3）末尾再追加**心灵点上限 1 项**（`maxMindPoint`，推导值恒非空 `0..9`）。
     * （批次 98）末尾再追加**职业点上限 1 项**（`maxProfessionPoint`，推导值恒非空；
 * 批次 121 起公式 = `floor(max(0, 职业等级) / 10) + 1`，下限 **1**）。
     * （批次 99 第二部分 / D122，契约 §91.9）末尾再追加**战役锁 1 项**（`campaignLocked`：
     * 卡在未结束战役里 ACTIVE → true；NPC 卡恒 false）。
     * （批次 106 / 契约 §98.1-a）末尾追加 **2 项**（`attrPoint` 未分配属性点、NULL 按 0；
     * `roleLevelUpAvailable` 角色轨现在能否升级，复用 `CharacterProgressService#roleLevelUpAvailable`）。
     */
    private static final Set<String> CARD_FIELDS = Set.of(
            "characterId", "userId", "characterKind", "characterName", "gender", "raceId",
            "professionId", "portraitUrl", "portraitIsDefault",
            // （D165 / 契约 §135）：三态立绘的残血 / 死亡两张（生效值 + 默认标记）
            "portraitLowUrl", "portraitLowIsDefault", "portraitDeadUrl", "portraitDeadIsDefault",
            "background", "status",
            "createdAt", "updatedAt",
            "level", "professionLevel", "exp", "professionExp",
            "strength", "constitution", "spirit", "agility", "charm",
            "healthPoint", "maxHealthPoint", "spiritPoint", "maxSpiritPoint",
            "staminaPoint", "maxStaminaPoint", "mindPoint", "professionPoint",
            "attrCap", "expToNextLevel", "professionExpToNextLevel",
            "actionPoint", "actionPointCap", "maxMindPoint", "maxProfessionPoint",
            "campaignLocked", "attrPoint", "roleLevelUpAvailable",
            // （D167 / 契约 §140.1）：只读属性「视野距离」，恒缺省 5
            "visionRange");

    // ---------- 建卡 ----------

    @Test
    void playerCanCreateOwnCardWithKindPlayer() {
        String token = newPlayer("mk");
        String raceId = seedRace();

        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", "我的第一个角色",
                "gender", "M",
                "raceId", raceId,
                "portraitUrl", "https://example.com/me.png",
                "background", "来自北方"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("characterName")).isEqualTo("我的第一个角色");
        assertThat(body.get("characterKind")).as("这个前缀恒 PLAYER").isEqualTo("PLAYER");
        assertThat(body.get("userId")).as("卡主就是当前登录者").isEqualTo(userIdOf(token));
        assertThat(body.get("status")).isEqualTo("DRAFT");
        assertThat(body.get("raceId")).isEqualTo(raceId);
        assertThat(body.keySet()).as("身份类 + 数值类字段，一个不多一个不少")
                .containsExactlyInAnyOrderElementsOf(CARD_FIELDS);

        // 这个请求**没给数值**：五属性与其它数值列一个都不写，但等级由服务端固定为 1
        // （批次 83 / D104，契约 §80.1 R2）——所以命中一条数值列（level）。
        assertThat(numericColumnsWritten(body.get("characterId").toString())).isOne();
    }

    /** 请求体里塞 `userId` / `characterKind` 也没用——服务端不认这两项。 */
    @Test
    void requestCannotDeclareOwnerOrKind() {
        String token = newPlayer("forge");
        String other = newPlayer("forge2");

        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", "想冒充的卡",
                "gender", "M",
                "raceId", seedRace(),
                "userId", userIdOf(other),
                "characterKind", "NPC"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("userId")).isEqualTo(userIdOf(token));
        assertThat(body.get("characterKind")).isEqualTo("PLAYER");
    }

    @Test
    void missingNameIsRejected() {
        String token = newPlayer("noname");

        ResponseEntity<Map> missing = post("/api/characters", Map.of("gender", "F"), token);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missing.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        ResponseEntity<Map> blank = post("/api/characters", Map.of("characterName", "   "), token);
        assertThat(blank.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(blank.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    @Test
    void tooLongNameIsRejected() {
        String token = newPlayer("long");

        // 补齐必填的 gender / raceId，让这条只可能因为「名字超长」被拒
        // （否则缺失必填项也会 400，判据就分不清是谁拒的）
        ResponseEntity<Map> resp = post("/api/characters",
                Map.of("characterName", "名".repeat(201),
                        "gender", "M", "raceId", seedRace()), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    /** **校验第 8 条**：引用了不存在的种族 → 40400（与 NPC 走同一个 ReferenceValidator）。 */
    @Test
    void unknownRaceIdIsRejected() {
        String token = newPlayer("race");

        // gender 必须给全，否则会先在必填校验上翻成 400，走不到种族存在性这一条
        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", "不存在的种族",
                "gender", "M",
                "raceId", "it_missing_race_" + suffix), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_FOUND.code());
    }

    /** **玩家与店家都能建自己的卡**（§14.2）——这里刻意不挂角色注解，权限轴只有归属。 */
    @Test
    void bothPlayerAndShopCanCreateOwnCard() {
        String player = newPlayer("both1");
        String shop = createShopAndLogin("it_pc_both2_" + suffix);

        ResponseEntity<Map> asPlayer = post("/api/characters",
                Map.of("characterName", "玩家建的卡", "gender", "M", "raceId", seedRace()), player);
        ResponseEntity<Map> asShop = post("/api/characters",
                Map.of("characterName", "店家建的玩家卡", "gender", "M", "raceId", seedRace()), shop);

        assertThat(asPlayer.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(asShop.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(asPlayer).get("userId")).isEqualTo(userIdOf(player));
        assertThat(data(asShop).get("userId")).isEqualTo(userIdOf(shop));
        // 无论谁建，类别永远是 PLAYER
        assertThat(data(asPlayer).get("characterKind")).isEqualTo("PLAYER");
        assertThat(data(asShop).get("characterKind")).isEqualTo("PLAYER");
    }

    @Test
    void anonymousIsUnauthorized() {
        ResponseEntity<Map> create = post("/api/characters", Map.of("characterName", "匿名"), null);
        assertThat(create.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(create.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());

        assertThat(get("/api/characters/mine", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    // ---------- 权限：只有归属方 ----------

    /** 别人的卡**不可见 → 40406**（403 等于承认"这东西存在"）。 */
    @Test
    void otherPlayerCannotReadMyCard() {
        String mine = newPlayer("ro1");
        String other = newPlayer("ro2");
        String cardId = createCard(mine, "只有我看得见");

        ResponseEntity<Map> asMine = get("/api/characters/" + cardId, mine);
        assertThat(asMine.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(asMine).get("characterId")).isEqualTo(cardId);

        ResponseEntity<Map> asOther = get("/api/characters/" + cardId, other);
        assertThat(asOther.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(asOther.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());
    }

    /** **店家也看不到玩家的卡**（§14.2：权限=归属方，与 NPC 那边的"店家专属"正好相反）。 */
    @Test
    void shopCannotReadPlayersCard() {
        String player = newPlayer("shopread");
        String shop = createShopAndLogin("it_pc_shopread2_" + suffix);
        String cardId = createCard(player, "玩家自己的卡");

        ResponseEntity<Map> resp = get("/api/characters/" + cardId, shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());
        // 写也一样进不去
        assertThat(put("/api/characters/" + cardId, Map.of("characterName", "店家想改"), shop)
                .getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    /** 可见但非归属方的**写** → 40302（与读的 404 分开，前端才能给不同提示）。 */
    @Test
    void otherPlayerCannotWriteMyCard() {
        String mine = newPlayer("wo1");
        String other = newPlayer("wo2");
        String cardId = createCard(mine, "别人改不动");

        ResponseEntity<Map> put = put("/api/characters/" + cardId,
                Map.of("characterName", "被改了"), other);
        assertThat(put.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(put.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());

        assertThat(post("/api/characters/" + cardId + "/disable", null, other).getBody().get("code"))
                .isEqualTo(ErrorCode.NOT_OWNER.code());
        assertThat(post("/api/characters/" + cardId + "/transfer",
                Map.of("toUserId", userIdOf(other)), other).getBody().get("code"))
                .isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    @Test
    void unknownCardIs40406() {
        String token = newPlayer("ghost");
        String ghost = "it_no_such_card_" + suffix;

        ResponseEntity<Map> read = get("/api/characters/" + ghost, token);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(read.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());

        ResponseEntity<Map> write = put("/api/characters/" + ghost, Map.of("characterName", "x"), token);
        assertThat(write.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(write.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());
    }

    // ---------- 编辑 / 启停 ----------

    /**
     * 批次 105（用户 2026-11-18）：**玩家卡的角色名 / 性别 / 种族不可修改**——
     * 角色卡详情页只保留「立绘 / 角色介绍」两个可编辑项。
     *
     * <p>判据：改这三项 → 400 / 40000 且 message 点名；传**相同值**放行（幂等补丁）；
     * 立绘与角色介绍照常可改。NPC 不受影响（见 CharacterFlowTest 的改名用例）。
     */
    @Test
    void ownerCanOnlyUpdatePortraitAndBackground() {
        String token = newPlayer("upd");
        String raceA = seedRace();
        // 第二种族必须**真实存在且与 raceA 不同**：seedRace() 是共享夹具（两次调用同值），
        // 这里用管理员现建一个，否则「改种族」会被当成「同值补丁」放行（本用例就测不出锁）。
        String raceAdmin = createUserAndLogin("it_pc_raceadm_" + suffix, Roles.ADMIN);
        String raceB = data(post("/api/races", Map.of("raceName", "玩家卡第二种族_" + suffix), raceAdmin))
                .get("raceId").toString();
        ResponseEntity<Map> created = post("/api/characters", Map.of(
                "characterName", "原名", "gender", "F", "raceId", raceA,
                "portraitUrl", "https://example.com/old.png", "background", "老介绍"), token);
        String cardId = data(created).get("characterId").toString();

        // 可改：角色介绍
        ResponseEntity<Map> bg = put("/api/characters/" + cardId,
                Map.of("background", "新介绍"), token);
        assertThat(bg.getStatusCode()).as("改角色介绍应放行：%s", bg.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(bg).get("background")).isEqualTo("新介绍");
        assertThat(data(bg).get("characterName")).isEqualTo("原名");
        assertThat(data(bg).get("gender")).isEqualTo("F");
        assertThat(data(bg).get("raceId")).isEqualTo(raceA);

        // 可改：立绘
        ResponseEntity<Map> portrait = put("/api/characters/" + cardId,
                Map.of("portraitUrl", "https://example.com/new.png"), token);
        assertThat(portrait.getStatusCode()).as("改立绘应放行").isEqualTo(HttpStatus.OK);
        assertThat(data(portrait).get("portraitUrl")).isEqualTo("https://example.com/new.png");

        // 不可改：角色名 / 性别 / 种族 → 400 / 40000，message 点名
        assertImmutable(cardId, token, Map.of("characterName", "改名了"), "角色名不可修改");
        assertImmutable(cardId, token, Map.of("gender", "M"), "性别不可修改");
        assertImmutable(cardId, token, Map.of("raceId", raceB), "种族不可修改");

        // 传相同值 = 没有改动 → 放行（不能把幂等补丁当修改拒掉）
        ResponseEntity<Map> same = put("/api/characters/" + cardId, Map.of(
                "characterName", "原名", "gender", "F", "raceId", raceA,
                "background", "新介绍", "portraitUrl", "https://example.com/new.png"), token);
        assertThat(same.getStatusCode()).as("三项同值应放行：%s", same.getBody()).isEqualTo(HttpStatus.OK);

        Map<String, Object> body = data(same);
        assertThat(body.get("characterName")).isEqualTo("原名");
        assertThat(body.get("gender")).isEqualTo("F");
        assertThat(body.get("raceId")).isEqualTo(raceA);
        assertThat(body.get("background")).isEqualTo("新介绍");
        assertThat(body.get("userId")).isEqualTo(userIdOf(token));
        assertThat(body.get("characterKind")).isEqualTo("PLAYER");
    }

    /** 玩家卡三项身份字段的负控断言（400 / 40000 + message 点名）。 */
    private void assertImmutable(String cardId, String token, Map<String, Object> patch, String messagePart) {
        ResponseEntity<Map> resp = put("/api/characters/" + cardId, patch, token);
        assertThat(resp.getStatusCode()).as("玩家卡身份字段不可修改：%s", resp.getBody())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(String.valueOf(resp.getBody().get("message"))).contains(messagePart);
    }

    /**
     * **改卡接口仍不收数值**（§28.2 第 4 条 / §88.1 效力边界）：请求体里塞 `level` / `exp` / `strength` /
     * `healthPoint` 也不进库、不进值。这张卡建卡时没给数值——批次 83 / D104 起等级由服务端固定为 1
     * （契约 §80.1 R2），其余列仍全 `null`、**视图按 §88.2 读成 0**；
     * 「建卡带了数值、PUT 也改不动」的加强版见 {@link PlayerCharacterNumericFlowTest}。
     */
    @Test
    void updateDoesNotAcceptNumericFields() {
        String token = newPlayer("num");
        String cardId = createCard(token, "数值拒收");

        ResponseEntity<Map> resp = put("/api/characters/" + cardId, Map.of(
                "background", "改了介绍",
                "level", 99, "exp", 12345, "strength", 18, "healthPoint", 30), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("background")).isEqualTo("改了介绍");
        assertThat(body.get("characterName")).as("角色名不可改（本用例只验证数值被拒收）")
                .isEqualTo("数值拒收_" + suffix);
        assertThat(body.keySet()).as("字段集合不变").containsExactlyInAnyOrderElementsOf(CARD_FIELDS);
        assertThat(body.get("level")).as("请求里的数值字段不被读取；等级保持建卡时的固定 1").isEqualTo(1);
        assertThat(body.get("strength")).as("列仍 NULL → 视图按 §88.2 读成 0").isEqualTo(0);
        assertThat(numericColumnsWritten(cardId)).as("数值列只该有建卡固定写入的 level 一项").isOne();
    }

    @Test
    void ownerCanEnableAndDisable() {
        String token = newPlayer("st");
        String cardId = createCard(token, "启停测试");

        ResponseEntity<Map> disabled = post("/api/characters/" + cardId + "/disable", null, token);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(disabled).get("status")).isEqualTo("DISABLED");

        ResponseEntity<Map> enabled = post("/api/characters/" + cardId + "/enable", null, token);
        assertThat(enabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(enabled).get("status")).isEqualTo("ACTIVE");

        assertThat(jdbc.queryForObject("select status from public.t_character where character_id = ?",
                String.class, cardId)).isEqualTo("ACTIVE");
    }

    // ---------- 转让 ----------

    @Test
    void transferToAnotherPlayerSucceeds() {
        String from = newPlayer("tf1");
        String to = newPlayer("tf2");
        String cardId = createCard(from, "待转让的角色");
        String toUserId = userIdOf(to);

        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/transfer",
                Map.of("toUserId", toUserId), from);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("userId")).isEqualTo(toUserId);
        // 数据真的换了卡主，不是只换了响应字段
        assertThat(jdbc.queryForObject("select user_id from public.t_character where character_id = ?",
                String.class, cardId)).as("卡主必须真的换人").isEqualTo(toUserId);

        // 新卡主能看能改（批次 105 起角色名不可改，用角色介绍验证写权限）
        assertThat(get("/api/characters/" + cardId, to).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(put("/api/characters/" + cardId, Map.of("background", "新主人的介绍"), to)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        // 原卡主立刻失权：读 40406、写 40302
        assertThat(get("/api/characters/" + cardId, from).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        ResponseEntity<Map> oldOwnerWrite = put("/api/characters/" + cardId,
                Map.of("characterName", "老主人还想改"), from);
        assertThat(oldOwnerWrite.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(oldOwnerWrite.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    /** 接收方必须是**玩家**：转给店家 / 管理员 → 40000。 */
    @Test
    void cannotTransferToShopOrAdmin() {
        String from = newPlayer("tfshop1");
        String shop = createShopAndLogin("it_pc_tfshop2_" + suffix);
        String admin = createUserAndLogin("it_pc_tfadmin_" + suffix, Roles.ADMIN);
        String cardId = createCard(from, "只能转给玩家");

        ResponseEntity<Map> toShop = post("/api/characters/" + cardId + "/transfer",
                Map.of("toUserId", userIdOf(shop)), from);
        assertThat(toShop.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(toShop.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        ResponseEntity<Map> toAdmin = post("/api/characters/" + cardId + "/transfer",
                Map.of("toUserId", userIdOf(admin)), from);
        assertThat(toAdmin.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(toAdmin.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 卡主没变：两次都被挡在门外
        assertThat(jdbc.queryForObject("select user_id from public.t_character where character_id = ?",
                String.class, cardId)).isEqualTo(userIdOf(from));
    }

    @Test
    void cannotTransferToSelf() {
        String token = newPlayer("tfself");
        String cardId = createCard(token, "转给自己");

        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/transfer",
                Map.of("toUserId", userIdOf(token)), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    @Test
    void cannotTransferToMissingUser() {
        String token = newPlayer("tfmiss");
        String cardId = createCard(token, "转给不存在的账号");

        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/transfer",
                Map.of("toUserId", "it_no_such_user_" + suffix), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_FOUND.code());
    }

    // ---------- 列表：按类别分流 ----------

    /** `mine` 只出**我名下的玩家卡**：我的 NPC 卡、别人的玩家卡都不能混进来。 */
    @Test
    void mineShowsOnlyMyPlayerCards() {
        // 店家能同时拥有两类卡（NPC 卡 + 自己的玩家卡），正好用来验分流
        String shop = createShopAndLogin("it_pc_mine_" + suffix);
        String otherPlayer = newPlayer("mine2");
        String myPlayerCard = createCard(shop, "店家的玩家卡");
        String myNpcCard = data(post("/api/npc-characters",
                Map.of("characterName", "店家的NPC_" + suffix,
                        "gender", "M", "raceId", seedRace()), shop)).get("characterId").toString();
        String otherCard = createCard(otherPlayer, "别人的玩家卡");

        List<String> ids = dataList(get("/api/characters/mine", shop)).stream()
                .map(row -> row.get("characterId").toString())
                .toList();

        assertThat(ids).contains(myPlayerCard);
        assertThat(ids).doesNotContain(myNpcCard, otherCard);
    }

    /** 反向分流：NPC 卡走玩家卡接口**看不到**（与 NPC 接口里的 `kind=NPC` 过滤对称）。 */
    @Test
    void npcCardIsInvisibleThroughPlayerEndpoints() {
        String shop = createShopAndLogin("it_pc_npc_" + suffix);
        String npcCardId = data(post("/api/npc-characters",
                Map.of("characterName", "店家的NPC_" + suffix,
                        "gender", "M", "raceId", seedRace()), shop)).get("characterId").toString();

        ResponseEntity<Map> read = get("/api/characters/" + npcCardId, shop);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(read.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());

        ResponseEntity<Map> write = put("/api/characters/" + npcCardId,
                Map.of("characterName", "改不动"), shop);
        assertThat(write.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(write.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());
    }

    // ---------- 不可复制（应用层校验第 20 条）----------

    /**
     * **玩家卡一律不可复制**——本模块压根没有复制端点，所以 `/copy` 就是一个"没有这个路由"的 404。
     *
     * 断言状态码只是第一层；真正要守的是**语义**：复制不能凭空多出一张卡。
     * 哪天真加了复制端点，这条会先红——它不会再是"没有这个路由"的样子。
     */
    @Test
    void thereIsNoCopyEndpointForPlayerCards() {
        String token = newPlayer("cp");
        String cardId = createCard(token, "不可复制的卡");
        int before = countCards(userIdOf(token), "PLAYER");

        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/copy", null, token);

        assertThat(resp.getStatusCode()).as("没有这个路由 → 404").isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_FOUND.code());
        // 更硬的落点：复制路径**不能凭空多出一张卡**
        assertThat(countCards(userIdOf(token), "PLAYER")).as("复制不该产出新卡").isEqualTo(before);
    }

    /**
     * 另一半：**唯一的建卡路径只认调用者自己**——把 `userId` 塞进建卡请求体也变不出
     * 一张属于别人的卡，所以"把别人的卡抄一份走"在链路上没有入口。
     */
    @Test
    void creatingCannotMintACardForSomeoneElse() {
        String token = newPlayer("mint");
        String victim = newPlayer("mint2");

        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", "抄一份别人的",
                "gender", "M",
                "raceId", seedRace(),
                "userId", userIdOf(victim)), token);

        assertThat(data(resp).get("userId")).isEqualTo(userIdOf(token));
        assertThat(countCards(userIdOf(victim), "PLAYER")).as("受害者名下不该多出卡").isEqualTo(0);
    }

    // ---------- 辅助 ----------

    private String newPlayer(String label) {
        return createUserAndLogin("it_pc_" + label + "_" + suffix, Roles.PLAYER);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private String createCard(String token, String name) {
        ResponseEntity<Map> resp = post("/api/characters",
                Map.of("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", seedRace()), token);
        assertThat(resp.getStatusCode()).as("建玩家卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    private int countCards(String userId, String kind) {
        return jdbc.queryForObject(
                "select count(*) from public.t_character where user_id = ? and character_kind = ?",
                Integer.class, userId, kind);
    }

    /**
     * 那 17 个数值列里被写过的行数——**建卡不给数值时必须仍是 0**（§25.2 第 6 条；改卡接口不收数值）。
     */
    private int numericColumnsWritten(String characterId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_character where character_id = ? and ("
                        + " level is not null or exp is not null"
                        + " or profession_level is not null or profession_exp is not null"
                        + " or health_point is not null or max_health_point is not null"
                        + " or spirit_point is not null or max_spirit_point is not null"
                        + " or mind_point is not null or profession_point is not null"
                        + " or stamina_point is not null or max_stamina_point is not null"
                        + " or strength is not null or constitution is not null"
                        + " or spirit is not null or agility is not null or charm is not null)",
                Integer.class, characterId);
    }

    /** 造一条真实的种族定义——`T_RACE` 没有种子数据，但 `raceId` 必须真实存在。 */
    private String seedRace() {
        return fixtureRaceId();
    }
}

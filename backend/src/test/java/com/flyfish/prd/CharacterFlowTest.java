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
 * NPC 角色卡链的端到端测试（契约 §5）。
 *
 * 这是**应用层校验第 13 条**（角色卡只能被卡主修改）与**第 8 条**（引用的对象必须真实存在）
 * 第一次落到角色卡上的地方；也是"不可见即 404"这条口径第二次被验证
 * （第一次是内容的可见性，见 {@link ScenarioFlowTest}）。
 *
 * 数据一律用 {@link AbstractApiTest#suffix} 隔离：所有子类共用一个库，不能假设库是空的。
 * `T_RACE` / `T_PROFESSION` 没有种子数据，所以本类自己插定义行来验证"引用真实存在"的正向路径。
 */
class CharacterFlowTest extends AbstractApiTest {

    // ---------- 建卡 ----------

    @Test
    void shopCanCreateNpcAndServerFillsOwnerAndKind() {
        String token = createShopAndLogin("it_npc_mk_" + suffix);
        String raceId = seedRace();
        String professionId = seedProfession();

        ResponseEntity<Map> resp = post("/api/npc-characters", Map.of(
                "characterName", "酒馆老板娘",
                "gender", "F",
                "raceId", raceId,
                "professionId", professionId,
                "portraitUrl", "https://example.com/npc.png",
                "background", "开了三十年的酒馆"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("characterName")).isEqualTo("酒馆老板娘");
        assertThat(body.get("gender")).isEqualTo("F");
        assertThat(body.get("raceId")).isEqualTo(raceId);
        assertThat(body.get("professionId")).isEqualTo(professionId);
        // 卡主与类别**由服务端填**，请求体里根本没有这两项
        assertThat(body.get("userId")).isEqualTo(userIdOf(token));
        assertThat(body.get("characterKind")).isEqualTo("NPC");
        assertThat(body.get("characterId")).isNotNull();
        assertThat(body.get("createdAt")).isNotNull();
        // （契约 §25.4）：数值 17 项**进响应**；不带数值的旧请求里**列**仍 NULL、
        // 视图按批次 95 / §88.2 读出 0。逐项的按 0 判定归 NpcCharacterNumericFlowTest 的 B2。
        assertThat(body.keySet()).contains(
                "level", "exp", "professionLevel", "professionExp",
                "healthPoint", "maxHealthPoint", "spiritPoint", "maxSpiritPoint",
                "mindPoint", "professionPoint", "staminaPoint", "maxStaminaPoint",
                "strength", "constitution", "spirit", "agility", "charm");
    }

    /**
     * 请求体里塞 `userId` / `status` 也没用——服务端不认这两项。
     *
     * <p>（D164 / 契约 §134）**`characterKind` 变了**：它现在是建卡的可选入参（`NPC` / `FIXED_BUILDING`），
     * 所以要冒充成**玩家卡**（`PLAYER`）会被 `40000` 拒；`userId` / `status` 仍然被忽略。
     */
    @Test
    void requestCannotDeclareOwnerStatusOrPlayerKind() {
        String token = createShopAndLogin("it_npc_forge_" + suffix);
        String other = createShopAndLogin("it_npc_forge2_" + suffix);

        // 想冒充玩家卡 → 40000（玩家卡走 /api/characters）
        ResponseEntity<Map> forged = post("/api/npc-characters", Map.of(
                "characterName", "想冒充的卡",
                "gender", "M",
                "raceId", seedRace(),
                "characterKind", "PLAYER"), token);
        assertThat(forged.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(forged.getBody().get("code")).isEqualTo(40000);

        // 卡主与状态仍由服务端定：塞了也不认
        ResponseEntity<Map> resp = post("/api/npc-characters", Map.of(
                "characterName", "正常卡",
                "gender", "M",
                "raceId", seedRace(),
                "userId", userIdOf(other),
                "status", "ACTIVE"), token);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("userId")).isEqualTo(userIdOf(token));
        assertThat(body.get("characterKind")).isEqualTo("NPC");
        assertThat(body.get("status")).isEqualTo("DRAFT");
    }

    /** **数值列一律不写**：新建的卡在库里 17 个数值列全是 null。 */
    @Test
    void numericColumnsAreNeverWritten() {
        String token = createShopAndLogin("it_npc_num_" + suffix);
        String cardId = createNpc(token, "数值不写");

        Integer written = jdbc.queryForObject(
                "select count(*) from public.t_character where character_id = ? and ("
                        + " level is not null or exp is not null"
                        + " or profession_level is not null or profession_exp is not null"
                        + " or health_point is not null or max_health_point is not null"
                        + " or spirit_point is not null or max_spirit_point is not null"
                        + " or mind_point is not null or profession_point is not null"
                        + " or stamina_point is not null or max_stamina_point is not null"
                        + " or strength is not null or constitution is not null"
                        + " or spirit is not null or agility is not null or charm is not null)",
                Integer.class, cardId);

        assertThat(written).as("数值列一个都不该被写").isZero();
    }

    // ---------- 参数校验 ----------

    @Test
    void missingNameIsRejected() {
        String token = createShopAndLogin("it_npc_nn_" + suffix);

        // 完全没有 characterName
        ResponseEntity<Map> missing = post("/api/npc-characters", Map.of("gender", "F"), token);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missing.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 名字是空白也算缺失
        ResponseEntity<Map> blank = post("/api/npc-characters", Map.of("characterName", "   "), token);
        assertThat(blank.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(blank.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    @Test
    void tooLongNameIsRejected() {
        String token = createShopAndLogin("it_npc_len_" + suffix);

        // 补齐必填的 gender / raceId：否则缺失必填项也会 400，判据就分不清是谁拒的
        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", "名".repeat(201),
                        "gender", "M", "raceId", seedRace()), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    /** **校验第 8 条**：引用了不存在的种族 → 40400，而不是"建成功了但挂在一个不存在的种族上"。 */
    @Test
    void unknownRaceIdIsRejected() {
        String token = createShopAndLogin("it_npc_race_" + suffix);

        // gender 必须给全，否则会先在必填校验上翻成 400，走不到种族存在性这一条
        ResponseEntity<Map> resp = post("/api/npc-characters", Map.of(
                "characterName", "不存在的种族",
                "gender", "M",
                "raceId", "it_missing_race_" + suffix), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_FOUND.code());
    }

    @Test
    void unknownProfessionIdIsRejected() {
        String token = createShopAndLogin("it_npc_prof_" + suffix);

        // 两个必填项都填合法值：否则会先在必填校验上翻成 400，走不到职业存在性这一条
        ResponseEntity<Map> resp = post("/api/npc-characters", Map.of(
                "characterName", "不存在的职业",
                "gender", "M",
                "raceId", seedRace(),
                "professionId", "it_missing_prof_" + suffix), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_FOUND.code());
    }

    // ---------- 谁能写 ----------

    /**
     * NPC 这条线**读写都拒玩家**（40300）：5 个写接口一直是；**2 个读接口从 2026-10-11 起也收紧**
     * （用户要求「玩家不能有这些权限」）。玩家的卡走 `/api/characters`，不在这条线上。
     */
    @Test
    void playerIsRejectedOnEveryNpcEndpoint() {
        String shop = createShopAndLogin("it_npc_pw1_" + suffix);
        String player = createUserAndLogin("it_npc_pw2_" + suffix, Roles.PLAYER);
        String cardId = createNpc(shop, "玩家的目标");
        String shopUserId = userIdOf(shop);

        // 请求体给全必填项：`@Valid` 的参数绑定发生在 `@PreAuthorize` 之前，
        // 缺必填会先翻成 40000，这条就测不到 40300 了
        assertForbidden(post("/api/npc-characters",
                Map.of("characterName", "玩家想建的 NPC",
                        "gender", "M", "raceId", seedRace()), player));
        assertForbidden(put("/api/npc-characters/" + cardId, Map.of("characterName", "玩家想改的"), player));
        assertForbidden(post("/api/npc-characters/" + cardId + "/enable", null, player));
        assertForbidden(post("/api/npc-characters/" + cardId + "/disable", null, player));
        assertForbidden(post("/api/npc-characters/" + cardId + "/transfer",
                Map.of("toUserId", shopUserId), player));

        // 读接口同样拒玩家——NPC 是店家专属模块
        assertForbidden(get("/api/npc-characters", player));
        assertForbidden(get("/api/npc-characters/" + cardId, player));
    }

    @Test
    void anonymousCannotCreateNpc() {
        ResponseEntity<Map> resp = post("/api/npc-characters", Map.of("characterName", "匿名"), null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }

    /** 管理员是特殊的店家（决策 24），所以能建 NPC。 */
    @Test
    void adminCanCreateNpc() {
        String token = createUserAndLogin("it_npc_admin_" + suffix, Roles.ADMIN);

        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", "管理员建的 NPC",
                        "gender", "M", "raceId", seedRace()), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("characterKind")).isEqualTo("NPC");
    }

    // ---------- 归属：读 404 / 写 40302 ----------

    /** 卡主看得到自己的卡；**别人的卡一律 404**——403 等于承认"这东西存在"。 */
    @Test
    void otherShopSeesNotFoundNotForbidden() {
        String owner = createShopAndLogin("it_npc_ro1_" + suffix);
        String other = createShopAndLogin("it_npc_ro2_" + suffix);
        String cardId = createNpc(owner, "只有卡主看得见");

        ResponseEntity<Map> mine = get("/api/npc-characters/" + cardId, owner);
        assertThat(mine.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(mine).get("characterId")).isEqualTo(cardId);

        ResponseEntity<Map> theirs = get("/api/npc-characters/" + cardId, other);
        assertThat(theirs.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(theirs.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());
    }

    @Test
    void otherShopCannotUpdateMyNpc() {
        String owner = createShopAndLogin("it_npc_up1_" + suffix);
        String other = createShopAndLogin("it_npc_up2_" + suffix);
        String cardId = createNpc(owner, "别人的卡改不动");

        ResponseEntity<Map> resp = put("/api/npc-characters/" + cardId,
                Map.of("characterName", "被改了"), other);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        // 40302「只能修改自己创建的内容」——与 40300「不是店家」区分开，前端才能给不同提示
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    @Test
    void otherShopCannotToggleMyNpcStatus() {
        String owner = createShopAndLogin("it_npc_tg1_" + suffix);
        String other = createShopAndLogin("it_npc_tg2_" + suffix);
        String cardId = createNpc(owner, "别人的卡停不动");

        assertForbidden(post("/api/npc-characters/" + cardId + "/disable", null, other),
                ErrorCode.NOT_OWNER.code());
        assertForbidden(post("/api/npc-characters/" + cardId + "/enable", null, other),
                ErrorCode.NOT_OWNER.code());
    }

    @Test
    void otherShopCannotTransferMyNpc() {
        String owner = createShopAndLogin("it_npc_to1_" + suffix);
        String other = createShopAndLogin("it_npc_to2_" + suffix);
        String cardId = createNpc(owner, "别人的卡转不走");

        ResponseEntity<Map> resp = post("/api/npc-characters/" + cardId + "/transfer",
                Map.of("toUserId", userIdOf(other)), other);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    @Test
    void missingCardIsNotFound() {
        String token = createShopAndLogin("it_npc_miss_" + suffix);

        ResponseEntity<Map> read = get("/api/npc-characters/it_does_not_exist", token);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(read.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());

        ResponseEntity<Map> write = put("/api/npc-characters/it_does_not_exist",
                Map.of("characterName", "x"), token);
        assertThat(write.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(write.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());
    }

    // ---------- 改卡 ----------

    /** 「只改非空项」：没传的字段保持原样，不是被清空。 */
    @Test
    void updateOnlyTouchesProvidedFields() {
        String shop = createShopAndLogin("it_npc_upd_" + suffix);
        String raceId = seedRace();
        ResponseEntity<Map> created = post("/api/npc-characters", Map.of(
                "characterName", "原名", "gender", "F", "raceId", raceId,
                "portraitUrl", "https://example.com/old.png", "background", "老介绍"), shop);
        String cardId = data(created).get("characterId").toString();

        ResponseEntity<Map> resp = put("/api/npc-characters/" + cardId,
                Map.of("characterName", "改名了"), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("characterName")).isEqualTo("改名了");
        assertThat(body.get("gender")).isEqualTo("F");
        assertThat(body.get("raceId")).isEqualTo(raceId);
        assertThat(body.get("portraitUrl")).isEqualTo("https://example.com/old.png");
        assertThat(body.get("background")).isEqualTo("老介绍");
        // 卡主与类别不会因为"改"而变化
        assertThat(body.get("userId")).isEqualTo(userIdOf(shop));
        assertThat(body.get("characterKind")).isEqualTo("NPC");
    }

    /** 「改」也是写引用：新的 raceId 同样要真实存在（校验第 8 条）。 */
    @Test
    void updateWithUnknownRaceIdIsRejected() {
        String shop = createShopAndLogin("it_npc_upr_" + suffix);
        String cardId = createNpc(shop, "改名换种族");

        ResponseEntity<Map> resp = put("/api/npc-characters/" + cardId,
                Map.of("raceId", "it_missing_race_" + suffix), shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_FOUND.code());
    }

    // ---------- 启用 / 停用 ----------

    @Test
    void enableAndDisableToggleStatus() {
        String shop = createShopAndLogin("it_npc_st_" + suffix);
        String cardId = createNpc(shop, "启停测试");

        ResponseEntity<Map> disabled = post("/api/npc-characters/" + cardId + "/disable", null, shop);
        assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(disabled).get("status")).isEqualTo("DISABLED");

        ResponseEntity<Map> enabled = post("/api/npc-characters/" + cardId + "/enable", null, shop);
        assertThat(enabled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(enabled).get("status")).isEqualTo("ACTIVE");

        // 状态真的落库了，不只是响应里回显
        assertThat(jdbc.queryForObject(
                "select status from public.t_character where character_id = ?", String.class, cardId))
                .isEqualTo("ACTIVE");
    }

    // ---------- 转让（Q-45）----------

    @Test
    void transferToShopMovesOwnershipImmediately() {
        String from = createShopAndLogin("it_npc_tf1_" + suffix);
        String to = createShopAndLogin("it_npc_tf2_" + suffix);
        String cardId = createNpc(from, "待转让的 NPC");
        String toUserId = userIdOf(to);

        ResponseEntity<Map> resp = post("/api/npc-characters/" + cardId + "/transfer",
                Map.of("toUserId", toUserId), from);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("userId")).isEqualTo(toUserId);
        // **数据也要跟着改**，只换响应字段不算数
        assertThat(jdbc.queryForObject(
                "select user_id from public.t_character where character_id = ?", String.class, cardId))
                .as("卡主必须真的换成接收方").isEqualTo(toUserId);

        // 新卡主能看能改
        assertThat(get("/api/npc-characters/" + cardId, to).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(put("/api/npc-characters/" + cardId,
                Map.of("characterName", "新卡主改名"), to).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 原卡主立刻失权：读 404、写 40302
        assertThat(get("/api/npc-characters/" + cardId, from).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        ResponseEntity<Map> oldOwnerWrite = put("/api/npc-characters/" + cardId,
                Map.of("characterName", "老卡主还想改"), from);
        assertThat(oldOwnerWrite.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(oldOwnerWrite.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    /** 接收方必须是店家——转给玩家不行。 */
    @Test
    void cannotTransferToPlayer() {
        String from = createShopAndLogin("it_npc_tp1_" + suffix);
        String player = createUserAndLogin("it_npc_tp2_" + suffix, Roles.PLAYER);
        String cardId = createNpc(from, "转给玩家的卡");

        ResponseEntity<Map> resp = post("/api/npc-characters/" + cardId + "/transfer",
                Map.of("toUserId", userIdOf(player)), from);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    @Test
    void cannotTransferToMissingUser() {
        String from = createShopAndLogin("it_npc_tm_" + suffix);
        String cardId = createNpc(from, "转给不存在的账号");

        ResponseEntity<Map> resp = post("/api/npc-characters/" + cardId + "/transfer",
                Map.of("toUserId", "it_no_such_user_" + suffix), from);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_FOUND.code());
    }

    @Test
    void transferWithoutTargetIsRejected() {
        String from = createShopAndLogin("it_npc_tn_" + suffix);
        String cardId = createNpc(from, "没写接收方");

        ResponseEntity<Map> resp = post("/api/npc-characters/" + cardId + "/transfer",
                Map.of("toUserId", "  "), from);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    // ---------- 我的列表 ----------

    /** 「我的 NPC」= 卡主是我 **且** `kind=NPC`：别人的卡与我的玩家角色卡都不能混进来。 */
    @Test
    void myListContainsOnlyMyNpcCards() {
        String mine = createShopAndLogin("it_npc_ls1_" + suffix);
        String theirs = createShopAndLogin("it_npc_ls2_" + suffix);
        String myNpc = createNpc(mine, "我的 NPC");
        String theirNpc = createNpc(theirs, "别人的 NPC");
        // 同一个卡主名下的「玩家角色」也不能出现在 NPC 列表里
        String myPlayerCard = "it_pc_" + suffix;
        insertRawCharacter(myPlayerCard, userIdOf(mine), "PLAYER", "我的玩家角色");

        List<String> ids = dataList(get("/api/npc-characters", mine)).stream()
                .map(row -> row.get("characterId").toString())
                .toList();

        assertThat(ids).contains(myNpc);
        assertThat(ids).doesNotContain(theirNpc, myPlayerCard);
    }

    /**
     * 玩家角色卡（`kind=PLAYER`）在这个模块里一律按"不存在"处理——**本期只做 NPC**，
     * 玩家角色卡的接口要等数值规则定稿（Q-04/05/06/08）。
     */
    @Test
    void playerKindCardIsInvisibleThroughNpcEndpoints() {
        String shop = createShopAndLogin("it_npc_pk_" + suffix);
        String playerCard = "it_pc2_" + suffix;
        insertRawCharacter(playerCard, userIdOf(shop), "PLAYER", "店家名下的玩家角色");

        ResponseEntity<Map> resp = get("/api/npc-characters/" + playerCard, shop);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());
    }

    // ---------- 辅助 ----------

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private String createNpc(String token, String name) {
        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", name, "gender", "M", "raceId", seedRace()), token);
        assertThat(resp.getStatusCode()).as("建 NPC 应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    private void assertForbidden(ResponseEntity<Map> resp) {
        assertForbidden(resp, ErrorCode.FORBIDDEN.code());
    }

    private void assertForbidden(ResponseEntity<Map> resp, int expectedCode) {
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(expectedCode);
    }

    /** 造一条真实的种族定义——`T_RACE` 没有种子数据，但 `raceId` 必须真实存在。 */
    private String seedRace() {
        return fixtureRaceId();
    }

    private String seedProfession() {
        String professionId = "it_prof_" + suffix;
        jdbc.update("insert into public.t_profession "
                        + "(profession_id, profession_name, status) values (?, ?, 'ENABLED')",
                professionId, "测试职业");
        return professionId;
    }

    /** 直接落一张卡（用来造"玩家角色卡"这类本模块接口不产生的数据）。 */
    private void insertRawCharacter(String characterId, String userId, String kind, String name) {
        jdbc.update("insert into public.t_character "
                        + "(character_id, user_id, character_kind, character_name, status) "
                        + "values (?, ?, ?, ?, 'ACTIVE')",
                characterId, userId, kind, name);
    }
}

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
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 店家 / 管理员把技能、天赋发放给玩家的端到端测试（接口契约 §100.2 / §100.3、业务规则 §52 R1~R4）。
 *
 * 覆盖（一条判据一个用例，与 §100.3 的判序逐条对应）：
 *
 * | 判据 | 用例 |
 * |---|---|
 * | 店家发技能给同组玩家 → 200，产物是玩家清单里的 `PENDING` 凭据 | {@link #shopGrantsSkillToSameGroupPlayer()} |
 * | 店家发天赋给同组玩家 → 同上（天赋侧端点与技能侧对称） | {@link #shopGrantsTalentToSameGroupPlayer()} |
 * | 管理员发给别组玩家 / 无组玩家 → 200（§52 R2：不受组闸限制） | {@link #adminGrantsToPlayersOfAnyGroup()} |
 * | 店家发给别组玩家 → `40308` 且一行不落 | {@link #shopCannotGrantToPlayerOfAnotherGroup()} |
 * | 目标必须是玩家：同组店家 / 管理员 → `40000`，不存在 → `40400`；整批拒绝 | {@link #targetMustBePlayerAccount()} |
 * | 定义必须可见（`40423` / `40422`）且启用（`40000`） | {@link #definitionMustBeVisibleAndEnabled()} |
 * | 重复发放 → 跳过 `ALREADY_OWNED`，不增行（`PENDING` / `GRANTED` 任意状态） | {@link #duplicateGrantIsSkippedNotFailed()} |
 * | 多选两名玩家 → `grantedCount = 2`，按请求顺序输出 | {@link #grantsToMultiplePlayersInRequestOrder()} |
 * | 其中一名已有 → `granted 1 + skipped 1`，其余照发 | {@link #alreadyOwnedPlayerIsSkippedAndRestStillGranted()} |
 * | 玩家调用 `40300`、匿名 401 | {@link #playersAndAnonymousCannotGrant()} |
 * | `playerIds` 形状（缺 body / 空数组 / 超 200）→ `40000` | {@link #requestShapeIsValidated()} |
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：断言只针对本用例现造的 id，
 * 不假设库里只有自己的数据。
 */
class AbilityGrantToPlayersFlowTest extends AbstractApiTest {

    // ==================== ① 店家发技能给同组玩家 ====================

    /**
     * 店家把**自己创建、同组可见**的技能发给同组玩家 → 200；回执 1 人、0 跳过；
     * 库里是一行 `PENDING` 凭据（归属目标玩家、`trade_id` 空、还没授予到卡），
     * 玩家自己的「我已拥有」立刻能看到它（§100.1 q1 = A：发到清单，不落卡）。
     */
    @Test
    void shopGrantsSkillToSameGroupPlayer() {
        UserRef admin = admin();
        String group = createShopGroup(admin.token(), "发放组A-" + suffix);
        UserRef shop = createShop("it_agp_s_" + suffix, group);
        UserRef player = createPlayer("it_agp_p_" + suffix, group);
        String skill = createSkill(shop.token(), "发放技能-" + suffix);

        ResponseEntity<Map> resp = post("/api/skills/" + skill + "/grant",
                playerIdsBody(List.of(player.userId())), shop.token());
        assertThat(resp.getStatusCode()).as("发放应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);

        Map<String, Object> view = data(resp);
        assertThat(view.get("abilityType")).isEqualTo("SKILL");
        assertThat(view.get("abilityId")).isEqualTo(skill);
        assertThat(view.get("grantedCount")).isEqualTo(1);
        assertThat(view.get("skippedCount")).isEqualTo(0);
        List<Map<String, Object>> granted = rowsOf(view, "granted");
        assertThat(granted).hasSize(1);
        String grantId = String.valueOf(granted.get(0).get("grantId"));
        assertThat(granted.get(0).get("playerId")).isEqualTo(player.userId());
        // playerName 取昵称；夹具的昵称 = 登录名
        assertThat(granted.get(0).get("playerName")).isEqualTo("it_agp_p_" + suffix);
        assertThat(rowsOf(view, "skipped")).isEmpty();

        // §100.3 ⑧：产物是 PENDING 凭据，不写交易、不写授予落点
        Map<String, Object> row = jdbcRow("t_ability_grant", "grant_id", grantId);
        assertThat(row.get("OWNER_USER_ID")).isEqualTo(player.userId());
        assertThat(row.get("ABILITY_TYPE")).isEqualTo("SKILL");
        assertThat(row.get("ABILITY_ID")).isEqualTo(skill);
        assertThat(row.get("STATUS")).isEqualTo("PENDING");
        assertThat(row.get("TRADE_ID")).isNull();
        assertThat(row.get("GRANTED_CHARACTER_ID")).isNull();

        // 玩家「我已拥有」里能看到这条 PENDING（§100.6 第 3 步的前提）
        Map<String, Object> mine = mineRow(player, grantId);
        assertThat(mine.get("status")).isEqualTo("PENDING");
        assertThat(mine.get("abilityName")).isEqualTo("发放技能-" + suffix);
    }

    // ==================== ② 店家发天赋给同组玩家 ====================

    /** 天赋侧端点与技能侧对称：店家发自己创建的天赋给同组玩家 → 200，玩家清单里 `PENDING`。 */
    @Test
    void shopGrantsTalentToSameGroupPlayer() {
        UserRef admin = admin();
        String group = createShopGroup(admin.token(), "发放组B-" + suffix);
        UserRef shop = createShop("it_agp_tal_s_" + suffix, group);
        UserRef player = createPlayer("it_agp_tal_p_" + suffix, group);
        String talent = createTalent(shop.token(), "发放天赋-" + suffix);

        ResponseEntity<Map> resp = post("/api/talents/" + talent + "/grant",
                playerIdsBody(List.of(player.userId())), shop.token());
        assertThat(resp.getStatusCode()).as("发放应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);

        Map<String, Object> view = data(resp);
        assertThat(view.get("abilityType")).isEqualTo("TALENT");
        assertThat(view.get("abilityId")).isEqualTo(talent);
        assertThat(view.get("grantedCount")).isEqualTo(1);
        assertThat(view.get("skippedCount")).isEqualTo(0);
        String grantId = String.valueOf(rowsOf(view, "granted").get(0).get("grantId"));

        Map<String, Object> row = jdbcRow("t_ability_grant", "grant_id", grantId);
        assertThat(row.get("OWNER_USER_ID")).isEqualTo(player.userId());
        assertThat(row.get("ABILITY_TYPE")).isEqualTo("TALENT");
        assertThat(row.get("STATUS")).isEqualTo("PENDING");
        assertThat(row.get("TRADE_ID")).isNull();

        Map<String, Object> mine = mineRow(player, grantId);
        assertThat(mine.get("status")).isEqualTo("PENDING");
        assertThat(mine.get("abilityName")).isEqualTo("发放天赋-" + suffix);
    }

    // ==================== ③ 管理员发放给任意玩家 ====================

    /**
     * 管理员跳过 ⑤⑥ 两步（§100.3 / 业务规则 §52 R2）：一次发给**别组玩家**与**无组玩家**都成功。
     * 定义是店家建在 A 组的——管理员不受「定义创建者的组」与「目标玩家的组」限制。
     * 第二名玩家的昵称非空白 → 回执 `playerName` 必须取昵称（§100.2）。
     */
    @Test
    void adminGrantsToPlayersOfAnyGroup() {
        UserRef admin = admin();
        String groupA = createShopGroup(admin.token(), "发放组C-" + suffix);
        String groupB = createShopGroup(admin.token(), "发放组D-" + suffix);
        UserRef shopA = createShop("it_agp_adm_s_" + suffix, groupA);
        UserRef playerB = createPlayer("it_agp_adm_pb_" + suffix, groupB);
        UserRef noGroupPlayer = createPlayer("it_agp_adm_pn_" + suffix, "无组玩家昵称-" + suffix, null);
        String skill = createSkill(shopA.token(), "管理员发放技能-" + suffix);

        Map<String, Object> view = data(post("/api/skills/" + skill + "/grant",
                playerIdsBody(List.of(playerB.userId(), noGroupPlayer.userId())), admin.token()));
        assertThat(view.get("grantedCount")).isEqualTo(2);
        assertThat(view.get("skippedCount")).isEqualTo(0);
        List<Map<String, Object>> granted = rowsOf(view, "granted");
        assertThat(idsOf(granted, "playerId"))
                .containsExactly(playerB.userId(), noGroupPlayer.userId());
        assertThat(granted.get(1).get("playerName")).as("昵称非空白用昵称")
                .isEqualTo("无组玩家昵称-" + suffix);

        // 两名玩家各自在自己的清单里看到这条凭据
        for (UserRef player : List.of(playerB, noGroupPlayer)) {
            assertThat(dataList(get("/api/ability-grants", player.token())))
                    .anyMatch(row -> skill.equals(row.get("abilityId")));
        }
    }

    // ==================== ④ 店家发给别组玩家 ====================

    /** 目标玩家在别的组 → `40308`（业务规则 §52 R2），且不落行（整批拒绝）。 */
    @Test
    void shopCannotGrantToPlayerOfAnotherGroup() {
        UserRef admin = admin();
        String groupA = createShopGroup(admin.token(), "发放组E-" + suffix);
        String groupB = createShopGroup(admin.token(), "发放组F-" + suffix);
        UserRef shopA = createShop("it_agp_x_s_" + suffix, groupA);
        UserRef playerB = createPlayer("it_agp_x_pb_" + suffix, groupB);
        String skill = createSkill(shopA.token(), "跨组发放技能-" + suffix);

        int before = grantCount(playerB.userId());
        assertError(post("/api/skills/" + skill + "/grant",
                        playerIdsBody(List.of(playerB.userId())), shopA.token()),
                HttpStatus.FORBIDDEN, ErrorCode.ABILITY_GROUP_MISMATCH.code());
        assertThat(grantCount(playerB.userId())).as("跨组拒绝时一行都不落").isEqualTo(before);
    }

    // ==================== ⑤ 目标必须是玩家账号 ====================

    /**
     * 判序第 ④ 步：目标账号必须是 `PLAYER`。
     * 同组店家账号 / 管理员账号 → `40000`；账号不存在 → `40400`。
     * 最后一条是**整批拒绝**：合法玩家与店家账号同批提交 → `40000`，合法玩家也不落行（§100.3）。
     */
    @Test
    void targetMustBePlayerAccount() {
        UserRef admin = admin();
        String group = createShopGroup(admin.token(), "发放组G-" + suffix);
        UserRef shop = createShop("it_agp_t_s_" + suffix, group);
        UserRef otherShop = createShop("it_agp_t_s2_" + suffix, group);
        UserRef player = createPlayer("it_agp_t_p_" + suffix, group);
        String skill = createSkill(shop.token(), "目标校验技能-" + suffix);

        // 同组店家账号 → 40000（目标必须是玩家，与组无关）
        assertError(post("/api/skills/" + skill + "/grant",
                        playerIdsBody(List.of(otherShop.userId())), shop.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        // 管理员账号 → 40000
        assertError(post("/api/skills/" + skill + "/grant",
                        playerIdsBody(List.of(admin.userId())), shop.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        // 账号不存在 → 40400
        assertError(post("/api/skills/" + skill + "/grant",
                        playerIdsBody(List.of("it_agp_t_missing_" + suffix)), shop.token()),
                HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND.code());

        // 整批拒绝：合法玩家 + 店家账号 → 40000，且合法玩家一行都不落
        int before = grantCount(player.userId());
        assertError(post("/api/skills/" + skill + "/grant",
                        playerIdsBody(List.of(player.userId(), otherShop.userId())), shop.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertThat(grantCount(player.userId())).as("一个目标不合法 → 整批拒绝").isEqualTo(before);
    }

    // ==================== ⑥ 定义必须可见且启用 ====================

    /**
     * 判序第 ① 步：定义必须在调用者的可见范围内（§68.4 同一口径）——
     * 别组店家创建的定义对本站店家不可见 → `40423` / `40422`。
     * 判序第 ② 步：定义停用 → `40000`（文案「技能未启用，不能授予」/「天赋未启用，不能授予」）。
     * 两种失败都一行不落。
     */
    @Test
    void definitionMustBeVisibleAndEnabled() {
        UserRef admin = admin();
        String groupA = createShopGroup(admin.token(), "发放组H-" + suffix);
        String groupB = createShopGroup(admin.token(), "发放组I-" + suffix);
        UserRef shopA = createShop("it_agp_v_sa_" + suffix, groupA);
        UserRef shopB = createShop("it_agp_v_sb_" + suffix, groupB);
        UserRef playerA = createPlayer("it_agp_v_pa_" + suffix, groupA);
        String skillOfB = createSkill(shopB.token(), "别组技能-" + suffix);
        String talentOfB = createTalent(shopB.token(), "别组天赋-" + suffix);
        String skillOfA = createSkill(shopA.token(), "本组技能-" + suffix);
        String talentOfA = createTalent(shopA.token(), "本组天赋-" + suffix);

        // ① 别组店家的定义对 shopA 不可见：技能 40423 / 天赋 40422（与不存在同码）
        assertError(post("/api/skills/" + skillOfB + "/grant",
                        playerIdsBody(List.of(playerA.userId())), shopA.token()),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND.code());
        assertError(post("/api/talents/" + talentOfB + "/grant",
                        playerIdsBody(List.of(playerA.userId())), shopA.token()),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND.code());
        // 不存在的定义同一个码
        assertError(post("/api/skills/it_agp_v_missing_" + suffix + "/grant",
                        playerIdsBody(List.of(playerA.userId())), shopA.token()),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND.code());

        // ② 停用定义 → 40000（可见但不可发）
        assertThat(post("/api/skills/" + skillOfA + "/disable", null, shopA.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(post("/api/talents/" + talentOfA + "/disable", null, shopA.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertError(post("/api/skills/" + skillOfA + "/grant",
                        playerIdsBody(List.of(playerA.userId())), shopA.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertError(post("/api/talents/" + talentOfA + "/grant",
                        playerIdsBody(List.of(playerA.userId())), shopA.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        assertThat(grantCount(playerA.userId())).as("定义不合法时一行都不落").isZero();
    }

    // ==================== ⑦ 重复发放 = 跳过 ====================

    /**
     * 业务规则 §52 R4：目标已有该能力的凭据（**任意状态**）→ 跳过，`reason = ALREADY_OWNED`，
     * 不增行、不报错。这里先把第一条凭据走真实「授予到卡」变成 `GRANTED`，
     * 证明「任意状态」包括 `GRANTED`（加状态过滤的实现会在这里多落一行）。
     */
    @Test
    void duplicateGrantIsSkippedNotFailed() {
        UserRef admin = admin();
        String group = createShopGroup(admin.token(), "发放组J-" + suffix);
        UserRef shop = createShop("it_agp_dup_s_" + suffix, group);
        UserRef player = createPlayer("it_agp_dup_p_" + suffix, group);
        String skill = createSkill(shop.token(), "重复发放技能-" + suffix);

        Map<String, Object> first = data(post("/api/skills/" + skill + "/grant",
                playerIdsBody(List.of(player.userId())), shop.token()));
        assertThat(first.get("grantedCount")).isEqualTo(1);
        String grantId = String.valueOf(rowsOf(first, "granted").get(0).get("grantId"));

        // 玩家把凭据授予到自己的卡 → 凭据 GRANTED（复用 §98.2 的既有路径）
        String cardId = createPlayerCard(player.token(), "发放接收卡-" + suffix);
        assertThat(post("/api/ability-grants/" + grantId + "/grant",
                Map.of("characterId", cardId), player.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(jdbcRow("t_ability_grant", "grant_id", grantId).get("STATUS")).isEqualTo("GRANTED");

        // 再发一次 → 跳过，不增行
        Map<String, Object> second = data(post("/api/skills/" + skill + "/grant",
                playerIdsBody(List.of(player.userId())), shop.token()));
        assertThat(second.get("grantedCount")).isEqualTo(0);
        assertThat(second.get("skippedCount")).isEqualTo(1);
        assertThat(rowsOf(second, "granted")).isEmpty();
        List<Map<String, Object>> skipped = rowsOf(second, "skipped");
        assertThat(skipped).hasSize(1);
        assertThat(skipped.get(0).get("playerId")).isEqualTo(player.userId());
        assertThat(skipped.get(0).get("playerName")).isEqualTo("it_agp_dup_p_" + suffix);
        assertThat(skipped.get(0).get("reason")).isEqualTo("ALREADY_OWNED");
        assertThat(grantCount(player.userId())).as("重复发放不增行").isEqualTo(1);
    }

    // ==================== ⑧ 多选 ====================

    /** 一次选两名玩家 → 各落一行；`granted` 按请求顺序输出（§100.2）。 */
    @Test
    void grantsToMultiplePlayersInRequestOrder() {
        UserRef admin = admin();
        String group = createShopGroup(admin.token(), "发放组K-" + suffix);
        UserRef shop = createShop("it_agp_m_s_" + suffix, group);
        UserRef player1 = createPlayer("it_agp_m_p1_" + suffix, group);
        UserRef player2 = createPlayer("it_agp_m_p2_" + suffix, group);
        String skill = createSkill(shop.token(), "多选技能-" + suffix);

        Map<String, Object> view = data(post("/api/skills/" + skill + "/grant",
                playerIdsBody(List.of(player2.userId(), player1.userId())), shop.token()));
        assertThat(view.get("grantedCount")).isEqualTo(2);
        assertThat(view.get("skippedCount")).isEqualTo(0);
        assertThat(idsOf(rowsOf(view, "granted"), "playerId"))
                .as("按请求顺序输出（去重后保留首次出现的位置）")
                .containsExactly(player2.userId(), player1.userId());
        assertThat(grantCount(player1.userId())).isEqualTo(1);
        assertThat(grantCount(player2.userId())).isEqualTo(1);
    }

    /** 其中一名已有 → `granted 1 + skipped 1`，其余照发（§100.3：⑦ 是跳过，不是失败）。 */
    @Test
    void alreadyOwnedPlayerIsSkippedAndRestStillGranted() {
        UserRef admin = admin();
        String group = createShopGroup(admin.token(), "发放组L-" + suffix);
        UserRef shop = createShop("it_agp_mix_s_" + suffix, group);
        UserRef owned = createPlayer("it_agp_mix_p1_" + suffix, group);
        UserRef fresh = createPlayer("it_agp_mix_p2_" + suffix, group);
        String skill = createSkill(shop.token(), "混合发放技能-" + suffix);

        // 先发给 owned，制造「已拥有」
        data(post("/api/skills/" + skill + "/grant",
                playerIdsBody(List.of(owned.userId())), shop.token()));

        // 再按 [owned, fresh] 发：owned 跳过、fresh 照发
        Map<String, Object> view = data(post("/api/skills/" + skill + "/grant",
                playerIdsBody(List.of(owned.userId(), fresh.userId())), shop.token()));
        assertThat(view.get("grantedCount")).isEqualTo(1);
        assertThat(view.get("skippedCount")).isEqualTo(1);
        assertThat(idsOf(rowsOf(view, "granted"), "playerId")).containsExactly(fresh.userId());
        assertThat(idsOf(rowsOf(view, "skipped"), "playerId")).containsExactly(owned.userId());
        assertThat(idsOf(rowsOf(view, "skipped"), "reason")).containsExactly("ALREADY_OWNED");
        assertThat(grantCount(owned.userId())).as("跳过不增行").isEqualTo(1);
        assertThat(grantCount(fresh.userId())).isEqualTo(1);
    }

    // ==================== ⑨ 角色闸 ====================

    /** 玩家调用两个发放端点 → `40300`；匿名 → 401（`@PreAuthorize(Roles.SHOP_OR_ADMIN)` 的角色闸）。 */
    @Test
    void playersAndAnonymousCannotGrant() {
        UserRef admin = admin();
        String group = createShopGroup(admin.token(), "发放组M-" + suffix);
        UserRef shop = createShop("it_agp_r_s_" + suffix, group);
        UserRef player = createPlayer("it_agp_r_p_" + suffix, group);
        String skill = createSkill(shop.token(), "角色闸技能-" + suffix);
        String talent = createTalent(shop.token(), "角色闸天赋-" + suffix);
        List<String> ids = List.of(player.userId());

        assertError(post("/api/skills/" + skill + "/grant", playerIdsBody(ids), player.token()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.code());
        assertError(post("/api/talents/" + talent + "/grant", playerIdsBody(ids), player.token()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.code());

        ResponseEntity<Map> anonymous = post("/api/skills/" + skill + "/grant", playerIdsBody(ids), null);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(anonymous.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
        assertThat(grantCount(player.userId())).as("角色闸拦下时一行不落").isZero();
    }

    // ==================== ⑩ 请求形状 ====================

    /**
     * 判序第 ③ 步（§100.2）：`playerIds` 去重后必须是 1~200 个——
     * 缺请求体 / 空数组 / 超过 200 → `40000`；形状错误先于 ④，所以这些假 id 不被当成「账号不存在」。
     */
    @Test
    void requestShapeIsValidated() {
        UserRef admin = admin();
        String group = createShopGroup(admin.token(), "发放组N-" + suffix);
        UserRef shop = createShop("it_agp_shape_s_" + suffix, group);
        String skill = createSkill(shop.token(), "形状校验技能-" + suffix);

        // 缺请求体 → 40000（控制器空 body 判）
        assertError(post("/api/skills/" + skill + "/grant", null, shop.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        // 空数组 → 40000
        assertError(post("/api/skills/" + skill + "/grant",
                        playerIdsBody(List.of()), shop.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
        // 去重后超过 200 → 40000（假 id 不会走到 ④）
        List<String> tooMany = IntStream.rangeClosed(1, 201)
                .mapToObj(index -> "it_agp_bulk_" + suffix + "_" + index)
                .toList();
        assertError(post("/api/skills/" + skill + "/grant",
                        playerIdsBody(tooMany), shop.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());
    }

    // ==================== 辅助：造身份 ====================

    /** 管理员账号 + 令牌；管理员可能作为「非玩家目标」的被测对象，所以这里要拿到 user_id。 */
    private UserRef admin() {
        String loginName = "it_agp_admin_" + suffix;
        UserEntity user = userService.createUser(
                loginName, DEFAULT_PASSWORD, loginName, Roles.ADMIN);
        return new UserRef(user.getUserId(), login(loginName, DEFAULT_PASSWORD));
    }

    private UserRef createShop(String loginName, String groupId) {
        UserEntity user = userService.createUser(
                loginName, DEFAULT_PASSWORD, loginName, Roles.SHOP, groupId);
        return new UserRef(user.getUserId(), login(loginName, DEFAULT_PASSWORD));
    }

    private UserRef createPlayer(String loginName, String groupId) {
        return createPlayer(loginName, loginName, groupId);
    }

    /** 带自定义昵称的玩家：回执 `playerName` 取昵称、空则登录名的判据要用。 */
    private UserRef createPlayer(String loginName, String nickname, String groupId) {
        UserEntity user = userService.createUser(
                loginName, DEFAULT_PASSWORD, nickname, Roles.PLAYER, groupId);
        return new UserRef(user.getUserId(), login(loginName, DEFAULT_PASSWORD));
    }

    // ==================== 辅助：造定义 ====================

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

    /** 玩家卡：重复发放用例要先把凭据「授予到卡」制造 GRANTED 状态。 */
    private String createPlayerCard(String token, String characterName) {
        ResponseEntity<Map> resp = post("/api/characters", Map.of(
                "characterName", characterName, "gender", "M", "raceId", fixtureRaceId()), token);
        assertThat(resp.getStatusCode()).as("建玩家卡应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    // ==================== 辅助：请求与读响应 ====================

    private static Map<String, Object> playerIdsBody(List<String> playerIds) {
        Map<String, Object> body = new HashMap<>();
        body.put("playerIds", playerIds);
        return body;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rowsOf(Map<String, Object> view, String field) {
        Object rows = view.get(field);
        assertThat(rows).as("回执应带 %s 数组：%s", field, view).isInstanceOf(List.class);
        return (List<Map<String, Object>>) rows;
    }

    private static List<String> idsOf(List<Map<String, Object>> rows, String field) {
        return rows.stream().map(row -> String.valueOf(row.get(field))).toList();
    }

    /** 从玩家自己的「我已拥有」清单里取刚发放的那条（证明玩家看得见，§100.6 第 3 步）。 */
    private Map<String, Object> mineRow(UserRef player, String grantId) {
        return dataList(get("/api/ability-grants", player.token())).stream()
                .filter(row -> grantId.equals(row.get("grantId")))
                .findFirst().orElseThrow();
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, int code) {
        assertThat(resp.getStatusCode()).as("错误响应的 HTTP 状态（body=%s）", resp.getBody())
                .isEqualTo(status);
        assertThat(resp.getBody().get("code")).as("错误响应的业务码").isEqualTo(code);
    }

    // ==================== 辅助：查库 ====================

    /** 某玩家名下的凭据行数：用来断言「整批拒绝 / 重复发放都不增行」。 */
    private int grantCount(String ownerUserId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_ability_grant where owner_user_id = ?",
                Integer.class, ownerUserId);
        return count == null ? 0 : count;
    }

    /** 按主键取一行（列名保持库里的大写形态，断言直接读 `STATUS` 这种写法）。 */
    private Map<String, Object> jdbcRow(String table, String idColumn, String id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select * from public." + table + " where " + idColumn + " = ?", id);
        assertThat(rows).as("库里应当有这一行：%s/%s", table, id).hasSize(1);
        return rows.get(0);
    }

    /** 造出来的账号：user_id + 登录令牌。 */
    private record UserRef(String userId, String token) {
    }
}

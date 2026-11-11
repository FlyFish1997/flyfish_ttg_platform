package com.flyfish.prd;

import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ：**NPC 复制**的端到端判据（契约 {@code docs/接口契约.md} §43）。
 *
 * 覆盖四组口径，正反两面都钉：
 *
 * 1. **全卡复制**（§43.4 第 4 条）：新卡（新 id、卡主=调用者、`kind=NPC`、`status=ACTIVE`、
 *    名字加「（副本）」、身份 + 17 个数值列照抄、空值保持空）+ `HELD` 物品行 + 天赋 / 技能**全部行**
 *    （status 与 source_type / source_id 原样）；**不复制**战役角色行 / 角色状态 / 操作日志、**不记来源**；
 *    源卡在复制前后一字不变。
 * 2. **一次性授权**（§43.4 第 5 条）：被授权者复制成功 → share 置 `USED` + `used_at`；
 *    再用 → `40307`；卡主**自复制不消耗授权**；卡主可再次授权（复用同一行 → `ACTIVE`、清 `used_at`）。
 * 3. **授权规则**（§43.4 第 1 / 2 / 6 / 7 条）：仅卡主可授权 / 撤回 / 看列表；目标必须是同组店家；
 *    有效授权读取时判定（转让后旧授权自动失效）；撤回 / 放弃幂等且不影响已复制副本。
 * 4. **权限与错误码**（§43.3 / §43.5）：玩家 `40300`（6 端点矩阵）、非卡主写 `40302`、
 *    卡不存在 / 类别不符 `40406`、玩家卡 `40000`、未授权 / 已使用 / 已撤回 `40307`、
 *    share 不属于该 NPC `40427`。
 *
 * 数据尽量走真实 HTTP 造（建卡 / 物品 / 天赋 / 技能 / 授权 / 复制）；`jdbc` 只用于三类
 * 权限断言照不到的事实：**子行逐列照抄**、**不复制哪些表**、**share 行的 used_at 真的落库**。
 */
class CharacterCloneFlowTest extends AbstractApiTest {

    // ---------- 契约 §43.5 冻结的错误码（字面量）----------
    private static final int PARAM_INVALID = 40000;
    private static final int UNAUTHORIZED = 40100;
    private static final int FORBIDDEN = 40300;
    private static final int NOT_OWNER = 40302;
    private static final int CHARACTER_NOT_FOUND = 40406;
    private static final int CHARACTER_NOT_SHARED = 40307;
    private static final int CHARACTER_SHARE_NOT_FOUND = 40427;

    /**
     * §43.3 的**全部 6 个端点清单**——**唯一一份**，玩家（40300）与匿名（40100）两个权限矩阵共用。
     *
     * 路径里的 `{characterId}` / `{shareId}` 在运行时替换为真实 fixture id（避免 401/403 与 404 混淆）；
     * POST shares 的 body 给能过 `@Valid` 的值——玩家那条路径会先完成参数解析 / `@Valid`、
     * 再到 `@PreAuthorize`，body 不合法会先被翻成 `40000`。
     */
    private static final List<Endpoint> NPC_CLONE_ENDPOINTS = List.of(
            new Endpoint(HttpMethod.GET, "/api/copyable-npc-characters", null),
            new Endpoint(HttpMethod.POST, "/api/npc-characters/{characterId}/shares",
                    body("toUserId", "endpoint-matrix-target")),
            new Endpoint(HttpMethod.GET, "/api/npc-characters/{characterId}/shares", null),
            new Endpoint(HttpMethod.POST,
                    "/api/npc-characters/{characterId}/shares/{shareId}/revoke", null),
            new Endpoint(HttpMethod.POST,
                    "/api/npc-characters/{characterId}/shares/{shareId}/abandon", null),
            new Endpoint(HttpMethod.POST, "/api/npc-characters/{characterId}/copy", null));

    /** 契约 §25.4 的数值 17 项——复制必须逐项照抄（顺序与视图一致）。 */
    private static final List<String> NUMERIC_FIELDS = List.of(
            "level", "professionLevel", "exp", "professionExp",
            "strength", "constitution", "spirit", "agility", "charm",
            "healthPoint", "maxHealthPoint", "spiritPoint", "maxSpiritPoint",
            "staminaPoint", "maxStaminaPoint", "mindPoint", "professionPoint");

    /** 身份类字段（除名字 / 卡主 / 类别 / 状态这些被复制动作改写的列）。 */
    private static final List<String> IDENTITY_FIELDS = List.of(
            "gender", "raceId", "professionId", "portraitUrl", "background");

    // ==================================================================
    // 一、卡主自复制：全卡复制 + 不消耗授权
    // ==================================================================

    /**
     * **自复制 = 全卡复制**：新 id / 卡主=调用者 / `kind=NPC` / `status=ACTIVE` / 名字加「（副本）」，
     * 身份与 17 个数值列逐项照抄（**空值保持空**），源卡前后一字不变。
     *
     * 能区分：漏抄数值列（变成 null / 0）、把副本也建成 `DRAFT`、改到源卡、没加后缀、卡主写成源卡主。
     */
    @Test
    void ownerSelfCopyCreatesFullCard() {
        Actor admin = admin();
        Actor owner = shop(createGroup(admin), "self_copy");
        String raceId = createRace(admin.token(), "克隆种族");
        String professionId = createProfession(admin.token(), "克隆职业", null);

        String sourceId = createNpc(owner.token(), "灯塔守夜人", raceId, professionId);
        Map<String, Object> sourceBefore = getNpc(owner.token(), sourceId);
        assertThat(sourceBefore.get("status")).as("新建的卡从草稿起步").isEqualTo("DRAFT");

        ResponseEntity<Map> resp = copy(owner.token(), sourceId);
        assertThat(resp.getStatusCode()).as("卡主自复制应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> copy = data(resp);

        assertThat(copy.get("characterId")).as("副本是新 id").isNotEqualTo(sourceId);
        assertThat(copy.get("userId")).as("副本卡主 = 调用者").isEqualTo(owner.userId());
        assertThat(copy.get("characterKind")).isEqualTo("NPC");
        assertThat(copy.get("status")).as("副本直接是启用").isEqualTo("ACTIVE");
        assertThat(copy.get("characterName")).as("名字固定加「（副本）」")
                .isEqualTo("灯塔守夜人（副本）");
        for (String field : IDENTITY_FIELDS) {
            assertThat(copy.get(field)).as("身份字段 %s 应当照抄", field).isEqualTo(sourceBefore.get(field));
        }
        for (String field : NUMERIC_FIELDS) {
            assertThat(copy.get(field)).as("数值列 %s 应当照抄（空值保持空）", field)
                    .isEqualTo(sourceBefore.get(field));
        }

        // 源卡在复制前后一字不变（尤其状态 / 名字 / 数值）
        Map<String, Object> sourceAfter = getNpc(owner.token(), sourceId);
        assertThat(sourceAfter).isEqualTo(sourceBefore);

        // 副本自己能打开；空卡没有子行可抄
        assertThat(getNpc(owner.token(), copy.get("characterId").toString())).isNotEmpty();
        assertThat(count("select count(*) from public.t_character_item where character_id = ?",
                copy.get("characterId"))).isEqualTo(0);
        assertThat(count("select count(*) from public.t_character_talent where character_id = ?",
                copy.get("characterId"))).isEqualTo(0);
        assertThat(count("select count(*) from public.t_character_skill where character_id = ?",
                copy.get("characterId"))).isEqualTo(0);
    }

    /**
     * **空值保持空（白盒）**：用 JdbcTemplate 先把 4 个数值列改成非空（证明复制会照抄），
     * 再把 `exp` / `profession_exp` / `profession_level` / `mind_point`（一个资源列）置 `NULL`；
     * 复制后断言副本**同列仍为 `NULL`**（H2 查），其余非空数值列逐项照抄。
     *
     * <p>视图侧（批次 95 / 契约 §88.2）源卡与副本的空值都读成 0，所以"副本 0 ≠ 源卡空"这个判据
     * 只能落在库里——上面对视图的断言是「两边同一条读法」，下面的 H2 断言才是「复制没把 NULL 写 0」。
     */
    @Test
    void copyPreservesNullNumbersWhiteBox() {
        Actor admin = admin();
        Actor owner = shop(createGroup(admin), "null_numbers");
        String cardId = createNpc(owner.token(), "空值数值卡");

        // 先制造非空：证明"有值就照抄"
        jdbc.update("update public.t_character set exp = 100, profession_exp = 50,"
                + " profession_level = 2, mind_point = 9 where character_id = ?", cardId);
        Map<String, Object> firstCopy = data(copy(owner.token(), cardId));
        assertThat(firstCopy.get("exp")).isEqualTo(100);
        assertThat(firstCopy.get("professionExp")).isEqualTo(50);
        assertThat(firstCopy.get("professionLevel")).isEqualTo(2);
        assertThat(firstCopy.get("mindPoint")).isEqualTo(9);

        // 再置 NULL（本用例要钉的状态）：三列 + 一个资源列
        jdbc.update("update public.t_character set exp = null, profession_exp = null,"
                + " profession_level = null, mind_point = null where character_id = ?", cardId);
        List<String> nullableFields = List.of("exp", "professionExp", "professionLevel", "mindPoint");
        Map<String, Object> source = getNpc(owner.token(), cardId);
        Map<String, Object> secondCopy = data(copy(owner.token(), cardId));

        for (String field : nullableFields) {
            // 视图侧按 §88.2 读成 0（源卡与副本同一条读法）
            assertThat(source.get(field)).as("源卡 %s 列 NULL → 视图按 0 读", field).isEqualTo(0);
            assertThat(secondCopy.get(field)).as("副本 %s 视图同样按 0 读", field).isEqualTo(0);
        }
        for (String field : NUMERIC_FIELDS) {
            if (!nullableFields.contains(field)) {
                assertThat(secondCopy.get(field)).as("非空数值列 %s 应逐项照抄", field)
                        .isEqualTo(source.get(field));
            }
        }
        Map<String, Object> stored = jdbc.queryForMap(
                "select exp, profession_exp, profession_level, mind_point"
                        + " from public.t_character where character_id = ?",
                secondCopy.get("characterId"));
        assertThat(stored.get("EXP")).as("H2 里副本的 exp 也是 NULL").isNull();
        assertThat(stored.get("PROFESSION_EXP")).isNull();
        assertThat(stored.get("PROFESSION_LEVEL")).isNull();
        assertThat(stored.get("MIND_POINT")).as("H2 里副本的 mind_point 也是 NULL").isNull();
    }

    /**
     * **物品只复制 `HELD` 行**：散放 / 装备槽 / 数量照抄，行 id 全新；`REMOVED` 行不复制。
     *
     * 能区分：连已移除的脏行一起抄、丢 `equip_slot`、丢 `quantity`、复用源行 id。
     */
    @Test
    void ownerSelfCopyCopiesHeldItemsOnly() {
        Actor admin = admin();
        Actor owner = shop(createGroup(admin), "items_copy");
        String sourceId = createNpc(owner.token(), "带物品的 NPC");
        // 背包（装备槽 BACKPACK）+ 武器（RIGHT_HAND）+ 散放可堆叠 3 个 + 一条已移除的武器
        String backpack = createItem(admin.token(), backpackBody("克隆背包", 1, 10));
        equipSlotOk(owner.token(), sourceId, addItemOk(owner.token(), sourceId, backpack, null), "BACKPACK");
        String weapon = createItem(admin.token(), weaponBody("克隆武器", 1));
        equipSlotOk(owner.token(), sourceId, addItemOk(owner.token(), sourceId, weapon, null), "RIGHT_HAND");
        String consumable = createItem(admin.token(), consumableBody("克隆消耗品", 1));
        addItemOk(owner.token(), sourceId, consumable, 3);
        String removedWeapon = createItem(admin.token(), weaponBody("克隆废弃武器", 1));
        removeOk(owner.token(), sourceId, addItemOk(owner.token(), sourceId, removedWeapon, null));

        String copyId = data(copy(owner.token(), sourceId)).get("characterId").toString();

        String itemProjection = "select item_id, equip_slot, quantity from public.t_character_item"
                + " where character_id = ? and status = 'HELD' order by item_id, coalesce(equip_slot, '')";
        List<String> sourceHeld = projections(itemProjection, sourceId);
        assertThat(sourceHeld).as("源卡应有 3 条 HELD 物品行").hasSize(3);
        assertThat(projections(itemProjection, copyId))
                .as("副本的 HELD 行（item_id / equip_slot / quantity）应与源卡逐行一致")
                .isEqualTo(sourceHeld);
        assertThat(count("select count(*) from public.t_character_item"
                + " where character_id = ? and status = 'REMOVED'", sourceId)).isEqualTo(1);
        assertThat(count("select count(*) from public.t_character_item"
                + " where character_id = ? and status = 'REMOVED'", copyId))
                .as("REMOVED 行不复制").isEqualTo(0);
        assertThat(projections("select character_item_id from public.t_character_item"
                        + " where character_id = ? order by character_item_id", copyId))
                .as("子行 id 必须全新")
                .doesNotContainAnyElementsOf(projections(
                        "select character_item_id from public.t_character_item where character_id = ?", sourceId));
    }

    /**
     * **天赋 / 技能全部行原样复制**（含失效 / 已拆下），`source_type` / `source_id` 一字不改。
     *
     * 能区分：只抄「生效 / 已装配」的行、把 source_type 改成 MANUAL、把 status 重置成默认值。
     */
    @Test
    void ownerSelfCopyCopiesAllTalentAndSkillRowsVerbatim() {
        Actor admin = admin();
        Actor owner = shop(createGroup(admin), "abilities_copy");
        String raceId = createRace(admin.token(), "能力种族");
        String professionId = createProfession(admin.token(), "能力职业", null);
        String sourceId = createNpc(owner.token(), "带能力的 NPC", raceId, professionId);
        AbilityContent content = seedAbilityContent(admin.token(), owner.token(), sourceId);

        // 制造两种「来源」变体：copy 必须原样带过去（RACE / PROFESSION + source_id）
        jdbc.update("update public.t_character_talent set source_type = 'RACE', source_id = ?"
                + " where character_talent_id = ?", raceId, content.talentRowA());
        jdbc.update("update public.t_character_skill set source_type = 'PROFESSION', source_id = ?"
                + " where character_skill_id = ?", professionId, content.skillRowA());

        String copyId = data(copy(owner.token(), sourceId)).get("characterId").toString();

        String talentProjection = "select talent_id, source_type, source_id, status"
                + " from public.t_character_talent where character_id = ? order by talent_id";
        String skillProjection = "select skill_id, source_type, source_id, status"
                + " from public.t_character_skill where character_id = ? order by skill_id";
        assertThat(projections(talentProjection, sourceId)).as("源卡应有 2 条天赋行").hasSize(2);
        assertThat(projections(talentProjection, copyId))
                .as("天赋行（含失效行）的 talent_id / source_type / source_id / status 应逐行一致")
                .isEqualTo(projections(talentProjection, sourceId));
        assertThat(projections(skillProjection, sourceId)).as("源卡应有 2 条技能行").hasSize(2);
        assertThat(projections(skillProjection, copyId))
                .as("技能行（含已拆下）的 skill_id / source_type / source_id / status 应逐行一致")
                .isEqualTo(projections(skillProjection, sourceId));

        assertThat(projections("select character_talent_id from public.t_character_talent"
                        + " where character_id = ?", copyId))
                .as("天赋行 id 必须全新")
                .doesNotContainAnyElementsOf(projections(
                        "select character_talent_id from public.t_character_talent where character_id = ?", sourceId));
        assertThat(projections("select character_skill_id from public.t_character_skill"
                        + " where character_id = ?", copyId))
                .as("技能行 id 必须全新")
                .doesNotContainAnyElementsOf(projections(
                        "select character_skill_id from public.t_character_skill where character_id = ?", sourceId));
    }

    /**
     * **不复制**战役角色行 / 角色状态 / 操作日志；`T_CHARACTER` 也没有「来源卡」列（不记来源）。
     *
     * 能区分：顺手把 `T_CAMPAIGN_CHARACTER` / `T_CHARACTER_STATE` 也复制过去（"全卡"被理解过头）、
     * 复制时写操作日志、给表加密来源列。
     */
    @Test
    void ownerSelfCopyDoesNotCopyCampaignRowsStatesOrLogs() {
        Actor admin = admin();
        Actor owner = shop(createGroup(admin), "not_copy");
        String sourceId = createNpc(owner.token(), "有战役行的 NPC");
        jdbc.update("insert into public.t_campaign_character "
                        + "(campaign_character_id, campaign_id, character_id, status, combat_status)"
                        + " values (?, ?, ?, 'ACTIVE', 'FIGHTABLE')",
                "it_b36_cc_" + suffix, "it_b36_cp_" + suffix, sourceId);
        jdbc.update("insert into public.t_character_state "
                        + "(state_id, character_id, attr_code, modifier_value, source_type, source_id,"
                        + " remaining_rounds, status) values (?, ?, 'STRENGTH', 2, 'SKILL', ?, 3, 'ACTIVE')",
                "it_b36_state_" + suffix, sourceId, "it_b36_skill_" + suffix);
        int logsBefore = count("select count(*) from public.t_operation_log");

        String copyId = data(copy(owner.token(), sourceId)).get("characterId").toString();

        assertThat(count("select count(*) from public.t_campaign_character where character_id = ?", sourceId))
                .as("源卡的战役角色行仍在").isEqualTo(1);
        assertThat(count("select count(*) from public.t_campaign_character where character_id = ?", copyId))
                .as("不复制战役角色行").isEqualTo(0);
        assertThat(count("select count(*) from public.t_character_state where character_id = ?", sourceId))
                .as("源卡的状态行仍在").isEqualTo(1);
        assertThat(count("select count(*) from public.t_character_state where character_id = ?", copyId))
                .as("不复制角色状态").isEqualTo(0);
        assertThat(count("select count(*) from public.t_operation_log"))
                .as("复制不写操作日志（§43.1 不做清单）").isEqualTo(logsBefore);
        assertThat(count("select count(*) from information_schema.columns"
                        + " where table_name = 'T_CHARACTER' and column_name = 'SOURCE_CHARACTER_ID'"))
                .as("不记来源：T_CHARACTER 没有 source_character_id 列").isEqualTo(0);
    }

    /**
     * **卡主自复制不消耗任何授权**：已经给出的 `ACTIVE` 授权保持原样（状态 / used_at 都不动），
     * 被授权者仍然可复制一次。
     */
    @Test
    void ownerSelfCopyDoesNotConsumeShareRow() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "self_share_owner");
        Actor grantee = shop(groupId, "self_share_grantee");
        String cardId = createNpc(owner.token(), "自复制不消耗");
        String shareId = shareOk(owner.token(), cardId, grantee.userId()).get("shareId").toString();

        copy(owner.token(), cardId);

        Map<String, Object> share = row(shares(owner.token(), cardId), "shareId", shareId);
        assertThat(share.get("status")).as("卡主自复制不消耗授权").isEqualTo("ACTIVE");
        assertThat(share.get("usedAt")).as("used_at 仍为空").isNull();
        assertThat(copyable(grantee.token())).as("被授权者仍可复制").anySatisfy(row ->
                assertThat(row.get("characterId")).isEqualTo(cardId));
    }

    /** 卡主可以反复自复制：每次都是独立的新卡（新 id），源卡与授权都不受影响。 */
    @Test
    void ownerCanCopyRepeatedly() {
        Actor admin = admin();
        Actor owner = shop(createGroup(admin), "repeat_copy");
        String cardId = createNpc(owner.token(), "可以复制很多次");

        String first = data(copy(owner.token(), cardId)).get("characterId").toString();
        String second = data(copy(owner.token(), cardId)).get("characterId").toString();

        assertThat(first).isNotEqualTo(cardId);
        assertThat(second).isNotEqualTo(cardId);
        assertThat(second).isNotEqualTo(first);
        for (String copyId : List.of(first, second)) {
            Map<String, Object> copy = getNpc(owner.token(), copyId);
            assertThat(copy.get("characterName")).isEqualTo("可以复制很多次（副本）");
            assertThat(copy.get("userId")).isEqualTo(owner.userId());
        }
        assertThat(getNpc(owner.token(), cardId).get("characterName"))
                .as("源卡名字不变").isEqualTo("可以复制很多次");
    }

    // ==================================================================
    // 二、复制资格与一次性消费
    // ==================================================================

    /** 卡不存在 → `40406`（NPC 不可见 / 不存在同一个码，不泄露存在性）。 */
    @Test
    void copyNonexistentNpcIs40406() {
        Actor owner = shop(createGroup(admin()), "missing_copy");
        assertError(copy(owner.token(), "no-such-npc-" + suffix),
                HttpStatus.NOT_FOUND, CHARACTER_NOT_FOUND, "复制不存在的 NPC");
    }

    /** 卡片类别不是 NFC / PLAYER（库里脏数据）→ `40406`，不是 500。 */
    @Test
    void copyOfUnknownKindCardIs40406() {
        Actor owner = shop(createGroup(admin()), "unknown_kind");
        String cardId = createNpc(owner.token(), "未知类别");
        jdbc.update("update public.t_character set character_kind = 'OTHER' where character_id = ?", cardId);

        assertError(copy(owner.token(), cardId),
                HttpStatus.NOT_FOUND, CHARACTER_NOT_FOUND, "复制类别未知的卡");
    }

    /**
     * **原名接近列宽上限时仍能复制**：名字先截原名再加「（副本）」，总长 ≤ 200、后缀永远在
     * （否则一张 200 字的卡一复制就撞列宽报 500）。
     */
    @Test
    void longNameIsTruncatedSoSuffixAlwaysFits() {
        Actor owner = shop(createGroup(admin()), "long_name");
        String longName = "长".repeat(200);
        ResponseEntity<Map> created = post("/api/npc-characters",
                body("characterName", longName,
                        "gender", "M", "raceId", fixtureRaceId()), owner.token());
        assertThat(created.getStatusCode()).as("%s", created.getBody()).isEqualTo(HttpStatus.OK);
        String cardId = data(created).get("characterId").toString();

        ResponseEntity<Map> resp = copy(owner.token(), cardId);
        assertThat(resp.getStatusCode()).as("超长名字也应当复制成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        String copyName = data(resp).get("characterName").toString();
        assertThat(copyName.length()).as("复制品名字仍不超过列宽 200").isEqualTo(200);
        assertThat(copyName).as("后缀必须在").endsWith("（副本）");
    }

    /** **玩家角色卡不可复制** → `40000`（§43.1 不做清单第一行）。 */
    @Test
    void copyPlayerCardIs40000() {
        Actor admin = admin();
        Actor owner = shop(createGroup(admin), "player_copy");
        ResponseEntity<Map> created = post("/api/characters",
                body("characterName", "玩家卡_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), owner.token());
        assertThat(created.getStatusCode()).as("%s", created.getBody()).isEqualTo(HttpStatus.OK);
        String playerCardId = data(created).get("characterId").toString();

        assertError(copy(owner.token(), playerCardId),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "复制玩家角色卡");
    }

    /** 同组但不是卡主、也没有授权 → `40307`；`copyable` 空。 */
    @Test
    void copyWithoutAuthorizationIs40307() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "unauth_owner");
        Actor other = shop(groupId, "unauth_other");
        String cardId = createNpc(owner.token(), "没授权");

        assertError(copy(other.token(), cardId),
                HttpStatus.FORBIDDEN, CHARACTER_NOT_SHARED, "未授权复制");
        assertThat(copyable(other.token())).isEmpty();
    }

    /**
     * **被授权者复制成功 → 授权置 `USED` + `used_at` 落库**；副本归被授权者；`copyable` 立刻消失。
     *
     * 能区分：复制成功但没消费授权（可无限复制）、只改内存 / 回接口没落库、副本仍归原卡主。
     */
    @Test
    void granteeCopyConsumesAuthorization() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "consume_owner");
        Actor grantee = shop(groupId, "consume_grantee");
        String cardId = createNpc(owner.token(), "一次性授权");
        String shareId = shareOk(owner.token(), cardId, grantee.userId()).get("shareId").toString();
        assertThat(copyable(grantee.token())).anySatisfy(row ->
                assertThat(row.get("characterId")).isEqualTo(cardId));

        Map<String, Object> copy = data(copy(grantee.token(), cardId));
        assertThat(copy.get("userId")).isEqualTo(grantee.userId());
        assertThat(copy.get("characterKind")).isEqualTo("NPC");
        assertThat(copy.get("status")).isEqualTo("ACTIVE");
        assertThat(copy.get("characterName")).isEqualTo("一次性授权（副本）");

        Map<String, Object> share = row(shares(owner.token(), cardId), "shareId", shareId);
        assertThat(share.get("status")).as("复制成功置 USED").isEqualTo("USED");
        assertThat(share.get("usedAt")).as("used_at 必须落库").isNotNull();
        assertThat(jdbc.queryForObject(
                "select status from public.t_character_share where share_id = ?", String.class, shareId))
                .as("库里确实是 USED").isEqualTo("USED");
        assertThat(jdbc.queryForObject(
                "select used_at from public.t_character_share where share_id = ?",
                java.sql.Timestamp.class, shareId)).isNotNull();
        assertThat(copyable(grantee.token())).as("用掉之后不再出现在可复制列表").isEmpty();
    }

    /** 同一条授权**只能复制一次**：再用 → `40307`。 */
    @Test
    void usedAuthorizationCannotCopyAgain() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "twice_owner");
        Actor grantee = shop(groupId, "twice_grantee");
        String cardId = createNpc(owner.token(), "只能用一次");
        shareOk(owner.token(), cardId, grantee.userId());
        copy(grantee.token(), cardId);

        assertError(copy(grantee.token(), cardId),
                HttpStatus.FORBIDDEN, CHARACTER_NOT_SHARED, "授权已使用后再复制");
    }

    /**
     * **再次授权复用同一行**：`USED → ACTIVE`、`used_at` 清空，且同一 shareId；被授权者可以再复制一次。
     */
    @Test
    void ownerReauthorizeReactivatesSameRow() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "reauth_owner");
        Actor grantee = shop(groupId, "reauth_grantee");
        String cardId = createNpc(owner.token(), "可再次授权");
        String firstShareId = shareOk(owner.token(), cardId, grantee.userId()).get("shareId").toString();
        copy(grantee.token(), cardId);

        Map<String, Object> reactivated = shareOk(owner.token(), cardId, grantee.userId());
        assertThat(reactivated.get("shareId")).as("复用同一行").isEqualTo(firstShareId);
        assertThat(reactivated.get("status")).isEqualTo("ACTIVE");
        assertThat(reactivated.get("usedAt")).as("再次授权清空 used_at").isNull();
        assertThat(shares(owner.token(), cardId)).as("授权列表仍只有一行").hasSize(1);
        assertThat(jdbc.queryForObject(
                "select used_at from public.t_character_share where share_id = ?",
                java.sql.Timestamp.class, firstShareId)).as("库里 used_at 也已清空").isNull();

        Map<String, Object> secondCopy = data(copy(grantee.token(), cardId));
        assertThat(secondCopy.get("userId")).isEqualTo(grantee.userId());
        assertThat(row(shares(owner.token(), cardId), "shareId", firstShareId).get("status"))
                .as("再次复制后又变成 USED").isEqualTo("USED");
    }

    /** 撤回 `ACTIVE` 授权 → 复制 `40307`；`copyable` 空。 */
    @Test
    void revokedAuthorizationCannotCopy() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "revoke_owner");
        Actor grantee = shop(groupId, "revoke_grantee");
        String cardId = createNpc(owner.token(), "撤回后不能复制");
        String shareId = shareOk(owner.token(), cardId, grantee.userId()).get("shareId").toString();

        assertThat(revoked(owner.token(), cardId, shareId).get("status")).isEqualTo("REVOKED");
        assertError(copy(grantee.token(), cardId),
                HttpStatus.FORBIDDEN, CHARACTER_NOT_SHARED, "授权已撤回后复制");
        assertThat(copyable(grantee.token())).isEmpty();
    }

    /** 撤回一条**已使用**的授权也允许（幂等收尾）；之后复制仍是 `40307`。 */
    @Test
    void revokeUsedShareThenCopyIs40307() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "revoke_used_owner");
        Actor grantee = shop(groupId, "revoke_used_grantee");
        String cardId = createNpc(owner.token(), "已使用再撤回");
        String shareId = shareOk(owner.token(), cardId, grantee.userId()).get("shareId").toString();
        String copyId = data(copy(grantee.token(), cardId)).get("characterId").toString();

        assertThat(revoked(owner.token(), cardId, shareId).get("status")).isEqualTo("REVOKED");
        assertError(copy(grantee.token(), cardId),
                HttpStatus.FORBIDDEN, CHARACTER_NOT_SHARED, "已使用且已撤回后复制");
        assertThat(getNpc(grantee.token(), copyId).get("characterId"))
                .as("撤回授权不影响已经复制出来的副本").isEqualTo(copyId);
    }

    /** 撤回幂等：再撤回一次仍 200 / `REVOKED`，列表仍只有一行。 */
    @Test
    void revokeIsIdempotent() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "revoke_idem_owner");
        Actor grantee = shop(groupId, "revoke_idem_grantee");
        String cardId = createNpc(owner.token(), "重复撤回");
        String shareId = shareOk(owner.token(), cardId, grantee.userId()).get("shareId").toString();

        revoked(owner.token(), cardId, shareId);
        ResponseEntity<Map> again = revoke(owner.token(), cardId, shareId);
        assertThat(again.getStatusCode()).as("撤回必须幂等：%s", again.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(again).get("status")).isEqualTo("REVOKED");
        assertThat(shares(owner.token(), cardId)).hasSize(1);
    }

    /** **被授权者放弃** → `REVOKED`；之后不能复制、`copyable` 空；卡主列表看得到 REVOKED。 */
    @Test
    void granteeAbandonRevokesAndBlocksCopy() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "abandon_owner");
        Actor grantee = shop(groupId, "abandon_grantee");
        String cardId = createNpc(owner.token(), "放弃授权");
        String shareId = shareOk(owner.token(), cardId, grantee.userId()).get("shareId").toString();

        assertThat(abandoned(grantee.token(), cardId, shareId).get("status")).isEqualTo("REVOKED");
        assertError(copy(grantee.token(), cardId),
                HttpStatus.FORBIDDEN, CHARACTER_NOT_SHARED, "放弃后复制");
        assertThat(copyable(grantee.token())).isEmpty();
        assertThat(row(shares(owner.token(), cardId), "shareId", shareId).get("status"))
                .as("卡主列表看得到已放弃").isEqualTo("REVOKED");
    }

    /** 放弃幂等：再放弃一次仍 200 / `REVOKED`。 */
    @Test
    void abandonIsIdempotent() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "abandon2_owner");
        Actor grantee = shop(groupId, "abandon2_grantee");
        String cardId = createNpc(owner.token(), "重复放弃");
        String shareId = shareOk(owner.token(), cardId, grantee.userId()).get("shareId").toString();

        abandoned(grantee.token(), cardId, shareId);
        ResponseEntity<Map> again = abandon(grantee.token(), cardId, shareId);
        assertThat(again.getStatusCode()).as("放弃必须幂等：%s", again.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(again).get("status")).isEqualTo("REVOKED");
        assertThat(shares(owner.token(), cardId)).hasSize(1);
    }

    /**
     * **只有被授权者本人能放弃**：卡主自己（该用撤回）→ `40302`；其他人（NPC 不可见）→ `40406`。
     */
    @Test
    void onlyGranteeCanAbandon() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "abandon3_owner");
        Actor grantee = shop(groupId, "abandon3_grantee");
        Actor stranger = shop(groupId, "abandon3_stranger");
        String cardId = createNpc(owner.token(), "放弃权限");
        String shareId = shareOk(owner.token(), cardId, grantee.userId()).get("shareId").toString();

        assertError(abandon(owner.token(), cardId, shareId),
                HttpStatus.FORBIDDEN, NOT_OWNER, "卡主调放弃");
        assertError(abandon(stranger.token(), cardId, shareId),
                HttpStatus.NOT_FOUND, CHARACTER_NOT_FOUND, "无关店家调放弃");
        assertThat(row(shares(owner.token(), cardId), "shareId", shareId).get("status"))
                .as("被拒绝的放弃不改状态").isEqualTo("ACTIVE");
    }

    /**
     * **放弃的语义边界**（§43.3 / §43.4 第 6 / 7 条）：
     * ① 卡主调 abandon（他该用 revoke）→ `40302`；
     * ② **同一个 NPC 的另一个被授权者**（他看得见这张卡、也有一条自己的有效授权）
     *    去放弃**别人**的授权 → `40406`（只认"这条授权的被授权者本人"）。
     *
     * 能区分：把 abandon 写成"任何看得见卡的人都能放弃任意一条授权"。
     */
    @Test
    void otherGranteeCannotAbandonSomeoneElsesShare() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "abandon4_owner");
        Actor first = shop(groupId, "abandon4_first");
        Actor second = shop(groupId, "abandon4_second");
        String cardId = createNpc(owner.token(), "放弃边界");
        String shareOfFirst = shareOk(owner.token(), cardId, first.userId()).get("shareId").toString();
        // second 也拿一条授权：他能看见这张卡，但不是第一条授权的被授权者
        shareOk(owner.token(), cardId, second.userId());

        assertError(abandon(owner.token(), cardId, shareOfFirst),
                HttpStatus.FORBIDDEN, NOT_OWNER, "① 卡主调 abandon");
        assertError(abandon(second.token(), cardId, shareOfFirst),
                HttpStatus.NOT_FOUND, CHARACTER_NOT_FOUND, "② 另一个被授权者放弃别人的授权");
        assertThat(row(shares(owner.token(), cardId), "shareId", shareOfFirst).get("status"))
                .as("被拒绝的放弃不改状态").isEqualTo("ACTIVE");
    }

    /** 重复授权**幂等复用同一行**：shareId 不变、列表仍 1 行、状态 ACTIVE。 */
    @Test
    void authorizationIsIdempotentReusesRow() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "idem_owner");
        Actor grantee = shop(groupId, "idem_grantee");
        String cardId = createNpc(owner.token(), "重复授权");

        String first = shareOk(owner.token(), cardId, grantee.userId()).get("shareId").toString();
        String second = shareOk(owner.token(), cardId, grantee.userId()).get("shareId").toString();

        assertThat(second).as("重复授权复用同一行").isEqualTo(first);
        assertThat(shares(owner.token(), cardId)).hasSize(1);
        assertThat(row(shares(owner.token(), cardId), "shareId", first).get("status")).isEqualTo("ACTIVE");
    }

    /** **一次消费只影响那一条授权**：另一个被授权者的授权仍 ACTIVE、仍可复制。 */
    @Test
    void oneGranteesConsumptionDoesNotAffectAnother() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "two_owner");
        Actor first = shop(groupId, "two_first");
        Actor second = shop(groupId, "two_second");
        String cardId = createNpc(owner.token(), "两个被授权者");
        shareOk(owner.token(), cardId, first.userId());
        String secondShareId = shareOk(owner.token(), cardId, second.userId()).get("shareId").toString();

        copy(first.token(), cardId);

        assertThat(row(shares(owner.token(), cardId), "shareId", secondShareId).get("status"))
                .isEqualTo("ACTIVE");
        assertThat(copyable(second.token())).anySatisfy(row ->
                assertThat(row.get("characterId")).isEqualTo(cardId));
        assertThat(data(copy(second.token(), cardId)).get("userId")).isEqualTo(second.userId());
    }

    /**
     * **被授权者复制也是全卡复制**：物品 / 天赋 / 技能与源卡一致（与卡主自复制同一条代码路径）。
     */
    @Test
    void granteeCopyCopiesFullCardContent() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "full_owner");
        Actor grantee = shop(groupId, "full_grantee");
        String cardId = createNpc(owner.token(), "全卡复制给他人", createRace(admin.token(), "全卡种族"),
                createProfession(admin.token(), "全卡职业", null));
        seedItemContent(admin.token(), owner.token(), cardId);
        seedAbilityContent(admin.token(), owner.token(), cardId);
        shareOk(owner.token(), cardId, grantee.userId());

        String copyId = data(copy(grantee.token(), cardId)).get("characterId").toString();

        assertThat(projections("select item_id, equip_slot, quantity from public.t_character_item"
                + " where character_id = ? and status = 'HELD' order by item_id, coalesce(equip_slot, '')", copyId))
                .isEqualTo(projections("select item_id, equip_slot, quantity from public.t_character_item"
                        + " where character_id = ? and status = 'HELD' order by item_id, coalesce(equip_slot, '')",
                        cardId));
        assertThat(projections("select talent_id, source_type, source_id, status"
                + " from public.t_character_talent where character_id = ? order by talent_id", copyId))
                .isEqualTo(projections("select talent_id, source_type, source_id, status"
                        + " from public.t_character_talent where character_id = ? order by talent_id", cardId));
        assertThat(projections("select skill_id, source_type, source_id, status"
                + " from public.t_character_skill where character_id = ? order by skill_id", copyId))
                .isEqualTo(projections("select skill_id, source_type, source_id, status"
                        + " from public.t_character_skill where character_id = ? order by skill_id", cardId));
        assertThat(getNpc(grantee.token(), copyId).get("userId")).isEqualTo(grantee.userId());
    }

    // ==================================================================
    // 三、授权规则（同组 / 仅卡主 / 读取时判定 / 40427）
    // ==================================================================

    /**
     * 授权目标必须是**同组店家**（§43.4 第 1 条）：管理员 / 玩家 / 别组店家 / 自己 / 不存在账号
     * 一律 `40000`；同组店家可以。
     */
    @Test
    void shareTargetMustBeSameGroupShop() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "target_owner");
        Actor sameGroup = shop(groupId, "target_same");
        Actor otherGroup = shop(createGroup(admin, "other"), "target_other");
        Actor player = player(groupId);
        String cardId = createNpc(owner.token(), "授权目标校验");

        assertError(post("/api/npc-characters/" + cardId + "/shares",
                        body("toUserId", admin.userId()), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "授权给管理员（无组）");
        assertError(post("/api/npc-characters/" + cardId + "/shares",
                        body("toUserId", player.userId()), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "授权给玩家");
        assertError(post("/api/npc-characters/" + cardId + "/shares",
                        body("toUserId", otherGroup.userId()), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "授权给别组店家");
        assertError(post("/api/npc-characters/" + cardId + "/shares",
                        body("toUserId", owner.userId()), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "授权给自己");
        assertError(post("/api/npc-characters/" + cardId + "/shares",
                        body("toUserId", "no-such-user-" + suffix), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "授权给不存在的账号");

        assertThat(shareOk(owner.token(), cardId, sameGroup.userId()).get("status"))
                .as("同组店家可以授权").isEqualTo("ACTIVE");
    }

    /**
     * **两侧 group 非空且相等**才算同组（§43.4 第 1 条）：卡主无组 / 目标无组都给 `40000`
     * ——"NULL 不是通配符"。
     */
    @Test
    void shareRequiresGroupsOnBothSides() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor groupedShop = shop(groupId, "group_side");
        Actor shopWithoutGroup = shopWithoutGroup("no_group_side");

        String cardByNoGroupOwner = createNpc(shopWithoutGroup.token(), "无组卡主的卡");
        assertError(post("/api/npc-characters/" + cardByNoGroupOwner + "/shares",
                        body("toUserId", groupedShop.userId()), shopWithoutGroup.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "卡主无组");

        String cardByGroupedOwner = createNpc(groupedShop.token(), "有组卡主的卡");
        assertError(post("/api/npc-characters/" + cardByGroupedOwner + "/shares",
                        body("toUserId", shopWithoutGroup.userId()), groupedShop.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "目标无组");
    }

    /**
     * 「不是卡主」的管理操作：**看得见 → `40302`、看不见 → `40406`**（§43.3 / §43.4 第 7 条）。
     * 看得见的那位是被有效授权者；陌生人对这张 NPC 不可见。
     */
    @Test
    void nonCreatorCannotManageShares() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "manage_owner");
        Actor other = shop(groupId, "manage_other");
        Actor stranger = shop(groupId, "manage_stranger");
        String cardId = createNpc(owner.token(), "卡主专属管理");
        String shareId = shareOk(owner.token(), cardId, other.userId()).get("shareId").toString();

        // 被授权者看得见这张卡，但没有管理权 → 40302
        assertError(post("/api/npc-characters/" + cardId + "/shares",
                        body("toUserId", owner.userId()), other.token()),
                HttpStatus.FORBIDDEN, NOT_OWNER, "非卡主授权");
        assertError(get("/api/npc-characters/" + cardId + "/shares", other.token()),
                HttpStatus.FORBIDDEN, NOT_OWNER, "非卡主看授权列表");
        assertError(revoke(other.token(), cardId, shareId),
                HttpStatus.FORBIDDEN, NOT_OWNER, "非卡主撤回");

        // 陌生人连 NPC 都看不到 → 40406（不泄露存在性）
        assertError(post("/api/npc-characters/" + cardId + "/shares",
                        body("toUserId", owner.userId()), stranger.token()),
                HttpStatus.NOT_FOUND, CHARACTER_NOT_FOUND, "陌生人授权");
        assertError(get("/api/npc-characters/" + cardId + "/shares", stranger.token()),
                HttpStatus.NOT_FOUND, CHARACTER_NOT_FOUND, "陌生人看授权列表");
        assertError(revoke(stranger.token(), cardId, shareId),
                HttpStatus.NOT_FOUND, CHARACTER_NOT_FOUND, "陌生人撤回");
    }

    /** `shareId` 不属于这个 NPC（或不存在）→ `40427`；撤回与放弃两条路都一样。 */
    @Test
    void shareOfAnotherNpcIs40427() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "wrong_share_owner");
        Actor grantee = shop(groupId, "wrong_share_grantee");
        String firstCard = createNpc(owner.token(), "第一张卡");
        String secondCard = createNpc(owner.token(), "第二张卡");
        String shareOfFirst = shareOk(owner.token(), firstCard, grantee.userId()).get("shareId").toString();

        assertError(revoke(owner.token(), secondCard, shareOfFirst),
                HttpStatus.NOT_FOUND, CHARACTER_SHARE_NOT_FOUND, "撤回：share 不属于该 NPC");
        assertError(abandon(grantee.token(), secondCard, shareOfFirst),
                HttpStatus.NOT_FOUND, CHARACTER_SHARE_NOT_FOUND, "放弃：share 不属于该 NPC");
        assertError(revoke(owner.token(), firstCard, "no-such-share-" + suffix),
                HttpStatus.NOT_FOUND, CHARACTER_SHARE_NOT_FOUND, "撤回：share 不存在");
    }

    /** 授权列表**含已使用 / 已撤回**；`used_at` 在撤回后仍保留（它记录的是复制时刻）。 */
    @Test
    void shareListCarriesUsedAndRevoked() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "list_owner");
        Actor first = shop(groupId, "list_first");
        Actor second = shop(groupId, "list_second");
        String cardId = createNpc(owner.token(), "授权列表");
        String usedShare = shareOk(owner.token(), cardId, first.userId()).get("shareId").toString();
        String revokedShare = shareOk(owner.token(), cardId, second.userId()).get("shareId").toString();
        copy(first.token(), cardId);
        revoked(owner.token(), cardId, revokedShare);

        List<Map<String, Object>> rows = shares(owner.token(), cardId);
        assertThat(rows).as("含已使用 / 已撤回").hasSize(2);
        Map<String, Object> used = row(rows, "shareId", usedShare);
        assertThat(used.get("status")).isEqualTo("USED");
        assertThat(used.get("usedAt")).isNotNull();
        Map<String, Object> revokedRow = row(rows, "shareId", revokedShare);
        assertThat(revokedRow.get("status")).isEqualTo("REVOKED");
    }

    /**
     * **卡片转让后旧授权自动失效**（读取时判定，§43.4 第 2 条）：`copyable` 不再返回、复制 → `40307`；
     * 新卡主可自复制。
     *
     * 收尾（D62-③）：转让成功路径在**同一事务**里把该 NPC 的 share 行全部置 `REVOKED`
     *（数据卫生）。所以这里同时钉两件事：**接口层**列表看到 `REVOKED`、**H2 里**没有非 `REVOKED` 行。
     * 拦截仍靠读取时判定——上面两步（copyable 空 / copy 40307）不依赖清理先发生。
     */
    @Test
    void transferredNpcInvalidatesOldAuthorization() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor original = shop(groupId, "transfer_original");
        Actor grantee = shop(groupId, "transfer_grantee");
        Actor newOwner = shop(groupId, "transfer_new_owner");
        String cardId = createNpc(original.token(), "会被转让的卡");
        String shareId = shareOk(original.token(), cardId, grantee.userId()).get("shareId").toString();
        assertThat(row(shares(original.token(), cardId), "shareId", shareId).get("status"))
                .as("转让前授权是有效的").isEqualTo("ACTIVE");

        // 现有转让端点：接收方必须是店家（无组要求）
        assertThat(post("/api/npc-characters/" + cardId + "/transfer",
                body("toUserId", newOwner.userId()), original.token()).getStatusCode())
                .as("转让应当成功").isEqualTo(HttpStatus.OK);

        assertThat(copyable(grantee.token())).as("转让后旧授权不再算有效").isEmpty();
        assertError(copy(grantee.token(), cardId),
                HttpStatus.FORBIDDEN, CHARACTER_NOT_SHARED, "转让后旧被授权者复制");
        assertThat(row(shares(newOwner.token(), cardId), "shareId", shareId).get("status"))
                .as("转让成功路径顺手把旧授权行置 REVOKED（数据卫生）").isEqualTo("REVOKED");
        assertThat(count("select count(*) from public.t_character_share"
                        + " where character_id = ? and status <> 'REVOKED'", cardId))
                .as("H2 里该 NPC 不应再有任何非 REVOKED 的授权行").isEqualTo(0);
        assertThat(data(copy(newOwner.token(), cardId)).get("userId"))
                .as("新卡主可以自复制").isEqualTo(newOwner.userId());
    }

    /** `CharacterShareView` 形状与契约 §43.3 一致：`{shareId, characterId, toUserId, status, usedAt, createdAt}`。 */
    @Test
    void shareViewShape() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "share_shape_owner");
        Actor grantee = shop(groupId, "share_shape_grantee");
        String cardId = createNpc(owner.token(), "授权形状");

        Map<String, Object> share = shareOk(owner.token(), cardId, grantee.userId());
        assertThat(share.keySet()).as("授权字段与 §43.3 冻结形状一致")
                .containsExactlyInAnyOrder("shareId", "characterId", "toUserId",
                        "status", "usedAt", "createdAt");
        assertThat(share.get("characterId")).isEqualTo(cardId);
        assertThat(share.get("toUserId")).isEqualTo(grantee.userId());
        assertThat(share.get("status")).isEqualTo("ACTIVE");
        assertThat(share.get("usedAt")).isNull();
    }

    /** `CopyableNpcView` 形状与契约 §43.3 一致：`{characterId, characterName, ownerId, shareId}`。 */
    @Test
    void copyableViewShape() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "shape_owner");
        Actor grantee = shop(groupId, "shape_grantee");
        String cardId = createNpc(owner.token(), "形状校验");
        String shareId = shareOk(owner.token(), cardId, grantee.userId()).get("shareId").toString();

        List<Map<String, Object>> rows = copyable(grantee.token());
        assertThat(rows).hasSize(1);
        Map<String, Object> row = rows.get(0);
        assertThat(row.keySet()).as("可复制列表字段与 §43.3 冻结形状一致")
                .containsExactlyInAnyOrder("characterId", "characterName", "ownerId", "shareId");
        assertThat(row.get("characterId")).isEqualTo(cardId);
        assertThat(row.get("characterName")).isEqualTo("形状校验");
        assertThat(row.get("ownerId")).isEqualTo(owner.userId());
        assertThat(row.get("shareId")).isEqualTo(shareId);
    }

    // ==================================================================
    // 四、权限矩阵（§43.3：6 端点，玩家 40300 / 匿名 40100）
    // ==================================================================

    /**
     * **玩家 `403 / 40300`，6 端点矩阵**（§43.3 权限口径：整组端点都挂
     * `@PreAuthorize(Roles.SHOP_OR_ADMIN)`）。
     *
     * 与匿名矩阵**共用同一份清单** `NPC_CLONE_ENDPOINTS`；反空转三条（表长 6 / label 去重 6 /
     * 实际执行 6 条）在 {@link #assertMatrixShape} 里对两份矩阵各断言一次。
     */
    @Test
    void playerGets40300OnAllSixEndpoints() {
        MatrixFixture fixture = matrixFixture();
        assertMatrixShape("玩家");
        int checked = 0;
        for (Endpoint endpoint : NPC_CLONE_ENDPOINTS) {
            ResponseEntity<Map> resp = exchange(endpoint.method(),
                    endpointPath(endpoint, fixture.characterId(), fixture.shareId()),
                    endpoint.requestBody(), fixture.player().token());
            assertError(resp, HttpStatus.FORBIDDEN, FORBIDDEN, "玩家 " + endpoint.label());
            checked++;
        }
        assertThat(checked).as("必须逐条执行全部 6 个端点（防漏测还绿）").isEqualTo(6);
    }

    /**
     * **匿名 `401 / 40100`，6 端点矩阵**：与玩家矩阵共用同一份 `NPC_CLONE_ENDPOINTS`。
     *
     * 能区分：某个端点漏挂安全链（匿名可读 / 可写）、清单漏一个端点（反空转三条会红）。
     * 每条失败信息带「方法 + 路径」，红在哪条一眼可见。
     */
    @Test
    void anonymousGets401And40100OnAllSixEndpoints() {
        MatrixFixture fixture = matrixFixture();
        assertMatrixShape("匿名");
        int checked = 0;
        for (Endpoint endpoint : NPC_CLONE_ENDPOINTS) {
            ResponseEntity<Map> resp = exchange(endpoint.method(),
                    endpointPath(endpoint, fixture.characterId(), fixture.shareId()),
                    endpoint.requestBody(), null);
            assertError(resp, HttpStatus.UNAUTHORIZED, UNAUTHORIZED, "匿名 " + endpoint.label());
            checked++;
        }
        assertThat(checked).as("必须逐条执行全部 6 个端点（防漏测还绿）").isEqualTo(6);
    }

    // ==================================================================
    // 辅助
    // ==================================================================

    /** 端点表的一项：方法 + 路径模板 + 可空请求体。 */
    private record Endpoint(HttpMethod method, String path, Map<String, Object> requestBody) {
        String label() {
            return method + " " + path;
        }
    }

    /** 权限矩阵 fixture：真实 NPC + 一条真实授权 + 一个玩家账号。 */
    private record MatrixFixture(Actor player, String characterId, String shareId) {
    }

    private MatrixFixture matrixFixture() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "matrix_owner");
        Actor grantee = shop(groupId, "matrix_grantee");
        Actor player = player(groupId);
        String cardId = createNpc(owner.token(), "权限矩阵");
        String shareId = shareOk(owner.token(), cardId, grantee.userId()).get("shareId").toString();
        return new MatrixFixture(player, cardId, shareId);
    }

    private static void assertMatrixShape(String who) {
        assertThat(NPC_CLONE_ENDPOINTS).as("%s矩阵：端点清单必须覆盖 §43.3 全部 6 个端点", who).hasSize(6);
        assertThat(NPC_CLONE_ENDPOINTS.stream().map(Endpoint::label).distinct().count())
                .as("%s矩阵：端点清单内不得有重复项", who).isEqualTo(6);
    }

    private static String endpointPath(Endpoint endpoint, String characterId, String shareId) {
        return endpoint.path()
                .replace("{characterId}", characterId)
                .replace("{shareId}", shareId);
    }

    private record Actor(String token, String userId) {
    }

    /** 一套天赋 / 技能内容的行 id 与定义 id（测试里要按行改 source_type / source_id）。 */
    private record AbilityContent(String talentRowA, String talentRowB,
                                  String skillRowA, String skillRowB) {
    }

    private Actor admin() {
        String loginName = "it_b36_admin_" + suffix;
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, Roles.ADMIN);
        return new Actor(login(loginName, DEFAULT_PASSWORD), user.getUserId());
    }

    private String createGroup(Actor admin) {
        return createGroup(admin, "main");
    }

    private String createGroup(Actor admin, String tag) {
        return createShopGroup(admin.token(), "it_b36_group_" + tag + "_" + suffix);
    }

    private Actor shop(String groupId, String tag) {
        String loginName = "it_b36_" + tag + "_" + suffix;
        UserEntity user = userService.createShop(loginName, DEFAULT_PASSWORD, loginName, null, groupId);
        return new Actor(login(loginName, DEFAULT_PASSWORD), user.getUserId());
    }

    /** 无组店家（历史 / 测试数据路径；用来验证「NULL 不是同组」）。 */
    private Actor shopWithoutGroup(String tag) {
        String loginName = "it_b36_" + tag + "_" + suffix;
        UserEntity user = userService.createShop(loginName, DEFAULT_PASSWORD, loginName, null);
        return new Actor(login(loginName, DEFAULT_PASSWORD), user.getUserId());
    }

    private Actor player(String groupId) {
        String loginName = "it_b36_player_" + suffix;
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, Roles.PLAYER, groupId);
        return new Actor(login(loginName, DEFAULT_PASSWORD), user.getUserId());
    }

    private static Map<String, Object> body(Object... keyValues) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            body.put(keyValues[i].toString(), keyValues[i + 1]);
        }
        return body;
    }

    // ---------- 建数据：卡 / 定义 / 子行 ----------

    private String createNpc(String token, String name) {
        return createNpc(token, name, null, null);
    }

    /** 建带身份 + 数值的 NPC（等级 3、五属性合计正好 10 点；种族缺行按 0 读）。 */
    private String createNpc(String token, String name, String raceId, String professionId) {
        Map<String, Object> request = body(
                "characterName", name,
                "gender", "F",
                // 此前 raceId 必填；调用方没指定就用夹具种族（真实存在，否则 404）
                "raceId", raceId != null ? raceId : fixtureRaceId(),
                "portraitUrl", "http://example.test/clone.png",
                "background", "副本测试背景",
                "level", 3,
                "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0);
        if (professionId != null) {
            request.put("professionId", professionId);
        }
        ResponseEntity<Map> resp = post("/api/npc-characters", request, token);
        assertThat(resp.getStatusCode()).as("建 NPC 应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    private Map<String, Object> getNpc(String token, String cardId) {
        ResponseEntity<Map> resp = get("/api/npc-characters/" + cardId, token);
        assertThat(resp.getStatusCode()).as("读 NPC 应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private String createRace(String adminToken, String name) {
        ResponseEntity<Map> resp = post("/api/races", body("raceName", name + "_" + suffix), adminToken);
        assertThat(resp.getStatusCode()).as("建种族应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("raceId").toString();
    }

    private String createProfession(String adminToken, String name, Integer skillSlotLimit) {
        Map<String, Object> request = body("professionName", name + "_" + suffix);
        if (skillSlotLimit != null) {
            request.put("skillSlotLimit", skillSlotLimit);
        }
        ResponseEntity<Map> resp = post("/api/professions", request, adminToken);
        assertThat(resp.getStatusCode()).as("建职业应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("professionId").toString();
    }

    private String createItem(String adminToken, Map<String, Object> request) {
        ResponseEntity<Map> resp = post("/api/items", request, adminToken);
        assertThat(resp.getStatusCode()).as("建物品应当成功：%s", request).isEqualTo(HttpStatus.OK);
        return data(resp).get("itemId").toString();
    }

    private Map<String, Object> weaponBody(String name, int volume) {
        return body("itemName", name + "_" + suffix, "itemType", "WEAPON", "volume", volume);
    }

    private Map<String, Object> backpackBody(String name, int volume, int capacity) {
        return body("itemName", name + "_" + suffix, "itemType", "BACKPACK",
                "volume", volume, "capacity", capacity);
    }

    private Map<String, Object> consumableBody(String name, int volume) {
        return body("itemName", name + "_" + suffix, "itemType", "CONSUMABLE",
                "volume", volume, "stackable", 1);
    }

    private Map<String, Object> addItemOk(String token, String cardId, String itemId, Integer quantity) {
        Map<String, Object> request = body("itemId", itemId);
        if (quantity != null) {
            request.put("quantity", quantity);
        }
        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/items", request, token);
        assertThat(resp.getStatusCode()).as("加物品应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private void equipSlotOk(String token, String cardId, Map<String, Object> itemRow, String equipSlot) {
        String rowId = itemRow.get("characterItemId").toString();
        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/items/" + rowId + "/equip",
                body("equipSlot", equipSlot), token);
        assertThat(resp.getStatusCode()).as("装备应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private void removeOk(String token, String cardId, Map<String, Object> itemRow) {
        String rowId = itemRow.get("characterItemId").toString();
        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/items/" + rowId + "/remove",
                null, token);
        assertThat(resp.getStatusCode()).as("移除物品应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String createTalent(String adminToken, String name) {
        ResponseEntity<Map> resp = post("/api/talents",
                body("talentName", name + "_" + suffix, "talentType", "GENERAL", "talentLevel", 1),
                adminToken);
        assertThat(resp.getStatusCode()).as("建天赋应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("talentId").toString();
    }

    private String createSkill(String adminToken, String name) {
        ResponseEntity<Map> resp = post("/api/skills",
                body("skillName", name + "_" + suffix, "skillType", "ACTIVE", "skillLevel", 1,
                        "costPointType", "PROFESSION", "costAmount", 2),
                adminToken);
        assertThat(resp.getStatusCode()).as("建技能应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("skillId").toString();
    }

    private String grantTalent(String token, String cardId, String talentId) {
        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/talents",
                body("talentId", talentId), token);
        assertThat(resp.getStatusCode()).as("授予天赋应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterTalentId").toString();
    }

    private String grantSkill(String token, String cardId, String skillId) {
        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/skills",
                body("skillId", skillId), token);
        assertThat(resp.getStatusCode()).as("授予技能应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterSkillId").toString();
    }

    private void disableTalent(String token, String cardId, String rowId) {
        ResponseEntity<Map> resp = post(
                "/api/characters/" + cardId + "/talents/" + rowId + "/disable", null, token);
        assertThat(resp.getStatusCode()).as("禁用天赋应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private void equipSkill(String token, String cardId, String rowId) {
        ResponseEntity<Map> resp = post(
                "/api/characters/" + cardId + "/skills/" + rowId + "/equip", null, token);
        assertThat(resp.getStatusCode()).as("装配技能应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 物品齐全的一套内容：装备中的背包 / 武器 + 散放可堆叠 3 个 + 一条已移除的武器。 */
    private void seedItemContent(String adminToken, String ownerToken, String cardId) {
        String backpack = createItem(adminToken, backpackBody("克隆背包", 1, 10));
        equipSlotOk(ownerToken, cardId, addItemOk(ownerToken, cardId, backpack, null), "BACKPACK");
        String weapon = createItem(adminToken, weaponBody("克隆武器", 1));
        equipSlotOk(ownerToken, cardId, addItemOk(ownerToken, cardId, weapon, null), "RIGHT_HAND");
        String consumable = createItem(adminToken, consumableBody("克隆消耗品", 1));
        addItemOk(ownerToken, cardId, consumable, 3);
        String removedWeapon = createItem(adminToken, weaponBody("克隆废弃武器", 1));
        removeOk(ownerToken, cardId, addItemOk(ownerToken, cardId, removedWeapon, null));
    }

    /** 天赋 / 技能各两条（含失效天赋、已装配技能），用于「全部行原样复制」判据。 */
    private AbilityContent seedAbilityContent(String adminToken, String ownerToken, String cardId) {
        String talentA = createTalent(adminToken, "克隆天赋甲");
        String talentB = createTalent(adminToken, "克隆天赋乙");
        String talentRowA = grantTalent(ownerToken, cardId, talentA);
        String talentRowB = grantTalent(ownerToken, cardId, talentB);
        disableTalent(ownerToken, cardId, talentRowB);
        String skillA = createSkill(adminToken, "克隆技能甲");
        String skillB = createSkill(adminToken, "克隆技能乙");
        String skillRowA = grantSkill(ownerToken, cardId, skillA);
        String skillRowB = grantSkill(ownerToken, cardId, skillB);
        equipSkill(ownerToken, cardId, skillRowA);
        return new AbilityContent(talentRowA, talentRowB, skillRowA, skillRowB);
    }

    // ---------- 授权 / 复制动作 ----------

    private ResponseEntity<Map> share(String token, String cardId, String toUserId) {
        return post("/api/npc-characters/" + cardId + "/shares", body("toUserId", toUserId), token);
    }

    private Map<String, Object> shareOk(String token, String cardId, String toUserId) {
        ResponseEntity<Map> resp = share(token, cardId, toUserId);
        assertThat(resp.getStatusCode()).as("授权应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private List<Map<String, Object>> copyable(String token) {
        ResponseEntity<Map> resp = get("/api/copyable-npc-characters", token);
        assertThat(resp.getStatusCode()).as("读可复制列表应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return dataList(resp);
    }

    private List<Map<String, Object>> shares(String token, String cardId) {
        ResponseEntity<Map> resp = get("/api/npc-characters/" + cardId + "/shares", token);
        assertThat(resp.getStatusCode()).as("读授权列表应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return dataList(resp);
    }

    private ResponseEntity<Map> revoke(String token, String cardId, String shareId) {
        return post("/api/npc-characters/" + cardId + "/shares/" + shareId + "/revoke", null, token);
    }

    private Map<String, Object> revoked(String token, String cardId, String shareId) {
        ResponseEntity<Map> resp = revoke(token, cardId, shareId);
        assertThat(resp.getStatusCode()).as("撤回应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> abandon(String token, String cardId, String shareId) {
        return post("/api/npc-characters/" + cardId + "/shares/" + shareId + "/abandon", null, token);
    }

    private Map<String, Object> abandoned(String token, String cardId, String shareId) {
        ResponseEntity<Map> resp = abandon(token, cardId, shareId);
        assertThat(resp.getStatusCode()).as("放弃应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> copy(String token, String cardId) {
        return post("/api/npc-characters/" + cardId + "/copy", null, token);
    }

    // ---------- 通用断言 / 读库 ----------

    private void assertError(ResponseEntity<Map> resp, HttpStatus expectedStatus, int expectedCode, String why) {
        assertThat(resp.getStatusCode()).as("%s → 应当 HTTP %s：%s", why, expectedStatus, resp.getBody())
                .isEqualTo(expectedStatus);
        assertThat(resp.getBody().get("code")).as("%s → 应当是 %d", why, expectedCode)
                .isEqualTo(expectedCode);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    /** 把查询结果的每一行压成 `a|b|c` 字符串（跨两行比较用；null 统一成 "null"）。 */
    private List<String> projections(String sql, Object... args) {
        return jdbc.query(sql, (rs, rowNo) -> {
            StringBuilder row = new StringBuilder();
            int columns = rs.getMetaData().getColumnCount();
            for (int i = 1; i <= columns; i++) {
                if (i > 1) {
                    row.append('|');
                }
                row.append(rs.getString(i));
            }
            return row.toString();
        }, args);
    }

    private static Map<String, Object> row(List<Map<String, Object>> rows, String key, Object value) {
        return rows.stream().filter(candidate -> value.equals(candidate.get(key))).findFirst()
                .orElseThrow(() -> new AssertionError("列表里找不到 " + key + "=" + value + "：" + rows));
    }
}

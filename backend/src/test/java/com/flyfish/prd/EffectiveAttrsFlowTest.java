package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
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
 * （D54）端到端测试：**角色卡有效属性**（契约 `docs/接口契约.md` §40；
 * 规则正本 `docs/业务规则契约.md` §16；应用层校验第 59 条）。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 视图形状 / 基础值 | §40.3：`{characterId, base, modifiers, effective}` 字段名逐字；`base` 取 `T_CHARACTER` 五项（NULL 按 0） |
 * | 天赋生效行 | §40.4 第 1、2 条：`EFFECTIVE` 行 + 定义 `ENABLED` + 属性行启用 → 并入；`sourceType = TALENT`、`sourceName` = 天赋名 |
 * | 天赋失效 / 定义停用 / 重新启用 | §40.4 第 2、8 条：失效行与停用定义**下一次计算立即不计入**（无缓存） |
 * | 被动技能 | §40.4 第 3 条：`EQUIPPED` + 定义 `ENABLED` + `skill_type = PASSIVE` 才并入；**主动技能装配不并入** |
 * | 技能拆下 / 定义停用 | §40.4 第 3、8 条：拆下或停用后立即不计入 |
 * | 物品 | §40.4 第 4 条：`HELD` + `equip_slot` 非空 + 定义启用 + 属性行启用；散放 / 已移除 / 停用效果不算 |
 * | 物品卸下 / 定义停用 | §40.4 第 4、8 条：卸下或停用后立即不计入 |
 * | 四路叠加 / 不封顶 | §40.4 第 5 条：四路求和、不封顶、不取整（远超 999 也不裁剪） |
 * | 多来源 / 负值 | §40.4 第 5 条 / §40.3：多个来源逐条并入；`value` 可为负，有效属性不做下限裁剪 |
 * | `value = 0` 不返回 | §40.3：`value` 为 0 的行不进 `modifiers`（汇总不受影响） |
 * | 排序 | §40.3：按 `sourceType`（TALENT → SKILL → ITEM）再按 `sourceId` 升序 |
 * | 权限矩阵（放行） | §40.3 / §40.5：卡主（NPC → 店家 / 玩家卡 → 玩家）、该角色 `PREPARING` 与 `ONGOING` 战役的店家 → 200 |
 * | 权限矩阵（拒绝） | §40.3 / §40.5：他店店家 / 其他玩家 / 非归属管理员 → `40302`；匿名 → `401`；不可见 → `40406`；战役已结束 → `40302` |
 *
 * 战斗侧（天赋 + 被动技能参与先手 / 命中 / 伤害、增益只算临时、被动技能施放 → `40938`）
 * 在 `BattleFlowTest` 的「」一节，那边已有战斗夹具。
 *
 * # 夹具纪律
 *
 * 定义（天赋 / 技能 / 物品）走**真实管理端接口**（顺带覆盖定义写入面）；
 * 角色卡数值、战役角色卡行直接落库——这些列本批没有写接口（与 `BattleFlowTest` 同一条做法），
 * 造的是**前置状态**，不是被测行为。断言一律打在被测端点返回的字段上。
 */
class EffectiveAttrsFlowTest extends AbstractApiTest {

    private static final String EFFECTIVE_ATTRS = "/effective-attrs";

    // ==================== 视图形状 / 基础值 ====================

    /**
     * `EffectiveAttrsView` / `EffectiveAttrModifierView` 字段名逐字（§40.3）；
     * 无任何来源时 `modifiers` 为空、`effective = base`；基础值来自 `T_CHARACTER`（NULL 按 0）。
     */
    @Test
    void viewExposesContractShapeAndBaseValues() {
        World world = newWorld();
        String characterId = newNpcCard(world.token(), "形状角色");

        // 历史行：五项全 NULL → 全部按 0 读
        Map<String, Object> nullBase = ok(get(attrsPath(characterId), world.token()), "五项全空也能读");
        assertThat(nullBase.keySet())
                .containsExactlyInAnyOrder("characterId", "base", "modifiers", "effective");
        assertThat(nullBase.get("characterId")).isEqualTo(characterId);
        assertThat(attrMap(nullBase, "base")).containsOnly(
                Map.entry("strength", 0), Map.entry("constitution", 0), Map.entry("spirit", 0),
                Map.entry("agility", 0), Map.entry("charm", 0));
        assertThat(listOf(nullBase, "modifiers")).as("没有任何来源 → 明细为空").isEmpty();
        assertThat(attrMap(nullBase, "effective")).isEqualTo(attrMap(nullBase, "base"));

        // 写入基础五项后原样回显（不叠加任何来源）
        setBase(characterId, 3, 4, 5, 6, 7);
        Map<String, Object> view = ok(get(attrsPath(characterId), world.token()), "基础五项回显");
        assertThat(attrMap(view, "base")).containsOnly(
                Map.entry("strength", 3), Map.entry("constitution", 4), Map.entry("spirit", 5),
                Map.entry("agility", 6), Map.entry("charm", 7));
        assertThat(attrMap(view, "effective")).isEqualTo(attrMap(view, "base"));
        assertThat(listOf(view, "modifiers")).isEmpty();
    }

    // ==================== 天赋 ====================

    /**
     * 天赋 `EFFECTIVE` 行 + 定义 `ENABLED` → 并入；`sourceType = TALENT`、`sourceName` = 天赋名、
     * `value` 可为负（§40.3 / §40.4 第 2 条）。
     */
    @Test
    void talentEffectiveRowJoinsWithSourceNameAndSignedValue() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "天赋角色");
        setBase(characterId, 1, 1, 1, 1, 1);
        String talentName = "力量天赋_" + suffix;
        String talentId = createTalent(admin, talentName, List.of(
                effect("STRENGTH", 2), effect("AGILITY", -1))).get("talentId").toString();
        grantTalent(world.token(), characterId, talentId);

        Map<String, Object> view = ok(get(attrsPath(characterId), world.token()), "天赋生效行并入");
        List<Map<String, Object>> modifiers = listOf(view, "modifiers");
        assertThat(modifiers).as("一条天赋 → 两条来源明细").hasSize(2);
        assertThat(modifiers).allSatisfy(row -> {
            assertThat(row.get("sourceType")).isEqualTo("TALENT");
            assertThat(row.get("sourceId")).isEqualTo(talentId);
            assertThat(row.get("sourceName")).isEqualTo(talentName);
        });
        assertThat(modifierValues(modifiers)).containsOnly(
                Map.entry("STRENGTH", 2), Map.entry("AGILITY", -1));
        assertThat(attrMap(view, "effective")).containsOnly(
                Map.entry("strength", 3), Map.entry("constitution", 1), Map.entry("spirit", 1),
                Map.entry("agility", 0), Map.entry("charm", 1));
    }

    /** 天赋行失效 / 定义停用 → 立即不再计入；重新启用 / 生效后立刻又计入（§40.4 第 2、8 条，无缓存）。 */
    @Test
    void talentInvalidRowOrDisabledDefinitionIsExcludedImmediately() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "天赋状态角色");
        setBase(characterId, 1, 0, 0, 0, 0);
        String talentId = createTalent(admin, "状态天赋_" + suffix,
                List.of(effect("STRENGTH", 5))).get("talentId").toString();
        String characterTalentId = grantTalent(world.token(), characterId, talentId);
        assertThat(attrMap(ok(get(attrsPath(characterId), world.token()), "生效中"), "effective"))
                .as("生效中：力量 1 + 5 = 6").containsEntry("strength", 6);

        // 解除授予 → 下一次查询立即不计入（契约 §94：解除授予 = 不再拥有）
        ok(post("/api/characters/" + characterId + "/talents/" + characterTalentId + "/revoke", null,
                world.token()), "解除授予天赋");
        Map<String, Object> disabled = ok(get(attrsPath(characterId), world.token()), "已解除行不计入");
        assertThat(listOf(disabled, "modifiers")).isEmpty();
        assertThat(attrMap(disabled, "effective")).containsEntry("strength", 1);

        // 重新授予（已解除的行被重新激活），但定义停用 → 仍不计入
        ok(post("/api/characters/" + characterId + "/talents", body("talentId", talentId),
                world.token()), "重新授予天赋");
        ok(post("/api/talents/" + talentId + "/disable", null, admin), "停用天赋定义");
        assertThat(attrMap(ok(get(attrsPath(characterId), world.token()), "停用定义不计入"), "effective"))
                .as("定义停用 → 只有基础值").containsEntry("strength", 1);

        // 定义启用 → 马上又计入（证明上面不是缓存没刷新）
        ok(post("/api/talents/" + talentId + "/enable", null, admin), "启用天赋定义");
        assertThat(attrMap(ok(get(attrsPath(characterId), world.token()), "重新启用后计入"), "effective"))
                .containsEntry("strength", 6);
    }

    // ==================== 被动技能 ====================

    /**
     * 技能这一路：`EQUIPPED`（**授予即装配**，契约 §94）+ 定义 `ENABLED` + `skill_type = PASSIVE` 才并入；
     * **主动技能授予后不并入**（其效果走施放增益）、定义停用 / 解除授予后不计入（§40.4 第 3、8 条）。
     */
    @Test
    void passiveSkillJoinsOnlyWhenEquippedAndPassiveAndEnabled() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "技能角色");
        setBase(characterId, 0, 0, 0, 1, 0);

        String passiveName = "被动敏捷_" + suffix;
        String passiveId = createSkill(admin, passiveName, "PASSIVE",
                List.of(effect("AGILITY", 3))).get("skillId").toString();
        grantSkill(world.token(), characterId, passiveId);

        // 授予即装配：被动技能立刻并入
        Map<String, Object> equipped = ok(get(attrsPath(characterId), world.token()), "授予即生效");
        assertThat(modifierValues(listOf(equipped, "modifiers")))
                .containsOnly(Map.entry("AGILITY", 3));
        assertThat(listOf(equipped, "modifiers").get(0).get("sourceType")).isEqualTo("SKILL");
        assertThat(listOf(equipped, "modifiers").get(0).get("sourceName")).isEqualTo(passiveName);
        assertThat(attrMap(equipped, "effective")).containsEntry("agility", 4);

        // 主动技能：授予后**不并入**（反证：否则这里会多出 SPIRIT 9）
        String activeId = createSkill(admin, "主动精神_" + suffix, "ACTIVE",
                List.of(effect("SPIRIT", 9))).get("skillId").toString();
        grantSkill(world.token(), characterId, activeId);
        Map<String, Object> withActive = ok(get(attrsPath(characterId), world.token()), "主动技能不并入");
        assertThat(listOf(withActive, "modifiers")).as("主动技能授予不产生常驻明细").hasSize(1);
        assertThat(attrMap(withActive, "effective")).as("精神仍然是基础 0").containsEntry("spirit", 0);

        // 解除授予被动技能 → 立即不计入
        String passiveRowId = rowIdOfSkill(world.token(), characterId, passiveId);
        ok(post("/api/characters/" + characterId + "/skills/" + passiveRowId + "/revoke", null,
                world.token()), "解除授予被动技能");
        assertThat(listOf(ok(get(attrsPath(characterId), world.token()), "解除授予后"), "modifiers")).isEmpty();

        // 重新授予（旧行被重新激活）+ 定义停用 → 不计入
        ok(post("/api/characters/" + characterId + "/skills", body("skillId", passiveId),
                world.token()), "重新授予");
        ok(post("/api/skills/" + passiveId + "/disable", null, admin), "停用技能定义");
        assertThat(listOf(ok(get(attrsPath(characterId), world.token()), "停用技能定义后"), "modifiers"))
                .isEmpty();
    }

    // ==================== 物品 ====================

    /**
     * 物品这一路：`HELD` + `equip_slot` 非空 + 定义启用 + 属性行启用 → 并入；
     * 散放 / 已移除 / 停用效果 / 停用定义都不算（§40.4 第 4 条）。
     */
    @Test
    void equippedItemJoinsOnlyWhenHeldAndSlottedAndDefinitionEnabled() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "物品角色");
        setBase(characterId, 1, 0, 0, 0, 0);
        ensureBackpack(world.token(), admin, characterId);

        String itemName = "力量武器_" + suffix;
        String itemId = createItem(admin, itemName, List.of(effect("STRENGTH", 4)))
                .get("itemId").toString();
        String rowId = addCharacterItem(world.token(), characterId, itemId);
        // 散放：不计入
        assertThat(listOf(ok(get(attrsPath(characterId), world.token()), "散放"), "modifiers")).isEmpty();

        // 装备到左手 → 计入
        ok(post("/api/characters/" + characterId + "/items/" + rowId + "/equip",
                body("equipSlot", "LEFT_HAND"), world.token()), "装备物品");
        Map<String, Object> equipped = ok(get(attrsPath(characterId), world.token()), "装备后计入");
        assertThat(modifierValues(listOf(equipped, "modifiers")))
                .containsOnly(Map.entry("STRENGTH", 4));
        assertThat(listOf(equipped, "modifiers").get(0).get("sourceName")).isEqualTo(itemName);
        assertThat(attrMap(equipped, "effective")).containsEntry("strength", 5);

        // 卸下 → 立即不计入
        ok(post("/api/characters/" + characterId + "/items/" + rowId + "/unequip", null,
                world.token()), "卸下物品");
        assertThat(listOf(ok(get(attrsPath(characterId), world.token()), "卸下后"), "modifiers")).isEmpty();

        // 重新装备 + 定义停用 → 不计入（定义停用是「不再发放」，但有效属性口径要求定义启用）
        ok(post("/api/characters/" + characterId + "/items/" + rowId + "/equip",
                body("equipSlot", "LEFT_HAND"), world.token()), "重新装备");
        ok(post("/api/items/" + itemId + "/disable", null, admin), "停用物品定义");
        assertThat(listOf(ok(get(attrsPath(characterId), world.token()), "停用物品定义后"), "modifiers"))
                .isEmpty();
    }

    // ==================== 四路叠加 / 不封顶 ====================

    /**
     * 四路叠加（基础 + 天赋 + 被动技能 + 物品），**不封顶**：总和远超 999 也不裁剪（§40.4 第 5 条）。
     */
    @Test
    void fourSourcesSumWithoutAnyCap() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "叠加角色");
        setBase(characterId, 1, 0, 0, 0, 0);
        ensureBackpack(world.token(), admin, characterId);

        String talentId = createTalent(admin, "叠加天赋_" + suffix,
                List.of(effect("STRENGTH", 999))).get("talentId").toString();
        grantTalent(world.token(), characterId, talentId);
        String passiveId = createSkill(admin, "叠加被动_" + suffix, "PASSIVE",
                List.of(effect("STRENGTH", 999))).get("skillId").toString();
        String passiveRowId = grantSkill(world.token(), characterId, passiveId);
        String itemId = createItem(admin, "叠加武器_" + suffix,
                List.of(effect("STRENGTH", 999))).get("itemId").toString();
        String itemRowId = addCharacterItem(world.token(), characterId, itemId);
        ok(post("/api/characters/" + characterId + "/items/" + itemRowId + "/equip",
                body("equipSlot", "LEFT_HAND"), world.token()), "装备叠加物品");

        Map<String, Object> view = ok(get(attrsPath(characterId), world.token()), "四路叠加");
        assertThat(listOf(view, "modifiers")).as("三个来源各一条明细").hasSize(3);
        assertThat(attrMap(view, "effective").get("strength"))
                .as("1 + 999 × 3 = 2998，不封顶、不取整").isEqualTo(2998);
        assertThat(attrMap(view, "base")).containsEntry("strength", 1);
    }

    // ==================== value = 0 的行不返回 ====================

    /** `value = 0` 的来源行不进 `modifiers`（§40.3），且不影响 `effective`。 */
    @Test
    void zeroValueModifierRowsAreOmitted() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "零值角色");
        setBase(characterId, 1, 0, 0, 0, 0);

        String talentId = createTalent(admin, "零值天赋_" + suffix, List.of(
                effect("STRENGTH", 2), effect("CHARM", 0))).get("talentId").toString();
        grantTalent(world.token(), characterId, talentId);

        Map<String, Object> view = ok(get(attrsPath(characterId), world.token()), "零值行不返回");
        List<Map<String, Object>> modifiers = listOf(view, "modifiers");
        assertThat(modifiers).as("只有 CHARM=0 那一行被过滤掉").hasSize(1);
        assertThat(modifiers.get(0).get("attrCode")).isEqualTo("STRENGTH");
        assertThat(attrMap(view, "effective"))
                .containsEntry("strength", 3)
                .containsEntry("charm", 0);
    }

    // ==================== 排序 ====================

    /**
     * `modifiers` 按 `sourceType`（TALENT → SKILL → ITEM）再按 `sourceId` 升序（§40.3）。
     *
     * 两件物品同时装备：`sourceId` 必须升序，不能靠数据库返回顺序。
     */
    @Test
    void modifiersAreOrderedBySourceTypeThenSourceId() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "排序角色");
        ensureBackpack(world.token(), admin, characterId);

        String talentId = createTalent(admin, "排序天赋_" + suffix,
                List.of(effect("STRENGTH", 1))).get("talentId").toString();
        grantTalent(world.token(), characterId, talentId);
        String passiveId = createSkill(admin, "排序被动_" + suffix, "PASSIVE",
                List.of(effect("AGILITY", 1))).get("skillId").toString();
        String passiveRowId = grantSkill(world.token(), characterId, passiveId);
        String firstItemId = createItem(admin, "排序物品甲_" + suffix,
                List.of(effect("CHARM", 1))).get("itemId").toString();
        String secondItemId = createItem(admin, "排序物品乙_" + suffix,
                List.of(effect("SPIRIT", 1))).get("itemId").toString();
        String firstRow = addCharacterItem(world.token(), characterId, firstItemId);
        ok(post("/api/characters/" + characterId + "/items/" + firstRow + "/equip",
                body("equipSlot", "LEFT_HAND"), world.token()), "装备甲");
        String secondRow = addCharacterItem(world.token(), characterId, secondItemId);
        ok(post("/api/characters/" + characterId + "/items/" + secondRow + "/equip",
                body("equipSlot", "RIGHT_HAND"), world.token()), "装备乙");

        List<Map<String, Object>> modifiers =
                listOf(ok(get(attrsPath(characterId), world.token()), "排序视图"), "modifiers");
        assertThat(modifiers).extracting(row -> row.get("sourceType"))
                .as("先 TALENT，再 SKILL，最后 ITEM").containsExactly("TALENT", "SKILL", "ITEM", "ITEM");

        List<String> itemSourceIds = modifiers.stream()
                .filter(row -> "ITEM".equals(row.get("sourceType")))
                .map(row -> row.get("sourceId").toString())
                .toList();
        assertThat(itemSourceIds).as("同一来源类型内按 sourceId 升序").isSorted();
    }

    // ==================== 多条来源 / 负值 ====================

    /** 同一天赋类型下**多个来源**都并入（逐条明细、逐项求和），不是「只取第一个」。 */
    @Test
    void multipleTalentsAllJoinAndSum() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "双天赋角色");
        setBase(characterId, 1, 0, 0, 0, 0);

        String firstId = createTalent(admin, "天赋甲_" + suffix,
                List.of(effect("STRENGTH", 2))).get("talentId").toString();
        String secondId = createTalent(admin, "天赋乙_" + suffix,
                List.of(effect("STRENGTH", 3), effect("AGILITY", 1))).get("talentId").toString();
        grantTalent(world.token(), characterId, firstId);
        grantTalent(world.token(), characterId, secondId);

        Map<String, Object> view = ok(get(attrsPath(characterId), world.token()), "双天赋并入");
        assertThat(listOf(view, "modifiers")).as("2 条天赋 → 3 条明细").hasSize(3);
        assertThat(attrMap(view, "effective"))
                .as("力量 1 + 2 + 3 = 6；敏捷 1").containsEntry("strength", 6)
                .containsEntry("agility", 1);
    }

    /**
     * `value` 可为负（§40.3）：有效属性**没有下限裁剪**（与「不封顶」同一口径），
     * 明细里负数照常返回。
     */
    @Test
    void negativeModifiersAreKeptWithoutFloorClamp() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "负值角色");
        setBase(characterId, 1, 0, 0, 0, 0);
        String talentId = createTalent(admin, "负值天赋_" + suffix,
                List.of(effect("STRENGTH", -5))).get("talentId").toString();
        grantTalent(world.token(), characterId, talentId);

        Map<String, Object> view = ok(get(attrsPath(characterId), world.token()), "负值明细");
        assertThat(modifierValues(listOf(view, "modifiers")))
                .containsOnly(Map.entry("STRENGTH", -5));
        assertThat(attrMap(view, "effective")).as("1 − 5 = −4，不做下限裁剪")
                .containsEntry("strength", -4);
    }

    // ==================== 权限矩阵 ====================

    /**
     * §40.3 的**放行**半边：卡主（NPC 卡主 = 店家、玩家卡主 = 玩家），或该角色
     * `PREPARING` / `ONGOING` 战役的店家 → 200。
     */
    @Test
    void permissionMatrixAllowsOwnerAndShopOfOpenCampaign() {
        World world = newWorld();
        String player = createUserAndLogin("it_b33_p_" + suffix, Roles.PLAYER);
        String playerCard = newPlayerCard(player, "权限玩家卡");
        campaignCharacter(world.campaignId(), playerCard, "ACTIVE");

        // 卡主（玩家）
        assertThat(ok(get(attrsPath(playerCard), player), "卡主读自己的卡").get("characterId"))
                .isEqualTo(playerCard);

        // 该角色未结束战役的店家：战役默认 PREPARING
        assertThat(ok(get(attrsPath(playerCard), world.token()), "PREPARING 战役的店家")
                .get("characterId")).isEqualTo(playerCard);

        // ONGOING 同样放行
        jdbc.update("update public.t_campaign set status = ? where campaign_id = ?",
                "ONGOING", world.campaignId());
        assertThat(ok(get(attrsPath(playerCard), world.token()), "ONGOING 战役的店家")
                .get("characterId")).isEqualTo(playerCard);

        // NPC 卡：卡主是店家，店家自己读自己的 NPC 卡（无战役也放行）
        String npcCard = newNpcCard(world.token(), "权限 NPC");
        assertThat(ok(get(attrsPath(npcCard), world.token()), "店家读自己的 NPC 卡")
                .get("characterId")).isEqualTo(npcCard);
    }

    /**
     * §40.3 的**拒绝**半边：他店店家 / 其他玩家 / 非归属管理员 → `40302`；
     * 匿名 → `401`；角色不可见 → `40406`；战役已结束的店家 → `40302`（§40.5）。
     */
    @Test
    void permissionMatrixRejectsOutsidersAndInvisibleCharacters() {
        World world = newWorld();
        String admin = adminToken();
        String player = createUserAndLogin("it_b33_p2_" + suffix, Roles.PLAYER);
        String playerCard = newPlayerCard(player, "权限拒绝卡");
        campaignCharacter(world.campaignId(), playerCard, "ACTIVE");

        String otherShop = createShopAndLogin("it_b33_s2_" + suffix);
        String otherPlayer = createUserAndLogin("it_b33_p3_" + suffix, Roles.PLAYER);

        assertCode(get(attrsPath(playerCard), otherShop), HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(get(attrsPath(playerCard), otherPlayer), HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(get(attrsPath(playerCard), admin),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(get(attrsPath(playerCard), null),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        assertCode(get(attrsPath("ch_missing_" + suffix), world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);

        // 已结束战役的店家不再放行（「未结束」= PREPARING / ONGOING）
        jdbc.update("update public.t_campaign set status = ? where campaign_id = ?",
                "COMPLETED", world.campaignId());
        assertCode(get(attrsPath(playerCard), world.token()),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 类别不是已知两种之一 → 按「不可见」处理（40406），不泄漏存在性
        jdbc.update("update public.t_character set character_kind = ? where character_id = ?",
                "MONSTER", playerCard);
        assertCode(get(attrsPath(playerCard), player),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
    }

    // ==================== ：角色状态（D56 / 契约 §41） ====================

    /**
     * §41.3 / §41.4 第 2、7 条：`ACTIVE` 且 `remaining_rounds > 0` 的角色状态并入有效属性——
     * 明细 `sourceType = STATE`、`remainingRounds` 非空（其它来源为 `null`）、排序排在
     * `TALENT → SKILL → ITEM → STATE` 的最后。
     */
    @Test
    void activeStateJoinsModifiersWithRemainingRoundsAndSortsLast() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "状态有效属性角色");
        setBase(characterId, 1, 0, 0, 0, 0);

        String talentId = createTalent(admin, "状态旁天赋_" + suffix,
                List.of(effect("CONSTITUTION", 1))).get("talentId").toString();
        grantTalent(world.token(), characterId, talentId);
        String stateSkill = createSkill(admin, "状态来源技能_" + suffix, "ACTIVE", List.of())
                .get("skillId").toString();
        insertState(characterId, "STRENGTH", 3, 2, "ACTIVE", stateSkill);

        Map<String, Object> view = ok(get(attrsPath(characterId), world.token()), "状态并入");
        List<Map<String, Object>> modifiers = listOf(view, "modifiers");
        assertThat(modifiers).hasSize(2);
        assertThat(modifiers.get(0).get("sourceType")).isEqualTo("TALENT");
        assertThat(modifiers.get(0).get("remainingRounds")).as("常驻来源没有剩余回合").isNull();
        Map<String, Object> state = modifiers.get(1);
        assertThat(state.get("sourceType")).as("§41.3：sourceType 允许 STATE").isEqualTo("STATE");
        assertThat(state.get("sourceId")).isEqualTo(stateSkill);
        assertThat(state.get("sourceName")).isEqualTo("状态来源技能_" + suffix);
        assertThat(state.get("attrCode")).isEqualTo("STRENGTH");
        assertThat(state.get("value")).isEqualTo(3);
        assertThat(state.get("remainingRounds")).isEqualTo(2);
        assertThat(attrMap(view, "effective")).as("基础力量 1 + 状态 3").containsEntry("strength", 4);
    }

    /** §41.4 第 2、7 条：`EXPIRED` 与 `remaining_rounds = 0` 的状态不出现在明细里；行保留。 */
    @Test
    void expiredAndZeroRoundStatesAreExcludedButRowsAreKept() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "到期状态角色");
        setBase(characterId, 1, 0, 0, 0, 0);
        String stateSkill = createSkill(admin, "到期来源技能_" + suffix, "ACTIVE", List.of())
                .get("skillId").toString();
        insertState(characterId, "STRENGTH", 5, 1, "ACTIVE", stateSkill);
        insertState(characterId, "STRENGTH", 50, 0, "EXPIRED", stateSkill);
        insertState(characterId, "STRENGTH", 50, 0, "ACTIVE", stateSkill);

        Map<String, Object> view = ok(get(attrsPath(characterId), world.token()), "只剩一条生效");
        assertThat(listOf(view, "modifiers")).hasSize(1);
        assertThat(attrMap(view, "effective")).as("基础 1 + 5；到期 / 0 回合不加成").containsEntry("strength", 6);
        assertThat(jdbc.queryForObject("select count(*) from public.t_character_state"
                + " where character_id = ?", Integer.class, characterId)).as("行保留（约定 2）").isEqualTo(3);
    }

    /** §41.4 第 4、5 条：多条状态与被动技能**累加、不封顶**；同来源重复施放不合并。 */
    @Test
    void repeatedStatesAndPassiveSkillStackWithoutCap() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "叠加有效属性角色");
        setBase(characterId, 0, 0, 0, 0, 0);
        String passiveId = createSkill(admin, "叠加被动_" + suffix, "PASSIVE",
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        equipSkill(world.token(), characterId, passiveId);
        String stateSkill = createSkill(admin, "叠加状态来源_" + suffix, "ACTIVE", List.of())
                .get("skillId").toString();
        insertState(characterId, "STRENGTH", 3, 1, "ACTIVE", stateSkill);
        insertState(characterId, "STRENGTH", 3, 1, "ACTIVE", stateSkill);

        Map<String, Object> view = ok(get(attrsPath(characterId), world.token()), "累加不封顶");
        assertThat(attrMap(view, "effective")).as("被动 1 + 3 + 3 = 7").containsEntry("strength", 7);
        assertThat(listOf(view, "modifiers")).hasSize(3);
    }

    // ==================== 夹具 ====================

    /** 一套「店家 + 已发布且已上架的剧本 + 战役（默认 `PREPARING`）」；有效属性端点不需要地图。 */
    private record World(String token, String campaignId) {
    }

    private String adminToken() {
        return createUserAndLogin("it_b33_admin_" + suffix, Roles.ADMIN);
    }

    private World newWorld() {
        String token = createShopAndLogin("it_b33_shop_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "批次33剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves", body(
                "bookshelfName", "批次33书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "批次33团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        return new World(token, campaignId);
    }

    private String newNpcCard(String token, String name) {
        return data(post("/api/npc-characters",
                body("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    private String newPlayerCard(String token, String name) {
        return data(post("/api/characters",
                body("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    /** 战役角色卡（`T_CAMPAIGN_CHARACTER`）：本批没有写接口，直接落库造前置状态。 */
    private String campaignCharacter(String campaignId, String characterId, String status) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                id, campaignId, characterId, status, "FIGHTABLE", now, now);
        return id;
    }

    /** 基础五项（建卡接口不接收数值列，见 §5.2 / §14.2）。 */
    private void setBase(String characterId, int strength, int constitution, int spirit,
                         int agility, int charm) {
        jdbc.update("update public.t_character set level = 1, strength = ?, constitution = ?,"
                        + " spirit = ?, agility = ?, charm = ?, updated_at = ? where character_id = ?",
                strength, constitution, spirit, agility, charm, LocalDateTime.now(), characterId);
    }

    // ---------- 定义（管理端）+ 角色行（卡主写接口） ----------

    private Map<String, Object> createTalent(String admin, String name, List<Map<String, Object>> effects) {
        return ok(post("/api/talents", body(
                "talentName", name, "talentType", "GENERAL", "talentLevel", 1,
                "effects", effects), admin), "建天赋应当成功");
    }

    private String grantTalent(String token, String characterId, String talentId) {
        return ok(post("/api/characters/" + characterId + "/talents", body("talentId", talentId), token),
                "授予天赋应当成功").get("characterTalentId").toString();
    }

    private Map<String, Object> createSkill(String admin, String name, String skillType,
                                            List<Map<String, Object>> effects) {
        Map<String, Object> request = body(
                "skillName", name, "skillType", skillType, "skillLevel", 1,
                "effects", effects);
        if ("ACTIVE".equals(skillType)) {
            request.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)));
        }
        return ok(post("/api/skills", request, admin), "建技能应当成功");
    }

    private String grantSkill(String token, String characterId, String skillId) {
        return ok(post("/api/characters/" + characterId + "/skills", body("skillId", skillId), token),
                "授予技能应当成功").get("characterSkillId").toString();
    }

    /** 授予技能（契约 §94 起**授予即装配**，不再有单独的装配步骤）。 */
    private void equipSkill(String token, String characterId, String skillId) {
        grantSkill(token, characterId, skillId);
    }

    /** 从能力面板里按定义 id 找已授予的技能行 id（解除授予要用行 id）。 */
    private String rowIdOfSkill(String token, String characterId, String skillId) {
        Map<String, Object> view = ok(get("/api/characters/" + characterId + "/abilities", token),
                "读能力面板");
        for (Object raw : (List<?>) view.get("skills")) {
            Map<String, Object> row = (Map<String, Object>) raw;
            if (skillId.equals(row.get("skillId"))) {
                return row.get("characterSkillId").toString();
            }
        }
        throw new AssertionError("找不到已授予的技能行：" + skillId);
    }

    /** 角色状态行（直接落库造前置状态：本批只由「战斗外施放」生成，端点路径由 CharacterStateFlowTest 覆盖）。 */
    private void insertState(String characterId, String attrCode, int modifierValue,
                             int remainingRounds, String status, String sourceId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_state"
                        + " (state_id, character_id, attr_code, modifier_value, source_type, source_id,"
                        + " remaining_rounds, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                newId("st"), characterId, attrCode, modifierValue, "SKILL", sourceId,
                remainingRounds, status, now, now);
    }

    private Map<String, Object> createItem(String admin, String name, List<Map<String, Object>> effects) {
        return ok(post("/api/items", body(
                "itemName", name, "itemType", "WEAPON", "volume", 1,
                "effects", effects), admin), "建物品应当成功");
    }

    /**
     * 先给角色装一个背包（校验第 10 条：散放非背包物品要求已装备背包）。
     * 背包本身散放豁免，加进来后再装备到 `BACKPACK` 槽。
     */
    private void ensureBackpack(String token, String admin, String characterId) {
        String backpackId = ok(post("/api/items", body(
                "itemName", "测试背包_" + suffix, "itemType", "BACKPACK",
                "volume", 0, "capacity", 100), admin), "建背包应当成功")
                .get("itemId").toString();
        String rowId = addCharacterItem(token, characterId, backpackId);
        ok(post("/api/characters/" + characterId + "/items/" + rowId + "/equip",
                body("equipSlot", "BACKPACK"), token), "装备背包应当成功");
    }

    private String addCharacterItem(String token, String characterId, String itemId) {
        return ok(post("/api/characters/" + characterId + "/items",
                body("itemId", itemId, "quantity", 1), token), "加物品应当成功")
                .get("characterItemId").toString();
    }

    private Map<String, Object> effect(String attrCode, int numValue) {
        return Map.of("attrCode", attrCode, "numValue", numValue);
    }

    // ---------- 端点 / 响应 ----------

    private String attrsPath(String characterId) {
        return "/api/characters/" + characterId + EFFECTIVE_ATTRS;
    }

    /** 读 `base` / `effective` 这段五项属性为 `{strength, constitution, spirit, agility, charm}`。 */
    @SuppressWarnings("unchecked")
    private Map<String, Integer> attrMap(Map<String, Object> view, String section) {
        Object value = view.get(section);
        assertThat(value).as("字段 %s 应当是对象", section).isInstanceOf(Map.class);
        Map<String, Integer> attrs = new HashMap<>();
        ((Map<String, Object>) value).forEach(
                (key, raw) -> attrs.put(key, ((Number) raw).intValue()));
        return attrs;
    }

    /** 明细里的 `{attrCode → value}`（同一属性多来源时由用例自己保证不重复）。 */
    private Map<String, Integer> modifierValues(List<Map<String, Object>> modifiers) {
        Map<String, Integer> values = new HashMap<>();
        for (Map<String, Object> row : modifiers) {
            values.put(row.get("attrCode").toString(), ((Number) row.get("value")).intValue());
        }
        return values;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOf(Map<String, Object> view, String field) {
        Object value = view.get(field);
        assertThat(value).as("字段 %s 应当是数组", field).isInstanceOf(List.class);
        return (List<Map<String, Object>>) value;
    }

    // ---------- 小工具 ----------

    private Map<String, Object> ok(ResponseEntity<Map> resp, String message) {
        assertThat(resp.getStatusCode()).as(message + "（body=%s）", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }

    /** 可变 body：{@code Map.of} 不收 null，而"不传某个可选字段"正是这里要表达的东西。 */
    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                body.put((String) keyValues[i], keyValues[i + 1]);
            }
        }
        return body;
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }
}

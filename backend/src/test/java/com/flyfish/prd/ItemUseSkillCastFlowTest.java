package com.flyfish.prd;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.item.HoldStatuses;
import com.flyfish.prd.item.ItemTypes;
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
 * （D53）端到端测试：物品使用 / 技能施放（契约 {@code docs/接口契约.md} §39；
 * 应用层校验第 57 / 58 条）。
 *
 * # 每个用例保护哪一条契约
 *
 * | 用例 | 契约 |
 * |---|---|
 * | 物品定义 ×2 | §39.2 / §39.3：`healAmount` 落库、视图 15 项（此前 16 项，多 `weaponDamage`）；校验 0~999、**仅消耗品可 > 0**、PUT 整体替换 |
 * | 技能定义 | §39.2 / §39.3：`buffDurationRounds` 视图字段；校验 0~99、缺省 0、PUT 整体替换 |
 * | 角色卡技能视图 | §39.3：`CharacterSkillView` 加 `buffDurationRounds` |
 * | 战斗内使用物品 ×6 | §39.3 / §39.4：`ITEM_USE` 行动记录（`item_id` + 目标治疗前后生命值）、治疗封顶、满血仍消耗、堆叠减量到 0 → `REMOVED` 清槽、不可堆叠直接 `REMOVED`、不可用物品 `40018` / `40415` / `40416` |
 * | 战斗内目标 / 行动者规则 ×2 | §39.3：`40413` / `40935` / `40916` / `40936`；目标允许不可战斗者 |
 * | 战斗内施放技能 ×4 | §39.5：扣职业点 / 心灵点、生成 `T_BATTLE_BUFF`（`source_type = SKILL`、`remaining = 定义值`）、重复施放叠加新行、多效果行、目标不可战斗 |
 * | 不可施放 ×2 | §39.5：`40423` / `40000` / `40938`（无持续回合 / 无效果行）、`40937` 点数不足、失败回滚不扣点 |
 * | 战斗外使用物品 ×4 | §39.4 第 4–7 条：治疗、`ItemUseView` 全字段、所有未结束战役恢复可战斗（终态不动）、写 `T_OPERATION_LOG`、无战役行只改生命 |
 * | 战斗外技能 ×3 | 契约 §39.5 的扣点与日志 + **§41.4 第 1 条**：扣点后为目标生成 `T_CHARACTER_STATE`（`states`）；不生成战斗增益、不改生命；不消耗点数时点数字段为 null |
 * | 权限矩阵 ×2 | §39.3：卡主 / 该角色进行中战役的店家 → 200；其它人 → `40302`；匿名 → `401`；角色不可见 → `40406` |
 * | 旧行动不回归 | §16.2 / §38.3：`MOVE` / `SKILL_DAMAGE` 与三类权限判定在扩了三种 actionType（再加 `WEAPON_DAMAGE`）后行为不变 |
 *
 * # 夹具纪律
 *
 * 与被测行为无关的**前置状态**（战役角色卡、角色身上的物品行、生命 / 点数数值）直接落库——
 * 这些列本批没有写接口（与 `BattleFlowTest` 同一条做法）；被断言的东西一律打在真实接口 / 库上。
 * 物品 / 技能**定义**走真实管理端接口，因此顺带覆盖了新增字段的写入口。
 *
 * # 口径变更：治疗生命值 ≤ 0 的目标要 `revive_effect = 1`（契约 §75.4 第 4 条 / 业务规则 §32 R4）
 *
 * 本类多处用例的目标是「生命 0 / 负数」的卡（治疗封顶的「从 0 起算」、战斗内救人、
 * 战斗外从 0 治疗），它们在**旧口径**下用普通物品直接加血。新口径下鬼魂态只认
 * 「拥有复活效果」的物品：普通物品**不加血**（生命不变、`healAmount = 0`）但仍照常消耗。
 * 因此这些用例的物品夹具改为**复活药水**（{@link #createdReviveItem}）——判据仍是
 * §39.4 / §41.3 的治疗算术，不重复验鬼魂态规则本身（那由 `GhostReviveRulesFlowTest` 覆盖）。
 */
class ItemUseSkillCastFlowTest extends AbstractApiTest {

    private static final String ITEM_USE = "ITEM_USE";
    private static final String SKILL_CAST = "SKILL_CAST";
    private static final String TARGET_CHARACTER = "CHARACTER";

    // ==================== 定义字段（§39.2 / §39.3） ====================

    /**
     * 物品定义：`healAmount` 落库并在详情 / 列表回显；0~999；**仅消耗品可 > 0**；缺省归一化为 0。
     * 能区分「忘了映射新列」「条件校验只判上限没判类型」「非消耗品也允许写治疗量」。
     */
    @Test
    void itemDefinitionValidatesAndExposesHealAmount() {
        String admin = adminToken();

        Map<String, Object> potion = ok(createItem(admin, "治疗药水", ItemTypes.CONSUMABLE, 10, 1),
                "建消耗品");
        assertThat(potion.get("healAmount")).isEqualTo(10);
        String potionId = potion.get("itemId").toString();
        assertThat(data(get("/api/items/" + potionId, admin)).get("healAmount"))
                .as("详情也带 healAmount（§39.3 的 ItemView）").isEqualTo(10);
        assertThat(jdbc.queryForObject("select heal_amount from public.t_item where item_id = ?",
                Integer.class, potionId)).as("这一列必须真的落库").isEqualTo(10);

        // 缺省 → 归一化 0（「0 或空 = 不治疗」）
        assertThat(ok(createItem(admin, "无治疗消耗品", ItemTypes.CONSUMABLE, null, 1), "缺省治疗量")
                .get("healAmount")).isEqualTo(0);
        // 边界：0 与 999 都可以；非消耗品填 0 也可以（= 不治疗）
        assertThat(ok(createItem(admin, "满治疗", ItemTypes.CONSUMABLE, 999, 1), "999")
                .get("healAmount")).isEqualTo(999);
        assertThat(ok(createItem(admin, "普通武器", ItemTypes.WEAPON, 0, 0), "非消耗品填 0")
                .get("healAmount")).isEqualTo(0);

        // 越界 / 类型不匹配 → 40000
        assertCode(createItem(admin, "负治疗", ItemTypes.CONSUMABLE, -1, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(createItem(admin, "超上限", ItemTypes.CONSUMABLE, 1000, 1),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(createItem(admin, "武器带治疗", ItemTypes.WEAPON, 5, 0),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // （契约 §53.3）：店家**可以**建物品（创建者归属 = 店家）；玩家仍然写不了 → 40300
        String shop = createShopAndLogin("it_b32_item_shop_" + suffix);
        Map<String, Object> shopItem = ok(createItem(shop, "店家自建物品", ItemTypes.CONSUMABLE, 1, 1),
                "店家可建物品（批次 48 起）");
        assertThat((String) shopItem.get("creatorId")).as("创建者 = 店家自身").isNotBlank();
        String player = createUserAndLogin("it_b32_item_ply_" + suffix, Roles.PLAYER);
        assertCode(createItem(player, "玩家越权建物品", ItemTypes.CONSUMABLE, 1, 1),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
    }

    /** PUT 是整体替换：`healAmount` 不传 = 清空为 0（与 §26.2 的其它可空字段同一条）。 */
    @Test
    void itemDefinitionPutReplacesHealAmount() {
        String admin = adminToken();
        String itemId = createdItem(admin, "可改治疗", ItemTypes.CONSUMABLE, 10, 1)
                .get("itemId").toString();

        Map<String, Object> first = ok(put("/api/items/" + itemId,
                body("itemName", "改名药水_" + suffix, "itemType", ItemTypes.CONSUMABLE,
                        "volume", 0, "stackable", 1, "healAmount", 5), admin), "改成 5");
        assertThat(first.get("healAmount")).isEqualTo(5);

        Map<String, Object> second = ok(put("/api/items/" + itemId,
                body("itemName", "改名药水二_" + suffix, "itemType", ItemTypes.CONSUMABLE,
                        "volume", 0, "stackable", 1), admin), "不传即清空");
        assertThat(second.get("healAmount")).as("PUT 整体替换：不传 = 0").isEqualTo(0);
        assertThat(jdbc.queryForObject("select heal_amount from public.t_item where item_id = ?",
                Integer.class, itemId)).isEqualTo(0);
    }

    /**
     * 技能定义：`buffDurationRounds` 落库 / 回显；0~99；缺省归一化 0；PUT 整体替换。
     * 能区分「忘了映射新列」「上限写成 999」「缺省留 null」。
     */
    @Test
    void skillDefinitionValidatesAndExposesBuffDurationRounds() {
        String admin = adminToken();

        Map<String, Object> skill = createdSkill(admin, "增益技能", "PROFESSION", 2, 2,
                List.of(effect("STRENGTH", 1)));
        assertThat(skill.get("buffDurationRounds")).isEqualTo(2);
        String skillId = skill.get("skillId").toString();
        assertThat(jdbc.queryForObject(
                "select buff_duration_rounds from public.t_skill where skill_id = ?",
                Integer.class, skillId)).as("这一列必须真的落库").isEqualTo(2);

        // 缺省 → 0（「0 或空 = 不产生增益」）；边界 99 可以
        assertThat(createdSkill(admin, "无持续技能", null, null, null, List.of())
                .get("buffDurationRounds")).isEqualTo(0);
        assertThat(createdSkill(admin, "最大持续", null, null, 99, List.of())
                .get("buffDurationRounds")).isEqualTo(99);

        // 越界 → 40000
        assertCode(createSkill(admin, "负持续", null, null, -1, List.of()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(createSkill(admin, "超持续", null, null, 100, List.of()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // PUT 整体替换：不传 = 0
        Map<String, Object> putBody = body("skillName", "改名技能_" + suffix, "skillType", "ACTIVE",
                "skillLevel", 1,
                "costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 2)),
                "effects", List.of(effect("STRENGTH", 1)));
        Map<String, Object> replaced = ok(put("/api/skills/" + skillId, putBody, admin), "PUT 整体替换");
        assertThat(replaced.get("buffDurationRounds")).isEqualTo(0);
    }

    /** §39.3：角色卡技能行视图加 `buffDurationRounds`（面板里能直接看到持续时间）。 */
    @Test
    void characterSkillViewExposesBuffDurationRounds() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "能力面板角色");
        Map<String, Object> skill = createdSkill(admin, "面板技能", null, null, 3,
                List.of(effect("AGILITY", 1)));
        String skillId = skill.get("skillId").toString();
        String rowId = grantAndEquip(world.token(), characterId, skillId);

        Map<String, Object> panel = data(get("/api/characters/" + characterId + "/abilities",
                world.token()));
        List<Map<String, Object>> skills = listOf(panel, "skills");
        assertThat(skills).hasSize(1);
        assertThat(skills.get(0).get("characterSkillId")).isEqualTo(rowId);
        assertThat(skills.get(0).get("buffDurationRounds"))
                .as("§39.3：CharacterSkillView 加 buffDurationRounds").isEqualTo(3);
    }

    // ==================== 战斗内：使用物品（§39.3 / §39.4） ====================

    /**
     * 战斗内使用物品救人：目标生命 0 / `UNFIGHTABLE` → `ITEM_USE` 行动记录（`item_id` +
     * 治疗前后生命值）、目标回血并置 `FIGHTABLE`、物品减 1、**不写操作日志**（§39.4 第 6 条）。
     * 能区分「只回血不派生可战斗」「行动记录没填 item_id / health」「战斗内也写了操作日志」。
     */
    @Test
    void battleItemUseHealsUnfightableTargetAndMarksFightable() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3201);
        setVitals(duel.targetCharacter(), 10, 0, 10, 0, 0);
        jdbc.update("update public.t_campaign_character set combat_status = ?"
                + " where campaign_character_id = ?", CombatStatuses.UNFIGHTABLE, duel.targetCc());
        // 目标生命 0（鬼魂态）→ 夹具物品按复活药水造，否则这张卡加不了血（契约 §75.4 第 4 条）
        String itemId = createdReviveItem(admin, "战斗用药水", 10, 1);
        String rowId = addCharacterItem(duel.actorCharacter(), itemId, 2, null, HoldStatuses.HELD);

        Map<String, Object> action = ok(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), rowId),
                "战斗内使用物品");

        assertThat(action.get("actionType")).isEqualTo(ITEM_USE);
        assertThat(action.get("itemId")).as("§39.3：ITEM_USE 行动记录带 itemId").isEqualTo(itemId);
        assertThat(action.get("skillId")).isNull();
        assertThat(action.get("damageValue")).isNull();
        assertThat(action.get("hitValue")).isNull();
        assertThat(action.get("hitRoll")).isNull();
        assertThat(action.get("healthBefore")).as("§39.3：填目标治疗前生命值").isEqualTo(0);
        assertThat(action.get("healthAfter")).isEqualTo(10);
        assertThat(action.get("roundNo")).isEqualTo(1);
        assertThat(action.get("targetCampaignCharacterId"))
                .isEqualTo(duel.targetCc());

        assertThat(healthOf(duel.targetCharacter())).as("治疗写回 T_CHARACTER.health_point").isEqualTo(10);
        assertThat(combatStatusOf(duel.targetCc()))
                .as("§39.4 第 5 条（战斗内）：本战役该角色行置 FIGHTABLE")
                .isEqualTo(CombatStatuses.FIGHTABLE);
        assertThat(itemQuantityOf(rowId)).as("消耗 1 件").isEqualTo(1);
        assertThat(itemStatusOf(rowId)).isEqualTo(HoldStatuses.HELD);

        // 行动记录真的落库
        String actionId = action.get("actionId").toString();
        assertThat(jdbc.queryForObject("select item_id from public.t_campaign_action where action_id = ?",
                String.class, actionId)).isEqualTo(itemId);
        assertThat(jdbc.queryForObject(
                "select health_before from public.t_campaign_action where action_id = ?",
                Integer.class, actionId)).isEqualTo(0);
        assertThat(jdbc.queryForObject(
                "select health_after from public.t_campaign_action where action_id = ?",
                Integer.class, actionId)).isEqualTo(10);
        assertThat(logCount(ITEM_USE, duel.targetCharacter()))
                .as("§39.4 第 6 条：战斗内写行动记录、不另写操作日志").isZero();
    }

    /**
     * 治疗封顶 `min(最大生命, max(0, 当前) + heal_amount)`（§39.4 第 4 条）：
     * 8/10 → 10（不是 18）；-5/10 → 10（负生命从 0 起算）。
     */
    @Test
    void battleItemUseHealIsCappedAtMaxHealth() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3202);
        // 后半段目标生命是 -5（鬼魂态）→ 复活药水（契约 §75.4 第 4 条）；前半段 8/10 不看这一列
        String itemId = createdReviveItem(admin, "封顶药水", 10, 1);
        String rowId = addCharacterItem(duel.actorCharacter(), itemId, 2, null, HoldStatuses.HELD);

        setVitals(duel.targetCharacter(), 10, 8, 10, 0, 0);
        Map<String, Object> capped = ok(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), rowId),
                "8/10 治疗");
        assertThat(capped.get("healthBefore")).isEqualTo(8);
        assertThat(capped.get("healthAfter")).as("封顶到最大生命 10，不能刷成 18").isEqualTo(10);
        assertThat(healthOf(duel.targetCharacter())).isEqualTo(10);

        setVitals(duel.targetCharacter(), 10, -5, 10, 0, 0);
        Map<String, Object> fromZero = ok(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), rowId),
                "负生命从 0 起算");
        // 批次 121 / 用户反馈第 2 条：生命值不可为负数——历史 -5 按 0 读与写，不再把原始负值透出。
        assertThat(((Number) fromZero.get("healthBefore")).intValue()).as("负生命按 0 读（不再透出 -5）").isEqualTo(0);
        assertThat(fromZero.get("healthAfter")).as("max(0,-5)+10 = 10").isEqualTo(10);
        assertThat(healthOf(duel.targetCharacter())).isEqualTo(10);
    }

    /** §39.4 第 7 条：满血使用**允许**（治疗量为 0，物品仍消耗）。 */
    @Test
    void battleItemUseAtFullHealthStillConsumes() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3203);
        setVitals(duel.targetCharacter(), 10, 10, 10, 0, 0);
        String itemId = createdItem(admin, "满血药水", ItemTypes.CONSUMABLE, 10, 0)
                .get("itemId").toString();
        String rowId = addCharacterItem(duel.actorCharacter(), itemId, 1, null, HoldStatuses.HELD);

        Map<String, Object> action = ok(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), rowId),
                "满血使用允许");
        assertThat(action.get("healthBefore")).isEqualTo(10);
        assertThat(action.get("healthAfter")).isEqualTo(10);
        assertThat(itemStatusOf(rowId)).as("不可堆叠 → 直接 REMOVED").isEqualTo(HoldStatuses.REMOVED);
    }

    /**
     * §39.4 第 3 条：可堆叠行减到 0 → `REMOVED` 且**清空 `equip_slot`**（校验 12）。
     * 能区分「只改状态没清槽」（会让那个槽被唯一索引永久占死）。
     */
    @Test
    void battleItemUseStackableLastOneRemovedAndSlotCleared() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3204);
        setVitals(duel.targetCharacter(), 10, 0, 10, 0, 0);
        // 目标生命 0（鬼魂态）且用例断言 healthAfter = 5 → 复活药水（契约 §75.4 第 4 条）
        String itemId = createdReviveItem(admin, "最后一件药水", 5, 1);
        String rowId = addCharacterItem(duel.actorCharacter(), itemId, 1, "LEFT_HAND",
                HoldStatuses.HELD);

        Map<String, Object> action = ok(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), rowId),
                "用掉最后一件");
        assertThat(action.get("healthAfter")).isEqualTo(5);
        assertThat(itemQuantityOf(rowId)).isEqualTo(0);
        assertThat(itemStatusOf(rowId)).isEqualTo(HoldStatuses.REMOVED);
        assertThat(itemSlotOf(rowId)).as("校验 12：REMOVED 必须同时清空 equip_slot").isNull();
    }

    /** §39.4 第 3 条：**不可堆叠行直接 `REMOVED`**（数量列保留原值，与既有「移除」写法一致）。 */
    @Test
    void battleItemUseNonStackableIsRemoved() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3205);
        setVitals(duel.targetCharacter(), 10, 0, 10, 0, 0);
        String itemId = createdItem(admin, "不可堆叠药水", ItemTypes.CONSUMABLE, 3, 0)
                .get("itemId").toString();
        String rowId = addCharacterItem(duel.actorCharacter(), itemId, 1, null, HoldStatuses.HELD);

        ok(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), rowId), "用不可堆叠物品");
        assertThat(itemStatusOf(rowId)).isEqualTo(HoldStatuses.REMOVED);
        assertThat(itemQuantityOf(rowId)).as("不可堆叠行的数量列不动").isEqualTo(1);
    }

    /**
     * §39.4 第 1–2 条的错误码逐个：`40000`（缺 characterItemId）、`40415`（物品定义不存在）、
     * `40018`（非消耗品 / 治疗量 0 / 定义停用）、`40416`（行不属于该角色 / 已移除 / 数量 0）。
     */
    @Test
    void battleItemUseRejectsUnusableItems() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3206);
        setVitals(duel.targetCharacter(), 10, 0, 10, 0, 0);

        String potionId = createdItem(admin, "校验药水", ItemTypes.CONSUMABLE, 10, 1)
                .get("itemId").toString();

        // 非消耗品 / 治疗量 0 / 定义停用 → 40018
        String weaponId = createdItem(admin, "校验武器", ItemTypes.WEAPON, 0, 0)
                .get("itemId").toString();
        String weaponRow = addCharacterItem(duel.actorCharacter(), weaponId, 1, null, HoldStatuses.HELD);
        assertCode(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), weaponRow),
                HttpStatus.BAD_REQUEST, ErrorCode.ITEM_NOT_USABLE);

        String zeroHealId = createdItem(admin, "零治疗消耗品", ItemTypes.CONSUMABLE, 0, 1)
                .get("itemId").toString();
        String zeroHealRow = addCharacterItem(duel.actorCharacter(), zeroHealId, 1, null,
                HoldStatuses.HELD);
        assertCode(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), zeroHealRow),
                HttpStatus.BAD_REQUEST, ErrorCode.ITEM_NOT_USABLE);

        String disabledId = createdItem(admin, "停用药水", ItemTypes.CONSUMABLE, 10, 1)
                .get("itemId").toString();
        assertThat(post("/api/items/" + disabledId + "/disable", null, admin).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        String disabledRow = addCharacterItem(duel.actorCharacter(), disabledId, 1, null,
                HoldStatuses.HELD);
        assertCode(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), disabledRow),
                HttpStatus.BAD_REQUEST, ErrorCode.ITEM_NOT_USABLE);

        // 行不属于行动者角色 / 已移除 / 数量 0 → 40416
        String foreignRow = addCharacterItem(duel.targetCharacter(), potionId, 1, null,
                HoldStatuses.HELD);
        assertCode(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), foreignRow),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ITEM_NOT_FOUND);
        String removedRow = addCharacterItem(duel.actorCharacter(), potionId, 1, null,
                HoldStatuses.REMOVED);
        assertCode(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), removedRow),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ITEM_NOT_FOUND);
        String emptyRow = addCharacterItem(duel.actorCharacter(), potionId, 0, null,
                HoldStatuses.HELD);
        assertCode(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), emptyRow),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ITEM_NOT_FOUND);

        // 行引用的物品定义不存在 → 40415
        String orphanRow = addCharacterItem(duel.actorCharacter(), "it_missing_" + suffix, 1, null,
                HoldStatuses.HELD);
        assertCode(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), orphanRow),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND);

        // 缺 characterItemId → 40000
        ResponseEntity<Map> missing = postAction(duel.battleId(),
                body("actionType", ITEM_USE,
                        "actorCampaignCharacterId", duel.actorCc(),
                        "targetCampaignCharacterId", duel.targetCc()), world.token());
        assertCode(missing, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    /**
     * 战斗内物品行动的目标 / 行动者规则（契约 §58：动作端点改战役层）：
     * 目标不在参战名单 → `40413`；行动者不是本战役在用卡 → `40414`；`40935` / `40916` 不变。
     */
    @Test
    void battleItemUseTargetAndActorRules() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3207);
        String itemId = createdItem(admin, "规则药水", ItemTypes.CONSUMABLE, 10, 1)
                .get("itemId").toString();
        String rowId = addCharacterItem(duel.actorCharacter(), itemId, 5, null, HoldStatuses.HELD);

        // 目标不在参战名单 → 40413（战斗内动作的目标判定沿用参战者口径）
        assertCode(useItemAction(world, duel, duel.actorCc(), "cc_missing_" + suffix, rowId),
                HttpStatus.NOT_FOUND, ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND);
        // 行动者不是本战役的在用角色卡 → 40414（先于物品校验）
        assertCode(useItemAction(world, duel, "cc_missing_" + suffix, duel.targetCc(), rowId),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
        // 行动者已不可战斗 → 40916
        jdbc.update("update public.t_campaign_character set combat_status = ?"
                + " where campaign_character_id = ?", CombatStatuses.UNFIGHTABLE, duel.actorCc());
        assertCode(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), rowId),
                HttpStatus.CONFLICT, ErrorCode.CHARACTER_NOT_FIGHTABLE);

        // 行动者已退出 → 40935
        post("/api/battles/" + duel.battleId() + "/participants/"
                + participantIdOf(duel.battleId(), duel.actorCc()) + "/leave", null, world.token());
        assertCode(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), rowId),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_PARTICIPANT_LEFT);

        // 目标已退出 → 40935（用另一个仍可战斗的行动者）
        Duel fresh = newDuel(world, 3208);
        String freshRow = addCharacterItem(fresh.actorCharacter(), itemId, 1, null,
                HoldStatuses.HELD);
        post("/api/battles/" + fresh.battleId() + "/participants/"
                + participantIdOf(fresh.battleId(), fresh.targetCc()) + "/leave", null, world.token());
        assertCode(useItemAction(world, fresh, fresh.actorCc(), fresh.targetCc(), freshRow),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_PARTICIPANT_LEFT);
    }

    /** 中途加入者本回合不可行动 → `40936`（§38.3 的可行动边界对两种新行动同样适用）。 */
    @Test
    void battleItemUseMidRoundJoinerRejected() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3209);
        setVitals(duel.targetCharacter(), 10, 0, 10, 0, 0);
        String itemId = createdItem(admin, "中途加入药水", ItemTypes.CONSUMABLE, 10, 1)
                .get("itemId").toString();

        // 先产生一条行动记录（否则加入者 join_round = 0，本回合可行动）
        String actorRow = addCharacterItem(duel.actorCharacter(), itemId, 2, null, HoldStatuses.HELD);
        ok(useItemAction(world, duel, duel.actorCc(), duel.targetCc(), actorRow), "制造行动记录");

        String lateCharacter = newNpcCard(world.token(), "中途加入者");
        String lateCc = campaignCharacter(world.campaignId(), lateCharacter, CombatStatuses.FIGHTABLE);
        addParticipant(world.token(), duel.battleId(), lateCc);
        String lateRow = addCharacterItem(lateCharacter, itemId, 1, null, HoldStatuses.HELD);

        assertCode(useItemAction(world, duel, lateCc, duel.targetCc(), lateRow),
                HttpStatus.CONFLICT, ErrorCode.BATTLE_PARTICIPANT_NOT_YET_ACTABLE);
    }

    // ==================== 战斗内：施放技能（§39.5） ====================

    /**
     * 战斗内施放：按定义扣职业点、按效果行生成 `T_BATTLE_BUFF`（`source_type = SKILL`、
     * `remaining_rounds` = 定义值）、写 `SKILL_CAST` 行动记录（`skill_id`、伤害 / 生命留空）。
     */
    @Test
    void battleSkillCastGeneratesBuffDeductsProfessionAndRecordsAction() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3210);
        setVitals(duel.actorCharacter(), 10, 10, 10, 10, 0);
        Map<String, Object> skill = createdSkill(admin, "力量增益", "PROFESSION", 2, 2,
                List.of(effect("STRENGTH", 2)));
        String skillId = skill.get("skillId").toString();
        grantAndEquip(world.token(), duel.actorCharacter(), skillId);

        Map<String, Object> action = ok(castSkillAction(world, duel, duel.actorCc(), duel.targetCc(),
                skillId), "战斗内施放技能");
        assertThat(action.get("actionType")).isEqualTo(SKILL_CAST);
        assertThat(action.get("skillId")).isEqualTo(skillId);
        assertThat(action.get("itemId")).isNull();
        assertThat(action.get("damageValue")).isNull();
        assertThat(action.get("healthBefore")).isNull();
        assertThat(action.get("healthAfter")).isNull();
        assertThat(action.get("targetCampaignCharacterId"))
                .isEqualTo(duel.targetCc());
        assertThat(professionOf(duel.actorCharacter())).as("扣职业点 2").isEqualTo(8);
        assertThat(jdbc.queryForObject(
                "select skill_id from public.t_campaign_action where action_id = ?",
                String.class, action.get("actionId"))).isEqualTo(skillId);

        List<Map<String, Object>> buffs = dataList(
                get("/api/battles/" + duel.battleId() + "/buffs", world.token()));
        assertThat(buffs).as("一条效果行 → 一条增益").hasSize(1);
        Map<String, Object> buff = buffs.get(0);
        assertThat(buff.get("attrCode")).isEqualTo("STRENGTH");
        assertThat(buff.get("modifierValue")).isEqualTo(2);
        assertThat(buff.get("sourceType")).isEqualTo("SKILL");
        assertThat(buff.get("sourceId")).isEqualTo(skillId);
        assertThat(buff.get("remainingRounds"))
                .as("§39.5 第 4 条：remaining_rounds = 技能定义的 buff_duration_rounds").isEqualTo(2);
        assertThat(buff.get("campaignCharacterId")).isEqualTo(duel.targetCc());
    }

    /**
     * §39.5 第 4 条：**同一技能重复施放叠加为新行（不合并）**；
     * §39.4 / §38.4 的回合边界对它们一起递减。
     */
    @Test
    void battleSkillCastStacksRowsAndNextRoundDecrements() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3211);
        setVitals(duel.actorCharacter(), 10, 10, 10, 10, 0);
        String skillId = createdSkill(admin, "叠加技能", "PROFESSION", 2, 2,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        grantAndEquip(world.token(), duel.actorCharacter(), skillId);

        ok(castSkillAction(world, duel, duel.actorCc(), duel.targetCc(), skillId), "第一次施放");
        ok(castSkillAction(world, duel, duel.actorCc(), duel.targetCc(), skillId), "第二次施放");
        List<Map<String, Object>> buffs = dataList(
                get("/api/battles/" + duel.battleId() + "/buffs", world.token()));
        assertThat(buffs).as("重复施放叠加新行，不合并").hasSize(2);
        assertThat(buffs).allSatisfy(buff -> assertThat(buff.get("remainingRounds")).isEqualTo(2));
        assertThat(professionOf(duel.actorCharacter())).as("扣两次").isEqualTo(6);

        ok(post("/api/battles/" + duel.battleId() + "/rounds/next", null, world.token()), "下一回合");
        assertThat(dataList(get("/api/battles/" + duel.battleId() + "/buffs", world.token())))
                .allSatisfy(buff -> assertThat(buff.get("remainingRounds")).isEqualTo(1));
        // （批次 121）职业点上限 = floor(职业等级 / 10) + 1；夹具角色无职业（职业等级空按 0）→ 1
        assertThat(professionOf(duel.actorCharacter()))
                .as("回合边界回满职业点：无职业 → floor(0 / 10) + 1 = 1").isEqualTo(1);
    }

    /** 多条效果行 → 每条生成一条增益，属性 / 数值各自对应（§39.5 第 4 条）。 */
    @Test
    void battleSkillCastMultipleEffectsProduceOneBuffEach() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3212);
        String skillId = createdSkill(admin, "多效果技能", null, null, 1,
                List.of(effect("STRENGTH", 1), effect("AGILITY", 2))).get("skillId").toString();
        grantAndEquip(world.token(), duel.actorCharacter(), skillId);

        ok(castSkillAction(world, duel, duel.actorCc(), duel.targetCc(), skillId), "多效果施放");
        List<Map<String, Object>> buffs = dataList(
                get("/api/battles/" + duel.battleId() + "/buffs", world.token()));
        assertThat(buffs).hasSize(2);
        assertThat(buffs).extracting(buff -> buff.get("attrCode"))
                .containsExactlyInAnyOrder("STRENGTH", "AGILITY");
        assertThat(buffs).extracting(buff -> buff.get("modifierValue"))
                .containsExactlyInAnyOrder(1, 2);
        assertThat(buffs).allSatisfy(
                buff -> assertThat(buff.get("remainingRounds")).isEqualTo(1));
    }

    /** 目标规则同上（§39.3）：**可以是不可战斗者**（增益可以挂给倒地的人）。 */
    @Test
    void battleSkillCastTargetMayBeUnfightable() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3213);
        jdbc.update("update public.t_campaign_character set combat_status = ?"
                + " where campaign_character_id = ?", CombatStatuses.UNFIGHTABLE, duel.targetCc());
        String skillId = createdSkill(admin, "救人增益", null, null, 2,
                List.of(effect("CONSTITUTION", 1))).get("skillId").toString();
        grantAndEquip(world.token(), duel.actorCharacter(), skillId);

        ok(castSkillAction(world, duel, duel.actorCc(), duel.targetCc(), skillId),
                "目标不可战斗也应允许挂增益");
        List<Map<String, Object>> buffs = dataList(
                get("/api/battles/" + duel.battleId() + "/buffs", world.token()));
        assertThat(buffs).hasSize(1);
        assertThat(buffs.get(0).get("campaignCharacterId")).isEqualTo(duel.targetCc());
    }

    /**
     * §39.5 第 1 / 3 条的错误码：`40423`（定义不存在 / 停用）、`40000`（未装配 / 缺参）、
     * `40938`（`buff_duration_rounds ≤ 0` / 没有可施放效果行）。
     */
    @Test
    void battleSkillCastRejectsUncastableDefinitions() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3214);

        // 定义停用 → 40423
        String disabledSkill = createdSkill(admin, "停用技能", null, null, 2,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        grantAndEquip(world.token(), duel.actorCharacter(), disabledSkill);
        post("/api/skills/" + disabledSkill + "/disable", null, admin);
        assertCode(castSkillAction(world, duel, duel.actorCc(), duel.targetCc(), disabledSkill),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);

        // 定义不存在 → 40423
        assertCode(castSkillAction(world, duel, duel.actorCc(), duel.targetCc(), "sk_missing_" + suffix),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);

        // 没有角色技能行 → 40000（技能未装配）
        String notGranted = createdSkill(admin, "未授予技能", null, null, 2,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        assertCode(castSkillAction(world, duel, duel.actorCc(), duel.targetCc(), notGranted),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 已解除授予（契约 §94：不区分授予与装配，解除授予后行不再是 EQUIPPED）→ 40000
        String revoked = createdSkill(admin, "已解除技能", null, null, 2,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String revokedRow = grantSkill(world.token(), duel.actorCharacter(), revoked);
        ResponseEntity<Map> revokedResp = post("/api/characters/" + duel.actorCharacter()
                + "/skills/" + revokedRow + "/revoke", null, world.token());
        assertThat(revokedResp.getStatusCode()).as("解除授予应当成功：%s", revokedResp.getBody())
                .isEqualTo(HttpStatus.OK);
        assertCode(castSkillAction(world, duel, duel.actorCc(), duel.targetCc(), revoked),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 持续回合 0 → 40938
        String noDuration = createdSkill(admin, "无持续技能", null, null, 0,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        grantAndEquip(world.token(), duel.actorCharacter(), noDuration);
        assertCode(castSkillAction(world, duel, duel.actorCc(), duel.targetCc(), noDuration),
                HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);

        // 没有效果行 → 40938
        String noEffect = createdSkill(admin, "无效果技能", null, null, 2,
                List.of()).get("skillId").toString();
        grantAndEquip(world.token(), duel.actorCharacter(), noEffect);
        assertCode(castSkillAction(world, duel, duel.actorCc(), duel.targetCc(), noEffect),
                HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);

        // 缺 skillId / targetCampaignCharacterId → 40000
        assertCode(postAction(duel.battleId(),
                body("actionType", SKILL_CAST,
                        "actorCampaignCharacterId", duel.actorCc(),
                        "targetCampaignCharacterId", duel.targetCc()), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(postAction(duel.battleId(),
                body("actionType", SKILL_CAST,
                        "actorCampaignCharacterId", duel.actorCc(),
                        "skillId", disabledSkill), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    /**
     * §39.5 第 2 条：点数不足 → `40937`；`MIND` 扣心灵点；**先扣后判 40938 的失败要整笔回滚**
     * （不能白扣点）。
     */
    @Test
    void battleSkillCastPointRules() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3215);

        // 职业点 1 < 消耗 2 → 40937，点数不变、没有行动记录 / 增益
        setVitals(duel.actorCharacter(), 10, 10, 10, 1, 0);
        String expensive = createdSkill(admin, "昂贵技能", "PROFESSION", 2, 2,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        grantAndEquip(world.token(), duel.actorCharacter(), expensive);
        assertCode(castSkillAction(world, duel, duel.actorCc(), duel.targetCc(), expensive),
                HttpStatus.CONFLICT, ErrorCode.POINT_NOT_ENOUGH);
        assertThat(professionOf(duel.actorCharacter())).isEqualTo(1);
        assertThat(dataList(get("/api/battles/" + duel.battleId() + "/buffs", world.token()))).isEmpty();

        // 心灵点 5，消耗 3 → 2
        setVitals(duel.actorCharacter(), 10, 10, 10, 10, 5);
        String mind = createdSkill(admin, "心灵技能", "MIND", 3, 1,
                List.of(effect("SPIRIT", 1))).get("skillId").toString();
        grantAndEquip(world.token(), duel.actorCharacter(), mind);
        ok(castSkillAction(world, duel, duel.actorCc(), duel.targetCc(), mind), "扣心灵点");
        assertThat(mindOf(duel.actorCharacter())).isEqualTo(2);
        assertThat(professionOf(duel.actorCharacter())).as("扣心灵点不动职业点").isEqualTo(10);

        // 40938 的失败要回滚已扣的点（cost 2 先扣、后判无持续回合）
        Duel rollback = newDuel(world, 3216);
        setVitals(rollback.actorCharacter(), 10, 10, 10, 10, 0);
        String noDuration = createdSkill(admin, "回滚技能", "PROFESSION", 2, 0,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        grantAndEquip(world.token(), rollback.actorCharacter(), noDuration);
        assertCode(castSkillAction(world, rollback, rollback.actorCc(), rollback.targetCc(), noDuration),
                HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);
        assertThat(professionOf(rollback.actorCharacter()))
                .as("抛异常后整笔回滚：点数不能被白扣").isEqualTo(10);
        assertThat(dataList(get("/api/battles/" + rollback.battleId() + "/buffs", world.token())))
                .isEmpty();
    }

    // ==================== 战斗外：使用物品（§39.3 / §39.4） ====================

    /**
     * 战斗外使用消耗品：`ItemUseView` 10 字段、治疗封顶、写 `ITEM_USE` 操作日志（detail 五字段）、
     * **所有未结束战役**（PREPARING + ONGOING）恢复可战斗、**终态战役不动**（§39.4 第 5–6 条）。
     */
    @Test
    void externalItemUseByOwnerHealsLogsAndRestoresOpenCampaigns() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "战斗外治疗角色");
        String openPreparing = campaignCharacter(world.campaignId(), characterId,
                CombatStatuses.UNFIGHTABLE);
        String ongoingCampaign = newCampaign(world, "ONGOING");
        String openOngoing = campaignCharacter(ongoingCampaign, characterId,
                CombatStatuses.UNFIGHTABLE);
        String completedCampaign = newCampaign(world, "COMPLETED");
        String completed = campaignCharacter(completedCampaign, characterId,
                CombatStatuses.UNFIGHTABLE);
        setVitals(characterId, 10, 0, 10, 0, 0);

        String itemName = "战斗外药水";
        // 角色生命 0（鬼魂态）→ 复活药水（契约 §75.4 第 4 条）
        String itemId = createdReviveItem(admin, itemName, 10, 1);
        String rowId = addCharacterItem(characterId, itemId, 2, null, HoldStatuses.HELD);

        Map<String, Object> view = ok(useItemExternal(world.token(), characterId, rowId),
                "战斗外使用消耗品");
        assertThat(view.keySet()).containsExactlyInAnyOrder(
                "characterItemId", "characterId", "itemId", "itemName", "healAmount",
                "healthBefore", "healthAfter", "combatStatus", "quantityLeft", "characterItemStatus");
        assertThat(view.get("characterItemId")).isEqualTo(rowId);
        assertThat(view.get("characterId")).isEqualTo(characterId);
        assertThat(view.get("itemId")).isEqualTo(itemId);
        assertThat(view.get("itemName")).isEqualTo(itemName + "_" + suffix);
        assertThat(view.get("healAmount")).isEqualTo(10);
        assertThat(view.get("healthBefore")).isEqualTo(0);
        assertThat(view.get("healthAfter")).isEqualTo(10);
        assertThat(view.get("combatStatus")).isEqualTo(CombatStatuses.FIGHTABLE);
        assertThat(view.get("quantityLeft")).isEqualTo(1);
        assertThat(view.get("characterItemStatus")).isEqualTo(HoldStatuses.HELD);
        assertThat(healthOf(characterId)).isEqualTo(10);

        assertThat(combatStatusOf(openPreparing)).as("PREPARING 也算进行中（Lead 2026-10-21 裁定）")
                .isEqualTo(CombatStatuses.FIGHTABLE);
        assertThat(combatStatusOf(openOngoing)).isEqualTo(CombatStatuses.FIGHTABLE);
        assertThat(combatStatusOf(completed)).as("终态战役的行不动").isEqualTo(CombatStatuses.UNFIGHTABLE);

        // 审计：ITEM_USE / target_type = CHARACTER / detail 五字段
        assertThat(logCount(ITEM_USE, characterId)).isEqualTo(1);
        assertThat(lastLogDetail(ITEM_USE, characterId))
                .contains("\"itemId\":\"" + itemId + "\"")
                .contains("\"healAmount\":10")
                .contains("\"healthBefore\":0")
                .contains("\"healthAfter\":10")
                .contains("\"quantityLeft\":1");
        assertThat(jdbc.queryForObject("select target_type from public.t_operation_log"
                        + " where action_type = ? and target_id = ?", String.class,
                ITEM_USE, characterId)).isEqualTo(TARGET_CHARACTER);
    }

    /** §39.4 第 5 条末句：**没有战役行就只改生命值**（不能因为查不到战役行报错）。 */
    @Test
    void externalItemUseWithoutCampaignOnlyHeals() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "无战役角色");
        setVitals(characterId, 10, 0, 10, 0, 0);
        // 角色生命 0（鬼魂态）→ 复活药水（契约 §75.4 第 4 条）
        String itemId = createdReviveItem(admin, "无战役药水", 7, 1);
        String rowId = addCharacterItem(characterId, itemId, 1, null, HoldStatuses.HELD);

        Map<String, Object> view = ok(useItemExternal(world.token(), characterId, rowId),
                "没有战役行也能用");
        assertThat(view.get("healthAfter")).isEqualTo(7);
        assertThat(healthOf(characterId)).isEqualTo(7);
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_character"
                + " where character_id = ?", Integer.class, characterId)).isZero();
        assertThat(view.get("quantityLeft")).isEqualTo(0);
        assertThat(view.get("characterItemStatus")).isEqualTo(HoldStatuses.REMOVED);
    }

    /** 战斗外消耗：可堆叠减量、最后一件 `REMOVED` + 清槽、再用同一条已移除的行 → `40416`。 */
    @Test
    void externalItemUseConsumesStackAndLastOneRemoved() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "战斗外消耗角色");
        setVitals(characterId, 10, 0, 10, 0, 0);
        String itemId = createdItem(admin, "战斗外堆叠药水", ItemTypes.CONSUMABLE, 4, 1)
                .get("itemId").toString();
        String rowId = addCharacterItem(characterId, itemId, 2, null, HoldStatuses.HELD);

        Map<String, Object> first = ok(useItemExternal(world.token(), characterId, rowId), "第一次");
        assertThat(first.get("quantityLeft")).isEqualTo(1);
        assertThat(itemQuantityOf(rowId)).isEqualTo(1);

        // 模拟「最后一件恰好还上了槽」的坏数据：规则要求 REMOVED 时一并清槽（校验 12）
        jdbc.update("update public.t_character_item set equip_slot = ? where character_item_id = ?",
                "LEFT_HAND", rowId);
        Map<String, Object> second = ok(useItemExternal(world.token(), characterId, rowId), "第二次");
        assertThat(second.get("quantityLeft")).isEqualTo(0);
        assertThat(second.get("characterItemStatus")).isEqualTo(HoldStatuses.REMOVED);
        assertThat(itemSlotOf(rowId)).isNull();

        assertCode(useItemExternal(world.token(), characterId, rowId),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ITEM_NOT_FOUND);
    }

    /** 战斗外物品的错误码与战斗内同源：`40018` / `40415` / `40416`。 */
    @Test
    void externalItemUseRejectsUnusableItems() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "战斗外校验角色");
        setVitals(characterId, 10, 10, 10, 0, 0);
        String potionId = createdItem(admin, "战斗外校验药水", ItemTypes.CONSUMABLE, 10, 1)
                .get("itemId").toString();

        String weaponId = createdItem(admin, "战斗外武器", ItemTypes.WEAPON, 0, 0)
                .get("itemId").toString();
        String weaponRow = addCharacterItem(characterId, weaponId, 1, null, HoldStatuses.HELD);
        assertCode(useItemExternal(world.token(), characterId, weaponRow),
                HttpStatus.BAD_REQUEST, ErrorCode.ITEM_NOT_USABLE);

        String foreignRow = addCharacterItem(newNpcCard(world.token(), "战斗外他人"),
                potionId, 1, null, HoldStatuses.HELD);
        assertCode(useItemExternal(world.token(), characterId, foreignRow),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ITEM_NOT_FOUND);

        String orphanRow = addCharacterItem(characterId, "it_missing_b32_" + suffix, 1, null,
                HoldStatuses.HELD);
        assertCode(useItemExternal(world.token(), characterId, orphanRow),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND);
    }

    /**
     * §39.3 的权限矩阵（战斗外物品）：卡主 / 该角色进行中战役的店家 → 200；
     * 其它玩家 / 他店店家 / 不是该战役店家的管理员 → `40302`；匿名 → `401`；角色不可见 → `40406`。
     */
    @Test
    void externalItemUsePermissionMatrix() {
        World world = newWorld();
        String admin = adminToken();
        String player = createUserAndLogin("it_b32_use_p_" + suffix, Roles.PLAYER);
        String playerCard = newPlayerCard(player, "玩家卡");
        campaignCharacter(world.campaignId(), playerCard, CombatStatuses.FIGHTABLE);
        setVitals(playerCard, 10, 0, 10, 0, 0);
        // 玩家卡生命 0（鬼魂态）→ 复活药水，否则这里测到的会是「加不了血」（契约 §75.4 第 4 条）
        String itemId = createdReviveItem(admin, "权限药水", 3, 1);

        // 卡主（玩家）：合法
        String ownerRow = addCharacterItem(playerCard, itemId, 1, null, HoldStatuses.HELD);
        assertThat(ok(useItemExternal(player, playerCard, ownerRow), "卡主使用").get("healthAfter"))
                .isEqualTo(3);

        // 该角色进行中战役的店家（非卡主）：合法
        String shopRow = addCharacterItem(playerCard, itemId, 1, null, HoldStatuses.HELD);
        assertThat(ok(useItemExternal(world.token(), playerCard, shopRow), "本战役店家使用")
                .get("healthAfter")).as("3 + 3 = 6（治疗量累加）").isEqualTo(6);

        String otherShop = createShopAndLogin("it_b32_use_s_" + suffix);
        String otherPlayer = createUserAndLogin("it_b32_use_p2_" + suffix, Roles.PLAYER);
        String otherRow = addCharacterItem(playerCard, itemId, 1, null, HoldStatuses.HELD);
        assertCode(useItemExternal(otherShop, playerCard, otherRow),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(useItemExternal(otherPlayer, playerCard, otherRow),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(useItemExternal(admin, playerCard, otherRow),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(useItemExternal(null, playerCard, otherRow),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        assertCode(useItemExternal(world.token(), "ch_missing_" + suffix, otherRow),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertThat(itemStatusOf(otherRow)).as("被拒绝的调用不能消耗物品").isEqualTo(HoldStatuses.HELD);
    }

    // ==================== 战斗外：施放技能（§39.5） ====================

    /**
     * 战斗外施放：扣点 + 写 `SKILL_CAST` 日志，并**按技能效果行生成角色状态**
     * （契约 §41.4 第 1 条：`remaining_rounds = buff_duration_rounds`、`status = ACTIVE`）；
     * **不生成战斗增益、不改生命值**（战斗内才写 `T_BATTLE_BUFF`，§41.4 第 5 条）。
     */
    @Test
    void externalSkillCastDeductsPointsGeneratesStatesAndLogs() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "战斗外施法角色");
        setVitals(characterId, 10, 10, 10, 10, 0);
        Map<String, Object> skill = createdSkill(admin, "战斗外技能", "PROFESSION", 2, 2,
                List.of(effect("STRENGTH", 1)));
        String skillId = skill.get("skillId").toString();
        String skillName = skill.get("skillName").toString();
        String rowId = grantAndEquip(world.token(), characterId, skillId);

        Map<String, Object> view = ok(castSkillExternal(world.token(), characterId, rowId),
                "战斗外施放技能");
        assertThat(view.keySet()).containsExactlyInAnyOrder(
                "characterId", "characterSkillId", "skillId", "skillName", "costs", "states");
        assertThat(view.get("characterId")).isEqualTo(characterId);
        assertThat(view.get("characterSkillId")).isEqualTo(rowId);
        assertThat(view.get("skillId")).isEqualTo(skillId);
        assertThat(view.get("skillName")).isEqualTo(skillName);
        List<Map<String, Object>> castCosts = listOf(view, "costs");
        assertThat(castCosts).hasSize(1);
        assertThat(castCosts.get(0).get("costType")).isEqualTo("PROFESSION");
        assertThat(castCosts.get(0).get("amount")).isEqualTo(2);
        assertThat(castCosts.get(0).get("before")).isEqualTo(10);
        assertThat(castCosts.get(0).get("after")).isEqualTo(8);
        assertThat(professionOf(characterId)).isEqualTo(8);
        assertThat(healthOf(characterId)).as("战斗外施放不改生命值").isEqualTo(10);

        // §41.4 第 1 条：一条效果行 → 一条角色状态（挂在施放者本人身上）
        List<Map<String, Object>> states = listOf(view, "states");
        assertThat(states).hasSize(1);
        Map<String, Object> state = states.get(0);
        assertThat(state.keySet()).containsExactlyInAnyOrder(
                "stateId", "characterId", "attrCode", "modifierValue", "sourceType",
                "sourceId", "sourceName", "remainingRounds", "status", "createdAt");
        assertThat(state.get("characterId")).as("战斗外目标 = 施放者本人").isEqualTo(characterId);
        assertThat(state.get("attrCode")).isEqualTo("STRENGTH");
        assertThat(state.get("modifierValue")).isEqualTo(1);
        assertThat(state.get("sourceType")).as("行上的 source_type 复用 BATTLE_BUFF_SOURCE").isEqualTo("SKILL");
        assertThat(state.get("sourceId")).isEqualTo(skillId);
        assertThat(state.get("sourceName")).isEqualTo(skillName);
        assertThat(state.get("remainingRounds")).as("= 技能定义的 buff_duration_rounds").isEqualTo(2);
        assertThat(state.get("status")).isEqualTo("ACTIVE");
        assertThat(state.get("stateId")).isNotNull();
        assertThat(state.get("createdAt")).isNotNull();
        assertThat(jdbc.queryForObject("select count(*) from public.t_character_state"
                        + " where character_id = ? and source_id = ? and status = ?",
                Integer.class, characterId, skillId, "ACTIVE")).as("状态行真的落库").isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from public.t_battle_buff where source_id = ?",
                Integer.class, skillId)).as("战斗外施放不生成战斗增益").isZero();

        assertThat(logCount(SKILL_CAST, characterId)).isEqualTo(1);
        assertThat(lastLogDetail(SKILL_CAST, characterId))
                .contains("\"skillId\":\"" + skillId + "\"")
                .contains("\"costType\":\"PROFESSION\"")
                .contains("\"amount\":2")
                .contains("\"before\":10")
                .contains("\"after\":8");
        assertThat(jdbc.queryForObject("select target_type from public.t_operation_log"
                        + " where action_type = ? and target_id = ?", String.class,
                SKILL_CAST, characterId)).isEqualTo(TARGET_CHARACTER);
    }

    /**
     * `MIND` 扣心灵点（契约 §39.6 / §107：主动技能必须有消耗，不再有「免费主动技能」）。
     * 技能带持续回合与效果行（战斗外施放要求 `buff_duration_rounds ≥ 1`，否则 `40938`）。
     */
    @Test
    void externalSkillCastDeductsMindPoint() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "战斗外点数角色");
        setVitals(characterId, 10, 10, 10, 10, 5);

        String mindSkill = createdSkill(admin, "心灵消耗技能", "MIND", 3, 1,
                List.of(effect("AGILITY", 1))).get("skillId").toString();
        String mindRow = grantAndEquip(world.token(), characterId, mindSkill);
        Map<String, Object> mind = ok(castSkillExternal(world.token(), characterId, mindRow),
                "心灵点技能");
        List<Map<String, Object>> mindCosts = listOf(mind, "costs");
        assertThat(mindCosts).hasSize(1);
        assertThat(mindCosts.get(0).get("costType")).isEqualTo("MIND");
        assertThat(mindCosts.get(0).get("before")).isEqualTo(5);
        assertThat(mindCosts.get(0).get("after")).isEqualTo(2);
        assertThat(mindOf(characterId)).isEqualTo(2);
        assertThat(listOf(mind, "states")).hasSize(1);
    }

    // ==================== 多类型消耗 / 物品消耗（契约 §39.6） ====================

    /**
     * 一个技能可同时挂多条消耗：施放时按行序逐条扣减，回执 `costs` 给出每条 before/after。
     * 这里同时扣生命值 / 精神值 / 职业点三条。
     */
    @Test
    void externalSkillCastDeductsMultipleCostsAtOnce() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "多消耗施法者");
        // constitution=10、health=10、maxHealth=10、profession=10、mind=5
        setVitals(characterId, 10, 10, 10, 10, 5);
        jdbc.update("update public.t_character set spirit_point = 6 where character_id = ?", characterId);
        String skillId = createdSkillWithCosts(admin, "多重消耗技能", List.of(
                Map.of("costType", "HEALTH", "costAmount", 3),
                Map.of("costType", "SPIRIT", "costAmount", 2),
                Map.of("costType", "PROFESSION", "costAmount", 1)), 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String rowId = grantAndEquip(world.token(), characterId, skillId);

        Map<String, Object> view = ok(castSkillExternal(world.token(), characterId, rowId),
                "多消耗施放");
        List<Map<String, Object>> costs = listOf(view, "costs");
        assertThat(costs).hasSize(3);
        assertThat(costs.stream().map(c -> c.get("costType")).toList())
                .containsExactly("HEALTH", "SPIRIT", "PROFESSION");
        assertThat(costs.get(0).get("before")).isEqualTo(10);
        assertThat(costs.get(0).get("after")).isEqualTo(7);
        assertThat(costs.get(1).get("before")).isEqualTo(6);
        assertThat(costs.get(1).get("after")).isEqualTo(4);
        assertThat(costs.get(2).get("before")).isEqualTo(10);
        assertThat(costs.get(2).get("after")).isEqualTo(9);
        assertThat(healthOf(characterId)).as("生命值真的扣了").isEqualTo(7);
        assertThat(spiritOf(characterId)).as("精神值真的扣了").isEqualTo(4);
        assertThat(professionOf(characterId)).as("职业点真的扣了").isEqualTo(9);
    }

    /**
     * 契约 §107：生命值 / 精神值可按**上限比例**消耗——`floor(上限 × 百分比 / 100)`、至少 1，
     * 上限走双轨（NPC 读副本、玩家读实际卡）。这里 10×50% = 5、20×25% = 5。
     */
    @Test
    void externalSkillCastDeductsPercentCostFromMax() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "比例消耗施法者");
        Map<String, Object> def = createdSkillWithCosts(admin, "比例消耗技能", List.of(
                Map.of("costType", "HEALTH", "costAmount", 50, "amountMode", "PERCENT"),
                Map.of("costType", "SPIRIT", "costAmount", 25, "amountMode", "PERCENT")), 1,
                List.of(effect("STRENGTH", 1)));
        List<Map<String, Object>> defCosts = listOf(def, "costs");
        assertThat(defCosts.get(0).get("amountMode")).as("定义写库应保留 PERCENT").isEqualTo("PERCENT");
        assertThat(defCosts.get(0).get("costAmount")).isEqualTo(50);
        String skillId = def.get("skillId").toString();
        String rowId = grantAndEquip(world.token(), characterId, skillId);

        // 授予技能会重算上限（§89），所以数值夹具放在授予之后、施放之前
        setVitals(characterId, 10, 10, 10, 5, 0);
        jdbc.update("update public.t_character set spirit_point = 8, max_spirit_point = 20"
                + " where character_id = ?", characterId);
        assertThat(jdbc.queryForObject("select max_health_point from public.t_character"
                + " where character_id = ?", Integer.class, characterId)).as("夹具生命上限").isEqualTo(10);
        assertThat(jdbc.queryForObject("select max_spirit_point from public.t_character"
                + " where character_id = ?", Integer.class, characterId)).as("夹具精神上限").isEqualTo(20);

        Map<String, Object> view = ok(castSkillExternal(world.token(), characterId, rowId),
                "比例消耗施放");
        List<Map<String, Object>> costs = listOf(view, "costs");
        assertThat(costs).hasSize(2);
        assertThat(costs.get(0).get("amountMode")).isEqualTo("PERCENT");
        assertThat(costs.get(0).get("costAmount")).as("定义值 = 百分比").isEqualTo(50);
        assertThat(costs.get(0).get("amount")).as("生命上限 10 × 50% = 5").isEqualTo(5);
        assertThat(healthOf(characterId)).isEqualTo(5);
        assertThat(costs.get(1).get("amount")).as("精神上限 20 × 25% = 5").isEqualTo(5);
        assertThat(spiritOf(characterId)).isEqualTo(3);
    }

    /** 生命值消耗**扣后必须 ≥ 1**：不足 → `40937`，且整笔回滚（点数不白扣）。 */
    @Test
    void externalSkillCastRejectsHealthCostThatWouldKill() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "生命消耗施法者");
        setVitals(characterId, 10, 5, 10, 10, 0);
        String skillId = createdSkillWithCosts(admin, "燃血技能", List.of(
                Map.of("costType", "HEALTH", "costAmount", 5),
                Map.of("costType", "PROFESSION", "costAmount", 1)), 1,
                List.of(effect("AGILITY", 1))).get("skillId").toString();
        String rowId = grantAndEquip(world.token(), characterId, skillId);

        assertCode(castSkillExternal(world.token(), characterId, rowId),
                HttpStatus.CONFLICT, ErrorCode.POINT_NOT_ENOUGH);
        assertThat(healthOf(characterId)).as("生命值不动").isEqualTo(5);
        assertThat(professionOf(characterId)).as("同一条 casts 里的点数也不扣（整笔回滚）").isEqualTo(10);

        // 生命值 6、消耗 5 → 扣后 1 合法
        jdbc.update("update public.t_character set health_point = 6 where character_id = ?", characterId);
        Map<String, Object> view = ok(castSkillExternal(world.token(), characterId, rowId), "扣后剩 1");
        assertThat(healthOf(characterId)).isEqualTo(1);
        assertThat(listOf(view, "costs").get(0).get("after")).isEqualTo(1);
    }

    /** 物品消耗：按 `itemId` 匹配持有行、按件数扣；只有一件候选自动选中。 */
    @Test
    void externalSkillCastConsumesItemCostByItemId() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "物品消耗施法者");
        String itemId = createdItem(admin, "施法材料", ItemTypes.CONSUMABLE, 0, 1)
                .get("itemId").toString();
        String row = addCharacterItem(characterId, itemId, 5, null, "HELD");
        // 伴随消耗要扣得动：给一份可行动基线生命值 10（批次 95 起空值按 0 读）。
        setVitals(characterId, 0, 10, 10, 0, 0);
        // （契约 §112 / 批次 119）物品消耗必须伴随至少一条非物品消耗：补一条生命值 1。
        String skillId = createdSkillWithCosts(admin, "材料消耗技能", List.of(
                Map.of("costType", "ITEM", "costAmount", 2, "itemId", itemId),
                Map.of("costType", "HEALTH", "costAmount", 1)), 1,
                List.of(effect("AGILITY", 1))).get("skillId").toString();
        String rowId = grantAndEquip(world.token(), characterId, skillId);

        Map<String, Object> view = ok(castSkillExternal(world.token(), characterId, rowId),
                "物品消耗施放");
        List<Map<String, Object>> costs = listOf(view, "costs");
        assertThat(costs).as("ITEM + HEALTH 两条消耗").hasSize(2);
        assertThat(costs.get(0).get("costType")).isEqualTo("ITEM");
        assertThat(costs.get(0).get("itemId")).isEqualTo(itemId);
        assertThat(costs.get(0).get("characterItemId")).isEqualTo(row);
        assertThat(costs.get(0).get("before")).isEqualTo(5);
        assertThat(costs.get(0).get("after")).isEqualTo(3);
        assertThat(itemQuantity(row)).as("堆叠行按件数扣").isEqualTo(3);

        // 数量不够 → 40937
        jdbc.update("update public.t_character_item set quantity = 1 where character_item_id = ?", row);
        assertCode(castSkillExternal(world.token(), characterId, rowId),
                HttpStatus.CONFLICT, ErrorCode.POINT_NOT_ENOUGH);
        assertThat(itemQuantity(row)).isEqualTo(1);
    }

    /**
     * 物品消耗按**物品类型**：候选多于一件时，不指定 → `40961`；指定后只扣那一件。
     * 候选 = 持有中（HELD）、未装备、数量够、类型匹配的行。
     */
    @Test
    void externalSkillCastItemTypeCostRequiresChoiceWhenMultiple() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "类型消耗施法者");
        String itemA = createdItem(admin, "材料甲", ItemTypes.CONSUMABLE, 0, 1)
                .get("itemId").toString();
        String itemB = createdItem(admin, "材料乙", ItemTypes.CONSUMABLE, 0, 0)
                .get("itemId").toString();
        String rowA = addCharacterItem(characterId, itemA, 3, null, "HELD");
        String rowB = addCharacterItem(characterId, itemB, 1, null, "HELD");
        // 伴随消耗要扣得动：给一份可行动基线生命值 10（批次 95 起空值按 0 读）。
        setVitals(characterId, 0, 10, 10, 0, 0);
        // （契约 §112 / 批次 119）物品消耗必须伴随至少一条非物品消耗：补一条生命值 1。
        String skillId = createdSkillWithCosts(admin, "类型消耗技能", List.of(
                Map.of("costType", "ITEM", "costAmount", 1, "itemType", "CONSUMABLE"),
                Map.of("costType", "HEALTH", "costAmount", 1)), 1,
                List.of(effect("AGILITY", 1))).get("skillId").toString();
        String rowId = grantAndEquip(world.token(), characterId, skillId);

        assertCode(castSkillExternal(world.token(), characterId, rowId),
                HttpStatus.CONFLICT, ErrorCode.SKILL_COST_ITEM_REQUIRED);

        Map<String, Object> choiceBody = body("costItems", List.of(Map.of(
                "skillCostId", skillCostIdOf(skillId), "characterItemId", rowB)));
        Map<String, Object> view = ok(post("/api/characters/" + characterId
                        + "/skills/" + rowId + "/cast", choiceBody, world.token()),
                "指定消耗物品后施放");
        List<Map<String, Object>> costs = listOf(view, "costs");
        assertThat(costs).as("ITEM + HEALTH 两条消耗").hasSize(2);
        assertThat(costs.get(0).get("characterItemId")).isEqualTo(rowB);
        assertThat(itemQuantity(rowB)).isZero();
        assertThat(itemQuantity(rowA)).as("另一件不动").isEqualTo(3);
    }

    /** 战斗外施放的错误码：`40424`（行不存在 / 不属于该卡）、`40423`（定义停用）、`40000`（未装配）、`40937`。 */
    @Test
    void externalSkillCastRejectsUnusableRows() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "战斗外施法校验角色");
        setVitals(characterId, 10, 10, 10, 1, 0);

        assertCode(castSkillExternal(world.token(), characterId, "cs_missing_" + suffix),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ABILITY_NOT_FOUND);

        String otherCard = newNpcCard(world.token(), "战斗外他人施法");
        String foreignSkill = createdSkill(admin, "他人技能", null, null, 0, List.of())
                .get("skillId").toString();
        String foreignRow = grantAndEquip(world.token(), otherCard, foreignSkill);
        assertCode(castSkillExternal(world.token(), characterId, foreignRow),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ABILITY_NOT_FOUND);

        // 定义停用 → 40423
        String disabledSkill = createdSkill(admin, "战斗外停用技能", null, null, 0, List.of())
                .get("skillId").toString();
        String disabledRow = grantAndEquip(world.token(), characterId, disabledSkill);
        post("/api/skills/" + disabledSkill + "/disable", null, admin);
        assertCode(castSkillExternal(world.token(), characterId, disabledRow),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);

        // 已解除授予（契约 §94：拆下即解除授予）→ 40000
        String revoked = createdSkill(admin, "战斗外已解除", null, null, 0, List.of())
                .get("skillId").toString();
        String revokedRow = grantSkill(world.token(), characterId, revoked);
        ResponseEntity<Map> revokedResp = post("/api/characters/" + characterId
                + "/skills/" + revokedRow + "/revoke", null, world.token());
        assertThat(revokedResp.getStatusCode()).as("解除授予应当成功：%s", revokedResp.getBody())
                .isEqualTo(HttpStatus.OK);
        assertCode(castSkillExternal(world.token(), characterId, revokedRow),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 点数不足 → 40937，且点数不变、不写日志
        String expensive = createdSkill(admin, "战斗外昂贵技能", "PROFESSION", 2, 0, List.of())
                .get("skillId").toString();
        String expensiveRow = grantAndEquip(world.token(), characterId, expensive);
        assertCode(castSkillExternal(world.token(), characterId, expensiveRow),
                HttpStatus.CONFLICT, ErrorCode.POINT_NOT_ENOUGH);
        assertThat(professionOf(characterId)).isEqualTo(1);
        assertThat(logCount(SKILL_CAST, characterId)).isZero();

        // 契约 §41.4 第 1 条：持续回合 0 → 40938；点数已在生成前扣减、失败整笔回滚（不白扣）
        String noDuration = createdSkill(admin, "无持续回合技能", "PROFESSION", 1, 0,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String noDurationRow = equipSkillRaw(characterId, noDuration);
        assertCode(castSkillExternal(world.token(), characterId, noDurationRow),
                HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);
        assertThat(professionOf(characterId)).as("失败整笔回滚，点数不被白扣").isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from public.t_character_state"
                        + " where character_id = ?", Integer.class, characterId))
                .as("失败不生成状态").isZero();

        // 有持续回合但没有可施放效果行 → 同样 40938
        String noEffect = createdSkill(admin, "无效果技能", null, null, 1, List.of())
                .get("skillId").toString();
        String noEffectRow = equipSkillRaw(characterId, noEffect);
        assertCode(castSkillExternal(world.token(), characterId, noEffectRow),
                HttpStatus.CONFLICT, ErrorCode.SKILL_NOT_CASTABLE);
    }

    /**
     * §39.3 的权限矩阵（战斗外技能）：与物品使用同一套判定（卡主 / 该角色进行中战役的店家），
     * 复用 `CharacterUseAccess`。
     */
    @Test
    void externalSkillCastPermissionMatrix() {
        World world = newWorld();
        String admin = adminToken();
        String player = createUserAndLogin("it_b32_cast_p_" + suffix, Roles.PLAYER);
        String playerCard = newPlayerCard(player, "玩家施法卡");
        campaignCharacter(world.campaignId(), playerCard, CombatStatuses.FIGHTABLE);
        setVitals(playerCard, 10, 10, 10, 10, 0);
        String skillId = createdSkill(admin, "权限技能", null, null, 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        // 夹具用**直接落库**：业务规则 §26 R8 起玩家卡的能力只能从商城购买获得；
        // 本条验的是**施放权限**，照「已经拥有」造前置。
        String rowId = equipSkillRaw(playerCard, skillId);

        assertThat(ok(castSkillExternal(player, playerCard, rowId), "卡主施放").get("skillId"))
                .isEqualTo(skillId);
        assertThat(ok(castSkillExternal(world.token(), playerCard, rowId), "本战役店家施放")
                .get("characterSkillId")).isEqualTo(rowId);

        String otherShop = createShopAndLogin("it_b32_cast_s_" + suffix);
        String otherPlayer = createUserAndLogin("it_b32_cast_p2_" + suffix, Roles.PLAYER);
        assertCode(castSkillExternal(otherShop, playerCard, rowId),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(castSkillExternal(otherPlayer, playerCard, rowId),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(castSkillExternal(admin, playerCard, rowId),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(castSkillExternal(null, playerCard, rowId),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
        assertCode(castSkillExternal(world.token(), "ch_missing_" + suffix, rowId),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
    }

    // ==================== 旧行为不回归 ====================

    /**
     * 扩了两种 actionType 之后：`MOVE` / `SKILL_DAMAGE` 与非法 actionType（`40000`）、
     * 写接口的三类权限（玩家 `40300` / 他店 `40302` / 匿名 `401`）行为不变。
     */
    @Test
    void existingActionTypesAndPermissionsUnchanged() {
        World world = newWorld();
        String admin = adminToken();
        Duel duel = newDuel(world, 3217);
        String skillId = createdSkill(admin, "旧技能伤害", null, null, 0, List.of())
                .get("skillId").toString();
        grantAndEquip(world.token(), duel.actorCharacter(), skillId);

        // MOVE：先造位置 / 格子
        place(duel.actorCharacter(), world.mapId(), 0, 0);
        jdbc.update("update public.t_map_cell set passable = 1, move_cost = 1"
                + " where map_id = ? and row_no = 0 and col_no = 1", world.mapId());
        Map<String, Object> move = ok(move(world.token(), duel.battleId(), duel.actorCc(), 0, 1),
                "MOVE 仍可用");
        assertThat(move.get("actionType")).isEqualTo("MOVE");
        assertThat(move.get("staminaCost")).isEqualTo(1);

        // SKILL_DAMAGE 仍可用（新请求字段 characterItemId 缺省不影响旧行动）
        Map<String, Object> attack = ok(attack(world.token(), duel.battleId(), duel.actorCc(),
                duel.targetCc(), skillId), "SKILL_DAMAGE 仍可用");
        assertThat(attack.get("actionType")).isEqualTo("SKILL_DAMAGE");
        assertThat(attack.get("itemId")).isNull();

        // 非法 actionType 仍 40000（此前 WEAPON_DAMAGE 已合法，这里换一个真正不存在的码值）
        assertCode(postAction(duel.battleId(), body(
                        "actionType", "TELEPORT",
                        "actorCampaignCharacterId", duel.actorCc(),
                        "toRowNo", 0, "toColNo", 0), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 三类权限（契约 §58：动作端点按**战役可见性**判）：非参战玩家 40411、他店 40302、匿名 401
        String player = createUserAndLogin("it_b32_old_p_" + suffix, Roles.PLAYER);
        String otherShop = createShopAndLogin("it_b32_old_s_" + suffix);
        assertCode(useItemActionAs(player, duel, duel.actorCc(), duel.targetCc(), "x"),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
        assertCode(useItemActionAs(otherShop, duel, duel.actorCc(), duel.targetCc(), "x"),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(useItemActionAs(null, duel, duel.actorCc(), duel.targetCc(), "x"),
                HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED);
    }

    // ==================== 夹具 ====================

    /** 一套「店家 + 已发布且已上架的剧本 + 战役 + 3×3 地图」。 */
    /**
     * D118（批次 128）：治疗封顶的上限**空按 0**——旧读法「上限 NULL = 不封顶」已废止。
     * 未初始化的卡（health / max_health 都 NULL）用复活药水：从 0 起算、封顶 0，不能刷成 7。
     */
    @Test
    void externalItemUseWithNullMaxHealthCapsHealAtZero() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "空上限角色");
        jdbc.update("update public.t_character set health_point = null, max_health_point = null"
                + " where character_id = ?", characterId);
        String itemId = createdReviveItem(admin, "空上限复活药", 7, 1);
        String rowId = addCharacterItem(characterId, itemId, 1, null, HoldStatuses.HELD);

        Map<String, Object> view = ok(useItemExternal(world.token(), characterId, rowId),
                "空上限也能使用");
        assertThat(((Number) view.get("healthBefore")).intValue()).as("空生命按 0 读").isZero();
        assertThat(((Number) view.get("healthAfter")).intValue())
                .as("上限空按 0 → 封顶 0（D118）").isZero();
        assertThat(((Number) view.get("healAmount")).intValue()).as("回执治疗量沿用定义值").isEqualTo(7);
        assertThat(healthOf(characterId)).as("落库生命按 0 读").isZero();
    }

    /**
     * D100（批次 128）：空生命与 0 生命是同一件事（批次 95 / 契约 §88.2 第 4 条）。
     * 空生命 + 普通物品 → 鬼魂态不加血；不再存在「先写成 0 再撞 40916」的另一条路径。
     */
    @Test
    void externalItemUseWithNullHealthIsGhostAndNormalItemDoesNotHeal() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "空生命角色");
        jdbc.update("update public.t_character set health_point = null, max_health_point = 10"
                + " where character_id = ?", characterId);
        String itemId = createdItem(admin, "空生命普通药", ItemTypes.CONSUMABLE, 5, 1)
                .get("itemId").toString();
        String rowId = addCharacterItem(characterId, itemId, 1, null, HoldStatuses.HELD);

        Map<String, Object> view = ok(useItemExternal(world.token(), characterId, rowId),
                "空生命按鬼魂态处理");
        assertThat(((Number) view.get("healAmount")).intValue()).as("鬼魂态不加血").isZero();
        assertThat(((Number) view.get("healthAfter")).intValue()).as("生命值原样按 0").isZero();
        assertThat(healthOf(characterId)).isZero();
    }

    /**
     * D159（批次 128）：技能消耗类型新增「体力点」，只允许固定数量，按资源池扣减。
     */
    @Test
    void externalSkillCastDeductsStaminaCost() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "体力消耗施法者");
        String skillId = createdSkillWithCosts(admin, "体力消耗技能", List.of(
                Map.of("costType", "STAMINA", "costAmount", 2)), 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String rowId = grantAndEquip(world.token(), characterId, skillId);
        setVitals(characterId, 10, 10, 10, 0, 0);
        jdbc.update("update public.t_character set stamina_point = 5, max_stamina_point = 10"
                + " where character_id = ?", characterId);

        Map<String, Object> view = ok(castSkillExternal(world.token(), characterId, rowId),
                "体力消耗施放");
        List<Map<String, Object>> costs = listOf(view, "costs");
        assertThat(costs).hasSize(1);
        assertThat(costs.get(0).get("costType")).isEqualTo("STAMINA");
        assertThat(costs.get(0).get("amount")).isEqualTo(2);
        assertThat(costs.get(0).get("after")).isEqualTo(3);
        assertThat(staminaOf(characterId)).isEqualTo(3);
    }

    /** D159：体力不足 → `40937`，点数一行都不扣（整笔回滚）。 */
    @Test
    void externalSkillCastRejectsInsufficientStamina() {
        World world = newWorld();
        String admin = adminToken();
        String characterId = newNpcCard(world.token(), "体力不足施法者");
        String skillId = createdSkillWithCosts(admin, "体力不足技能", List.of(
                Map.of("costType", "STAMINA", "costAmount", 2)), 1,
                List.of(effect("STRENGTH", 1))).get("skillId").toString();
        String rowId = grantAndEquip(world.token(), characterId, skillId);
        setVitals(characterId, 10, 10, 10, 0, 0);
        jdbc.update("update public.t_character set stamina_point = 1, max_stamina_point = 10"
                + " where character_id = ?", characterId);

        assertCode(castSkillExternal(world.token(), characterId, rowId),
                HttpStatus.CONFLICT, ErrorCode.POINT_NOT_ENOUGH);
        assertThat(staminaOf(characterId)).as("体力不扣").isEqualTo(1);
    }

    /** D159：体力只允许固定数量——按上限比例的定义在保存侧即拒（`40000`）。 */
    @Test
    void skillDefinitionRejectsPercentStaminaCost() {
        World world = newWorld();
        String admin = adminToken();
        Map<String, Object> body = new HashMap<>();
        body.put("skillName", "比例体力技能_" + suffix);
        body.put("skillType", "ACTIVE");
        body.put("costs", List.of(Map.of("costType", "STAMINA", "costAmount", 50,
                "amountMode", "PERCENT")));
        body.put("effects", List.of(effect("STRENGTH", 1)));

        assertCode(post("/api/skills", body, admin), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    private record World(String token, String campaignId, String scenarioId, String mapId) {
    }

    /** 一场最小战斗：两名 NPC 参战者（行动者甲 / 目标乙）。 */
    private record Duel(String battleId, String actorCc, String targetCc,
                        String actorCharacter, String targetCharacter) {
    }

    private String adminToken() {
        return createUserAndLogin("it_b32_admin_" + suffix, Roles.ADMIN);
    }

    private World newWorld() {
        String token = createShopAndLogin("it_b32_shop_" + suffix);
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "批次32剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves", body(
                "bookshelfName", "批次32书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "批次32团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "批次32地图_" + UUID.randomUUID(),
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token))
                .get("mapId").toString();
        return new World(token, campaignId, scenarioId, mapId);
    }

    /** 同一剧本下再开一个战役（默认 `PREPARING`；的「进行中战役」测试要多种状态）。 */
    private String newCampaign(World world, String status) {
        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "批次32团_" + UUID.randomUUID(), "scenarioId", world.scenarioId()),
                world.token())).get("campaignId").toString();
        if (status != null) {
            jdbc.update("update public.t_campaign set status = ? where campaign_id = ?", status, campaignId);
        }
        return campaignId;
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

    private String campaignCharacter(String campaignId, String characterId, String combatStatus) {
        String id = newId("cc");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_campaign_character"
                        + " (campaign_character_id, campaign_id, character_id, status, combat_status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)",
                id, campaignId, characterId, "ACTIVE", combatStatus, now, now);
        return id;
    }

    private Duel newDuel(World world, int seed) {
        String actorCharacter = newNpcCard(world.token(), "批次32甲");
        String targetCharacter = newNpcCard(world.token(), "批次32乙");
        // （批次 95 / 契约 §88.2）本批起数值空值按 0 → 空生命即鬼魂态（除结束回合外不能行动）。
        // 给「不关心生命」的用例一份可行动基线；关心生命的用例随后用 setVitals 覆盖。
        setVitals(actorCharacter, 0, 10, 10, 0, 0);
        setVitals(targetCharacter, 0, 10, 10, 0, 0);
        // ⚠️ 体力也必须显式给出（2026-11-16）：旧夹具靠「**加入战斗时回满体力**」把体力补成满值，
        // 而那个时点已随「回合不区分战斗 / 非战斗」废止（业务规则 §18.1 第 7 条）——
        // 回满只发生在**战役回合推进**。不补的话体力按 §88.2 读 0，任何 MOVE 都会 `40915`。
        // 这里直接给足当前值（等级 1 / 敏捷 0 → 上限 2，取 5 保证够走多步）。
        jdbc.update("update public.t_character set stamina_point = 5 where character_id = ?", actorCharacter);
        String actorCc = campaignCharacter(world.campaignId(), actorCharacter, CombatStatuses.FIGHTABLE);
        String targetCc = campaignCharacter(world.campaignId(), targetCharacter, CombatStatuses.FIGHTABLE);
        String battleId = startBattle(world, seed);
        addParticipant(world.token(), battleId, actorCc);
        addParticipant(world.token(), battleId, targetCc);
        return new Duel(battleId, actorCc, targetCc, actorCharacter, targetCharacter);
    }

    private String startBattle(World world, int seed) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/battles",
                body("mapId", world.mapId(), "randomSeed", seed), world.token());
        assertThat(resp.getStatusCode()).as("建战斗应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("battleId").toString();
    }

    private void addParticipant(String token, String battleId, String campaignCharacterId) {
        ResponseEntity<Map> resp = post("/api/battles/" + battleId + "/participants",
                body("campaignCharacterId", campaignCharacterId), token);
        assertThat(resp.getStatusCode()).as("加参战者应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    // ---------- 数值 / 位置（本批无写接口的列） ----------

    /** 数值列（建卡接口不收上限 / 当前值 / 点数）。 */
    private void setVitals(String characterId, int constitution, int healthPoint, int maxHealthPoint,
                           int professionPoint, int mindPoint) {
        jdbc.update("update public.t_character set level = 1, constitution = ?, health_point = ?,"
                        + " max_health_point = ?, profession_point = ?, mind_point = ?, updated_at = ?"
                        + " where character_id = ?",
                constitution, healthPoint, maxHealthPoint, professionPoint, mindPoint,
                LocalDateTime.now(), characterId);
    }

    private void place(String characterId, String mapId, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?)",
                newId("p"), characterId, mapId, rowNo, colNo, "ON_MAP",
                LocalDateTime.now(), LocalDateTime.now());
    }

    // ---------- 物品定义 / 持有行 ----------

    private ResponseEntity<Map> createItem(String admin, String name, String itemType,
                                           Integer healAmount, Integer stackable) {
        Map<String, Object> body = new HashMap<>();
        body.put("itemName", name + "_" + suffix);
        body.put("itemType", itemType);
        body.put("volume", 0);
        if (healAmount != null) {
            body.put("healAmount", healAmount);
        }
        if (stackable != null) {
            body.put("stackable", stackable);
        }
        return post("/api/items", body, admin);
    }

    private Map<String, Object> createdItem(String admin, String name, String itemType,
                                            Integer healAmount, Integer stackable) {
        return ok(createItem(admin, name, itemType, healAmount, stackable), "建物品应当成功");
    }

    /**
     * **带复活效果**的消耗品（契约 §75.4 第 4 条 / 业务规则 §32 R4）：治疗**生命值 ≤ 0** 的目标时，
     * 只有 `revive_effect = 1` 的物品才能加血，普通物品会把生命值原样留着、回执 `healAmount = 0`。
     *
     * 本类多处判据的对象是「生命 0 / 负数」的目标（治疗封顶、从 0 起算、救人），
     * 它们验的是 §39.4 / §41.3 的治疗算术，所以夹具物品按**复活药水**造。
     * `revive_effect` 的写入口（接口字段）由 `ReviveEffectFlagFlowTest` 覆盖，
     * 这里直插列只是造前置状态——本类不重复验那一条。
     */
    private String createdReviveItem(String admin, String name, int healAmount, int stackable) {
        String itemId = createdItem(admin, name, ItemTypes.CONSUMABLE, healAmount, stackable)
                .get("itemId").toString();
        jdbc.update("update public.t_item set revive_effect = 1 where item_id = ?", itemId);
        return itemId;
    }

    /** 角色身上的物品行：`status = HELD`，`equipSlot = null` = 散放（本批无「使用」以外的写接口要求）。 */
    private String addCharacterItem(String characterId, String itemId, int quantity, String equipSlot,
                                    String status) {
        String id = newId("ci");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, equip_slot, quantity, status,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                id, characterId, itemId, equipSlot, quantity, status, now, now);
        return id;
    }

    // ---------- 技能定义 / 角色技能行 ----------

    private ResponseEntity<Map> createSkill(String admin, String name, String pointType,
                                            Integer costAmount, Integer duration,
                                            List<Map<String, Object>> effects) {
        Map<String, Object> body = new HashMap<>();
        body.put("skillName", name + "_" + suffix);
        body.put("skillType", "ACTIVE");
        body.put("skillLevel", 1);
        if (pointType != null) {
            body.put("costs", List.of(Map.of("costType", pointType, "costAmount", costAmount)));
        } else {
            body.put("costs", List.of(Map.of("costType", "HEALTH", "costAmount", 1)));
        }
        if (duration != null) {
            body.put("buffDurationRounds", duration);
        }
        body.put("effects", effects);
        return post("/api/skills", body, admin);
    }

    private Map<String, Object> createdSkill(String admin, String name, String pointType,
                                             Integer costAmount, Integer duration,
                                             List<Map<String, Object>> effects) {
        return ok(createSkill(admin, name, pointType, costAmount, duration, effects), "建技能应当成功");
    }

    /** 建技能并直接给多条消耗（契约 §39.6）。 */
    private Map<String, Object> createdSkillWithCosts(String admin, String name,
                                                      List<Map<String, Object>> costs,
                                                      Integer duration,
                                                      List<Map<String, Object>> effects) {
        Map<String, Object> body = new HashMap<>();
        body.put("skillName", name + "_" + suffix);
        body.put("skillType", "ACTIVE");
        body.put("skillLevel", 1);
        body.put("costs", costs);
        if (duration != null) {
            body.put("buffDurationRounds", duration);
        }
        body.put("effects", effects);
        return ok(post("/api/skills", body, admin), "建技能应当成功");
    }

    /** 技能里**物品消耗行**的 cost id（物品消耗指定用；批次 119 起物品必须伴随其它消耗，故按类型过滤）。 */
    private String skillCostIdOf(String skillId) {
        return jdbc.queryForObject("select skill_cost_id from public.t_skill_cost"
                        + " where skill_id = ? and cost_type = 'ITEM' order by sort_no", String.class, skillId);
    }

    /** 持有行的件数（物品消耗扣减断言）。 */
    private Integer itemQuantity(String characterItemId) {
        return jdbc.queryForObject("select quantity from public.t_character_item"
                + " where character_item_id = ?", Integer.class, characterItemId);
    }

    private Integer staminaOf(String characterId) {
        return jdbc.queryForObject("select stamina_point from public.t_character"
                + " where character_id = ?", Integer.class, characterId);
    }

    private Integer spiritOf(String characterId) {
        return jdbc.queryForObject("select spirit_point from public.t_character"
                + " where character_id = ?", Integer.class, characterId);
    }

    private String grantSkill(String token, String characterId, String skillId) {
        ResponseEntity<Map> resp = post("/api/characters/" + characterId + "/skills",
                body("skillId", skillId), token);
        assertThat(resp.getStatusCode()).as("授予技能应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterSkillId").toString();
    }

    /** 授予技能（契约 §94 起**授予即装配**：一次调用就落到 `EQUIPPED`）。 */
    private String grantAndEquip(String token, String characterId, String skillId) {
        return grantSkill(token, characterId, skillId);
    }

    /**
     * 直接落库装配（绕过职业装配上限）：只用于「一次校验多个技能」的用例，
     * 避免为了造前置状态把 3 个装配位用完。返回行 id。
     */
    private String equipSkillRaw(String characterId, String skillId) {
        String rowId = newId("cs");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                rowId, characterId, skillId, "EQUIPPED", now, now);
        return rowId;
    }

    private Map<String, Object> effect(String attrCode, int numValue) {
        return Map.of("attrCode", attrCode, "numValue", numValue);
    }

    // ---------- 行动 / 端点 ----------

    private ResponseEntity<Map> useItemAction(World world, Duel duel, String actorCc, String targetCc,
                                              String characterItemId) {
        return useItemActionAs(world.token(), duel, actorCc, targetCc, characterItemId);
    }

    private ResponseEntity<Map> useItemActionAs(String token, Duel duel, String actorCc, String targetCc,
                                                String characterItemId) {
        return postAction(duel.battleId(), body(
                "actionType", ITEM_USE,
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId), token);
    }

    private ResponseEntity<Map> castSkillAction(World world, Duel duel, String actorCc, String targetCc,
                                                String skillId) {
        return postAction(duel.battleId(), body(
                "actionType", SKILL_CAST,
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId), world.token());
    }

    private ResponseEntity<Map> attack(String token, String battleId, String actorCc,
                                       String targetCc, String skillId) {
        return postAction(battleId, body(
                "actionType", "SKILL_DAMAGE",
                "actorCampaignCharacterId", actorCc,
                "targetCampaignCharacterId", targetCc,
                "skillId", skillId), token);
    }

    private ResponseEntity<Map> move(String token, String battleId, String actorCc, int rowNo, int colNo) {
        return postAction(battleId, body(
                "actionType", "MOVE",
                "actorCampaignCharacterId", actorCc,
                "toRowNo", rowNo,
                "toColNo", colNo), token);
    }

    private ResponseEntity<Map> useItemExternal(String token, String characterId, String characterItemId) {
        return post("/api/characters/" + characterId + "/items/" + characterItemId + "/use", null, token);
    }

    private ResponseEntity<Map> castSkillExternal(String token, String characterId,
                                                  String characterSkillId) {
        return post("/api/characters/" + characterId + "/skills/" + characterSkillId + "/cast",
                null, token);
    }

    // ---------- 读库断言 ----------

    private String participantIdOf(String battleId, String campaignCharacterId) {
        return jdbc.queryForObject("select participant_id from public.t_battle_participant"
                        + " where battle_id = ? and campaign_character_id = ?",
                String.class, battleId, campaignCharacterId);
    }

    private Integer healthOf(String characterId) {
        return jdbc.queryForObject("select health_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer professionOf(String characterId) {
        return jdbc.queryForObject("select profession_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer mindOf(String characterId) {
        return jdbc.queryForObject("select mind_point from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private String combatStatusOf(String campaignCharacterId) {
        return jdbc.queryForObject("select combat_status from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    private String itemStatusOf(String characterItemId) {
        return jdbc.queryForObject("select status from public.t_character_item"
                + " where character_item_id = ?", String.class, characterItemId);
    }

    private Integer itemQuantityOf(String characterItemId) {
        return jdbc.queryForObject("select quantity from public.t_character_item"
                + " where character_item_id = ?", Integer.class, characterItemId);
    }

    private String itemSlotOf(String characterItemId) {
        return jdbc.queryForObject("select equip_slot from public.t_character_item"
                + " where character_item_id = ?", String.class, characterItemId);
    }

    private int logCount(String actionType, String targetId) {
        return jdbc.queryForObject("select count(*) from public.t_operation_log"
                + " where action_type = ? and target_id = ?", Integer.class, actionType, targetId);
    }

    private String lastLogDetail(String actionType, String targetId) {
        List<String> details = jdbc.queryForList("select detail from public.t_operation_log"
                        + " where action_type = ? and target_id = ? order by created_at desc, log_id desc",
                String.class, actionType, targetId);
        return details.isEmpty() ? null : details.get(0);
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

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOf(Map<String, Object> view, String field) {
        Object value = view.get(field);
        assertThat(value).as("字段 %s 应当是数组", field).isInstanceOf(List.class);
        return (List<Map<String, Object>>) value;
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

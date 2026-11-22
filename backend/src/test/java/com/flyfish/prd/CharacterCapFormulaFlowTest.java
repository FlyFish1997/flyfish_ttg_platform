package com.flyfish.prd;

import com.flyfish.prd.character.CharacterGrowthModels;
import com.flyfish.prd.character.CharacterProgressService;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 96（契约 §89 / 业务规则 §41 / D119）：**生命 / 精神 / 心灵点上限公式**与**重算落点**。
 *
 * # 口径（用户 2026-11-12 拍板，逐字见契约 §89）
 *
 * <pre>
 * 职业等级项 = floor(max(0, 职业等级) / 2)
 * 生命上限   = 体质 × 10 + 等级 + 职业等级项 + 种族体质族值 + 体质常驻三路修正
 * 精神上限   = 精神 × 10 + 等级 + 职业等级项 + 种族精神族值 + 精神常驻三路修正
 * 心灵点上限 = floor(max(0, 等级) / 10)
 * </pre>
 *
 * - 「常驻三路修正」= 天赋 `EFFECTIVE` + 已装配被动技能 + 已装备物品，**加在 ×10 之后、不加倍**；
 *   角色临时状态 / 战斗增益**不计**（§89.1 / 业务规则 §41 R1）。
 * - 等级 / 职业等级 NULL 按 **0**；「向下取整」只作用于 `职业等级 / 2`。
 * - 上限**不补满、不夹取当前值**（§89.2；沿用 §21.2）。
 *
 * # 本类钉住的判据（契约 §89.4）
 *
 * | 用例 | 判据 |
 * |---|---|
 * | `formulasSumEveryTermForHealthAndSpirit` | 两公式逐项：×10 / 等级 / 职业等级项 / 种族族值 / 三路修正；状态不计 |
 * | `professionLevelHalvesWithFloorForOddLevels` | `职业等级 / 2` 整数向下取整（3 → +1、4 → +2） |
 * | `raceValueAddedOnceAndRefreshedOnlyOnRecomputeEntrance` | 种族族值加在 ×10 之后、**不加倍**；族值变更**不回溯**，下一次重算入口才刷新（§41.6） |
 * | `talentGrantAndDisableRecomputeCaps` | 授予 / 禁用天赋 → 重算两列 |
 * | `passiveSkillOnlyCountsWhileEquipped` | 被动技能只有装配才计入；装配 / 拆下 → 重算 |
 * | `equippedItemOnlyCountsWhileEquipped` | 物品只有装备才计入；装备 / 卸下 / 移除 → 重算 |
 * | `nullLevelAndProfessionLevelCountAsZero` | 等级空按 0（公式与心灵点上限同一读法） |
 * | `mindCapIsLevelDividedByTenFloored` | 心灵点上限 = floor(等级 / 10)（9 / 10 / 19 / 20 → 0 / 1 / 1 / 2，恒非空） |
 * | `professionCapIsFloorProfessionLevelOverTenPlusOne` | 职业点上限 = floor(职业等级 / 10) + 1（0 / 9 / 10 / 19 / 20 → 1 / 1 / 2 / 2 / 3；**入参是职业等级**） |
 * | `levelUpAndAllocationRecomputeCaps` | 升级 / 加点两个落点（实际卡侧） |
 * | `npcNumericEditRecomputesCaps` | NPC 编辑数值落点（同一请求改种族 + 属性用**新**族值） |
 * | `noProfessionIgnoresLeftoverProfessionLevel` | **无职业时职业等级项按 0**，与行动点上限同一判据（批次 100 修独立验证 P3-2） |
 * | `cloneRecomputesInsteadOfIndicatingSourceCapColumns` | 复制卡不沿用源卡上限列 |
 * | `cloneRecomputesFromCopiedResidentModifiers` | 复制卡的常驻修正按副本自己的子行重算 |
 * | `capsChangeNeverRefillsOrClampsCurrentValues` | 上限变化不补满 / 不夹取当前值 |
 *
 * # 夹具纪律
 *
 * 定义（种族 / 职业 / 天赋 / 技能 / 物品）与角色卡数值全走真实接口；
 * 只有「造前置状态」（把当前值打低、把源卡上限列写成脏值、补经验）用 SQL——
 * 那些列没有写接口，属于造数而不是被测行为。升级 / 加点两处的实际卡实现是
 * {@link CharacterProgressService}（战役编排由 CharacterGrowthFlowTest 覆盖），这里直接调它钉「重算落点」。
 */
class CharacterCapFormulaFlowTest extends AbstractApiTest {

    @Autowired
    private CharacterProgressService progressService;

    // ==================== 一、两公式逐项 ====================

    /**
     * 生命 / 精神两条公式的**每一项**都参与：×10、等级、职业等级项、种族族值、常驻三路修正。
     *
     * <p>夹具：种族体质族值 2 / 精神族值 1；建卡等级 5、体质 4、精神 3（自由分配正好 10 点）。
     * 逐项叠加，每一步都断言两列上限（响应与库各一次，防「只在视图算」）。
     */
    @Test
    void formulasSumEveryTermForHealthAndSpirit() {
        String admin = createUserAndLogin("it_b96_f1adm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b96_f1_" + suffix);
        String raceId = createRace(admin, "公式种族");
        putOk("/api/race-attrs/" + raceId,
                body("constitution", 2, "spirit", 1), admin);

        // 等级 5 / 体质 4 / 精神 3：自由分配 = 2 + 2 + 2 + 2 + 2 = 10
        String cardId = createNpc(shop, "两公式卡", body(
                "raceId", raceId,
                "level", 5,
                "strength", 2, "constitution", 4, "spirit", 3, "agility", 2, "charm", 2));

        // 建卡落点：4×10 + 5 + 0(职业项) + 2(种族体质) = 47；3×10 + 5 + 0 + 1 = 36
        assertCaps(shop, cardId, 47, 36, "建卡：×10 + 等级 + 种族族值");

        // 同一请求里加职业 + 职业等级 3：职业等级项 = floor(3/2) = 1
        String professionId = createProfession(admin, "公式职业");
        editOk(shop, cardId, body("professionId", professionId, "professionLevel", 3));
        assertCaps(shop, cardId, 48, 37, "职业等级项 = floor(3/2) = 1");

        // 常驻三路（天赋 +1 体质）：加在 ×10 之后、不加倍
        String talentId = createTalent(admin, "公式天赋", List.of(
                effect("CONSTITUTION", 1)));
        grantTalent(shop, cardId, talentId);
        assertCaps(shop, cardId, 49, 37, "天赋 +1 体质");

        // 常驻三路（已授予的被动技能 +2 体质；契约 §94 起授予即装配）
        String passiveId = createSkill(admin, "公式被动", "PASSIVE", List.of(
                effect("CONSTITUTION", 2)));
        grantSkill(shop, cardId, passiveId);
        assertCaps(shop, cardId, 51, 37, "被动技能 +2 体质");

        // 常驻三路（已装备物品 +3 体质 —— 先装背包才能散放武器）
        ensureBackpack(shop, admin, cardId);
        String weaponId = createItem(admin, "公式武器", List.of(effect("CONSTITUTION", 3)));
        String weaponRow = addItem(shop, cardId, weaponId);
        equipItem(shop, cardId, weaponRow, "LEFT_HAND");
        assertCaps(shop, cardId, 54, 37, "装备 +3 体质");

        // 角色临时状态不计入常驻三路（§89.1）：插一条 +50 体质的状态，上限一个字节都不动
        insertState(cardId, "CONSTITUTION", 50, passiveId);
        assertCaps(shop, cardId, 54, 37, "角色状态不计入上限公式");
    }

    // ==================== 二、职业等级 / 2 向下取整 ====================

    /**
     * 「向下取整」只作用于 `职业等级 / 2`：职业等级 3 → 项 1、4 → 项 2。
     *
     * <p>等级 1、体质 2、精神 2 → 基线 21 / 21；职业等级 3 → 22（不是 22.5 或 23）；
     * 再改 4 → 23。两次差 1 证明奇数级确实是**向下**取整。
     */
    @Test
    void professionLevelHalvesWithFloorForOddLevels() {
        String admin = createUserAndLogin("it_b96_flooradm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b96_floor_" + suffix);
        String professionId = createProfession(admin, "取整职业");

        String cardId = createNpc(shop, "取整卡", body(
                "professionId", professionId,
                "level", 1,
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1));

        assertCaps(shop, cardId, 21, 21, "职业等级空 → 项 0");

        editOk(shop, cardId, body("professionLevel", 3));
        assertCaps(shop, cardId, 22, 22, "职业等级 3 → floor(3/2) = 1");

        editOk(shop, cardId, body("professionLevel", 4));
        assertCaps(shop, cardId, 23, 23, "职业等级 4 → 4/2 = 2");
    }

    // ==================== 三、种族族值 ====================

    /**
     * 「种族基础值」= 该种族的**对应属性族值**，加在 ×10 之后、**不加倍**；且族值变更
     * **不回算历史卡**——下一次重算落点才刷新（业务规则 §41.6）。
     *
     * <p>夹具：种族族值体质 2 / 精神 3；等级 2、体质 5、精神 4。
     * 建卡 = 5×10 + 2 + 2 = 54、4×10 + 2 + 3 = 45（若族值被加倍，生命会是 56，判据可判别）。
     */
    @Test
    void raceValueAddedOnceAndRefreshedOnlyOnRecomputeEntrance() {
        String admin = createUserAndLogin("it_b96_raceadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b96_race_" + suffix);
        String raceId = createRace(admin, "族值种族");
        putOk("/api/race-attrs/" + raceId,
                body("constitution", 2, "spirit", 3), admin);

        // 自由分配：(2−0) + (5−2) + (4−3) + (3−0) + (1−0) = 2 + 3 + 1 + 3 + 1 = 10
        String cardId = createNpc(shop, "族值卡", body(
                "raceId", raceId,
                "level", 2,
                "strength", 2, "constitution", 5, "spirit", 4, "agility", 3, "charm", 1));

        assertCaps(shop, cardId, 54, 45, "族值加在 ×10 之后、不加倍");

        // 改族值（体质 9 / 精神 8）：只改配置，不回溯历史卡的上限列（§41.6）
        putOk("/api/race-attrs/" + raceId,
                body("constitution", 9, "spirit", 8), admin);
        assertCaps(shop, cardId, 54, 45, "族值变更不回溯（落点列没被改写）");

        // 下一次重算入口（只改等级）才按**新族值**刷新：5×10 + 3 + 9 = 62、4×10 + 3 + 8 = 51
        editOk(shop, cardId, body("level", 3));
        assertCaps(shop, cardId, 62, 51, "下一次重算入口按新族值刷新");
    }

    // ==================== 四、常驻三路：天赋 ====================

    /** 授予天赋（`EFFECTIVE` 行）→ 重算两列；禁用天赋 → 再重算回原值。 */
    @Test
    void talentGrantAndDisableRecomputeCaps() {
        String admin = createUserAndLogin("it_b96_taladm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b96_tal_" + suffix);

        String cardId = createNpc(shop, "天赋上限卡", defaultNumbers());
        assertCaps(shop, cardId, 22, 22, "无天赋时只有基础项（体质 2×10 + 等级 2）");

        String talentId = createTalent(admin, "上限天赋", List.of(
                effect("CONSTITUTION", 4), effect("SPIRIT", -1)));
        String talentRow = grantTalent(shop, cardId, talentId);
        assertCaps(shop, cardId, 26, 21, "EFFECTIVE 天赋：体质 +4、精神 −1");

        disableTalent(shop, cardId, talentRow);
        assertCaps(shop, cardId, 22, 22, "解除授予后立即不计入（下一次重算即生效）");
    }

    // ==================== 五、常驻三路：被动技能 ====================

    /** 被动技能**授予即计入**（契约 §94：授予即装配）：授予后计入、解除授予后还原。 */
    @Test
    void passiveSkillOnlyCountsWhileEquipped() {
        String admin = createUserAndLogin("it_b96_skladm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b96_skl_" + suffix);

        String cardId = createNpc(shop, "技能上限卡", defaultNumbers());
        String passiveId = createSkill(admin, "上限被动", "PASSIVE",
                List.of(effect("CONSTITUTION", 5)));
        String passiveRow = grantSkill(shop, cardId, passiveId);
        assertCaps(shop, cardId, 27, 22, "授予即装配 → 体质 +5");

        revokeSkill(shop, cardId, passiveRow);
        assertCaps(shop, cardId, 22, 22, "解除授予 → 立即不计入");
    }

    // ==================== 六、常驻三路：物品 ====================

    /** 物品**只有装备才计入**：散放不动上限、装备后计入、卸下 / 移除后还原。 */
    @Test
    void equippedItemOnlyCountsWhileEquipped() {
        String admin = createUserAndLogin("it_b96_itmadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b96_itm_" + suffix);

        String cardId = createNpc(shop, "物品上限卡", defaultNumbers());
        ensureBackpack(shop, admin, cardId);

        String weaponId = createItem(admin, "上限武器", List.of(effect("SPIRIT", 6)));
        String weaponRow = addItem(shop, cardId, weaponId);
        assertCaps(shop, cardId, 22, 22, "散放物品不计入");

        equipItem(shop, cardId, weaponRow, "LEFT_HAND");
        assertCaps(shop, cardId, 22, 28, "装备物品 → 精神 +6");

        unequipOk(shop, cardId, weaponRow);
        assertCaps(shop, cardId, 22, 22, "卸下 → 立即不计入");

        equipItem(shop, cardId, weaponRow, "LEFT_HAND");
        removeOk(shop, cardId, weaponRow);
        assertCaps(shop, cardId, 22, 22, "移除已装备物品 → 立即不计入");
    }

    // ==================== 七、等级 / 职业等级为 NULL 按 0 ====================

    /**
     * 等级为 NULL：建卡派生里的等级项按 **0**（与读侧 / 心灵点上限同一条读法）。
     *
     * <p>建卡给属性但没给等级：生命 = 5×10 + 0 = 50、精神 = 3×10 + 0 = 30；
     * 心灵点上限 = `0 / 10` = **0**（等级空按 0，§89.1）。
     */
    @Test
    void nullLevelAndProfessionLevelCountAsZero() {
        String shop = createShopAndLogin("it_b96_null_" + suffix);

        // 自由分配：2 + 5 + 3 + 0 + 0 = 10（等级未给）
        String cardId = createNpc(shop, "未给等级卡", body(
                "strength", 2, "constitution", 5, "spirit", 3, "agility", 0, "charm", 0));

        assertThat(column(cardId, "level")).as("等级列仍 NULL（没给就不写）").isNull();
        assertCaps(shop, cardId, 50, 30, "等级空按 0；职业等级空项 0");

        Map<String, Object> view = getNpc(shop, cardId);
        assertThat(view.get("maxMindPoint")).as("心灵点上限 = 0 / 10 = 0（0 就是 0）").isEqualTo(0);
    }

    // ==================== 八、心灵点上限 = floor(等级 / 10) ====================

    /**
     * 心灵点上限 = `floor(max(0, 等级) / 10)`，恒非空 ≥ 0：
     * 等级 9 → **0**（0 就是 0，不表示无上限）、10 → 1、19 → 1、20 → 2。
     *
     * <p>批次 105（用户 2026-11-18）：由「等级 % 10」改成「按十取整」。
     * 同一批请求里上限列（等级项）也要跟着变，所以顺便钉住「三个上限同一个等级读法」。
     */
    @Test
    void mindCapIsLevelDividedByTenFloored() {
        String shop = createShopAndLogin("it_b96_mind_" + suffix);

        String cardId = createNpc(shop, "心灵点卡", body(
                "level", 9,
                "strength", 2, "constitution", 2, "spirit", 2, "agility", 2, "charm", 2));
        assertThat(getNpc(shop, cardId).get("maxMindPoint")).as("等级 9 → 9 / 10 = 0").isEqualTo(0);
        assertCaps(shop, cardId, 29, 29, "等级 9：2×10 + 9");

        editOk(shop, cardId, body("level", 10));
        assertThat(getNpc(shop, cardId).get("maxMindPoint")).as("10 / 10 = 1").isEqualTo(1);
        assertCaps(shop, cardId, 30, 30, "等级 10：2×10 + 10");

        editOk(shop, cardId, body("level", 19));
        assertThat(getNpc(shop, cardId).get("maxMindPoint")).as("19 / 10 = 1（向下取整）").isEqualTo(1);
        assertCaps(shop, cardId, 39, 39, "等级 19：2×10 + 19");

        editOk(shop, cardId, body("level", 20));
        assertThat(getNpc(shop, cardId).get("maxMindPoint")).as("20 / 10 = 2").isEqualTo(2);
        assertCaps(shop, cardId, 40, 40, "等级 20：2×10 + 20");
    }

    // ==================== 八点五、职业点上限 = floor(职业等级 / 10) + 1 ====================

    /**
     * 职业点上限 = `floor(max(0, 职业等级) / 10) + 1`（批次 121 用户口径修订；业务规则 **§4.2 / Q-09**）。
     *
     * <p>**入参是「职业等级」，不是角色等级**：职业等级 NULL / 负按 0 → 上限 **1**（下限来自 `+ 1`）。
     * 边界逐点钉住：0 → 1、9 → 1、10 → 2、19 → 2、20 → 3；最后把**角色等级**改成 20，
     * 证明它不参与公式（旧实现「等级 × 10」在这里必红）。
     *
     * <p>为什么钉在角色详情视图上：2026-11-13 用户要求详情页显示「职业点 当前 / 上限」——
     * 之前只有当前值，看不出「还能发多少」。回满的落点由战斗 / 战役回合测试覆盖
     * （{@code BattleTurnFlowTest} / {@code BattleFlowTest}）。
     */
    @Test
    void professionCapIsFloorProfessionLevelOverTenPlusOne() {
        String admin = createUserAndLogin("it_b121_profadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b121_prof_" + suffix);
        String professionId = createProfession(admin, "职业点上限职业");
        String cardId = createNpc(shop, "职业点上限卡", body(
                "professionId", professionId,
                "level", 1,
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1));

        // 职业等级空（NULL）按 0 → floor(0 / 10) + 1 = 1
        assertThat(getNpc(shop, cardId).get("maxProfessionPoint"))
                .as("职业等级空按 0 → 0 / 10 + 1 = 1").isEqualTo(1);

        assertProfessionCap(shop, cardId, 0, 1);
        assertProfessionCap(shop, cardId, 9, 1);
        assertProfessionCap(shop, cardId, 10, 2);
        assertProfessionCap(shop, cardId, 19, 2);
        assertProfessionCap(shop, cardId, 20, 3);

        // 公式只看职业等级：改角色等级（20）不改上限（仍是 3）
        editOk(shop, cardId, body("level", 20));
        assertThat(getNpc(shop, cardId).get("maxProfessionPoint"))
                .as("角色等级不参与职业点上限公式").isEqualTo(3);
    }

    /** 改职业等级并断言职业点上限（视图；视图与库同源由本类其它用例覆盖）。 */
    private void assertProfessionCap(String shopToken, String cardId, int professionLevel, int expected) {
        editOk(shopToken, cardId, body("professionLevel", professionLevel));
        assertThat(getNpc(shopToken, cardId).get("maxProfessionPoint"))
                .as("职业等级 %s → floor(%s / 10) + 1 = %s", professionLevel, professionLevel, expected)
                .isEqualTo(expected);
    }

    // ==================== 九、落点：升级 / 加点（实际卡） ====================
    /**
     * 实际卡的两个成长落点：`CharacterProgressService#levelUp` / `#allocateAttributes`。
     *
     * <p>建卡等级 1、体质 2、精神 2 → 21 / 21；补 100 经验升到 2 级 → 22 / 22；
     * 加点体质 +1（2 → 3）→ 32 / 22。**当前值一律不动**（升级 / 加点只改上限）。
     *
     * <p>为什么直接调服务而不是走战役端点：升级 / 加点的权限与战役编排由
     * {@link CharacterGrowthFlowTest} 覆盖；这条判据只钉「重算落点」，实际卡侧的落地实现就是本服务。
     */
    @Test
    void levelUpAndAllocationRecomputeCaps() {
        String shop = createShopAndLogin("it_b96_grow_" + suffix);
        // 等级 1、体质 2、精神 2 → 21 / 21（自由分配 3/2/2/2/1 = 10）
        String cardId = createNpc(shop, "成长落点卡", body(
                "level", 1,
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1));

        // 当前值前置：打低到 3 / 1（证明上限变化不补满 / 不夹取）
        jdbc.update("update public.t_character set health_point = 3, spirit_point = 1 where character_id = ?",
                cardId);
        assertCaps(shop, cardId, 21, 21, "建卡基线");

        // 升级：等级 1 → 2（角色轨累计门槛 100）
        jdbc.update("update public.t_character set exp = 100 where character_id = ?", cardId);
        progressService.levelUp(cardId);
        assertCaps(shop, cardId, 22, 22, "升级后等级 +1 → 两列上限 +1");
        assertThat(column(cardId, "health_point")).as("升级不补满当前值").isEqualTo(3);
        assertThat(column(cardId, "spirit_point")).isEqualTo(1);

        // 加点：体质 2 → 3（升级发 5 点）→ 生命上限 3×10 + 2 = 32、精神上限不变 22
        progressService.allocateAttributes(cardId,
                new CharacterGrowthModels.AttributeDeltas(null, 1, null, null, null));
        assertCaps(shop, cardId, 32, 22, "体质 +1 → 生命上限 +10");
        assertThat(column(cardId, "health_point")).as("加点不补满当前值").isEqualTo(3);
        assertThat(column(cardId, "spirit_point")).isEqualTo(1);
    }

    // ==================== 十、落点：NPC 编辑数值（同一请求改种族 + 属性） ====================

    /**
     * **无职业时职业等级项按 0**（批次 100 修独立验证 P3-2）：列表里留着历史 `profession_level`
     * 但 `profession_id` 为空时，生命 / 精神上限**不得**再带职业等级项——与行动点上限同一判据
     * （`CharacterProgressService#actionPointCapOf` 早就看 `professionId`）。
     *
     * <p>为什么用 SQL 造这个状态：正常路径下清空职业会把 `profession_level` 一并写 NULL
     * （`CharacterService#updateOfKind`），API 造不出「空职业 + 有职业等级」——它只出现在历史脏数据上。
     * 这一条钉的是「补齐后六个上限同口径」，不是常规可达路径。
     */
    @Test
    void noProfessionIgnoresLeftoverProfessionLevel() {
        String admin = createUserAndLogin("it_b100_noprofadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b100_noprof_" + suffix);
        String professionId = createProfession(admin, "无职业脏数据职业");
        // 等级 4 / 体质 5 / 精神 3 → 生命 50 + 4 = 54、精神 30 + 4 = 34（无族值、无修正）
        String cardId = createNpc(shop, "无职业脏数据卡", body(
                "professionId", professionId,
                "level", 4,
                "strength", 2, "constitution", 5, "spirit", 3, "agility", 3, "charm", 2));

        // 造脏行：职业置空但保留职业等级 10（floor(10/2) = 5 若被计入就会多 5 点）
        jdbc.update("update public.t_character set profession_id = null, profession_level = 10"
                + " where character_id = ?", cardId);

        // 任一重算入口（改种族会触发重算）→ 两列上限必须只按「无职业」算
        editOk(shop, cardId, body("level", 4));
        assertCaps(shop, cardId, 54, 34, "无职业：职业等级项不参与（脏 profession_level 被忽略）");

        // 对照：把职业装回去，同一个脏 profession_level 立刻按 floor(10/2)=5 计入
        editOk(shop, cardId, body("professionId", professionId));
        assertCaps(shop, cardId, 59, 39, "有职业：同一个 profession_level 10 计入 floor(10/2)=5");
    }
    /**
     * NPC 编辑数值是重算落点；同一请求里**改种族 + 改属性**时，公式必须用**新的**种族族值
     * （否则上限会按旧族值算出来，差一个族值）。
     *
     * <p>种族 A 无族值、种族 B 体质族值 5。建卡（种族 A、等级 2、体质 3）→ 32 / 22；
     * 同一请求改成种族 B + 体质 6 → 6×10 + 2 + 5 = 67（若用旧族值 0 → 62，判据可判别）。
     */
    @Test
    void npcNumericEditRecomputesCaps() {
        String admin = createUserAndLogin("it_b96_editadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b96_edit_" + suffix);
        String raceA = createRace(admin, "无族值种族");
        String raceB = createRace(admin, "有族值种族");
        putOk("/api/race-attrs/" + raceB, body("constitution", 5), admin);

        String cardId = createNpc(shop, "编辑落点卡", body(
                "raceId", raceA,
                "level", 2,
                "strength", 2, "constitution", 3, "spirit", 2, "agility", 2, "charm", 1));
        assertCaps(shop, cardId, 32, 22, "建卡基线（种族 A 无族值）");

        // 同一请求：种族 B（体质族值 5）+ 属性重排（相对种族 B 的自由分配 = 2 + 1 + 2 + 5 + 0 = 10）
        editOk(shop, cardId, body(
                "raceId", raceB,
                "strength", 2, "constitution", 6, "spirit", 2, "agility", 5, "charm", 0));
        assertCaps(shop, cardId, 67, 22, "用**新**种族族值重算：6×10 + 2 + 5");
    }

    // ==================== 十一、落点：复制卡不沿用源卡上限列 ====================

    /**
     * 复制卡（批次 96 契约 §89.2 第 8 行）：**不能沿用源卡的上限列**，抄完子行后按副本自己的数值重算。
     *
     * <p>夹具把源卡两列上限改成脏值（999 / 888）、当前值打低（1 / 2）：
     * 副本的上限必须是公式值 43 / 23，当前值仍照抄 1 / 2（不补满、不夹取）。
     */
    @Test
    void cloneRecomputesInsteadOfIndicatingSourceCapColumns() {
        String shop = createShopAndLogin("it_b96_clone_" + suffix);
        String sourceId = createNpc(shop, "复制落点卡", body(
                "level", 3,
                "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));
        assertCaps(shop, sourceId, 43, 23, "源卡公式值");

        // 脏值：源卡上限列被外力改成 999 / 888，当前值打低
        jdbc.update("update public.t_character set max_health_point = 999, max_spirit_point = 888,"
                + " health_point = 1, spirit_point = 2 where character_id = ?", sourceId);

        String copyId = data(post("/api/npc-characters/" + sourceId + "/copy", null, shop))
                .get("characterId").toString();

        assertThat(column(copyId, "max_health_point")).as("副本按公式重算，不沿用源卡的 999").isEqualTo(43);
        assertThat(column(copyId, "max_spirit_point")).as("副本按公式重算，不沿用源卡的 888").isEqualTo(23);
        assertThat(column(copyId, "health_point")).as("当前值照抄（不补满 / 不夹取）").isEqualTo(1);
        assertThat(column(copyId, "spirit_point")).isEqualTo(2);
        Map<String, Object> copyView = getNpc(shop, copyId);
        assertThat(copyView.get("maxHealthPoint")).isEqualTo(43);
        assertThat(copyView.get("maxSpiritPoint")).isEqualTo(23);
    }

    /** 复制卡的常驻三路修正按**副本自己的子行**取：源卡带天赋 + 已装备物品，副本上限与源卡一致。 */
    @Test
    void cloneRecomputesFromCopiedResidentModifiers() {
        String admin = createUserAndLogin("it_b96_clmodadm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b96_clmod_" + suffix);
        String sourceId = createNpc(shop, "带修正复制卡", defaultNumbers());

        String talentId = createTalent(admin, "复制天赋", List.of(effect("CONSTITUTION", 2)));
        grantTalent(shop, sourceId, talentId);
        ensureBackpack(shop, admin, sourceId);
        String weaponId = createItem(admin, "复制武器", List.of(effect("SPIRIT", 3)));
        equipItem(shop, sourceId, addItem(shop, sourceId, weaponId), "LEFT_HAND");
        // 源卡：体质 2×10 + 等级 2 + 天赋 2 = 24；精神 2×10 + 等级 2 + 物品 3 = 25
        assertCaps(shop, sourceId, 24, 25, "源卡含常驻三路修正");

        String copyId = data(post("/api/npc-characters/" + sourceId + "/copy", null, shop))
                .get("characterId").toString();

        assertCaps(shop, copyId, 24, 25, "副本按副本自己的天赋 / 物品重算，与源卡一致");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_talent where character_id = ?",
                Integer.class, copyId)).as("副本的天赋行已抄过去（重算才有东西可加）").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_character_item where character_id = ? and status = 'HELD'",
                Integer.class, copyId)).as("副本的装备行已抄过去").isEqualTo(2);
    }

    // ==================== 十二、当前值：不补满、不夹取 ====================

    /**
     * 上限变化**不补满 / 不夹取**当前值（§89.2，沿用 §21.2）：
     * 上限提高不补满、上限降低不夹取，任何重算落点都只改两列上限。
     */
    @Test
    void capsChangeNeverRefillsOrClampsCurrentValues() {
        String admin = createUserAndLogin("it_b96_curradm_" + suffix, Roles.ADMIN);
        String shop = createShopAndLogin("it_b96_curr_" + suffix);

        String cardId = createNpc(shop, "当前值卡", body(
                "level", 5,
                "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0));
        assertCaps(shop, cardId, 45, 25, "建卡基线");

        // 前置：把当前值打到远低于上限
        jdbc.update("update public.t_character set health_point = 3, spirit_point = 1 where character_id = ?",
                cardId);

        // 上限提高（等级 5 → 6）：当前值仍是 3 / 1，不补满
        editOk(shop, cardId, body("level", 6));
        assertCaps(shop, cardId, 46, 26, "上限提高");
        assertThat(column(cardId, "health_point")).as("上限提高不补满").isEqualTo(3);
        assertThat(column(cardId, "spirit_point")).isEqualTo(1);

        // 上限降低（负修正天赋：体质 −40 / 精神 −20）：上限 6 / 6，当前值仍是 3 / 1（不夹取、不为负）
        String talentId = createTalent(admin, "负修正天赋", List.of(
                effect("CONSTITUTION", -40), effect("SPIRIT", -20)));
        grantTalent(shop, cardId, talentId);
        assertCaps(shop, cardId, 6, 6, "上限降低");
        assertThat(column(cardId, "health_point")).as("上限降低不夹取既有当前值").isEqualTo(3);
        assertThat(column(cardId, "spirit_point")).isEqualTo(1);
    }

    // ==================== 夹具 ====================

    /** 默认数值：等级 2、五项 3/2/2/2/1（合计自由分配 10 点；夹具种族没有族值）。 */
    private Map<String, Object> defaultNumbers() {
        return body("level", 2,
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1);
    }

    /**
     * 断一张卡的**两列上限**：响应视图与库各断言一次（防「只在视图上算」）。
     *
     * <p>夹具种族没有 `T_RACE_ATTR` 行时族值按 0；调用方自己把族值 / 修正算进期望值。
     */
    private void assertCaps(String shopToken, String cardId,
                            int expectedMaxHealth, int expectedMaxSpirit, String why) {
        Map<String, Object> view = getNpc(shopToken, cardId);
        assertThat(view.get("maxHealthPoint")).as("%s：视图生命上限", why).isEqualTo(expectedMaxHealth);
        assertThat(view.get("maxSpiritPoint")).as("%s：视图精神上限", why).isEqualTo(expectedMaxSpirit);
        assertThat(column(cardId, "max_health_point")).as("%s：库生命上限", why).isEqualTo(expectedMaxHealth);
        assertThat(column(cardId, "max_spirit_point")).as("%s：库精神上限", why).isEqualTo(expectedMaxSpirit);
    }

    /** 建一张 NPC 卡（身份类必填项由这里补齐），返回 `characterId`。 */
    private String createNpc(String shopToken, String name, Map<String, Object> numbers) {
        Map<String, Object> request = new HashMap<>(numbers);
        request.putIfAbsent("characterName", name + "_" + suffix);
        request.putIfAbsent("gender", "M");
        request.putIfAbsent("raceId", fixtureRaceId());
        ResponseEntity<Map> resp = post("/api/npc-characters", request, shopToken);
        assertThat(resp.getStatusCode()).as("建卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    private Map<String, Object> getNpc(String shopToken, String cardId) {
        ResponseEntity<Map> resp = get("/api/npc-characters/" + cardId, shopToken);
        assertThat(resp.getStatusCode()).as("读 NPC 应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private Map<String, Object> editOk(String shopToken, String cardId, Map<String, Object> patch) {
        ResponseEntity<Map> resp = put("/api/npc-characters/" + cardId, patch, shopToken);
        assertThat(resp.getStatusCode()).as("改卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private void putOk(String path, Map<String, Object> request, String token) {
        ResponseEntity<Map> resp = put(path, request, token);
        assertThat(resp.getStatusCode()).as("PUT %s 应当成功：%s", path, resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String createRace(String adminToken, String name) {
        ResponseEntity<Map> resp = post("/api/races",
                body("raceName", name + "_" + suffix), adminToken);
        assertThat(resp.getStatusCode()).as("建种族应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("raceId").toString();
    }

    private String createProfession(String adminToken, String name) {
        ResponseEntity<Map> resp = post("/api/professions",
                body("professionName", name + "_" + suffix), adminToken);
        assertThat(resp.getStatusCode()).as("建职业应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("professionId").toString();
    }

    private String createTalent(String adminToken, String name,
                                List<Map<String, Object>> effects) {
        ResponseEntity<Map> resp = post("/api/talents", body(
                "talentName", name + "_" + suffix, "talentType", "GENERAL", "talentLevel", 1,
                "effects", effects), adminToken);
        assertThat(resp.getStatusCode()).as("建天赋应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("talentId").toString();
    }

    private String grantTalent(String shopToken, String cardId, String talentId) {
        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/talents",
                body("talentId", talentId), shopToken);
        assertThat(resp.getStatusCode()).as("授予天赋应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterTalentId").toString();
    }

    private void disableTalent(String shopToken, String cardId, String characterTalentId) {
        ResponseEntity<Map> resp = post(
                "/api/characters/" + cardId + "/talents/" + characterTalentId + "/revoke", null, shopToken);
        assertThat(resp.getStatusCode()).as("解除授予天赋应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String createSkill(String adminToken, String name, String skillType,
                               List<Map<String, Object>> effects) {
        Map<String, Object> request = body(
                "skillName", name + "_" + suffix, "skillType", skillType, "skillLevel", 1,
                "effects", effects);
        if ("ACTIVE".equals(skillType)) {
            request.put("costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1)));
        }
        ResponseEntity<Map> resp = post("/api/skills", request, adminToken);
        assertThat(resp.getStatusCode()).as("建技能应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("skillId").toString();
    }

    private String grantSkill(String shopToken, String cardId, String skillId) {
        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/skills",
                body("skillId", skillId), shopToken);
        assertThat(resp.getStatusCode()).as("授予技能应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterSkillId").toString();
    }

    /** 解除授予技能（契约 §94：拆下即解除授予）。 */
    private void revokeSkill(String shopToken, String cardId, String characterSkillId) {
        ResponseEntity<Map> resp = post(
                "/api/characters/" + cardId + "/skills/" + characterSkillId + "/revoke", null, shopToken);
        assertThat(resp.getStatusCode()).as("解除授予技能应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    private String createItem(String adminToken, String name,
                              List<Map<String, Object>> effects) {
        ResponseEntity<Map> resp = post("/api/items", body(
                "itemName", name + "_" + suffix, "itemType", "WEAPON", "volume", 1,
                "effects", effects), adminToken);
        assertThat(resp.getStatusCode()).as("建物品应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("itemId").toString();
    }

    private String addItem(String shopToken, String cardId, String itemId) {
        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/items",
                body("itemId", itemId, "quantity", 1), shopToken);
        assertThat(resp.getStatusCode()).as("加物品应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("characterItemId").toString();
    }

    private void equipItem(String shopToken, String cardId, String characterItemId, String equipSlot) {
        ResponseEntity<Map> resp = post("/api/characters/" + cardId + "/items/" + characterItemId + "/equip",
                body("equipSlot", equipSlot), shopToken);
        assertThat(resp.getStatusCode()).as("装备物品应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private void unequipOk(String shopToken, String cardId, String characterItemId) {
        ResponseEntity<Map> resp = post(
                "/api/characters/" + cardId + "/items/" + characterItemId + "/unequip", null, shopToken);
        assertThat(resp.getStatusCode()).as("卸下物品应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private void removeOk(String shopToken, String cardId, String characterItemId) {
        ResponseEntity<Map> resp = post(
                "/api/characters/" + cardId + "/items/" + characterItemId + "/remove", null, shopToken);
        assertThat(resp.getStatusCode()).as("移除物品应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 先给角色装一个背包（散放非背包物品要求已装备背包，校验第 10 条）。 */
    private void ensureBackpack(String shopToken, String adminToken, String cardId) {
        ResponseEntity<Map> created = post("/api/items", body(
                "itemName", "上限背包_" + suffix, "itemType", "BACKPACK", "volume", 0, "capacity", 100),
                adminToken);
        assertThat(created.getStatusCode()).as("建背包应当成功：%s", created.getBody()).isEqualTo(HttpStatus.OK);
        String rowId = addItem(shopToken, cardId, data(created).get("itemId").toString());
        equipItem(shopToken, cardId, rowId, "BACKPACK");
    }

    /** 角色状态行（临时来源，**不进常驻三路**；直接落库造前置状态）。 */
    private void insertState(String characterId, String attrCode, int modifierValue, String sourceSkillId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_state"
                        + " (state_id, character_id, attr_code, modifier_value, source_type, source_id,"
                        + " remaining_rounds, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, 'SKILL', ?, 3, 'ACTIVE', ?, ?)",
                ("st" + UUID.randomUUID().toString().replace("-", "")).substring(0, 32),
                characterId, attrCode, modifierValue, sourceSkillId, now, now);
    }

    private Map<String, Object> effect(String attrCode, int numValue) {
        return Map.of("attrCode", attrCode, "numValue", numValue);
    }

    /** 读 `T_CHARACTER` 的一个数值列（绕开视图，钉「真的落库」）。 */
    private Integer column(String characterId, String columnName) {
        return jdbc.queryForObject(
                "select " + columnName + " from public.t_character where character_id = ?",
                Integer.class, characterId);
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
}



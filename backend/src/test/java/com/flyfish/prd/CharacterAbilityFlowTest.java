package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 角色卡能力接口的端到端测试（契约 §37.3 / §37.4 / §37.5，批次 30）。
 *
 * 判据主线：
 * - **A** 视图形状 / 授予 / 启停 / 拆装 / 幂等 / `40424` / `40422`·`40423` / `40000` / `40934`；
 * - **B** 装配上限（职业 1 / 0 / 无职业 3 / 库内 null 3）与 `40933`；**已装配幂等**先于上限判定；
 * - **C** 8 端点权限：非卡主 `40302`、卡不存在 `40406`、匿名 `401`、NPC 与玩家卡同一套规则；
 * - **D** 刷新同步矩阵（§37.4）：种族行 / 职业行 / 两者叠加、来源行停用、定义停用、换种族、
 *   MANUAL 行不动、手动禁用不被恢复、已装配不自动拆下、连续刷新幂等、唯一索引兜底。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离：角色卡 / 天赋 / 技能 / 种族 / 职业都是本用例现造的，
 * 断言只针对这些 id（共享库里还有别的类造的数据，不能假设列表只有自己的）。
 */
class CharacterAbilityFlowTest extends AbstractApiTest {

    // ==================== A：视图形状 / 授予 ====================

    /**
     * 空面板的形状与缺省上限：5 个字段一个不能少，无职业时 `skillSlotLimit = 3`、装配数 0。
     * 能区分「漏字段 / 多字段」「无职业被当 0 或 null」。
     */
    @Test
    void emptyPanelHasFrozenShapeAndDefaultLimit() {
        String shop = createShopAndLogin("it_b30_empty_" + suffix);
        String cardId = createNpc(shop, "空能力角色-" + suffix, null, null);

        Map<String, Object> view = abilities(shop, cardId);

        assertThat(view.keySet()).containsExactlyInAnyOrder(
                "characterId", "skillSlotLimit", "equippedSkillCount", "talents", "skills");
        assertThat(view.get("characterId")).isEqualTo(cardId);
        assertThat(view.get("skillSlotLimit")).as("无职业 → 3").isEqualTo(3);
        assertThat(view.get("equippedSkillCount")).isEqualTo(0);
        assertThat(listOf(view, "talents")).isEmpty();
        assertThat(listOf(view, "skills")).isEmpty();
    }

    /**
     * 授予天赋：响应 = 契约 §37.3 的 12 项视图（定义字段摊进来、来源 MANUAL、状态 EFFECTIVE），
     * 且 GET 立刻能看到、DB 来源列真的写了。
     * 能区分「只写行不带定义字段」「来源落成 RACE/PROFESSION」「effects 没批量读回」。
     */
    @Test
    void grantTalentShowsDefinitionFieldsAndManualSource() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_gt_" + suffix);
        String talentId = createTalent(admin, "授予用天赋-" + suffix,
                "力量 +1", List.of(Map.of("attrCode", "STRENGTH", "numValue", 1)));
        String cardId = createNpc(shop, "授予天赋角色-" + suffix, null, null);

        ResponseEntity<Map> granted = grantTalent(shop, cardId, talentId);
        assertThat(granted.getStatusCode()).as("授予天赋应当成功：%s", granted.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> row = data(granted);
        assertThat(row.keySet()).containsExactlyInAnyOrder(
                "characterTalentId", "talentId", "talentName", "talentType", "talentLevel",
                "effectDesc", "effects", "sourceType", "sourceId", "status",
                "createdAt", "updatedAt");
        assertThat(row.get("talentId")).isEqualTo(talentId);
        assertThat(row.get("talentName")).isEqualTo("授予用天赋-" + suffix);
        assertThat(row.get("talentType")).isEqualTo("GENERAL");
        assertThat(row.get("talentLevel")).isEqualTo(1);
        assertThat(row.get("effectDesc")).isEqualTo("力量 +1");
        assertThat(row.get("sourceType")).as("手动授予").isEqualTo("MANUAL");
        assertThat(row.get("sourceId")).as("MANUAL 留空").isNull();
        assertThat(row.get("status")).isEqualTo("EFFECTIVE");
        assertThat(row.get("createdAt")).isNotNull();
        assertThat(row.get("updatedAt")).isNotNull();
        assertThat(effectsOf(row)).containsExactly(Map.of("attrCode", "STRENGTH", "numValue", 1));

        String rowId = row.get("characterTalentId").toString();
        Map<String, Object> view = abilities(shop, cardId);
        assertThat(idsOf(view, "talents", "characterTalentId")).containsExactly(rowId);
        assertThat(idsOf(view, "talents", "talentId")).containsExactly(talentId);

        Map<String, Object> dbRow = talentRow(rowId);
        assertThat(dbRow.get("SOURCE_TYPE")).isEqualTo("MANUAL");
        assertThat(dbRow.get("SOURCE_ID")).isNull();
        assertThat(dbRow.get("STATUS")).isEqualTo("EFFECTIVE");
    }

    /** 授予技能：14 项视图，带消耗两字段，新行 `UNEQUIPPED`、来源 MANUAL。 */
    @Test
    void grantSkillShowsDefinitionAndCostFields() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_gs_" + suffix);
        String skillId = createSkill(admin, "授予用技能-" + suffix);
        String cardId = createNpc(shop, "授予技能角色-" + suffix, null, null);

        ResponseEntity<Map> granted = grantSkill(shop, cardId, skillId);
        assertThat(granted.getStatusCode()).as("授予技能应当成功：%s", granted.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> row = data(granted);
        assertThat(row.keySet()).containsExactlyInAnyOrder(
                "characterSkillId", "skillId", "skillName", "skillType", "skillLevel",
                "effectDesc", "costPointType", "costAmount", "buffDurationRounds", "effects",
                "sourceType", "sourceId", "status", "createdAt", "updatedAt");
        assertThat(row.get("skillId")).isEqualTo(skillId);
        assertThat(row.get("skillName")).isEqualTo("授予用技能-" + suffix);
        assertThat(row.get("skillType")).isEqualTo("ACTIVE");
        assertThat(row.get("skillLevel")).isEqualTo(1);
        assertThat(row.get("costPointType")).isEqualTo("PROFESSION");
        assertThat(row.get("costAmount")).isEqualTo(2);
        assertThat(row.get("sourceType")).isEqualTo("MANUAL");
        assertThat(row.get("sourceId")).isNull();
        assertThat(row.get("status")).as("新技能未装配").isEqualTo("UNEQUIPPED");

        Map<String, Object> dbRow = skillRow(row.get("characterSkillId").toString());
        assertThat(dbRow.get("STATUS")).isEqualTo("UNEQUIPPED");
        assertThat(dbRow.get("SOURCE_TYPE")).isEqualTo("MANUAL");
    }

    // ==================== A：重复授予 ====================

    /**
     * 重复授予天赋 → `40934`，**已失效的行也算已拥有**（唯一索引 `(character_id, talent_id)` 不带状态）。
     * 能区分「判重只查 EFFECTIVE」（停用后再授予会 200，随后撞唯一索引掉 500）。
     */
    @Test
    void duplicateTalentGrantIsRejectedEvenWhenInvalid() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_dupT_" + suffix);
        String talentId = createTalent(admin, "重复天赋-" + suffix, null, null);
        String cardId = createNpc(shop, "重复天赋角色-" + suffix, null, null);

        String rowId = grantTalentRowId(shop, cardId, talentId);
        assertAbilityAlreadyGranted(grantTalent(shop, cardId, talentId));

        // 停用（INVALID）后再授予同一天赋：仍是 40934（行还在、占着唯一索引）
        post("/api/characters/" + cardId + "/talents/" + rowId + "/disable", null, shop);
        assertAbilityAlreadyGranted(grantTalent(shop, cardId, talentId));

        assertThat(talentRowCount(cardId, null)).as("不能插出第二行").isEqualTo(1);
    }

    /** 重复授予技能 → `40934`，**已拆下的行也算已拥有**。 */
    @Test
    void duplicateSkillGrantIsRejectedEvenWhenUnequipped() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_dupS_" + suffix);
        String skillId = createSkill(admin, "重复技能-" + suffix);
        String cardId = createNpc(shop, "重复技能角色-" + suffix, null, null);

        String rowId = grantSkillRowId(shop, cardId, skillId);
        assertAbilityAlreadyGranted(grantSkill(shop, cardId, skillId));
        post("/api/characters/" + cardId + "/skills/" + rowId + "/unequip", null, shop);
        assertAbilityAlreadyGranted(grantSkill(shop, cardId, skillId));

        assertThat(skillRowCount(cardId, null)).isEqualTo(1);
    }

    /** 定义已停用 → 授予 / 装配都是 `40000`（不是 404，也不是照收）。 */
    @Test
    void grantDisabledDefinitionsIsRejected() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_offdef_" + suffix);
        String talentId = createTalent(admin, "停用天赋定义-" + suffix, null, null);
        String skillId = createSkill(admin, "停用技能定义-" + suffix);
        post("/api/talents/" + talentId + "/disable", null, admin);
        post("/api/skills/" + skillId + "/disable", null, admin);
        String cardId = createNpc(shop, "停用定义角色-" + suffix, null, null);

        assertParamInvalid(grantTalent(shop, cardId, talentId));
        assertParamInvalid(grantSkill(shop, cardId, skillId));
        assertThat(talentRowCount(cardId, null)).isZero();
        assertThat(skillRowCount(cardId, null)).isZero();

        // 装配同理：先授一条启用技能，再把定义停用 → 装配 40000
        String enabledSkill = createSkill(admin, "先启用后停用技能-" + suffix);
        String rowId = grantSkillRowId(shop, cardId, enabledSkill);
        post("/api/skills/" + enabledSkill + "/disable", null, admin);
        assertParamInvalid(post("/api/characters/" + cardId + "/skills/" + rowId + "/equip",
                null, shop));
    }

    /**
     * `talentId` / `skillId` 缺失或空白 → `40000`；定义不存在 → 各自的 `40422` / `40423`。
     * 能区分「把不存在定义也报 40000」「空 id 掉进 findById 变 500」「两个 404 码串用」。
     */
    @Test
    void grantMissingOrBlankDefinitionId() {
        String shop = createShopAndLogin("it_b30_missdef_" + suffix);
        String cardId = createNpc(shop, "缺定义角色-" + suffix, null, null);
        String missingTalent = "it_missing_talent_" + suffix;
        String missingSkill = "it_missing_skill_" + suffix;

        assertError(grantTalent(shop, cardId, missingTalent),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND);
        assertError(grantSkill(shop, cardId, missingSkill),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);

        assertParamInvalid(post("/api/characters/" + cardId + "/talents",
                Map.of("talentId", ""), shop));
        assertParamInvalid(post("/api/characters/" + cardId + "/talents",
                new HashMap<>(), shop));
        assertParamInvalid(post("/api/characters/" + cardId + "/skills",
                Map.of("skillId", "   "), shop));
        assertParamInvalid(post("/api/characters/" + cardId + "/skills",
                new HashMap<>(), shop));
    }

    // ==================== A：启停 / 拆装 ====================

    /** 天赋禁用 / 启用幂等：重复调用都 200，状态稳定。 */
    @Test
    void talentEnableDisableIsIdempotent() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_tog_" + suffix);
        String talentId = createTalent(admin, "启停天赋-" + suffix, null, null);
        String cardId = createNpc(shop, "启停天赋角色-" + suffix, null, null);
        String rowId = grantTalentRowId(shop, cardId, talentId);

        assertThat(data(post(talentPath(cardId, rowId, "disable"), null, shop)).get("status"))
                .isEqualTo("INVALID");
        assertThat(data(post(talentPath(cardId, rowId, "disable"), null, shop)).get("status"))
                .as("重复禁用幂等").isEqualTo("INVALID");
        assertThat(data(post(talentPath(cardId, rowId, "enable"), null, shop)).get("status"))
                .isEqualTo("EFFECTIVE");
        assertThat(data(post(talentPath(cardId, rowId, "enable"), null, shop)).get("status"))
                .as("重复启用幂等").isEqualTo("EFFECTIVE");
        assertThat(talentRow(rowId).get("STATUS")).isEqualTo("EFFECTIVE");
    }

    /**
     * 行 id 不存在 / 不属于这张卡 → `40424`（不提供「这个行 id 在别的卡上存在」的探测通道）。
     * 能区分「只按行 id 查、不看角色」（跨卡行会被改掉）。
     */
    @Test
    void talentRowOfAnotherCardOrMissingIs40424() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_t404_" + suffix);
        String talentId = createTalent(admin, "跨卡天赋-" + suffix, null, null);
        String cardA = createNpc(shop, "卡A-" + suffix, null, null);
        String cardB = createNpc(shop, "卡B-" + suffix, null, null);
        String rowOnB = grantTalentRowId(shop, cardB, talentId);

        assertError(post(talentPath(cardA, rowOnB, "disable"), null, shop),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ABILITY_NOT_FOUND);
        assertError(post(talentPath(cardA, rowOnB, "enable"), null, shop),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ABILITY_NOT_FOUND);
        assertError(post(talentPath(cardA, "it_missing_row_" + suffix, "disable"), null, shop),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ABILITY_NOT_FOUND);
        // 跨卡失败不能有副作用：B 卡上那一行仍是 EFFECTIVE
        assertThat(talentRow(rowOnB).get("STATUS")).isEqualTo("EFFECTIVE");
    }

    /** 技能行的 `40424`：未知行 + 跨卡行（装配 / 拆下都一样）。 */
    @Test
    void skillRowUnknownOrForeignIs40424() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_s404_" + suffix);
        String skillId = createSkill(admin, "跨卡技能-" + suffix);
        String cardA = createNpc(shop, "技能卡A-" + suffix, null, null);
        String cardB = createNpc(shop, "技能卡B-" + suffix, null, null);
        String rowOnB = grantSkillRowId(shop, cardB, skillId);

        assertError(post(skillPath(cardA, rowOnB, "equip"), null, shop),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ABILITY_NOT_FOUND);
        assertError(post(skillPath(cardA, rowOnB, "unequip"), null, shop),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ABILITY_NOT_FOUND);
        assertError(post(skillPath(cardA, "it_missing_row_" + suffix, "equip"), null, shop),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_ABILITY_NOT_FOUND);
        assertThat(skillRow(rowOnB).get("STATUS")).isEqualTo("UNEQUIPPED");
    }

    /** 拆下幂等：重复拆下 / 拆下已装配，状态稳定且落库。 */
    @Test
    void unequipSkillIsIdempotent() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_uneq_" + suffix);
        String skillId = createSkill(admin, "拆下技能-" + suffix);
        String cardId = createNpc(shop, "拆下技能角色-" + suffix, null, null);
        String rowId = grantSkillRowId(shop, cardId, skillId);

        assertThat(data(post(skillPath(cardId, rowId, "unequip"), null, shop)).get("status"))
                .as("本来就未装配").isEqualTo("UNEQUIPPED");
        assertThat(data(post(skillPath(cardId, rowId, "unequip"), null, shop)).get("status"))
                .as("重复拆下幂等").isEqualTo("UNEQUIPPED");
        assertThat(data(post(skillPath(cardId, rowId, "equip"), null, shop)).get("status"))
                .isEqualTo("EQUIPPED");
        assertThat(data(post(skillPath(cardId, rowId, "unequip"), null, shop)).get("status"))
                .isEqualTo("UNEQUIPPED");
        assertThat(skillRow(rowId).get("STATUS")).isEqualTo("UNEQUIPPED");
    }

    // ==================== B：装配上限（校验第 52 条）====================

    /**
     * 职业上限 1：装第 1 个 OK，第 2 个 `40933` 且**不落库**；拆下后可再装。
     * 能区分「不数已装配行」「先改状态再判上限（失败也会留下已装配）」。
     */
    @Test
    void skillSlotLimitOneRejectsSecondEquip() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_limit1_" + suffix);
        String professionId = createProfession(admin, "单槽职业-" + suffix, 1);
        String skillA = createSkill(admin, "技能A-" + suffix);
        String skillB = createSkill(admin, "技能B-" + suffix);
        String cardId = createNpc(shop, "单槽角色-" + suffix, null, professionId);
        String rowA = grantSkillRowId(shop, cardId, skillA);
        String rowB = grantSkillRowId(shop, cardId, skillB);

        assertThat(abilities(shop, cardId).get("skillSlotLimit")).isEqualTo(1);
        assertThat(data(post(skillPath(cardId, rowA, "equip"), null, shop)).get("status"))
                .isEqualTo("EQUIPPED");
        assertThat(abilities(shop, cardId).get("equippedSkillCount")).isEqualTo(1);

        assertError(post(skillPath(cardId, rowB, "equip"), null, shop),
                HttpStatus.CONFLICT, ErrorCode.SKILL_SLOT_LIMIT_REACHED);
        assertThat(skillRow(rowB).get("STATUS")).as("超上限不落库").isEqualTo("UNEQUIPPED");
        assertThat(abilities(shop, cardId).get("equippedSkillCount")).isEqualTo(1);

        // 拆下 A 后可以把 B 装上（上限是「同时装配数」，不是终身配额）
        post(skillPath(cardId, rowA, "unequip"), null, shop);
        assertThat(data(post(skillPath(cardId, rowB, "equip"), null, shop)).get("status"))
                .isEqualTo("EQUIPPED");
    }

    /** 职业上限 0 = 不能装配技能：任何装配都 `40933`（不是「0 当没填 → 3」）。 */
    @Test
    void skillSlotLimitZeroBlocksEquip() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_limit0_" + suffix);
        String professionId = createProfession(admin, "零槽职业-" + suffix, 0);
        String skillId = createSkill(admin, "零槽技能-" + suffix);
        String cardId = createNpc(shop, "零槽角色-" + suffix, null, professionId);
        String rowId = grantSkillRowId(shop, cardId, skillId);

        assertThat(abilities(shop, cardId).get("skillSlotLimit")).isEqualTo(0);
        assertError(post(skillPath(cardId, rowId, "equip"), null, shop),
                HttpStatus.CONFLICT, ErrorCode.SKILL_SLOT_LIMIT_REACHED);
        assertThat(skillRow(rowId).get("STATUS")).isEqualTo("UNEQUIPPED");
    }

    /** 无职业 → 上限 3：能装 3 个，第 4 个 `40933`。 */
    @Test
    void noProfessionFallsBackToThreeSlots() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_noprof_" + suffix);
        String cardId = createNpc(shop, "无职业角色-" + suffix, null, null);
        List<String> skillIds = List.of(
                createSkill(admin, "无职业技能1-" + suffix),
                createSkill(admin, "无职业技能2-" + suffix),
                createSkill(admin, "无职业技能3-" + suffix),
                createSkill(admin, "无职业技能4-" + suffix));
        List<String> rowIds = skillIds.stream()
                .map(skillId -> grantSkillRowId(shop, cardId, skillId)).toList();

        assertThat(abilities(shop, cardId).get("skillSlotLimit")).isEqualTo(3);
        for (int i = 0; i < 3; i++) {
            assertThat(data(post(skillPath(cardId, rowIds.get(i), "equip"), null, shop))
                    .get("status")).isEqualTo("EQUIPPED");
        }
        assertError(post(skillPath(cardId, rowIds.get(3), "equip"), null, shop),
                HttpStatus.CONFLICT, ErrorCode.SKILL_SLOT_LIMIT_REACHED);
        assertThat(abilities(shop, cardId).get("equippedSkillCount")).isEqualTo(3);
    }

    /**
     * 职业 `skill_slot_limit` **库内为 NULL 时按 3 读**（契约 §37.3 / §36.2）。
     * 用直接落库的旧职业行构造（接口写不出 null）——能区分「把 null 当 0」。
     */
    @Test
    void professionNullSlotLimitReadsAsThree() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_nullslot_" + suffix);
        String professionId = "it_b30_nullprof_" + suffix;
        jdbc.update("insert into public.t_profession "
                        + "(profession_id, profession_name, status, created_at, updated_at) "
                        + "values (?, ?, 'ENABLED', current_timestamp, current_timestamp)",
                professionId, "空上限旧职业-" + suffix);
        String cardId = createNpc(shop, "空上限角色-" + suffix, null, professionId);
        List<String> rowIds = List.of(
                grantSkillRowId(shop, cardId, createSkill(admin, "空上限技能1-" + suffix)),
                grantSkillRowId(shop, cardId, createSkill(admin, "空上限技能2-" + suffix)),
                grantSkillRowId(shop, cardId, createSkill(admin, "空上限技能3-" + suffix)),
                grantSkillRowId(shop, cardId, createSkill(admin, "空上限技能4-" + suffix)));

        assertThat(abilities(shop, cardId).get("skillSlotLimit")).isEqualTo(3);
        for (int i = 0; i < 3; i++) {
            assertThat(post(skillPath(cardId, rowIds.get(i), "equip"), null, shop).getStatusCode())
                    .isEqualTo(HttpStatus.OK);
        }
        assertError(post(skillPath(cardId, rowIds.get(3), "equip"), null, shop),
                HttpStatus.CONFLICT, ErrorCode.SKILL_SLOT_LIMIT_REACHED);
    }

    /**
     * **已装配幂等先于上限判定**：上限 1、已装着 A 时再装配 A → 200（不是 `40933`）。
     * 能区分「把当前行也数进超限判断」。
     */
    @Test
    void equipAlreadyEquippedIsIdempotentAtLimit() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_idem_" + suffix);
        String professionId = createProfession(admin, "幂等职业-" + suffix, 1);
        String cardId = createNpc(shop, "幂等角色-" + suffix, null, professionId);
        String rowId = grantSkillRowId(shop, cardId, createSkill(admin, "幂等技能-" + suffix));

        assertThat(data(post(skillPath(cardId, rowId, "equip"), null, shop)).get("status"))
                .isEqualTo("EQUIPPED");
        ResponseEntity<Map> again = post(skillPath(cardId, rowId, "equip"), null, shop);
        assertThat(again.getStatusCode()).as("重复装配应当幂等成功：%s", again.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(again).get("status")).isEqualTo("EQUIPPED");
        assertThat(skillRowCount(cardId, "EQUIPPED")).isEqualTo(1);
    }

    // ==================== C：权限 ====================

    /**
     * 非卡主 8 端点全部 `40302`（读者也一样——§37.3 说 8 个端点都用卡主写入口），且无副作用。
     * 能区分「读走 404、写走 403 的两套判法」「漏了某个端点」。
     */
    @Test
    void nonOwnerGets40302OnAllEightEndpoints() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_perm_" + suffix);
        String talentId = createTalent(admin, "权限天赋-" + suffix, null, null);
        String skillId = createSkill(admin, "权限技能-" + suffix);
        String cardId = createNpc(shop, "权限角色-" + suffix, null, null);
        String talentRow = grantTalentRowId(shop, cardId, talentId);
        String skillRow = grantSkillRowId(shop, cardId, skillId);

        String stranger = createUserAndLogin("it_b30_stranger_" + suffix, Roles.PLAYER);

        assertError(get("/api/characters/" + cardId + "/abilities", stranger),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(grantTalent(stranger, cardId, talentId),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post(talentPath(cardId, talentRow, "disable"), null, stranger),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post(talentPath(cardId, talentRow, "enable"), null, stranger),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(grantSkill(stranger, cardId, skillId),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post(skillPath(cardId, skillRow, "equip"), null, stranger),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post(skillPath(cardId, skillRow, "unequip"), null, stranger),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/characters/" + cardId + "/abilities/refresh", null, stranger),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 403 之后无副作用：状态仍是原样、没有多出行
        assertThat(talentRow(talentRow).get("STATUS")).isEqualTo("EFFECTIVE");
        assertThat(skillRow(skillRow).get("STATUS")).isEqualTo("UNEQUIPPED");
        assertThat(talentRowCount(cardId, null)).isEqualTo(1);
        assertThat(skillRowCount(cardId, null)).isEqualTo(1);
    }

    /** 卡不存在 / 类别未知 → 8 端点都是 `40406`（不是 40302，也不是 40424）。 */
    @Test
    void unknownCardGetsCharacterNotFoundOnAllEightEndpoints() {
        String shop = createShopAndLogin("it_b30_nocard_" + suffix);
        String missing = "it_missing_card_" + suffix;
        String row = "it_missing_row_" + suffix;

        assertError(get("/api/characters/" + missing + "/abilities", shop),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertError(grantTalent(shop, missing, "any-talent"),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertError(post(talentPath(missing, row, "disable"), null, shop),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertError(post(talentPath(missing, row, "enable"), null, shop),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertError(grantSkill(shop, missing, "any-skill"),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertError(post(skillPath(missing, row, "equip"), null, shop),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertError(post(skillPath(missing, row, "unequip"), null, shop),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertError(post("/api/characters/" + missing + "/abilities/refresh", null, shop),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
    }

    /** 匿名 → 8 端点全部 `401` / `40100`。 */
    @Test
    void anonymousGetsUnauthorizedOnAllEightEndpoints() {
        String missing = "it_anon_card_" + suffix;
        String row = "it_anon_row_" + suffix;
        List<ResponseEntity<Map>> responses = List.of(
                get("/api/characters/" + missing + "/abilities", null),
                post("/api/characters/" + missing + "/talents", Map.of("talentId", "x"), null),
                post(talentPath(missing, row, "disable"), null, null),
                post(talentPath(missing, row, "enable"), null, null),
                post("/api/characters/" + missing + "/skills", Map.of("skillId", "x"), null),
                post(skillPath(missing, row, "equip"), null, null),
                post(skillPath(missing, row, "unequip"), null, null),
                post("/api/characters/" + missing + "/abilities/refresh", null, null));

        for (ResponseEntity<Map> response : responses) {
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(response.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
        }
    }

    /**
     * NPC 卡与玩家卡的**获得渠道不再相同**（业务规则 §26 R8 / 接口契约 §68.5 末段）：
     * NPC 卡仍由店家从本端点直接授予（内部渠道，免付费）；**玩家卡直接授予 → `40309`**，
     * 玩家卡的能力只能从「技能天赋商城购买 → 我的待授予 → 授予到卡」获得
     * （那条链路由 `AbilityShopFlowTest#grantPutsAbilityOnOwnCard` 覆盖）。
     *
     * 卡主归属判定不变：别人（含原店家 / 原玩家）读别人的卡仍是 `40302`。
     */
    @Test
    void npcCardAllowsDirectGrantButPlayerCardRequiresPurchase() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_kinds_" + suffix);
        String player = createUserAndLogin("it_b30_kplayer_" + suffix, Roles.PLAYER);
        String talentId = createTalent(admin, "双类天赋-" + suffix, null, null);
        String skillId = createSkill(admin, "双类技能-" + suffix);

        String npcCard = createNpc(shop, "双类 NPC-" + suffix, null, null);
        String playerCard = createPlayerCard(player, "双类玩家卡-" + suffix, null, null);

        // NPC 卡：店家内部渠道仍可用（给自家 NPC 配能力不涉及玩家资产）
        assertThat(grantTalentRowId(shop, npcCard, talentId)).isNotBlank();
        assertThat(grantSkillRowId(shop, npcCard, skillId)).isNotBlank();

        // 玩家卡：直接授予被拒 40309（没有获得渠道就不能落行）
        assertError(grantTalent(player, playerCard, talentId),
                HttpStatus.FORBIDDEN, ErrorCode.ABILITY_NOT_OBTAINED);
        assertError(grantSkill(player, playerCard, skillId),
                HttpStatus.FORBIDDEN, ErrorCode.ABILITY_NOT_OBTAINED);
        assertThat(abilities(player, playerCard).get("talents")).as("被拒后卡上不应有天赋行")
                .isEqualTo(List.of());

        // 卡主归属判定不变：店家读玩家卡 / 玩家读 NPC 卡 → 40302
        assertError(get("/api/characters/" + playerCard + "/abilities", shop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(get("/api/characters/" + npcCard + "/abilities", player),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
    }

    // ==================== D：刷新同步矩阵（§37.4）====================

    /**
     * 刷新把种族自带 ∪ 职业自带（定义启用）落成卡上的行：来源类型 / 来源 id / 状态都对。
     * 能区分「只读种族」「source_id 记错（记成能力 id）」「技能被顺手装配」。
     */
    @Test
    void refreshAddsRaceAndProfessionRows() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_ref1_" + suffix);
        String raceTalent = createTalent(admin, "种族天赋-" + suffix, null, null);
        String raceSkill = createSkill(admin, "种族技能-" + suffix);
        String professionTalent = createTalent(admin, "职业天赋-" + suffix, null, null);
        String professionSkill = createSkill(admin, "职业技能-" + suffix);
        String raceId = createRace(admin, "自带种族-" + suffix);
        String professionId = createProfession(admin, "自带职业-" + suffix, 3);
        setRaceAbilities(admin, raceId, List.of(raceTalent), List.of(raceSkill));
        setProfessionAbilities(admin, professionId, List.of(professionTalent),
                List.of(professionSkill));
        String cardId = createNpc(shop, "刷新角色-" + suffix, raceId, professionId);

        Map<String, Object> view = refresh(shop, cardId);

        Map<String, Object> raceTalentRow = rowOfTalent(view, raceTalent);
        assertThat(raceTalentRow.get("sourceType")).isEqualTo("RACE");
        assertThat(raceTalentRow.get("sourceId")).isEqualTo(raceId);
        assertThat(raceTalentRow.get("status")).isEqualTo("EFFECTIVE");
        Map<String, Object> professionTalentRow = rowOfTalent(view, professionTalent);
        assertThat(professionTalentRow.get("sourceType")).isEqualTo("PROFESSION");
        assertThat(professionTalentRow.get("sourceId")).isEqualTo(professionId);
        assertThat(professionTalentRow.get("status")).isEqualTo("EFFECTIVE");

        assertThat(rowOfSkill(view, raceSkill).get("sourceType")).isEqualTo("RACE");
        assertThat(rowOfSkill(view, raceSkill).get("sourceId")).isEqualTo(raceId);
        assertThat(rowOfSkill(view, raceSkill).get("status")).as("新技能不自动装配")
                .isEqualTo("UNEQUIPPED");
        assertThat(rowOfSkill(view, professionSkill).get("sourceType")).isEqualTo("PROFESSION");
        assertThat(rowOfSkill(view, professionSkill).get("sourceId")).isEqualTo(professionId);
        assertThat(view.get("equippedSkillCount")).isEqualTo(0);

        assertThat(talentRowCount(cardId, null)).isEqualTo(2);
        assertThat(skillRowCount(cardId, null)).isEqualTo(2);
    }

    /** 连续刷新幂等：不重复插行、已有行 id 不变。 */
    @Test
    void refreshIsIdempotent() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_ref2_" + suffix);
        String talentId = createTalent(admin, "幂等刷新天赋-" + suffix, null, null);
        String skillId = createSkill(admin, "幂等刷新技能-" + suffix);
        String raceId = createRace(admin, "幂等刷新种族-" + suffix);
        setRaceAbilities(admin, raceId, List.of(talentId), List.of(skillId));
        String cardId = createNpc(shop, "幂等刷新角色-" + suffix, raceId, null);

        Map<String, Object> first = refresh(shop, cardId);
        String talentRowId = idsOf(first, "talents", "characterTalentId").get(0);
        String skillRowId = idsOf(first, "skills", "characterSkillId").get(0);

        Map<String, Object> second = refresh(shop, cardId);
        assertThat(idsOf(second, "talents", "characterTalentId")).containsExactly(talentRowId);
        assertThat(idsOf(second, "skills", "characterSkillId")).containsExactly(skillRowId);
        assertThat(talentRowCount(cardId, null)).isEqualTo(1);
        assertThat(skillRowCount(cardId, null)).isEqualTo(1);
    }

    /**
     * 来源行被停用（种族清单里移除）→ 刷新后天赋失效、技能拆下，**行与来源字段保留**。
     * 能区分「删行」与「把行置失效」。
     */
    @Test
    void refreshInvalidatesWhenSourceAbilityIsRemoved() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_ref3_" + suffix);
        String talentId = createTalent(admin, "来源移除天赋-" + suffix, null, null);
        String skillId = createSkill(admin, "来源移除技能-" + suffix);
        String raceId = createRace(admin, "来源移除种族-" + suffix);
        setRaceAbilities(admin, raceId, List.of(talentId), List.of(skillId));
        String cardId = createNpc(shop, "来源移除角色-" + suffix, raceId, null);

        Map<String, Object> first = refresh(shop, cardId);
        String talentRowId = idsOf(first, "talents", "characterTalentId").get(0);
        String skillRowId = idsOf(first, "skills", "characterSkillId").get(0);
        // 先装配，验证「来源没了会把技能拆下来」
        post(skillPath(cardId, skillRowId, "equip"), null, shop);

        // 管理员清空该种族的自带清单
        setRaceAbilities(admin, raceId, List.of(), List.of());
        Map<String, Object> after = refresh(shop, cardId);

        assertThat(rowOfTalent(after, talentId).get("status")).isEqualTo("INVALID");
        assertThat(rowOfSkill(after, skillId).get("status")).isEqualTo("UNEQUIPPED");
        assertThat(after.get("equippedSkillCount")).isEqualTo(0);
        // 行保留、来源字段保留（§37.4 第 3 条）
        assertThat(talentRowCount(cardId, null)).isEqualTo(1);
        assertThat(skillRowCount(cardId, null)).isEqualTo(1);
        assertThat(talentRow(talentRowId).get("SOURCE_ID")).isEqualTo(raceId);
        assertThat(talentRow(talentRowId).get("SOURCE_TYPE")).isEqualTo("RACE");
    }

    /** 定义被停用 → 刷新后行失效（目标集合的门槛是「定义启用」）。 */
    @Test
    void refreshInvalidatesWhenDefinitionIsDisabled() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_ref4_" + suffix);
        String talentId = createTalent(admin, "定义停用天赋-" + suffix, null, null);
        String skillId = createSkill(admin, "定义停用技能-" + suffix);
        String raceId = createRace(admin, "定义停用种族-" + suffix);
        setRaceAbilities(admin, raceId, List.of(talentId), List.of(skillId));
        String cardId = createNpc(shop, "定义停用角色-" + suffix, raceId, null);
        refresh(shop, cardId);

        post("/api/talents/" + talentId + "/disable", null, admin);
        post("/api/skills/" + skillId + "/disable", null, admin);
        Map<String, Object> after = refresh(shop, cardId);

        assertThat(rowOfTalent(after, talentId).get("status")).isEqualTo("INVALID");
        assertThat(rowOfSkill(after, skillId).get("status")).isEqualTo("UNEQUIPPED");
        assertThat(talentRowCount(cardId, null)).isEqualTo(1);
        assertThat(skillRowCount(cardId, null)).isEqualTo(1);
    }

    /**
     * 刷新**不碰 MANUAL 行**：手动禁用的天赋保持失效、手动装配的技能保持装配、来源不变。
     * 能区分「按状态全量重置」——那会把商家的手动操作抹掉。
     */
    @Test
    void refreshLeavesManualRowsUntouched() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_ref5_" + suffix);
        String cardId = createNpc(shop, "手动行角色-" + suffix, null, null);
        String talentRow = grantTalentRowId(shop, cardId,
                createTalent(admin, "手动行天赋-" + suffix, null, null));
        String skillRow = grantSkillRowId(shop, cardId, createSkill(admin, "手动行技能-" + suffix));
        post(talentPath(cardId, talentRow, "disable"), null, shop);
        post(skillPath(cardId, skillRow, "equip"), null, shop);

        Map<String, Object> view = refresh(shop, cardId);

        assertThat(rowOfTalentById(view, talentRow).get("status")).isEqualTo("INVALID");
        assertThat(rowOfTalentById(view, talentRow).get("sourceType")).isEqualTo("MANUAL");
        assertThat(rowOfSkillById(view, skillRow).get("status")).isEqualTo("EQUIPPED");
        assertThat(rowOfSkillById(view, skillRow).get("sourceType")).isEqualTo("MANUAL");
        assertThat(talentRowCount(cardId, null)).isEqualTo(1);
        assertThat(skillRowCount(cardId, null)).isEqualTo(1);
    }

    /**
     * 刷新**不恢复**手动禁用的自带行、**不自动拆下**已装配的自带技能（§37.4 第 2 条「已有行不动」）。
     * 能区分「刷新把目标集合里的行统一置为默认状态」。
     */
    @Test
    void refreshDoesNotResetExistingAutoSourceState() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_ref6_" + suffix);
        String talentId = createTalent(admin, "不重置天赋-" + suffix, null, null);
        String skillId = createSkill(admin, "不重置技能-" + suffix);
        String raceId = createRace(admin, "不重置种族-" + suffix);
        setRaceAbilities(admin, raceId, List.of(talentId), List.of(skillId));
        String cardId = createNpc(shop, "不重置角色-" + suffix, raceId, null);

        Map<String, Object> first = refresh(shop, cardId);
        String talentRow = idsOf(first, "talents", "characterTalentId").get(0);
        String skillRow = idsOf(first, "skills", "characterSkillId").get(0);
        post(talentPath(cardId, talentRow, "disable"), null, shop);
        post(skillPath(cardId, skillRow, "equip"), null, shop);

        Map<String, Object> second = refresh(shop, cardId);
        assertThat(rowOfTalent(second, talentId).get("status"))
                .as("手动禁用不被刷新恢复").isEqualTo("INVALID");
        assertThat(rowOfSkill(second, skillId).get("status"))
                .as("已装配不被刷新拆下").isEqualTo("EQUIPPED");
    }

    /**
     * 换种族后旧来源失效：旧行 `INVALID` 且来源 id 仍是旧种族，新种族的自带另起新行。
     * 能区分「刷新把旧行删掉落成悬空」与「来源 id 被改写」。
     */
    @Test
    void refreshInvalidatesOldSourceAfterRaceChange() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_ref7_" + suffix);
        String oldTalent = createTalent(admin, "旧种族天赋-" + suffix, null, null);
        String newTalent = createTalent(admin, "新种族天赋-" + suffix, null, null);
        String oldRace = createRace(admin, "旧种族-" + suffix);
        String newRace = createRace(admin, "新种族-" + suffix);
        setRaceAbilities(admin, oldRace, List.of(oldTalent), List.of());
        setRaceAbilities(admin, newRace, List.of(newTalent), List.of());
        String cardId = createNpc(shop, "换种族角色-" + suffix, oldRace, null);

        refresh(shop, cardId);
        String oldRow = rowIdOfTalent(abilities(shop, cardId), oldTalent);

        // 改卡：换种族（PUT 只改非空项）
        ResponseEntity<Map> updated = put("/api/npc-characters/" + cardId,
                Map.of("raceId", newRace), shop);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);

        Map<String, Object> view = refresh(shop, cardId);
        assertThat(rowOfTalentById(view, oldRow).get("status"))
                .as("旧来源不在目标集合 → 失效").isEqualTo("INVALID");
        assertThat(talentRow(oldRow).get("SOURCE_ID")).as("来源字段保留").isEqualTo(oldRace);
        assertThat(rowOfTalent(view, newTalent).get("sourceType")).isEqualTo("RACE");
        assertThat(rowOfTalent(view, newTalent).get("sourceId")).isEqualTo(newRace);
        assertThat(talentRowCount(cardId, null)).as("旧行不删、新行新增").isEqualTo(2);
    }

    /** 种族清单行启用但定义停用 → 刷新**不**建行（目标集合还要求定义 ENABLED）。 */
    @Test
    void refreshSkipsDisabledDefinitionInTargetSet() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_ref8_" + suffix);
        String talentId = createTalent(admin, "目标集停用天赋-" + suffix, null, null);
        String skillId = createSkill(admin, "目标集启用技能-" + suffix);
        String raceId = createRace(admin, "目标集种族-" + suffix);
        setRaceAbilities(admin, raceId, List.of(talentId), List.of(skillId));
        post("/api/talents/" + talentId + "/disable", null, admin);
        String cardId = createNpc(shop, "目标集角色-" + suffix, raceId, null);

        Map<String, Object> view = refresh(shop, cardId);

        assertThat(idsOf(view, "talents", "talentId")).as("停用定义不建行").isEmpty();
        assertThat(idsOf(view, "skills", "skillId")).containsExactly(skillId);
        assertThat(talentRowCount(cardId, null)).isZero();
        assertThat(skillRowCount(cardId, null)).isEqualTo(1);
    }

    /**
     * refresh 与 GET 返回**同一形状、同一内容**（5 字段 + 每行的定义字段 / effects / 来源 / 状态）。
     *
     * ⚠️ 刻意**不做整包 JSON 全等**：refresh 的视图由内存里的实体拼（时间戳保留到纳秒），
     * GET 是重新查库（H2 的 `timestamp` 截到微秒）——同一行的两个时间戳字符串会差几十纳秒。
     * 契约 §37.4 只要求「返回与 GET 同一形状」，把存储精度差当成失败会让这条判据随机变红
     * （首跑实测 `.8925373` vs `.892537`）。所以：**除 `createdAt` / `updatedAt` 外逐字段全等，
     * 时间戳按「同一时刻（差 < 1ms）」比较**——形状与内容该管的仍然全管。
     */
    @Test
    void refreshReturnsSameShapeAsGet() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_ref9_" + suffix);
        String raceId = createRace(admin, "同形种族-" + suffix);
        setRaceAbilities(admin, raceId, List.of(), List.of(createSkill(admin, "同形技能-" + suffix)));
        String cardId = createNpc(shop, "同形角色-" + suffix, raceId, null);

        Map<String, Object> refreshView = refresh(shop, cardId);
        Map<String, Object> getView = abilities(shop, cardId);

        assertThat(refreshView.keySet()).isEqualTo(getView.keySet())
                .containsExactlyInAnyOrder("characterId", "skillSlotLimit", "equippedSkillCount",
                        "talents", "skills");
        assertSamePanelContent(refreshView, getView);
    }

    /** 唯一索引兜底：刷新已有行时，直接插重复行必须被数据库拦下（不靠应用层自觉）。 */
    @Test
    void uniqueIndexBlocksDuplicateAbilityRows() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_uniq_" + suffix);
        String talentId = createTalent(admin, "唯一索引天赋-" + suffix, null, null);
        String skillId = createSkill(admin, "唯一索引技能-" + suffix);
        String raceId = createRace(admin, "唯一索引种族-" + suffix);
        setRaceAbilities(admin, raceId, List.of(talentId), List.of(skillId));
        String cardId = createNpc(shop, "唯一索引角色-" + suffix, raceId, null);
        refresh(shop, cardId);

        assertThatThrownBy(() -> jdbc.update(
                "insert into public.t_character_talent "
                        + "(character_talent_id, character_id, talent_id, status) "
                        + "values (?, ?, ?, 'EFFECTIVE')",
                "it_b30_dup_t_" + suffix, cardId, talentId))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(
                "insert into public.t_character_skill "
                        + "(character_skill_id, character_id, skill_id, status) "
                        + "values (?, ?, ?, 'UNEQUIPPED')",
                "it_b30_dup_s_" + suffix, cardId, skillId))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(talentRowCount(cardId, null)).isEqualTo(1);
        assertThat(skillRowCount(cardId, null)).isEqualTo(1);
    }

    /** 行按 `created_at` 升序（不是主键 / 插入顺序）。 */
    @Test
    void rowsAreSortedByCreatedAtAsc() {
        String admin = adminToken();
        String shop = createShopAndLogin("it_b30_sort_" + suffix);
        String olderTalent = createTalent(admin, "早建天赋-" + suffix, null, null);
        String newerTalent = createTalent(admin, "晚建天赋-" + suffix, null, null);
        String cardId = createNpc(shop, "排序角色-" + suffix, null, null);

        // 直接落两行：created_at 明确一前一后（UUID 主键顺序与时间无关，能区分"按主键排"）
        insertTalentRow("it_b30_sort_newer_" + suffix, cardId, newerTalent,
                Timestamp.valueOf(LocalDateTime.of(2026, 1, 2, 0, 0)));
        insertTalentRow("it_b30_sort_older_" + suffix, cardId, olderTalent,
                Timestamp.valueOf(LocalDateTime.of(2026, 1, 1, 0, 0)));

        Map<String, Object> view = abilities(shop, cardId);
        assertThat(idsOf(view, "talents", "talentId"))
                .as("按 createdAt 升序").containsExactly(olderTalent, newerTalent);
    }

    // ==================== 辅助 ====================

    private String adminToken() {
        return createUserAndLogin("it_b30_admin_" + suffix, Roles.ADMIN);
    }

    private String createRace(String admin, String raceName) {
        ResponseEntity<Map> resp = post("/api/races", Map.of("raceName", raceName), admin);
        assertThat(resp.getStatusCode()).as("建种族应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("raceId").toString();
    }

    private String createProfession(String admin, String professionName, Integer skillSlotLimit) {
        Map<String, Object> body = new HashMap<>();
        body.put("professionName", professionName);
        if (skillSlotLimit != null) {
            body.put("skillSlotLimit", skillSlotLimit);
        }
        ResponseEntity<Map> resp = post("/api/professions", body, admin);
        assertThat(resp.getStatusCode()).as("建职业应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("professionId").toString();
    }

    /** 建一条天赋定义（通用 / 1 级，可选效果说明与效果），返回 talentId。 */
    private String createTalent(String admin, String name, String effectDesc,
                                List<Map<String, Object>> effects) {
        Map<String, Object> body = new HashMap<>();
        body.put("talentName", name);
        body.put("talentType", "GENERAL");
        body.put("talentLevel", 1);
        if (effectDesc != null) {
            body.put("effectDesc", effectDesc);
        }
        if (effects != null) {
            body.put("effects", effects);
        }
        ResponseEntity<Map> resp = post("/api/talents", body, admin);
        assertThat(resp.getStatusCode()).as("建天赋应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("talentId").toString();
    }

    /** 建一条技能定义（主动 / 1 级 / 消耗 2 职业点），返回 skillId。 */
    private String createSkill(String admin, String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("skillName", name);
        body.put("skillType", "ACTIVE");
        body.put("skillLevel", 1);
        body.put("costPointType", "PROFESSION");
        body.put("costAmount", 2);
        ResponseEntity<Map> resp = post("/api/skills", body, admin);
        assertThat(resp.getStatusCode()).as("建技能应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("skillId").toString();
    }

    private void setRaceAbilities(String admin, String raceId, List<String> talentIds,
                                  List<String> skillIds) {
        ResponseEntity<Map> resp = put("/api/races/" + raceId + "/abilities",
                abilitiesBody(talentIds, skillIds), admin);
        assertThat(resp.getStatusCode()).as("设置种族自带应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    private void setProfessionAbilities(String admin, String professionId, List<String> talentIds,
                                        List<String> skillIds) {
        ResponseEntity<Map> resp = put("/api/professions/" + professionId + "/abilities",
                abilitiesBody(talentIds, skillIds), admin);
        assertThat(resp.getStatusCode()).as("设置职业自带应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
    }

    private Map<String, Object> abilitiesBody(List<String> talentIds, List<String> skillIds) {
        Map<String, Object> body = new HashMap<>();
        body.put("talentIds", talentIds);
        body.put("skillIds", skillIds);
        return body;
    }

    private String createNpc(String token, String name, String raceId, String professionId) {
        Map<String, Object> body = new HashMap<>();
        body.put("characterName", name);
        body.put("gender", "M");
        // 批次 63 起 raceId 必填；调用方没指定就用夹具种族（真实存在，否则 404）
        body.put("raceId", raceId != null ? raceId : fixtureRaceId());
        if (professionId != null) {
            body.put("professionId", professionId);
        }
        ResponseEntity<Map> resp = post("/api/npc-characters", body, token);
        assertThat(resp.getStatusCode()).as("建 NPC 应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    private String createPlayerCard(String token, String name, String raceId, String professionId) {
        Map<String, Object> body = new HashMap<>();
        body.put("characterName", name);
        body.put("gender", "M");
        // 批次 63 起 raceId 必填；调用方没指定就用夹具种族（真实存在，否则 404）
        body.put("raceId", raceId != null ? raceId : fixtureRaceId());
        if (professionId != null) {
            body.put("professionId", professionId);
        }
        ResponseEntity<Map> resp = post("/api/characters", body, token);
        assertThat(resp.getStatusCode()).as("建玩家卡应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("characterId").toString();
    }

    private ResponseEntity<Map> grantTalent(String token, String characterId, String talentId) {
        return post("/api/characters/" + characterId + "/talents",
                Map.of("talentId", talentId), token);
    }

    private ResponseEntity<Map> grantSkill(String token, String characterId, String skillId) {
        return post("/api/characters/" + characterId + "/skills",
                Map.of("skillId", skillId), token);
    }

    private String grantTalentRowId(String token, String characterId, String talentId) {
        ResponseEntity<Map> resp = grantTalent(token, characterId, talentId);
        assertThat(resp.getStatusCode()).as("授予天赋应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("characterTalentId").toString();
    }

    private String grantSkillRowId(String token, String characterId, String skillId) {
        ResponseEntity<Map> resp = grantSkill(token, characterId, skillId);
        assertThat(resp.getStatusCode()).as("授予技能应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("characterSkillId").toString();
    }

    private Map<String, Object> abilities(String token, String characterId) {
        ResponseEntity<Map> resp = get("/api/characters/" + characterId + "/abilities", token);
        assertThat(resp.getStatusCode()).as("读能力面板应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private Map<String, Object> refresh(String token, String characterId) {
        ResponseEntity<Map> resp = post(
                "/api/characters/" + characterId + "/abilities/refresh", null, token);
        assertThat(resp.getStatusCode()).as("刷新同步应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private String talentPath(String characterId, String characterTalentId, String action) {
        return "/api/characters/" + characterId + "/talents/" + characterTalentId + "/" + action;
    }

    private String skillPath(String characterId, String characterSkillId, String action) {
        return "/api/characters/" + characterId + "/skills/" + characterSkillId + "/" + action;
    }

    // ---------- 响应结构 ----------

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOf(Map<String, Object> view, String field) {
        Object value = view.get(field);
        assertThat(value).as("视图应带 %s 数组", field).isInstanceOf(List.class);
        return (List<Map<String, Object>>) value;
    }

    private List<String> idsOf(Map<String, Object> view, String field, String idField) {
        return listOf(view, field).stream().map(row -> row.get(idField).toString()).toList();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> effectsOf(Map<String, Object> row) {
        Object effects = row.get("effects");
        assertThat(effects).as("行视图应带 effects").isInstanceOf(List.class);
        return (List<Map<String, Object>>) effects;
    }

    /**
     * 面板内容相等：除两个时间戳外逐字段全等，时间戳按「同一时刻（差 < 1ms）」比较。
     *
     * 用于 refresh 与 GET 的对照：两者读的是同一份库，但 refresh 的视图由内存实体拼
     * （纳秒精度）、GET 重新查库（H2 截到微秒）——只在这一处放过存储精度差，其余字段不许差。
     */
    private void assertSamePanelContent(Map<String, Object> actual, Map<String, Object> expected) {
        assertThat(actual.get("characterId")).as("characterId").isEqualTo(expected.get("characterId"));
        assertThat(actual.get("skillSlotLimit")).as("skillSlotLimit")
                .isEqualTo(expected.get("skillSlotLimit"));
        assertThat(actual.get("equippedSkillCount")).as("equippedSkillCount")
                .isEqualTo(expected.get("equippedSkillCount"));
        assertSameRows("talents", actual, expected);
        assertSameRows("skills", actual, expected);
    }

    private void assertSameRows(String field, Map<String, Object> actual,
                                Map<String, Object> expected) {
        List<Map<String, Object>> actualRows = listOf(actual, field);
        List<Map<String, Object>> expectedRows = listOf(expected, field);
        assertThat(actualRows).as("%s 行数", field).hasSameSizeAs(expectedRows);
        for (int i = 0; i < expectedRows.size(); i++) {
            Map<String, Object> actualRow = actualRows.get(i);
            Map<String, Object> expectedRow = expectedRows.get(i);
            String label = field + "[" + i + "]";
            assertThat(actualRow.keySet()).as("%s 字段集合", label).isEqualTo(expectedRow.keySet());
            for (String key : expectedRow.keySet()) {
                if (isTimestampField(key)) {
                    assertSameInstant(label + "." + key, actualRow.get(key), expectedRow.get(key));
                } else {
                    assertThat(actualRow.get(key)).as("%s.%s", label, key)
                            .isEqualTo(expectedRow.get(key));
                }
            }
        }
    }

    /** 行视图的两个审计时间字段：唯一允许「同一时刻但字符串不等」的字段。 */
    private static boolean isTimestampField(String key) {
        return "createdAt".equals(key) || "updatedAt".equals(key);
    }

    /** 两个 ISO 时间串表示同一时刻（容忍 H2 `timestamp` 微秒截断造成的 < 1ms 差）。 */
    private void assertSameInstant(String label, Object actual, Object expected) {
        assertThat(actual).as("%s 应有时值", label).isNotNull();
        assertThat(expected).as("%s 应有时值", label).isNotNull();
        long diffNanos = Math.abs(Duration.between(
                LocalDateTime.parse(actual.toString()),
                LocalDateTime.parse(expected.toString())).toNanos());
        assertThat(diffNanos).as("%s 应是同一时刻（允许 < 1ms 的存储精度差）", label)
                .isLessThanOrEqualTo(Duration.ofMillis(1).toNanos());
    }

    private Map<String, Object> rowOfTalent(Map<String, Object> view, String talentId) {
        return listOf(view, "talents").stream()
                .filter(row -> talentId.equals(row.get("talentId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("面板里没有天赋 " + talentId));
    }

    private Map<String, Object> rowOfSkill(Map<String, Object> view, String skillId) {
        return listOf(view, "skills").stream()
                .filter(row -> skillId.equals(row.get("skillId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("面板里没有技能 " + skillId));
    }

    private Map<String, Object> rowOfTalentById(Map<String, Object> view, String characterTalentId) {
        return listOf(view, "talents").stream()
                .filter(row -> characterTalentId.equals(row.get("characterTalentId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("面板里没有天赋行 " + characterTalentId));
    }

    private Map<String, Object> rowOfSkillById(Map<String, Object> view, String characterSkillId) {
        return listOf(view, "skills").stream()
                .filter(row -> characterSkillId.equals(row.get("characterSkillId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("面板里没有技能行 " + characterSkillId));
    }

    private String rowIdOfTalent(Map<String, Object> view, String talentId) {
        return rowOfTalent(view, talentId).get("characterTalentId").toString();
    }

    // ---------- 落库断言 ----------

    private Map<String, Object> talentRow(String characterTalentId) {
        return jdbc.queryForMap("select talent_id, source_type, source_id, status "
                + "from public.t_character_talent where character_talent_id = ?", characterTalentId);
    }

    private Map<String, Object> skillRow(String characterSkillId) {
        return jdbc.queryForMap("select skill_id, source_type, source_id, status "
                + "from public.t_character_skill where character_skill_id = ?", characterSkillId);
    }

    private int talentRowCount(String characterId, String status) {
        if (status == null) {
            return jdbc.queryForObject(
                    "select count(*) from public.t_character_talent where character_id = ?",
                    Integer.class, characterId);
        }
        return jdbc.queryForObject("select count(*) from public.t_character_talent "
                + "where character_id = ? and status = ?", Integer.class, characterId, status);
    }

    private int skillRowCount(String characterId, String status) {
        if (status == null) {
            return jdbc.queryForObject(
                    "select count(*) from public.t_character_skill where character_id = ?",
                    Integer.class, characterId);
        }
        return jdbc.queryForObject("select count(*) from public.t_character_skill "
                + "where character_id = ? and status = ?", Integer.class, characterId, status);
    }

    /** 直接落一行天赋（只用于「按 createdAt 排序」用例；来源 MANUAL、状态生效）。 */
    private void insertTalentRow(String id, String characterId, String talentId,
                                 Timestamp createdAt) {
        jdbc.update("insert into public.t_character_talent "
                        + "(character_talent_id, character_id, talent_id, source_type, source_id,"
                        + " status, created_at, updated_at) "
                        + "values (?, ?, ?, 'MANUAL', null, 'EFFECTIVE', ?, ?)",
                id, characterId, talentId, createdAt, createdAt);
    }

    // ---------- 错误断言 ----------

    private void assertAbilityAlreadyGranted(ResponseEntity<Map> resp) {
        assertError(resp, HttpStatus.CONFLICT, ErrorCode.ABILITY_ALREADY_GRANTED);
    }

    private void assertParamInvalid(ResponseEntity<Map> resp) {
        assertError(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody())
                .isEqualTo(code.code());
    }
}

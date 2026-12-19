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
 * 批次 84（D105，契约 §81 / 业务规则 §37）：**手动升级 + 属性点加点**的端到端测试。
 *
 * # 每个用例保护哪一条口径
 *
 * | 用例 | 口径 |
 * |---|---|
 * | 经验到账不再升级 | §81.1：经验只累加、等级不变、`levelsGained` 恒 0、不重算上限、不发属性点 |
 * | 手动升级（玩家卡） | §81.1：等级 +1、每级 +5 未分配点、`attrCap = 等级 × 10`、三项上限重算、当前值不动 |
 * | 连点连升 | §81.1：一次点击每条轨 +1、经验不扣减、属性点可累积 |
 * | 经验不足 `40958` | §81.3：两轨都不可升 → `40958`，一个字段都不写 |
 * | 职业轨独立升级、不发点 | §81.1：职业轨按曲线门槛 +1、职业轨升级不发属性点、两轨互不否决 |
 * | 无职业三项 null | §81.3 回执形状 |
 * | NPC：经验落副本、手动升级只改副本 | §81.1 写入真源（应用层校验第 87 条） |
 * | NPC：加点只改副本 | 同上 |
 * | 玩家卡：加点写实际卡 | 同上；玩家卡没有副本行 |
 * | 加点正常路径 | §81.1：属性 += 增量、点数 -= 合计、三项上限重算（当前值不动） |
 * | 点数不足 `40959` | §81.3，整笔回滚 |
 * | 超上限 `40000` | 业务规则 §19.3（Lead 裁定：不新增 40960） |
 * | 增量非法 `40000` | §81.3：0 / 负 / 非整数 / 空 body / 全空 |
 * | 数值未初始化 `40000` | §81.1：建卡不给数值的卡不能加点 |
 * | 权限 | §81.3：店家可操作本战役全部角色；玩家只能操作自己的卡；别的店家 `40302` |
 * | `/board` 11 字段 | §81.4：NPC 读副本、玩家卡读实际卡；`roleLevelUpAvailable` 随经验变化 |
 * | 操作日志 | §81.3：`CHAR_LEVEL_UP` / `CHAR_ATTR_ALLOCATE` 各一行、`detail` 字段齐全 |
 *
 * # 夹具纪律
 *
 * 建卡 / 拉卡 / 补经验 / 升级 / 加点全部走**真实接口**（NPC 镜像只在「放进战役」那一步产生，
 * 所以 NPC 用例必须用真实加卡接口造副本行）。只有职业曲线行没有维护端点之外的造数入口——
 * 本类直接落库（与 `LevelUpFlowTest` / `ProfessionCurveFlowTest` 同一做法）。
 */
class CharacterGrowthFlowTest extends AbstractApiTest {

    private static final int ATTR_POINTS_PER_LEVEL = 5;

    // ==================== 经验到账：不再自动升级（§81.1） ====================

    /**
     * 玩家卡补 300 经验：等级仍 1、`levelsGained = 0`、经验 300，且**不发放属性点、不重算上限**
     * （旧口径「经验到账即自动升级」已由批次 84 废止）。
     */
    @Test
    void experienceAwardOnlyAccumulatesAndDoesNotLevelUp() {
        World world = newWorld();
        PlayerActor actor = addPlayerCard(world, "累积经验玩家");

        Map<String, Object> awarded = awardExp(world, actor.campaignCharacterId(), 300);

        assertThat(awarded.get("expAwarded")).isEqualTo(300);
        assertThat(awarded.get("expNow")).isEqualTo(300);
        assertThat(awarded.get("levelAfter")).as("经验到账不再升级").isEqualTo(1);
        assertThat(awarded.get("levelsGained")).isEqualTo(0);
        assertThat(awarded.get("professionLevelAfter")).as("无职业").isNull();
        assertThat(awarded.get("professionLevelsGained")).as("无职业").isNull();

        assertThat(characterColumn(actor.characterId(), "exp")).isEqualTo(300);
        assertThat(characterColumn(actor.characterId(), "level")).isEqualTo(1);
        assertThat(characterColumn(actor.characterId(), "attr_point")).as("到账不发属性点（建卡结转 10 − 已分配 10 = 0，批次 107）").isEqualTo(0);
        assertThat(characterColumn(actor.characterId(), "max_stamina_point")).as("到账不重算上限").isEqualTo(4);
    }

    // ==================== 手动升级：玩家卡（§81.1） ====================

    /**
     * 补 300 经验后点一次升级：等级 2、经验仍 300、属性点 5、`attrCap = 20`；
     * 体力上限重算（2×2 + 敏捷 2 = 6）、**当前体力不变**（仍 4）。
     */
    @Test
    void manualLevelUpPlayerCardLevelsUpGrantsPointsAndRecomputesCaps() {
        World world = newWorld();
        PlayerActor actor = addPlayerCard(world, "手动升级玩家");
        awardExp(world, actor.campaignCharacterId(), 300);

        Map<String, Object> result = data(levelUp(actor.token(), world.campaignId(), actor.campaignCharacterId()));

        assertThat(result.get("level")).isEqualTo(2);
        assertThat(result.get("levelBefore")).isEqualTo(1);
        assertThat(result.get("levelAfter")).isEqualTo(2);
        assertThat(result.get("levelsGained")).isEqualTo(1);
        assertThat(result.get("professionLevelBefore")).as("无职业三项 null").isNull();
        assertThat(result.get("professionLevelAfter")).isNull();
        assertThat(result.get("professionLevelsGained")).isNull();
        assertThat(result.get("exp")).as("升级不扣经验").isEqualTo(300);
        assertThat(result.get("attrPointBefore")).isEqualTo(0);
        assertThat(result.get("attrPointAfter")).isEqualTo(ATTR_POINTS_PER_LEVEL);
        assertThat(result.get("attrCap")).as("等级 2 → 上限 20").isEqualTo(20);
        // 批次 96 契约 §89：升级按新公式重算两列上限（等级项 +1）；当前值仍不动
        assertThat(result.get("maxHealthPoint")).as("max_health = 体质 2×10 + 等级 2").isEqualTo(22);
        assertThat(result.get("maxSpiritPoint")).as("max_spirit = 精神 2×10 + 等级 2").isEqualTo(22);
        assertThat(result.get("maxStaminaPoint")).as("max_stamina = 2×2 + 敏捷 2").isEqualTo(6);
        @SuppressWarnings("unchecked")
        Map<String, Object> attrsAfter = (Map<String, Object>) result.get("attrsAfter");
        assertThat(attrsAfter.get("strength")).as("升级不涨属性").isEqualTo(3);

        assertThat(characterColumn(actor.characterId(), "level")).isEqualTo(2);
        assertThat(characterColumn(actor.characterId(), "exp")).isEqualTo(300);
        assertThat(characterColumn(actor.characterId(), "attr_point")).isEqualTo(5);
        assertThat(characterColumn(actor.characterId(), "max_stamina_point")).isEqualTo(6);
        assertThat(characterColumn(actor.characterId(), "stamina_point")).as("当前值一律不动").isEqualTo(4);
        assertThat(characterColumn(actor.characterId(), "health_point")).as("当前生命不变（仍是建卡时的 21）").isEqualTo(21);
        assertThat(characterColumn(actor.characterId(), "max_health_point")).as("上限按新公式重算").isEqualTo(22);
    }

    /** 可连点：第二次点击从 2 升 3（累计门槛 300）、属性点 5 → 10、经验仍是 300；第三次 → `40958`。 */
    @Test
    void consecutiveLevelUpsAccumulatePointsWithoutDeductingExperience() {
        World world = newWorld();
        PlayerActor actor = addPlayerCard(world, "连点升级玩家");
        awardExp(world, actor.campaignCharacterId(), 300);
        data(levelUp(actor.token(), world.campaignId(), actor.campaignCharacterId()));

        Map<String, Object> second = data(levelUp(actor.token(), world.campaignId(), actor.campaignCharacterId()));

        assertThat(second.get("levelBefore")).isEqualTo(2);
        assertThat(second.get("levelAfter")).isEqualTo(3);
        assertThat(second.get("levelsGained")).isEqualTo(1);
        assertThat(second.get("exp")).as("经验不扣减").isEqualTo(300);
        assertThat(second.get("attrPointBefore")).isEqualTo(5);
        assertThat(second.get("attrPointAfter")).isEqualTo(10);
        assertThat(characterColumn(actor.characterId(), "max_stamina_point"))
                .as("等级 3 → 3×2 + 2").isEqualTo(8);

        // 第三次：经验 300 < 升到 4 级的累计门槛 600 → 40958，一个字段都不写
        assertCode(levelUp(actor.token(), world.campaignId(), actor.campaignCharacterId()),
                HttpStatus.CONFLICT, ErrorCode.LEVEL_UP_NOT_AVAILABLE);
        assertThat(characterColumn(actor.characterId(), "level")).isEqualTo(3);
        assertThat(characterColumn(actor.characterId(), "attr_point")).isEqualTo(10);
    }

    /** 经验不足：`40958`，等级 / 经验 / 属性点 / 上限一个字段都不写。 */
    @Test
    void levelUpWithoutEnoughExperienceIsRejectedAndWritesNothing() {
        World world = newWorld();
        PlayerActor actor = addPlayerCard(world, "经验不足玩家");

        assertCode(levelUp(actor.token(), world.campaignId(), actor.campaignCharacterId()),
                HttpStatus.CONFLICT, ErrorCode.LEVEL_UP_NOT_AVAILABLE);

        assertThat(characterColumn(actor.characterId(), "level")).isEqualTo(1);
        assertThat(characterColumn(actor.characterId(), "exp")).as("null 也没被写成 0").isNull();
        assertThat(characterColumn(actor.characterId(), "attr_point")).as("建卡结转 10 − 已分配 10 = 0（批次 107）").isEqualTo(0);
        assertThat(characterColumn(actor.characterId(), "max_stamina_point")).isEqualTo(4);
        assertThat(characterColumn(actor.characterId(), "stamina_point")).isEqualTo(4);
    }

    // ==================== 职业轨（§81.1） ====================

    /**
     * 职业轨独立升级：曲线 1 级 50 点。
     * ① 经验 60：角色轨门槛 100 未到、职业轨门槛 50 已到 → 只升职业等级（1 → 2），**职业轨不发点**；
     * ② 另起一张经验 100 的卡 → 两轨各 +1（等级 2 / 职业 2），只有角色轨发 5 点。
     */
    @Test
    void professionTrackLevelsUpIndependentlyWithoutGrantingAttributePoints() {
        World world = newWorld();
        String professionId = newProfession("成长职业");
        curveRow(professionId, 1, 50);

        String npc = newNpcCard(world.token(), "职业轨NPC", professionId);
        String cc = addNpcCardOk(world.token(), world.campaignId(), npc);
        awardExp(world, cc, 60);
        Map<String, Object> onlyProfession = data(levelUp(world.token(), world.campaignId(), cc));

        assertThat(onlyProfession.get("levelBefore")).isEqualTo(1);
        assertThat(onlyProfession.get("levelAfter")).as("角色轨门槛 100 未到").isEqualTo(1);
        assertThat(onlyProfession.get("levelsGained")).isEqualTo(0);
        // 批次 95 / §88.2：职业等级 NULL 按 0 读，所以第一次职业轨升级是 0 → 1
        assertThat(onlyProfession.get("professionLevelBefore")).isEqualTo(0);
        assertThat(onlyProfession.get("professionLevelAfter")).isEqualTo(1);
        assertThat(onlyProfession.get("professionLevelsGained")).isEqualTo(1);
        assertThat(onlyProfession.get("attrPointBefore")).isEqualTo(0);
        assertThat(onlyProfession.get("attrPointAfter")).as("职业轨升级不发点").isEqualTo(0);
        assertThat(snapshotColumn(cc, "attr_point")).as("镜像复制建卡结转值 0（批次 107）").isEqualTo(0);
        assertThat(snapshotColumn(cc, "profession_level")).isEqualTo(1);
        assertThat(snapshotColumn(cc, "level")).isEqualTo(1);

        // 两轨都达标：经验 100 → 一次点击各 +1
        String npc2 = newNpcCard(world.token(), "两轨NPC", professionId);
        String cc2 = addNpcCardOk(world.token(), world.campaignId(), npc2);
        awardExp(world, cc2, 100);
        Map<String, Object> both = data(levelUp(world.token(), world.campaignId(), cc2));
        assertThat(both.get("levelAfter")).isEqualTo(2);
        assertThat(both.get("professionLevelAfter")).as("职业等级 0 → 1").isEqualTo(1);
        assertThat(both.get("attrPointAfter")).as("只有角色轨发点").isEqualTo(5);
    }

    /** 无职业：回执职业三项 null、职业经验 null；角色轨照升并发放 5 点。 */
    @Test
    void noProfessionCardLevelsRoleTrackWithNullProfessionFields() {
        World world = newWorld();
        PlayerActor actor = addPlayerCard(world, "无职业玩家");
        awardExp(world, actor.campaignCharacterId(), 100);

        Map<String, Object> result = data(levelUp(actor.token(), world.campaignId(), actor.campaignCharacterId()));

        assertThat(result.get("levelAfter")).isEqualTo(2);
        assertThat(result.get("professionLevelBefore")).isNull();
        assertThat(result.get("professionLevelAfter")).isNull();
        assertThat(result.get("professionLevelsGained")).isNull();
        assertThat(result.get("professionExp")).isNull();
        assertThat(result.get("attrPointAfter")).isEqualTo(5);
    }

    // ==================== 写入真源：NPC 副本 / 玩家实际卡（§81.1 第 87 条） ====================

    /**
     * NPC：经验落副本、等级不变；点升级只改副本等级，**实际 NPC 卡一字不动**；
     * 属性点也只加在副本行。
     */
    @Test
    void npcExperienceAndLevelUpWriteSnapshotOnly() {
        World world = newWorld();
        String npc = newNpcCard(world.token(), "镜像升级NPC", null);
        String cc = addNpcCardOk(world.token(), world.campaignId(), npc);

        awardExp(world, cc, 300);
        assertThat(snapshotColumn(cc, "exp")).as("经验落副本").isEqualTo(300);
        assertThat(snapshotColumn(cc, "level")).as("到账不升级").isEqualTo(1);
        assertThat(characterColumn(npc, "exp")).as("实际卡经验不动").isNull();
        assertThat(characterColumn(npc, "level")).isEqualTo(1);

        Map<String, Object> result = data(levelUp(world.token(), world.campaignId(), cc));

        assertThat(result.get("levelAfter")).isEqualTo(2);
        assertThat(result.get("attrPointAfter")).isEqualTo(5);
        assertThat(snapshotColumn(cc, "level")).as("副本等级 +1").isEqualTo(2);
        assertThat(snapshotColumn(cc, "attr_point")).as("属性点落副本").isEqualTo(5);
        assertThat(snapshotColumn(cc, "max_stamina")).as("副本上限重算 = 2×2 + 2").isEqualTo(6);
        assertThat(characterColumn(npc, "level")).as("实际卡等级仍 1").isEqualTo(1);
        assertThat(characterColumn(npc, "attr_point")).as("实际卡只有建卡结转的 0 点（批次 107）").isEqualTo(0);
        assertThat(characterColumn(npc, "exp")).isNull();
    }

    /** NPC 加点：副本五项属性与 `attr_point` 变、三项上限重算（当前值不动）；实际卡不变。 */
    @Test
    void npcAttributeAllocationWritesSnapshotOnly() {
        World world = newWorld();
        String npc = newNpcCard(world.token(), "镜像加点NPC", null);
        String cc = addNpcCardOk(world.token(), world.campaignId(), npc);
        awardExp(world, cc, 300);
        data(levelUp(world.token(), world.campaignId(), cc));   // 副本 2 级 + 5 点

        data(allocate(world.token(), world.campaignId(), cc,
                body("strength", 2, "constitution", 1)));

        assertThat(snapshotColumn(cc, "strength")).as("力量 3 + 2").isEqualTo(5);
        assertThat(snapshotColumn(cc, "constitution")).as("体质 2 + 1").isEqualTo(3);
        assertThat(snapshotColumn(cc, "attr_point")).as("5 − 3").isEqualTo(2);
        assertThat(snapshotColumn(cc, "max_health")).as("生命上限 = 新体质 3×10 + 等级 2").isEqualTo(32);
        assertThat(snapshotColumn(cc, "health")).as("当前生命不变（镜像时的 21）").isEqualTo(21);
        assertThat(characterColumn(npc, "strength")).as("实际卡力量不变").isEqualTo(3);
        assertThat(characterColumn(npc, "constitution")).isEqualTo(2);
        assertThat(characterColumn(npc, "attr_point")).as("实际卡仍只有建卡结转的 0 点（批次 107）").isEqualTo(0);
    }

    /** 玩家卡加点：写实际卡；玩家卡没有副本行（镜像语义）。 */
    @Test
    void playerAttributeAllocationWritesActualCard() {
        World world = newWorld();
        PlayerActor actor = addPlayerCard(world, "加点玩家");
        awardExp(world, actor.campaignCharacterId(), 100);
        data(levelUp(actor.token(), world.campaignId(), actor.campaignCharacterId()));   // 2 级 + 5 点

        data(allocate(actor.token(), world.campaignId(), actor.campaignCharacterId(),
                body("strength", 2, "agility", 1)));

        assertThat(characterColumn(actor.characterId(), "strength")).as("力量 3 + 2").isEqualTo(5);
        assertThat(characterColumn(actor.characterId(), "agility")).as("敏捷 2 + 1").isEqualTo(3);
        assertThat(characterColumn(actor.characterId(), "attr_point")).as("5 − 3").isEqualTo(2);
        assertThat(characterColumn(actor.characterId(), "max_stamina_point")).as("2×2 + 3").isEqualTo(7);
        assertThat(characterColumn(actor.characterId(), "stamina_point")).as("当前体力不变").isEqualTo(4);
        assertThat(rowCount("t_campaign_character_snapshot", "campaign_character_id",
                actor.campaignCharacterId())).as("玩家卡没有副本行").isEqualTo(0);
    }

    /** 加点正常路径：三项上限按新属性重算、当前值一律不动、属性点按合计扣减。 */
    @Test
    void attributeAllocationRecomputesCapsAndKeepsCurrentValues() {
        World world = newWorld();
        PlayerActor actor = addPlayerCard(world, "上限联动玩家");
        awardExp(world, actor.campaignCharacterId(), 100);
        data(levelUp(actor.token(), world.campaignId(), actor.campaignCharacterId()));

        // 5 点全用：体质 +3 / 精神 +1 / 敏捷 +1
        Map<String, Object> result = data(allocate(actor.token(), world.campaignId(),
                actor.campaignCharacterId(), body("constitution", 3, "spirit", 1, "agility", 1)));

        assertThat(result.get("attrPointBefore")).isEqualTo(5);
        assertThat(result.get("attrPointAfter")).isEqualTo(0);
        assertThat(result.get("maxHealthPoint")).as("max_health = 体质 (2+3)×10 + 等级 2").isEqualTo(52);
        assertThat(result.get("maxSpiritPoint")).as("max_spirit = 精神 (2+1)×10 + 等级 2").isEqualTo(32);
        assertThat(result.get("maxStaminaPoint")).as("2×2 + 敏捷 3").isEqualTo(7);
        assertThat(characterColumn(actor.characterId(), "health_point")).as("当前生命不变").isEqualTo(21);
        assertThat(characterColumn(actor.characterId(), "spirit_point")).isEqualTo(21);
        assertThat(characterColumn(actor.characterId(), "stamina_point")).isEqualTo(4);
    }

    // ==================== 负控：点数不足 / 超上限 / 增量非法 / 未初始化 ====================

    /** 点数不足 `40959`：整笔回滚，五项属性与 `attr_point` 都不变。 */
    @Test
    void attributeAllocationRejectsInsufficientPointsAndRollsBack() {
        World world = newWorld();
        PlayerActor actor = addPlayerCard(world, "点数不足玩家");

        assertCode(allocate(actor.token(), world.campaignId(), actor.campaignCharacterId(),
                        body("strength", 1)),
                HttpStatus.CONFLICT, ErrorCode.ATTRIBUTE_POINT_NOT_ENOUGH);

        assertThat(characterColumn(actor.characterId(), "strength")).isEqualTo(3);
        assertThat(characterColumn(actor.characterId(), "attr_point")).as("点数没被扣成负数（建卡结转值 0 原样）").isEqualTo(0);
        assertThat(characterColumn(actor.characterId(), "max_health_point"))
                .as("建卡 2×10 + 等级 1（加点被拒 → 不重算）").isEqualTo(21);
    }

    /**
     * 加后超上限 → **`40000`**（业务规则 §19.3：「任何写基础属性的入口超限一律 40000、不新增错误码」；
     * 批次 84 Lead 口径微调，不建 40960）。
     *
     * 夹具：等级 1、力量 9（建卡属性合计 10 → 9/1/0/0/0），上限 10；力量 +2 = 11 > 10。
     * 属性点此时是 0——**上限先于点数判定**（契约 §2.3 校验顺序），所以这里证明的是上限拦截本身。
     */
    @Test
    void attributeAllocationRejectsOverCapWithParamInvalid() {
        World world = newWorld();
        PlayerActor actor = addPlayerCardWithAttrs(world, "超上限玩家", 9, 1, 0, 0, 0);

        ResponseEntity<Map> resp = allocate(actor.token(), world.campaignId(),
                actor.campaignCharacterId(), body("strength", 2));

        assertCode(resp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(resp.getBody().get("message")))
                .as("message 点名「属性超过上限（等级 × 10）」").contains("属性超过上限（等级 × 10");
        assertThat(characterColumn(actor.characterId(), "strength")).as("一个字段都不写").isEqualTo(9);
        assertThat(characterColumn(actor.characterId(), "attr_point")).as("建卡结转 10 − 已分配 10 = 0（批次 107）").isEqualTo(0);
    }

    /** 增量非法（空 body / 全空 / 0 / 负 / 非整数 / 超整型）→ `40000`，一个字段都不写。 */
    @Test
    void attributeAllocationRejectsInvalidDeltas() {
        World world = newWorld();
        PlayerActor actor = addPlayerCard(world, "非法增量玩家");
        awardExp(world, actor.campaignCharacterId(), 100);
        data(levelUp(actor.token(), world.campaignId(), actor.campaignCharacterId()));   // 有 5 点可花

        assertCode(allocate(actor.token(), world.campaignId(), actor.campaignCharacterId(), null),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(allocate(actor.token(), world.campaignId(), actor.campaignCharacterId(), Map.of()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(allocate(actor.token(), world.campaignId(), actor.campaignCharacterId(),
                        body("strength", 0)),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(allocate(actor.token(), world.campaignId(), actor.campaignCharacterId(),
                        body("strength", -1)),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(allocate(actor.token(), world.campaignId(), actor.campaignCharacterId(),
                        body("strength", 1.5)),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(allocate(actor.token(), world.campaignId(), actor.campaignCharacterId(),
                        body("strength", "abc")),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(allocate(actor.token(), world.campaignId(), actor.campaignCharacterId(),
                        body("strength", 2147483648L)),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        assertThat(characterColumn(actor.characterId(), "strength")).isEqualTo(3);
        assertThat(characterColumn(actor.characterId(), "attr_point")).as("5 点一分没动").isEqualTo(5);
    }

    /** 五项属性未初始化（建卡不给数值）→ `40000`（「该角色卡没有数值，不能加点」）。 */
    @Test
    void attributeAllocationRejectsUninitializedCard() {
        World world = newWorld();
        PlayerActor actor = addPlayerCardWithoutNumbers(world, "无数值玩家");

        ResponseEntity<Map> playerResp = allocate(actor.token(), world.campaignId(),
                actor.campaignCharacterId(), body("strength", 1));
        assertCode(playerResp, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(String.valueOf(playerResp.getBody().get("message"))).contains("没有数值");

        String npc = newNpcWithoutNumbers(world.token(), "无数值NPC");
        String npcCc = addNpcCardOk(world.token(), world.campaignId(), npc);
        assertCode(allocate(world.token(), world.campaignId(), npcCc, body("strength", 1)),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    // ==================== 权限（§81.3） ====================

    /**
     * 店家可操作本战役全部角色（NPC + 玩家卡）；玩家只能操作自己的卡。
     * 玩家操作别人的卡 → `40411`；别的店家 → `40302`；角色行不属于该战役 → `40414`；战役不存在 → `40411`。
     */
    @Test
    void levelUpAndAllocationPermissions() {
        World world = newWorld();
        String player1Token = createUserAndLogin("it_b84_perm_p1_" + suffix, Roles.PLAYER);
        String player2Token = createUserAndLogin("it_b84_perm_p2_" + suffix, Roles.PLAYER);
        addMemberOk(world.token(), world.campaignId(), player1Token);
        addMemberOk(world.token(), world.campaignId(), player2Token);

        String player1Card = newPlayerCard(player1Token, "权限玩家一");
        // 用户 2026-12-19：玩家不能自助放卡，由店家拉卡
        String player1Cc = addCardOk(world.token(), world.campaignId(), player1Card);
        String player2Card = newPlayerCard(player2Token, "权限玩家二");
        String player2Cc = addCardOk(world.token(), world.campaignId(), player2Card);
        String npc = newNpcCard(world.token(), "权限NPC", null);
        String npcCc = addNpcCardOk(world.token(), world.campaignId(), npc);

        awardExp(world, player1Cc, 100);
        awardExp(world, player2Cc, 100);
        awardExp(world, npcCc, 100);

        // 店家：NPC 能升；**玩家卡不能**（批次 126 / 契约 §119：成长归卡主，店家只能查看）
        assertThat(levelUp(world.token(), world.campaignId(), npcCc).getStatusCode())
                .as("店家可操作本战役 NPC").isEqualTo(HttpStatus.OK);
        assertCode(levelUp(world.token(), world.campaignId(), player1Cc),
                HttpStatus.CONFLICT, ErrorCode.PLAYER_CARD_GROWTH_OWNER_ONLY);
        assertCode(allocate(world.token(), world.campaignId(), player1Cc, body("strength", 1)),
                HttpStatus.CONFLICT, ErrorCode.PLAYER_CARD_GROWTH_OWNER_ONLY);
        // 玩家卡主本人仍可升级（既有口径不变）
        assertThat(levelUp(player1Token, world.campaignId(), player1Cc).getStatusCode())
                .as("玩家卡主可升级自己的卡").isEqualTo(HttpStatus.OK);

        // 玩家操作自己的卡：给玩家一张第二张玩家卡（同战役会落 INACTIVE，但权限只看卡主）
        String player1OwnCard = newPlayerCard(player1Token, "权限玩家一的自留卡");
        // 用户 2026-12-19：玩家不能自助放卡，由店家拉卡
        String player1OwnCc = addCardOk(world.token(), world.campaignId(), player1OwnCard);
        awardExp(world, player1OwnCc, 100);
        assertThat(levelUp(player1Token, world.campaignId(), player1OwnCc).getStatusCode())
                .as("玩家操作自己的卡").isEqualTo(HttpStatus.OK);
        assertThat(allocate(player1Token, world.campaignId(), player1OwnCc, body("strength", 1))
                .getStatusCode()).as("玩家给自己的卡加点").isEqualTo(HttpStatus.OK);

        // 玩家操作别人的卡 → 40411（契约 §81.3：其余 → 40411）
        assertCode(levelUp(player1Token, world.campaignId(), player2Cc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);

        // 别的店家（不是本战役店家）→ 40302
        String otherShop = createShopAndLogin("it_b84_perm_shop_" + suffix);
        assertCode(levelUp(otherShop, world.campaignId(), npcCc),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 角色行不属于该战役 → 40414
        World otherWorld = newWorld();
        assertCode(levelUp(world.token(), otherWorld.campaignId(), npcCc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);

        // 战役不存在 → 40411
        assertCode(levelUp(world.token(), "no_such_campaign_" + suffix, npcCc),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
    }

    // ==================== /board 11 个新字段（§81.4） ====================

    /**
     * `/board` 的成长字段全部取**战役生效值**：NPC 读副本（改实际卡不变）、玩家卡读实际卡；
     * `attrCap` / `expToNextLevel` / `attrPoint` / `professionExpToNextLevel` 按批次 95 / §88.2 读出按 0
     * （`maxMindPoint` 批次 96 / §89.3 起改为公式值；批次 105 起 = floor(等级 / 10)，归桌面侧测试覆盖）；
     * `roleLevelUpAvailable` 随经验变化。
     */
    @Test
    void boardExposesGrowthFieldsFromEffectiveCard() {
        World world = newWorld();
        String npc = newNpcCard(world.token(), "桌面成长NPC", null);
        String npcCc = addNpcCardOk(world.token(), world.campaignId(), npc);
        PlayerActor actor = addPlayerCard(world, "桌面成长玩家");

        Map<String, Object> npcBefore = boardCharacter(world.token(), world.campaignId(), npcCc);
        assertThat(npcBefore.get("strength")).as("五项基础属性").isEqualTo(3);
        assertThat(npcBefore.get("constitution")).isEqualTo(2);
        assertThat(npcBefore.get("spirit")).isEqualTo(2);
        assertThat(npcBefore.get("agility")).isEqualTo(2);
        assertThat(npcBefore.get("charm")).isEqualTo(1);
        assertThat(npcBefore.get("attrPoint")).as("还没发过点 → 0（§88.2）").isEqualTo(0);
        assertThat(npcBefore.get("attrCap")).as("等级 1 × 10").isEqualTo(10);
        assertThat(npcBefore.get("expToNextLevel")).as("100 × 等级 1").isEqualTo(100);
        assertThat(npcBefore.get("professionExpToNextLevel")).as("无职业 → 0（§88.2）").isEqualTo(0);
        assertThat(npcBefore.get("roleLevelUpAvailable")).as("经验不足 → 不可升").isEqualTo(false);
        assertThat(npcBefore.get("professionLevelUpAvailable")).as("无职业 → 不可升").isEqualTo(false);

        // 镜像建成后再改实际 NPC 卡：/board 的成长字段仍读副本（镜像语义）
        jdbc.update("update public.t_character set strength = 7 where character_id = ?", npc);
        assertThat(boardCharacter(world.token(), world.campaignId(), npcCc).get("strength"))
                .as("NPC 读副本").isEqualTo(3);

        // 经验到账 → roleLevelUpAvailable 跟着变
        awardExp(world, npcCc, 300);
        assertThat(boardCharacter(world.token(), world.campaignId(), npcCc).get("roleLevelUpAvailable"))
                .as("经验够门槛才可升").isEqualTo(true);

        // 手动升级 → 等级 / 上限 / 属性点立刻跟着变
        data(levelUp(world.token(), world.campaignId(), npcCc));
        Map<String, Object> npcAfter = boardCharacter(world.token(), world.campaignId(), npcCc);
        assertThat(npcAfter.get("level")).isEqualTo(2);
        assertThat(npcAfter.get("attrPoint")).isEqualTo(5);
        assertThat(npcAfter.get("attrCap")).as("2 × 10").isEqualTo(20);
        assertThat(npcAfter.get("expToNextLevel")).as("100 × 2").isEqualTo(200);

        // 玩家卡：读实际卡（不是副本），补 50 经验仍不可升
        awardExp(world, actor.campaignCharacterId(), 50);
        Map<String, Object> playerView = boardCharacter(world.token(), world.campaignId(),
                actor.campaignCharacterId());
        assertThat(playerView.get("roleLevelUpAvailable")).as("50 < 100").isEqualTo(false);
        assertThat(playerView.get("level")).isEqualTo(1);
        assertThat(playerView.get("attrCap")).isEqualTo(10);
        // 改实际卡 → 玩家卡的 /board 成长字段立刻体现（无镜像）
        jdbc.update("update public.t_character set spirit = 4 where character_id = ?", actor.characterId());
        assertThat(boardCharacter(world.token(), world.campaignId(), actor.campaignCharacterId()).get("spirit"))
                .as("玩家卡读实际卡").isEqualTo(4);
    }

    // ==================== 操作日志（§81.3） ====================

    /** 升级 / 加点各写一行操作日志：`target_type` / `target_id` / `detail` 前后值齐全。 */
    @Test
    void levelUpAndAllocationWriteOperationLogs() {
        World world = newWorld();
        PlayerActor actor = addPlayerCard(world, "日志玩家");
        awardExp(world, actor.campaignCharacterId(), 100);
        data(levelUp(actor.token(), world.campaignId(), actor.campaignCharacterId()));
        data(allocate(actor.token(), world.campaignId(), actor.campaignCharacterId(), body("strength", 1)));

        List<LogRow> levelUpLogs = logsOf("CHAR_LEVEL_UP", actor.campaignCharacterId());
        assertThat(levelUpLogs).as("升级一行日志").hasSize(1);
        assertThat(levelUpLogs.get(0).targetType()).isEqualTo("CAMPAIGN_CHARACTER");
        assertThat(levelUpLogs.get(0).detail())
                .contains("\"characterId\":\"" + actor.characterId() + "\"")
                .contains("\"roleLevelBefore\":1")
                .contains("\"roleLevelAfter\":2")
                .contains("\"roleLevelsGained\":1")
                .contains("\"attrPointBefore\":0")
                .contains("\"attrPointAfter\":5")
                .contains("\"professionLevelBefore\":null")
                .contains("\"professionLevelsGained\":null");

        List<LogRow> allocateLogs = logsOf("CHAR_ATTR_ALLOCATE", actor.campaignCharacterId());
        assertThat(allocateLogs).as("加点一行日志").hasSize(1);
        assertThat(allocateLogs.get(0).targetType()).isEqualTo("CAMPAIGN_CHARACTER");
        assertThat(allocateLogs.get(0).detail())
                .contains("\"strengthBefore\":3")
                .contains("\"strengthAfter\":4")
                .contains("\"constitutionBefore\":2")
                .contains("\"constitutionAfter\":2")
                .contains("\"attrPointBefore\":5")
                .contains("\"attrPointAfter\":4");
    }

    // ==================== 夹具 ====================

    private record World(String token, String campaignId, String scenarioId) {
    }

    /** 一个玩家账号 + 他的玩家卡（卡主是玩家自己）+ 该卡在本战役的战役角色行。 */
    private record PlayerActor(String token, String characterId, String campaignCharacterId) {
    }

    private World newWorld() {
        String token = createShopAndLogin("it_b84_shop_" + suffix + "_"
                + UUID.randomUUID().toString().substring(0, 6));
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "成长剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "成长书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "成长团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        return new World(token, campaignId, scenarioId);
    }

    /** 玩家卡默认五项属性 3/2/2/2/1（合计自由分配 10 点）。 */
    private PlayerActor addPlayerCard(World world, String name) {
        return newPlayerInCampaign(world, name, defaultNumbers());
    }

    private PlayerActor addPlayerCardWithAttrs(World world, String name,
                                               int strength, int constitution, int spirit,
                                               int agility, int charm) {
        return newPlayerInCampaign(world, name, body(
                "strength", strength, "constitution", constitution, "spirit", spirit,
                "agility", agility, "charm", charm));
    }

    private PlayerActor addPlayerCardWithoutNumbers(World world, String name) {
        return newPlayerInCampaign(world, name, body());
    }

    /** 默认五项属性（合计 = 自由分配 10 点；夹具种族没有 `T_RACE_ATTR` 行 → 种族值按 0 读）。 */
    private Map<String, Object> defaultNumbers() {
        return body("strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1);
    }

    private PlayerActor newPlayerInCampaign(World world, String name, Map<String, Object> numbers) {
        String playerToken = createUserAndLogin(
                "it_b84_pl_" + suffix + "_" + UUID.randomUUID().toString().substring(0, 6), Roles.PLAYER);
        addMemberOk(world.token(), world.campaignId(), playerToken);
        String characterId = newPlayerCard(playerToken, name, numbers);
        // 用户 2026-12-19：玩家不能自助放卡，由店家拉卡
        String cc = addCardOk(world.token(), world.campaignId(), characterId);
        return new PlayerActor(playerToken, characterId, cc);
    }

    /** 用玩家自己的令牌建卡（等级服务端固定 1；数值可选）。 */
    private String newPlayerCard(String playerToken, String name) {
        return newPlayerCard(playerToken, name, defaultNumbers());
    }

    private String newPlayerCard(String playerToken, String name, Map<String, Object> numbers) {
        Map<String, Object> request = body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId());
        request.putAll(numbers);
        String characterId = data(post("/api/characters", request, playerToken))
                .get("characterId").toString();
        post("/api/characters/" + characterId + "/enable", null, playerToken);
        return characterId;
    }

    /** NPC：可带职业；五项属性 3/2/2/2/1、等级 1（与玩家卡同一套数值）。 */
    private String newNpcCard(String shopToken, String name, String professionId) {
        String characterId = data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "professionId", professionId,
                "level", 1,
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1),
                shopToken)).get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, shopToken);
        return characterId;
    }

    /** NPC 建卡不给数值（五项属性 / 经验 / 属性点全 NULL）——加点应 `40000`。 */
    private String newNpcWithoutNumbers(String shopToken, String name) {
        String characterId = data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()),
                shopToken)).get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, shopToken);
        return characterId;
    }

    /** 职业定义走真实接口；曲线行没有维护端点之外的造数入口 → 直接落库（夹具）。 */
    private String newProfession(String name) {
        String admin = createUserAndLogin("it_b84_admin_" + suffix, Roles.ADMIN);
        return data(post("/api/professions", body("professionName", name + "_" + suffix), admin))
                .get("professionId").toString();
    }

    private void curveRow(String professionId, int level, int requiredExp) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_profession_level_exp"
                        + " (profession_level_exp_id, profession_id, profession_level, required_exp,"
                        + " status, created_at, updated_at) values (?, ?, ?, ?, 'ENABLED', ?, ?)",
                newId("ple"), professionId, level, requiredExp, now, now);
    }

    private void addMemberOk(String shopToken, String campaignId, String playerToken) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/members",
                body("userId", userIdOf(playerToken)), shopToken);
        assertThat(resp.getStatusCode()).as("拉人应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String addCardOk(String token, String campaignId, String characterId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/characters",
                body("characterId", characterId), token);
        assertThat(resp.getStatusCode()).as("加卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignCharacterId").toString();
    }

    private String addNpcCardOk(String shopToken, String campaignId, String characterId) {
        return addCardOk(shopToken, campaignId, characterId);
    }

    private Map<String, Object> awardExp(World world, String campaignCharacterId, int amount) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId()
                + "/characters/" + campaignCharacterId + "/exp",
                body("amount", amount, "reason", "批次84成长测试"), world.token());
        assertThat(resp.getStatusCode()).as("补经验应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> levelUp(String token, String campaignId, String campaignCharacterId) {
        return post("/api/campaigns/" + campaignId + "/characters/" + campaignCharacterId + "/level-up",
                null, token);
    }

    private ResponseEntity<Map> allocate(String token, String campaignId, String campaignCharacterId,
                                         Map<String, Object> deltas) {
        return post("/api/campaigns/" + campaignId + "/characters/" + campaignCharacterId + "/attributes",
                deltas, token);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> boardCharacter(String token, String campaignId, String campaignCharacterId) {
        Map<String, Object> board = data(get("/api/campaigns/" + campaignId + "/board", token));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) board.get("characters");
        return rows.stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow();
    }

    private record LogRow(String targetType, String targetId, String detail) {
    }

    private List<LogRow> logsOf(String actionType, String targetId) {
        return jdbc.query(
                "select target_type, target_id, detail from public.t_operation_log"
                        + " where action_type = ? and target_id = ?",
                (rs, rowNum) -> new LogRow(
                        rs.getString("target_type"), rs.getString("target_id"), rs.getString("detail")),
                actionType, targetId);
    }

    private Integer characterColumn(String characterId, String column) {
        return jdbc.queryForObject("select " + column + " from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer snapshotColumn(String campaignCharacterId, String column) {
        return jdbc.queryForObject("select " + column
                        + " from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, campaignCharacterId);
    }

    private int rowCount(String table, String column, Object value) {
        return jdbc.queryForObject("select count(*) from public." + table + " where " + column + " = ?",
                Integer.class, value);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }

    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).isNotNull();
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
}

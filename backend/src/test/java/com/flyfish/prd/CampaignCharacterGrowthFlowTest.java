package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 角色成长（契约 §81 / 业务规则 §37）：被删掉的 {@code LevelUpFlowTest} 中**仍存在**的规则。
 *
 * <p>批次 84 改口径：经验到账**只累加、不自动升级**；升级只能走
 * {@code POST /api/campaigns/{id}/characters/{ccid}/level-up}（手动），加点走
 * {@code .../attributes}；角色轨升级发 5 点未分配属性点，属性上限 = 等级 × 10。
 *
 * <p>本类用直插战役角色卡（无镜像）→ 读写都落实际卡，断言可以直接读 {@code T_CHARACTER}。
 */
class CampaignCharacterGrowthFlowTest extends AbstractCampaignActionTest {

    @Test
    @DisplayName("经验到账只累加、不自动升级：99 + 1 = 100 后等级仍 1、levelsGained 0（契约 §81.1）")
    void expAwardAccumulatesWithoutAutoLevelUp() {
        World world = newWorld();
        String card = newNpcWithNumbers(world.token(), "经验卡");
        String cc = campaignCharacter(world, card);
        assertThat(charInt(card, "attr_point")).as("建卡 10 点额度 − 已分配 10 = 0").isZero();

        Map<String, Object> first = dataOk(post(expPath(world, cc), body("amount", 99), world.token()));
        assertThat(first.get("expAwarded")).isEqualTo(99);
        assertThat(first.get("expNow")).isEqualTo(99);
        assertThat(first.get("levelAfter")).as("到账不升级").isEqualTo(1);
        assertThat(first.get("levelsGained")).isEqualTo(0);

        Map<String, Object> second = dataOk(post(expPath(world, cc), body("amount", 1), world.token()));
        assertThat(second.get("expNow")).isEqualTo(100);
        assertThat(second.get("levelAfter")).as("100 经验也不自动升级").isEqualTo(1);
        assertThat(second.get("levelsGained")).isEqualTo(0);
        assertThat(charInt(card, "exp")).isEqualTo(100);
        assertThat(charInt(card, "level")).as("等级一个字段都不写").isEqualTo(1);
    }

    @Test
    @DisplayName("手动升级：经验达 100 后点一次才到 2 级，发 5 点属性点且不扣经验（契约 §81.1）")
    void manualLevelUpIsTheOnlyWayToLevelUp() {
        World world = newWorld();
        String card = newNpcWithNumbers(world.token(), "手动升级卡");
        String cc = campaignCharacter(world, card);
        data(post(expPath(world, cc), body("amount", 100), world.token()));
        assertThat(charInt(card, "level")).as("到账后仍 1 级").isEqualTo(1);

        Map<String, Object> view = dataOk(post("/api/campaigns/" + world.campaignId()
                + "/characters/" + cc + "/level-up", null, world.token()));

        assertThat(view.get("levelBefore")).isEqualTo(1);
        assertThat(view.get("levelAfter")).isEqualTo(2);
        assertThat(view.get("levelsGained")).isEqualTo(1);
        assertThat(view.get("attrPointBefore")).isEqualTo(0);
        assertThat(view.get("attrPointAfter")).as("角色轨升级发 5 点").isEqualTo(5);
        assertThat(view.get("attrCap")).as("属性上限 = 2 × 10").isEqualTo(20);
        assertThat(charInt(card, "level")).isEqualTo(2);
        assertThat(charInt(card, "exp")).as("升级不扣经验").isEqualTo(100);
        assertThat(charInt(card, "attr_point")).isEqualTo(5);
        assertThat(charInt(card, "max_stamina_point")).as("上限 = 等级 2 × 2 + 敏捷 2 = 6").isEqualTo(6);
    }

    @Test
    @DisplayName("加点：点数扣减、属性上限 等级×10、点数不足 40959、超上限 40000（契约 §81.3）")
    void allocateAttributesRespectsCapAndPoints() {
        World world = newWorld();
        String card = newNpcWithNumbers(world.token(), "加点卡");
        String cc = campaignCharacter(world, card);
        data(post(expPath(world, cc), body("amount", 100), world.token()));
        data(post("/api/campaigns/" + world.campaignId() + "/characters/" + cc + "/level-up",
                null, world.token()));
        assertThat(charInt(card, "attr_point")).isEqualTo(5);

        Map<String, Object> allocated = dataOk(post(attributesPath(world, cc),
                body("strength", 1), world.token()));
        assertThat(allocated.get("attrPointBefore")).isEqualTo(5);
        assertThat(allocated.get("attrPointAfter")).as("5 − 1").isEqualTo(4);
        assertThat(charInt(card, "strength")).as("3 + 1").isEqualTo(4);
        assertThat(charInt(card, "attr_point")).isEqualTo(4);

        // 超「等级 × 10 = 20」→ 40000（先判上限，再判点数）
        assertCode(post(attributesPath(world, cc), body("strength", 100), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(charInt(card, "strength")).as("被拒不写").isEqualTo(4);

        // 点数不足：敏捷 2 + 5 = 7 ≤ 20，但本次合计 5 > 剩余 4 → 40959
        assertCode(post(attributesPath(world, cc), body("agility", 5), world.token()),
                HttpStatus.CONFLICT, ErrorCode.ATTRIBUTE_POINT_NOT_ENOUGH);
        assertThat(charInt(card, "agility")).isEqualTo(2);
        assertThat(charInt(card, "attr_point")).isEqualTo(4);
    }

    @Test
    @DisplayName("经验不足时手动升级 → 40958，一个字段都不写（契约 §81.3）")
    void levelUpRejectedWhenExpInsufficient() {
        World world = newWorld();
        String card = newNpcWithNumbers(world.token(), "经验不足卡");
        String cc = campaignCharacter(world, card);
        data(post(expPath(world, cc), body("amount", 50), world.token()));

        assertCode(post("/api/campaigns/" + world.campaignId() + "/characters/" + cc + "/level-up",
                        null, world.token()),
                HttpStatus.CONFLICT, ErrorCode.LEVEL_UP_NOT_AVAILABLE);
        assertThat(charInt(card, "level")).isEqualTo(1);
        assertThat(charInt(card, "attr_point")).isZero();
    }

    // ---------- 夹具 ----------

    /** 建卡接口收数值：等级 1 + 五属性（3/2/2/2/1 合计 10 点自由额度，无种族值）。 */
    private String newNpcWithNumbers(String token, String label) {
        Map<String, Object> numbers = new LinkedHashMap<>();
        numbers.put("level", 1);
        numbers.put("strength", 3);
        numbers.put("constitution", 2);
        numbers.put("spirit", 2);
        numbers.put("agility", 2);
        numbers.put("charm", 1);
        return newNpc(token, label, numbers);
    }

    private String expPath(World world, String campaignCharacterId) {
        return "/api/campaigns/" + world.campaignId() + "/characters/" + campaignCharacterId + "/exp";
    }

    private String attributesPath(World world, String campaignCharacterId) {
        return "/api/campaigns/" + world.campaignId() + "/characters/" + campaignCharacterId + "/attributes";
    }

    /** 便捷：读响应 data（带成功断言）。 */
    private Map<String, Object> dataOk(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).as("响应应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }
}

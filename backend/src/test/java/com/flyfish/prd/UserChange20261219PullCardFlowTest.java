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
 * 用户 2026-12-19 第 5 条：**玩家不可自助放卡进战役，只允许店家拉卡**。
 *
 * <p>覆盖：玩家直调加卡 40300；店家拉在团成员的玩家卡成功（第二张按校验 19 降级已停用）；
 * 店家不能拉非在团成员的玩家卡；店家不能拉别人名下的 NPC 卡。
 */
class UserChange20261219PullCardFlowTest extends AbstractCampaignActionTest {

    @Test
    void playerCannotAddCardButShopCanPullCards() {
        World world = newWorld();
        String playerToken = createUserAndLogin("it_u1219_pl_" + suffix, Roles.PLAYER);
        addMember(world, userIdOf(playerToken));
        String first = newPlayerCard(playerToken, "店家拉的第一张");
        String second = newPlayerCard(playerToken, "店家拉的第二张");
        String path = "/api/campaigns/" + world.campaignId() + "/characters";

        // 玩家自助放卡 → 403 / 40300
        assertCode(post(path, body("characterId", first), playerToken),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);

        // 店家拉第一张 → 在用
        ResponseEntity<Map> pulledFirst = post(path, body("characterId", first), world.token());
        assertThat(pulledFirst.getStatusCode()).as("店家拉卡应当成功：%s", pulledFirst.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(pulledFirst).get("status")).as("第一张玩家卡在用").isEqualTo(ACTIVE);

        // 店家拉第二张 → 校验 19 降级已停用（不报错、只降级）
        ResponseEntity<Map> pulledSecond = post(path, body("characterId", second), world.token());
        assertThat(pulledSecond.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(pulledSecond).get("status")).isEqualTo("INACTIVE");

        // 玩家「我的角色卡（本战役）」只读口仍能看到店家拉进来的两张
        List<Map<String, Object>> mine = dataList(get(path + "/mine", playerToken));
        assertThat(mine).extracting(row -> row.get("characterId")).containsExactlyInAnyOrder(first, second);
    }

    @Test
    void shopCannotPullPlayerCardOfNonMember() {
        World world = newWorld();
        String playerToken = createUserAndLogin("it_u1219_nonmember_" + suffix, Roles.PLAYER);
        String card = newPlayerCard(playerToken, "非在团成员的卡");

        assertCode(post("/api/campaigns/" + world.campaignId() + "/characters",
                        body("characterId", card), world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
    }

    @Test
    void shopCannotPullNpcCardOwnedByAnotherShop() {
        World world = newWorld();
        String otherShop = createShopAndLogin("it_u1219_other_" + suffix);
        String foreignNpc = newNpc(otherShop, "别家店NPC");

        assertCode(post("/api/campaigns/" + world.campaignId() + "/characters",
                        body("characterId", foreignNpc), world.token()),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
    }

    @Test
    void otherShopCannotPullIntoCampaignItDoesNotOwn() {
        World world = newWorld();
        String playerToken = createUserAndLogin("it_u1219_otherpl_" + suffix, Roles.PLAYER);
        addMember(world, userIdOf(playerToken));
        String card = newPlayerCard(playerToken, "玩家的卡");
        String otherShop = createShopAndLogin("it_u1219_other2_" + suffix);

        assertCode(post("/api/campaigns/" + world.campaignId() + "/characters",
                        body("characterId", card), otherShop),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
    }
}

package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （批次 157 / 契约 §147）：**拉人时先选角色卡**——店家搜到玩家后，接口列出他名下可被拉进本战役的卡。
 *
 * <p>用户口径（2026-12-08）：「搜索到玩家后，应展示玩家名下所有可被拉进战役的角色卡，
 * 选中具体角色卡后再将玩家角色卡拉进战役，否则如果玩家名下有多个角色卡就不知道该拉哪个了。」
 */
class Batch157PlayerCardCandidatesFlowTest extends AbstractCampaignActionTest {

    @Test
    void candidatesExcludeCardsAlreadyInCampaignAndDisabledCards() {
        World world = newWorld(3, 3);
        String playerToken = createUserAndLogin("it_b157_pl_" + suffix, Roles.PLAYER);
        String userId = userIdOf(playerToken);
        post("/api/campaigns/" + world.campaignId() + "/members", body("userId", userId), world.token());

        String inCampaign = newPlayerCard(playerToken, "已在团卡");
        String candidate = newPlayerCard(playerToken, "候选卡");
        String draft = newPlayerCard(playerToken, "未启用卡");
        jdbc.update("update public.t_character set status = 'DRAFT' where character_id = ?", draft);
        data(post("/api/campaigns/" + world.campaignId() + "/characters",
                body("characterId", inCampaign), playerToken));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> cards = (List<Map<String, Object>>) get(candidatesPath(world, userId), world.token())
                .getBody().get("data");

        assertThat(cards).as("只应剩「还没在本战役、且已启用」的那张")
                .extracting(card -> card.get("characterId")).containsExactly(candidate);
        assertThat(cards.get(0).get("activeElsewhere")).as("它没在别的未结束战役里在用").isEqualTo(false);

        // 玩家自己调 → 40300（控制器挂 SHOP_OR_ADMIN）
        assertThat(get(candidatesPath(world, userId), playerToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    private String candidatesPath(World world, String userId) {
        return "/api/campaigns/" + world.campaignId() + "/characters/player-cards?userId=" + userId;
    }
}

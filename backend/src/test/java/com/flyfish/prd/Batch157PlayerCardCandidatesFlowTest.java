package com.flyfish.prd;

import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * （批次 157 / 契约 §147）：**拉人时先选角色卡**，候选 = **拉进来会在用**的卡。
 *
 * <p>用户 2026-12-08 更正：「这张卡在别的未结束战役里在用（校验 14）……这时候该卡不属于可拉。」
 * 所以校验 14 命中的卡不得出现在候选里；校验 19（他在本战役已有在用玩家卡）同理。
 */
class Batch157PlayerCardCandidatesFlowTest extends AbstractCampaignActionTest {

    @Test
    void candidatesOnlyContainCardsThatWouldBecomeActive() {
        World world = newWorld(3, 3);
        String playerToken = createUserAndLogin("it_b157_pl_" + suffix, Roles.PLAYER);
        String userId = userIdOf(playerToken);
        post("/api/campaigns/" + world.campaignId() + "/members", body("userId", userId), world.token());

        String candidate = newPlayerCard(playerToken, "候选卡");
        String usedElsewhere = newPlayerCard(playerToken, "别团在用卡");
        String draft = newPlayerCard(playerToken, "未启用卡");
        jdbc.update("update public.t_character set status = 'DRAFT' where character_id = ?", draft);

        // 另一场未结束战役：把「别团在用卡」拉进去（会在用 → 校验 14 命中）
        String otherCampaign = newCampaignUnderSameShop(world.token());
        post("/api/campaigns/" + otherCampaign + "/members", body("userId", userId), world.token());
        data(post("/api/campaigns/" + otherCampaign + "/characters",
                body("characterId", usedElsewhere), world.token()));

        // ① 候选只剩「已启用 + 未在本战役 + 未在别团在用」的那张
        assertThat(candidateIds(world, userId)).containsExactly(candidate);

        // ② 把候选卡拉进本战役（会在用）→ 校验 19 命中 → 候选变空
        data(post("/api/campaigns/" + world.campaignId() + "/characters",
                body("characterId", candidate), world.token()));
        assertThat(candidateIds(world, userId)).as("他已有一张在用卡 → 再拉哪张都只会停用").isEmpty();

        // ③ 玩家自己调 → 40300（控制器挂 SHOP_OR_ADMIN）
        assertThat(get(candidatesPath(world, userId), playerToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @SuppressWarnings("unchecked")
    private List<String> candidateIds(World world, String userId) {
        List<Map<String, Object>> cards = (List<Map<String, Object>>) get(candidatesPath(world, userId), world.token())
                .getBody().get("data");
        return cards.stream().map(card -> card.get("characterId").toString()).toList();
    }

    /** 同一店家下的另一套剧本 / 战役（章节发布 + 上架 + 建团）。 */
    private String newCampaignUnderSameShop(String token) {
        String scenario = data(post("/api/scenarios", body("scenarioName", "批次157剧本，" + suffix,
                "scenarioSummary", "自动化测试"), token)).get("scenarioId").toString();
        String chapter = data(post("/api/scenarios/" + scenario + "/chapters", body(
                "chapterNo", 1, "chapterName", "批次157第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapter + "/publish", null, token);
        post("/api/scenarios/" + scenario + "/publish", null, token);
        String shelf = data(post("/api/bookshelves", body("bookshelfName", "批次157书架，" + suffix), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + shelf + "/scenarios", body("scenarioId", scenario), token);
        return data(post("/api/campaigns", body("campaignName", "批次157团，" + suffix,
                "scenarioId", scenario), token)).get("campaignId").toString();
    }

    private String candidatesPath(World world, String userId) {
        return "/api/campaigns/" + world.campaignId() + "/characters/player-cards?userId=" + userId;
    }
}

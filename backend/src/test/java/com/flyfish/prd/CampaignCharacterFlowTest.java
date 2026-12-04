package com.flyfish.prd;

import com.flyfish.prd.campaign.CampaignCharacterStatuses;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 战役角色卡的端到端测试（契约 {@code docs/接口契约.md} §18）。
 *
 * **真实 HTTP**（{@link AbstractApiTest} 的随机端口 + 真安全过滤器链），不 mock 关键路径：
 * 本批要验的恰好是"权限在服务层按归属 / 在团 / 卡主判"这件事，换成 MockMvc 就验不到了。
 *
 * 覆盖：
 * 1. **5 个端点**的可用性与响应形状（§18.2 的 11 个字段名逐字）；
 * 2. **§18.4 权限矩阵每一格**：未登录 `40100`、非成员 / 别的店家 `40411`、
 *    非卡主 `40302`（**店家对玩家的卡也一样拒**）；
 * 3. **R1–R10**，尤其 §18.6 的 8 条钉子：NPC 例外（同一张 NPC 进两个未结束战役都成功）、
 *    玩家卡跨团（降级 + `40919`）、换卡（降级**不是报错**）、退团自动停用（**查库**断言）、
 *    重复登记 `40920`、`DRAFT` 卡 `40902`、终态战役 `40902` 但读仍 `200`、店家不是卡主 `40302`；
 * 4. **列表排序**（`createdAt` 升序、同值按 id）与 **`mine` 的筛选口径**（卡主是我，不是"我战役里的卡"）。
 *
 * ⚠️ 幂等那两条用 **jdbc 把 `updated_at` 改成一个 2020 年的旧值**再调第二次：
 * 只断言"第二次也是 200"是弱判据——它区分不了"没写库"和"又写了一遍一模一样的时间"。
 */
class CampaignCharacterFlowTest extends AbstractApiTest {

    // ==================== 端点可用性 / 响应形状 ====================

    /** **未登录一律 `40100`**（三个读口子只要求登录，两个写口子也不是 `permitAll`）。 */
    @Test
    void anonymousGets401OnAllFiveEndpoints() {
        String ccid = "any_cc_" + suffix;
        for (ResponseEntity<Map> resp : List.of(
                post("/api/campaigns/c1/characters", Map.of("characterId", "x"), null),
                get("/api/campaigns/c1/characters", null),
                get("/api/campaigns/c1/characters/mine", null),
                post("/api/campaigns/c1/characters/" + ccid + "/deactivate", null, null),
                post("/api/campaigns/c1/characters/" + ccid + "/activate", null, null))) {
            assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
        }
    }

    /** **店家放自己的 NPC 卡**：响应把派生字段（卡名 / 类别 / 卡主 / 昵称）拼好，前端不用再 join。 */
    @Test
    void shopCanPutOwnNpcCardAndViewCarriesDerivedFields() {
        World world = newWorld("npcadd");
        String cardId = newNpcCard(world.token(), "酒馆老板");

        Map<String, Object> view = addCardOk(world.token(), world.campaignId(), cardId);

        assertThat(view.get("campaignCharacterId")).isNotNull();
        assertThat(view.get("campaignId")).isEqualTo(world.campaignId());
        assertThat(view.get("characterId")).isEqualTo(cardId);
        assertThat(view.get("characterName")).as("派生自 T_CHARACTER.character_name")
                .isEqualTo("酒馆老板_" + suffix);
        assertThat(view.get("characterKind")).as("派生自 T_CHARACTER.character_kind").isEqualTo("NPC");
        assertThat(view.get("ownerUserId")).as("卡主就是放卡的店家").isEqualTo(world.shopId());
        assertThat(view.get("ownerNickname")).as("派生自 T_USER.nickname").isEqualTo(world.loginName());
        assertThat(view.get("status")).isEqualTo(CampaignCharacterStatuses.ACTIVE);
        assertThat(view.get("createdAt")).isNotNull();
        assertThat(view.get("updatedAt")).isNotNull();
    }

    /**
     * **契约一致性**：§18.2 冻结的 11 个字段名，一个不多一个不少。
     * 多一个字段是前端 contract 的隐性变更，少一个是前端会读崩——两个方向都钉住。
     */
    @Test
    void viewFieldNamesMatchContractExactly() {
        World world = newWorld("fields");
        Map<String, Object> view = addCardOk(world.token(), world.campaignId(), newNpcCard(world.token(), "字段卡"));

        // （D167 / 契约 §140.1）：加 visionSharedToPlayers 一项 → 12 个字段
        assertThat(view.keySet()).containsExactlyInAnyOrder(
                "campaignCharacterId", "campaignId", "characterId", "characterName", "characterKind",
                "ownerUserId", "ownerNickname", "status", "combatStatus", "createdAt", "updatedAt",
                "visionSharedToPlayers");

        // 读口子与写口子是同一个形状（§18.2 明写）
        assertThat(listCards(world.token(), world.campaignId()).get(0).keySet())
                .containsExactlyInAnyOrderElementsOf(view.keySet());
    }

    /** 新加的卡**可战斗**起步（`FIGHTABLE` 是"参战前"的默认值）——战斗那边不该读到语义不明的 null。 */
    @Test
    void combatStatusStartsFightable() {
        World world = newWorld("combat");
        Map<String, Object> view = addCardOk(world.token(), world.campaignId(), newNpcCard(world.token(), "可战斗"));

        assertThat(view.get("combatStatus")).isEqualTo("FIGHTABLE");
        assertThat(dbText("combat_status", ccidOf(view))).isEqualTo("FIGHTABLE");
    }

    /** **玩家（在团）放自己的玩家卡**：`kind = PLAYER`、状态由服务端定（此役无在用卡 → 在用）。 */
    @Test
    void playerInCampaignCanPutOwnPlayerCard() {
        World world = newWorld("padd");
        String player = newPlayer("paddp");
        addMember(world.token(), world.campaignId(), player);
        String cardId = newPlayerCard(player, "我的调查员");

        Map<String, Object> view = addCardOk(player, world.campaignId(), cardId);

        assertThat(view.get("characterKind")).isEqualTo("PLAYER");
        assertThat(view.get("ownerUserId")).isEqualTo(userIdOf(player));
        assertThat(view.get("status")).isEqualTo(CampaignCharacterStatuses.ACTIVE);
    }

    // ==================== §18.4 权限矩阵 ====================

    /** **玩家（非成员）**：5 个端点全部 `40411`（不承认这个战役存在）。 */
    @Test
    void nonMemberPlayerGets40411OnAllFiveEndpoints() {
        World world = newWorld("outworld");
        String ccid = addCardOk(world.token(), world.campaignId(), newNpcCard(world.token(), "战役里的NPC"))
                .get("campaignCharacterId").toString();
        String outsider = newPlayer("outsider");
        String hisCard = newPlayerCard(outsider, "局外人的卡");

        for (ResponseEntity<Map> resp : List.of(
                addCard(outsider, world.campaignId(), hisCard),
                get("/api/campaigns/" + world.campaignId() + "/characters", outsider),
                get("/api/campaigns/" + world.campaignId() + "/characters/mine", outsider),
                post("/api/campaigns/" + world.campaignId() + "/characters/" + ccid + "/deactivate", null, outsider),
                post("/api/campaigns/" + world.campaignId() + "/characters/" + ccid + "/activate", null, outsider))) {
            assertCode(resp, HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
        }
    }

    /** **别的店家**：即使他有自己的 NPC 卡、也是店家账号，对这个战役一样 `40411`（不可见即 404）。 */
    @Test
    void otherShopGets40411OnAllFiveEndpoints() {
        World world = newWorld("myworld");
        String ccid = addCardOk(world.token(), world.campaignId(), newNpcCard(world.token(), "我的NPC"))
                .get("campaignCharacterId").toString();
        String other = newShop("rival");
        String hisNpc = newNpcCard(other, "他自己的NPC");

        for (ResponseEntity<Map> resp : List.of(
                addCard(other, world.campaignId(), hisNpc),
                get("/api/campaigns/" + world.campaignId() + "/characters", other),
                get("/api/campaigns/" + world.campaignId() + "/characters/mine", other),
                post("/api/campaigns/" + world.campaignId() + "/characters/" + ccid + "/deactivate", null, other),
                post("/api/campaigns/" + world.campaignId() + "/characters/" + ccid + "/activate", null, other))) {
            assertCode(resp, HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND);
        }
    }

    /**
     * **店家对玩家的卡调 `deactivate` / `activate` → `40302`**（§18.6 的钉子）：
     * 他是这个战役的归属方、看得见这一行，但**不是这一行的卡主**——"店家身份不是通行证"。
     */
    @Test
    void shopCannotStartOrStopPlayersCard() {
        World world = newWorld("shopcard");
        String player = newPlayer("shopcardp");
        addMember(world.token(), world.campaignId(), player);
        String ccid = addCardOk(player, world.campaignId(), newPlayerCard(player, "玩家的卡"))
                .get("campaignCharacterId").toString();

        assertCode(deactivate(world.token(), world.campaignId(), ccid),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(activate(world.token(), world.campaignId(), ccid),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertThat(dbText("status", ccid)).as("被拒的调用不得改状态").isEqualTo(CampaignCharacterStatuses.ACTIVE);
    }

    /** 同一个战役里的**另一个玩家**对别人的卡启停 → 同样 `40302`。 */
    @Test
    void anotherPlayerCannotStartOrStopMyCard() {
        World world = newWorld("peercard");
        String p1 = newPlayer("peercard1");
        String p2 = newPlayer("peercard2");
        addMember(world.token(), world.campaignId(), p1);
        addMember(world.token(), world.campaignId(), p2);
        String ccid = addCardOk(p1, world.campaignId(), newPlayerCard(p1, "P1的卡"))
                .get("campaignCharacterId").toString();

        assertCode(deactivate(p2, world.campaignId(), ccid), HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
    }

    // ==================== 取卡的错误码（R3 / 校验 18） ====================

    /** 缺 `characterId` / 超过 32 字 → `40000`（§18.4 的汇总里就有它）。 */
    @Test
    void missingOrTooLongCharacterIdIs40000() {
        World world = newWorld("param");

        assertCode(post("/api/campaigns/" + world.campaignId() + "/characters", Map.of(), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertCode(post("/api/campaigns/" + world.campaignId() + "/characters",
                Map.of("characterId", "x".repeat(33)), world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    /** 卡不存在 **或类别不是已知两种** → `40406`（白名单只有 NPC / PLAYER）。 */
    @Test
    void unknownCharacterIdOrUnknownKindIs40406() {
        World world = newWorld("unknown");
        String monster = newId("mon");
        jdbc.update("insert into public.t_character (character_id, user_id, character_kind, character_name, status)"
                + " values (?, ?, 'MONSTER', ?, 'ACTIVE')", monster, world.shopId(), "类别不是两种之一");

        assertCode(addCard(world.token(), world.campaignId(), "it_no_such_card_" + suffix),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
        assertCode(addCard(world.token(), world.campaignId(), monster),
                HttpStatus.NOT_FOUND, ErrorCode.CHARACTER_NOT_FOUND);
    }

    /** **不是我的卡 → `40302`**：两个方向都要拒（玩家放别人的卡 / 店家放别人的 NPC 卡）。 */
    @Test
    void anotherPersonsCardIs40302() {
        World world = newWorld("notmine");
        String player = newPlayer("notminep");
        addMember(world.token(), world.campaignId(), player);
        String shopNpc = newNpcCard(world.token(), "店家的NPC");
        String playerCard = newPlayerCard(player, "玩家的卡");

        assertCode(addCard(player, world.campaignId(), shopNpc), HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertCode(addCard(world.token(), world.campaignId(), playerCard),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
    }

    // ==================== R4 / R5 / R6 ====================

    /** **R4**：`DRAFT` 卡直接加 → `40902`（建卡时就是 `DRAFT`，要先 `enable`）——两类卡都判。 */
    @Test
    void draftCardCannotBeAdded40902() {
        World world = newWorld("draftworld");
        String player = newPlayer("draftp");
        addMember(world.token(), world.campaignId(), player);
        String playerDraft = draftPlayerCard(player, "玩家的没启用卡");
        String npcDraft = data(post("/api/npc-characters",
                Map.of("characterName", "店家的没启用NPC_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), world.token())).get("characterId").toString();

        assertCode(addCard(player, world.campaignId(), playerDraft),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertCode(addCard(world.token(), world.campaignId(), npcDraft),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
    }

    /** **R5 / 重复登记**：同一张卡加第二次 → `40920`（撞 `uq_t_campaign_character`）。 */
    @Test
    void duplicateRegistrationIs40920() {
        World world = newWorld("dup");
        String cardId = newNpcCard(world.token(), "重复登记");

        Map<String, Object> first = addCardOk(world.token(), world.campaignId(), cardId);
        assertCode(addCard(world.token(), world.campaignId(), cardId),
                HttpStatus.CONFLICT, ErrorCode.CARD_ALREADY_IN_CAMPAIGN);
        // 停用之后仍然只有一行：重复指"这张卡在这个战役里了"，与在用与否无关
        deactivateOk(world.token(), world.campaignId(), ccidOf(first));
        assertCode(addCard(world.token(), world.campaignId(), cardId),
                HttpStatus.CONFLICT, ErrorCode.CARD_ALREADY_IN_CAMPAIGN);
    }

    /**
     * **§18.6 钉子（a）NPC 例外**：同一张 NPC 卡同时进两个**未结束**战役
     * → **两次都 `200` 且都是 `ACTIVE`**（校验 14 只管玩家卡）。
     *
     * 这条判据有失败能力：若把校验 14 也套在 NPC 上，第二次会落 `INACTIVE` 或报 `40919`，必红。
     */
    @Test
    void npcCardCanBeInTwoOpenCampaignsBothActive() {
        World a = newWorld("npcA");
        String campaignB = createCampaign(a.token(), shelveNewScenario(a.token(), "第二个团"), "第二团");
        String npc = newNpcCard(a.token(), "共用的NPC");

        Map<String, Object> first = addCardOk(a.token(), a.campaignId(), npc);
        Map<String, Object> second = addCardOk(a.token(), campaignB, npc);

        assertThat(first.get("status")).isEqualTo(CampaignCharacterStatuses.ACTIVE);
        assertThat(second.get("status")).as("NPC 不受校验 14 限制").isEqualTo(CampaignCharacterStatuses.ACTIVE);
        assertThat(dbText("status", ccidOf(first))).isEqualTo(CampaignCharacterStatuses.ACTIVE);
        assertThat(dbText("status", ccidOf(second))).isEqualTo(CampaignCharacterStatuses.ACTIVE);
        // 再调一次 activate 也是幂等 200（NPC 跳过 14 / 19）
        assertThat(activate(a.token(), campaignB, ccidOf(second)).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /**
     * **§18.6 钉子（b）玩家卡跨团**：在 A 团 `ACTIVE` 时到 B 团 `add` → 落 `INACTIVE`（**不报错**）；
     * 再 `activate` → **`40919`**（校验 14）。
     */
    @Test
    void playerCardInAnotherOpenCampaignIsAddedInactiveAndCannotActivate() {
        World a = newWorld("crossA");
        String campaignB = createCampaign(a.token(), shelveNewScenario(a.token(), "B团"), "B团");
        String player = newPlayer("cross");
        addMember(a.token(), a.campaignId(), player);
        addMember(a.token(), campaignB, player);
        String cardId = newPlayerCard(player, "到处跑的调查员");

        assertThat(addCardOk(player, a.campaignId(), cardId).get("status"))
                .isEqualTo(CampaignCharacterStatuses.ACTIVE);

        ResponseEntity<Map> added = addCard(player, campaignB, cardId);
        assertThat(added.getStatusCode()).as("跨团登记不报错：%s", added.getBody()).isEqualTo(HttpStatus.OK);
        String ccidInB = ccidOf(data(added));
        assertThat(data(added).get("status")).isEqualTo(CampaignCharacterStatuses.INACTIVE);

        assertCode(activate(player, campaignB, ccidInB),
                HttpStatus.CONFLICT, ErrorCode.CARD_IN_OTHER_OPEN_CAMPAIGN);
        assertThat(dbText("status", ccidInB)).as("被拒的 activate 不得改状态")
                .isEqualTo(CampaignCharacterStatuses.INACTIVE);
    }

    /**
     * **校验 14 只算"未结束"**（`CAMPAIGN_STATUS ∈ {PREPARING, ONGOING}`）：
     * A 团结团之后，同一张玩家卡在 B 团可以正常 `activate`。
     */
    @Test
    void finishedCampaignDoesNotOccupyTheCard() {
        World a = newWorld("finA");
        String campaignB = createCampaign(a.token(), shelveNewScenario(a.token(), "结团后的B团"), "B团");
        String player = newPlayer("fin");
        addMember(a.token(), a.campaignId(), player);
        addMember(a.token(), campaignB, player);
        String cardId = newPlayerCard(player, "结团后可用");

        addCardOk(player, a.campaignId(), cardId);
        Map<String, Object> inB = addCardOk(player, campaignB, cardId);
        assertThat(inB.get("status")).isEqualTo(CampaignCharacterStatuses.INACTIVE);

        // A 团结团 → 它不再算"未结束战役"，B 团的这张卡就能启用了
        post("/api/campaigns/" + a.campaignId() + "/finish", null, a.token());
        assertThat(activate(player, campaignB, ccidOf(inB)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dbText("status", ccidOf(inB))).isEqualTo(CampaignCharacterStatuses.ACTIVE);
    }

    /**
     * **§18.6 钉子（c）换卡**：同战役已有在用卡时 `add` 第二张 → `200` 且 `INACTIVE`
     * （**不是报错**——加卡是"登记进来"，不是"抢在用位"）；先 `deactivate` 旧的再 `activate` 新的 → 成功。
     */
    @Test
    void secondCardIsAddedInactiveAndSwapWorks() {
        World world = newWorld("swapworld");
        String player = newPlayer("swapp");
        addMember(world.token(), world.campaignId(), player);
        String first = newPlayerCard(player, "在用中的卡");
        String second = newPlayerCard(player, "备用卡");

        String firstCc = ccidOf(addCardOk(player, world.campaignId(), first));

        ResponseEntity<Map> added = addCard(player, world.campaignId(), second);
        assertThat(added.getStatusCode()).as("降级不是报错：%s", added.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(added).get("status")).as("校验 19：降级为已停用")
                .isEqualTo(CampaignCharacterStatuses.INACTIVE);
        String secondCc = ccidOf(data(added));

        assertThat(deactivate(player, world.campaignId(), firstCc).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(activate(player, world.campaignId(), secondCc)).get("status"))
                .isEqualTo(CampaignCharacterStatuses.ACTIVE);
        assertThat(dbText("status", firstCc)).isEqualTo(CampaignCharacterStatuses.INACTIVE);
        assertThat(dbText("status", secondCc)).isEqualTo(CampaignCharacterStatuses.ACTIVE);
    }

    /** **校验 19 的 `activate` 那一半**：已有在用卡时启用第二张 → `40921`。 */
    @Test
    void activateFailsWith40921WhenAnotherCardIsActive() {
        World world = newWorld("c19world");
        String player = newPlayer("c19p");
        addMember(world.token(), world.campaignId(), player);
        String firstCc = ccidOf(addCardOk(player, world.campaignId(), newPlayerCard(player, "第一张")));
        String secondCc = ccidOf(data(addCard(player, world.campaignId(), newPlayerCard(player, "第二张"))));

        assertCode(activate(player, world.campaignId(), secondCc),
                HttpStatus.CONFLICT, ErrorCode.CARD_ALREADY_ACTIVE_IN_CAMPAIGN);
        assertThat(dbText("status", firstCc)).as("第一张仍在用").isEqualTo(CampaignCharacterStatuses.ACTIVE);
        assertThat(dbText("status", secondCc)).isEqualTo(CampaignCharacterStatuses.INACTIVE);
    }

    /**
     * **校验 19 只统计"在用的玩家卡"**：
     * ① 店家的 NPC 卡在用**不占**玩家的在用位；② 玩家自己那张一旦被停用就**不再**占位。
     */
    @Test
    void npcCardAndInactiveCardDoNotOccupyThePlayersActiveSlot() {
        World world = newWorld("slotworld");
        String player = newPlayer("slotp");
        addMember(world.token(), world.campaignId(), player);
        addCardOk(world.token(), world.campaignId(), newNpcCard(world.token(), "店家NPC"));

        String firstCc = ccidOf(addCardOk(player, world.campaignId(), newPlayerCard(player, "一号")));
        assertThat(dbText("status", firstCc)).as("店家的 NPC 不占玩家的在用位")
                .isEqualTo(CampaignCharacterStatuses.ACTIVE);

        String secondCc = ccidOf(data(addCard(player, world.campaignId(), newPlayerCard(player, "二号"))));
        assertThat(dbText("status", secondCc)).as("已有一张在用 → 第二张降级")
                .isEqualTo(CampaignCharacterStatuses.INACTIVE);

        deactivateOk(player, world.campaignId(), firstCc);
        String thirdCc = ccidOf(addCardOk(player, world.campaignId(), newPlayerCard(player, "三号")));
        assertThat(dbText("status", thirdCc)).as("停用后不占位，第三张直接在用")
                .isEqualTo(CampaignCharacterStatuses.ACTIVE);
    }

    // ==================== R10 退团 ====================

    /**
     * **§18.6 钉子（d）退团**：`remove` 之后，该成员在本战役的**玩家卡全部 `INACTIVE`**
     * ——**查库**断言，不看响应；并且**店家的 NPC 卡与别人的卡都不动**（R10 只管该成员的玩家卡）。
     */
    @Test
    void removeMemberDeactivatesAllHisPlayerCardsInThisCampaign() {
        World world = newWorld("leaveworld");
        String player = newPlayer("leavep1");
        String other = newPlayer("leavep2");
        addMember(world.token(), world.campaignId(), other);
        String npcCc = ccidOf(addCardOk(world.token(), world.campaignId(), newNpcCard(world.token(), "店家NPC")));
        String otherCc = ccidOf(addCardOk(other, world.campaignId(), newPlayerCard(other, "别人的卡")));

        String memberId = addMember(world.token(), world.campaignId(), player);
        String active = ccidOf(addCardOk(player, world.campaignId(), newPlayerCard(player, "在用卡")));
        String inactive = ccidOf(data(addCard(player, world.campaignId(), newPlayerCard(player, "备用卡"))));
        assertThat(dbText("status", active)).isEqualTo(CampaignCharacterStatuses.ACTIVE);
        assertThat(dbText("status", inactive)).isEqualTo(CampaignCharacterStatuses.INACTIVE);

        ResponseEntity<Map> removed = post("/api/campaigns/" + world.campaignId() + "/members/" + memberId + "/remove",
                null, world.token());
        assertThat(removed.getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(dbText("status", active)).as("退团后他的在用卡必须被自动停用")
                .isEqualTo(CampaignCharacterStatuses.INACTIVE);
        assertThat(dbText("status", inactive)).as("已经停用的保持停用")
                .isEqualTo(CampaignCharacterStatuses.INACTIVE);
        assertThat(dbText("status", otherCc)).as("同一战役里别人的卡不动")
                .isEqualTo(CampaignCharacterStatuses.ACTIVE);
        assertThat(dbText("status", npcCc)).as("店家的 NPC 卡不随玩家退团而停用")
                .isEqualTo(CampaignCharacterStatuses.ACTIVE);
    }

    // ==================== R2 终态战役 / R4 的 activate 那一半 ====================

    /**
     * **§18.6 钉子（g）终态战役**：已完结 / 已取消战役上 `add` → `40902`，但 **`GET` 仍 `200`**
     * （读口子照常，§18.3 R2）。两个写口子（加卡 / 启停）都要拦。
     */
    @Test
    void terminalCampaignRejectsAdd40902ButGetStill200() {
        World world = newWorld("terminal");
        String npc = newNpcCard(world.token(), "终态后的卡");
        post("/api/campaigns/" + world.campaignId() + "/finish", null, world.token());

        assertCode(addCard(world.token(), world.campaignId(), npc),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertThat(get("/api/campaigns/" + world.campaignId() + "/characters", world.token()).getStatusCode())
                .as("终态战役的读口子照常").isEqualTo(HttpStatus.OK);
        assertThat(get("/api/campaigns/" + world.campaignId() + "/characters/mine", world.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 已取消同样拦；已有行也不许启停
        World cancelled = newWorld("cancelled");
        String cancelledCc = ccidOf(addCardOk(cancelled.token(), cancelled.campaignId(),
                newNpcCard(cancelled.token(), "取消前放的")));
        post("/api/campaigns/" + cancelled.campaignId() + "/cancel", null, cancelled.token());
        assertCode(addCard(cancelled.token(), cancelled.campaignId(), newNpcCard(cancelled.token(), "取消后想放的")),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertCode(deactivate(cancelled.token(), cancelled.campaignId(), cancelledCc),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertCode(activate(cancelled.token(), cancelled.campaignId(), cancelledCc),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
    }

    /** **R4 在 `activate` 上也要判**（§18.6）：「停用行 → 停用卡 → 启用行」必须 `40902`。 */
    @Test
    void disabledCardCannotBeActivated40902() {
        World world = newWorld("r4actworld");
        String player = newPlayer("r4actp");
        addMember(world.token(), world.campaignId(), player);
        String cardId = newPlayerCard(player, "会被停用的卡");
        String ccid = ccidOf(addCardOk(player, world.campaignId(), cardId));

        deactivateOk(player, world.campaignId(), ccid);
        assertThat(post("/api/characters/" + cardId + "/disable", null, player).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        assertCode(activate(player, world.campaignId(), ccid),
                HttpStatus.CONFLICT, ErrorCode.STATUS_TRANSITION_NOT_ALLOWED);
        assertThat(dbText("status", ccid)).as("被拒时状态不动").isEqualTo(CampaignCharacterStatuses.INACTIVE);
    }

    // ==================== R9 幂等 / 40414 ====================

    /** **`deactivate` 幂等**：第二次 `200` 返回当前值，且**一行都不写**（`updated_at` 停在旧值）。 */
    @Test
    void deactivateIsIdempotentAndDoesNotWrite() {
        World world = newWorld("ideact");
        String ccid = ccidOf(addCardOk(world.token(), world.campaignId(), newNpcCard(world.token(), "幂等停用")));

        assertThat(data(deactivate(world.token(), world.campaignId(), ccid)).get("status"))
                .isEqualTo(CampaignCharacterStatuses.INACTIVE);

        LocalDateTime frozen = LocalDateTime.of(2020, 1, 1, 0, 0);
        touchUpdatedAt(ccid, frozen);
        Map<String, Object> second = data(deactivate(world.token(), world.campaignId(), ccid));

        assertThat(second.get("status")).isEqualTo(CampaignCharacterStatuses.INACTIVE);
        assertThat(second.get("updatedAt")).as("幂等返回的是当前值").isNotNull();
        assertThat(dbUpdatedAt(ccid)).as("幂等不得写库").isEqualTo(frozen);
    }

    /** **`activate` 幂等**：已经在用 → 第二次 `200`，且**不写库**（也不因校验 19/14 报错）。 */
    @Test
    void activateIsIdempotentAndDoesNotWrite() {
        World world = newWorld("iact");
        String ccid = ccidOf(addCardOk(world.token(), world.campaignId(), newNpcCard(world.token(), "幂等启用")));
        assertThat(dbText("status", ccid)).isEqualTo(CampaignCharacterStatuses.ACTIVE);

        LocalDateTime frozen = LocalDateTime.of(2020, 1, 1, 0, 0);
        touchUpdatedAt(ccid, frozen);
        Map<String, Object> again = data(activate(world.token(), world.campaignId(), ccid));

        assertThat(again.get("status")).isEqualTo(CampaignCharacterStatuses.ACTIVE);
        assertThat(dbUpdatedAt(ccid)).as("幂等不得写库").isEqualTo(frozen);
    }

    /** 行不存在、或**行属于别的战役** → `40414`（不属于就当不存在）。 */
    @Test
    void unknownRowOrRowOfAnotherCampaignIs40414() {
        World a = newWorld("cc404");
        String campaignB = createCampaign(a.token(), shelveNewScenario(a.token(), "404的B团"), "B团");
        String ccid = ccidOf(addCardOk(a.token(), a.campaignId(), newNpcCard(a.token(), "只在A团")));

        assertCode(post("/api/campaigns/" + a.campaignId() + "/characters/it_no_such_cc_" + suffix + "/deactivate",
                null, a.token()), HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
        // 归属方看得见 B 团，但这一行不属于 B 团
        assertCode(deactivate(a.token(), campaignB, ccid),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
        assertCode(activate(a.token(), campaignB, ccid),
                HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);
        assertThat(dbText("status", ccid)).as("被拒时状态不动").isEqualTo(CampaignCharacterStatuses.ACTIVE);
    }

    // ==================== 列表排序 / mine 口径 ====================

    /**
     * **列表排序（§18.2 冻结）**：`createdAt` 升序、同值按 `campaignCharacterId` 升序；
     * 并且**含已停用的行**（停用不是删除）。
     */
    @Test
    void listOrdersByCreatedAtThenIdAndKeepsInactiveRows() {
        World world = newWorld("order");
        String one = ccidOf(addCardOk(world.token(), world.campaignId(), newNpcCard(world.token(), "一号")));
        String two = ccidOf(addCardOk(world.token(), world.campaignId(), newNpcCard(world.token(), "二号")));
        String three = ccidOf(addCardOk(world.token(), world.campaignId(), newNpcCard(world.token(), "三号")));

        // 造一个"确定性"的时间序：二号 / 三号同一时间（要靠 id 破平），一号最晚
        touchCreatedAt(one, LocalDateTime.of(2026, 3, 3, 12, 0));
        touchCreatedAt(two, LocalDateTime.of(2026, 1, 1, 12, 0));
        touchCreatedAt(three, LocalDateTime.of(2026, 1, 1, 12, 0));
        List<String> tied = new ArrayList<>(List.of(two, three));
        tied.sort(Comparator.naturalOrder());

        assertThat(ccids(listCards(world.token(), world.campaignId())))
                .as("createdAt 升序，同值按 campaignCharacterId 升序")
                .containsExactly(tied.get(0), tied.get(1), one);

        deactivateOk(world.token(), world.campaignId(), one);
        List<Map<String, Object>> afterDeactivate = listCards(world.token(), world.campaignId());
        assertThat(afterDeactivate).as("已停用的行仍要在列表里").hasSize(3);
        assertThat(afterDeactivate.stream()
                .filter(row -> one.equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow().get("status")).isEqualTo(CampaignCharacterStatuses.INACTIVE);
    }

    /**
     * **`mine` 的筛选口径**：`T_CHARACTER.user_id = 当前登录用户`——**不是**"我战役里的所有卡"。
     * 店家在这里只看得到自己的 NPC 卡；每个玩家只看得到自己放进来的卡。
     */
    @Test
    void mineReturnsOnlyMyOwnCards() {
        World world = newWorld("mineworld");
        String p1 = newPlayer("mine1");
        String p2 = newPlayer("mine2");
        addMember(world.token(), world.campaignId(), p1);
        addMember(world.token(), world.campaignId(), p2);
        String npcCc = ccidOf(addCardOk(world.token(), world.campaignId(), newNpcCard(world.token(), "店家的NPC")));
        String p1Cc = ccidOf(addCardOk(p1, world.campaignId(), newPlayerCard(p1, "P1的卡")));
        String p2Cc = ccidOf(addCardOk(p2, world.campaignId(), newPlayerCard(p2, "P2的卡")));

        assertThat(listCards(world.token(), world.campaignId())).as("全量列表含三张").hasSize(3);
        assertThat(listCards(p1, world.campaignId())).as("在团玩家也看得到全量列表（§18.4 那一格是 200）")
                .hasSize(3);
        assertThat(ccids(mineCards(world.token(), world.campaignId()))).containsExactly(npcCc);
        assertThat(ccids(mineCards(p1, world.campaignId()))).containsExactly(p1Cc);
        assertThat(ccids(mineCards(p2, world.campaignId()))).containsExactly(p2Cc);
        assertThat(ccids(mineCards(p1, world.campaignId()))).as("别人的卡不进我的 mine").doesNotContain(p2Cc, npcCc);
    }

    /**
     * **这批为什么存在**：§16.1 的 `campaignCharacterId` **第一次能从真实接口拿到**——
     * 用本批的加卡端点登记一张卡，把返回的 id 直接喂给真实的战斗加参战者端点，
     * 中途**没有任何直插库的夹具**（的测试只能直插 `T_CAMPAIGN_CHARACTER`）。
     */
    @Test
    void campaignCharacterIdFromThisEndpointIsAcceptedByBattle() {
        String token = newShop("reach");
        String scenarioId = data(post("/api/scenarios",
                Map.of("scenarioName", "战斗可达剧本_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        // （契约 §34.2 第 1 行）：先发布章节，再发布剧本（否则 40930）
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves", Map.of("bookshelfName", "书架_" + suffix), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", Map.of("scenarioId", scenarioId), token);
        String campaignId = createCampaign(token, scenarioId, "战斗可达团");
        String mapId = data(post("/api/maps", Map.of(
                "chapterId", chapterId, "mapName", "战斗地图_" + suffix,
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token)).get("mapId").toString();

        String ccid = ccidOf(addCardOk(token, campaignId, newNpcCard(token, "参战NPC")));
        String battleId = data(post("/api/campaigns/" + campaignId + "/battles",
                Map.of("mapId", mapId), token)).get("battleId").toString();
        Map<String, Object> participant = data(post("/api/battles/" + battleId + "/participants",
                Map.of("campaignCharacterId", ccid), token));

        assertThat(participant.get("campaignCharacterId")).isEqualTo(ccid);
        assertThat(participant.get("characterName")).as("战斗那边也把派生字段拼好了")
                .isEqualTo("参战NPC_" + suffix);
        assertThat(participant.get("combatStatus")).isEqualTo("FIGHTABLE");
    }

    /** 派生字段取不到时 `ownerNickname` 给 `null`（**不留空串**），行本身仍在列表里。 */
    @Test
    void ownerNicknameIsNullWhenTheOwnerCannotBeResolved() {
        World world = newWorld("nonick");
        String ccid = ccidOf(addCardOk(world.token(), world.campaignId(), newNpcCard(world.token(), "卡主会消失")));
        String ghost = "it_ghost_" + suffix;
        jdbc.update("update public.t_character set user_id = ? where character_id = ?",
                ghost, dbText("character_id", ccid));

        Map<String, Object> row = listCards(world.token(), world.campaignId()).stream()
                .filter(view -> ccid.equals(view.get("campaignCharacterId")))
                .findFirst().orElseThrow();

        assertThat(row.get("ownerUserId")).as("行还在，卡主换成了一个不存在的账号").isEqualTo(ghost);
        assertThat(row.get("ownerNickname")).as("取不到昵称就是 null，不是空串").isNull();
    }

    // ==================== 夹具 ====================

    /** 一个「店家 + 已发布且已上架的剧本 + 一个未结束战役」。 */
    private record World(String token, String shopId, String loginName, String campaignId) {
    }

    private World newWorld(String label) {
        String loginName = "it_cc_" + label + "_" + suffix;
        String token = createShopAndLogin(loginName);
        String scenarioId = shelveNewScenario(token, "角色卡剧本" + label);
        return new World(token, userIdOf(token), loginName, createCampaign(token, scenarioId, "角色卡团" + label));
    }

    private String newShop(String label) {
        return createShopAndLogin("it_cc_" + label + "_" + suffix);
    }

    private String newPlayer(String label) {
        return createUserAndLogin("it_cc_" + label + "_" + suffix, Roles.PLAYER);
    }

    // ---------- 造剧本 / 战役 / 成员（与 CampaignFlowTest 同一套夹具） ----------

    private String shelveNewScenario(String token, String name) {
        String scenarioId = data(post("/api/scenarios",
                Map.of("scenarioName", name + "_" + suffix, "scenarioSummary", "自动化测试创建"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        // （契约 §34.2 第 1 行）：剧本发布前置 = 章节全部已发布
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves", Map.of("bookshelfName", "书架_" + suffix), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", Map.of("scenarioId", scenarioId), token);
        return scenarioId;
    }

    private String createCampaign(String token, String scenarioId, String name) {
        ResponseEntity<Map> resp = post("/api/campaigns",
                Map.of("campaignName", name, "scenarioId", scenarioId), token);
        assertThat(resp.getStatusCode()).as("建战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignId").toString();
    }

    private String addMember(String shopToken, String campaignId, String playerToken) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/members",
                Map.of("userId", userIdOf(playerToken)), shopToken);
        assertThat(resp.getStatusCode()).as("拉人应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("memberId").toString();
    }

    // ---------- 造卡（走真实建卡接口 + 真实启用接口） ----------

    private String newNpcCard(String token, String name) {
        String characterId = data(post("/api/npc-characters",
                Map.of("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token)).get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, token);
        return characterId;
    }

    private String newPlayerCard(String token, String name) {
        String characterId = data(post("/api/characters",
                Map.of("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token)).get("characterId").toString();
        post("/api/characters/" + characterId + "/enable", null, token);
        return characterId;
    }

    private String draftPlayerCard(String token, String name) {
        return data(post("/api/characters", Map.of("characterName", name + "_" + suffix,
                "gender", "M", "raceId", fixtureRaceId()), token))
                .get("characterId").toString();
    }

    // ---------- 5 个端点的薄封装 ----------

    private ResponseEntity<Map> addCard(String token, String campaignId, String characterId) {
        return post("/api/campaigns/" + campaignId + "/characters", Map.of("characterId", characterId), token);
    }

    private Map<String, Object> addCardOk(String token, String campaignId, String characterId) {
        ResponseEntity<Map> resp = addCard(token, campaignId, characterId);
        assertThat(resp.getStatusCode()).as("加卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private List<Map<String, Object>> listCards(String token, String campaignId) {
        return dataList(get("/api/campaigns/" + campaignId + "/characters", token));
    }

    private List<Map<String, Object>> mineCards(String token, String campaignId) {
        return dataList(get("/api/campaigns/" + campaignId + "/characters/mine", token));
    }

    private ResponseEntity<Map> deactivate(String token, String campaignId, String campaignCharacterId) {
        return post("/api/campaigns/" + campaignId + "/characters/" + campaignCharacterId + "/deactivate",
                null, token);
    }

    private Map<String, Object> deactivateOk(String token, String campaignId, String campaignCharacterId) {
        ResponseEntity<Map> resp = deactivate(token, campaignId, campaignCharacterId);
        assertThat(resp.getStatusCode()).as("停用应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> activate(String token, String campaignId, String campaignCharacterId) {
        return post("/api/campaigns/" + campaignId + "/characters/" + campaignCharacterId + "/activate",
                null, token);
    }

    // ---------- 查库与断言辅助 ----------

    private String dbText(String column, String campaignCharacterId) {
        return jdbc.queryForObject("select " + column + " from public.t_campaign_character"
                + " where campaign_character_id = ?", String.class, campaignCharacterId);
    }

    private LocalDateTime dbUpdatedAt(String campaignCharacterId) {
        return jdbc.queryForObject("select updated_at from public.t_campaign_character"
                + " where campaign_character_id = ?", LocalDateTime.class, campaignCharacterId);
    }

    private void touchUpdatedAt(String campaignCharacterId, LocalDateTime value) {
        jdbc.update("update public.t_campaign_character set updated_at = ? where campaign_character_id = ?",
                value, campaignCharacterId);
    }

    private void touchCreatedAt(String campaignCharacterId, LocalDateTime value) {
        jdbc.update("update public.t_campaign_character set created_at = ? where campaign_character_id = ?",
                value, campaignCharacterId);
    }

    private List<String> ccids(List<Map<String, Object>> views) {
        return views.stream().map(this::ccidOf).toList();
    }

    private String ccidOf(Map<String, Object> view) {
        return view.get("campaignCharacterId").toString();
    }

    private void assertCode(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }
}

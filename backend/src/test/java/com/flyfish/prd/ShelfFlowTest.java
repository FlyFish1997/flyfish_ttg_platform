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
 * 上架与授权的端到端测试。
 *
 * 这是**应用层校验第 3、4、15 条**的落点：
 * - 第 15 条：剧本必须「已发布」才能上架；
 * - 第 3 条：能上架的剧本 = 自己创作的 ∪ 别人分享给他的；
 * - 第 4 条：分享的分享者必须是剧本作者。
 *
 * 校验第 2 条（战役的剧本必须在本店书架上）**落不到这里**——它要等战役表与开团流程。
 */
class ShelfFlowTest extends AbstractApiTest {

    // ---------- 书架 ----------

    @Test
    void shopCanCreateBookshelf() {
        String token = createShopAndLogin("it_bs_1_" + suffix);

        ResponseEntity<Map> resp = post("/api/bookshelves", Map.of("bookshelfName", "本店恐怖本专区"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("bookshelfName")).isEqualTo("本店恐怖本专区");
        assertThat(data(resp).get("status")).isEqualTo("ENABLED");
        // 店主由服务端按当前登录用户填，不是请求里给的
        assertThat(data(resp).get("shopId")).isEqualTo(userIdOf(token));
    }

    @Test
    void playerCannotCreateBookshelf() {
        String token = createUserAndLogin("it_bs_2_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> resp = post("/api/bookshelves", Map.of("bookshelfName", "玩家的书架"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
    }

    /** 书架目前**只有店主自己看得到**（对外可见性还没有口径，见 Q-58）。 */
    @Test
    void otherShopCannotSeeMyBookshelf() {
        String owner = createShopAndLogin("it_bs_3a_" + suffix);
        String other = createShopAndLogin("it_bs_3b_" + suffix);
        String shelfId = createBookshelf(owner, "只给我自己看");

        ResponseEntity<Map> resp = get("/api/bookshelves/" + shelfId, other);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    @Test
    void shelfCanBeRenamedAndDisabled() {
        String token = createShopAndLogin("it_bs_4_" + suffix);
        String shelfId = createBookshelf(token, "旧名");

        ResponseEntity<Map> renamed = put("/api/bookshelves/" + shelfId, Map.of("bookshelfName", "新名"), token);
        assertThat(renamed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(renamed).get("bookshelfName")).isEqualTo("新名");

        ResponseEntity<Map> disabled = post("/api/bookshelves/" + shelfId + "/disable", null, token);
        assertThat(data(disabled).get("status")).isEqualTo("DISABLED");

        ResponseEntity<Map> enabled = post("/api/bookshelves/" + shelfId + "/enable", null, token);
        assertThat(data(enabled).get("status")).isEqualTo("ENABLED");
    }

    @Test
    void myShelfListOnlyContainsMine() {
        String mine = createShopAndLogin("it_bs_5a_" + suffix);
        String theirs = createShopAndLogin("it_bs_5b_" + suffix);
        String myShelfId = createBookshelf(mine, "我的");
        String theirShelfId = createBookshelf(theirs, "别人的");

        List<String> ids = dataList(get("/api/bookshelves/mine", mine)).stream()
                .map(row -> row.get("bookshelfId").toString())
                .toList();

        assertThat(ids).contains(myShelfId);
        assertThat(ids).doesNotContain(theirShelfId);
    }

    // ---------- 上架：校验第 15 条 ----------

    @Test
    void canShelveOwnPublishedScenario() {
        String token = createShopAndLogin("it_sh_1_" + suffix);
        String shelfId = createBookshelf(token, "我的书架");
        String scenarioId = createPublishedScenario(token, "我写的已发布剧本");

        ResponseEntity<Map> resp = post("/api/bookshelves/" + shelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("SHELVED");
        assertThat(data(resp).get("scenarioName")).isEqualTo("我写的已发布剧本");
    }

    /** **校验第 15 条**：草稿不能上架。 */
    @Test
    void cannotShelveUnpublishedScenario() {
        String token = createShopAndLogin("it_sh_2_" + suffix);
        String shelfId = createBookshelf(token, "我的书架");
        String scenarioId = createScenario(token, "还是草稿");

        ResponseEntity<Map> resp = post("/api/bookshelves/" + shelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SCENARIO_NOT_PUBLISHED.code());
    }

    /** 已归档的也不行——「已发布」是上架的唯一准入状态。 */
    @Test
    void cannotShelveArchivedScenario() {
        String token = createShopAndLogin("it_sh_3_" + suffix);
        String shelfId = createBookshelf(token, "我的书架");
        String scenarioId = createPublishedScenario(token, "发过又归档");
        post("/api/scenarios/" + scenarioId + "/archive", null, token);

        ResponseEntity<Map> resp = post("/api/bookshelves/" + shelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SCENARIO_NOT_PUBLISHED.code());
    }

    // ---------- 上架：校验第 3 条 ----------

    /** **校验第 3 条**：别人写的、又没分享给我的，上架不了。 */
    @Test
    void cannotShelveSomeoneElsesScenario() {
        String author = createShopAndLogin("it_sh_4a_" + suffix);
        String other = createShopAndLogin("it_sh_4b_" + suffix);
        String shelfId = createBookshelf(other, "别人的书架");
        String scenarioId = createPublishedScenario(author, "与我无关的剧本");

        ResponseEntity<Map> resp = post("/api/bookshelves/" + shelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), other);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SCENARIO_NOT_SHELVABLE.code());
    }

    /** **校验第 3 条的另一半**：分享给我的就能上架。 */
    @Test
    void canShelveScenarioSharedToMe() {
        String author = createShopAndLogin("it_sh_5a_" + suffix);
        String recipient = createShopAndLogin("it_sh_5b_" + suffix);
        String scenarioId = createPublishedScenario(author, "分享出去的剧本");
        shareScenario(scenarioId, author, recipient);
        String shelfId = createBookshelf(recipient, "接收方的书架");

        ResponseEntity<Map> resp = post("/api/bookshelves/" + shelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), recipient);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("SHELVED");
    }

    // ---------- 撤回分享之后 ----------

    @Test
    void revokingShareBlocksNewShelving() {
        String author = createShopAndLogin("it_sh_6a_" + suffix);
        String recipient = createShopAndLogin("it_sh_6b_" + suffix);
        String scenarioId = createPublishedScenario(author, "分享又撤回");
        String shareId = shareScenario(scenarioId, author, recipient);
        post("/api/scenarios/" + scenarioId + "/shares/" + shareId + "/revoke", null, author);
        String shelfId = createBookshelf(recipient, "接收方的书架");

        ResponseEntity<Map> resp = post("/api/bookshelves/" + shelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), recipient);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SCENARIO_NOT_SHELVABLE.code());
    }

    /**
     * 撤回分享会**自动下架**接收方书架上该剧本的已上架条目（批次 27，契约 §34.2 第 3 行 / D43-④）。
     *
     * 本用例改写自批次 27 之前的 `revokingShareLeavesExistingShelfEntryAlone`：旧口径是
     * 「撤回只拦住**新的**上架、不替用户改书架」，新口径改成同一事务内自动下架，
     * 否则「授权已被撤回、剧本却还挂在店里卖」无法收拾。
     *
     * 判据区分：「撤回后不清理书架条目」的错法会留下 `SHELVED`，本断言变红。
     */
    @Test
    void revokingShareAutoUnshelvesExistingShelfEntry() {
        String author = createShopAndLogin("it_sh_7a_" + suffix);
        String recipient = createShopAndLogin("it_sh_7b_" + suffix);
        String scenarioId = createPublishedScenario(author, "先上架再撤回");
        String shareId = shareScenario(scenarioId, author, recipient);
        String shelfId = createBookshelf(recipient, "接收方的书架");
        shelve(recipient, shelfId, scenarioId);

        post("/api/scenarios/" + scenarioId + "/shares/" + shareId + "/revoke", null, author);

        // 条目仍在书架上（不是被删），只是状态落成「已下架」
        assertThat(shelfEntryStatus(recipient, shelfId, scenarioId)).isEqualTo("UNSHELVED");
    }

    /**
     * 接收方有**多个书架**时，撤回要把他名下**每一张**书架上的该剧本条目都下架。
     *
     * 判据区分：「只清第一张书架」或「只清某一张」的错法会被这张多书架断言抓住。
     */
    @Test
    void revokingShareAutoUnshelvesOnEveryRecipientShelf() {
        String author = createShopAndLogin("it_sh_7c_" + suffix);
        String recipient = createShopAndLogin("it_sh_7d_" + suffix);
        String scenarioId = createPublishedScenario(author, "两台书架都上架");
        String shareId = shareScenario(scenarioId, author, recipient);
        String firstShelf = createBookshelf(recipient, "接收方一号书架");
        String secondShelf = createBookshelf(recipient, "接收方二号书架");
        shelve(recipient, firstShelf, scenarioId);
        shelve(recipient, secondShelf, scenarioId);

        post("/api/scenarios/" + scenarioId + "/shares/" + shareId + "/revoke", null, author);

        assertThat(shelfEntryStatus(recipient, firstShelf, scenarioId)).isEqualTo("UNSHELVED");
        assertThat(shelfEntryStatus(recipient, secondShelf, scenarioId)).isEqualTo("UNSHELVED");
    }

    /**
     * 撤回**只清接收方**的书架：作者自己书架上的同一条目必须保持 `SHELVED`。
     *
     * 判据区分：「把剧本在所有书架上一律下架」的错法会把作者自己的条目也清掉 → 本断言变红。
     */
    @Test
    void revokingShareOnlyUnshelvesRecipientShelves() {
        String author = createShopAndLogin("it_sh_7e_" + suffix);
        String recipient = createShopAndLogin("it_sh_7f_" + suffix);
        String scenarioId = createPublishedScenario(author, "作者与接收方各有一台书架");
        String authorShelf = createBookshelf(author, "作者自己的书架");
        shelve(author, authorShelf, scenarioId);
        String shareId = shareScenario(scenarioId, author, recipient);
        String recipientShelf = createBookshelf(recipient, "接收方的书架");
        shelve(recipient, recipientShelf, scenarioId);

        post("/api/scenarios/" + scenarioId + "/shares/" + shareId + "/revoke", null, author);

        assertThat(shelfEntryStatus(author, authorShelf, scenarioId))
                .as("撤回授权只收回接收方，作者自己书架上架不受影响").isEqualTo("SHELVED");
        assertThat(shelfEntryStatus(recipient, recipientShelf, scenarioId)).isEqualTo("UNSHELVED");
    }

    /**
     * 重新分享之后可以**再上架**，并且复用同一行（契约 §34.2：上架是 upsert，唯一约束不变）。
     *
     * 判据区分：`bookshelfScenarioId` 必须与撤回前一致——「清理时删行、再上架插新行」的错法
     * 会换一个新 id → 本断言变红。
     */
    @Test
    void reSharedScenarioCanBeShelvedAgainOnTheSameRow() {
        String author = createShopAndLogin("it_sh_7g_" + suffix);
        String recipient = createShopAndLogin("it_sh_7h_" + suffix);
        String scenarioId = createPublishedScenario(author, "撤回后再授权再上架");
        String shareId = shareScenario(scenarioId, author, recipient);
        String shelfId = createBookshelf(recipient, "接收方的书架");
        shelve(recipient, shelfId, scenarioId);
        String entryIdBeforeRevoke = shelfItem(recipient, shelfId, scenarioId)
                .get("bookshelfScenarioId").toString();

        post("/api/scenarios/" + scenarioId + "/shares/" + shareId + "/revoke", null, author);
        assertThat(shelfEntryStatus(recipient, shelfId, scenarioId)).isEqualTo("UNSHELVED");

        // 重新授权 → 可以再上架
        shareScenario(scenarioId, author, recipient);
        shelve(recipient, shelfId, scenarioId);

        assertThat(shelfEntryStatus(recipient, shelfId, scenarioId)).isEqualTo("SHELVED");
        assertThat(shelfItem(recipient, shelfId, scenarioId).get("bookshelfScenarioId"))
                .as("重新上架必须复用撤回前那一行，不能插新行").isEqualTo(entryIdBeforeRevoke);
    }

    // ---------- 下架 / 再上架 ----------

    @Test
    void delistThenReshelveKeepsASingleRow() {
        String token = createShopAndLogin("it_sh_8_" + suffix);
        String shelfId = createBookshelf(token, "我的书架");
        String scenarioId = createPublishedScenario(token, "反复上架");

        post("/api/bookshelves/" + shelfId + "/scenarios", Map.of("scenarioId", scenarioId), token);
        ResponseEntity<Map> delisted = post(
                "/api/bookshelves/" + shelfId + "/scenarios/" + scenarioId + "/delist", null, token);
        assertThat(data(delisted).get("status")).isEqualTo("UNSHELVED");

        post("/api/bookshelves/" + shelfId + "/scenarios", Map.of("scenarioId", scenarioId), token);

        // 唯一约束 (bookshelf_id, scenario_id) 决定了不能插新行——查库确认只有一行
        Integer rows = jdbc.queryForObject(
                "select count(*) from public.t_bookshelf_scenario where bookshelf_id = ? and scenario_id = ?",
                Integer.class, shelfId, scenarioId);
        assertThat(rows).as("下架再上架必须复用同一行").isEqualTo(1);
    }

    @Test
    void delistMissingEntryIs404() {
        String token = createShopAndLogin("it_sh_9_" + suffix);
        String shelfId = createBookshelf(token, "我的书架");
        String scenarioId = createPublishedScenario(token, "从没上架过");

        ResponseEntity<Map> resp = post(
                "/api/bookshelves/" + shelfId + "/scenarios/" + scenarioId + "/delist", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SHELF_ENTRY_NOT_FOUND.code());
    }

    @Test
    void shelvingMissingScenarioIs404() {
        String token = createShopAndLogin("it_sh_10_" + suffix);
        String shelfId = createBookshelf(token, "我的书架");

        ResponseEntity<Map> resp = post("/api/bookshelves/" + shelfId + "/scenarios",
                Map.of("scenarioId", "it_does_not_exist"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SCENARIO_NOT_FOUND.code());
    }

    // ---------- 可上架列表（校验第 3 条的可见形态）----------

    @Test
    void shelvableListShowsOwnAndSharedButNotUnpublished() {
        String me = createShopAndLogin("it_sh_11a_" + suffix);
        String other = createShopAndLogin("it_sh_11b_" + suffix);

        String ownPublished = createPublishedScenario(me, "自己写的已发布");
        String ownDraft = createScenario(me, "自己写的草稿");
        String sharedToMe = createPublishedScenario(other, "别人分享给我的");
        shareScenario(sharedToMe, other, me);
        String notShared = createPublishedScenario(other, "别人没分享给我的");

        List<Map<String, Object>> list = dataList(get("/api/shelvable-scenarios", me));
        Map<String, String> byId = new java.util.HashMap<>();
        list.forEach(row -> byId.put(row.get("scenarioId").toString(), row.get("source").toString()));

        assertThat(byId).containsEntry(ownPublished, "OWN");
        assertThat(byId).containsEntry(sharedToMe, "SHARED");
        // 草稿不在——上架要求已发布，列表里只给真能上架的东西
        assertThat(byId).doesNotContainKey(ownDraft);
        assertThat(byId).doesNotContainKey(notShared);
    }

    // ---------- 分享：校验第 4 条 ----------

    @Test
    void onlyAuthorCanShare() {
        String author = createShopAndLogin("it_shr_1a_" + suffix);
        String other = createShopAndLogin("it_shr_1b_" + suffix);
        String target = createShopAndLogin("it_shr_1c_" + suffix);
        String scenarioId = createPublishedScenario(author, "只有作者能分享");

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/shares",
                Map.of("toUserId", userIdOf(target)), other);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    @Test
    void cannotShareToSelfOrToPlayer() {
        String author = createShopAndLogin("it_shr_2_" + suffix);
        String player = createUserAndLogin("it_shr_2p_" + suffix, Roles.PLAYER);
        String scenarioId = createPublishedScenario(author, "分享目标校验");

        ResponseEntity<Map> toSelf = post("/api/scenarios/" + scenarioId + "/shares",
                Map.of("toUserId", userIdOf(author)), author);
        assertThat(toSelf.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<Map> toPlayer = post("/api/scenarios/" + scenarioId + "/shares",
                Map.of("toUserId", userIdOf(player)), author);
        assertThat(toPlayer.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    /** 撤回之后再分享给同一个人，**不能插新行**（唯一约束 (scenario_id, to_user_id)）。 */
    @Test
    void revokedShareIsReactivatedNotDuplicated() {
        String author = createShopAndLogin("it_shr_3a_" + suffix);
        String recipient = createShopAndLogin("it_shr_3b_" + suffix);
        String scenarioId = createPublishedScenario(author, "撤回再分享");
        String shareId = shareScenario(scenarioId, author, recipient);
        post("/api/scenarios/" + scenarioId + "/shares/" + shareId + "/revoke", null, author);

        shareScenario(scenarioId, author, recipient);

        Integer rows = jdbc.queryForObject(
                "select count(*) from public.t_scenario_share where scenario_id = ? and to_user_id = ?",
                Integer.class, scenarioId, userIdOf(recipient));
        assertThat(rows).as("撤回后重新分享必须复用同一行").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select status from public.t_scenario_share where scenario_id = ? and to_user_id = ?",
                String.class, scenarioId, userIdOf(recipient))).isEqualTo("ACTIVE");
    }

    // ---------- 与「转让」的交互 ----------

    /**
     * **转让剧本后，旧作者给出的分享立即失效**——这是应用层校验第 4 条
     * （「分享者必须是剧本作者」）在**读取时**的判定，不依赖有没有清理过数据。
     */
    @Test
    void transferMakesOldSharesIneffective() {
        String author = createShopAndLogin("it_shr_4a_" + suffix);
        String recipient = createShopAndLogin("it_shr_4b_" + suffix);
        String newOwner = createShopAndLogin("it_shr_4c_" + suffix);
        String scenarioId = createPublishedScenario(author, "分享后转让");
        shareScenario(scenarioId, author, recipient);
        post("/api/scenarios/" + scenarioId + "/transfer",
                Map.of("toUserId", userIdOf(newOwner)), author);

        // 接收方虽然手里还有那条分享记录，但分享者已经不是作者了 → 上架被拒
        String shelfId = createBookshelf(recipient, "接收方的书架");
        ResponseEntity<Map> resp = post("/api/bookshelves/" + shelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), recipient);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SCENARIO_NOT_SHELVABLE.code());
    }

    /**
     * 转让时还**顺手把旧分享标记成「已撤回」**——但这是**数据卫生，不是拦截**。
     *
     * 拦截在上面那条用例里（读取时判定），所以**删掉清理代码，那条用例照样绿**。
     * 只有这条查库断言能验到清理本身。
     */
    @Test
    void transferMarksOldSharesRevokedInStorage() {
        String author = createShopAndLogin("it_shr_5a_" + suffix);
        String recipient = createShopAndLogin("it_shr_5b_" + suffix);
        String newOwner = createShopAndLogin("it_shr_5c_" + suffix);
        String scenarioId = createPublishedScenario(author, "转让要作废旧分享");
        shareScenario(scenarioId, author, recipient);

        post("/api/scenarios/" + scenarioId + "/transfer",
                Map.of("toUserId", userIdOf(newOwner)), author);

        assertThat(jdbc.queryForObject(
                "select status from public.t_scenario_share where scenario_id = ? and to_user_id = ?",
                String.class, scenarioId, userIdOf(recipient)))
                .as("转让后旧分享必须落成已撤回").isEqualTo("REVOKED");
    }

    /**
     * 转让剧本会**自动下架除新作者外**所有书架上的已上架条目（批次 27，契约 §34.2 第 4 行 / D43-④）。
     *
     * 覆盖面：旧作者的条目、两个接收方的条目都要落成 `UNSHELVED`；新作者名下的条目
     * **保留 `SHELVED`**（转让之后那就是他的内容）；同一事务里旧分享仍是 `REVOKED`。
     *
     * 判据区分：
     * - 「转让后不清理书架条目」的错法 → 旧作者 / 接收方的断言变红；
     * - 「连同新作者一起清」的错法 → 新作者保留断言变红；
     * - 「转让没有顺手作废旧分享」的错法 → 分享状态断言变红（与清理是同一事务的两半）。
     */
    @Test
    void transferringScenarioAutoUnshelvesEveryShelfExceptNewOwner() {
        String author = createShopAndLogin("it_shr_7a_" + suffix);
        String recipient = createShopAndLogin("it_shr_7b_" + suffix);
        String otherRecipient = createShopAndLogin("it_shr_7c_" + suffix);
        String newOwner = createShopAndLogin("it_shr_7d_" + suffix);
        String scenarioId = createPublishedScenario(author, "转让后自动下架");

        // 转让前：作者、两个接收方、以及"后来的新作者"都在自己书架上架了这个剧本
        shareScenario(scenarioId, author, recipient);
        shareScenario(scenarioId, author, otherRecipient);
        shareScenario(scenarioId, author, newOwner);
        String authorShelf = createBookshelf(author, "作者的书架");
        shelve(author, authorShelf, scenarioId);
        String recipientShelf = createBookshelf(recipient, "接收方甲的书架");
        shelve(recipient, recipientShelf, scenarioId);
        String otherRecipientShelf = createBookshelf(otherRecipient, "接收方乙的书架");
        shelve(otherRecipient, otherRecipientShelf, scenarioId);
        String newOwnerShelf = createBookshelf(newOwner, "新作者的书架");
        shelve(newOwner, newOwnerShelf, scenarioId);

        post("/api/scenarios/" + scenarioId + "/transfer",
                Map.of("toUserId", userIdOf(newOwner)), author);

        assertThat(shelfEntryStatus(author, authorShelf, scenarioId))
                .as("旧作者书架上的条目必须自动下架").isEqualTo("UNSHELVED");
        assertThat(shelfEntryStatus(recipient, recipientShelf, scenarioId))
                .as("接收方甲的条目必须自动下架").isEqualTo("UNSHELVED");
        assertThat(shelfEntryStatus(otherRecipient, otherRecipientShelf, scenarioId))
                .as("接收方乙的条目必须自动下架").isEqualTo("UNSHELVED");
        assertThat(shelfEntryStatus(newOwner, newOwnerShelf, scenarioId))
                .as("新作者名下的条目保留上架有效").isEqualTo("SHELVED");
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_scenario_share where scenario_id = ? and status = 'REVOKED'",
                Integer.class, scenarioId))
                .as("转让时旧分享必须与自动下架一起作废").isEqualTo(3);
    }

    /**
     * 把「转让时顺手作废旧分享」那一步**人为撤销**（用 SQL 把状态改回 `ACTIVE`），
     * 接收方**仍然上不了架**。
     *
     * 为什么需要这条：`transferMakesOldSharesIneffective` 其实验不到「读取时判定」这一层——
     * 转让时的清理已经把状态改成 `REVOKED` 了，光靠状态过滤就拦得住。
     * 只有把清理结果撤掉，才逼出真正的那一层：**分享者必须等于剧本当前作者**（应用层校验第 4 条）。
     */
    @Test
    void transferEnforcementDoesNotDependOnCleanup() {
        String author = createShopAndLogin("it_shr_6a_" + suffix);
        String recipient = createShopAndLogin("it_shr_6b_" + suffix);
        String newOwner = createShopAndLogin("it_shr_6c_" + suffix);
        String scenarioId = createPublishedScenario(author, "把清理撤掉也要拦得住");
        shareScenario(scenarioId, author, recipient);
        post("/api/scenarios/" + scenarioId + "/transfer",
                Map.of("toUserId", userIdOf(newOwner)), author);

        // 人为把清理的结果改回去：这条分享现在状态是「有效」，但分享者已经不是作者了
        jdbc.update("update public.t_scenario_share set status = 'ACTIVE' "
                + "where scenario_id = ? and to_user_id = ?", scenarioId, userIdOf(recipient));

        String shelfId = createBookshelf(recipient, "接收方的书架");
        ResponseEntity<Map> resp = post("/api/bookshelves/" + shelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), recipient);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SCENARIO_NOT_SHELVABLE.code());
    }

    // ---------- 辅助 ----------

    private String createBookshelf(String token, String name) {
        ResponseEntity<Map> resp = post("/api/bookshelves", Map.of("bookshelfName", name), token);
        assertThat(resp.getStatusCode()).as("建书架应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("bookshelfId").toString();
    }

    private void shelve(String token, String shelfId, String scenarioId) {
        ResponseEntity<Map> resp = post("/api/bookshelves/" + shelfId + "/scenarios",
                Map.of("scenarioId", scenarioId), token);
        assertThat(resp.getStatusCode()).as("上架应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 从书架详情里取出某个剧本的条目。失败信息带上实测 items，方便定位是"没行"还是"状态不对"。 */
    private Map<String, Object> shelfItem(String token, String shelfId, String scenarioId) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items =
                (List<Map<String, Object>>) data(get("/api/bookshelves/" + shelfId, token)).get("items");
        return items.stream()
                .filter(row -> scenarioId.equals(row.get("scenarioId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "书架 " + shelfId + " 上没有剧本 " + scenarioId + " 的条目，实测 items：" + items));
    }

    private String shelfEntryStatus(String token, String shelfId, String scenarioId) {
        return shelfItem(token, shelfId, scenarioId).get("status").toString();
    }

    private String createScenario(String token, String name) {
        ResponseEntity<Map> resp = post("/api/scenarios", Map.of("scenarioName", name), token);
        assertThat(resp.getStatusCode()).as("建剧本应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("scenarioId").toString();
    }

    private String createPublishedScenario(String token, String name) {
        String scenarioId = createScenario(token, name);
        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/publish", null, token);
        assertThat(resp.getStatusCode()).as("发布剧本应当成功").isEqualTo(HttpStatus.OK);
        return scenarioId;
    }

    private String shareScenario(String scenarioId, String fromToken, String toToken) {
        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/shares",
                Map.of("toUserId", userIdOf(toToken)), fromToken);
        assertThat(resp.getStatusCode()).as("分享应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("shareId").toString();
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }
}

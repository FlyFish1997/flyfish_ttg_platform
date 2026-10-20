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
 * 内容链的端到端测试：剧本与章节。
 *
 * 这是**应用层校验第 16 条**（只有店家与管理员能创建内容）第一次真正落地的地方——
 * 无外键 + 校验写在服务层这套模式，从这里开始被验证。
 */
class ScenarioFlowTest extends AbstractApiTest {

    // ---------- 创建：谁能建 ----------

    @Test
    void shopCanCreateScenario() {
        String token = createShopAndLogin("it_sc_shop_" + suffix);

        ResponseEntity<Map> resp = post("/api/scenarios",
                Map.of("scenarioName", "测试剧本", "scenarioSummary", "简介"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("scenarioName")).isEqualTo("测试剧本");
        assertThat(body.get("status")).isEqualTo("DRAFT");
        // 创建人由服务端填，不是请求里给的
        assertThat(body.get("creatorId")).isNotNull();
    }

    /** **校验第 16 条**：玩家不能创建剧本。 */
    @Test
    void playerCannotCreateScenario() {
        String token = createUserAndLogin("it_sc_player_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> resp = post("/api/scenarios", Map.of("scenarioName", "玩家想建的剧本"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
    }

    /** 管理员是特殊的店家（决策 24），所以能创建内容。 */
    @Test
    void adminCanCreateScenario() {
        String token = createUserAndLogin("it_sc_admin_" + suffix, Roles.ADMIN);

        ResponseEntity<Map> resp = post("/api/scenarios", Map.of("scenarioName", "管理员建的剧本"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void anonymousCannotCreateScenario() {
        ResponseEntity<Map> resp = post("/api/scenarios", Map.of("scenarioName", "匿名"), null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void blankNameIsRejected() {
        String token = createShopAndLogin("it_sc_blank_" + suffix);

        ResponseEntity<Map> resp = post("/api/scenarios", Map.of("scenarioName", "  "), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    // ---------- 归属：只能改自己的 ----------

    @Test
    void otherShopCannotUpdateScenario() {
        String owner = createShopAndLogin("it_sc_owner_" + suffix);
        String other = createShopAndLogin("it_sc_other_" + suffix);
        String scenarioId = createScenario(owner, "归属测试");

        ResponseEntity<Map> resp = put("/api/scenarios/" + scenarioId,
                Map.of("scenarioName", "被改了"), other);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        // 40302「只能修改自己创建的内容」——与 40300「不是店家」区分开，前端才能给不同提示
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    @Test
    void ownerCanUpdateScenario() {
        String owner = createShopAndLogin("it_sc_own2_" + suffix);
        String scenarioId = createScenario(owner, "原名");

        ResponseEntity<Map> resp = put("/api/scenarios/" + scenarioId,
                Map.of("scenarioName", "新名", "scenarioSummary", "新简介"), owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("scenarioName")).isEqualTo("新名");
    }

    @Test
    void updatingMissingScenarioIs404() {
        String owner = createShopAndLogin("it_sc_miss_" + suffix);

        ResponseEntity<Map> resp = put("/api/scenarios/it_does_not_exist",
                Map.of("scenarioName", "x"), owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SCENARIO_NOT_FOUND.code());
    }

    // ---------- 状态流转 ----------

    @Test
    void ownerCanPublishThenArchive() {
        String owner = createShopAndLogin("it_sc_pub_" + suffix);
        String scenarioId = createScenario(owner, "状态流转");

        ResponseEntity<Map> published = post("/api/scenarios/" + scenarioId + "/publish", null, owner);
        assertThat(published.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(published).get("status")).isEqualTo("PUBLISHED");

        ResponseEntity<Map> archived = post("/api/scenarios/" + scenarioId + "/archive", null, owner);
        assertThat(archived.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(archived).get("status")).isEqualTo("ARCHIVED");
    }

    /** 已发布的不能再发布一次——状态流转只走单向。 */
    @Test
    void publishingTwiceIsRejected() {
        String owner = createShopAndLogin("it_sc_dup_" + suffix);
        String scenarioId = createScenario(owner, "重复发布");
        post("/api/scenarios/" + scenarioId + "/publish", null, owner);

        ResponseEntity<Map> again = post("/api/scenarios/" + scenarioId + "/publish", null, owner);

        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getBody().get("code")).isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
    }

    /** 草稿不能直接归档（口径是「草稿 → 已发布 → 已归档」，见 Q-52）。 */
    @Test
    void draftCannotBeArchived() {
        String owner = createShopAndLogin("it_sc_draft_" + suffix);
        String scenarioId = createScenario(owner, "草稿归档");

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/archive", null, owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
    }

    // ---------- 章节 ----------

    @Test
    void ownerCanAddChaptersAndListThemWithoutContent() {
        String owner = createShopAndLogin("it_ch_owner_" + suffix);
        String scenarioId = createScenario(owner, "章节测试");

        post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文一"), owner);
        post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 2, "chapterName", "第二章", "chapterContent", "正文二"), owner);

        ResponseEntity<Map> list = get("/api/scenarios/" + scenarioId + "/chapters", owner);
        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);

        List<Map<String, Object>> chapters = dataList(list);
        assertThat(chapters).hasSize(2);
        assertThat(chapters.get(0).get("chapterNo")).isEqualTo(1);
        // 列表**必须不带正文**——一章两万字，带上纯属自伤
        assertThat(chapters.get(0)).doesNotContainKey("chapterContent");
        assertThat(chapters.get(0).get("contentLength")).isEqualTo(3);
    }

    @Test
    void chapterDetailContainsContent() {
        String owner = createShopAndLogin("it_ch_detail_" + suffix);
        String scenarioId = createScenario(owner, "章节详情");
        String chapterId = createChapter(owner, scenarioId, 1, "第一章", "这是正文");

        ResponseEntity<Map> resp = get("/api/chapters/" + chapterId, owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("chapterContent")).isEqualTo("这是正文");
    }

    /** 章节序号在同一剧本内唯一——唯一约束拦得住，且错误码是人话。 */
    @Test
    void duplicateChapterNoIsRejected() {
        String owner = createShopAndLogin("it_ch_dup_" + suffix);
        String scenarioId = createScenario(owner, "重复序号");
        createChapter(owner, scenarioId, 1, "第一章", "正文");

        ResponseEntity<Map> again = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "又一个第一章"), owner);

        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getBody().get("code")).isEqualTo(ErrorCode.CHAPTER_NO_TAKEN.code());
    }

    /** 反过来的守卫：不同剧本当然可以都有「第 1 章」。 */
    @Test
    void sameChapterNoInDifferentScenariosIsFine() {
        String owner = createShopAndLogin("it_ch_two_" + suffix);
        String a = createScenario(owner, "剧本甲");
        String b = createScenario(owner, "剧本乙");

        assertThat(createChapter(owner, a, 1, "第一章", "甲")).isNotNull();
        assertThat(createChapter(owner, b, 1, "第一章", "乙")).isNotNull();
    }

    /** 正文上限 20000：正好放行，20001 被应用层拦下（库那一层是最后防线，不能静默截断）。 */
    @Test
    void chapterContentLengthBoundary() {
        String owner = createShopAndLogin("it_ch_len_" + suffix);
        String scenarioId = createScenario(owner, "长度边界");

        ResponseEntity<Map> ok = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "两万字", "chapterContent", "字".repeat(20000)), owner);
        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> tooLong = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 2, "chapterName", "超长", "chapterContent", "字".repeat(20001)), owner);
        assertThat(tooLong.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(tooLong.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    /** 给不存在的剧本加章节 → 404，而不是"建成功了但挂在一个不存在的剧本上"（校验第 8 条）。 */
    @Test
    void cannotAddChapterToMissingScenario() {
        String owner = createShopAndLogin("it_ch_miss_" + suffix);

        ResponseEntity<Map> resp = post("/api/scenarios/it_does_not_exist/chapters",
                Map.of("chapterNo", 1, "chapterName", "孤儿章节"), owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.SCENARIO_NOT_FOUND.code());
    }

    /** 别人不能往我的剧本里加章节。 */
    @Test
    void otherShopCannotAddChapter() {
        String owner = createShopAndLogin("it_ch_own_" + suffix);
        String other = createShopAndLogin("it_ch_oth_" + suffix);
        String scenarioId = createScenario(owner, "别人的剧本");

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "插一脚"), other);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    @Test
    void chapterCanBePublished() {
        String owner = createShopAndLogin("it_ch_pub_" + suffix);
        String scenarioId = createScenario(owner, "章节发布");
        String chapterId = createChapter(owner, scenarioId, 1, "第一章", "正文");

        ResponseEntity<Map> resp = post("/api/chapters/" + chapterId + "/publish", null, owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("PUBLISHED");
    }

    /** 「我的剧本」只包含自己创建的——别人的不能出现在列表里。 */
    @Test
    void myScenariosOnlyContainMine() {
        String mine = createShopAndLogin("it_sc_mine_" + suffix);
        String theirs = createShopAndLogin("it_sc_theirs_" + suffix);
        String myScenarioId = createScenario(mine, "我的剧本");
        String theirScenarioId = createScenario(theirs, "别人的剧本");

        List<String> ids = dataList(get("/api/scenarios/mine", mine)).stream()
                .map(row -> row.get("scenarioId").toString())
                .toList();

        assertThat(ids).contains(myScenarioId);
        assertThat(ids).doesNotContain(theirScenarioId);
    }

    // ---------- 可见性（Q-53：拥有者看全部，其他人只看已发布）----------

    @Test
    void draftScenarioIsInvisibleToOthers() {
        String owner = createShopAndLogin("it_vis_o1_" + suffix);
        String other = createShopAndLogin("it_vis_x1_" + suffix);
        String scenarioId = createScenario(owner, "草稿不可见");

        assertThat(get("/api/scenarios/" + scenarioId, owner).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<Map> asOther = get("/api/scenarios/" + scenarioId, other);
        // 404 而不是 403 —— 403 等于承认"这东西存在"，而草稿的存在本身就不该被外人知道
        assertThat(asOther.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(asOther.getBody().get("code")).isEqualTo(ErrorCode.SCENARIO_NOT_FOUND.code());
    }

    @Test
    void publishedScenarioIsVisibleToOthers() {
        String owner = createShopAndLogin("it_vis_o2_" + suffix);
        String other = createShopAndLogin("it_vis_x2_" + suffix);
        String scenarioId = createScenario(owner, "已发布可见");
        post("/api/scenarios/" + scenarioId + "/publish", null, owner);

        assertThat(get("/api/scenarios/" + scenarioId, other).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /** 「其他人只能看到已发布」——**已归档不在其列**。 */
    @Test
    void archivedScenarioIsInvisibleToOthers() {
        String owner = createShopAndLogin("it_vis_o3_" + suffix);
        String other = createShopAndLogin("it_vis_x3_" + suffix);
        String scenarioId = createScenario(owner, "已归档不可见");
        post("/api/scenarios/" + scenarioId + "/publish", null, owner);
        post("/api/scenarios/" + scenarioId + "/archive", null, owner);

        assertThat(get("/api/scenarios/" + scenarioId, other).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(get("/api/scenarios/" + scenarioId, owner).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void othersOnlySeePublishedChapters() {
        String owner = createShopAndLogin("it_vis_o4_" + suffix);
        String other = createShopAndLogin("it_vis_x4_" + suffix);
        String scenarioId = createScenario(owner, "章节可见性");
        // 批次 27（D43-①，契约 §34.2 第 1 行）：发布剧本的前置是「章节全部已发布」，
        // 所以先建两章 → 逐章发布 → 再发布剧本。
        String publishedOne = createChapter(owner, scenarioId, 1, "已发布章一", "正文一");
        String publishedTwo = createChapter(owner, scenarioId, 2, "已发布章二", "正文二");
        post("/api/chapters/" + publishedOne + "/publish", null, owner);
        post("/api/chapters/" + publishedTwo + "/publish", null, owner);
        post("/api/scenarios/" + scenarioId + "/publish", null, owner);
        // 效力边界①：发布后新增的草稿章节不拦发布动作，但它对其他人仍然不可见
        String draftChapter = createChapter(owner, scenarioId, 3, "草稿章", "正文三");

        // 拥有者看得到全部（两章已发布 + 一章草稿）
        assertThat(dataList(get("/api/scenarios/" + scenarioId + "/chapters", owner))).hasSize(3);

        // 其他人只看得到已发布那两章
        List<Map<String, Object>> visible = dataList(get("/api/scenarios/" + scenarioId + "/chapters", other));
        assertThat(visible).hasSize(2);
        assertThat(visible.stream().map(row -> row.get("chapterId").toString()).toList())
                .containsExactly(publishedOne, publishedTwo);

        // 草稿章节的详情对其他人是 404
        assertThat(get("/api/chapters/" + draftChapter, other).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    /** 剧本没发布时，它的章节列表对其他人也应当是 404（剧本都看不到，章节更不该看到）。 */
    @Test
    void chaptersOfDraftScenarioAreInvisibleToOthers() {
        String owner = createShopAndLogin("it_vis_o5_" + suffix);
        String other = createShopAndLogin("it_vis_x5_" + suffix);
        String scenarioId = createScenario(owner, "草稿剧本的章节");
        String chapterId = createChapter(owner, scenarioId, 1, "第一章", "正文");

        assertThat(get("/api/scenarios/" + scenarioId + "/chapters", other).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(get("/api/chapters/" + chapterId, other).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ---------- 状态回退（Q-52：状态可回退）----------

    @Test
    void publishedScenarioCanBeRevertedToDraft() {
        String owner = createShopAndLogin("it_rev_1_" + suffix);
        String other = createShopAndLogin("it_rev_1x_" + suffix);
        String scenarioId = createScenario(owner, "回退测试");
        post("/api/scenarios/" + scenarioId + "/publish", null, owner);
        assertThat(get("/api/scenarios/" + scenarioId, other).getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/unpublish", null, owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("DRAFT");
        // 可见性跟着状态走：回退成草稿后，别人又看不到了
        assertThat(get("/api/scenarios/" + scenarioId, other).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void archivedScenarioCanBeRestored() {
        String owner = createShopAndLogin("it_rev_2_" + suffix);
        String scenarioId = createScenario(owner, "恢复测试");
        post("/api/scenarios/" + scenarioId + "/publish", null, owner);
        post("/api/scenarios/" + scenarioId + "/archive", null, owner);

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/unarchive", null, owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("PUBLISHED");
    }

    @Test
    void draftCannotBeUnpublished() {
        String owner = createShopAndLogin("it_rev_3_" + suffix);
        String scenarioId = createScenario(owner, "草稿撤回");

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/unpublish", null, owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
    }

    /**
     * 状态图是「草稿 ←→ 已发布 ←→ 已归档」，**相邻之间才可走**。
     * 所以已归档不能直接撤回成草稿——要先恢复成已发布，再撤回。
     */
    @Test
    void archivedCannotBeUnpublishedDirectly() {
        String owner = createShopAndLogin("it_rev_4_" + suffix);
        String scenarioId = createScenario(owner, "归档不能直接撤回");
        post("/api/scenarios/" + scenarioId + "/publish", null, owner);
        post("/api/scenarios/" + scenarioId + "/archive", null, owner);

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/unpublish", null, owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void chapterCanBeUnpublished() {
        String owner = createShopAndLogin("it_rev_5_" + suffix);
        String scenarioId = createScenario(owner, "章节回退");
        String chapterId = createChapter(owner, scenarioId, 1, "第一章", "正文");
        post("/api/chapters/" + chapterId + "/publish", null, owner);

        ResponseEntity<Map> resp = post("/api/chapters/" + chapterId + "/unpublish", null, owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("status")).isEqualTo("DRAFT");
    }

    // ---------- 转让（Q-51 / Q-54：即刻生效、章节跟随）----------

    @Test
    void transferMovesOwnershipImmediatelyAndChaptersFollow() {
        String from = createShopAndLogin("it_tr_a1_" + suffix);
        String to = createShopAndLogin("it_tr_b1_" + suffix);
        String scenarioId = createScenario(from, "待转让");
        String chapterId = createChapter(from, scenarioId, 1, "第一章", "正文");
        // 批次 27（契约 §34.2 第 1 行）：剧本发布前置要求章节全部已发布
        post("/api/chapters/" + chapterId + "/publish", null, from);
        post("/api/scenarios/" + scenarioId + "/publish", null, from);

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/transfer",
                Map.of("toUserId", userIdOf(to)), from);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("creatorId")).isEqualTo(userIdOf(to));

        // 新拥有者能改剧本，也能改它下面的章节——**章节跟随**，不是只换了剧本的表头
        assertThat(put("/api/scenarios/" + scenarioId, Map.of("scenarioName", "改名"), to).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(put("/api/chapters/" + chapterId, Map.of("chapterName", "改章节名"), to).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 原拥有者立刻失去修改权
        assertThat(put("/api/scenarios/" + scenarioId, Map.of("scenarioName", "还想改"), from).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(put("/api/chapters/" + chapterId, Map.of("chapterName", "还想改"), from).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        // **数据也要跟着改**，只换剧本的表头不算数。
        //
        // 这条断言不能省：上面那些权限断言**照不到**这里的同步——章节的权限判定看的是
        // 剧本的创建者，所以就算不更新章节的 creatorId，新拥有者照样改得动。
        // 真正会露馅的是数据本身：剧本归了新店、章节却还记着老店。
        assertThat(jdbc.queryForObject(
                "select creator_id from public.t_chapter where chapter_id = ?", String.class, chapterId))
                .as("章节的创建人必须随剧本一起改").isEqualTo(userIdOf(to));
    }

    /** 转让之后，可见性也跟着走：内容回退成草稿，只有**新**拥有者看得到。 */
    @Test
    void afterTransferOnlyNewOwnerSeesDraft() {
        String from = createShopAndLogin("it_tr_a2_" + suffix);
        String to = createShopAndLogin("it_tr_b2_" + suffix);
        String scenarioId = createScenario(from, "转让后可见性");
        post("/api/scenarios/" + scenarioId + "/publish", null, from);
        post("/api/scenarios/" + scenarioId + "/transfer", Map.of("toUserId", userIdOf(to)), from);
        post("/api/scenarios/" + scenarioId + "/unpublish", null, to);

        assertThat(get("/api/scenarios/" + scenarioId, to).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/api/scenarios/" + scenarioId, from).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    /** 只有已发布的内容能转让（Q-51）。 */
    @Test
    void draftCannotBeTransferred() {
        String from = createShopAndLogin("it_tr_d1_" + suffix);
        String to = createShopAndLogin("it_tr_d2_" + suffix);
        String scenarioId = createScenario(from, "草稿不能转让");

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/transfer",
                Map.of("toUserId", userIdOf(to)), from);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED.code());
    }

    @Test
    void archivedCannotBeTransferred() {
        String from = createShopAndLogin("it_tr_e1_" + suffix);
        String to = createShopAndLogin("it_tr_e2_" + suffix);
        String scenarioId = createScenario(from, "已归档不能转让");
        post("/api/scenarios/" + scenarioId + "/publish", null, from);
        post("/api/scenarios/" + scenarioId + "/archive", null, from);

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/transfer",
                Map.of("toUserId", userIdOf(to)), from);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    /** 接收方必须是店家——转给玩家不行。 */
    @Test
    void cannotTransferToPlayer() {
        String from = createShopAndLogin("it_tr_p1_" + suffix);
        String playerToken = createUserAndLogin("it_tr_p2_" + suffix, Roles.PLAYER);
        String scenarioId = createScenario(from, "转给玩家");
        post("/api/scenarios/" + scenarioId + "/publish", null, from);

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/transfer",
                Map.of("toUserId", userIdOf(playerToken)), from);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    @Test
    void onlyOwnerCanInitiateTransfer() {
        String owner = createShopAndLogin("it_tr_o1_" + suffix);
        String other = createShopAndLogin("it_tr_o2_" + suffix);
        String scenarioId = createScenario(owner, "别人不能转让我的");
        post("/api/scenarios/" + scenarioId + "/publish", null, owner);

        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/transfer",
                Map.of("toUserId", userIdOf(other)), other);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    // ---------- 独立章节（Q-55：先于剧本创建，之后才被剧本使用）----------

    @Test
    void standaloneChapterCanBeCreatedWithoutScenario() {
        String token = createShopAndLogin("it_sa_1_" + suffix);

        ResponseEntity<Map> resp = post("/api/chapters",
                Map.of("chapterName", "还没归属的章节", "chapterContent", "正文"), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        // 「未构成剧本」就是靠这两个空值表达的
        assertThat(body.get("scenarioId")).isNull();
        assertThat(body.get("chapterNo")).isNull();
        assertThat(body.get("status")).isEqualTo("DRAFT");
    }

    @Test
    void standaloneChaptersAppearInMine() {
        String token = createShopAndLogin("it_sa_2_" + suffix);
        String chapterId = createStandaloneChapter(token, "独立的一章");

        List<String> ids = dataList(get("/api/chapters/mine", token)).stream()
                .map(row -> row.get("chapterId").toString())
                .toList();

        assertThat(ids).contains(chapterId);
    }

    @Test
    void standaloneChapterCanBeAttachedToOwnScenario() {
        String token = createShopAndLogin("it_sa_3_" + suffix);
        String scenarioId = createScenario(token, "接收独立章节");
        String chapterId = createStandaloneChapter(token, "准备挂载");

        ResponseEntity<Map> resp = post("/api/chapters/" + chapterId + "/attach",
                Map.of("scenarioId", scenarioId, "chapterNo", 1), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("scenarioId")).isEqualTo(scenarioId);
        assertThat(data(resp).get("chapterNo")).isEqualTo(1);
        // 挂上去之后就出现在剧本的章节列表里了
        assertThat(dataList(get("/api/scenarios/" + scenarioId + "/chapters", token))).hasSize(1);
    }

    @Test
    void cannotAttachToSomeoneElsesScenario() {
        String owner = createShopAndLogin("it_sa_4a_" + suffix);
        String other = createShopAndLogin("it_sa_4b_" + suffix);
        String scenarioId = createScenario(owner, "别人的剧本");
        String chapterId = createStandaloneChapter(other, "想塞进去");

        ResponseEntity<Map> resp = post("/api/chapters/" + chapterId + "/attach",
                Map.of("scenarioId", scenarioId, "chapterNo", 1), other);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    @Test
    void attachedChapterCannotBeAttachedAgain() {
        String token = createShopAndLogin("it_sa_5_" + suffix);
        String scenarioId = createScenario(token, "重复挂载");
        String chapterId = createStandaloneChapter(token, "挂一次就好");
        post("/api/chapters/" + chapterId + "/attach",
                Map.of("scenarioId", scenarioId, "chapterNo", 1), token);

        ResponseEntity<Map> resp = post("/api/chapters/" + chapterId + "/attach",
                Map.of("scenarioId", scenarioId, "chapterNo", 2), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void attachingWithDuplicateChapterNoIsRejected() {
        String token = createShopAndLogin("it_sa_6_" + suffix);
        String scenarioId = createScenario(token, "序号冲突");
        createChapter(token, scenarioId, 1, "已有的第一章", "正文");
        String chapterId = createStandaloneChapter(token, "也想当第一章");

        ResponseEntity<Map> resp = post("/api/chapters/" + chapterId + "/attach",
                Map.of("scenarioId", scenarioId, "chapterNo", 1), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.CHAPTER_NO_TAKEN.code());
    }

    /**
     * **独立章节的归属看它自己的 `creator_id`**（没有剧本可依附）——
     * 转让之后原主人立刻失效。这与「已构成剧本的章节归属看剧本」是两条不同的分支。
     */
    @Test
    void standaloneChapterOwnershipFollowsItsOwnCreator() {
        String from = createShopAndLogin("it_sa_7a_" + suffix);
        String to = createShopAndLogin("it_sa_7b_" + suffix);
        String chapterId = createStandaloneChapter(from, "待转让的独立章节");
        post("/api/chapters/" + chapterId + "/publish", null, from);

        ResponseEntity<Map> resp = post("/api/chapters/" + chapterId + "/transfer",
                Map.of("toUserId", userIdOf(to)), from);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(put("/api/chapters/" + chapterId, Map.of("chapterName", "新主人改名"), to).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(put("/api/chapters/" + chapterId, Map.of("chapterName", "老主人改名"), from).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    /** **已构成剧本的章节不能单独转让**——否则会出现「章节归 A、它的剧本归 B」这种自相矛盾。 */
    @Test
    void attachedChapterCannotBeTransferredAlone() {
        String owner = createShopAndLogin("it_sa_8a_" + suffix);
        String to = createShopAndLogin("it_sa_8b_" + suffix);
        String scenarioId = createScenario(owner, "有自己的剧本");
        String chapterId = createChapter(owner, scenarioId, 1, "第一章", "正文");
        // 批次 27（契约 §34.2 第 1 行）：先发布章节，再发布剧本（前置顺序不能反）
        post("/api/chapters/" + chapterId + "/publish", null, owner);
        post("/api/scenarios/" + scenarioId + "/publish", null, owner);

        ResponseEntity<Map> resp = post("/api/chapters/" + chapterId + "/transfer",
                Map.of("toUserId", userIdOf(to)), owner);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    /** 独立章节的可见性同样跟着状态走（Q-53）：草稿别人看不到，发布后才看得到。 */
    @Test
    void standaloneChapterVisibilityFollowsStatus() {
        String owner = createShopAndLogin("it_sa_9a_" + suffix);
        String other = createShopAndLogin("it_sa_9b_" + suffix);
        String chapterId = createStandaloneChapter(owner, "可见性");

        assertThat(get("/api/chapters/" + chapterId, other).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        post("/api/chapters/" + chapterId + "/publish", null, owner);

        assertThat(get("/api/chapters/" + chapterId, other).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    // ---------- 摘除（Q-56：已挂载的章节可以摘下来变回独立章节）----------

    @Test
    void attachedChapterCanBeDetached() {
        String token = createShopAndLogin("it_dt_1_" + suffix);
        String scenarioId = createScenario(token, "会被摘掉一章");
        String chapterId = createChapter(token, scenarioId, 1, "第一章", "正文");

        ResponseEntity<Map> resp = post("/api/chapters/" + chapterId + "/detach", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(resp);
        assertThat(body.get("scenarioId")).isNull();
        assertThat(body.get("chapterNo")).isNull();

        // 从剧本的章节列表里消失了……
        assertThat(dataList(get("/api/scenarios/" + scenarioId + "/chapters", token))).isEmpty();
        // ……回到了「我的独立章节」里
        List<String> standalone = dataList(get("/api/chapters/mine", token)).stream()
                .map(row -> row.get("chapterId").toString())
                .toList();
        assertThat(standalone).contains(chapterId);
    }

    /** 摘除**不改变归属人**：摘完还是同一个人改得动。 */
    @Test
    void detachKeepsTheSameOwner() {
        String token = createShopAndLogin("it_dt_2_" + suffix);
        String scenarioId = createScenario(token, "归属不变");
        String chapterId = createChapter(token, scenarioId, 1, "第一章", "正文");

        post("/api/chapters/" + chapterId + "/detach", null, token);

        assertThat(put("/api/chapters/" + chapterId, Map.of("chapterName", "摘完还能改"), token).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    /** 摘下来之后还能再挂回去（往返）。 */
    @Test
    void detachedChapterCanBeAttachedAgain() {
        String token = createShopAndLogin("it_dt_3_" + suffix);
        String scenarioId = createScenario(token, "往返");
        String chapterId = createChapter(token, scenarioId, 1, "第一章", "正文");
        post("/api/chapters/" + chapterId + "/detach", null, token);

        ResponseEntity<Map> resp = post("/api/chapters/" + chapterId + "/attach",
                Map.of("scenarioId", scenarioId, "chapterNo", 5), token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(resp).get("chapterNo")).isEqualTo(5);
    }

    @Test
    void standaloneChapterCannotBeDetached() {
        String token = createShopAndLogin("it_dt_4_" + suffix);
        String chapterId = createStandaloneChapter(token, "本来就是独立的");

        ResponseEntity<Map> resp = post("/api/chapters/" + chapterId + "/detach", null, token);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    /** 别人的剧本里的章节，摘不动。 */
    @Test
    void otherShopCannotDetach() {
        String owner = createShopAndLogin("it_dt_5a_" + suffix);
        String other = createShopAndLogin("it_dt_5b_" + suffix);
        String scenarioId = createScenario(owner, "别人摘不动");
        String chapterId = createChapter(owner, scenarioId, 1, "第一章", "正文");

        ResponseEntity<Map> resp = post("/api/chapters/" + chapterId + "/detach", null, other);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.NOT_OWNER.code());
    }

    // ---------- 辅助 ----------

    private String createStandaloneChapter(String token, String name) {
        ResponseEntity<Map> resp = post("/api/chapters",
                Map.of("chapterName", name, "chapterContent", "正文"), token);
        assertThat(resp.getStatusCode()).as("建独立章节应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("chapterId").toString();
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    private String createScenario(String token, String name) {
        ResponseEntity<Map> resp = post("/api/scenarios",
                Map.of("scenarioName", name, "scenarioSummary", "自动化测试创建"), token);
        assertThat(resp.getStatusCode()).as("建剧本应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("scenarioId").toString();
    }

    private String createChapter(String token, String scenarioId, int no, String name, String content) {
        ResponseEntity<Map> resp = post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", no, "chapterName", name, "chapterContent", content), token);
        assertThat(resp.getStatusCode()).as("建章节应当成功").isEqualTo(HttpStatus.OK);
        return data(resp).get("chapterId").toString();
    }
}

package com.flyfish.prd;

import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.worldview.WorldviewStatuses;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 35 / D31：**世界观模块**的端到端判据（契约 {@code docs/接口契约.md} §42）。
 *
 * 覆盖四组口径，每组都尽量同时给出**正对照**与**负控**（只验"拦得住"会被"一律拒绝"骗过，
 * 只验"放得行"会被"完全没检查"骗过）：
 *
 * 1. **定义与启停**（§42.4.1 / §42.4.6）：CRUD、标题/正文校验、启停幂等、停用仍可编辑；
 * 2. **授权 / 撤回 / 转让 / 可见性**（§42.4.5 / §42.4.7 / §42.4.8）：同组店家、唯一约束下
 *    复用同一行、读取时判定有效授权（转让后旧授权自动失效）、`40425` 不泄露存在性；
 * 3. **挂载 / 换挂 / 解挂**（§42.4.2）：判定顺序 剧本归属 → 冻结 → 存在 → 启用 → 授权；
 * 4. **发布快照与冻结**（§42.4.3 / §42.4.4）：首次发布同事务写真快照、之后改世界观不影响、
 *    **冻结 = 快照存在**（回退草稿仍 `40940`）、`GET source` 三态、`unarchive` 不重拍。
 *
 * 错误码按契约 §42.5 的**冻结数值**写成字面量（而不是引用 ErrorCode 常量）：这样才抓得到
 * "枚举值写错"这种错法——40306 / 40302 / 40425 / 40426 / 40939 / 40940，另含 40300 / 40000 / 40401。
 *
 * 数据一律走真实 HTTP 造，用 {@link AbstractApiTest#suffix} 隔离（库是同一个 `mvn test` 内共享的）；
 * jdbc 只用来证明"行还在 / 只有一行 / 版本时间真的是那一列"这类权限断言照不到的事实。
 */
class WorldviewFlowTest extends AbstractApiTest {

    // ---------- 契约 §42.5 冻结的错误码（字面量，见类注释）----------
    private static final int PARAM_INVALID = 40000;
    private static final int UNAUTHORIZED = 40100;
    private static final int FORBIDDEN = 40300;
    private static final int NOT_OWNER = 40302;
    private static final int WORLDVIEW_NOT_FOUND = 40425;
    private static final int SCENARIO_NOT_FOUND = 40401;
    private static final int WORLDVIEW_SHARE_NOT_FOUND = 40426;
    private static final int WORLDVIEW_DISABLED = 40939;
    private static final int WORLDVIEW_LOCKED = 40940;
    /** 契约 §42.5：世界观没有授权给你（不是 40304——那是既有的 BUILDING_NOT_SHARED）。 */
    private static final int WORLDVIEW_NOT_AUTHORIZED = 40306;

    // ==================================================================
    // 一、定义与启停（§42.4.1 / §42.4.6）
    // ==================================================================

    /**
     * 建 → 读 → 部分更新 → 列表。
     *
     * 能区分：`creatorId` 没由服务端填（回响应里是 null）、部分更新把没传的字段清掉
     * （PUT 只给标题时正文被清空）、列表拿不到刚建的行、状态初始不是启用。
     */
    @Test
    void createReadUpdateAndLists() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "crud");

        ResponseEntity<Map> created = post("/api/worldviews",
                body("worldviewTitle", "灯塔世界", "worldviewContent", "# 正文\n第一行"), owner.token());
        assertThat(created.getStatusCode()).as("建世界观应当成功：%s", created.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> world = data(created);
        String worldviewId = world.get("worldviewId").toString();
        assertThat(world.get("creatorId")).as("创建人由服务端按当前登录用户填").isEqualTo(owner.userId());
        assertThat(world.get("status")).as("新建的世界观从启用起步").isEqualTo(WorldviewStatuses.WORLDVIEW_ENABLED);
        assertThat(world.get("worldviewTitle")).isEqualTo("灯塔世界");
        assertThat(world.get("worldviewContent")).isEqualTo("# 正文\n第一行");

        Map<String, Object> detail = getWorldview(owner.token(), worldviewId);
        assertThat(detail.get("worldviewId")).isEqualTo(worldviewId);
        assertThat(detail.get("worldviewTitle")).isEqualTo("灯塔世界");

        // 部分更新：只改标题，正文与状态不动
        ResponseEntity<Map> renamed = put("/api/worldviews/" + worldviewId,
                body("worldviewTitle", "灯塔世界·改"), owner.token());
        assertThat(renamed.getStatusCode()).as("%s", renamed.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> afterRename = getWorldview(owner.token(), worldviewId);
        assertThat(afterRename.get("worldviewTitle")).isEqualTo("灯塔世界·改");
        assertThat(afterRename.get("worldviewContent")).as("部分更新不得清掉没传的正文")
                .isEqualTo("# 正文\n第一行");
        assertThat(afterRename.get("status")).isEqualTo(WorldviewStatuses.WORLDVIEW_ENABLED);

        // 只改正文，标题不动
        assertThat(put("/api/worldviews/" + worldviewId,
                body("worldviewContent", "第二版正文"), owner.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> afterContent = getWorldview(owner.token(), worldviewId);
        assertThat(afterContent.get("worldviewTitle")).isEqualTo("灯塔世界·改");
        assertThat(afterContent.get("worldviewContent")).isEqualTo("第二版正文");

        // 「我创建的」列表含这一行
        List<Map<String, Object>> mine = dataList(get("/api/worldviews", owner.token()));
        assertThat(row(mine, "worldviewId", worldviewId).get("worldviewTitle")).isEqualTo("灯塔世界·改");
    }

    /**
     * 标题 / 正文的边界（§42.4.1 / §42.2）。
     *
     * 标题：去空白后非空、≤200；正文：可空、≤20000、**空串按空存**（不变成 null）。
     * 能区分「空白标题也放行」「超长被静默截断」「空串被改写成 null」三类错法。
     */
    @Test
    void titleAndContentValidation() {
        Actor admin = admin();
        Actor owner = shop(createGroup(admin), "valid");

        // 空白标题 / 缺标题 → 40000
        assertError(post("/api/worldviews", body("worldviewTitle", "   "), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "空白标题");
        assertError(post("/api/worldviews", body("worldviewContent", "正文"), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "缺标题");
        // 超长标题 / 超长正文 → 40000（不静默截断）
        assertError(post("/api/worldviews", body("worldviewTitle", "长".repeat(201)), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "标题超过 200");
        assertError(post("/api/worldviews",
                body("worldviewTitle", "超长正文", "worldviewContent", "字".repeat(20001)), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "正文超过 20000");

        // 正文正好 20000 → 放行
        String worldviewId = createWorldview(owner.token(), "上限正文", "字".repeat(20000));
        assertThat(String.valueOf(getWorldview(owner.token(), worldviewId).get("worldviewContent")).length())
                .isEqualTo(20000);

        // 正文空串按空存（不是 null）；正文不传则保持 null
        String emptyContentId = createWorldview(owner.token(), "空正文", "");
        assertThat(getWorldview(owner.token(), emptyContentId).get("worldviewContent"))
                .as("空串按空存（§42.4.1）").isEqualTo("");
        String nullContentId = createWorldview(owner.token(), "无正文", null);
        assertThat(getWorldview(owner.token(), nullContentId).get("worldviewContent"))
                .as("正文可空").isNull();
    }

    /**
     * 启停**幂等**、停用仍可编辑、列表含停用、编辑不动状态 / 创建者（§42.4.6 / §42.4.1）。
     *
     * 能区分：「重复禁用报错」「停用把世界观的 creator / status 顺手改掉」「停用后列表看不到」。
     */
    @Test
    void enableDisableIsIdempotentAndEditableWhileDisabled() {
        Actor admin = admin();
        Actor owner = shop(createGroup(admin), "status");
        String worldviewId = createWorldview(owner.token(), "可停用世界观", "正文");

        ResponseEntity<Map> disabled = post("/api/worldviews/" + worldviewId + "/disable", null, owner.token());
        assertThat(disabled.getStatusCode()).as("%s", disabled.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(disabled).get("status")).isEqualTo(WorldviewStatuses.WORLDVIEW_DISABLED);
        // 幂等：再停用一次仍然 200 / DISABLED
        ResponseEntity<Map> disabledAgain = post("/api/worldviews/" + worldviewId + "/disable", null, owner.token());
        assertThat(disabledAgain.getStatusCode()).as("停用必须幂等：%s", disabledAgain.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(disabledAgain).get("status")).isEqualTo(WorldviewStatuses.WORLDVIEW_DISABLED);

        // 「我创建的」列表含停用的
        assertThat(dataList(get("/api/worldviews", owner.token())))
                .as("我创建的列表包含停用的世界观").anySatisfy(row ->
                        assertThat(row.get("worldviewId")).isEqualTo(worldviewId));

        // 停用也可编辑；编辑只改 title / content，不动 status / creatorId
        ResponseEntity<Map> edited = put("/api/worldviews/" + worldviewId,
                body("worldviewTitle", "停用也能改"), owner.token());
        assertThat(edited.getStatusCode()).as("%s", edited.getBody()).isEqualTo(HttpStatus.OK);
        Map<String, Object> afterEdit = getWorldview(owner.token(), worldviewId);
        assertThat(afterEdit.get("worldviewTitle")).isEqualTo("停用也能改");
        assertThat(afterEdit.get("status")).isEqualTo(WorldviewStatuses.WORLDVIEW_DISABLED);
        assertThat(afterEdit.get("creatorId")).isEqualTo(owner.userId());

        // 重新启用；再启用一次仍 200 / ENABLED
        assertThat(data(post("/api/worldviews/" + worldviewId + "/enable", null, owner.token())).get("status"))
                .isEqualTo(WorldviewStatuses.WORLDVIEW_ENABLED);
        ResponseEntity<Map> enabledAgain = post("/api/worldviews/" + worldviewId + "/enable", null, owner.token());
        assertThat(enabledAgain.getStatusCode()).as("启用必须幂等：%s", enabledAgain.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(enabledAgain).get("status")).isEqualTo(WorldviewStatuses.WORLDVIEW_ENABLED);
    }

    // ==================================================================
    // 二、授权 / 撤回 / 转让 / 可见性（§42.4.5 / §42.4.7 / §42.4.8）
    // ==================================================================

    /**
     * 同组授权后：被授权者能读详情、出现在 shared / attachable，但**不在**"我创建的"里；
     * 未授权的同组店家 → `40425`。这是可见性口径的正反两面（§42.4.8）。
     */
    @Test
    void shareGrantsReadAndAttachableWithinGroup() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "share_owner");
        Actor grantee = shop(groupId, "share_grantee");
        Actor outsider = shop(groupId, "share_outsider");
        String worldviewId = createWorldview(owner.token(), "共享世界观", "共享正文");

        ResponseEntity<Map> shared = post("/api/worldviews/" + worldviewId + "/shares",
                body("toUserId", grantee.userId()), owner.token());
        assertThat(shared.getStatusCode()).as("同组授权应当成功：%s", shared.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(shared).get("toUserId")).isEqualTo(grantee.userId());
        assertThat(data(shared).get("status")).isEqualTo(WorldviewStatuses.SHARE_ACTIVE);

        // 被授权者：详情可读 + 两个列表
        assertThat(getWorldview(grantee.token(), worldviewId).get("worldviewTitle")).isEqualTo("共享世界观");
        assertThat(dataList(get("/api/worldviews/shared", grantee.token())))
                .as("授权给我的列表应包含它").anySatisfy(row ->
                        assertThat(row.get("worldviewId")).isEqualTo(worldviewId));
        assertThat(dataList(get("/api/worldviews/attachable", grantee.token())))
                .as("可挂载候选应包含它（启用中）").anySatisfy(row ->
                        assertThat(row.get("worldviewId")).isEqualTo(worldviewId));
        assertThat(dataList(get("/api/worldviews", grantee.token())))
                .as("被授权的不算「我创建的」").noneSatisfy(row ->
                        assertThat(row.get("worldviewId")).isEqualTo(worldviewId));

        // 未授权的同组店家 → 40425（不泄露存在性，不是 40304）
        assertError(get("/api/worldviews/" + worldviewId, outsider.token()),
                HttpStatus.NOT_FOUND, WORLDVIEW_NOT_FOUND, "未授权店家读详情");
    }

    /**
     * 授权目标必须是**同组店家**（§42.4.5）：管理员 / 玩家 / 别组店家 / 自己 / 不存在账号
     * 一律 `40000`。两侧 NULL 不是同组——管理员无组，所以也不能作为目标。
     */
    @Test
    void shareTargetMustBeSameGroupShop() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "target_owner");
        Actor sameGroup = shop(groupId, "target_same");
        Actor otherGroupShop = shop(createGroup(admin, "other"), "target_other");
        Actor player = player(groupId);
        String worldviewId = createWorldview(owner.token(), "目标校验", "正文");

        assertError(post("/api/worldviews/" + worldviewId + "/shares",
                        body("toUserId", admin.userId()), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "授权给管理员（无组）");
        assertError(post("/api/worldviews/" + worldviewId + "/shares",
                        body("toUserId", player.userId()), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "授权给玩家");
        assertError(post("/api/worldviews/" + worldviewId + "/shares",
                        body("toUserId", otherGroupShop.userId()), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "授权给别组店家");
        assertError(post("/api/worldviews/" + worldviewId + "/shares",
                        body("toUserId", owner.userId()), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "授权给自己");
        assertError(post("/api/worldviews/" + worldviewId + "/shares",
                        body("toUserId", "no-such-user-" + suffix), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "授权给不存在的账号");

        // 正对照：同组店家可以授权
        assertThat(post("/api/worldviews/" + worldviewId + "/shares",
                body("toUserId", sameGroup.userId()), owner.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /**
     * 授权的 upsert：**重复授权复用同一行**（唯一约束 `(worldview_id, to_user_id)`），
     * 撤回幂等、撤回后重新授权**还是同一行**（§42.3 / §42.4.5）。
     *
     * 能区分：「重复授权插出新行（唯一约束 500）」「撤回后重新授权换了 shareId」。
     */
    @Test
    void shareIsIdempotentAndReusesTheSameRow() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "upsert_owner");
        Actor grantee = shop(groupId, "upsert_grantee");
        String worldviewId = createWorldview(owner.token(), "授权复用", "正文");

        String firstShareId = data(post("/api/worldviews/" + worldviewId + "/shares",
                body("toUserId", grantee.userId()), owner.token())).get("shareId").toString();
        String secondShareId = data(post("/api/worldviews/" + worldviewId + "/shares",
                body("toUserId", grantee.userId()), owner.token())).get("shareId").toString();
        assertThat(secondShareId).as("重复授权必须复用同一行").isEqualTo(firstShareId);
        assertThat(dataList(get("/api/worldviews/" + worldviewId + "/shares", owner.token())))
                .as("授权列表只有一行").hasSize(1);

        // 撤回；再撤回：幂等
        ResponseEntity<Map> revoked = post(
                "/api/worldviews/" + worldviewId + "/shares/" + firstShareId + "/revoke", null, owner.token());
        assertThat(data(revoked).get("status")).isEqualTo(WorldviewStatuses.SHARE_REVOKED);
        ResponseEntity<Map> revokedAgain = post(
                "/api/worldviews/" + worldviewId + "/shares/" + firstShareId + "/revoke", null, owner.token());
        assertThat(revokedAgain.getStatusCode()).as("撤回必须幂等：%s", revokedAgain.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(revokedAgain).get("status")).isEqualTo(WorldviewStatuses.SHARE_REVOKED);

        // 撤回后重新授权：同一行置回 ACTIVE
        String resharedId = data(post("/api/worldviews/" + worldviewId + "/shares",
                body("toUserId", grantee.userId()), owner.token())).get("shareId").toString();
        assertThat(resharedId).as("撤回后重新授权仍复用同一行").isEqualTo(firstShareId);
        List<Map<String, Object>> shares = dataList(get("/api/worldviews/" + worldviewId + "/shares", owner.token()));
        assertThat(shares).as("含已撤回记录，但始终只有唯一一行").hasSize(1);
        assertThat(shares.get(0).get("status")).isEqualTo(WorldviewStatuses.SHARE_ACTIVE);
    }

    /**
     * 撤回时 `shareId` 与路径里的 `worldviewId` 不匹配 → `40426`；`shareId` 不存在 → `40426`
     * （§42.3 / §42.5）。
     *
     * 能区分：把"不属于该世界观的 shareId"当成 404 / 200 静默处理。
     */
    @Test
    void revokeRejectsShareFromAnotherWorldviewWith40426() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "wrong_share");
        Actor grantee = shop(groupId, "wrong_grantee");
        String first = createWorldview(owner.token(), "第一世界观", null);
        String second = createWorldview(owner.token(), "第二世界观", null);
        String shareOfFirst = data(post("/api/worldviews/" + first + "/shares",
                body("toUserId", grantee.userId()), owner.token())).get("shareId").toString();

        assertError(post("/api/worldviews/" + second + "/shares/" + shareOfFirst + "/revoke", null, owner.token()),
                HttpStatus.NOT_FOUND, WORLDVIEW_SHARE_NOT_FOUND, "shareId 不属于路径里的世界观");
        assertError(post("/api/worldviews/" + first + "/shares/no-such-share-" + suffix + "/revoke",
                        null, owner.token()),
                HttpStatus.NOT_FOUND, WORLDVIEW_SHARE_NOT_FOUND, "shareId 不存在");
    }

    /**
     * 撤回后**立刻失去访问权**：详情 `40425`、两个列表都不再出现；重新授权后又恢复。
     * 这是「授权读取时判定」的最小闭环（§42.4.5）。
     */
    @Test
    void revokedShareLosesAccess() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "revoke_owner");
        Actor grantee = shop(groupId, "revoke_grantee");
        String worldviewId = createWorldview(owner.token(), "撤回测试", null);
        String shareId = data(post("/api/worldviews/" + worldviewId + "/shares",
                body("toUserId", grantee.userId()), owner.token())).get("shareId").toString();

        post("/api/worldviews/" + worldviewId + "/shares/" + shareId + "/revoke", null, owner.token());

        assertError(get("/api/worldviews/" + worldviewId, grantee.token()),
                HttpStatus.NOT_FOUND, WORLDVIEW_NOT_FOUND, "撤回后读详情");
        assertThat(dataList(get("/api/worldviews/shared", grantee.token())))
                .as("撤回后不再出现在「授权给我的」").noneSatisfy(row ->
                        assertThat(row.get("worldviewId")).isEqualTo(worldviewId));
        assertThat(dataList(get("/api/worldviews/attachable", grantee.token())))
                .as("撤回后不再出现在可挂载候选").noneSatisfy(row ->
                        assertThat(row.get("worldviewId")).isEqualTo(worldviewId));

        // 重新授权后恢复
        post("/api/worldviews/" + worldviewId + "/shares", body("toUserId", grantee.userId()), owner.token());
        assertThat(getWorldview(grantee.token(), worldviewId).get("worldviewTitle")).isEqualTo("撤回测试");
    }

    /** 详情对「非创建者且未被授权者」与「不存在」给同一个答案：`40425`（§42.4.8）。 */
    @Test
    void detailIs40425ForOutsidersAndMissingIds() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "hide_owner");
        Actor stranger = shop(groupId, "hide_stranger");
        String worldviewId = createWorldview(owner.token(), "不可见世界观", null);

        assertError(get("/api/worldviews/" + worldviewId, stranger.token()),
                HttpStatus.NOT_FOUND, WORLDVIEW_NOT_FOUND, "未被授权的店家读详情");
        assertError(get("/api/worldviews/no-such-worldview-" + suffix, stranger.token()),
                HttpStatus.NOT_FOUND, WORLDVIEW_NOT_FOUND, "不存在的 worldviewId");
        assertError(get("/api/worldviews/" + worldviewId, admin.token()),
                HttpStatus.NOT_FOUND, WORLDVIEW_NOT_FOUND, "管理员也不是创建者 / 被授权者");
    }

    /**
     * 「不是创建者」的写操作一律 `40302`（§42.3 权限口径）：编辑 / 启停 / 授权 / 看授权列表 /
     * 撤回 / 转让。注意与"看不到"（`40425`）区分：这些端点能判出世界观存在（路径里给了 id，
     * 而调用方不是操作者），所以是 40302 而不是 404。
     */
    @Test
    void nonCreatorWritesAre40302() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "nc_owner");
        Actor other = shop(groupId, "nc_other");
        String worldviewId = createWorldview(owner.token(), "创建者专属", null);
        String shareId = data(post("/api/worldviews/" + worldviewId + "/shares",
                body("toUserId", other.userId()), owner.token())).get("shareId").toString();

        // other 现在是被授权者（能读），但仍不是创建者 → 所有写操作 40302
        assertThat(getWorldview(other.token(), worldviewId)).isNotEmpty();
        assertError(put("/api/worldviews/" + worldviewId, body("worldviewTitle", "改"), other.token()),
                HttpStatus.FORBIDDEN, NOT_OWNER, "非创建者编辑");
        assertError(post("/api/worldviews/" + worldviewId + "/enable", null, other.token()),
                HttpStatus.FORBIDDEN, NOT_OWNER, "非创建者启用");
        assertError(post("/api/worldviews/" + worldviewId + "/disable", null, other.token()),
                HttpStatus.FORBIDDEN, NOT_OWNER, "非创建者停用");
        assertError(post("/api/worldviews/" + worldviewId + "/shares",
                        body("toUserId", owner.userId()), other.token()),
                HttpStatus.FORBIDDEN, NOT_OWNER, "非创建者授权");
        assertError(get("/api/worldviews/" + worldviewId + "/shares", other.token()),
                HttpStatus.FORBIDDEN, NOT_OWNER, "非创建者看授权列表");
        assertError(post("/api/worldviews/" + worldviewId + "/shares/" + shareId + "/revoke", null, other.token()),
                HttpStatus.FORBIDDEN, NOT_OWNER, "非创建者撤回");
        assertError(post("/api/worldviews/" + worldviewId + "/transfer",
                        body("toUserId", other.userId()), other.token()),
                HttpStatus.FORBIDDEN, NOT_OWNER, "非创建者转让");
    }

    /**
     * 转让：创建者变成目标；**旧授权自动失效靠读取时判定**（`from_user_id` 不再是当前创建者），
     * 转让时顺手把旧行置 REVOKED 只是数据卫生（§42.4.7 / §42.4.5）。
     *
     * 能区分：只改 creator_id 却没做读取时判定（旧被授权者仍能读 → 红）；
     * 以及「转让时断开别人的在挂关系」（本测试只验世界观读取，不涉及剧本）。
     */
    @Test
    void transferMovesCreatorAndInvalidatesOldShares() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor original = shop(groupId, "tr_original");
        Actor next = shop(groupId, "tr_next");
        Actor oldGrantee = shop(groupId, "tr_old_grantee");
        String worldviewId = createWorldview(original.token(), "待转让世界观", "原文");

        // 原创建者把世界观授权给 oldGrantee
        post("/api/worldviews/" + worldviewId + "/shares",
                body("toUserId", oldGrantee.userId()), original.token());
        assertThat(getWorldview(oldGrantee.token(), worldviewId)).isNotEmpty();

        // 转让给同组店家 next
        ResponseEntity<Map> transferred = post("/api/worldviews/" + worldviewId + "/transfer",
                body("toUserId", next.userId()), original.token());
        assertThat(transferred.getStatusCode()).as("%s", transferred.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(transferred).get("creatorId")).as("转让后创建者变成目标").isEqualTo(next.userId());

        // 新创建者能读、能管
        assertThat(getWorldview(next.token(), worldviewId).get("creatorId")).isEqualTo(next.userId());
        assertThat(dataList(get("/api/worldviews", next.token())))
                .as("转让后出现在新创建者的「我创建的」").anySatisfy(row ->
                        assertThat(row.get("worldviewId")).isEqualTo(worldviewId));

        // 旧创建者与旧被授权者都失去访问（旧授权 from_user_id = 旧创建者 ≠ 当前创建者）
        assertError(get("/api/worldviews/" + worldviewId, original.token()),
                HttpStatus.NOT_FOUND, WORLDVIEW_NOT_FOUND, "转让后的原创建者");
        assertError(get("/api/worldviews/" + worldviewId, oldGrantee.token()),
                HttpStatus.NOT_FOUND, WORLDVIEW_NOT_FOUND, "转让后旧被授权者（旧授权自动失效）");

        // 数据卫生：授权列表里旧行是 REVOKED（不是拦截，但可查库/接口验证）
        List<Map<String, Object>> shares = dataList(get("/api/worldviews/" + worldviewId + "/shares", next.token()));
        assertThat(shares).hasSize(1);
        assertThat(shares.get(0).get("status")).as("转让后旧授权行顺手置 REVOKED").isEqualTo(
                WorldviewStatuses.SHARE_REVOKED);

        // 新创建者可以重新授权（复用同一行），旧被授权者恢复访问
        String reshareId = data(post("/api/worldviews/" + worldviewId + "/shares",
                body("toUserId", oldGrantee.userId()), next.token())).get("shareId").toString();
        assertThat(reshareId).as("重新授权复用唯一约束下的同一行").isEqualTo(shares.get(0).get("shareId"));
        assertThat(getWorldview(oldGrantee.token(), worldviewId)).isNotEmpty();
    }

    /**
     * **有效授权的「读取时判定」必须独立成立，不能被转让清理掩盖**（D60-②，契约 §42.4.5）。
     *
     * 背景：独立验证发现「`status = ACTIVE` **且** `from_user_id` = 世界观当前 `creator_id`」这条
     * 判定会被「转让时顺手把旧 share 行置 REVOKED」的数据卫生掩盖——单独去掉读取时判定、
     * 只保留转让清理，既有「授权 → 转让」用例仍全绿。所以本用例**全程不做转让**：
     * A 授权 B 之后，直接用 {@link org.springframework.jdbc.core.JdbcTemplate} 把这条 share 行的
     * `from_user_id` 改成第三人 C，`status` 保持 `ACTIVE`，制造「ACTIVE 但授权者不是当前创建者」
     * 的脏数据。此时**没有任何清理动作**能帮实现兜底，三层读取路径必须各自失效：
     *
     * 1. 列表侧：B 的 `attachable` 不含 W；
     * 2. 详情侧：B `GET /api/worldviews/{W}` → `404 / 40425`；
     * 3. 挂载侧：B 在自己的草稿剧本上挂 W → `403 / 40306`。
     *
     * 正控：A（当前创建者）仍能挂载——证明拒绝的原因是「授权失效」而不是「世界观坏了」。
     *
     * **能区分哪种错法**：把 {@code WorldviewService.effectiveShare} 里
     * `from_user_id = 当前 creator_id` 这一句删掉、只按 `status` 判 → 第 2/3 层立刻变红；
     * 不传让路径（transfer）的清理参与，就能把这一层单独钉住。
     */
    @Test
    void effectiveShareMustComeFromCurrentCreatorEvenWithoutTransferCleanup() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor creator = shop(groupId, "dirty_creator");
        Actor grantee = shop(groupId, "dirty_grantee");
        Actor third = shop(groupId, "dirty_third");
        String worldviewId = createWorldview(creator.token(), "脏授权世界观", "正文");

        // 正常授权给 B：此时有效
        String shareId = data(post("/api/worldviews/" + worldviewId + "/shares",
                body("toUserId", grantee.userId()), creator.token())).get("shareId").toString();
        assertThat(getWorldview(grantee.token(), worldviewId)).isNotEmpty();

        // 关键：**不转让**，直改库制造「ACTIVE 但 from_user_id ≠ 当前创建者」的脏数据
        int updated = jdbc.update(
                "update public.t_worldview_share set from_user_id = ? where share_id = ?",
                third.userId(), shareId);
        assertThat(updated).as("脏数据应当只改到这一条 share 行").isEqualTo(1);
        Map<String, Object> dirtyRow = jdbc.queryForMap(
                "select status, from_user_id from public.t_worldview_share where share_id = ?", shareId);
        assertThat(dirtyRow.get("STATUS")).as("status 必须保持 ACTIVE（只有授权者变了）")
                .isEqualTo(WorldviewStatuses.SHARE_ACTIVE);
        assertThat(dirtyRow.get("FROM_USER_ID")).as("授权者已改成第三人 C").isEqualTo(third.userId());
        assertThat(jdbc.queryForObject(
                "select creator_id from public.t_worldview where worldview_id = ?", String.class, worldviewId))
                .as("全程没有转让：世界观的创建者仍是 A").isEqualTo(creator.userId());

        // ① 列表侧：B 的可挂载候选不含 W
        assertThat(dataList(get("/api/worldviews/attachable", grantee.token())))
                .as("ACTIVE 但授权者不是当前创建者 → 不算有效授权（attachable 不含）")
                .noneSatisfy(row -> assertThat(row.get("worldviewId")).isEqualTo(worldviewId));

        // ② 详情侧：B 读不到（不可见即 40425）
        assertError(get("/api/worldviews/" + worldviewId, grantee.token()),
                HttpStatus.NOT_FOUND, WORLDVIEW_NOT_FOUND, "脏授权下读详情");

        // ③ 挂载侧：B 在自己的草稿剧本上挂 W → 40306
        String granteeScenario = createScenario(grantee.token(), "脏授权下的草稿", null);
        assertError(setWorldview(grantee.token(), granteeScenario, worldviewId),
                HttpStatus.FORBIDDEN, WORLDVIEW_NOT_AUTHORIZED, "脏授权下挂载");

        // 正控：A（当前创建者）仍能挂载 —— 拒绝只来自授权失效，不是世界观坏了
        String creatorScenario = createScenario(creator.token(), "创建者的草稿", null);
        assertThat(setWorldview(creator.token(), creatorScenario, worldviewId).getStatusCode())
                .as("创建者不受脏授权影响，仍可挂载").isEqualTo(HttpStatus.OK);
        assertThat(getScenarioWorldview(creator.token(), creatorScenario).get("source")).isEqualTo("LIVE");
    }

    /**
     * 转让目标校验（§42.4.7）：管理员 / 玩家 / 别组店家 / 自己 / 不存在账号 → `40000`。
     * 正对照：同组店家可以转让。
     */
    @Test
    void transferTargetMustBeSameGroupShop() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "tt_owner");
        Actor sameGroup = shop(groupId, "tt_same");
        Actor otherGroup = shop(createGroup(admin, "other"), "tt_other");
        Actor player = player(groupId);
        String worldviewId = createWorldview(owner.token(), "转让目标校验", null);

        assertError(post("/api/worldviews/" + worldviewId + "/transfer",
                        body("toUserId", admin.userId()), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "转让给管理员（不接）");
        assertError(post("/api/worldviews/" + worldviewId + "/transfer",
                        body("toUserId", player.userId()), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "转让给玩家");
        assertError(post("/api/worldviews/" + worldviewId + "/transfer",
                        body("toUserId", otherGroup.userId()), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "转让给别组店家");
        assertError(post("/api/worldviews/" + worldviewId + "/transfer",
                        body("toUserId", owner.userId()), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "转让给自己");
        assertError(post("/api/worldviews/" + worldviewId + "/transfer",
                        body("toUserId", "no-such-user-" + suffix), owner.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "转让给不存在的账号");

        // 正对照：同组店家可以
        assertThat(data(post("/api/worldviews/" + worldviewId + "/transfer",
                body("toUserId", sameGroup.userId()), owner.token())).get("creatorId"))
                .isEqualTo(sameGroup.userId());
    }

    /**
     * 管理员**可建**自己的世界观，但**无组 ⇒ 不能授权、不能转让、也不能作为目标**（§42.1 / §42.4.5）。
     *
     * 这是「两侧 NULL 不是同组」的最直接判据：如果实现把"创建者无组"当成通配，
     * 管理员就会能授权 / 转让（红）。
     */
    @Test
    void adminCanCreateOwnButCannotShareOrTransferWithoutGroup() {
        Actor admin = admin();
        Actor shop = shop(createGroup(admin), "admin_peer");
        String worldviewId = createWorldview(admin.token(), "管理员的世界观", "正文");
        assertThat(getWorldview(admin.token(), worldviewId).get("creatorId")).isEqualTo(admin.userId());

        assertError(post("/api/worldviews/" + worldviewId + "/shares",
                        body("toUserId", shop.userId()), admin.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "管理员发起授权（无组）");
        assertError(post("/api/worldviews/" + worldviewId + "/transfer",
                        body("toUserId", shop.userId()), admin.token()),
                HttpStatus.BAD_REQUEST, PARAM_INVALID, "管理员发起转让（无组）");
        assertError(post("/api/worldviews/" + worldviewId + "/shares",
                        body("toUserId", admin.userId()), shop.token()),
                HttpStatus.FORBIDDEN, NOT_OWNER, "店家对管理员的世界观授权（先过所有权）");
    }

    /**
     * 列表的可见边界：`/worldviews` 只返回我创建的（含停用）；`/worldviews/shared` 只返回
     * 有效授权给我的（**含停用**）；`/worldviews/attachable` 是两者并集但**仅启用**（§42.3）。
     */
    @Test
    void listsRespectOwnershipAndEnabledOnlyForAttachable() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "list_owner");
        Actor grantee = shop(groupId, "list_grantee");
        Actor stranger = shop(groupId, "list_stranger");

        String enabled = createWorldview(owner.token(), "启用的", null);
        String disabled = createWorldview(owner.token(), "停用的", null);
        post("/api/worldviews/" + disabled + "/disable", null, owner.token());
        // 两个都授权给 grantee（授权不要求启用）
        post("/api/worldviews/" + enabled + "/shares", body("toUserId", grantee.userId()), owner.token());
        post("/api/worldviews/" + disabled + "/shares", body("toUserId", grantee.userId()), owner.token());

        List<Map<String, Object>> granteeShared = dataList(get("/api/worldviews/shared", grantee.token()));
        assertThat(granteeShared).as("授权给我的含停用").hasSize(2);
        List<Map<String, Object>> granteeAttachable = dataList(get("/api/worldviews/attachable", grantee.token()));
        assertThat(granteeAttachable).as("可挂载候选仅启用").hasSize(1);
        assertThat(granteeAttachable.get(0).get("worldviewId")).isEqualTo(enabled);

        List<Map<String, Object>> ownerMine = dataList(get("/api/worldviews", owner.token()));
        assertThat(ownerMine).as("我创建的含停用，返回全部").hasSize(2);
        assertThat(ownerMine).extracting(row -> row.get("status"))
                .containsExactlyInAnyOrder(WorldviewStatuses.WORLDVIEW_ENABLED,
                        WorldviewStatuses.WORLDVIEW_DISABLED);

        assertThat(dataList(get("/api/worldviews/shared", stranger.token()))).isEmpty();
        assertThat(dataList(get("/api/worldviews/attachable", stranger.token()))).isEmpty();
    }

    // ==================================================================
    // 三、剧本挂载 / 换挂 / 解挂（§42.4.2）
    // ==================================================================

    /**
     * 创建即挂载 + 实时读取 + 同值幂等 + 解挂（§42.4.2 / §42.4.4）。
     *
     * 能区分：`ScenarioView` 没带 `worldviewId`、GET 草稿不返回 LIVE、同值提交也改 `updatedAt`
     * （"不写库"被破坏）、`null` 解挂对未挂剧本报错。
     */
    @Test
    void createScenarioWithWorldviewThenMountUnmount() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "mount_owner");
        String worldviewId = createWorldview(owner.token(), "挂载世界观", "挂载正文");
        // 快照版本时间应等于创建时的 worldview.updatedAt
        String worldviewUpdatedAt = String.valueOf(getWorldview(owner.token(), worldviewId).get("updatedAt"));

        ResponseEntity<Map> created = post("/api/scenarios",
                body("scenarioName", "挂了世界观的剧本_" + suffix, "worldviewId", worldviewId), owner.token());
        assertThat(created.getStatusCode()).as("%s", created.getBody()).isEqualTo(HttpStatus.OK);
        String scenarioId = data(created).get("scenarioId").toString();
        assertThat(data(created).get("worldviewId")).as("ScenarioView 增字段 worldviewId").isEqualTo(worldviewId);
        assertThat(data(get("/api/scenarios/" + scenarioId, owner.token())).get("worldviewId"))
                .as("剧本详情也带 worldviewId").isEqualTo(worldviewId);

        // 草稿 → LIVE（实时）
        Map<String, Object> live = getScenarioWorldview(owner.token(), scenarioId);
        assertThat(live.get("source")).isEqualTo("LIVE");
        assertThat(live.get("worldviewId")).isEqualTo(worldviewId);
        assertThat(live.get("worldviewTitle")).isEqualTo("挂载世界观");
        assertThat(live.get("worldviewContent")).isEqualTo("挂载正文");
        assertThat(live.get("creatorId")).isEqualTo(owner.userId());
        assertThat(live.get("versionTime")).as("版本时间 = 世界观当前 updatedAt").isEqualTo(worldviewUpdatedAt);

        // 同值重复提交：200，且**不写库**（updatedAt 不变）
        String scenarioUpdatedAt = String.valueOf(
                data(get("/api/scenarios/" + scenarioId, owner.token())).get("updatedAt"));
        ResponseEntity<Map> same = setWorldview(owner.token(), scenarioId, worldviewId);
        assertThat(same.getStatusCode()).as("%s", same.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(String.valueOf(data(get("/api/scenarios/" + scenarioId, owner.token())).get("updatedAt")))
                .as("同值重复提交不应写库").isEqualTo(scenarioUpdatedAt);

        // 解挂 → NONE；再解挂仍 200（未挂剧本解挂幂等）
        ResponseEntity<Map> detached = setWorldview(owner.token(), scenarioId, null);
        assertThat(detached.getStatusCode()).as("%s", detached.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(detached).get("worldviewId")).isNull();
        Map<String, Object> none = getScenarioWorldview(owner.token(), scenarioId);
        assertThat(none.get("source")).isEqualTo("NONE");
        assertThat(none.get("worldviewId")).isNull();
        assertThat(none.get("worldviewTitle")).isNull();
        assertThat(none.get("worldviewContent")).isNull();
        assertThat(none.get("creatorId")).isNull();
        assertThat(none.get("versionTime")).isNull();
        assertThat(setWorldview(owner.token(), scenarioId, null).getStatusCode())
                .as("未挂剧本再解挂应当 200").isEqualTo(HttpStatus.OK);

        // 重新挂载 → LIVE
        assertThat(data(setWorldview(owner.token(), scenarioId, worldviewId)).get("worldviewId"))
                .isEqualTo(worldviewId);
        assertThat(getScenarioWorldview(owner.token(), scenarioId).get("source")).isEqualTo("LIVE");
    }

    /**
     * 挂载的**判定顺序与负控**（§42.4.2）：剧本归属 → 冻结 → 世界观存在(40425)
     * → 启用(40939) → 作者或有效授权(40306)；剧本不存在 → 40401。
     *
     * 能区分：把「不存在」报成 40304、把「停用」报成 404、把「没授权」报成 404、
     * 以及非作者也能改别人的剧本挂载。
     */
    @Test
    void mountValidationOrderAndErrors() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "mount_err_owner");
        Actor other = shop(groupId, "mount_err_other");
        String scenarioId = createScenario(owner.token(), "挂载校验剧本", null);

        // 剧本不存在 → 40401（归属判定最先）
        assertError(setWorldview(owner.token(), "no-such-scenario-" + suffix, null),
                HttpStatus.NOT_FOUND, SCENARIO_NOT_FOUND, "剧本不存在");

        // 世界观不存在 → 40425
        assertError(setWorldview(owner.token(), scenarioId, "no-such-worldview-" + suffix),
                HttpStatus.NOT_FOUND, WORLDVIEW_NOT_FOUND, "世界观不存在");

        // 停用 → 40939
        String disabledWorld = createWorldview(owner.token(), "停用的", null);
        post("/api/worldviews/" + disabledWorld + "/disable", null, owner.token());
        assertError(setWorldview(owner.token(), scenarioId, disabledWorld),
                HttpStatus.CONFLICT, WORLDVIEW_DISABLED, "挂载停用的世界观");

        // 别人的启用世界观、没授权 → 40306
        String othersWorld = createWorldview(other.token(), "别人的", null);
        assertError(setWorldview(owner.token(), scenarioId, othersWorld),
                HttpStatus.FORBIDDEN, WORLDVIEW_NOT_AUTHORIZED, "挂载没授权的世界观");

        // 非作者改别人的剧本 → 40302（在冻结 / 世界观校验之前判）
        assertError(setWorldview(other.token(), scenarioId, othersWorld),
                HttpStatus.FORBIDDEN, NOT_OWNER, "非作者挂载");
        assertError(setWorldview(other.token(), scenarioId, null),
                HttpStatus.FORBIDDEN, NOT_OWNER, "非作者解挂");

        // 正对照：自己的启用世界观可以挂
        String ownWorld = createWorldview(owner.token(), "自己的", null);
        assertThat(setWorldview(owner.token(), scenarioId, ownWorld).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /**
     * `POST /api/scenarios` 的「创建即挂载」与 PUT 同一套规则（§42.3 既有端点扩展）：
     * 不存在 → 40425、停用 → 40939、没授权 → 40306；被有效授权 → 可以。
     */
    @Test
    void createScenarioMountRules() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "create_mount_owner");
        Actor grantee = shop(groupId, "create_mount_grantee");

        assertError(post("/api/scenarios",
                        body("scenarioName", "挂不存在_" + suffix, "worldviewId", "no-such-" + suffix), owner.token()),
                HttpStatus.NOT_FOUND, WORLDVIEW_NOT_FOUND, "创建即挂载不存在的世界观");

        String disabledWorld = createWorldview(owner.token(), "停用世界", null);
        post("/api/worldviews/" + disabledWorld + "/disable", null, owner.token());
        assertError(post("/api/scenarios",
                        body("scenarioName", "挂停用_" + suffix, "worldviewId", disabledWorld), owner.token()),
                HttpStatus.CONFLICT, WORLDVIEW_DISABLED, "创建即挂载停用的世界观");

        String ownerWorld = createWorldview(owner.token(), "别人世界", null);
        assertError(post("/api/scenarios",
                        body("scenarioName", "挂别人_" + suffix, "worldviewId", ownerWorld), grantee.token()),
                HttpStatus.FORBIDDEN, WORLDVIEW_NOT_AUTHORIZED, "创建即挂载没授权");

        // 授权后：被授权者可以创建即挂载
        post("/api/worldviews/" + ownerWorld + "/shares", body("toUserId", grantee.userId()), owner.token());
        ResponseEntity<Map> created = post("/api/scenarios",
                body("scenarioName", "授权后挂载_" + suffix, "worldviewId", ownerWorld), grantee.token());
        assertThat(created.getStatusCode()).as("%s", created.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(created).get("worldviewId")).isEqualTo(ownerWorld);
    }

    // ==================================================================
    // 四、发布快照与冻结（§42.4.3 / §42.4.4）
    // ==================================================================

    /**
     * **首次发布写快照 + 冻结**（本批最核心的一条）。
     *
     * 断言链：
     * 1. 发布前 → `LIVE`，版本时间 = 世界观当时 `updatedAt`；
     * 2. 发布后 → `SNAPSHOT`，标题 / 正文 / 创建者 = 发布那一刻的世界观；
     * 3. **改世界观 → 快照不变**（实时内容已变、快照未变）；
     * 4. 换挂 / 解挂 → `40940`；**回退草稿后仍 40940**（冻结 = 快照存在，不看状态）；
     * 5. 回退草稿后 GET 仍是 `SNAPSHOT`（Lead 修订口径：快照存在，与状态无关）；
     * 6. 再发布不重拍（版本时间不变）。
     */
    @Test
    void publishCreatesSnapshotAndFreezesWorldview() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "snap_owner");
        String worldviewId = createWorldview(owner.token(), "灯塔", "第一版正文");
        String versionBeforePublish = String.valueOf(getWorldview(owner.token(), worldviewId).get("updatedAt"));
        String scenarioId = createScenario(owner.token(), "快照剧本", worldviewId);

        // 发布前：实时
        assertThat(getScenarioWorldview(owner.token(), scenarioId).get("source")).isEqualTo("LIVE");

        // 首次发布（零章节视为通过，§34.2）
        assertThat(publish(owner.token(), scenarioId).getStatusCode())
                .as("零章节剧本应能发布").isEqualTo(HttpStatus.OK);

        Map<String, Object> snapshot = getScenarioWorldview(owner.token(), scenarioId);
        assertThat(snapshot.get("source")).isEqualTo("SNAPSHOT");
        assertThat(snapshot.get("worldviewId")).isEqualTo(worldviewId);
        assertThat(snapshot.get("worldviewTitle")).isEqualTo("灯塔");
        assertThat(snapshot.get("worldviewContent")).isEqualTo("第一版正文");
        assertThat(snapshot.get("creatorId")).isEqualTo(owner.userId());
        assertThat(snapshot.get("versionTime")).as("版本时间 = 快照那一刻世界观的 updatedAt")
                .isEqualTo(versionBeforePublish);

        // 改世界观正文：快照不变
        assertThat(put("/api/worldviews/" + worldviewId,
                body("worldviewTitle", "灯塔·新", "worldviewContent", "第二版正文"), owner.token())
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> stillSnapshot = getScenarioWorldview(owner.token(), scenarioId);
        assertThat(stillSnapshot.get("worldviewTitle")).as("快照不随世界观编辑变化").isEqualTo("灯塔");
        assertThat(stillSnapshot.get("worldviewContent")).as("快照正文不随世界观编辑变化").isEqualTo("第一版正文");
        assertThat(stillSnapshot.get("versionTime")).isEqualTo(versionBeforePublish);
        // 而世界观自身的实时内容已经变了
        assertThat(getWorldview(owner.token(), worldviewId).get("worldviewContent")).isEqualTo("第二版正文");

        // 已发布：换挂 / 解挂 / 重挂一律 40940
        String anotherWorld = createWorldview(owner.token(), "另一个世界", null);
        assertError(setWorldview(owner.token(), scenarioId, anotherWorld),
                HttpStatus.CONFLICT, WORLDVIEW_LOCKED, "已发布剧本换挂");
        assertError(setWorldview(owner.token(), scenarioId, null),
                HttpStatus.CONFLICT, WORLDVIEW_LOCKED, "已发布剧本解挂");
        assertError(setWorldview(owner.token(), scenarioId, worldviewId),
                HttpStatus.CONFLICT, WORLDVIEW_LOCKED, "已发布剧本重挂同一个");

        // 回退草稿：**不解冻**；GET 仍是 SNAPSHOT（快照存在，与状态无关）
        assertThat(post("/api/scenarios/" + scenarioId + "/unpublish", null, owner.token()).getStatusCode())
                .as("已发布剧本应能撤回成草稿").isEqualTo(HttpStatus.OK);
        assertThat(data(get("/api/scenarios/" + scenarioId, owner.token())).get("status")).isEqualTo("DRAFT");
        assertThat(getScenarioWorldview(owner.token(), scenarioId).get("source"))
                .as("回退草稿后仍读快照（Lead 修订口径）").isEqualTo("SNAPSHOT");
        assertError(setWorldview(owner.token(), scenarioId, null),
                HttpStatus.CONFLICT, WORLDVIEW_LOCKED, "回退草稿后解挂");
        assertError(setWorldview(owner.token(), scenarioId, anotherWorld),
                HttpStatus.CONFLICT, WORLDVIEW_LOCKED, "回退草稿后换挂");

        // 再发布：不重拍（版本时间不变）
        assertThat(publish(owner.token(), scenarioId).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(getScenarioWorldview(owner.token(), scenarioId).get("versionTime"))
                .as("再发布不重拍快照").isEqualTo(versionBeforePublish);
    }

    /**
     * `archive → unarchive` **不重拍快照**（§42.4.3 效力边界①）：归档期间改世界观，
     * 恢复为已发布后读到的仍然是第一次发布时的快照。
     */
    @Test
    void archiveUnarchiveDoesNotReshootSnapshot() {
        Actor admin = admin();
        Actor owner = shop(createGroup(admin), "arch_owner");
        String worldviewId = createWorldview(owner.token(), "归档前标题", "归档前正文");
        String versionBeforePublish = String.valueOf(getWorldview(owner.token(), worldviewId).get("updatedAt"));
        String scenarioId = createScenario(owner.token(), "归档快照剧本", worldviewId);
        publish(owner.token(), scenarioId);

        // 归档 → 改世界观 → 恢复
        assertThat(post("/api/scenarios/" + scenarioId + "/archive", null, owner.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(getScenarioWorldview(owner.token(), scenarioId).get("source")).isEqualTo("SNAPSHOT");
        assertThat(put("/api/worldviews/" + worldviewId,
                body("worldviewContent", "归档期间的新正文"), owner.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(post("/api/scenarios/" + scenarioId + "/unarchive", null, owner.token()).getStatusCode())
                .as("已归档剧本应能恢复为已发布").isEqualTo(HttpStatus.OK);

        Map<String, Object> afterUnarchive = getScenarioWorldview(owner.token(), scenarioId);
        assertThat(afterUnarchive.get("source")).isEqualTo("SNAPSHOT");
        assertThat(afterUnarchive.get("worldviewContent")).as("unarchive 不重拍快照")
                .isEqualTo("归档前正文");
        assertThat(afterUnarchive.get("versionTime")).isEqualTo(versionBeforePublish);

        // 且冻结仍在
        assertError(setWorldview(owner.token(), scenarioId, null),
                HttpStatus.CONFLICT, WORLDVIEW_LOCKED, "恢复后的解挂");
    }

    /**
     * **停用只拦新挂载，不影响已挂剧本**（§42.4.6）：
     * 已挂剧本照常发布并生成快照、读取不受影响；停用期间新挂 / 创建即挂 → `40939`；
     * 重新启用后新挂恢复。
     */
    @Test
    void disabledWorldviewBlocksNewMountsButMountedScenarioKeepsWorking() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "disable_owner");
        String worldviewId = createWorldview(owner.token(), "停用实验", "停用前的正文");
        String mountedScenario = createScenario(owner.token(), "先挂后停用", worldviewId);
        // 第二个已挂剧本保持草稿，用来验「停用期间同值重提不算新挂」
        String stillMountedScenario = createScenario(owner.token(), "同值重提剧本", worldviewId);

        // 停用
        assertThat(post("/api/worldviews/" + worldviewId + "/disable", null, owner.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        // 已挂剧本：发布照常、快照照常
        assertThat(publish(owner.token(), mountedScenario).getStatusCode())
                .as("停用不影响已挂剧本发布").isEqualTo(HttpStatus.OK);
        Map<String, Object> snapshot = getScenarioWorldview(owner.token(), mountedScenario);
        assertThat(snapshot.get("source")).isEqualTo("SNAPSHOT");
        assertThat(snapshot.get("worldviewContent")).isEqualTo("停用前的正文");

        // 同值重复提交不算「新挂载」→ 停用期间仍 200 且不写库（§42.4.6 只拦新挂载）
        String beforeResubmit = String.valueOf(
                data(get("/api/scenarios/" + stillMountedScenario, owner.token())).get("updatedAt"));
        assertThat(setWorldview(owner.token(), stillMountedScenario, worldviewId).getStatusCode())
                .as("同值幂等不受停用影响").isEqualTo(HttpStatus.OK);
        assertThat(String.valueOf(
                data(get("/api/scenarios/" + stillMountedScenario, owner.token())).get("updatedAt")))
                .as("同值重提不写库").isEqualTo(beforeResubmit);

        // 新挂载：40939（换挂也是新挂）
        String freshScenario = createScenario(owner.token(), "停用后新挂", null);
        assertError(setWorldview(owner.token(), freshScenario, worldviewId),
                HttpStatus.CONFLICT, WORLDVIEW_DISABLED, "停用期间新挂");
        assertError(post("/api/scenarios",
                        body("scenarioName", "停用后创建即挂_" + suffix, "worldviewId", worldviewId), owner.token()),
                HttpStatus.CONFLICT, WORLDVIEW_DISABLED, "停用期间创建即挂");
        // 可挂载候选里也不再出现（仅启用）
        assertThat(dataList(get("/api/worldviews/attachable", owner.token())))
                .noneSatisfy(row -> assertThat(row.get("worldviewId")).isEqualTo(worldviewId));

        // 重新启用后新挂恢复
        assertThat(post("/api/worldviews/" + worldviewId + "/enable", null, owner.token()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(setWorldview(owner.token(), freshScenario, worldviewId).getStatusCode())
                .as("重新启用后应能新挂").isEqualTo(HttpStatus.OK);
        assertThat(getScenarioWorldview(owner.token(), freshScenario).get("source")).isEqualTo("LIVE");
    }

    /**
     * **世界观转让后，已挂剧本仍可用**（挂载关系不因转让断开，§42.4.4）：
     * 草稿读取显示**当前**创建者（LIVE 实时），发布时快照记录**那一刻**的创建者；
     * 发布后改世界观也不影响快照。
     */
    @Test
    void mountedScenarioSurvivesWorldviewTransfer() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor original = shop(groupId, "mv_original");
        Actor next = shop(groupId, "mv_next");
        String worldviewId = createWorldview(original.token(), "转让中的世界观", "转让前正文");
        String scenarioId = createScenario(original.token(), "转让时挂着", worldviewId);

        // 转让世界观给 next（同组）
        assertThat(post("/api/worldviews/" + worldviewId + "/transfer",
                body("toUserId", next.userId()), original.token()).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 剧本作者仍是 original；LIVE 读到的创建者是当前创建者 next（挂载关系没断）
        Map<String, Object> live = getScenarioWorldview(original.token(), scenarioId);
        assertThat(live.get("source")).isEqualTo("LIVE");
        assertThat(live.get("creatorId")).as("LIVE 显示世界观当前创建者").isEqualTo(next.userId());

        // 发布：快照记录发布那一刻的创建者（next），且发布时不再校验授权（original 已不是被授权者）
        assertThat(publish(original.token(), scenarioId).getStatusCode())
                .as("转让后已挂剧本照常发布").isEqualTo(HttpStatus.OK);
        Map<String, Object> snapshot = getScenarioWorldview(original.token(), scenarioId);
        assertThat(snapshot.get("source")).isEqualTo("SNAPSHOT");
        assertThat(snapshot.get("creatorId")).isEqualTo(next.userId());
        assertThat(snapshot.get("worldviewContent")).isEqualTo("转让前正文");

        // 新创建者改世界观：快照不变
        assertThat(put("/api/worldviews/" + worldviewId,
                body("worldviewContent", "转让后新正文"), next.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(getScenarioWorldview(original.token(), scenarioId).get("worldviewContent"))
                .as("快照不随转让后的编辑变化").isEqualTo("转让前正文");
    }

    /**
     * 被授权者挂载并发布后，**撤回授权不影响已生成快照**（"已挂剧本继续可用"的另一面）。
     * 同时验证：被授权者的 attachable 与挂载都来自读取时判定的有效授权。
     */
    @Test
    void revokingShareAfterPublishDoesNotBreakSnapshot() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "rs_owner");
        Actor grantee = shop(groupId, "rs_grantee");
        String worldviewId = createWorldview(owner.token(), "授权世界观", "授权正文");
        String shareId = data(post("/api/worldviews/" + worldviewId + "/shares",
                body("toUserId", grantee.userId()), owner.token())).get("shareId").toString();

        String scenarioId = createScenario(grantee.token(), "被授权者的剧本", worldviewId);
        assertThat(getScenarioWorldview(grantee.token(), scenarioId).get("source")).isEqualTo("LIVE");
        assertThat(publish(grantee.token(), scenarioId).getStatusCode())
                .as("被授权者的已挂剧本可以发布").isEqualTo(HttpStatus.OK);

        // 创建者撤回授权
        post("/api/worldviews/" + worldviewId + "/shares/" + shareId + "/revoke", null, owner.token());

        // 剧本作者仍能看自己的剧本；发布后读的是快照，与授权是否还在无关
        Map<String, Object> snapshot = getScenarioWorldview(grantee.token(), scenarioId);
        assertThat(snapshot.get("source")).isEqualTo("SNAPSHOT");
        assertThat(snapshot.get("worldviewContent")).isEqualTo("授权正文");
        // 但世界观详情已不可读（授权没了）
        assertError(get("/api/worldviews/" + worldviewId, grantee.token()),
                HttpStatus.NOT_FOUND, WORLDVIEW_NOT_FOUND, "撤回后读世界观详情");

        // 已冻结：被授权者也不能换挂 / 解挂
        assertError(setWorldview(grantee.token(), scenarioId, null),
                HttpStatus.CONFLICT, WORLDVIEW_LOCKED, "冻结后解挂");
    }

    // ==================================================================
    // 五、权限与 source 的兜底
    // ==================================================================

    /** 未挂世界观的剧本 → `source = NONE`，其余字段全 null（§42.4.4）。 */
    @Test
    void sourceIsNoneWhenScenarioHasNoWorldview() {
        Actor admin = admin();
        Actor owner = shop(createGroup(admin), "none_owner");
        String scenarioId = createScenario(owner.token(), "没挂世界观的剧本", null);

        Map<String, Object> none = getScenarioWorldview(owner.token(), scenarioId);
        assertThat(none.get("source")).isEqualTo("NONE");
        assertThat(none.get("worldviewId")).isNull();
        assertThat(none.get("worldviewTitle")).isNull();
        assertThat(none.get("worldviewContent")).isNull();
        assertThat(none.get("creatorId")).isNull();
        assertThat(none.get("versionTime")).isNull();
        assertThat(data(get("/api/scenarios/" + scenarioId, owner.token())).get("worldviewId")).isNull();
    }

    /**
     * 玩家 → 整个世界观模块与剧本侧两端点都是 `40300`（§42.3 权限口径）。
     * 玩家连"这个 worldviewId 存不存在"都探测不到（先被权限挡）。
     */
    @Test
    void playersCannotUseWorldviewModule() {
        Actor admin = admin();
        Actor player = player(createGroup(admin));

        assertError(get("/api/worldviews", player.token()), HttpStatus.FORBIDDEN, FORBIDDEN, "玩家看世界观列表");
        assertError(post("/api/worldviews", body("worldviewTitle", "玩家不能建"), player.token()),
                HttpStatus.FORBIDDEN, FORBIDDEN, "玩家建世界观");
        assertError(get("/api/worldviews/no-such-" + suffix, player.token()),
                HttpStatus.FORBIDDEN, FORBIDDEN, "玩家读世界观详情");
        assertError(get("/api/worldviews/attachable", player.token()),
                HttpStatus.FORBIDDEN, FORBIDDEN, "玩家看待挂载候选");
        assertError(get("/api/scenarios/no-such-" + suffix + "/worldview", player.token()),
                HttpStatus.FORBIDDEN, FORBIDDEN, "玩家读剧本世界观");
        assertError(put("/api/scenarios/no-such-" + suffix + "/worldview",
                        body("worldviewId", null), player.token()),
                HttpStatus.FORBIDDEN, FORBIDDEN, "玩家改剧本世界观");
    }

    // ==================================================================
    // 六、D60-⑥：全端点权限矩阵（匿名 / 玩家）+ 管理员自建自挂正路径
    // ==================================================================

    /**
     * §42.3 的**全部 14 个端点清单**——**唯一一份**，下面 A / B 两个矩阵共用。
     *
     * 路径里的 `{worldviewId}` / `{scenarioId}` / `{shareId}` 在运行时换成真实 fixture id：
     * 401 / 403 的判据必须打**存在的**资源上，否则 401/403 与 404 混在一起，就分不清是权限挡的
     * 还是资源不存在。
     *
     * 请求体也要给**能通过 Bean Validation 的值**：玩家那条路径会先完成参数解析 / `@Valid`、
     * 再到 `@PreAuthorize`；body 不合法会先被翻成 `40000`，测的就不是 `40300` 了。
     */
    private static final List<Endpoint> WORLDVIEW_ENDPOINTS = List.of(
            new Endpoint(HttpMethod.POST, "/api/worldviews", body("worldviewTitle", "权限矩阵")),
            new Endpoint(HttpMethod.GET, "/api/worldviews", null),
            new Endpoint(HttpMethod.GET, "/api/worldviews/shared", null),
            new Endpoint(HttpMethod.GET, "/api/worldviews/attachable", null),
            new Endpoint(HttpMethod.GET, "/api/worldviews/{worldviewId}", null),
            new Endpoint(HttpMethod.PUT, "/api/worldviews/{worldviewId}", body("worldviewTitle", "权限矩阵改")),
            new Endpoint(HttpMethod.POST, "/api/worldviews/{worldviewId}/enable", null),
            new Endpoint(HttpMethod.POST, "/api/worldviews/{worldviewId}/disable", null),
            new Endpoint(HttpMethod.POST, "/api/worldviews/{worldviewId}/shares",
                    body("toUserId", "endpoint-matrix-target")),
            new Endpoint(HttpMethod.GET, "/api/worldviews/{worldviewId}/shares", null),
            new Endpoint(HttpMethod.POST, "/api/worldviews/{worldviewId}/shares/{shareId}/revoke", null),
            new Endpoint(HttpMethod.POST, "/api/worldviews/{worldviewId}/transfer",
                    body("toUserId", "endpoint-matrix-target")),
            new Endpoint(HttpMethod.PUT, "/api/scenarios/{scenarioId}/worldview", body("worldviewId", null)),
            new Endpoint(HttpMethod.GET, "/api/scenarios/{scenarioId}/worldview", null));

    /** 端点表的一项：方法 + 路径模板 + 可空请求体。 */
    private record Endpoint(HttpMethod method, String path, Map<String, Object> body) {
        String label() {
            return method + " " + path;
        }
    }

    /** 矩阵 fixture：真实的创建者 / 被授权者 / 玩家，以及真实的世界观、剧本、授权行 id。 */
    private record EndpointFixture(Actor owner, Actor grantee, Actor player,
                                   String worldviewId, String scenarioId, String shareId) {
    }

    private EndpointFixture endpointFixture() {
        Actor admin = admin();
        String groupId = createGroup(admin);
        Actor owner = shop(groupId, "matrix_owner");
        Actor grantee = shop(groupId, "matrix_grantee");
        Actor player = player(groupId);
        String worldviewId = createWorldview(owner.token(), "权限矩阵世界观", "正文");
        String shareId = data(post("/api/worldviews/" + worldviewId + "/shares",
                body("toUserId", grantee.userId()), owner.token())).get("shareId").toString();
        String scenarioId = createScenario(owner.token(), "权限矩阵剧本", null);
        return new EndpointFixture(owner, grantee, player, worldviewId, scenarioId, shareId);
    }

    private static String endpointPath(Endpoint endpoint, EndpointFixture fixture) {
        return endpoint.path()
                .replace("{worldviewId}", fixture.worldviewId())
                .replace("{scenarioId}", fixture.scenarioId())
                .replace("{shareId}", fixture.shareId());
    }

    /**
     * **D60-⑥ / A：匿名 `401 / 40100`，全 14 端点矩阵**（§42.3）。
     *
     * 14 条来自上面**唯一的** {@link #WORLDVIEW_ENDPOINTS} 表；除逐条断言外还断言
     * 「表长 == 14」「表内无重复」「实际执行条目数 == 14」——**反空转**：有人删掉一条，
     * 或把同一路径重复写两次凑数，这三条里必有一条会红。
     *
     * 失败信息带 `方法 + 路径`，红在哪条一眼可见。
     */
    @Test
    void anonymousGets401And40100OnAllFourteenWorldviewEndpoints() {
        EndpointFixture fixture = endpointFixture();
        assertThat(WORLDVIEW_ENDPOINTS).as("端点常量表必须覆盖 §42.3 全部 14 个端点").hasSize(14);
        assertThat(WORLDVIEW_ENDPOINTS.stream().map(Endpoint::label).distinct().count())
                .as("端点表内不得有重复项（防止用重复条目掩盖遗漏）").isEqualTo(14);

        int checked = 0;
        for (Endpoint endpoint : WORLDVIEW_ENDPOINTS) {
            String path = endpointPath(endpoint, fixture);
            ResponseEntity<Map> resp = exchange(endpoint.method(), path, endpoint.body(), null);
            assertError(resp, HttpStatus.UNAUTHORIZED, UNAUTHORIZED, "匿名 " + endpoint.label());
            checked++;
        }
        assertThat(checked).as("必须逐条执行全部 14 个端点（防漏测还绿）").isEqualTo(14);
    }

    /**
     * **D60-⑥ / B：玩家 `403 / 40300`，全 14 端点矩阵**（§42.3 权限口径：整个模块与剧本侧
     * 两端点都挂 `@PreAuthorize(Roles.SHOP_OR_ADMIN)`，玩家一律 `40300`）。
     *
     * 与 A 共用同一份 {@link #WORLDVIEW_ENDPOINTS}；反空转断言同样三条（表长 14 / 无重复 /
     * 执行 14 条）。玩家的 body 都能过 `@Valid`，所以挡下请求的只能是方法级权限——
     * 这条判据能区分「某个端点忘挂 `@PreAuthorize`（玩家可读）」这种错法。
     */
    @Test
    void playerGets403And40300OnAllFourteenWorldviewEndpoints() {
        EndpointFixture fixture = endpointFixture();
        assertThat(WORLDVIEW_ENDPOINTS).as("端点常量表必须覆盖 §42.3 全部 14 个端点").hasSize(14);
        assertThat(WORLDVIEW_ENDPOINTS.stream().map(Endpoint::label).distinct().count())
                .as("端点表内不得有重复项（防止用重复条目掩盖遗漏）").isEqualTo(14);

        int checked = 0;
        for (Endpoint endpoint : WORLDVIEW_ENDPOINTS) {
            String path = endpointPath(endpoint, fixture);
            ResponseEntity<Map> resp =
                    exchange(endpoint.method(), path, endpoint.body(), fixture.player().token());
            assertError(resp, HttpStatus.FORBIDDEN, FORBIDDEN, "玩家 " + endpoint.label());
            checked++;
        }
        assertThat(checked).as("必须逐条执行全部 14 个端点（防漏测还绿）").isEqualTo(14);
    }

    /**
     * **D60-⑥ / D：管理员（无组）作为创建者，自建世界观 → 建剧本即挂载 → 发布 → 快照，
     * 整条 HTTP 端到端正路径**（效力边界④「管理员可建自己的世界观并挂载」，此前只有单测覆盖）。
     *
     * 断言链：建 W（标题 + 正文，`creatorId` = 管理员）→ `POST /api/scenarios` 带 `worldviewId`
     * → 草稿 `GET` 为 `LIVE` 且正文一致 → 建章节 + 发布章节 → 发布剧本 → `GET` 为 `SNAPSHOT`、
     * 正文 = 发布时正文、`creatorId` / `versionTime` 非空。
     */
    @Test
    void adminWithoutGroupCanCreateAndMountWorldviewEndToEnd() {
        Actor admin = admin();
        String worldviewId = createWorldview(admin.token(), "管理员的世界观", "发布时正文");
        assertThat(getWorldview(admin.token(), worldviewId).get("creatorId"))
                .as("管理员自建的世界观，创建者就是管理员本人").isEqualTo(admin.userId());

        // 建剧本并带 worldviewId：管理员是创建者，不需要授权
        ResponseEntity<Map> created = post("/api/scenarios",
                body("scenarioName", "管理员的剧本_" + suffix, "worldviewId", worldviewId), admin.token());
        assertThat(created.getStatusCode()).as("%s", created.getBody()).isEqualTo(HttpStatus.OK);
        String scenarioId = data(created).get("scenarioId").toString();
        assertThat(data(created).get("worldviewId")).isEqualTo(worldviewId);

        // 草稿：LIVE 实时正文
        Map<String, Object> live = getScenarioWorldview(admin.token(), scenarioId);
        assertThat(live.get("source")).isEqualTo("LIVE");
        assertThat(live.get("worldviewContent")).isEqualTo("发布时正文");
        assertThat(live.get("creatorId")).isEqualTo(admin.userId());
        assertThat(live.get("versionTime")).as("LIVE 的版本时间 = 世界观当前 updatedAt").isNotNull();

        // 发布前置：章节必须全部已发布（零章节也放行，但这里走一遍真实链路）
        ResponseEntity<Map> chapter = post("/api/scenarios/" + scenarioId + "/chapters",
                body("chapterNo", 1, "chapterName", "第一章", "chapterContent", "章节正文"), admin.token());
        assertThat(chapter.getStatusCode()).as("%s", chapter.getBody()).isEqualTo(HttpStatus.OK);
        String chapterId = data(chapter).get("chapterId").toString();
        assertThat(post("/api/chapters/" + chapterId + "/publish", null, admin.token()).getStatusCode())
                .as("发布章节应当成功").isEqualTo(HttpStatus.OK);

        ResponseEntity<Map> published = publish(admin.token(), scenarioId);
        assertThat(published.getStatusCode()).as("%s", published.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(published).get("status")).isEqualTo("PUBLISHED");

        // 发布后：SNAPSHOT，正文 = 发布时正文，creatorId / versionTime 非空
        Map<String, Object> snapshot = getScenarioWorldview(admin.token(), scenarioId);
        assertThat(snapshot.get("source")).isEqualTo("SNAPSHOT");
        assertThat(snapshot.get("worldviewContent")).as("快照正文 = 发布时正文").isEqualTo("发布时正文");
        assertThat(snapshot.get("creatorId")).as("快照里的世界观创建者非空").isEqualTo(admin.userId());
        assertThat(snapshot.get("versionTime")).as("快照版本时间非空").isNotNull();
    }

    // ==================================================================
    // 辅助
    // ==================================================================

    /** 一个已登录的账号：token 用于发请求，userId 用于授权 / 转让目标。 */
    private record Actor(String token, String userId) {
    }

    private Actor admin() {
        String loginName = "it_wv_admin_" + suffix;
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, Roles.ADMIN);
        return new Actor(login(loginName, DEFAULT_PASSWORD), user.getUserId());
    }

    private String createGroup(Actor admin) {
        return createGroup(admin, "main");
    }

    /** 同一个测试里需要第二个组时用 {@code tag} 区分（组名有唯一约束）。 */
    private String createGroup(Actor admin, String tag) {
        return createShopGroup(admin.token(), "it_wv_group_" + tag + "_" + suffix);
    }

    private Actor shop(String groupId, String tag) {
        String loginName = "it_wv_" + tag + "_" + suffix;
        UserEntity user = userService.createShop(loginName, DEFAULT_PASSWORD, loginName, null, groupId);
        return new Actor(login(loginName, DEFAULT_PASSWORD), user.getUserId());
    }

    private Actor player(String groupId) {
        String loginName = "it_wv_player_" + suffix;
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, Roles.PLAYER, groupId);
        return new Actor(login(loginName, DEFAULT_PASSWORD), user.getUserId());
    }

    /** 用 {@link HashMap}（不是 `Map.of`）以便显式放 `null` 值（如解挂请求、可空正文）。 */
    private static Map<String, Object> body(Object... keyValues) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            body.put(keyValues[i].toString(), keyValues[i + 1]);
        }
        return body;
    }

    private String createWorldview(String token, String title, String content) {
        ResponseEntity<Map> resp = post("/api/worldviews", body("worldviewTitle", title, "worldviewContent", content),
                token);
        assertThat(resp.getStatusCode()).as("建世界观应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("worldviewId").toString();
    }

    private Map<String, Object> getWorldview(String token, String worldviewId) {
        ResponseEntity<Map> resp = get("/api/worldviews/" + worldviewId, token);
        assertThat(resp.getStatusCode()).as("读世界观详情应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private String createScenario(String token, String name, String worldviewId) {
        Map<String, Object> request = body("scenarioName", name + "_" + suffix);
        if (worldviewId != null) {
            request.put("worldviewId", worldviewId);
        }
        ResponseEntity<Map> resp = post("/api/scenarios", request, token);
        assertThat(resp.getStatusCode()).as("建剧本应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("scenarioId").toString();
    }

    private ResponseEntity<Map> publish(String token, String scenarioId) {
        return post("/api/scenarios/" + scenarioId + "/publish", null, token);
    }

    /** PUT 剧本的世界观；`worldviewId = null` 表示解挂（请求体里显式为 null）。 */
    private ResponseEntity<Map> setWorldview(String token, String scenarioId, String worldviewId) {
        return put("/api/scenarios/" + scenarioId + "/worldview", body("worldviewId", worldviewId), token);
    }

    private Map<String, Object> getScenarioWorldview(String token, String scenarioId) {
        ResponseEntity<Map> resp = get("/api/scenarios/" + scenarioId + "/worldview", token);
        assertThat(resp.getStatusCode()).as("读剧本世界观应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private static Map<String, Object> row(List<Map<String, Object>> rows, String key, Object value) {
        return rows.stream().filter(candidate -> value.equals(candidate.get(key))).findFirst()
                .orElseThrow(() -> new AssertionError("列表里找不到 " + key + "=" + value + "：" + rows));
    }

    /** 断言错误响应：HTTP 状态 + 契约码（顺带把 message 打进失败信息）。 */
    private void assertError(ResponseEntity<Map> resp, HttpStatus expectedStatus, int expectedCode, String why) {
        assertThat(resp.getStatusCode()).as("%s → 应当 HTTP %s：%s", why, expectedStatus, resp.getBody())
                .isEqualTo(expectedStatus);
        assertThat(resp.getBody().get("code")).as("%s → 应当是 %d", why, expectedCode)
                .isEqualTo(expectedCode);
    }
}

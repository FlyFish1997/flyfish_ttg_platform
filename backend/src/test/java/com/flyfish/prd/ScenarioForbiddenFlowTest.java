package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 剧本禁用清单的端到端测试（接口契约 §69，业务规则 §27；）。
 *
 * 与 {@link ScenarioFlowTest} / {@link CampaignCharacterFlowTest} 的分工：那两个类守剧本的字段 /
 * 状态机与加卡的既有判序，本类只守本批新增的两条**应用层校验**：
 *
 * - **第 82 条**：候选范围（同组店家 / 管理员 / 空归属才可加入清单）；
 * - **第 83 条**：拉卡进战役时的禁用清单拦截（`40955`）。
 *
 * 每条判据都成对做（正控 + 负控），因为这两条规则最典型的坏实现是「一律放行」或「一律拒绝」——
 * 只测一头的话两种坏实现都能绿。
 *
 * ## 夹具为什么大量直插库
 *
 * 玩家卡的能力只能从商城购买获得（/ `40309`），技能还要装配、物品还要发放——
 * 走接口造「卡上已有生效行」这个**前置状态**要三四步而且会牵进别的规则。
 * 本仓此前既有的做法就是直插 `T_CHARACTER_SKILL` / `T_CHARACTER_TALENT` /
 * `T_CHARACTER_ITEM` 的生效行（见 {@code CharacterStateFlowTest} / {@code ItemUseSkillCastFlowTest}）：
 * 这里测的是「禁用清单拦不拦」，不是「能力怎么获得」。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：只断言「我造的在 / 不在」。
 */
class ScenarioForbiddenFlowTest extends AbstractApiTest {

    // ==================== 第 82 条的写侧：整体替换 ====================

    /**
     * 三份清单能整体写入、读回来分三段且**每条带定义视图**（名字 / 归属 / 定义状态）。
     *
     * 排序口径（契约 §69.3）：`created_at` 升序、同值按 `scenario_forbidden_id` 升序。
     * 一次 PUT 里所有行的 `created_at` 是同一个 `now()`，所以要验顺序必须把时间戳**改成不同的值**——
     * 这里直接把库里三行的 `created_at` 设成一正一反，再读回来断言。不这么做的话
     * 「按 id 升序」与「按插入顺序」这两种实现对测试都是绿的，顺序口径等于没测。
     */
    @Test
    void threeListsReadBackInOrderWithDefinitionViews() {
        World world = newWorld("三清");
        String skillA = createSkill(world.token(), "技能甲");
        String skillB = createSkill(world.token(), "技能乙");
        String talent = createTalent(world.token(), "天赋丙");
        String item = createItem(world.token(), "物品丁");

        putForbiddenOk(world.token(), world.scenarioId(),
                List.of(talent), List.of(skillA, skillB), List.of(item));

        // 把两行技能的时间戳设成一晚一早，反着插入顺序
        touchForbiddenCreatedAt(world.scenarioId(), skillB, LocalDateTime.of(2026, 1, 1, 8, 0));
        touchForbiddenCreatedAt(world.scenarioId(), skillA, LocalDateTime.of(2026, 3, 3, 8, 0));

        Map<String, Object> view = data(get("/api/scenarios/" + world.scenarioId() + "/forbidden", world.token()));
        assertThat(view.get("scenarioId")).isEqualTo(world.scenarioId());
        assertThat(targetIds(rowsOf(view, "talents"))).containsExactly(talent);
        assertThat(targetIds(rowsOf(view, "skills"))).as("created_at 升序（不是插入顺序）")
                .containsExactly(skillB, skillA);
        assertThat(targetIds(rowsOf(view, "items"))).containsExactly(item);

        // 每条带定义视图：名字取定义表的 name 列，归属是创建者，状态是定义自身的状态
        Map<String, Object> skillRow = rowsOf(view, "skills").get(0);
        assertThat(skillRow.get("targetName")).isEqualTo("技能乙_" + suffix);
        assertThat(skillRow.get("creatorId")).isEqualTo(world.shopId());
        assertThat(skillRow.get("definitionStatus")).as("定义自身是启用").isEqualTo("ENABLED");
        assertThat(rowsOf(view, "talents").get(0).get("targetName")).isEqualTo("天赋丙_" + suffix);
        assertThat(rowsOf(view, "items").get(0).get("targetName")).isEqualTo("物品丁_" + suffix);

        // 直接塞一行指向**不存在的技能**（脏数据）：读清单时它不返回，也不抛错
        // （契约 §69.3「定义已被物理删掉时该条不返回（不抛错）；targetName 因此永不为 null」）
        insertForbiddenRow(world.scenarioId(), "SKILL", "it_ghost_skill_" + suffix);
        Map<String, Object> dirty = data(get("/api/scenarios/" + world.scenarioId() + "/forbidden",
                world.token()));
        assertThat(targetIds(rowsOf(dirty, "skills"))).as("指向已删定义的清单行不返回")
                .containsExactly(skillB, skillA);
        assertThat(rowsOf(dirty, "skills")).allSatisfy(row ->
                assertThat(row.get("targetName")).as("targetName 永不为 null").isNotNull());
    }

    /**
     * 整体替换的语义：第二次 PUT 只保留新列表（**不是增量**），行 id 会变但内容按 `targetId` 比。
     *
     * 同一条还验「清空」：`null` 与空数组都按「清空」处理（契约 §69.3）。
     */
    @Test
    void replaceIsWholeReplacementNotIncrementAndCanClear() {
        World world = newWorld("整体替换");
        String skill1 = createSkill(world.token(), "保留技能");
        String skill2 = createSkill(world.token(), "将被移除技能");

        putForbiddenOk(world.token(), world.scenarioId(), List.of(), List.of(skill1, skill2), List.of());
        String rowIdFirst = forbiddenRowId(world.scenarioId(), skill1);

        // 第二次只给 skill1：skill2 必须消失（整体替换），skill1 的行是新建的（id 变）
        Map<String, Object> after = putForbiddenOk(world.token(), world.scenarioId(),
                List.of(), List.of(skill1), List.of());
        assertThat(targetIds(rowsOf(after, "skills"))).containsExactly(skill1);
        assertThat(forbiddenRowId(world.scenarioId(), skill1))
                .as("第二次的行 id 与第一次必须不同（删了重建），才能证明不是复用")
                .isNotEqualTo(rowIdFirst);
        assertThat(forbiddenRowIdOrNull(world.scenarioId(), skill2)).as("不在新列表里就该被删掉").isNull();

        // 清空：三个列表都给 null 与给空数组是同一件事
        Map<String, Object> cleared = putForbiddenOk(world.token(), world.scenarioId(), null, null, null);
        assertThat(rowsOf(cleared, "skills")).isEmpty();
        assertThat(rowsOf(cleared, "talents")).isEmpty();
        assertThat(rowsOf(cleared, "items")).isEmpty();
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_scenario_forbidden where scenario_id = ?",
                Integer.class, world.scenarioId())).isZero();
    }

    // ==================== 第 82 条：候选范围 ====================

    /**
     * 候选范围（契约 §69.4）的四种情况逐条判：
     *
     * | 定义创建者 | 结论 |
     * |---|---|
     * | 同组店家 | 可加入 |
     * | 别组店家 | 不可（`40310`） |
     * | 管理员 | 可加入（官方内容） |
     * | `creator_id` 为空的历史定义 | 可加入 |
     *
     * 判定基准是**剧本创建者**的组（不是操作者的组）——所以别组店家的定义既不出现在候选里，
     * 直接 PUT 也会被 `40310` 拒。两头都断，才能证明「候选过滤」与「保存校验」是同一份判定。
     */
    @Test
    void candidateScopeFollowsScenarioCreatorGroup() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "禁用清单组A-" + suffix);
        String groupB = createShopGroup(admin, "禁用清单组B-" + suffix);
        World world = newWorldInGroup("候选", groupA);
        String shopB = createShopInGroup("it_forb_gb_" + suffix, groupB);
        String shopNoGroup = createShopInGroup("it_forb_ng_" + suffix, null);

        String byAdmin = createSkill(admin, "官方技能");
        String bySame = createSkill(world.token(), "同组技能");
        String byOther = createSkill(shopB, "别组技能");
        String byNoGroup = createSkill(shopNoGroup, "无组技能");
        String legacy = insertLegacySkill("历史技能");

        List<String> candidates = targetIds(candidatesOf(world.token(), world.scenarioId(), "SKILL"));
        assertThat(candidates).as("同组店家的可见").contains(bySame);
        assertThat(candidates).as("管理员建的可见").contains(byAdmin);
        assertThat(candidates).as("creator_id 为空的历史定义可见").contains(legacy);
        assertThat(candidates).as("别组店家的不可见").doesNotContain(byOther);
        assertThat(candidates).as("只有一侧无组是不同组，不是通配符").doesNotContain(byNoGroup);

        // 负控：别组 / 无组的定义直接 PUT → 40310（与候选过滤同一份判定）
        assertError(putForbidden(world.token(), world.scenarioId(), List.of(), List.of(byOther), List.of()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN_CONTENT_NOT_ALLOWED);
        assertError(putForbidden(world.token(), world.scenarioId(), List.of(), List.of(byNoGroup), List.of()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN_CONTENT_NOT_ALLOWED);

        // 正控：管理员建的与空归属的都能写进去
        Map<String, Object> ok = putForbiddenOk(world.token(), world.scenarioId(),
                List.of(), List.of(byAdmin, legacy, bySame), List.of());
        assertThat(targetIds(rowsOf(ok, "skills"))).containsExactlyInAnyOrder(byAdmin, legacy, bySame);

        // 天赋 / 物品走同一条判定：别组的各自 40310（不是只对技能生效）
        String otherTalent = createTalent(shopB, "别组天赋");
        String otherItem = createItem(shopB, "别组物品");
        assertError(putForbidden(world.token(), world.scenarioId(), List.of(otherTalent), List.of(), List.of()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN_CONTENT_NOT_ALLOWED);
        assertError(putForbidden(world.token(), world.scenarioId(), List.of(), List.of(), List.of(otherItem)),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN_CONTENT_NOT_ALLOWED);
    }

    /**
     * candidates **只出启用中的定义**（契约 §69.3）——停用的定义不该被新加进清单；
     * 但 PUT **不做状态过滤**：停用的定义已经留在清单里时要能存回去，否则用户每存一次清单
     * 就会被静默清掉一条（§69.10）。
     */
    @Test
    void candidatesOnlyReturnEnabledButReplaceKeepsDisabled() {
        World world = newWorld("停用定义");
        String enabledSkill = createSkill(world.token(), "启用技能");
        String disabledSkill = createSkill(world.token(), "停用技能");
        post("/api/skills/" + disabledSkill + "/disable", null, world.token());

        List<String> candidates = targetIds(candidatesOf(world.token(), world.scenarioId(), "SKILL"));
        assertThat(candidates).contains(enabledSkill);
        assertThat(candidates).as("停用的定义不进候选").doesNotContain(disabledSkill);

        // 先把它加进清单（此时还启用）→ 再停用 → 读回来仍在，且 definitionStatus = DISABLED
        putForbiddenOk(world.token(), world.scenarioId(), List.of(), List.of(disabledSkill), List.of());
        Map<String, Object> view = data(get("/api/scenarios/" + world.scenarioId() + "/forbidden", world.token()));
        assertThat(targetIds(rowsOf(view, "skills"))).as("停用不等于从清单消失").containsExactly(disabledSkill);
        assertThat(rowsOf(view, "skills").get(0).get("definitionStatus")).isEqualTo("DISABLED");

        // 再存一次同样的清单（PUT 不过滤状态）→ 仍 200 且那条还在
        Map<String, Object> again = putForbiddenOk(world.token(), world.scenarioId(),
                List.of(), List.of(disabledSkill), List.of());
        assertThat(targetIds(rowsOf(again, "skills"))).containsExactly(disabledSkill);
    }

    // ==================== 两个端点的判序与错误码 ====================

    /**
     * `forbiddenType` 缺失 / 空白 / 不认识 → `40000`（契约 §69.3 第 2 个端点）。
     *
     * 复用 `DictService#requireCode`：码值真源是字典，不在这里另写一份比对。
     */
    @Test
    void invalidForbiddenTypeIsParamInvalid() {
        World world = newWorld("类型非法");
        String base = "/api/scenarios/" + world.scenarioId() + "/forbidden/candidates";
        assertError(get(base, world.token()), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertError(get(base + "?forbiddenType=", world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertError(get(base + "?forbiddenType=SKILLS", world.token()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // 正控：三个合法码值都 200（否则上面的 400 可能只是因为端点整体坏了）
        for (String type : List.of("SKILL", "TALENT", "ITEM")) {
            assertThat(get(base + "?forbiddenType=" + type, world.token()).getStatusCode())
                    .as("forbiddenType=%s 应当可用", type).isEqualTo(HttpStatus.OK);
        }
    }

    /**
     * 写权限与判序（契约 §69.3 判序 ①）：剧本不存在 → `SCENARIO_NOT_FOUND`（由
     * `ScenarioService#requireOwnedBy` 唯一实现给出）；不是创建者 → `40302`。
     *
     * **管理员不特殊**：管理员改别人的剧本清单一样 `40302`（与 §68 的剧本写权同口径）。
     * ⚠️ 契约 §69.3 正文把「剧本不存在」写成 `40400`，但本批要求复用
     * `requireOwnedBy`，它给的是 `40401`（`SCENARIO_NOT_FOUND`，message「剧本不存在」）——
     * 这里按**既有实现**断言，差异已在批次回执里报给 Lead。
     *
     * 另外钉住剧本模块的**读权限**口径：本批三个端点读也收紧到 `SHOP_OR_ADMIN`，
     * 玩家 `40300`（不是 40302——玩家连"这剧本存不存在"都不该知道，与
     * `ScenarioController` 的既有 15 个读接口同一条）。玩家不能有这三份清单的可见性，
     * 否则等于从清单反推出剧本里有哪些技能 / 天赋 / 物品。
     */
    @Test
    void writeRequiresScenarioOwnershipAndAdminIsNotSpecial() {
        World world = newWorld("归属");
        String other = createShopInGroup("it_forb_other_" + suffix, null);
        String admin = adminToken();
        String player = createUserAndLogin("it_forb_player_" + suffix, Roles.PLAYER);
        String skillA = createSkill(world.token(), "我的技能");

        // 别人（含管理员）动我的清单 → 40302；读也一样（清单是剧本属性，读也走 requireOwnedBy）
        for (String token : List.of(other, admin)) {
            assertError(putForbidden(token, world.scenarioId(), List.of(), List.of(skillA), List.of()),
                    HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
            assertError(get("/api/scenarios/" + world.scenarioId() + "/forbidden", token),
                    HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
            assertError(get("/api/scenarios/" + world.scenarioId() + "/forbidden/candidates?forbiddenType=SKILL",
                    token), HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        }

        // 玩家：角色不许（40300），三个端点一致
        assertError(get("/api/scenarios/" + world.scenarioId() + "/forbidden", player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertError(get("/api/scenarios/" + world.scenarioId() + "/forbidden/candidates?forbiddenType=SKILL",
                player), HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertError(putForbidden(player, world.scenarioId(), List.of(), List.of(skillA), List.of()),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);

        // 剧本不存在 → SCENARIO_NOT_FOUND（判序在归属之前）
        assertError(putForbidden(world.token(), "it_missing_sc_" + suffix,
                        List.of(), List.of(skillA), List.of()),
                HttpStatus.NOT_FOUND, ErrorCode.SCENARIO_NOT_FOUND);
        assertError(get("/api/scenarios/it_missing_sc_" + suffix + "/forbidden", world.token()),
                HttpStatus.NOT_FOUND, ErrorCode.SCENARIO_NOT_FOUND);
    }

    /**
     * PUT 的字段与引用判序（契约 §69.3 判序 ②③④）：
     *
     * - 列表内 `null` / 空串 id → `40000`（不能让 `findById` 抛 500）；
     * - 列表内重复 id → `40000`（提前拦，否则插入撞唯一键变 500）；
     * - 逐 id 存在性：技能 `40423` / 天赋 `40422` / 物品 `40415`。
     *
     * 判序：**格式（②③）先于引用存在性（④）**——一条既重复又不存在的 id 报 `40000` 而不是 404。
     */
    @Test
    void replaceValidatesIdsInContractOrder() {
        World world = newWorld("判序");
        String skill = createSkill(world.token(), "判序技能");

        assertError(putForbidden(world.token(), world.scenarioId(),
                        List.of(), listWithNull(skill), List.of()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertError(putForbidden(world.token(), world.scenarioId(),
                        List.of(), List.of(skill, skill), List.of()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // 判序：既重复又不存在 → 40000（重复先报）
        assertError(putForbidden(world.token(), world.scenarioId(), List.of(),
                        List.of("it_missing_skill_" + suffix, "it_missing_skill_" + suffix), List.of()),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        assertError(putForbidden(world.token(), world.scenarioId(),
                        List.of(), List.of("it_missing_skill_" + suffix), List.of()),
                HttpStatus.NOT_FOUND, ErrorCode.SKILL_NOT_FOUND);
        assertError(putForbidden(world.token(), world.scenarioId(),
                        List.of("it_missing_talent_" + suffix), List.of(), List.of()),
                HttpStatus.NOT_FOUND, ErrorCode.TALENT_NOT_FOUND);
        assertError(putForbidden(world.token(), world.scenarioId(),
                        List.of(), List.of(), List.of("it_missing_item_" + suffix)),
                HttpStatus.NOT_FOUND, ErrorCode.ITEM_NOT_FOUND);

        // 失败不写库：上面一串报错之后清单仍然为空
        assertThat(rowsOf(data(get("/api/scenarios/" + world.scenarioId() + "/forbidden", world.token())),
                "skills")).isEmpty();
    }

    // ==================== 第 83 条：拉卡拦截 ====================

    /**
     * 三类**各自单独**命中都要拦，且 message 带对应的类别词与名字（契约 §69.5 的格式）。
     *
     * 每类用一张新卡单独测：一张卡同时命中三类在下面那条用例里，这里要证明的是
     * 「只命中一类也会被拦下」——否则「某一类根本没参与判定」这种坏实现会漏过去。
     */
    @Test
    void addCardIsBlockedByEachCategoryIndividually() {
        World world = newWorld("逐类");
        String skillForbidden = createSkill(world.token(), "禁用技能");
        String talentForbidden = createTalent(world.token(), "禁用天赋");
        String itemForbidden = createItem(world.token(), "禁用物品");
        putForbiddenOk(world.token(), world.scenarioId(),
                List.of(talentForbidden), List.of(skillForbidden), List.of(itemForbidden));

        // ① 只命中技能
        String skillCard = newNpcCard(world.token(), "带禁技卡");
        insertCharacterSkill(skillCard, skillForbidden, "EQUIPPED");
        String skillMessage = addCardMessage(world, skillCard);
        assertThat(skillMessage).contains("带禁技卡_" + suffix);
        assertThat(skillMessage).contains("技能「禁用技能_" + suffix + "」");
        assertThat(skillMessage).as("没命中的类不出现").doesNotContain("天赋「").doesNotContain("物品「");

        // ② 只命中天赋
        String talentCard = newNpcCard(world.token(), "带禁天赋卡");
        insertCharacterTalent(talentCard, talentForbidden, "EFFECTIVE");
        String talentMessage = addCardMessage(world, talentCard);
        assertThat(talentMessage).contains("天赋「禁用天赋_" + suffix + "」");
        assertThat(talentMessage).doesNotContain("技能「").doesNotContain("物品「");

        // ③ 只命中物品
        String itemCard = newNpcCard(world.token(), "带禁物卡");
        insertCharacterItem(itemCard, itemForbidden, "HELD");
        String itemMessage = addCardMessage(world, itemCard);
        assertThat(itemMessage).contains("物品「禁用物品_" + suffix + "」");
        assertThat(itemMessage).doesNotContain("技能「").doesNotContain("天赋「");

        // 负控：这张卡没有被拦下的前提是「卡根本不在这战役里」——确认三张卡都没进去
        assertThat(campaignCharacterIds(world)).doesNotContain(skillCard, talentCard, itemCard);
    }

    /**
     * 三类同时命中：message 必须**同时**出现三个类别词与三个名字（契约 §69.5：
     * 「三类命中项都要列，不是只报第一条」）。
     *
     * 格式也逐字钉住：`角色卡「<卡名>」不能进这个战役：剧本禁用了它当前生效的 技能「A」、天赋「B」、物品「C」`。
     */
    @Test
    void addCardMessageListsAllThreeCategories() {
        World world = newWorld("三类");
        String skillForbidden = createSkill(world.token(), "三技");
        String talentForbidden = createTalent(world.token(), "三天");
        String itemForbidden = createItem(world.token(), "三物");
        putForbiddenOk(world.token(), world.scenarioId(),
                List.of(talentForbidden), List.of(skillForbidden), List.of(itemForbidden));

        String card = newNpcCard(world.token(), "全命中卡");
        insertCharacterSkill(card, skillForbidden, "EQUIPPED");
        insertCharacterTalent(card, talentForbidden, "EFFECTIVE");
        insertCharacterItem(card, itemForbidden, "HELD");

        ResponseEntity<Map> resp = addCard(world.token(), world.cardCampaignId(), card);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.CARD_FORBIDDEN_IN_SCENARIO.code());
        assertThat(resp.getBody().get("message").toString()).as("message 格式逐字（契约 §69.5）")
                .isEqualTo("角色卡「全命中卡_" + suffix + "」不能进这个战役："
                        + "剧本禁用了它当前生效的 技能「三技_" + suffix + "」、"
                        + "天赋「三天_" + suffix + "」、物品「三物_" + suffix + "」");
        assertThat(campaignCharacterIds(world)).as("被拦下的卡不能落库").doesNotContain(card);
    }

    /**
     * **未生效的行不拦**（用户 2026-11-03 第 1 条拍板）：已拆下的技能、失效的天赋、已移除的物品
     * 都不算命中——判定只读三张关联表里 `EQUIPPED` / `EFFECTIVE` / `HELD` 的行。
     *
     * 这是本批最容易写歪的一条：把「卡上有这条天赋」当成命中，会让拆下 / 失效 / 移除形同虚设。
     */
    @Test
    void nonEffectiveRowsDoNotBlock() {
        World world = newWorld("未生效");
        String skillForbidden = createSkill(world.token(), "拆下技能");
        String talentForbidden = createTalent(world.token(), "失效天赋");
        String itemForbidden = createItem(world.token(), "已移除物品");
        putForbiddenOk(world.token(), world.scenarioId(),
                List.of(talentForbidden), List.of(skillForbidden), List.of(itemForbidden));

        String card = newNpcCard(world.token(), "未生效卡");
        insertCharacterSkill(card, skillForbidden, "UNEQUIPPED");
        insertCharacterTalent(card, talentForbidden, "INVALID");
        insertCharacterItem(card, itemForbidden, "REMOVED");

        Map<String, Object> view = addCardOk(world.token(), world.cardCampaignId(), card);
        assertThat(view.get("characterId")).isEqualTo(card);
        assertThat(campaignCharacterIds(world)).contains(card);
    }

    /**
     * **不回溯 + 判序**（用户第 2、3 条拍板，契约 §69.5）：
     *
     * 1. 卡先成功进战役；
     * 2. 之后把它的技能加进禁用清单 → **不踢它出去**（战役角色卡列表里仍在，读接口 200）；
     * 3. 再拉同一张卡 → `40920` 而不是 `40955`——证明禁用清单这一判（⑦）确实排在
     *    「同卡已存在」（⑥）之后，也证明「改清单不回溯」不是靠"每次都重判"实现的。
     */
    @Test
    void cardAlreadyInCampaignIsNotRetroactivelyBlocked() {
        World world = newWorld("不回溯");
        String skillForbidden = createSkill(world.token(), "后加禁令");
        String card = newNpcCard(world.token(), "先入团卡");
        insertCharacterSkill(card, skillForbidden, "EQUIPPED");

        addCardOk(world.token(), world.cardCampaignId(), card);
        putForbiddenOk(world.token(), world.scenarioId(), List.of(), List.of(skillForbidden), List.of());

        assertThat(campaignCharacterIds(world)).as("改清单不踢存量行").contains(card);
        assertError(addCard(world.token(), world.cardCampaignId(), card),
                HttpStatus.CONFLICT, ErrorCode.CARD_ALREADY_IN_CAMPAIGN);
    }

    // ==================== 夹具：身份与剧本 / 战役 ====================

    /** 一个「店家 + 剧本 + 战役」的世界（剧本已发布并上架，战役可加卡）。 */
    private record World(String token, String shopId, String scenarioId, String cardCampaignId) {
    }

    private World newWorld(String label) {
        return newWorldInGroup(label, null);
    }

    /** 同上，但店家归属一个指定分组（候选范围的判据要用）。 */
    private World newWorldInGroup(String label, String groupId) {
        String loginName = "it_forb_" + label + "_" + suffix;
        String token = createShopInGroup(loginName, groupId);
        String scenarioId = shelveNewScenario(token, "禁用清单剧本" + label);
        String campaignId = createCampaign(token, scenarioId, "禁用清单团" + label);
        return new World(token, userIdOf(token), scenarioId, campaignId);
    }

    private String adminToken() {
        return createUserAndLogin("it_forb_admin_" + suffix, Roles.ADMIN);
    }

    private String createShopInGroup(String loginName, String groupId) {
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, Roles.SHOP, groupId);
        assertThat(user.getUserId()).as("造店家账号应当成功").isNotBlank();
        return login(loginName, DEFAULT_PASSWORD);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    /** 建剧本 → 发布章节 → 发布剧本 → 建书架并上架（开团的前置，与既有夹具同一套）。 */
    private String shelveNewScenario(String token, String name) {
        String scenarioId = data(post("/api/scenarios",
                Map.of("scenarioName", name + "_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves", Map.of("bookshelfName", "书架_" + suffix), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", Map.of("scenarioId", scenarioId), token);
        return scenarioId;
    }

    private String createCampaign(String token, String scenarioId, String name) {
        ResponseEntity<Map> resp = post("/api/campaigns",
                Map.of("campaignName", name + "_" + suffix, "scenarioId", scenarioId), token);
        assertThat(resp.getStatusCode()).as("建战役应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignId").toString();
    }

    // ==================== 夹具：定义与角色卡 ====================

    private String createSkill(String token, String name) {
        ResponseEntity<Map> resp = post("/api/skills",
                Map.of("skillName", name + "_" + suffix, "skillType", "ACTIVE", "skillLevel", 1,
                        "costs", List.of(Map.of("costType", "PROFESSION", "costAmount", 1))), token);
        assertThat(resp.getStatusCode()).as("建技能应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("skillId").toString();
    }

    private String createTalent(String token, String name) {
        ResponseEntity<Map> resp = post("/api/talents",
                Map.of("talentName", name + "_" + suffix, "talentType", "GENERAL", "talentLevel", 1), token);
        assertThat(resp.getStatusCode()).as("建天赋应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("talentId").toString();
    }

    private String createItem(String token, String name) {
        ResponseEntity<Map> resp = post("/api/items",
                Map.of("itemName", name + "_" + suffix, "itemType", "WEAPON", "volume", 1), token);
        assertThat(resp.getStatusCode()).as("建物品应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("itemId").toString();
    }

    /** `creator_id` 为空的历史定义（的归属列引入之前的那一类）：候选范围必须放行。 */
    private String insertLegacySkill(String name) {
        String skillId = newId("legacy_skl_");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_skill"
                        + " (skill_id, creator_id, skill_name, skill_type, status,"
                        + " created_at, updated_at) values (?, null, ?, 'ACTIVE', 'ENABLED', ?, ?)",
                skillId, name + "_" + suffix, now, now);
        return skillId;
    }

    private String newNpcCard(String token, String name) {
        String characterId = data(post("/api/npc-characters",
                Map.of("characterName", name + "_" + suffix,
                        "gender", "M", "raceId", fixtureRaceId()), token)).get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, token);
        return characterId;
    }

    /** 卡上的技能行：**直插库**（走接口要经过「商城购买 → 待授予 → 授予」，那是别的批次的规则）。 */
    private void insertCharacterSkill(String characterId, String skillId, String status) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_skill"
                        + " (character_skill_id, character_id, skill_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                newId("cs_"), characterId, skillId, status, now, now);
    }

    private void insertCharacterTalent(String characterId, String talentId, String status) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_talent"
                        + " (character_talent_id, character_id, talent_id, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                newId("ct_"), characterId, talentId, status, now, now);
    }

    private void insertCharacterItem(String characterId, String itemId, String status) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_character_item"
                        + " (character_item_id, character_id, item_id, equip_slot, quantity, status,"
                        + " created_at, updated_at) values (?, ?, ?, null, 1, ?, ?, ?)",
                newId("ci_"), characterId, itemId, status, now, now);
    }

    // ==================== 夹具：三个端点 ====================

    private ResponseEntity<Map> getForbidden(String token, String scenarioId) {
        return get("/api/scenarios/" + scenarioId + "/forbidden", token);
    }

    private ResponseEntity<Map> putForbidden(String token, String scenarioId,
                                             List<String> talentIds, List<String> skillIds,
                                             List<String> itemIds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("talentIds", talentIds);
        body.put("skillIds", skillIds);
        body.put("itemIds", itemIds);
        return put("/api/scenarios/" + scenarioId + "/forbidden", body, token);
    }

    private Map<String, Object> putForbiddenOk(String token, String scenarioId,
                                               List<String> talentIds, List<String> skillIds,
                                               List<String> itemIds) {
        ResponseEntity<Map> resp = putForbidden(token, scenarioId, talentIds, skillIds, itemIds);
        assertThat(resp.getStatusCode()).as("整体替换应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private ResponseEntity<Map> candidatesOf(String token, String scenarioId, String type) {
        ResponseEntity<Map> resp = get(
                "/api/scenarios/" + scenarioId + "/forbidden/candidates?forbiddenType=" + type, token);
        assertThat(resp.getStatusCode()).as("候选清单应当可读：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return resp;
    }

    private ResponseEntity<Map> addCard(String token, String campaignId, String characterId) {
        return post("/api/campaigns/" + campaignId + "/characters",
                Map.of("characterId", characterId), token);
    }

    private Map<String, Object> addCardOk(String token, String campaignId, String characterId) {
        ResponseEntity<Map> resp = addCard(token, campaignId, characterId);
        assertThat(resp.getStatusCode()).as("加卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    /** 加卡被拦时取 message（先把状态码与错误码钉住，再返回消息给逐字断言）。 */
    private String addCardMessage(World world, String characterId) {
        ResponseEntity<Map> resp = addCard(world.token(), world.cardCampaignId(), characterId);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.CARD_FORBIDDEN_IN_SCENARIO.code());
        return resp.getBody().get("message").toString();
    }

    private List<String> campaignCharacterIds(World world) {
        return dataList(get("/api/campaigns/" + world.cardCampaignId() + "/characters", world.token()))
                .stream().map(row -> row.get("characterId").toString()).toList();
    }

    // ==================== 查库与断言辅助 ====================

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> rowsOf(Map<String, Object> view, String key) {
        Object value = view.get(key);
        assertThat(value).as("视图里应当有 %s 数组", key).isInstanceOf(List.class);
        return new ArrayList<>((List<Map<String, Object>>) value);
    }

    private List<String> targetIds(ResponseEntity<Map> resp) {
        return targetIds(dataList(resp));
    }

    private List<String> targetIds(List<Map<String, Object>> rows) {
        return rows.stream().map(row -> row.get("targetId").toString()).toList();
    }

    private String forbiddenRowId(String scenarioId, String targetId) {
        String rowId = forbiddenRowIdOrNull(scenarioId, targetId);
        assertThat(rowId).as("清单里应当有 %s", targetId).isNotNull();
        return rowId;
    }

    private String forbiddenRowIdOrNull(String scenarioId, String targetId) {
        List<String> ids = jdbc.queryForList(
                "select scenario_forbidden_id from public.t_scenario_forbidden"
                        + " where scenario_id = ? and target_id = ?",
                String.class, scenarioId, targetId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** 直接落一行清单（造脏数据用：目标定义不存在，见对应用例的注释）。 */
    private void insertForbiddenRow(String scenarioId, String forbiddenType, String targetId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_scenario_forbidden"
                        + " (scenario_forbidden_id, scenario_id, forbidden_type, target_id,"
                        + " created_at, updated_at) values (?, ?, ?, ?, ?, ?)",
                newId("sf_"), scenarioId, forbiddenType, targetId, now, now);
    }

    /** 把清单行的 `created_at` 改成指定值（用真实时间戳验排序口径，见对应用例的注释）。 */
    private void touchForbiddenCreatedAt(String scenarioId, String targetId, LocalDateTime value) {
        int updated = jdbc.update("update public.t_scenario_forbidden set created_at = ?, updated_at = ?"
                + " where scenario_id = ? and target_id = ?", value, value, scenarioId, targetId);
        assertThat(updated).as("应当改到一行：%s", targetId).isEqualTo(1);
    }

    private List<String> listWithNull(String id) {
        List<String> ids = new ArrayList<>();
        ids.add(id);
        ids.add(null);
        return ids;
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody()).isEqualTo(code.code());
    }
}

package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 147（用户 2026-12-03 新口径，基于批次 146 的对话模块）：**角色对话框（气泡）+ 一回合一次说话 + 100 字上限**。
 *
 * # 本批口径（不得改动）
 *
 * ① 角色说话时，战役桌面角色立绘头顶显示对话框（气泡）；
 * ② 角色成功做**任意**行动后（含结束回合）气泡消失；
 * ③ 角色**一回合只能说一次话**；
 * ④ 内容**不超过 100 字**；
 * ⑤ 「对话」按钮旁新增问号图标，悬浮显示对话规则（纯前端，不在本类判据内）。
 *
 * # 关键实现口径（与实现方的约定，本类据此断言）
 *
 * - 气泡**派生、不落库**：{@code GET /api/campaigns/{id}/board} 的 {@code characters[]} 多两项
 *   {@code speechBubbleText}（无气泡为 {@code null}）与 {@code speechBubbleRoundNo}；
 *   判定 = **本回合该角色最后一条行动是不是 SAY**（是且有 say_text → 有气泡）。
 *   于是「SAY 之后再行动」天然让气泡消失，不需要额外清理逻辑——这正是
 *   {@link #bubbleDisappearsAfterAnyLaterAction} 与 {@link #bubbleDoesNotSurviveIntoTheNextRound}
 *   两个用例要钉住的性质。
 * - 「一回合一次」是新错误码 40969 {@code SAY_ONCE_PER_ROUND}（HTTP 409），写法与既有
 *   {@code requireWeaponAttackAvailable}（每角色每战役回合最多一次武器攻击）同构：统计口径是
 *   {@code T_CAMPAIGN_ACTION} 上「本战役 + 本角色 + 当前战役回合 + action_type = SAY」的行数。
 * - 「100 字」是 {@code MAX_SAY_TEXT} 由 500 改成 100（DB 列宽仍 500，schema 不变）。
 *
 * # 每个用例守哪一条判据
 *
 * | 用例 | 判据 |
 * |---|---|
 * | {@link #sayTextBoundaryAccepts99And100ButRejects101} | ④ 99 / 100 字放行；101 字 → 400 + 40000，且**一行都不留**（行动流水与对话记录都不变） |
 * | {@link #secondSayInTheSameRoundIsRejectedAndWritesNothing} | ③ 同角色同回合第二次 SAY → 409 + 40969；行动行数与对话记录都不变（负控） |
 * | {@link #nextRoundAllowsAnotherSay} | ③ 换回合后可以再说 → 200（证明闸门按回合号放开，不是「一辈子一次」） |
 * | {@link #otherCharacterIsUnaffectedBySomeoneElsesSay} | ③ 甲说过之后乙本回合仍能说 → 200（证明闸门按「角色 × 回合」而不是「回合」） |
 * | {@link #bubbleShowsWhatWasSaidInThisRound} | ①② 气泡出现：文本 = 那句话、回合号 = 当前回合；没说话的角色为 null（负控） |
 * | {@link #bubbleDisappearsAfterAnyLaterAction} | ② SAY 后 MOVE 与 END_TURN 都让气泡消失（两类都验，证明不是只清了某一种行动） |
 * | {@link #oneCharactersBubbleIsNotClearedByAnotherAction} | ② 按角色独立：甲再行动只清甲的气泡，乙的气泡还在 |
 * | {@link #bubbleDoesNotSurviveIntoTheNextRound} | ② 跨回合不残留：第 1 回合 SAY 后不行动 → 第 2 回合气泡为 null |
 *
 * # 夹具纪律
 *
 * 世界（店家 / 剧本 / 章节 / 地图 / 战役）、角色卡、拉卡全部走**真实接口**——它们是本批被测行为的上游契约
 * （{@code CampaignCharacterFlowTest} 已覆盖），直插等于把「能不能建起来」也变成本类的判据。
 * 只有两类**没有写接口**的前置状态直接落库：
 *
 * 1. {@code T_CHARACTER_POSITION}（站位由位置模块写入，本类只需要「已经站在某格」这个结果，
 *    与 {@code PositionFlowTest} → {@code Batch146DialogueEventFlowTest} 同一做法）；
 * 2. 战役回合号（无战斗时没有「下一回合」入口，夹具直接 {@code round_no + 1}，与
 *    {@code BattleWeaponDamageFlowTest#campaignWeaponAttackIsLimitedToOnePerCampaignRound} 同一做法）。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离：所有子类共用一个库，不能假设库是空的。
 *
 * # 为什么负控必须与正控成对
 *
 * 本批三条规则都有一个「一刀切」的坏实现能把单侧用例变绿：
 * 「任何 SAY 都拒」能过 ③ 的负控、「任何 SAY 都放行」能过 ③ 的正控；
 * 「气泡恒 null」能过 ② 的消失判据、「气泡永不清」能过 ① 的出现判据；
 * 「长度不限」能过 99 / 100 的正控、「长度恒拒」能过 101 的负控。
 * 所以每条用例都同时钉住两侧。
 *
 * 「不留痕」的判据（101 字与第二次 SAY）刻意读**行动流水 + 对话记录两个读口**：
 * 只查一处时，被拒的请求若只写了另一半（行动落了库、对话没落库）仍然会变绿，
 * 而那种半写正是「校验位置放错」最典型的症状（本批要求校验排在既有校验之后、写库之前）。
 */
class Batch147SpeechBubbleFlowTest extends AbstractApiTest {

    // ==================== 1. 100 字上限 ====================

    /**
     * 判据 ④：**sayText 上限 100 字**（原 500 收紧为 100，DB 列宽不变）。
     *
     * 三个角色分别说 99 / 100 / 101 字：前两个必须成功、第三个必须 400 + 40000。
     * **为什么用三个角色而不是同一个人连说三次**：同一角色同回合第二次 SAY 会被判据 ③ 挡下（40969），
     * 那样本条就分不清「是长度规则拒的」还是「是一回合一次拒的」——判据会变成测另一条规则。
     *
     * 「被拒的请求不留痕」同样要在**两个读口**上核：行动流水只有前两条、对话记录也只有前两句。
     * 实现若把长度校验放在落库之后，这里会留下第 3 行。
     */
    @Test
    void sayTextBoundaryAccepts99And100ButRejects101() {
        World world = newWorld(6, 6);
        Actor actor99 = newActor(world, "九十九字");
        Actor actor100 = newActor(world, "一百字");
        Actor actor101 = newActor(world, "一百零一字");
        place(world, actor99, 1, 1);
        place(world, actor100, 1, 2);
        place(world, actor101, 1, 3);

        String text99 = "九".repeat(99);
        String text100 = "百".repeat(100);
        // 带一个醒目前缀：被拒之后要确认它**没有**出现在对话记录里（按内容找比按序号更直接）。
        String text101 = "超" + "长".repeat(100);
        assertThat(text99.length()).as("夹具自检：99 字").isEqualTo(99);
        assertThat(text100.length()).as("夹具自检：100 字").isEqualTo(100);
        assertThat(text101.length()).as("夹具自检：101 字").isEqualTo(101);

        // ---- 正控 ①：99 字 ----
        Map<String, Object> action99 = actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", actor99.campaignCharacterId(),
                "sayText", text99));
        assertThat(action99.get("sayText")).as("99 字原样落库").isEqualTo(text99);

        // ---- 正控 ②：100 字（边界本身必须放行：把上限误写成「小于 100」的坏实现会在这里翻红） ----
        Map<String, Object> action100 = actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", actor100.campaignCharacterId(),
                "sayText", text100));
        assertThat(action100.get("sayText")).as("100 字是合法上界，应当原样落库").isEqualTo(text100);

        // ---- 负控：101 字 ----
        ResponseEntity<Map> rejected = post("/api/campaigns/" + world.campaignId() + "/actions",
                body("actionType", "SAY",
                        "actorCampaignCharacterId", actor101.campaignCharacterId(),
                        "sayText", text101), world.token());
        assertError(rejected, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID.code());

        // ---- 被拒的请求一行都不留：行动流水与对话记录都还是 2 条 ----
        List<Map<String, Object>> actions = actionsOf(world);
        assertThat(actions).as("101 字的 SAY 不落行动行（校验必须排在写库之前）").hasSize(2);
        for (Map<String, Object> row : actions) {
            assertThat(String.valueOf(row.get("sayText"))).as("超长的内容没有混进行动流水").isNotEqualTo(text101);
        }

        List<Map<String, Object>> dialogues = dialoguesOf(world);
        assertThat(dialogues).as("101 字的 SAY 不写对话记录").hasSize(2);
        for (Map<String, Object> row : dialogues) {
            assertThat(String.valueOf(row.get("sayText"))).as("超长的内容没有混进对话记录").isNotEqualTo(text101);
        }
        assertThat(dialogues.stream().map(row -> row.get("sayText")).toList())
                .as("留下的正好是 99 与 100 那两句").containsExactlyInAnyOrder(text99, text100);
    }

    // ==================== 2. 一回合一次：负控 ====================

    /**
     * 判据 ③（负控）：**同一角色同一回合第二次 SAY → 409 + 40969**。
     *
     * 用「先成功一次、再被拒一次」的形状，并在被拒前后各数一次行数：
     * - 只验「第二次被拒」时，「任何 SAY 都拒」的坏实现也能绿——所以第一次必须是 200；
     * - 只验行数时，「拒了但也写了」的坏实现会被抓到：行动行与对话记录都必须停在 1。
     *
     * 错误码取 {@code ErrorCode.SAY_ONCE_PER_ROUND}（40969）而不是写死字面量：
     * 语义由枚举承载，实现方若改了码值，这里跟着变，不会出现「测试绿着、契约码是另一个」。
     */
    @Test
    void secondSayInTheSameRoundIsRejectedAndWritesNothing() {
        World world = newWorld(6, 6);
        Actor speaker = newActor(world, "一回合一次甲");
        place(world, speaker, 1, 1);

        // 正控：本回合第一句必须成功
        Map<String, Object> first = actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", speaker.campaignCharacterId(),
                "sayText", "本回合的第一句"));
        assertThat(first.get("sayText")).isEqualTo("本回合的第一句");
        assertThat(actionsOf(world)).as("第一句落了 1 行行动").hasSize(1);
        assertThat(dialoguesOf(world)).as("第一句写了 1 行对话记录").hasSize(1);

        // 负控：同角色同回合再来一次
        ResponseEntity<Map> rejected = post("/api/campaigns/" + world.campaignId() + "/actions",
                body("actionType", "SAY",
                        "actorCampaignCharacterId", speaker.campaignCharacterId(),
                        "sayText", "本回合的第二句"), world.token());
        assertError(rejected, HttpStatus.CONFLICT, ErrorCode.SAY_ONCE_PER_ROUND.code());

        // 被拒之后：行动行数与对话记录都**不变**（不能「拒了但留下半条」）
        List<Map<String, Object>> actions = actionsOf(world);
        assertThat(actions).as("被拒的第二次 SAY 不落行动行").hasSize(1);
        assertThat(actions.get(0).get("sayText")).isEqualTo("本回合的第一句");
        List<Map<String, Object>> dialogues = dialoguesOf(world);
        assertThat(dialogues).as("被拒的第二次 SAY 不写对话记录").hasSize(1);
        assertThat(dialogues.get(0).get("sayText")).isEqualTo("本回合的第一句");
    }

    // ==================== 3. 换回合可以再说 ====================

    /**
     * 判据 ③（正控的另一半）：**回合号 +1 之后，同一角色可以再说**。
     *
     * 与上一条成对：只有负控时，「一回合一次」被实现成「整个战役一次」（例如统计时忘了带
     * {@code round_no} 条件）也能让负控变绿；这里推进真实回合号后再 SAY 必须 200，那条坏实现就会翻红。
     *
     * 顺带把气泡一起断言：新回合的气泡回合号必须跟着变成新回合号——否则气泡就是把旧回合的话一直挂着。
     */
    @Test
    void nextRoundAllowsAnotherSay() {
        World world = newWorld(6, 6);
        Actor speaker = newActor(world, "换回合甲");
        place(world, speaker, 1, 1);

        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", speaker.campaignCharacterId(),
                "sayText", "第一回合说的话"));
        int firstRound = currentRoundNo(world);

        bumpCampaignRound(world);   // 无战斗时没有「下一回合」入口：夹具直接推进回合号
        int secondRound = currentRoundNo(world);
        assertThat(secondRound).as("夹具推进了一个回合").isEqualTo(firstRound + 1);

        Map<String, Object> second = actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", speaker.campaignCharacterId(),
                "sayText", "第二回合说的话"));
        assertThat(((Number) second.get("roundNo")).intValue()).as("这一句落在新回合上")
                .isEqualTo(secondRound);

        assertThat(actionsOf(world)).as("两回合各一句 → 两行行动").hasSize(2);
        assertThat(dialoguesOf(world)).as("两回合各一句 → 两行对话记录").hasSize(2);

        // 气泡必须跟着走：显示的是**新回合**那一句
        Map<String, Object> view = characterViewOf(world, speaker.campaignCharacterId());
        assertThat(view.get("speechBubbleText")).as("气泡换成新回合说的那句").isEqualTo("第二回合说的话");
        assertThat(roundNoOf(view.get("speechBubbleRoundNo")))
                .as("气泡回合号 = 当前回合（不是第一回合）").isEqualTo(secondRound);
    }

    // ==================== 4. 别的角色不受影响 ====================

    /**
     * 判据 ③（边界）：**甲说过之后，乙在本回合仍然能说**。
     *
     * 这一条守的是「按角色 × 回合计次」而不是「按回合计次」：
     * 统计时忘了带 {@code actor_campaign_character_id} 条件，或把条数判成了战役级计数，会被它抓到。
     * 三条断言缺一不可：甲成功（正控基线）、乙成功（本条主角）、对话记录 2 行（两人各一行）。
     */
    @Test
    void otherCharacterIsUnaffectedBySomeoneElsesSay() {
        World world = newWorld(6, 6);
        Actor first = newActor(world, "先说的甲");
        Actor second = newActor(world, "后说的乙");
        place(world, first, 1, 1);
        place(world, second, 1, 2);

        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", first.campaignCharacterId(),
                "sayText", "甲先说一句"));

        // 同回合、同一战役，只换角色：必须放行
        Map<String, Object> secondAction = actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", second.campaignCharacterId(),
                "sayText", "乙接着说一句"));
        assertThat(secondAction.get("actorCampaignCharacterId")).isEqualTo(second.campaignCharacterId());

        assertThat(actionsOf(world)).as("两个角色各一句 → 两行行动").hasSize(2);
        assertThat(dialoguesOf(world)).as("两个角色各一句 → 两行对话记录").hasSize(2);
    }

    // ==================== 5. 气泡出现 ====================

    /**
     * 判据 ①②（正控）：SAY 之后 {@code GET /board} 里该角色**有气泡**——
     * 文本就是那句话、回合号就是当前回合。
     *
     * 同时钉住「没说话的角色为 null」：只验「说话的有气泡」时，
     * 「所有角色都挂同一句话」的坏实现（例如把战役最后一句发给所有人）也能绿。
     *
     * 另外断言 {@code speechBubbleText} 与 {@code speechBubbleRoundNo} **两个字段同时有值**：
     * 只给文本不给回合号时，前端没法判断气泡是不是这一回合的。
     */
    @Test
    void bubbleShowsWhatWasSaidInThisRound() {
        World world = newWorld(6, 6);
        Actor speaker = newActor(world, "气泡甲");
        Actor silent = newActor(world, "沉默的乙");
        place(world, speaker, 1, 1);
        place(world, silent, 1, 2);

        String text = "立绘头顶的这句话";
        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", speaker.campaignCharacterId(),
                "sayText", text));

        Map<String, Object> board = boardOf(world);
        int boardRound = ((Number) board.get("roundNo")).intValue();
        assertThat(boardRound).as("/board 的回合号与库里一致").isEqualTo(currentRoundNo(world));

        Map<String, Object> speakerView = characterViewIn(board, speaker.campaignCharacterId());
        assertThat(speakerView.get("speechBubbleText")).as("说话者头顶有气泡，内容就是那句话").isEqualTo(text);
        assertThat(roundNoOf(speakerView.get("speechBubbleRoundNo")))
                .as("气泡回合号 = 当前回合").isEqualTo(boardRound);

        // 负控：同战役里没说话的角色没有气泡
        Map<String, Object> silentView = characterViewIn(board, silent.campaignCharacterId());
        assertThat(silentView.get("speechBubbleText")).as("没说话的角色不该有气泡").isNull();
        assertThat(silentView.get("speechBubbleRoundNo")).as("没说话的角色气泡回合号为空").isNull();
    }

    // ==================== 6. 气泡消失（任意行动） ====================

    /**
     * 判据 ②：**SAY 之后再做任意一类行动，气泡就消失**。
     *
     * 两类都验（MOVE 与 END_TURN），因为「只清了某一种行动」的坏实现最容易漏在这里：
     * 移动是「有目标格」的行动、结束回合是「无目标」的行动，两者的写入路径完全不同
     * （{@code campaignMove} 与 {@code campaignEndTurn}）。
     *
     * 中间插一次回合推进的原因：同一角色同回合只能 SAY 一次（判据 ③），
     * 不推进回合就没法在同一个角色身上演示第二次「SAY → 行动」。
     * 这也顺带证明「气泡出现 → 消失」可以反复发生，不是一次性的状态。
     */
    @Test
    void bubbleDisappearsAfterAnyLaterAction() {
        World world = newWorld(6, 6);
        Actor actor = newActor(world, "气泡消失甲");
        place(world, actor, 1, 1);

        // ---- ① SAY → MOVE ----
        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", actor.campaignCharacterId(),
                "sayText", "说完就走"));
        assertThat(characterViewOf(world, actor.campaignCharacterId()).get("speechBubbleText"))
                .as("前置：说话之后先有气泡（否则「消失」无从谈起）").isEqualTo("说完就走");

        actionOk(world, body("actionType", "MOVE",
                "actorCampaignCharacterId", actor.campaignCharacterId(),
                "toRowNo", 3, "toColNo", 3));
        Map<String, Object> afterMove = characterViewOf(world, actor.campaignCharacterId());
        assertThat(afterMove.get("speechBubbleText")).as("移动之后气泡消失").isNull();
        assertThat(afterMove.get("speechBubbleRoundNo")).as("移动之后气泡回合号也清掉").isNull();

        // ---- ② SAY → END_TURN（换回合后才能再说一次，见判据 ③） ----
        bumpCampaignRound(world);
        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", actor.campaignCharacterId(),
                "sayText", "说完就结束回合"));
        assertThat(characterViewOf(world, actor.campaignCharacterId()).get("speechBubbleText"))
                .as("前置：新回合再说一句 → 气泡又出来了").isEqualTo("说完就结束回合");

        actionOk(world, body("actionType", "END_TURN",
                "actorCampaignCharacterId", actor.campaignCharacterId()));
        Map<String, Object> afterEndTurn = characterViewOf(world, actor.campaignCharacterId());
        assertThat(afterEndTurn.get("speechBubbleText")).as("结束回合之后气泡消失").isNull();
        assertThat(afterEndTurn.get("speechBubbleRoundNo")).as("结束回合之后气泡回合号也清掉").isNull();
    }

    // ==================== 7. 气泡按角色独立 ====================

    /**
     * 判据 ②（边界）：**甲再行动只清甲的气泡，乙的气泡还在**。
     *
     * 这是「气泡是每角色一份」的判据：把气泡实现成「战役级最后一句」（挂在某个战役级字段上、
     * 或者用一条 SQL 取整场最后一条行动再发给所有人）时，甲 MOVE 会让**全场**气泡消失，本条翻红。
     *
     * 顺序刻意排成「甲说 → 乙说 → 甲行动」：甲的气泡已经不再是最新那句，
     * 单靠「显示最新一句」的实现到此就会露馅。
     */
    @Test
    void oneCharactersBubbleIsNotClearedByAnotherAction() {
        World world = newWorld(6, 6);
        Actor actorA = newActor(world, "独立气泡甲");
        Actor actorB = newActor(world, "独立气泡乙");
        place(world, actorA, 1, 1);
        place(world, actorB, 1, 2);

        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", actorA.campaignCharacterId(),
                "sayText", "甲的一句话"));
        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", actorB.campaignCharacterId(),
                "sayText", "乙的一句话"));

        // 前置：两人各有一句自己的气泡（否则下面「谁还在」无从判起）
        assertThat(characterViewOf(world, actorA.campaignCharacterId()).get("speechBubbleText"))
                .as("前置：甲有自己的气泡").isEqualTo("甲的一句话");
        assertThat(characterViewOf(world, actorB.campaignCharacterId()).get("speechBubbleText"))
                .as("前置：乙有自己的气泡").isEqualTo("乙的一句话");

        actionOk(world, body("actionType", "MOVE",
                "actorCampaignCharacterId", actorA.campaignCharacterId(),
                "toRowNo", 3, "toColNo", 3));

        Map<String, Object> board = boardOf(world);
        assertThat(characterViewIn(board, actorA.campaignCharacterId()).get("speechBubbleText"))
                .as("甲行动之后甲的气泡消失").isNull();
        Map<String, Object> bubbleB = characterViewIn(board, actorB.campaignCharacterId());
        assertThat(bubbleB.get("speechBubbleText"))
                .as("乙没行动 → 乙的气泡必须还在（不能被别人的行动清掉）").isEqualTo("乙的一句话");
        assertThat(roundNoOf(bubbleB.get("speechBubbleRoundNo")))
                .as("乙气泡的回合号仍是当前回合").isEqualTo(currentRoundNo(world));
    }

    // ==================== 8. 跨回合不残留 ====================

    /**
     * 判据 ②（跨回合）：**第 1 回合 SAY 之后不行动，推进到第 2 回合 → 气泡为 null**。
     *
     * 与第 6 条的区别：那条的消失是「同一回合内又有新行动」，这条的消失只可能来自**回合号变了**。
     * 判定若写成「取该角色最后一条 SAY 且不比较回合」，第 2 回合仍会看到第 1 回合那句话（本条翻红）；
     * 写成「本回合最后一条行动是不是 SAY」则天然为 null（第 2 回合该角色还没有行动）。
     *
     * 前置断言（推进之前气泡必须在）是不可省的：「气泡恒 null」的坏实现能骗过整条消失判据。
     */
    @Test
    void bubbleDoesNotSurviveIntoTheNextRound() {
        World world = newWorld(6, 6);
        Actor speaker = newActor(world, "跨回合甲");
        place(world, speaker, 1, 1);

        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", speaker.campaignCharacterId(),
                "sayText", "第一回合说的一句"));
        int firstRound = currentRoundNo(world);
        Map<String, Object> beforeAdvance = characterViewOf(world, speaker.campaignCharacterId());
        assertThat(beforeAdvance.get("speechBubbleText")).as("前置：第一回合有气泡")
                .isEqualTo("第一回合说的一句");
        assertThat(roundNoOf(beforeAdvance.get("speechBubbleRoundNo")))
                .as("前置：气泡回合号 = 第一回合").isEqualTo(firstRound);

        // 推进回合，**不**给他做任何行动（所以气泡只能因「回合变了」而消失）
        bumpCampaignRound(world);
        int secondRound = currentRoundNo(world);
        assertThat(secondRound).as("夹具推进了一个回合").isEqualTo(firstRound + 1);

        Map<String, Object> board = boardOf(world);
        assertThat(((Number) board.get("roundNo")).intValue()).as("/board 的回合号已推进").isEqualTo(secondRound);
        Map<String, Object> view = characterViewIn(board, speaker.campaignCharacterId());
        assertThat(view.get("speechBubbleText")).as("第 2 回合还没说话 → 气泡为 null（不残留上一回合那句）").isNull();
        assertThat(view.get("speechBubbleRoundNo")).as("气泡回合号同样为 null").isNull();
    }

    // ==================== 夹具：世界 ====================

    /** 一套「店家 + 角色账号 + 已发布且已上架的剧本 + 战役 + 地图」。 */
    private record World(String token, String campaignId, String scenarioId,
                         String chapterId, String mapId) {
    }

    /** 一张战役角色卡：角色卡 id / 战役角色卡 id / 名字（断言用）。 */
    private record Actor(String characterId, String campaignCharacterId, String name) {
    }

    /**
     * 最小世界：店家 → 剧本 → 章节（发布）→ 剧本（发布）→ 书架（上架）→ **地图** → 战役。
     *
     * 地图在战役**之前**建：战役创建时会镜像第 1 章地图，顺序反了镜像就是空的，
     * {@code /board} 也就没有地图可画（气泡虽然不依赖地图，但 MOVE 判据需要真实格子）。
     */
    private World newWorld(int rows, int cols) {
        String label = UUID.randomUUID().toString().substring(0, 6);
        String token = createShopAndLogin("it_b147_shop_" + suffix + "_" + label);

        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "气泡剧本_" + suffix + "_" + label, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "气泡书架_" + suffix + "_" + label), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);

        ResponseEntity<Map> mapResp = post("/api/maps", body(
                "chapterId", chapterId, "mapName", "气泡地图_" + suffix + "_" + label,
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token);
        assertThat(mapResp.getStatusCode()).as("建图应当成功：%s", mapResp.getBody()).isEqualTo(HttpStatus.OK);
        String mapId = data(mapResp).get("mapId").toString();

        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "气泡团_" + suffix + "_" + label, "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        return new World(token, campaignId, scenarioId, chapterId, mapId);
    }

    // ==================== 夹具：角色卡与站位 ====================

    /**
     * 建一张带数值的 NPC 卡、启用、再**走真实接口**拉进战役。
     *
     * 为什么要给数值（不能留空）：批次 95 起数值空值按 0 读，空生命的卡直接是鬼魂态（只能 END_TURN），
     * 会让 SAY / MOVE 用例变成「测鬼魂闸」而不是测气泡与说话次数。
     * 等级 10、属性 3/2/2/2/1 → 生命上限 = 体质 2 × 10 + 等级 10 = 30，不会是鬼魂态。
     */
    private Actor newActor(World world, String label) {
        String name = label + "_" + suffix;
        ResponseEntity<Map> created = post("/api/npc-characters", body(
                "characterName", name,
                "gender", "M",
                "raceId", fixtureRaceId(),
                "level", 10,
                "strength", 3, "constitution", 2,
                "spirit", 2, "agility", 2, "charm", 1), world.token());
        assertThat(created.getStatusCode()).as("建 NPC 应当成功：%s", created.getBody()).isEqualTo(HttpStatus.OK);
        String characterId = data(created).get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, world.token());

        ResponseEntity<Map> added = post("/api/campaigns/" + world.campaignId() + "/characters",
                body("characterId", characterId), world.token());
        assertThat(added.getStatusCode()).as("拉卡进战役应当成功：%s", added.getBody()).isEqualTo(HttpStatus.OK);
        String campaignCharacterId = data(added).get("campaignCharacterId").toString();
        return new Actor(characterId, campaignCharacterId, name);
    }

    /**
     * 把角色放到地图某格（直插：站位写入由位置模块负责，{@code PositionFlowTest} 已覆盖）。
     *
     * 用 ON_MAP 行而不是走 {@code /position} 接口：接口会带体力消耗、同格占位、建筑内外等整套规则，
     * 那是位置模块的判据；本类只关心「已经站在这儿」这个前置结果（MOVE 用例需要它）。
     */
    private void place(World world, Actor actor, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                newId("p"), actor.characterId(), world.mapId(), rowNo, colNo,
                LocalDateTime.now(), LocalDateTime.now());
    }

    // ==================== 夹具：动作与回合 ====================

    /** 战役层动作（契约 §57.4 唯一入口），断言成功并返回 {@code data}。 */
    private Map<String, Object> actionOk(World world, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/actions",
                body, world.token());
        assertThat(resp.getStatusCode()).as("动作应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    /** 无战斗时没有「下一回合」入口：夹具直接把战役回合号 +1（与既有测试同一做法）。 */
    private void bumpCampaignRound(World world) {
        jdbc.update("update public.t_campaign set round_no = round_no + 1 where campaign_id = ?",
                world.campaignId());
    }

    private int currentRoundNo(World world) {
        Integer roundNo = jdbc.queryForObject(
                "select round_no from public.t_campaign where campaign_id = ?", Integer.class,
                world.campaignId());
        return roundNo == null ? 1 : roundNo;
    }

    // ==================== 读口 ====================

    /** 战役桌面（{@code /board}）：气泡的**唯一**读口，本类的判据都落在这里。 */
    private Map<String, Object> boardOf(World world) {
        ResponseEntity<Map> resp = get("/api/campaigns/" + world.campaignId() + "/board", world.token());
        assertThat(resp.getStatusCode()).as("读战役桌面应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    /** 从一次 {@code /board} 响应里挑出某个战役角色卡（连同气泡字段）。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> characterViewIn(Map<String, Object> board, String campaignCharacterId) {
        Object characters = board.get("characters");
        assertThat(characters).as("/board 必须带 characters 数组").isInstanceOf(List.class);
        for (Map<String, Object> view : (List<Map<String, Object>>) characters) {
            if (campaignCharacterId.equals(view.get("campaignCharacterId"))) {
                return view;
            }
        }
        throw new AssertionError("桌面里没有这个战役角色卡：" + campaignCharacterId + "，实际是 " + characters);
    }

    /** 重新拉一次桌面再看某个角色（动作之后的状态）。 */
    private Map<String, Object> characterViewOf(World world, String campaignCharacterId) {
        return characterViewIn(boardOf(world), campaignCharacterId);
    }

    /**
     * 把 JSON 里的回合号读成 int：气泡回合号是 Integer（可能为 null，而 null 正是「没有气泡」的语义），
     * 直接强转会在「该有却没有」时报 NPE 而不是断言失败——所以先过一道断言。
     */
    private int roundNoOf(Object value) {
        assertThat(value).as("回合号必须存在（null = 没有气泡）").isInstanceOf(Number.class);
        return ((Number) value).intValue();
    }

    private List<Map<String, Object>> dialoguesOf(World world) {
        return dataList(get("/api/campaigns/" + world.campaignId() + "/dialogues", world.token()));
    }

    private List<Map<String, Object>> actionsOf(World world) {
        return dataList(get("/api/campaigns/" + world.campaignId() + "/actions", world.token()));
    }

    // ==================== 通用小工具 ====================

    /** 用可变的 LinkedHashMap 拼请求体：Map.of 不收 null（「不给目标」这类省略项要靠它）。 */
    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> body = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            body.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return body;
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, int code) {
        assertThat(resp.getStatusCode()).as("错误响应的 HTTP 状态：%s", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody() == null ? null : resp.getBody().get("code"))
                .as("错误响应的业务码：%s", resp.getBody()).isEqualTo(code);
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }
}

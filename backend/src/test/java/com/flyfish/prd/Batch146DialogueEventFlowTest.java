package com.flyfish.prd;

import com.flyfish.prd.battle.BattleDtos;
import com.flyfish.prd.battle.BattleService;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 146 / D150（契约 `docs/接口契约.md` §138，2026-12-03）：**角色对话 + 对话查看 + 角色事件管理器**。
 *
 * # 本批口径（用户 2026-12-02 拍板，不得改动）
 *
 * ① 对话对象**最多一个**，不指定 = 自言自语；
 * ② 听觉 = **8 邻格（切比雪夫 ≤ 1）且受建筑影响**——说话者与听者必须**同处一个建筑**或**都在室外**；
 *    隔建筑墙听不见；判定按**建筑占用格**；**站在建筑入口格的人视为同时在建筑内与室外**，可与两侧互通；
 * ③ AI 托管的 `SAY` 走同一通道并入对话记录（`NARRATE` 旁白不并入）；
 * ④ 角色事件记录**全部行动 + 波及与影响**。
 *
 * # 每个用例守哪一条判据
 *
 * | 用例 | 判据 |
 * |---|---|
 * | {@link #selfTalkIsRecordedAsMonologueButStillHeardByNeighbours} | 自言自语：1 行对话、listener 为空；8 邻内角色仍听得到 |
 * | {@link #speechIsNotHeardFromTwoCellsAway} | 切比雪夫距离 2 → 不在 heard 列表里（负控） |
 * | {@link #sameBuildingIsAudibleButTheWallIsNot} | 同一完好建筑内听得见；建筑内非入口格 ↔ 建筑外 → 听不见 |
 * | {@link #entranceCellCharacterIsAudibleFromBothSides} | 入口格 = 同时在内外：与建筑内、与建筑外都互通（两个方向都验） |
 * | {@link #dialogueListFiltersByRoundCharacterAndKeyword} | 对话记录三个筛选：roundNo / characterId（说话者或听者）/ keyword（内容模糊） |
 * | {@link #characterEventsRecordEveryActionPlusAffectedVictim} | MOVE / SAY / WEAPON_DAMAGE / END_TURN 各 1 条 ACTOR；伤害对目标写 AFFECTED（counterpart = 行动者、生命前后与行动记录一致）；不重复写 |
 * | {@link #actionLogFiltersByKeywordAndStacksWithRoundNo} | 行动流水 keyword：内容 / 行动类型 / 角色名三种命中；与 roundNo 叠加 |
 * | {@link #newEndpointsFollowCampaignReadVisibility} | 可见性负控：别店店家 403/40302、无关玩家 404/40411（复用 `BattleService#requireCampaignReadable`，契约 §138.3） |
 * | {@link #aiHostedSayGoesThroughTheSameDialogueChannel} | AI 托管 SAY 走同一动作通道并入对话记录 |
 *
 * # 夹具纪律
 *
 * 世界（店家 / 剧本 / 章节 / 地图 / 战役）与建筑、角色卡、拉卡全部走**真实接口**——它们是本批被测行为的
 * 上游契约（`CampaignCharacterFlowTest` / `BuildingFlowTest` 已各自覆盖），直插等于把「能不能建起来」
 * 也变成本类的判据。只有三类**没有写接口**的前置状态直接落库：
 *
 * 1. `T_CHARACTER_POSITION`（站位由位置模块写入，本类只需要「已经站在某格」这个结果，与
 *    `PositionFlowTest` / `Batch56RulesFlowTest` 同一套做法）；
 * 2. 战役回合号（无战斗时没有「下一回合」入口，夹具直接 `round_no + 1`，与
 *    `BattleWeaponDamageFlowTest#campaignWeaponAttackIsLimitedToOnePerCampaignRound` 同一做法）；
 * 3. 观察「生效生命值」时读副本表 `T_CAMPAIGN_CHARACTER_SNAPSHOT.health`（NPC 的生效卡面，
 *    见 `CampaignSnapshotReader`），只用来**独立核对**行动记录里的前后生命值，不参与被测逻辑。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离：所有子类共用一个库，不能假设库是空的。
 *
 * # 为什么负控与正控成对出现
 *
 * 听觉规则最典型的坏实现是「按距离一律放行」或「一律拒绝」——两边都能让单侧用例变绿。
 * 所以每条听觉用例都同时钉「谁听得到」与「谁听不到」，建筑用例还额外钉「入口格两侧都必须通」。
 */
class Batch146DialogueEventFlowTest extends AbstractApiTest {

    /**
     * AI 托管 SAY 的入口（契约 §58 / Lead 2026-12-03 口径）：**不绕 AiDecisionService**，
     * 直接调它执行决策用的那条服务方法，证明 AI 与人类共用同一条动作 / 对话写入通道。
     */
    @Autowired
    private BattleService battleService;

    // ==================== 1. 自言自语 ====================

    /**
     * 判据 ①：不指定对话对象 = 自言自语——写 **1 行**对话、`listener` 为空；
     * 但**听觉不受对话对象影响**：8 邻格里的角色照样听得到（用户需求第 2 条）。
     *
     * 三个角色同图：说话者 (1,1)、邻居 (1,2)（切比雪夫 1）、远处者 (3,3)（切比雪夫 2）。
     * 远处者的存在是**必须的**：只放一个邻居时，「无条件收全场」的坏实现也能让 heardCount ≥ 1 变绿。
     */
    @Test
    void selfTalkIsRecordedAsMonologueButStillHeardByNeighbours() {
        World world = newWorld(6, 6);
        Actor speaker = newActor(world, "自言自语者");
        Actor neighbour = newActor(world, "身旁听众");
        Actor faraway = newActor(world, "远处角色");
        place(world, speaker, 1, 1);
        place(world, neighbour, 1, 2);
        place(world, faraway, 3, 3);

        Map<String, Object> action = actionOk(world, body(
                "actionType", "SAY",
                "actorCampaignCharacterId", speaker.campaignCharacterId(),
                // 前后带空格：落库口径是 trim 后的内容（§138.1 列注释）
                "sayText", "  自言自语的一句  "));

        assertThat(action.get("actionType")).isEqualTo("SAY");
        assertThat(action.get("targetCampaignCharacterId")).as("不给目标 → 没有对话对象").isNull();

        List<Map<String, Object>> dialogues = dialoguesOf(world);
        assertThat(dialogues).as("一句 SAY 只写一行对话记录").hasSize(1);
        Map<String, Object> row = dialogues.get(0);
        assertThat(row.get("dialogueId")).isNotNull();
        assertThat(row.get("campaignId")).isEqualTo(world.campaignId());
        assertThat(row.get("actionId")).as("对话与行动流水一对一").isEqualTo(action.get("actionId"));
        assertThat(row.get("roundNo")).isEqualTo(currentRoundNo(world));
        assertThat(row.get("speakerCampaignCharacterId")).isEqualTo(speaker.campaignCharacterId());
        assertThat(row.get("speakerName")).as("说话者名字回显").isEqualTo(speaker.name());
        assertThat(row.get("listenerCampaignCharacterId")).as("自言自语 → listener 为空").isNull();
        assertThat(row.get("listenerName")).as("自言自语 → listenerName 为空").isNull();
        assertThat(row.get("sayText")).as("内容按 trim 后落库").isEqualTo("自言自语的一句");
        assertThat(row.get("createdAt")).isNotNull();

        List<String> heard = heardIdsOf(row);
        assertThat(row.get("heardCount")).as("heardCount 必须落库（不能为 null）").isNotNull();
        assertThat(((Number) row.get("heardCount")).intValue())
                .as("8 邻格里的角色即使不是对话对象也要听到").isGreaterThanOrEqualTo(1);
        assertThat(heard).as("切比雪夫 1 的邻居在收听列表里").contains(neighbour.campaignCharacterId());
        assertThat(heard).as("说话者本人不写进收听明细").doesNotContain(speaker.campaignCharacterId());
        assertThat(heard).as("切比雪夫 2 的远处角色不在收听列表里（「8 邻」不是「全场」）")
                .doesNotContain(faraway.campaignCharacterId());
        assertThat(((Number) row.get("heardCount")).intValue())
                .as("heardCount = 收听明细条数（不是拍脑袋的另一个数）").isEqualTo(heard.size());
    }

    // ==================== 2. 距离负控 ====================

    /**
     * 判据 ②（距离部分）：说话者与听者相距**切比雪夫 2** → 听不到。
     *
     * 与上一条成对：只验「近的听得到」会漏掉「全部收下」的坏实现；只验「远的不在」又分不清
     * 是距离规则生效还是根本没写收听明细。所以这里同时断言近的听得到、远的不在。
     */
    @Test
    void speechIsNotHeardFromTwoCellsAway() {
        World world = newWorld(6, 6);
        Actor speaker = newActor(world, "喊话者");
        Actor neighbour = newActor(world, "邻格角色");
        Actor twoCellsAway = newActor(world, "两格外角色");
        place(world, speaker, 1, 1);
        place(world, neighbour, 1, 2);     // (1,1) → (1,2)：切比雪夫 1
        place(world, twoCellsAway, 3, 3);  // (1,1) → (3,3)：切比雪夫 2

        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", speaker.campaignCharacterId(),
                "sayText", "两格之外听不见"));

        Map<String, Object> row = dialogueOf(world, "两格之外听不见");
        List<String> heard = heardIdsOf(row);
        assertThat(heard).as("切比雪夫 1 的邻格听得到").contains(neighbour.campaignCharacterId());
        assertThat(heard).as("切比雪夫 2 的角色不在收听列表里").doesNotContain(twoCellsAway.campaignCharacterId());
        assertThat(heard).as("这一句只有一个听者").hasSize(1);
    }

    // ==================== 3. 建筑听觉 ====================

    /**
     * 判据 ②（建筑部分，前半）：**同一完好建筑内互相听得到**；**建筑内非入口格 ↔ 建筑外听不见**。
     *
     * 夹具（建筑落位在 (1,1)，2×2，入口格是 (1,1)）：
     *
     * `
     *        列0   列1   列2   列3
     * 行1   屋外   入口   建筑    -
     * 行2     -    建筑   建筑    -
     * 行3     -      -    屋外    -
     * `
     *
     * 说话者在 (2,2)（建筑内非入口格），屋内听者在 (2,1)、屋外邻格在 (3,2)——两者与说话者
     * 的切比雪夫距离都是 1，唯一差别是建筑内外，所以这一条**只测建筑规则本身**，
     * 距离规则已被前两条用例固定住。
     */
    @Test
    void sameBuildingIsAudibleButTheWallIsNot() {
        World world = newWorld(6, 6);
        newBuildingAt(world, "听觉测试楼", 1, 1);

        Actor speaker = newActor(world, "屋内说话者");
        Actor insideHearer = newActor(world, "屋内听者");
        Actor outsideNeighbour = newActor(world, "屋外邻格");
        place(world, speaker, 2, 2);          // 建筑内、非入口格
        place(world, insideHearer, 2, 1);     // 同一建筑内、相邻
        place(world, outsideNeighbour, 3, 2); // 建筑外、相邻（距离相同，被墙挡）

        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", speaker.campaignCharacterId(),
                "sayText", "隔着墙的一句"));

        List<String> heard = heardIdsOf(dialogueOf(world, "隔着墙的一句"));
        assertThat(heard).as("同一完好建筑内、相邻 → 听得到").contains(insideHearer.campaignCharacterId());
        assertThat(heard).as("建筑内（非入口格）↔ 建筑外 → 隔墙听不见")
                .doesNotContain(outsideNeighbour.campaignCharacterId());
        assertThat(heard).as("这一句只被屋内的那一位听到").hasSize(1);
    }

    /**
     * 判据 ②（建筑部分，后半）：**站在建筑入口格的角色视为同时在建筑内与室外**，
     * 所以它既能听到 / 被听到于**建筑内**角色，也能与**建筑外**角色互通。
     *
     * 两个方向都必须验（用户拍板的「可互通」是双向的）：
     * - 入口格说话 → 屋内与屋外都听得到；
     * - 屋内说话 → 入口格听得到、**屋外听不到**（墙仍然挡着）；
     * - 屋外说话 → 入口格听得到、**屋内听不到**（同上）。
     *
     * 只验前一半的话，「入口格只当作屋外」的坏实现能绿；只验后一半的话，
     * 「入口格只当作屋内」的坏实现能绿。
     */
    @Test
    void entranceCellCharacterIsAudibleFromBothSides() {
        World world = newWorld(6, 6);
        newBuildingAt(world, "入口测试楼", 1, 1);

        Actor atEntrance = newActor(world, "门口角色");
        Actor inside = newActor(world, "屋内角色");
        Actor outside = newActor(world, "屋外角色");
        place(world, atEntrance, 1, 1);  // 入口格本身
        place(world, inside, 2, 1);      // 建筑内、非入口格，与入口格相邻
        place(world, outside, 1, 0);     // 建筑外，与入口格相邻

        // ① 入口格说话：两侧都听得到
        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", atEntrance.campaignCharacterId(),
                "sayText", "门口喊一句"));
        List<String> heardFromEntrance = heardIdsOf(dialogueOf(world, "门口喊一句"));
        assertThat(heardFromEntrance).as("入口格 ↔ 建筑内：互通").contains(inside.campaignCharacterId());
        assertThat(heardFromEntrance).as("入口格 ↔ 建筑外：互通").contains(outside.campaignCharacterId());

        // ② 屋内说话：入口格听得到，屋外听不到（墙仍生效）
        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", inside.campaignCharacterId(),
                "sayText", "屋里低声说"));
        List<String> heardFromInside = heardIdsOf(dialogueOf(world, "屋里低声说"));
        assertThat(heardFromInside).as("屋内 → 入口格：互通").contains(atEntrance.campaignCharacterId());
        assertThat(heardFromInside).as("屋内 → 屋外：隔墙听不见").doesNotContain(outside.campaignCharacterId());

        // ③ 屋外说话：入口格听得到，屋内听不到
        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", outside.campaignCharacterId(),
                "sayText", "屋外随口说"));
        List<String> heardFromOutside = heardIdsOf(dialogueOf(world, "屋外随口说"));
        assertThat(heardFromOutside).as("屋外 → 入口格：互通").contains(atEntrance.campaignCharacterId());
        assertThat(heardFromOutside).as("屋外 → 屋内：隔墙听不见").doesNotContain(inside.campaignCharacterId());
    }

    // ==================== 4. 对话记录筛选 ====================

    /**
     * 判据 ③（对话查看）：三个筛选参数各自生效，并按 `created_at` 升序返回。
     *
     * 夹具造出「两回合、两个角色」的形状：第 1 回合甲**对乙**说了悄悄话（有对话对象），
     * 然后**把乙挪到切比雪夫距离 3 的 (4,4)**，再推进到第 2 回合让甲**自言自语**。于是：
     * - `?roundNo=` 能分开两回合；
     * - `?characterId=` 对甲命中两行（都是说话者）、对乙命中**恰好一行**（作为听者）——
     *   这一条正是「说话者或听者任一匹配」的判据，只按说话者过滤的实现会在乙那一条上翻车；
     * - `?keyword=` 只按内容模糊命中。
     *
     * ## 为什么第 2 句之前必须把乙挪开
     *
     * 契约 §138.2 的听取规则是「范围内**所有**满足条件的角色都进收听明细」——乙站在甲的 8 邻内，
     * 就算甲后半句是**自言自语**（没有对话对象），乙照样听得到（需求 2 的原话就是「即使不是向我说的」）。
     * 若不挪开，乙会是**两句**的听者，按乙过滤返回 2 行是**正确行为**；那就只剩「按说话者过滤」
     * 与「按 heard 过滤」两种语义都能通过的弱判据。挪开之后乙只听得见第 1 句，判据才分得开。
     */
    @Test
    void dialogueListFiltersByRoundCharacterAndKeyword() {
        World world = newWorld(6, 6);
        Actor speakerA = newActor(world, "对话甲");
        Actor speakerB = newActor(world, "对话乙");
        place(world, speakerA, 1, 1);
        place(world, speakerB, 1, 2);

        Map<String, Object> firstAction = actionOk(world, body(
                "actionType", "SAY",
                "actorCampaignCharacterId", speakerA.campaignCharacterId(),
                "targetCampaignCharacterId", speakerB.campaignCharacterId(),
                "sayText", "第一回合的悄悄话"));
        int firstRound = currentRoundNo(world);

        // 先把乙挪到切线 3 的 (4,4)：第 2 句是自言自语，但「8 邻内的角色照样听得到」，
        // 不挪开乙就会成为两句的听者、按乙过滤返回 2 行（那是正确行为，判据反而失效）。
        moveOnMap(world, speakerB, 4, 4);

        bumpCampaignRound(world);   // 无战斗时没有「下一回合」入口：夹具直接推进回合号
        Map<String, Object> secondAction = actionOk(world, body(
                "actionType", "SAY",
                "actorCampaignCharacterId", speakerA.campaignCharacterId(),
                "sayText", "第二回合的公开话"));
        int secondRound = currentRoundNo(world);
        assertThat(secondRound).as("夹具推进了一个回合").isEqualTo(firstRound + 1);

        // 全量：两行；只断言「两句都在」，不写死行的先后（见下面为什么）。
        List<Map<String, Object>> all = dialoguesOf(world);
        assertThat(all).as("两句 SAY → 两行对话").hasSize(2);
        assertThat(all.stream().map(row -> row.get("actionId")).toList())
                .as("两句都在结果里").containsExactlyInAnyOrder(
                        firstAction.get("actionId"), secondAction.get("actionId"));
        // ⚠️ 这里**刻意不断言两行的先后**：契约要求「按 createdAt 升序」，而两次请求可能落在
        // 同一毫秒，同一毫秒内的相对顺序不是契约能约束的东西——断言它等于给测试埋随机失败。
        // 「按发生顺序」由下面按回合筛选的两条判据证明（第 1 回合只有第一句、第 2 回合只有第二句）。
        Map<String, Object> withListener = all.stream()
                .filter(row -> speakerB.campaignCharacterId().equals(row.get("listenerCampaignCharacterId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("给了对话对象的那一行没有 listener：" + all));
        assertThat(withListener.get("actionId")).isEqualTo(firstAction.get("actionId"));
        assertThat(withListener.get("listenerName")).isEqualTo(speakerB.name());

        // ① 按回合
        List<Map<String, Object>> firstRoundRows = dialoguesOf(world, "roundNo", String.valueOf(firstRound));
        assertThat(firstRoundRows).as("?roundNo= 只返回该回合").hasSize(1);
        assertThat(firstRoundRows.get(0).get("sayText")).isEqualTo("第一回合的悄悄话");
        List<Map<String, Object>> secondRoundRows = dialoguesOf(world, "roundNo", String.valueOf(secondRound));
        assertThat(secondRoundRows).as("另一回合各只有自己那一句").hasSize(1);
        assertThat(secondRoundRows.get(0).get("sayText")).isEqualTo("第二回合的公开话");

        // ② 按角色：说话者命中两行、听者命中一行
        assertThat(dialoguesOf(world, "characterId", speakerA.campaignCharacterId()))
                .as("characterId 命中说话者 → 两行").hasSize(2);
        List<Map<String, Object>> asListener = dialoguesOf(world, "characterId", speakerB.campaignCharacterId());
        assertThat(asListener).as("characterId 命中听者 → 一行（只按说话者过滤会漏掉它）").hasSize(1);
        assertThat(asListener.get(0).get("sayText")).isEqualTo("第一回合的悄悄话");

        // ③ 按内容模糊
        List<Map<String, Object>> byKeyword = dialoguesOf(world, "keyword", "悄悄话");
        assertThat(byKeyword).as("keyword 模糊命中 sayText").hasSize(1);
        assertThat(byKeyword.get(0).get("sayText")).isEqualTo("第一回合的悄悄话");
        assertThat(dialoguesOf(world, "keyword", "根本不存在的内容")).isEmpty();

        // ④ 组合：回合 + 内容
        assertThat(dialoguesOf(world, "roundNo", String.valueOf(firstRound), "keyword", "公开话"))
                .as("回合与关键词叠加生效").isEmpty();
        assertThat(dialoguesOf(world, "roundNo", String.valueOf(secondRound), "keyword", "公开话"))
                .hasSize(1);
    }

    // ==================== 5. 角色事件 ====================

    /**
     * 判据 ④：**角色事件记录全部行动 + 波及与影响**。
     *
     * 一连串动作按「伤害必须在邻格」的顺序编排：
     * 甲 SAY（自言自语）→ 甲 WEAPON_DAMAGE 打乙（此刻相邻）→ 甲 MOVE 走开 → 甲 END_TURN。
     *
     * 断言三件事：
     * 1. 甲作为发起者，四类行动各有一条 `ACTOR` 事件，且 `action_id` 就是行动流水里的那一行；
     * 2. 乙作为被波及者，有一条 `AFFECTED` 事件：`counterpart` = 行动者甲，
     *    `healthBefore` / `healthAfter` 与**行动记录**逐值相等（不是另算一份），
     *    并且 `healthBefore − healthAfter = damageValue`（证明不是把响应原样抄一遍）；
     * 3. 同一 `action_id + characterRole + campaignCharacterId` 不重复写。
     *
     * 为什么还要读副本表的 `health`：行动记录里的前后生命值也是实现写的，
     * 只比对两处等于「自己跟自己相等」。副本表是 NPC 的生效卡面（{@code CampaignSnapshotReader}），
     * 用它核对 `healthAfter` 才说明伤害**真的落到了角色身上**。
     */
    @Test
    void characterEventsRecordEveryActionPlusAffectedVictim() {
        World world = newWorld(6, 6);
        Actor attacker = newAttacker(world, "事件甲");
        Actor victim = newVictim(world, "事件乙");
        place(world, attacker, 0, 0);
        place(world, victim, 0, 1);   // 相邻：空手武器攻击距离 1

        Map<String, Object> sayAction = actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", attacker.campaignCharacterId(),
                "sayText", "事件链的第一句"));
        Map<String, Object> damageAction = actionOk(world, body("actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", attacker.campaignCharacterId(),
                "targetCampaignCharacterId", victim.campaignCharacterId()));
        assertThat(damageAction.get("isHit")).as("命中值恒高于骰面上限 → 必中（否则伤害事件无从谈起）")
                .isEqualTo(1);
        assertThat(damageAction.get("targetCampaignCharacterId")).isEqualTo(victim.campaignCharacterId());

        Map<String, Object> moveAction = actionOk(world, body("actionType", "MOVE",
                "actorCampaignCharacterId", attacker.campaignCharacterId(),
                "toRowNo", 3, "toColNo", 3));
        Map<String, Object> endTurnAction = actionOk(world, body("actionType", "END_TURN",
                "actorCampaignCharacterId", attacker.campaignCharacterId()));

        // ---- 1. 发起者视角：四类行动各一条 ACTOR ----
        // 只取 ACTOR：契约 §138.3 没有规定 characterId 是否也匹配 counterpart，所以两种语义下
        // 本断言都成立——过滤结果里同时出现 AFFECTED 行也不影响这里（下面单独按角色挑）。
        List<Map<String, Object>> actorEvents = eventsOf(world, "characterId", attacker.campaignCharacterId());
        Map<String, Map<String, Object>> actorEventByAction = new LinkedHashMap<>();
        for (Map<String, Object> row : actorEvents) {
            if (!"ACTOR".equals(row.get("characterRole"))) {
                continue;
            }
            assertThat(row.get("characterRole")).as("按角色筛出来的是发起者事件").isEqualTo("ACTOR");
            assertThat(row.get("campaignCharacterId")).isEqualTo(attacker.campaignCharacterId());
            assertThat(row.get("characterName")).isEqualTo(attacker.name());
            assertThat(row.get("campaignId")).isEqualTo(world.campaignId());
            actorEventByAction.put(String.valueOf(row.get("actionId")), row);
        }
        assertThat(actorEventByAction.keySet()).as("四类行动各有一条发起者事件")
                .contains(sayAction.get("actionId").toString(),
                        damageAction.get("actionId").toString(),
                        moveAction.get("actionId").toString(),
                        endTurnAction.get("actionId").toString());
        assertThat(actorEventByAction.get(sayAction.get("actionId").toString()).get("actionType"))
                .as("行动类型冗余进事件，便于按类型回溯").isEqualTo("SAY");
        assertThat(actorEventByAction.get(moveAction.get("actionId").toString()).get("actionType"))
                .isEqualTo("MOVE");
        assertThat(actorEventByAction.get(endTurnAction.get("actionId").toString()).get("actionType"))
                .isEqualTo("END_TURN");

        // ---- 2. 被波及者视角：一条 AFFECTED，且数值与行动记录一致 ----
        // 先按「被波及 + 武器伤害」双重过滤，再断言恰好一条：这一句 SAY 发生时乙也在邻格、
        // 同样听得到，实现若把「听到」也记成一条事件，不该让本判据翻红——本用例守的是
        // 「伤害会写被波及事件」这一件事，不是「听到不写事件」（后者契约没有规定）。
        List<Map<String, Object>> affectedEvents = eventsOf(world, "characterId", victim.campaignCharacterId())
                .stream()
                .filter(row -> "AFFECTED".equals(row.get("characterRole")))
                .filter(row -> "WEAPON_DAMAGE".equals(row.get("actionType")))
                .toList();
        assertThat(affectedEvents).as("挨了一次武器伤害 → 一条被波及事件").hasSize(1);
        Map<String, Object> affected = affectedEvents.get(0);
        assertThat(affected.get("characterRole")).isEqualTo("AFFECTED");
        assertThat(affected.get("actionType")).isEqualTo("WEAPON_DAMAGE");
        assertThat(affected.get("actionId")).as("指向造成伤害的那一行行动").isEqualTo(damageAction.get("actionId"));
        assertThat(affected.get("campaignCharacterId")).as("事件归属被波及的角色").isEqualTo(victim.campaignCharacterId());
        assertThat(affected.get("counterpartCampaignCharacterId")).as("被波及事件的对端 = 行动者")
                .isEqualTo(attacker.campaignCharacterId());
        assertThat(affected.get("counterpartName")).isEqualTo(attacker.name());

        int healthBefore = ((Number) affected.get("healthBefore")).intValue();
        int healthAfter = ((Number) affected.get("healthAfter")).intValue();
        assertThat(healthBefore).as("与行动记录的 healthBefore 逐值相等")
                .isEqualTo(((Number) damageAction.get("healthBefore")).intValue());
        assertThat(healthAfter).as("与行动记录的 healthAfter 逐值相等")
                .isEqualTo(((Number) damageAction.get("healthAfter")).intValue());
        assertThat(healthBefore - healthAfter).as("差额 = 行动记录里的伤害值（不是另算一份生命值）")
                .isEqualTo(((Number) damageAction.get("damageValue")).intValue());
        assertThat(snapshotHealthOf(victim.campaignCharacterId()))
                .as("伤害真的落到了角色的生效卡面上").isEqualTo(healthAfter);
        // 用 isNotNull + isNotBlank 两级：String.valueOf(null) 会得到字面量 "null"（非空白串），
        // 只写 isNotBlank 会把「没写影响说明」误判成通过。
        assertThat(affected.get("effectText")).as("被波及事件必须写影响说明").isNotNull();
        assertThat(String.valueOf(affected.get("effectText")))
                .as("影响说明不能是空白串（业务规则口径：如「受到 N 点伤害（生命 12 → 7）」）").isNotBlank();

        // ---- 3. 不重复写：同一 action_id + 角色 + 身份只允许一条 ----
        Set<String> tupleKeys = new HashSet<>();
        for (Map<String, Object> row : eventsOf(world)) {
            String key = row.get("actionId") + "|" + row.get("characterRole") + "|" + row.get("campaignCharacterId");
            assertThat(tupleKeys.add(key)).as("同一行动 + 身份 + 角色重复写了事件：" + key).isTrue();
        }
    }

    // ==================== 6. 行动流水 keyword ====================

    /**
     * 判据 ⑤（行动记录查看）：`GET /actions` 新增的 `?keyword=` 要按
     * **对话内容 / 行动类型 / 角色名**三种方式命中，并且与既有 `roundNo` **叠加**生效。
     *
     * 夹具：第 1 回合 甲 SAY（带关键词的内容）→ 甲武器打乙 → 甲 END_TURN；推进到第 2 回合后甲 MOVE。
     * 第 2 回合只有 MOVE，所以「roundNo + keyword」能清楚区分叠加是否真的生效。
     */
    @Test
    void actionLogFiltersByKeywordAndStacksWithRoundNo() {
        World world = newWorld(6, 6);
        Actor actorA = newAttacker(world, "流水甲");
        Actor actorB = newVictim(world, "流水乙");
        place(world, actorA, 0, 0);
        place(world, actorB, 0, 1);

        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", actorA.campaignCharacterId(),
                "sayText", "行动流水关键字甲"));
        actionOk(world, body("actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", actorA.campaignCharacterId(),
                "targetCampaignCharacterId", actorB.campaignCharacterId()));
        actionOk(world, body("actionType", "END_TURN",
                "actorCampaignCharacterId", actorA.campaignCharacterId()));
        int firstRound = currentRoundNo(world);

        bumpCampaignRound(world);
        actionOk(world, body("actionType", "MOVE",
                "actorCampaignCharacterId", actorA.campaignCharacterId(),
                "toRowNo", 3, "toColNo", 3));
        int secondRound = currentRoundNo(world);

        assertThat(actionsOf(world)).as("四类行动各落一行").hasSize(4);

        // ① 按对话内容命中（只有 SAY 那一行有 say_text）
        List<Map<String, Object>> byContent = actionsOf(world, "keyword", "行动流水关键字甲");
        assertThat(byContent).as("keyword 命中对话内容").hasSize(1);
        assertThat(byContent.get(0).get("actionType")).isEqualTo("SAY");

        // ② 按行动类型命中
        List<Map<String, Object>> byType = actionsOf(world, "keyword", "WEAPON_DAMAGE");
        assertThat(byType).as("keyword 命中行动类型").hasSize(1);
        assertThat(byType.get(0).get("actionType")).isEqualTo("WEAPON_DAMAGE");

        // ③ 按角色名命中：四行的行动者都是甲
        List<Map<String, Object>> byActorName = actionsOf(world, "keyword", "流水甲");
        assertThat(byActorName).as("keyword 命中行动者名字 → 甲发起的四行").hasSize(4);
        // 按目标角色名命中：只有武器攻击那一行挂了乙
        List<Map<String, Object>> byTargetName = actionsOf(world, "keyword", "流水乙");
        assertThat(byTargetName).as("keyword 命中目标角色名").hasSize(1);
        assertThat(byTargetName.get(0).get("actionType")).isEqualTo("WEAPON_DAMAGE");

        // ④ roundNo 单独生效
        assertThat(actionsOf(world, "roundNo", String.valueOf(firstRound))).hasSize(3);
        assertThat(actionsOf(world, "roundNo", String.valueOf(secondRound))).hasSize(1);

        // ⑤ 叠加：第 2 回合没有 SAY；第 1 回合没有 MOVE
        assertThat(actionsOf(world, "roundNo", String.valueOf(firstRound), "keyword", "MOVE"))
                .as("roundNo 与 keyword 叠加：条件同时成立才返回").isEmpty();
        assertThat(actionsOf(world, "roundNo", String.valueOf(secondRound), "keyword", "MOVE")).hasSize(1);
        assertThat(actionsOf(world, "roundNo", String.valueOf(firstRound), "keyword", "行动流水关键字甲"))
                .hasSize(1);
    }

    // ==================== 7. 可见性负控 ====================

    /**
     * 可见性（契约 §138.3：「可见性复用既有战役读判定（`40302` / `40411`）」）。
     *
     * 两个新端点用同一套判定，所以两条负控分开写（Lead 2026-12-03 口径 B）：
     * - **别的店家**（是 SHOP、但不是本战役店家、也不是在团成员）→ `403` + `40302`
     *   （`NOT_OWNER`：「只能看自己开的战役」，与 `CampaignBoardService#requireVisibleCampaign` 同序）；
     * - **与战役无关的玩家**（PLAYER、不在团）→ `404` + `40411`
     *   （`CAMPAIGN_NOT_FOUND`：不向无关玩家暴露「这个战役存在」）。
     *
     * 正控两半：本战役店家、以及在团玩家都能读到——否则「一律拒绝」的坏实现也能让负控变绿。
     */
    @Test
    void newEndpointsFollowCampaignReadVisibility() {
        World world = newWorld(6, 6);
        Actor speaker = newActor(world, "可见性说话者");
        place(world, speaker, 1, 1);
        actionOk(world, body("actionType", "SAY",
                "actorCampaignCharacterId", speaker.campaignCharacterId(),
                "sayText", "可见性用例的一句"));

        String dialoguesPath = "/api/campaigns/" + world.campaignId() + "/dialogues";
        String eventsPath = "/api/campaigns/" + world.campaignId() + "/events";

        // 正控 ①：本战役店家
        assertThat(get(dialoguesPath, world.token()).getStatusCode()).as("店家可读对话记录")
                .isEqualTo(HttpStatus.OK);
        assertThat(get(eventsPath, world.token()).getStatusCode()).as("店家可读角色事件")
                .isEqualTo(HttpStatus.OK);

        // 正控 ②：在团玩家
        String memberToken = createUserAndLogin("it_b146_member_" + suffix, Roles.PLAYER);
        ResponseEntity<Map> joined = post("/api/campaigns/" + world.campaignId() + "/members",
                Map.of("userId", userIdOf(memberToken)), world.token());
        assertThat(joined.getStatusCode()).as("拉人应当成功：%s", joined.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(get(dialoguesPath, memberToken).getStatusCode()).as("在团玩家可读对话记录")
                .isEqualTo(HttpStatus.OK);
        assertThat(get(eventsPath, memberToken).getStatusCode()).as("在团玩家可读角色事件")
                .isEqualTo(HttpStatus.OK);

        // 负控 ①：别的店家 → 403 / 40302（不承认它是自己的战役）
        String otherShop = createShopAndLogin("it_b146_othershop_" + suffix);
        assertError(get(dialoguesPath, otherShop), HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER.code());
        assertError(get(eventsPath, otherShop), HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER.code());

        // 负控 ②：与战役无关的玩家 → 404 / 40411（不暴露战役存在性）
        String outsider = createUserAndLogin("it_b146_outsider_" + suffix, Roles.PLAYER);
        assertError(get(dialoguesPath, outsider), HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND.code());
        assertError(get(eventsPath, outsider), HttpStatus.NOT_FOUND, ErrorCode.CAMPAIGN_NOT_FOUND.code());
    }

    // ==================== 8. AI 托管 SAY ====================

    /**
     * 判据 ③（口径）：**AI 托管的 `SAY` 走同一通道并入对话记录**。
     *
     * 入口用 `BattleService#executeBattleDecision`（AI 执行决策时调的就是它，契约 §58）——
     * 不绕 `AiDecisionService`，因为要证明的是「AI 与人类共用同一条动作 / 对话写入路径」，
     * 而不是再验一次 AI 决策流水（那由 `AiFlowTest` 覆盖）。
     *
     * 夹具刻意让行动者**不是**那场战斗的参战者：`executeBattleDecision` 只拿战斗反查战役 id，
     * 动作仍落在战役层通道上。于是判据落在「战役层 SAY 写对话记录」这条唯一实现上，
     * 不与战斗内分支的判定纠缠。
     */
    @Test
    void aiHostedSayGoesThroughTheSameDialogueChannel() {
        World world = newWorld(6, 6);
        Actor aiActor = newActor(world, "AI托管角色");
        Actor listener = newActor(world, "AI台词听众");
        place(world, aiActor, 1, 1);
        place(world, listener, 1, 2);

        ResponseEntity<Map> battleResp = post("/api/campaigns/" + world.campaignId() + "/battles",
                Map.of("mapId", world.mapId()), world.token());
        assertThat(battleResp.getStatusCode()).as("建战斗应当成功：%s", battleResp.getBody())
                .isEqualTo(HttpStatus.OK);
        String battleId = data(battleResp).get("battleId").toString();

        // AI 托管的 SAY：与人类行动同一个请求形状（含 sayText）
        BattleDtos.BattleActionView action = battleService.executeBattleDecision(
                battleId, world.userId(),
                new BattleDtos.BattleActionRequest("SAY", aiActor.campaignCharacterId(),
                        null, null, null, null, null, "AI 托管的一句台词"),
                null);
        assertThat(action).as("AI 决策执行应当返回行动记录").isNotNull();
        assertThat(action.actionType()).isEqualTo("SAY");
        assertThat(action.sayText()).isEqualTo("AI 托管的一句台词");

        // 对话记录里出现这一句，且 action_id 指向同一条行动流水（= 同一个写入通道）
        Map<String, Object> row = dialogueOf(world, "AI 托管的一句台词");
        assertThat(row.get("actionId")).as("对话记录指向 AI 执行出来的那条行动").isEqualTo(action.actionId());
        assertThat(row.get("speakerCampaignCharacterId")).isEqualTo(aiActor.campaignCharacterId());
        assertThat(row.get("speakerName")).isEqualTo(aiActor.name());
        assertThat(heardIdsOf(row)).as("AI 说的这一句同样按听觉规则记录收听明细")
                .contains(listener.campaignCharacterId());

        List<Map<String, Object>> actions = actionsOf(world, "keyword", "AI 托管的一句台词");
        assertThat(actions).as("行动流水里也只有这一条").hasSize(1);
        assertThat(actions.get(0).get("actionId")).isEqualTo(action.actionId());
        assertThat(eventsOf(world, "characterId", aiActor.campaignCharacterId()))
                .as("AI 的行动同样写角色事件").anySatisfy(event ->
                        assertThat(event.get("actionId")).isEqualTo(action.actionId()));
    }

    // ==================== 夹具：世界 ====================

    /** 一套「店家 + 已发布且已上架的剧本 + 战役 + 地图」。 */
    private record World(String token, String userId, String campaignId,
                         String scenarioId, String chapterId, String mapId) {
    }

    /** 一张战役角色卡：角色卡 id / 战役角色卡 id / 名字（断言用）。 */
    private record Actor(String characterId, String campaignCharacterId, String name) {
    }

    /**
     * 最小世界：店家 → 剧本 → 章节（发布）→ 剧本（发布）→ 书架（上架）→ **地图** → 战役。
     *
     * 地图在战役**之前**建：战役创建时会镜像第 1 章地图（契约 §72），顺序反了镜像就是空的。
     */
    private World newWorld(int rows, int cols) {
        String label = UUID.randomUUID().toString().substring(0, 6);
        String token = createShopAndLogin("it_b146_shop_" + suffix + "_" + label);
        String userId = userIdOf(token);

        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "对话事件剧本_" + suffix + "_" + label, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "对话事件书架_" + suffix + "_" + label), token))
                .get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);

        ResponseEntity<Map> mapResp = post("/api/maps", body(
                "chapterId", chapterId, "mapName", "对话事件地图_" + suffix + "_" + label,
                "rowCount", rows, "colCount", cols, "mapType", "OUTDOOR"), token);
        assertThat(mapResp.getStatusCode()).as("建图应当成功：%s", mapResp.getBody()).isEqualTo(HttpStatus.OK);
        String mapId = data(mapResp).get("mapId").toString();

        String campaignId = data(post("/api/campaigns", body(
                "campaignName", "对话事件团_" + suffix + "_" + label, "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        return new World(token, userId, campaignId, scenarioId, chapterId, mapId);
    }

    // ==================== 夹具：角色卡与站位 ====================

    /** 普通角色：等级 10、五项属性 3/2/2/2/1（10 点额度内）→ 生命上限 = 体质 2 × 10 + 等级 10 = 30。 */
    private Actor newActor(World world, String label) {
        return newActor(world, label, 10, 3, 2, 2, 2, 1);
    }

    /**
     * 攻方：敏捷与魅力拉高 → 命中值 10 + 12 + 4 + 12 − 对方敏捷 ≥ 20，**必中**
     * （骰面 1..20，见 `BattleDice`）。不这样设，「伤害事件」用例会随机变红。
     */
    private Actor newAttacker(World world, String label) {
        return newActor(world, label, 10, 4, 2, 6, 12, 12);
    }

    /** 守方：体质 5 → 生命上限 = 5 × 10 + 等级 10 = 60，挨一下不会归零（避免鬼魂闸影响后续行动）。 */
    private Actor newVictim(World world, String label) {
        return newActor(world, label, 10, 1, 5, 1, 1, 2);
    }

    /**
     * 建一张带数值的 NPC 卡、启用、再**走真实接口**拉进战役（拉卡会生成战役镜像，这是
     * 「生效生命值 / 属性」的唯一来源，见 `CampaignSnapshotReader`）。
     *
     * 为什么要给数值：批次 95 起数值空值按 0 读，空生命的卡直接是鬼魂态（只能 END_TURN），
     * 会让 SAY / MOVE 用例变成「测鬼魂闸」而不是测对话。
     */
    private Actor newActor(World world, String label, int level, int strength, int constitution,
                           int spirit, int agility, int charm) {
        String name = label + "_" + suffix;
        ResponseEntity<Map> created = post("/api/npc-characters", body(
                "characterName", name,
                "gender", "M",
                "raceId", fixtureRaceId(),
                "level", level,
                "strength", strength, "constitution", constitution,
                "spirit", spirit, "agility", agility, "charm", charm), world.token());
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
     * 把角色放到地图某格（直插：站位写入由位置模块负责，`PositionFlowTest` 已覆盖）。
     *
     * 用 `ON_MAP` 行而不是走 `/position` 接口：接口会带体力消耗、同格占位、建筑内外等整套规则，
     * 那是位置模块的判据；本类只关心「已经站在这儿」这个前置结果。
     */
    private void place(World world, Actor actor, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                newId("p"), actor.characterId(), world.mapId(), rowNo, colNo,
                LocalDateTime.now(), LocalDateTime.now());
    }

    /**
     * 把**已经在图上的**角色挪到另一格（UPDATE 既有站位行）。
     *
     * 为什么不能再用 {@link #place}：唯一键 `uq_t_character_position_char_map
     * (character_id, map_id)` 规定一个角色在一张图上只有一行站位，插入第二行会直接撞唯一键。
     * 走位置接口则要过体力 / 同格占位 / 建筑内外整套规则——那是位置模块的判据，不是本类要测的。
     */
    private void moveOnMap(World world, Actor actor, int rowNo, int colNo) {
        int updated = jdbc.update("update public.t_character_position set row_no = ?, col_no = ?, updated_at = ?"
                        + " where character_id = ? and map_id = ?",
                rowNo, colNo, LocalDateTime.now(), actor.characterId(), world.mapId());
        assertThat(updated).as("应当恰好挪动一行站位（角色 `%s`）", actor.name()).isEqualTo(1);
    }

    // ==================== 夹具：建筑 ====================

    /**
     * 在 (originRow, originCol) 落一栋 **2×2** 的建筑，左上角那格是入口。
     *
     * 形状固定成 2×2 是为了让「建筑内 / 入口格 / 建筑外」三种站位都能与同一格相邻——
     * 距离相同，唯一变量就是建筑规则本身。
     */
    private void newBuildingAt(World world, String label, int originRow, int originCol) {
        ResponseEntity<Map> created = post("/api/buildings", Map.of(
                "buildingName", label + "_" + suffix,
                "buildingDesc", "批次146听觉用例",
                "destructible", 1,
                "cells", List.of(entranceCell(0, 0), buildingCell(0, 1),
                        buildingCell(1, 0), buildingCell(1, 1))), world.token());
        assertThat(created.getStatusCode()).as("建建筑应当成功：%s", created.getBody()).isEqualTo(HttpStatus.OK);
        String buildingId = data(created).get("buildingId").toString();

        ResponseEntity<Map> placed = post("/api/maps/" + world.mapId() + "/buildings", Map.of(
                "buildingId", buildingId, "originRow", originRow, "originCol", originCol), world.token());
        assertThat(placed.getStatusCode()).as("落位应当成功：%s", placed.getBody()).isEqualTo(HttpStatus.OK);
    }

    private static Map<String, Object> entranceCell(int rowNo, int colNo) {
        return Map.of("rowNo", rowNo, "colNo", colNo, "cellType", "GRASS",
                "passable", 1, "moveCost", 1, "isEntrance", 1);
    }

    private static Map<String, Object> buildingCell(int rowNo, int colNo) {
        return Map.of("rowNo", rowNo, "colNo", colNo, "cellType", "GRASS",
                "passable", 1, "moveCost", 1, "isEntrance", 0);
    }

    // ==================== 夹具：动作与回合 ====================

    /** 战役层动作（契约 §57.4 唯一入口），断言成功并返回 `data`。 */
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

    /** NPC 的生效生命值（战役镜像行；`CampaignSnapshotReader` 对 NPC 读的就是它）。 */
    private int snapshotHealthOf(String campaignCharacterId) {
        Integer health = jdbc.queryForObject(
                "select health from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, campaignCharacterId);
        return health == null ? 0 : health;
    }

    // ==================== 读口 ====================

    private List<Map<String, Object>> dialoguesOf(World world, String... queryPairs) {
        return dataList(get(queryPath("/api/campaigns/" + world.campaignId() + "/dialogues", queryPairs),
                world.token()));
    }

    private List<Map<String, Object>> eventsOf(World world, String... queryPairs) {
        return dataList(get(queryPath("/api/campaigns/" + world.campaignId() + "/events", queryPairs),
                world.token()));
    }

    private List<Map<String, Object>> actionsOf(World world, String... queryPairs) {
        return dataList(get(queryPath("/api/campaigns/" + world.campaignId() + "/actions", queryPairs),
                world.token()));
    }

    /** 按内容找那一行对话（列表顺序不是本类的判据，只有筛选用例才断言顺序）。 */
    private Map<String, Object> dialogueOf(World world, String sayText) {
        List<Map<String, Object>> all = dialoguesOf(world);
        for (Map<String, Object> row : all) {
            if (sayText.equals(row.get("sayText"))) {
                return row;
            }
        }
        throw new AssertionError("对话记录里没有这一句：" + sayText + "，实际是 " + all);
    }

    @SuppressWarnings("unchecked")
    private List<String> heardIdsOf(Map<String, Object> dialogueRow) {
        Object ids = dialogueRow.get("heardCampaignCharacterIds");
        assertThat(ids).as("heardCampaignCharacterIds 必须是数组（没有听者时是空数组，不是 null）")
                .isInstanceOf(List.class);
        return (List<String>) ids;
    }

    // ==================== 通用小工具 ====================

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    /** 用可变的 LinkedHashMap 拼请求体：`Map.of` 不收 null（「不给目标」这类省略项要靠它）。 */
    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> body = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            body.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return body;
    }

    /** 拼查询串（空数组 = 不带问号）。中文关键词交给 URI 模板编码，与既有测试同一写法。 */
    private String queryPath(String base, String... queryPairs) {
        if (queryPairs.length == 0) {
            return base;
        }
        StringBuilder path = new StringBuilder(base).append('?');
        for (int i = 0; i < queryPairs.length; i += 2) {
            if (i > 0) {
                path.append('&');
            }
            path.append(queryPairs[i]).append('=').append(queryPairs[i + 1]);
        }
        return path.toString();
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

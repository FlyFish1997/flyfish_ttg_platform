package com.flyfish.prd;

import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 86 / D108（契约 §83 / 业务规则 §39）：**角色当前行动点 / 行动点上限**的端到端测试。
 *
 * # 本批口径（用户原话「先把字段加上去，怎么消耗之后会再定」）
 *
 * - 只加「当前值」两列（实际卡 + 战役副本）；**上限是推导值不建列**：
 *   `floor(等级 / 10) + floor(职业等级 / 10) + 1`（等级 NULL 按 0、职业等级 NULL / 无职业按 0；
 *   批次 95 / §88.2 把等级空值读法由 1 改为 0）。
 * - **NULL 当前值按上限读**（历史卡 / 未初始化 = 满值，不是 0）。
 * - 初始化 / 回满：建卡（写数值那一支）、拉卡镜像、拉卡（add）与启用（activate）、
 *   **每战役回合推进**（全体 ACTIVE，生效卡面等级 / 职业等级）。
 * - **本批不消耗行动点、不拦截任何动作、不加错误码** —— 这是必须钉住的反向判据。
 *
 * # 每个用例保护哪一条口径（kickoff §6）
 *
 * | 用例 | kickoff §6 | 口径 |
 * |---|---|---|
 * | {@link #npcCreationInitializesActionPointToCap} | 1 | 建卡 NPC 等级 25 → 当前 = 上限 = 3（2 + 0 + 1）；无数值卡列留空、视图按上限读 1 |
 * | {@link #playerCardCreationInitializesActionPointToOne} | 2 | 玩家卡等级服务端固定 1 → 当前 = 上限 = 1 |
 * | {@link #professionLevelCountsIntoActionPointCap} | 3 | 职业等级 15 直插 → 上限 2 + 1 + 1 = 4（职业项计入），当前值不跟着变 |
 * | {@link #noProfessionOrNullProfessionLevelCountsZero} | 4 | 无职业 / 职业等级 NULL → 职业项 0（等级 25 → 3） |
 * | {@link #snapshotMirrorNormalizesActionPointToCap} | 5 | 拉卡镜像：副本写上限、实际卡列一动不动（镜像判据） |
 * | {@link #campaignRoundAdvanceRefillsNpcActionPoint} | 6 | 每回合推进：副本直插 0 → 回满到上限 |
 * | {@link #levelUpGrowsCapAndNextRoundRefills} | 7 | 升级（9 → 10）上限 1 → 2、当前值不变；再推进回合 → 当前值 = 新上限 |
 * | {@link #campaignRoundAdvanceRefillsPlayerActionPoint} | 6 | 玩家卡（写实际卡）同一条回满路径 |
 * | {@link #boardActionPointReadsEffectiveCard} | 8 | `/board`：NPC 读副本、玩家卡读实际卡；NULL 列 → 返回上限 |
 * | {@link #npcViewActionPointFallsBackToCapWhenColumnNull} | 9 | 角色卡视图：NULL 列 → 返回上限；派生上限用实际卡等级 / 职业等级 |
 * | {@link #zeroActionPointDoesNotBlockCampaignActions} | 10 | 0 点仍可行动、同回合可多动作、不扣点（本批不拦截） |
 * | {@link #addAndActivateInitializeActionPoint} | §2.3 第 3 条 | 拉卡 / 启用同一时点初始化为上限（NPC 副本 / 玩家实际卡两轨） |
 *
 * # 夹具纪律
 *
 * 建卡 / 拉卡 / 补经验 / 升级 / 启用停用 / 战役层动作全部走**真实接口**（镜像只在拉卡那一步产生）。
 * 只有「没有写接口」的前置状态直接落库：战役角色行的 `turn_order`（谁先行动）、
 * `action_point` 的「已经花掉」值、职业等级 / 职业列。期望值全部按 kickoff 公式**自己算**，
 * 不抄实现输出。
 */
class ActionPointFlowTest extends AbstractApiTest {

    /** 等级 25 / 无职业 → 上限 = floor(25/10) + 0 + 1 = 3。 */
    private static final int CAP_LEVEL_25 = 3;

    // ==================== 1. 建卡 NPC：初始化为上限 ====================

    /**
     * kickoff §6 第 1 条 + §2.3 第 1 条：建卡（写数值那一支）`action_point = 上限`。
     *
     * 两级判据：
     * 1. 等级 25、无职业、五项属性齐全 → 列写 3、视图当前 = 上限 = 3；
     * 2. 建卡**不给数值**（五项属性全空）→ `applyNumbers` 提前返回，列**不写**（NULL），
     *    视图按上限读：等级 NULL 按 0（批次 95 / §88.2）→ 当前 = 上限 = 1（「空按上限读」不是 0）。
     */
    @Test
    void npcCreationInitializesActionPointToCap() {
        String shop = createShopAndLogin("it_b86_shop_" + suffix);

        String npc = newNpcCard(shop, "行动点NPC25", 25);
        Map<String, Object> view = data(get("/api/npc-characters/" + npc, shop));
        assertThat(characterColumn(npc, "action_point")).as("建卡写数值 → 初始化为上限").isEqualTo(CAP_LEVEL_25);
        assertThat(view.get("actionPoint")).as("当前 = 上限").isEqualTo(CAP_LEVEL_25);
        assertThat(view.get("actionPointCap")).as("floor(25/10) + 0 + 1").isEqualTo(CAP_LEVEL_25);

        String bare = newNpcWithoutNumbers(shop, "无数值NPC");
        Map<String, Object> bareView = data(get("/api/npc-characters/" + bare, shop));
        assertThat(characterColumn(bare, "action_point")).as("建卡没给数值 → 列留空").isNull();
        assertThat(bareView.get("actionPoint")).as("NULL 按上限读（等级 NULL 按 0 → 1）").isEqualTo(1);
        assertThat(bareView.get("actionPointCap")).isEqualTo(1);
    }

    // ==================== 2. 建卡玩家卡：等级固定 1 → 1 / 1 ====================

    /** kickoff §6 第 2 条：玩家卡建卡等级由服务端固定为 1（批次 83）→ 当前 = 上限 = 1。 */
    @Test
    void playerCardCreationInitializesActionPointToOne() {
        String player = createUserAndLogin("it_b86_pl_init_" + suffix, Roles.PLAYER);

        String card = newPlayerCard(player, "行动点玩家一");
        Map<String, Object> view = data(get("/api/characters/" + card, player));
        assertThat(characterColumn(card, "action_point")).as("建卡写数值 → 1").isEqualTo(1);
        assertThat(view.get("actionPoint")).isEqualTo(1);
        assertThat(view.get("actionPointCap")).as("等级固定 1 → floor(1/10) + 0 + 1").isEqualTo(1);

        String bare = newPlayerCardWithoutNumbers(player, "无数值玩家");
        Map<String, Object> bareView = data(get("/api/characters/" + bare, player));
        assertThat(characterColumn(bare, "action_point")).as("没给数值 → 列留空").isNull();
        assertThat(bareView.get("actionPoint")).as("NULL 按上限读（等级 1）").isEqualTo(1);
        assertThat(bareView.get("actionPointCap")).isEqualTo(1);
    }

    // ==================== 3 / 4. 上限公式：职业项 ====================

    /**
     * kickoff §6 第 3 条：职业等级计入上限。等级 25 + 职业等级 15 → `2 + 1 + 1 = 4`。
     *
     * 当前值仍是建卡时写的 3（改职业 / 升级都不补当前值——本批只有「建卡 / 拉卡 / 每回合回满」会写它）。
     */
    @Test
    void professionLevelCountsIntoActionPointCap() {
        String shop = createShopAndLogin("it_b86_shop_prof_" + suffix);
        String admin = createUserAndLogin("it_b86_admin_prof_" + suffix, Roles.ADMIN);
        String professionId = newProfession(admin, "行动点职业");
        String npc = newNpcCard(shop, "职业行动点NPC", 25);

        setCharacterTextColumn(npc, "profession_id", professionId);
        setCharacterColumn(npc, "profession_level", 15);

        Map<String, Object> view = data(get("/api/npc-characters/" + npc, shop));
        assertThat(view.get("actionPointCap")).as("2 + 1 + 1 = 4（职业项计入）").isEqualTo(4);
        assertThat(view.get("actionPoint")).as("当前值不因改职业而变").isEqualTo(CAP_LEVEL_25);
    }

    /**
     * kickoff §6 第 4 条：「无职业 → 职业项按 0」优先于 `profession_level` 的脏值；
     * 以及「有职业但职业等级 NULL → 职业项 0」。
     */
    @Test
    void noProfessionOrNullProfessionLevelCountsZero() {
        String shop = createShopAndLogin("it_b86_shop_noprof_" + suffix);
        String admin = createUserAndLogin("it_b86_admin_noprof_" + suffix, Roles.ADMIN);
        String professionId = newProfession(admin, "行动点无职业");

        // 无职业 + profession_level 直插 15（脏数据）：职业项仍按 0
        String noProfession = newNpcCard(shop, "无职业脏数据", 25);
        setCharacterColumn(noProfession, "profession_level", 15);
        assertThat(data(get("/api/npc-characters/" + noProfession, shop)).get("actionPointCap"))
                .as("无职业 → 职业项 0（等级 25 → 3）").isEqualTo(CAP_LEVEL_25);

        // 有职业但职业等级 NULL：职业项按 0
        String nullProfessionLevel = newNpcCard(shop, "职业等级为空", 25, professionId);
        assertThat(data(get("/api/npc-characters/" + nullProfessionLevel, shop)).get("actionPointCap"))
                .as("职业等级 NULL → 职业项 0").isEqualTo(CAP_LEVEL_25);
    }

    // ==================== 5. 拉卡镜像：副本写上限、实际卡不动 ====================

    /**
     * kickoff §6 第 5 条：实际卡 `action_point` 先直插 1（等级 25 → 上限 3）→ 拉进战役后
     * **副本**归一化为 3、**实际卡仍是 1**（镜像语义：镜像后两边互不影响）。
     *
     * 三个读点一起钉：副本列 3、实际卡列 1、视图读实际卡 1；再用 `/board` 证明桌面读副本 3。
     */
    @Test
    void snapshotMirrorNormalizesActionPointToCap() {
        World world = newWorld();
        String npc = newNpcCard(world.token(), "镜像行动点NPC", 25);
        setCharacterColumn(npc, "action_point", 1);

        String cc = addNpcCardOk(world.token(), world.campaignId(), npc);

        assertThat(snapshotColumn(cc, "action_point")).as("副本归一化为上限").isEqualTo(CAP_LEVEL_25);
        assertThat(characterColumn(npc, "action_point")).as("实际卡不动（镜像语义）").isEqualTo(1);
        assertThat(data(get("/api/npc-characters/" + npc, world.token())).get("actionPoint"))
                .as("角色卡视图读实际卡").isEqualTo(1);
        assertThat(boardCharacter(world, cc).get("actionPoint"))
                .as("/board 读副本（生效卡面）").isEqualTo(CAP_LEVEL_25);
    }

    // ==================== 6. 每战役回合推进：回满（NPC 副本） ====================

    /** kickoff §6 第 6 条：副本直插 0 → 单角色战役结束回合自动推进 → 回满到上限。 */
    @Test
    void campaignRoundAdvanceRefillsNpcActionPoint() {
        World world = newWorld();
        String npc = newNpcCard(world.token(), "回合回满NPC", 9);   // 上限 = 0 + 0 + 1 = 1
        String cc = addNpcCardOk(world.token(), world.campaignId(), npc);
        setSnapshotColumn(cc, "action_point", 0);
        place(npc, world.mapId(), 0, 0);
        setTurnOrder(cc, 1);
        int roundBefore = campaignRoundNo(world.campaignId());

        endTurn(world, cc, world.token());

        assertThat(campaignRoundNo(world.campaignId())).as("全员结束 → 自动推进一个战役回合")
                .isEqualTo(roundBefore + 1);
        assertThat(snapshotColumn(cc, "action_point")).as("副本回满到上限 1").isEqualTo(1);
    }

    // ==================== 7. 升级 → 上限增长；下一回合回满 ====================

    /**
     * kickoff §6 第 7 条：等级 9 → 10 上限 1 → 2；**当前值不变**（升级只重算上限、不回满）；
     * 再推进一个战役回合 → 当前值 = 新上限 2。
     */
    @Test
    void levelUpGrowsCapAndNextRoundRefills() {
        World world = newWorld();
        String npc = newNpcCard(world.token(), "升级行动点NPC", 9);
        String cc = addNpcCardOk(world.token(), world.campaignId(), npc);
        assertThat(snapshotColumn(cc, "action_point")).as("拉卡时初始化为上限 1").isEqualTo(1);
        place(npc, world.mapId(), 0, 0);

        awardExp(world, cc, 4500);                       // 9 → 10 的累计门槛 = 50 × 9 × 10 = 4500
        levelUp(world.token(), world.campaignId(), cc);

        Map<String, Object> afterLevelUp = boardCharacter(world, cc);
        assertThat(afterLevelUp.get("level")).isEqualTo(10);
        assertThat(afterLevelUp.get("actionPointCap")).as("floor(10/10) + 0 + 1 = 2").isEqualTo(2);
        assertThat(afterLevelUp.get("actionPoint")).as("升级不回满当前值").isEqualTo(1);
        assertThat(snapshotColumn(cc, "action_point")).isEqualTo(1);

        setTurnOrder(cc, 1);
        endTurn(world, cc, world.token());

        assertThat(snapshotColumn(cc, "action_point")).as("新回合回满到新上限 2").isEqualTo(2);
        assertThat(boardCharacter(world, cc).get("actionPoint")).isEqualTo(2);
    }

    // ==================== 6b. 每战役回合推进：回满（玩家实际卡） ====================

    /** kickoff §6 第 6 条（玩家轨）：玩家卡没有副本，回满直接写实际卡。 */
    @Test
    void campaignRoundAdvanceRefillsPlayerActionPoint() {
        World world = newWorld();
        PlayerActor actor = addPlayerCard(world, "回合回满玩家");
        assertThat(characterColumn(actor.characterId(), "action_point")).as("拉卡时初始化为上限 1")
                .isEqualTo(1);
        setCharacterColumn(actor.characterId(), "action_point", 0);
        place(actor.characterId(), world.mapId(), 0, 0);
        setTurnOrder(actor.campaignCharacterId(), 1);

        endTurn(world, actor.campaignCharacterId(), actor.token());

        assertThat(characterColumn(actor.characterId(), "action_point")).as("玩家卡回满到上限 1")
                .isEqualTo(1);
        assertThat(rowCount("t_campaign_character_snapshot", "campaign_character_id",
                actor.campaignCharacterId())).as("玩家卡没有副本行").isZero();
    }

    // ==================== 8. /board：生效卡面 + NULL 回退 ====================

    /**
     * kickoff §6 第 8 条：`/board` 两字段取**生效卡面**——
     * NPC 读副本（改实际卡不影响桌面）、玩家卡读实际卡；列值为 NULL 时返回上限。
     */
    @Test
    void boardActionPointReadsEffectiveCard() {
        World world = newWorld();
        String npc = newNpcCard(world.token(), "桌面行动点NPC", 25);
        String npcCc = addNpcCardOk(world.token(), world.campaignId(), npc);
        PlayerActor player = addPlayerCard(world, "桌面行动点玩家");

        Map<String, Object> npcRow = boardCharacter(world, npcCc);
        assertThat(npcRow.get("actionPoint")).as("NPC 读副本（镜像归一化后的上限）").isEqualTo(CAP_LEVEL_25);
        assertThat(npcRow.get("actionPointCap")).isEqualTo(CAP_LEVEL_25);
        Map<String, Object> playerRow = boardCharacter(world, player.campaignCharacterId());
        assertThat(playerRow.get("actionPoint")).as("玩家卡读实际卡").isEqualTo(1);
        assertThat(playerRow.get("actionPointCap")).isEqualTo(1);

        // NPC 改实际卡：桌面仍读副本
        setCharacterColumn(npc, "action_point", 0);
        assertThat(boardCharacter(world, npcCc).get("actionPoint")).as("NPC 读副本，不读实际卡")
                .isEqualTo(CAP_LEVEL_25);

        // 副本列有值时优先列值
        setSnapshotColumn(npcCc, "action_point", 2);
        assertThat(boardCharacter(world, npcCc).get("actionPoint")).isEqualTo(2);

        // 副本列 NULL → 返回上限
        setSnapshotColumn(npcCc, "action_point", null);
        assertThat(boardCharacter(world, npcCc).get("actionPoint")).as("NULL 列 → 返回上限")
                .isEqualTo(CAP_LEVEL_25);

        // 玩家卡列 NULL → 返回上限
        setCharacterColumn(player.characterId(), "action_point", null);
        assertThat(boardCharacter(world, player.campaignCharacterId()).get("actionPoint"))
                .as("玩家卡 NULL 列 → 返回上限 1").isEqualTo(1);
    }

    // ==================== 9. 角色卡视图：NULL 回退 ====================

    /** kickoff §6 第 9 条：`NpcCharacterView` 两字段——列有值给列值、NULL 给上限。 */
    @Test
    void npcViewActionPointFallsBackToCapWhenColumnNull() {
        String shop = createShopAndLogin("it_b86_shop_view_" + suffix);
        String npc = newNpcCard(shop, "视图行动点NPC", 25);

        setCharacterColumn(npc, "action_point", 1);
        Map<String, Object> stored = data(get("/api/npc-characters/" + npc, shop));
        assertThat(stored.get("actionPoint")).as("列有值 → 原值").isEqualTo(1);
        assertThat(stored.get("actionPointCap")).isEqualTo(CAP_LEVEL_25);

        setCharacterColumn(npc, "action_point", null);
        Map<String, Object> nullColumn = data(get("/api/npc-characters/" + npc, shop));
        assertThat(nullColumn.get("actionPoint")).as("NULL 列 → 按上限读").isEqualTo(CAP_LEVEL_25);
        assertThat(nullColumn.get("actionPointCap")).isEqualTo(CAP_LEVEL_25);
    }

    // ==================== 10. 反向判据：0 点不拦截、不消耗 ====================

    /**
     * kickoff §6 第 10 条 / §9 效力边界：**本批不实现消耗、不拦截任何动作**。
     *
     * 把副本行动点直插 0，然后同一回合连做两个 `SAY`（战役层动作）：都 200、行动流水两条、
     * 行动点仍是 0（一个字节都没被扣）。若将来有人在本批之外偷偷加了「行动点不足 → 拒绝」，
     * 这里会先红。`turn_order` 留空 = 先手未结算，任何 ACTIVE 卡都能动（避免 40948 干扰判据）。
     */
    @Test
    void zeroActionPointDoesNotBlockCampaignActions() {
        World world = newWorld();
        String npc = newNpcCard(world.token(), "零点行动NPC", 25);
        String cc = addNpcCardOk(world.token(), world.campaignId(), npc);
        setSnapshotColumn(cc, "action_point", 0);

        ResponseEntity<Map> first = post("/api/campaigns/" + world.campaignId() + "/actions",
                body("actionType", "SAY", "actorCampaignCharacterId", cc, "sayText", "行动点不拦截一"),
                world.token());
        assertThat(first.getStatusCode()).as("0 点仍可行动（本批不拦截）：%s", first.getBody())
                .isEqualTo(HttpStatus.OK);
        // 第二个动作换成 END_TURN（而不是第二句 SAY）：批次 147 / 契约 §139 起一回合只能说一次话，
        // 继续用 SAY 验「行动点不拦截」会先撞 40969，判据就不再指向本批要证明的性质。
        // 为什么用 END_TURN 而不是 MOVE：本用例的夹具没有地图 / 体力，MOVE 会先撞 40000「没有可用地图」；
        // END_TURN 同样不消耗行动点，也不会引入与本批无关的夹具依赖，判据强度不变。
        ResponseEntity<Map> second = post("/api/campaigns/" + world.campaignId() + "/actions",
                body("actionType", "END_TURN", "actorCampaignCharacterId", cc),
                world.token());
        assertThat(second.getStatusCode()).as("同一回合可多次行动：%s", second.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(first).get("actionType")).isEqualTo("SAY");
        assertThat(data(second).get("actionType")).isEqualTo("END_TURN");

        assertThat(campaignActionCount(world.campaignId(), "SAY")).as("SAY 一条落库").isEqualTo(1);
        assertThat(campaignActionCount(world.campaignId(), "END_TURN")).as("END_TURN 一条落库").isEqualTo(1);
        assertThat(snapshotColumn(cc, "action_point")).as("本批不消耗行动点，仍是 0").isZero();
    }

    // ==================== 11. 拉卡 / 启用：初始化为上限（两轨） ====================

    /**
     * kickoff §2.3 第 3 条：**启用（activate）**与「入战役初始化」一致——
     * NPC 写副本、玩家卡写实际卡；拉卡（add）时同样已初始化。
     */
    @Test
    void addAndActivateInitializeActionPoint() {
        World world = newWorld();

        // ---- NPC 轨：add 已初始化；停用 → 花掉 → 启用回满 ----
        String npc = newNpcCard(world.token(), "启用行动点NPC", 25);
        String npcCc = addNpcCardOk(world.token(), world.campaignId(), npc);
        assertThat(snapshotColumn(npcCc, "action_point")).as("add 时初始化为上限").isEqualTo(CAP_LEVEL_25);
        post("/api/campaigns/" + world.campaignId() + "/characters/" + npcCc + "/deactivate",
                null, world.token());
        setSnapshotColumn(npcCc, "action_point", 0);
        ResponseEntity<Map> npcActivated = post("/api/campaigns/" + world.campaignId()
                + "/characters/" + npcCc + "/activate", null, world.token());
        assertThat(npcActivated.getStatusCode()).as("启用 NPC 应当成功：%s", npcActivated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(snapshotColumn(npcCc, "action_point")).as("NPC 启用 → 副本回满到上限")
                .isEqualTo(CAP_LEVEL_25);

        // ---- 玩家轨：add 已初始化；停用 → 花掉 → 启用回满实际卡 ----
        PlayerActor player = addPlayerCard(world, "启用行动点玩家");
        assertThat(characterColumn(player.characterId(), "action_point")).as("add 时初始化为上限 1")
                .isEqualTo(1);
        post("/api/campaigns/" + world.campaignId() + "/characters/" + player.campaignCharacterId()
                + "/deactivate", null, player.token());
        setCharacterColumn(player.characterId(), "action_point", 0);
        ResponseEntity<Map> playerActivated = post("/api/campaigns/" + world.campaignId()
                + "/characters/" + player.campaignCharacterId() + "/activate", null, player.token());
        assertThat(playerActivated.getStatusCode()).as("启用玩家卡应当成功：%s", playerActivated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(characterColumn(player.characterId(), "action_point")).as("玩家卡启用 → 实际卡回满到上限 1")
                .isEqualTo(1);
    }

    // ==================== 夹具：世界 ====================

    /** `mapId` = 第 1 章的地图（批次 153 起「在战役里就必在图上」，行动前要能落位）。 */
    private record World(String token, String campaignId, String scenarioId, String mapId) {
    }

    /** 一个玩家账号 + 他的玩家卡（卡主是玩家自己）+ 该卡在本战役的战役角色行。 */
    private record PlayerActor(String token, String characterId, String campaignCharacterId) {
    }

    /** 店家 + 已发布已上架的单章剧本 + 战役（与批次 84 成长测试同一套最小世界）。 */
    private World newWorld() {
        String token = createShopAndLogin("it_b86_shop_" + suffix + "_"
                + UUID.randomUUID().toString().substring(0, 6));
        String scenarioId = data(post("/api/scenarios", body(
                "scenarioName", "行动点剧本_" + UUID.randomUUID(), "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters", body(
                "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);
        String bookshelfId = data(post("/api/bookshelves",
                body("bookshelfName", "行动点书架_" + UUID.randomUUID()), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", body("scenarioId", scenarioId), token);
        // （批次 159 冻结口径）地图必须在战役之前建：建战役一次性冻结章节地图镜像。
        String mapId = data(post("/api/maps", body(
                "chapterId", chapterId, "mapName", "行动点地图_" + UUID.randomUUID(),
                "rowCount", 3, "colCount", 3, "mapType", "OUTDOOR"), token)).get("mapId").toString();
        String campaignId = data(post("/api/campaigns",
                body("campaignName", "行动点团_" + UUID.randomUUID(), "scenarioId", scenarioId), token))
                .get("campaignId").toString();
        return new World(token, campaignId, scenarioId, mapId);
    }

    // ==================== 夹具：角色 ====================

    /** 建 NPC（可带等级 / 职业）：默认五项属性 3/2/2/2/1（合计自由分配 10 点，种族值按 0 读）。 */
    private String newNpcCard(String shopToken, String name, Integer level) {
        return newNpcCard(shopToken, name, level, null);
    }

    private String newNpcCard(String shopToken, String name, Integer level, String professionId) {
        Map<String, Object> request = body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "level", level,
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1);
        if (professionId != null) {
            request.put("professionId", professionId);
        }
        String characterId = data(post("/api/npc-characters", request, shopToken))
                .get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, shopToken);
        return characterId;
    }

    /** 建 NPC 不给数值（五项属性 / 行动点全 NULL）——验「空按上限读」。 */
    private String newNpcWithoutNumbers(String shopToken, String name) {
        String characterId = data(post("/api/npc-characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()),
                shopToken)).get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, shopToken);
        return characterId;
    }

    /** 玩家卡默认五项属性 3/2/2/2/1；等级由服务端固定为 1。 */
    private String newPlayerCard(String playerToken, String name) {
        String characterId = data(post("/api/characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "strength", 3, "constitution", 2, "spirit", 2, "agility", 2, "charm", 1),
                playerToken)).get("characterId").toString();
        post("/api/characters/" + characterId + "/enable", null, playerToken);
        return characterId;
    }

    private String newPlayerCardWithoutNumbers(String playerToken, String name) {
        String characterId = data(post("/api/characters", body(
                "characterName", name + "_" + suffix, "gender", "M", "raceId", fixtureRaceId()),
                playerToken)).get("characterId").toString();
        post("/api/characters/" + characterId + "/enable", null, playerToken);
        return characterId;
    }

    /** 玩家账号 + 玩家卡 + 该卡在本战役的战役角色行（拉卡走真实接口）。 */
    private PlayerActor addPlayerCard(World world, String name) {
        String playerToken = createUserAndLogin(
                "it_b86_pl_" + suffix + "_" + UUID.randomUUID().toString().substring(0, 6), Roles.PLAYER);
        addMemberOk(world.token(), world.campaignId(), playerToken);
        String characterId = newPlayerCard(playerToken, name);
        // 用户 2026-12-19：玩家不能自助放卡，由店家拉卡
        String cc = addCardOk(world.token(), world.campaignId(), characterId);
        return new PlayerActor(playerToken, characterId, cc);
    }

    /** 职业定义走真实接口（曲线行与本批无关，不需要造）。 */
    private String newProfession(String adminToken, String name) {
        return data(post("/api/professions", body("professionName", name + "_" + suffix), adminToken))
                .get("professionId").toString();
    }

    private void addMemberOk(String shopToken, String campaignId, String playerToken) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/members",
                body("userId", userIdOf(playerToken)), shopToken);
        assertThat(resp.getStatusCode()).as("拉人应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    private String addCardOk(String token, String campaignId, String characterId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId + "/characters",
                body("characterId", characterId), token);
        assertThat(resp.getStatusCode()).as("加卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp).get("campaignCharacterId").toString();
    }

    private String addNpcCardOk(String shopToken, String campaignId, String characterId) {
        String id = addCardOk(shopToken, campaignId, characterId);
        // 旧回合夹具：NPC 由主持人指定参与排序（用户 2026-12-19 新默认口径见 Batch125）
        jdbc.update("update public.t_campaign_character set turn_designated = 1"
                + " where campaign_character_id = ?", id);
        return id;
    }

    private Map<String, Object> awardExp(World world, String campaignCharacterId, int amount) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId()
                + "/characters/" + campaignCharacterId + "/exp",
                body("amount", amount, "reason", "批次86行动点测试"), world.token());
        assertThat(resp.getStatusCode()).as("补经验应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private void levelUp(String token, String campaignId, String campaignCharacterId) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + campaignId
                + "/characters/" + campaignCharacterId + "/level-up", null, token);
        assertThat(resp.getStatusCode()).as("手动升级应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /** 战役层 `END_TURN`（全员结束 → 自动推进一个战役回合）。 */
    private void endTurn(World world, String campaignCharacterId, String token) {
        ResponseEntity<Map> resp = post("/api/campaigns/" + world.campaignId() + "/actions",
                body("actionType", "END_TURN", "actorCampaignCharacterId", campaignCharacterId), token);
        assertThat(resp.getStatusCode()).as("结束回合应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
    }

    /**
     * 直插一条 ON_MAP 位置行（批次 153 / 契约 §144.1：在战役中的角色必须在地图上有确切位置，
     * 否则不参与行动排序，也就当不成当前行动者）。
     */
    private void place(String characterId, String mapId, int rowNo, int colNo) {
        jdbc.update("insert into public.t_character_position"
                        + " (position_id, character_id, map_id, row_no, col_no, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, 'ON_MAP', ?, ?)",
                UUID.randomUUID().toString().replace("-", "").substring(0, 32),
                characterId, mapId, rowNo, colNo, LocalDateTime.now(), LocalDateTime.now());
    }

    /** 战役角色行的行动顺序（直插库：本批目的只是造「谁先行动」这个前置状态）。 */
    private void setTurnOrder(String campaignCharacterId, int turnOrder) {
        jdbc.update("update public.t_campaign_character set turn_order = ? where campaign_character_id = ?",
                turnOrder, campaignCharacterId);
    }

    // ==================== 读口 / 断言辅助 ====================

    @SuppressWarnings("unchecked")
    private Map<String, Object> boardCharacter(World world, String campaignCharacterId) {
        Map<String, Object> board = data(get("/api/campaigns/" + world.campaignId() + "/board", world.token()));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) board.get("characters");
        return rows.stream()
                .filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow(() -> new AssertionError(
                        "桌面角色里没有 " + campaignCharacterId));
    }

    private Integer characterColumn(String characterId, String column) {
        return jdbc.queryForObject("select " + column + " from public.t_character where character_id = ?",
                Integer.class, characterId);
    }

    private Integer snapshotColumn(String campaignCharacterId, String column) {
        return jdbc.queryForObject("select " + column
                        + " from public.t_campaign_character_snapshot where campaign_character_id = ?",
                Integer.class, campaignCharacterId);
    }

    private void setCharacterColumn(String characterId, String column, Integer value) {
        if (value == null) {
            jdbc.update("update public.t_character set " + column + " = null where character_id = ?",
                    characterId);
        } else {
            jdbc.update("update public.t_character set " + column + " = ? where character_id = ?",
                    value, characterId);
        }
    }

    private void setCharacterTextColumn(String characterId, String column, String value) {
        jdbc.update("update public.t_character set " + column + " = ? where character_id = ?",
                value, characterId);
    }

    private void setSnapshotColumn(String campaignCharacterId, String column, Integer value) {
        if (value == null) {
            jdbc.update("update public.t_campaign_character_snapshot set " + column
                    + " = null where campaign_character_id = ?", campaignCharacterId);
        } else {
            jdbc.update("update public.t_campaign_character_snapshot set " + column
                    + " = ? where campaign_character_id = ?", value, campaignCharacterId);
        }
    }

    private Integer campaignRoundNo(String campaignId) {
        return jdbc.queryForObject("select round_no from public.t_campaign where campaign_id = ?",
                Integer.class, campaignId);
    }

    private Integer campaignActionCount(String campaignId, String actionType) {
        return jdbc.queryForObject("select count(*) from public.t_campaign_action"
                + " where campaign_id = ? and action_type = ?", Integer.class, campaignId, actionType);
    }

    private int rowCount(String table, String column, Object value) {
        return jdbc.queryForObject("select count(*) from public." + table + " where " + column + " = ?",
                Integer.class, value);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    /** 可变 body：{@code Map.of} 不收 null，而「不传某个可选字段」正是这里要表达的东西。 */
    private Map<String, Object> body(Object... keyValues) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                body.put((String) keyValues[i], keyValues[i + 1]);
            }
        }
        return body;
    }
}

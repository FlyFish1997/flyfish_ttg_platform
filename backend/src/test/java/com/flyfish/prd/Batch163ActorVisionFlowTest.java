package com.flyfish.prd;

import com.flyfish.prd.campaign.VisionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 163（契约 §153；业务规则 §92 R5 修订）：**桌面预过滤的后端读点**。
 *
 * <h2>本批要证明的事</h2>
 *
 * <p>批次 162 只做了后端闸门，契约 §152.5 明写「前端未做预过滤，探索记忆未下发给前端」。
 * 本批补两块：① {@code /board} 新增 {@code actorVision} 块（行动者阵营视野 + 可走范围掩码）；
 * ② 前端据此过滤目标候选与可达格。这里只测 ① —— 前端行为由冒烟判据守。
 *
 * <h2>三条必须成立的判据</h2>
 *
 * <ol>
 *   <li>主持人视角 {@code vision.enabled = false}（不画迷雾），但 {@code actorVision} **照常有值**——
 *       他代打 NPC 时仍要按 NPC 阵营判（否则店家代打会退回「点了必然 40972」）；</li>
 *   <li>掩码的 {@code visibleRows} 与 {@code isCellVisible} 同口径：阵营并集、切比雪夫 ≤ 5；</li>
 *   <li>{@code exploredRows} = 探索记忆 ∪ 当前可见（与 {@code 40973} 判据同口径）；
 *       只写在探索记忆里的格**不在** {@code visibleRows}、但**在** {@code exploredRows}。</li>
 * </ol>
 *
 * <h2>夹具纪律</h2>
 *
 * <p>与 {@link Batch162VisionActionFlowTest} 同一做法：战役角色卡直插（本类只验读口，不验写入），
 * 位置直插库。阵营判定要的是**真实卡类别**，所以 NPC 走 {@code newNpc}、玩家卡走 {@code newPlayerCard}。
 */
class Batch163ActorVisionFlowTest extends AbstractCampaignActionTest {

    @Autowired
    private VisionService visionService;

    // ==================== 1. 主持人：vision 不可用，actorVision 照常有值 ====================

    /**
     * 判据 ①：店家视角 {@code vision.enabled = false}（批次 148 起就是这条），
     * 但 {@code actorVision.enabled = true} —— 因为他代打 NPC 时仍要按 NPC 阵营判。
     *
     * <p>如果实现偷懒复用 {@code vision} 块，店家开桌面就拿不到任何掩码，
     * 代打时前端会退回「不预过滤」，本批等于只做了一半。
     */
    @Test
    void hostBoardStillGetsActorVision() {
        World world = newWorld(8, 8);
        startCampaign(world);
        String npc = newNpc(world.token(), "行动者视野NPC");
        readyForAction(npc);
        String cc = campaignCharacter(world, npc);
        setTurnOrder(cc, 1);
        place(npc, world.mapId(), 0, 0);

        Map<String, Object> board = boardOf(world, world.token());
        Map<String, Object> vision = mapOf(board.get("vision"));
        assertThat(vision.get("enabled")).as("店家不画迷雾（批次 148 / 契约 §140）").isEqualTo(false);

        Map<String, Object> actorVision = mapOf(board.get("actorVision"));
        assertThat(actorVision.get("enabled")).as("店家代打要用行动者掩码，必须照常有值").isEqualTo(true);
        assertThat(actorVision.get("faction")).as("NPC 卡 → NPC 阵营").isEqualTo("NPC");
        assertThat(actorVision.get("actorCampaignCharacterId")).as("掩码标出是给哪个行动者算的").isEqualTo(cc);
        assertThat(targetVisible(actorVision, cc)).as("行动者对自己恒可行（对自身恒合法）").isTrue();
    }

    // ==================== 2. 可见掩码与闸门同口径 ====================

    /**
     * 判据 ②：{@code actorVision.visibleRows} 与 {@code VisionService#isCellVisible} **同口径**。
     *
     * <p>8×8 图、NPC 在 (0,0)、视野 5：可见 6×6 = 36 格； (0,6) 距离 6 不可见。
     * 两处读出来的结论必须一致——否则「桌面高亮的」与「后端放行的」就是两套规则。
     */
    @Test
    void actorVisibleMaskMatchesGate() {
        World world = newWorld(8, 8);
        startCampaign(world);
        String npc = newNpc(world.token(), "行动者掩码NPC");
        readyForAction(npc);
        String cc = campaignCharacter(world, npc);
        setTurnOrder(cc, 1);
        place(npc, world.mapId(), 0, 0);

        Map<String, Object> actorVision = mapOf(boardOf(world, world.token()).get("actorVision"));
        assertThat(maskCount((List<?>) actorVision.get("visibleRows")))
                .as("(0,0) 视野 5 → 6×6 = 36 格可见").isEqualTo(36);
        assertThat(maskAt((List<?>) actorVision.get("visibleRows"), 0, 5)).as("(0,5) 距离 5 应可见").isTrue();
        assertThat(maskAt((List<?>) actorVision.get("visibleRows"), 0, 6)).as("(0,6) 距离 6 不可见").isFalse();

        assertThat(visionService.isCellVisible(world.campaignId(), world.mapId(),
                VisionService.Faction.NPC, 0, 5)).as("闸门侧也认为 (0,5) 可见").isTrue();
        assertThat(visionService.isCellVisible(world.campaignId(), world.mapId(),
                VisionService.Faction.NPC, 0, 6)).as("闸门侧也认为 (0,6) 不可见").isFalse();

        // **最容易被写错的一条**：目标自己也是观察者，并集掩码里必然有它的格。
        // 所以「能不能交互」不能查掩码，必须查 targets[]（后端已排除目标自己）。
        String far = newNpc(world.token(), "行动者掩码远目标");
        readyForAction(far);
        String farCc = campaignCharacter(world, far);
        place(far, world.mapId(), 0, 6);
        Map<String, Object> withFar = mapOf(boardOf(world, world.token()).get("actorVision"));
        assertThat(targetVisible(withFar, farCc))
                .as("6 格外的目标必须判为不可见（查 targets[]，不是查掩码）").isFalse();
    }

    // ==================== 3. 可走范围 = 探索记忆 ∪ 当前视野 ====================

    /**
     * 判据 ③：探索记忆里有、当前视野外的格：**不在** {@code visibleRows}、**在** {@code exploredRows}。
     *
     * <p>这是批次 162 用户拍板②的直接读点：「已探索但当前不可见可以走」。
     * 如果实现把两个数组都写成「当前可见」，前端就会把薄雾区判成走不通——
     * 用户走过的路又被拦下，与本批要修的问题正好相反。
     */
    @Test
    void exploredMaskIncludesMemoryButVisibleDoesNot() {
        World world = newWorld(8, 8);
        startCampaign(world);
        String npc = newNpc(world.token(), "行动者记忆NPC");
        readyForAction(npc);
        String cc = campaignCharacter(world, npc);
        setTurnOrder(cc, 1);
        place(npc, world.mapId(), 0, 0);

        // 记忆：(7,7) 距离 7，不在视野内
        exploreMemory(world, 7, 7);

        Map<String, Object> actorVision = mapOf(boardOf(world, world.token()).get("actorVision"));
        assertThat(maskAt((List<?>) actorVision.get("visibleRows"), 7, 7))
                .as("记忆里的格不在当前视野内").isFalse();
        assertThat(maskAt((List<?>) actorVision.get("exploredRows"), 7, 7))
                .as("记忆里的格必须可走（已探索但不可见可以走）").isTrue();
        assertThat(maskAt((List<?>) actorVision.get("exploredRows"), 0, 5))
                .as("当前可见格也在可走范围里（并集）").isTrue();
        assertThat(maskAt((List<?>) actorVision.get("exploredRows"), 1, 6))
                .as("既没记忆也不可见的格不可走").isFalse();
    }

    // ==================== 4. 无行动者：不给掩码，前端不预过滤 ====================

    /**
     * 判据 ④：行动顺序未结算（没有当前行动者）→ {@code actorVision.enabled = false}。
     *
     * <p>「判不了就不判」同一条纪律：拿不到行动者就不该编一份掩码出来，
     * 否则桌面会按错的人算视野，把合法目标也过滤掉。
     */
    @Test
    void noActorMeansNoMask() {
        World world = newWorld(8, 8);
        startCampaign(world);
        String npc = newNpc(world.token(), "无行动者NPC");
        readyForAction(npc);
        campaignCharacter(world, npc);
        place(npc, world.mapId(), 0, 0);
        // 故意不写 turn_order：先手未结算 → currentActorCampaignCharacterId = null

        Map<String, Object> board = boardOf(world, world.token());
        assertThat(board.get("currentActorCampaignCharacterId")).as("先手未结算时没有当前行动者").isNull();
        Map<String, Object> actorVision = mapOf(board.get("actorVision"));
        assertThat(actorVision.get("enabled")).as("没有行动者就不给掩码").isEqualTo(false);
        assertThat((List<?>) actorVision.get("visibleRows")).as("不可用时可见掩码为空数组").isEmpty();
        assertThat((List<?>) actorVision.get("exploredRows")).as("不可用时可用掩码为空数组").isEmpty();
    }

    // ==================== 5. 阵营按卡类别，不按操作者 ====================

    /**
     * 判据 ⑤：玩家卡行动者 → {@code faction = PLAYER}，且**只看玩家卡视野**。
     *
     * <p>构造：玩家卡在 (0,0)、NPC 在 (5,5)。NPC 阵营能看见 (5,5) 附近；玩家阵营看不见。
     * 若实现按「操作者是店家」判阵营，这条会拿到 NPC 掩码——即店家代打玩家的卡时用错视野。
     */
    @Test
    void playerFactionDoesNotBorrowNpcVision() {
        World world = newWorld(9, 9);
        startCampaign(world);
        String playerToken = createUserAndLogin("it_b163_ply_" + suffix, com.flyfish.prd.security.Roles.PLAYER);
        // 玩家必须先作为**成员**进战役，才能把自己的卡拉进来（与 Batch148 同一夹具顺序）。
        data(post("/api/campaigns/" + world.campaignId() + "/members",
                Map.of("userId", userIdOf(playerToken)), world.token()));
        String playerCard = newPlayerCard(playerToken, "行动者视野玩家");
        // 玩家卡只能由卡主自己拉进战役（店家代拉 → 40302「只能修改自己的资料」），
        // 所以这里用玩家令牌调同一个端点。
        String playerCc = data(post("/api/campaigns/" + world.campaignId() + "/characters",
                Map.of("characterId", playerCard), playerToken)).get("campaignCharacterId").toString();
        setTurnOrder(playerCc, 1);
        place(playerCard, world.mapId(), 0, 0);

        String npc = newNpc(world.token(), "行动者视野旁观NPC");
        readyForAction(npc);
        String npcCc = campaignCharacter(world, npc);
        setTurnOrder(npcCc, 2);
        place(npc, world.mapId(), 5, 5);

        Map<String, Object> actorVision = mapOf(boardOf(world, world.token()).get("actorVision"));
        assertThat(actorVision.get("actorCampaignCharacterId")).as("掩码归当前行动者").isEqualTo(playerCc);
        assertThat(actorVision.get("faction")).as("玩家卡 → PLAYER 阵营").isEqualTo("PLAYER");
        assertThat(maskAt((List<?>) actorVision.get("visibleRows"), 5, 5))
                .as("玩家阵营不得借用 NPC 视野（(5,5) 距玩家 5，恰好在视野边界）").isTrue();
        assertThat(maskAt((List<?>) actorVision.get("visibleRows"), 5, 8))
                .as("NPC 附近但玩家视野够不到的格不该可见").isFalse();
    }

    // ==================== 工具 ====================

    private Map<String, Object> boardOf(World world, String token) {
        return data(get("/api/campaigns/" + world.campaignId() + "/board", token));
    }

    /** 直插一条探索记忆（写入接口是探索模块的判据，本类只需要「记忆里已经有一格」）。 */
    private void exploreMemory(World world, int rowNo, int colNo) {
        jdbc.update("insert into public.t_campaign_vision_explored"
                        + " (explored_id, campaign_id, map_id, row_no, col_no, explored_at)"
                        + " values (?, ?, ?, ?, ?, ?)",
                "ex" + UUID.randomUUID().toString().replace("-", "").substring(0, 30),
                world.campaignId(), world.mapId(), rowNo, colNo, LocalDateTime.now());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(Object value) {
        assertThat(value).as("/board 必须带 actorVision 块（契约 §153）").isNotNull();
        return (Map<String, Object>) value;
    }

    /** 读 targets[] 里某个目标的可见性；不在表里 → 该目标没有本图位置行（调用方不该查它）。 */
    private static Boolean targetVisible(Map<String, Object> actorVision, String campaignCharacterId) {
        List<?> targets = (List<?>) actorVision.get("targets");
        assertThat(targets).as("/board.actorVision 必须带 targets[]（契约 §153.1）").isNotNull();
        for (Object target : targets) {
            Map<?, ?> map = (Map<?, ?>) target;
            if (campaignCharacterId.equals(map.get("campaignCharacterId"))) {
                return (Boolean) map.get("visible");
            }
        }
        return null;
    }

    /** 掩码总格数（所有行的 '1' 计数）。 */
    private static int maskCount(List<?> rows) {
        int count = 0;
        for (Object row : rows) {
            String mask = String.valueOf(((Map<?, ?>) row).get("mask"));
            for (int i = 0; i < mask.length(); i++) {
                if (mask.charAt(i) == '1') {
                    count++;
                }
            }
        }
        return count;
    }

    /** 读某一格的位（该行不在掩码表里 = 未命中）。 */
    private static boolean maskAt(List<?> rows, int rowNo, int colNo) {
        for (Object row : rows) {
            Map<?, ?> map = (Map<?, ?>) row;
            if (((Number) map.get("rowNo")).intValue() == rowNo) {
                String mask = String.valueOf(map.get("mask"));
                return colNo < mask.length() && mask.charAt(colNo) == '1';
            }
        }
        return false;
    }
}
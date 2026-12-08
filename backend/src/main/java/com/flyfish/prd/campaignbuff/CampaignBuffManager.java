package com.flyfish.prd.campaignbuff;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.campaign.CampaignCharacterStatuses;
import com.flyfish.prd.characterability.SkillHoldStatuses;
import com.flyfish.prd.item.HoldStatuses;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * **增减益管理器 —— 批次 81 / D102（接口契约 §78.3；业务规则 §35）的唯一实现**。
 *
 * 只做一件事：按战役隔离，把「技能 / 物品的增减益定义行」在正确的时点**挂载 / 结算**到
 * 角色或地图格上；落库段全部复用 {@link CampaignBuffService}（**不重复实现即时结算与 upsert**）。
 *
 * ## 五个入口（契约 §78.3 表格逐行）
 *
 * | 入口 | 语义 | 用户 13 条规则 |
 * |---|---|---|
 * | {@link #onCampaignStarted} | 战役 `PREPARING → ONGOING`：对全部在用角色挂载一次（不结算；不含 0 血不可战斗者） | 3 / 9 的首回合起点 |
 * | {@link #hangRoundStartBuffs} | **战役回合开始**：挂「被动技能自身行（无限）」+「持有物品自身 `HOLD` 行」，**只挂不结算**（不含 0 血不可战斗者） | 3 / 9 |
 * | {@link #settleTurnStartBuffs} | **角色回合开始**：结算该角色身上**全部** `CHARACTER` 级实例行 | 用户拍板第 1 条 |
 * | {@link #applyFromSkillCast} | 施放技能时按增减益行挂载 / 结算 | 4 / 5 / 6 |
 * | {@link #applyFromItemUse} | 使用物品时按增减益行挂载 / 结算 | 10 / 11 / 12 |
 *
 * ## 挂载与结算是两个动作（业务规则 §35 R2，混不得）
 *
 * - **挂载** = upsert 实例行（§28 R4：同目标同增减益恒一份，重复 = 刷新剩余回合）；
 * - **结算** = 只结算**即时效果行**（生命值 / 精神值 / 体力点 / 心灵点 / 职业点）——
 *   由 {@link CampaignBuffService#settleAllCharacterBuffs} / `applyCharacterFromDefinition(settleNow=true)`
 *   调用既有 `settleInstantEffects` 完成；`ATTR` 类不「结算」，只在有效属性里并入。
 * - 有结算的时点只有三个：① 规则 4 / 10 的施放 / 使用瞬间；② 角色回合开始；③ 既有移动触发（§31 R3）。
 *   其余挂载点（规则 3 / 5 / 6 / 9 / 11 / 12）**只挂不结算**。
 *
 * ## 停用的增减益定义：不新挂、已挂照跑（批次 81 实现期口径）
 *
 * 三处「新挂载」入口（回合开始挂载 / 技能施放 / 物品使用，含对地图格的扩散）在写实例行前
 * 都只取 `T_BUFF.status = ENABLED` 的定义行：定义停用 → **静默跳过**（不新挂、不结算、不报错，
 * 动作本身不该被一个被停用的定义打断）；**已在角色 / 格上的实例行不受影响**——
 * 回合递减照走、有效属性照并入（§70.4 第 6 条方向；§78.8「不回溯」同一纪律）。
 *
 * ## 0 血（不可战斗）角色：不新挂、已挂已由归零时点清空（批次 81 实现期口径）
 *
 * `T_CAMPAIGN_CHARACTER.combat_status = UNFIGHTABLE` 的角色**一律不新挂**（回合开始挂载 /
 * 规则 6 / 12 的范围角色 / 规则 5 / 11 的主目标）——否则「生命值归 0 时该角色增减益全部删除」
 * （业务规则 §32 R2）会被新链路在下一回合原样撤销。已挂实例在归零时点已由
 * {@code clearCharacterBuffs} 清空；**复活（生命 > 0 且恢复可战斗）后从下一个战役回合开始
 * 按正常口径重挂**。本类的「全部在用角色」均不含 0 血不可战斗者。
 *
 * ## 依赖方向（防循环注入）
 *
 * 只依赖 {@link CampaignBuffService} 与 `JdbcTemplate`（读位置 / 地图格 / 角色卡 / 两张增减益行表）。
 * **不依赖 `CampaignService` / `BattleService`**——那两个服务反过来要调用本类，注入会成环。
 *
 * ## 战役隔离（业务规则 §35 R6 末条 / §28 R7）
 *
 * 本类所有查询都带 `campaign_id`：其它战役的实例行不参与、不影响；地图格 / 角色集合都限定在本战役。
 */
@Service
public class CampaignBuffManager {

    /**
     * **无限回合哨兵值**（契约 §78.3 表格末行 / 业务规则 §35 R8）：`remaining_rounds = -1`
     * = 永不递减、永不删除，只有「被动技能 + 作用对象 = 自身」允许出现。
     * 值的真源在 {@link CampaignBuffService}（实例行的读写口径），这里只是契约命名的常量。
     */
    public static final int PERMANENT_ROUNDS = CampaignBuffService.PERMANENT_ROUNDS;

    /** 字典 `SKILL_TYPE` 的「被动」（规则 3：被动技能自身行只在回合开始挂）。 */
    private static final String SKILL_TYPE_PASSIVE = "PASSIVE";

    /** 字典 `SKILL_BUFF_TARGET` / `ITEM_BUFF_TARGET` 的「自身」。 */
    private static final String BUFF_TARGET_SELF = "SELF";

    /** 字典 `ITEM_BUFF_TIMING` 的两个时点：持有（回合开始挂）/ 使用（使用时挂）。 */
    private static final String ITEM_TIMING_HOLD = "HOLD";
    private static final String ITEM_TIMING_USE = "USE";

    /** 字典 `ENABLE_STATUS` 的「启用」（技能 / 物品定义）。 */
    private static final String ENABLED = "ENABLED";

    /** 字典 `POSITION_STATUS` 的「在图中」（规则 6 / 12 的「在该图有位置」）。 */
    private static final String POSITION_ON_MAP = "ON_MAP";

    private final CampaignBuffService campaignBuffService;
    private final JdbcTemplate jdbc;

    /**
     * （批次 159 / 契约 §149.3）战役镜像只读口：格增减益扩散要枚举「本图全部格」，
     * 只读 {@code T_CAMPAIGN_MAP_CELL_SNAPSHOT}（实际地图删除后照常施加）。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignMirrorReader mirror;

    public CampaignBuffManager(CampaignBuffService campaignBuffService, JdbcTemplate jdbc,
                               com.flyfish.prd.campaignsnapshot.CampaignMirrorReader mirror) {
        this.campaignBuffService = campaignBuffService;
        this.jdbc = jdbc;
        this.mirror = mirror;
    }

    // ==================== 一、战役回合开始挂载（规则 3 / 9） ====================

    /**
     * 战役 `PREPARING → ONGOING` 时对**全部在用角色**挂载一次（契约 §78.3，规则 3 / 9 的首回合起点）。
     *
     * 与 {@link #hangRoundStartBuffs} **同一套口径**、同一份实现——战役开始只是第一个「回合开始」；
     * **只挂不结算**（首回合的结算等各角色自己的行动回合开始）。
     *
     * @return 本次处理的挂载行数（供测试 / 日志用；定义缺失 / 目标卡缺失的行跳过）
     */
    @Transactional
    public int onCampaignStarted(String campaignId) {
        return hangRoundStartBuffs(campaignId);
    }

    /**
     * **战役回合开始**（契约 §78.3 / 业务规则 §35 R3）：对全部在用角色挂载
     *
     * 1. 「**已装配的 PASSIVE 技能** + 技能定义启用 + 该技能有 `target_type = SELF` 的行」
     *    → 实例剩余回合固定 `-1`（无限，用户规则 2）；
     * 2. 「**持有中**（`T_CHARACTER_ITEM.status = HELD`，不限装备槽）+ 物品定义启用 +
     *    该物品有 `target_type = SELF` 且 `timing_type = HOLD` 的行」→ 实例剩余回合 = 行值（1~99）。
     *
     * **只挂不结算**；同一增减益在同一角色身上恒一份（重复 = 刷新，§28 R4）。
     * 列表 / 位置 / 定义都在查询里按战役与状态过滤：**0 血不可战斗者不挂**（`combat_status = UNFIGHTABLE`
     * 跳过，避免撤销 §32 R2 的归零清空；复活后从下一回合开始自然重挂）；脏数据（定义缺失）由落库口
     * 静默跳过，不 500。
     *
     * @return 本次处理的挂载行数（同一角色同一增减益被多条来源命中只处理一次）
     */
    @Transactional
    public int hangRoundStartBuffs(String campaignId) {
        if (campaignId == null || campaignId.isBlank()) {
            return 0;
        }
        int hung = 0;

        // ---- 规则 3：被动技能自身行（无限 -1）----
        // 同一角色可能被多个技能挂着同一条增减益：去重后只挂一次（已是 -1，刷新等于不降级）。
        Map<String, HangRow> passiveMounts = new LinkedHashMap<>();
        for (HangRow row : passiveSelfRows(campaignId)) {
            if (row.buffId() == null || row.buffId().isBlank()) {
                continue;
            }
            passiveMounts.putIfAbsent(row.campaignCharacterId() + '\u0000' + row.buffId(), row);
        }
        for (HangRow row : passiveMounts.values()) {
            campaignBuffService.applyCharacterFromDefinition(campaignId, row.campaignCharacterId(),
                    row.buffId(), PERMANENT_ROUNDS, false);
            hung++;
        }

        // ---- 规则 9：持有物品自身 HOLD 行（实例 = 行值 1~99；物品没有无限回合）----
        Map<String, Integer> itemMountRounds = new LinkedHashMap<>();
        Map<String, ItemHangRow> itemMounts = new LinkedHashMap<>();
        for (ItemHangRow row : heldItemSelfHoldRows(campaignId)) {
            if (row.buffId() == null || row.buffId().isBlank()) {
                continue;
            }
            String key = row.campaignCharacterId() + '\u0000' + row.buffId();
            int rounds = finiteRounds(row.durationRounds());
            Integer known = itemMountRounds.get(key);
            if (known == null || rounds > known) {
                itemMountRounds.put(key, rounds);
                itemMounts.put(key, row);
            }
        }
        for (Map.Entry<String, ItemHangRow> entry : itemMounts.entrySet()) {
            ItemHangRow row = entry.getValue();
            campaignBuffService.applyCharacterFromDefinition(campaignId, row.campaignCharacterId(),
                    row.buffId(), itemMountRounds.get(entry.getKey()), false);
            hung++;
        }
        return hung;
    }

    // ==================== 二、角色回合开始结算（用户拍板第 1 条 / R4） ====================

    /**
     * **角色回合开始**：结算该角色在本战役身上的**全部** `CHARACTER` 级实例行（契约 §78.3）。
     *
     * 结算范围与顺序由 {@link CampaignBuffService#settleAllCharacterBuffs} 的**唯一实现**决定
     * （逐行一次、按 `buffId` 升序；地图格实例不参与）。本方法只做「按战役 + 角色」转交，
     * 不重复过滤条件——否则「回合开始结算哪些行」会有第二份口径。
     */
    @Transactional
    public void settleTurnStartBuffs(String campaignId, String campaignCharacterId) {
        campaignBuffService.settleAllCharacterBuffs(campaignId, campaignCharacterId);
    }

    // ==================== 三、施放技能时的挂载 / 结算（规则 4 / 5 / 6） ====================

    /**
     * **施放技能**的挂载 / 结算编排（契约 §78.3）：调用位置是「多目标结算之后、写行动记录之前」。
     *
     * - **自身行**（`target_type = SELF`）→ 挂到施放者 / 使用者身上，**立即结算一次**（规则 4）；
     *   与技能作用目标是别人还是自己无关；
     * - **目标行**（`target_type = CAST_TARGET`）：
     *   - 未显式给释放点（`releaseOnCell = false`）→ 只挂**主目标角色**一人，不扩散、不结算（规则 5）；
     *   - 显式给了释放点 → 挂「**该格** + 以该格为中心、切比雪夫距离 ≤ `effectRange` 的全部地图格」+
     *     「该范围内**全部在用且在该图有位置的角色**（含施放者本人）」，**都不结算**（规则 6）。
     *
     * 被动技能不可能走到这里（`SkillCastService` 的 40938 闸门先拦），所以被动技能的自身行只在
     * {@link #hangRoundStartBuffs} 生效。
     *
     * @param casterCampaignCharacterId     施放者的战役角色卡 id
     * @param primaryTargetCampaignCharacterId 主目标战役角色卡 id（未显式释放点时目标行挂它一人）
     * @param releaseOnCell                 请求是否**显式**给了成对的 `releaseRowNo` / `releaseColNo`
     * @param mapId                         本动作的地图（战斗内 = 该场战斗地图；战役层 = 当前章节图）
     * @param effectRange                   作用距离（`T_SKILL.effect_range`，空按 0）
     */
    @Transactional
    public void applyFromSkillCast(String campaignId, String casterCampaignCharacterId, String skillId,
                                   String primaryTargetCampaignCharacterId, boolean releaseOnCell,
                                   Integer releaseRowNo, Integer releaseColNo, String mapId,
                                   int effectRange) {
        if (campaignId == null || campaignId.isBlank() || skillId == null || skillId.isBlank()) {
            return;
        }
        applyRows(skillBuffRows(skillId), campaignId, casterCampaignCharacterId,
                primaryTargetCampaignCharacterId, releaseOnCell, releaseRowNo, releaseColNo,
                mapId, effectRange);
    }

    // ==================== 四、使用物品时的挂载 / 结算（规则 10 / 11 / 12） ====================

    /**
     * **使用物品**的挂载 / 结算编排（契约 §78.3）：只取 `timing_type = USE` 的行（规则 8 归一后
     * 「被使用对象」的时点恒为使用），调用位置是「多目标治疗之后、写行动记录之前」。
     *
     * 规则与 {@link #applyFromSkillCast} 逐条对称：自身行挂使用者并立即结算（规则 10）；
     * 目标行未显式释放点只挂主目标（规则 11）、显式释放点按格扩散（规则 12）。
     * **`timing_type = HOLD` 的自身行不在这里挂**——它只在回合开始由 {@link #hangRoundStartBuffs} 挂（规则 9）。
     */
    @Transactional
    public void applyFromItemUse(String campaignId, String casterCampaignCharacterId, String itemId,
                                 String primaryTargetCampaignCharacterId, boolean releaseOnCell,
                                 Integer releaseRowNo, Integer releaseColNo, String mapId,
                                 int effectRange) {
        if (campaignId == null || campaignId.isBlank() || itemId == null || itemId.isBlank()) {
            return;
        }
        applyRows(itemBuffUseRows(itemId), campaignId, casterCampaignCharacterId,
                primaryTargetCampaignCharacterId, releaseOnCell, releaseRowNo, releaseColNo,
                mapId, effectRange);
    }

    // ==================== 五、挂载编排的共同落段 ====================

    /**
     * 技能 / 物品**共同**的按行挂载编排（两者只差「读哪张行表」，挂载口径逐字相同）。
     *
     * 「显式释放点」的判据在这里再收一次（`releaseOnCell` 为 true 且坐标 / 地图齐全才扩散）：
     * 调用方那边已经用「成对非空」算过，这里只是让本类**单独被调用**时也不会拿半个释放点去扩散。
     *
     * **0 血不可战斗者不新挂**：未显式释放点的目标行在挂之前查一次主目标的 `combat_status`
     * （`UNFIGHTABLE` → 跳过；范围角色由 {@link #activeCharacterIdsWithin} 自己过滤）——
     * 否则 §32 R2「生命归 0 清空增减益」会被下一次施放 / 使用原样撤销。
     */
    private void applyRows(List<BuffRow> rows, String campaignId, String casterCampaignCharacterId,
                           String primaryTargetCampaignCharacterId, boolean releaseOnCell,
                           Integer releaseRowNo, Integer releaseColNo, String mapId, int effectRange) {
        if (rows.isEmpty()) {
            return;
        }
        boolean spread = releaseOnCell && releaseRowNo != null && releaseColNo != null
                && mapId != null && !mapId.isBlank();
        // 目标行只在「未显式释放点」时挂主目标一人；先查一次它是不是 0 血不可战斗者。
        boolean primaryTargetUnfightable = !spread && isUnfightable(campaignId,
                primaryTargetCampaignCharacterId);
        for (BuffRow row : rows) {
            if (row.buffId() == null || row.buffId().isBlank()) {
                continue;
            }
            if (BUFF_TARGET_SELF.equals(row.targetType())) {
                // 规则 4 / 10：作用于自身 → 挂施放者 / 使用者并**立即结算一次**
                if (casterCampaignCharacterId != null && !casterCampaignCharacterId.isBlank()) {
                    campaignBuffService.applyCharacterFromDefinition(campaignId,
                            casterCampaignCharacterId, row.buffId(),
                            CampaignBuffService.normalizeDefinitionRounds(
                                    row.durationRounds() == null ? 1 : row.durationRounds()),
                            true);
                }
                continue;
            }
            // 目标行：有限回合（目标行没有「无限」口径，脏数据 `-1` 按 1 兜底）
            int rounds = finiteRounds(row.durationRounds());
            if (spread) {
                // 规则 6 / 12：该格 + 切比雪夫距离 ≤ effectRange 的全部地图格（格实例不结算）
                for (CellRef cell : cellsWithin(campaignId, mapId, releaseRowNo, releaseColNo, effectRange)) {
                    campaignBuffService.applyCellFromDefinition(campaignId, cell.mapCellId(),
                            row.buffId(), rounds);
                }
                // 规则 6 / 12：范围内全部在用且在该图有位置的角色（含施放者 / 使用者本人，不结算；
                // 0 血不可战斗者由 activeCharacterIdsWithin 过滤掉）
                for (String campaignCharacterId : activeCharacterIdsWithin(campaignId, mapId,
                        releaseRowNo, releaseColNo, effectRange)) {
                    campaignBuffService.applyCharacterFromDefinition(campaignId, campaignCharacterId,
                            row.buffId(), rounds, false);
                }
            } else if (primaryTargetCampaignCharacterId != null
                    && !primaryTargetCampaignCharacterId.isBlank()
                    && !primaryTargetUnfightable) {
                // 规则 5 / 11：只挂主目标一人，不扩散、不结算（0 血不可战斗者不挂）
                campaignBuffService.applyCharacterFromDefinition(campaignId,
                        primaryTargetCampaignCharacterId, row.buffId(), rounds, false);
            }
        }
    }

    /**
     * 该战役角色卡是否是**0 血不可战斗者**（`T_CAMPAIGN_CHARACTER.combat_status = UNFIGHTABLE`）。
     *
     * 只用于「目标行未显式释放点」时跳过主目标（见 {@link #applyRows}）。查不到该行 / 状态为空
     * 一律按「不是不可战斗」读：本类只在调用方已经校验过目标存在之后调用它，缺行属于数据被改坏，
     * 不该把一次施放 / 使用打成 500（那颗卡由既有校验负责 40414）。
     */
    private boolean isUnfightable(String campaignId, String campaignCharacterId) {
        if (campaignId == null || campaignId.isBlank()
                || campaignCharacterId == null || campaignCharacterId.isBlank()) {
            return false;
        }
        List<String> statuses = jdbc.queryForList(
                "select coalesce(combat_status, '') from public.t_campaign_character"
                        + " where campaign_id = ? and campaign_character_id = ?",
                String.class, campaignId, campaignCharacterId);
        return !statuses.isEmpty() && CombatStatuses.UNFIGHTABLE.equals(statuses.get(0));
    }

    // ==================== 六、查询（全部带 campaign_id / 定义过滤） ====================

    /**
     * 本战役全部在用角色的「被动技能自身行」候选（规则 3）。
     *
     * 过滤链：在用角色卡 → 已装配角色技能 → PASSIVE + 启用的技能定义 →
     * **已启用的增减益定义**（`T_BUFF.status = ENABLED`，批次 81 实现期口径）→ `SELF` 增减益行。
     * 定义停用 → 不**新挂**、不报错、静默跳过；已存在的实例行不受影响（照回合递减，§70.4 第 6 条）。
     * `T_CHARACTER_ITEM` / 物品侧同构（见 {@link #heldItemSelfHoldRows}）。
     */
    private List<HangRow> passiveSelfRows(String campaignId) {
        return jdbc.query(
                "select cc.campaign_character_id as campaign_character_id, sb.buff_id as buff_id"
                        + " from public.t_campaign_character cc"
                        + " join public.t_character_skill cs"
                        + "   on cs.character_id = cc.character_id and cs.status = ?"
                        + " join public.t_skill s"
                        + "   on s.skill_id = cs.skill_id and s.status = ? and s.skill_type = ?"
                        + " join public.t_skill_buff sb"
                        + "   on sb.skill_id = s.skill_id and sb.target_type = ?"
                        + " join public.t_buff b"
                        + "   on b.buff_id = sb.buff_id and b.status = ?"
                        + " where cc.campaign_id = ? and cc.status = ?"
                        + "   and (cc.combat_status is null or cc.combat_status <> ?)"
                        + " order by cc.created_at, cc.campaign_character_id, sb.buff_id",
                (rs, rowNum) -> new HangRow(
                        rs.getString("campaign_character_id"), rs.getString("buff_id")),
                SkillHoldStatuses.EQUIPPED, ENABLED, SKILL_TYPE_PASSIVE, BUFF_TARGET_SELF, ENABLED,
                campaignId, CampaignCharacterStatuses.ACTIVE, CombatStatuses.UNFIGHTABLE);
    }

    /**
     * 本战役全部在用角色的「持有物品自身 `HOLD` 行」候选（规则 9；`HELD` 不限装备槽）。
     *
     * 同样只取**启用的增减益定义**：停用的定义不新挂、静默跳过；已存在实例照回合递减。
     */
    private List<ItemHangRow> heldItemSelfHoldRows(String campaignId) {
        return jdbc.query(
                "select cc.campaign_character_id as campaign_character_id,"
                        + " ib.buff_id as buff_id, ib.duration_rounds as duration_rounds"
                        + " from public.t_campaign_character cc"
                        + " join public.t_character_item ci"
                        + "   on ci.character_id = cc.character_id and ci.status = ?"
                        + " join public.t_item i"
                        + "   on i.item_id = ci.item_id and i.status = ?"
                        + " join public.t_item_buff ib"
                        + "   on ib.item_id = i.item_id and ib.target_type = ? and ib.timing_type = ?"
                        + " join public.t_buff b"
                        + "   on b.buff_id = ib.buff_id and b.status = ?"
                        + " where cc.campaign_id = ? and cc.status = ?"
                        + "   and (cc.combat_status is null or cc.combat_status <> ?)"
                        + " order by cc.created_at, cc.campaign_character_id, ib.buff_id",
                (rs, rowNum) -> new ItemHangRow(
                        rs.getString("campaign_character_id"), rs.getString("buff_id"),
                        rs.getObject("duration_rounds", Integer.class)),
                HoldStatuses.HELD, ENABLED, BUFF_TARGET_SELF, ITEM_TIMING_HOLD, ENABLED,
                campaignId, CampaignCharacterStatuses.ACTIVE, CombatStatuses.UNFIGHTABLE);
    }

    /**
     * 一个技能的全部增减益行（**只取启用的增减益定义**；定义停用 → 不新挂、不结算、静默跳过；
     * 定义行缺失的脏行由 join 自然排除，不 500）。
     */
    private List<BuffRow> skillBuffRows(String skillId) {
        return jdbc.query(
                "select sb.buff_id as buff_id, sb.duration_rounds as duration_rounds,"
                        + " sb.target_type as target_type"
                        + " from public.t_skill_buff sb"
                        + " join public.t_buff b on b.buff_id = sb.buff_id and b.status = ?"
                        + " where sb.skill_id = ?"
                        + " order by sb.buff_id",
                (rs, rowNum) -> new BuffRow(
                        rs.getString("buff_id"), rs.getObject("duration_rounds", Integer.class),
                        rs.getString("target_type")),
                ENABLED, skillId);
    }

    /**
     * 一个物品**使用**时点的全部增减益行（规则 8：被使用对象的时点恒为 `USE`；
     * 同样只取**启用的增减益定义**，停用定义静默跳过、已存在实例不受影响）。
     */
    private List<BuffRow> itemBuffUseRows(String itemId) {
        return jdbc.query(
                "select ib.buff_id as buff_id, ib.duration_rounds as duration_rounds,"
                        + " ib.target_type as target_type"
                        + " from public.t_item_buff ib"
                        + " join public.t_buff b on b.buff_id = ib.buff_id and b.status = ?"
                        + " where ib.item_id = ? and ib.timing_type = ?"
                        + " order by ib.buff_id",
                (rs, rowNum) -> new BuffRow(
                        rs.getString("buff_id"), rs.getObject("duration_rounds", Integer.class),
                        rs.getString("target_type")),
                ENABLED, itemId, ITEM_TIMING_USE);
    }

    /** 本图上与释放点**切比雪夫距离 ≤ effectRange** 的全部地图格（含释放点那一格）。 */
    private List<CellRef> cellsWithin(String campaignId, String mapId,
                                      int releaseRowNo, int releaseColNo, int effectRange) {
        int range = Math.max(0, effectRange);
        // （批次 159 / 契约 §149.3）：只枚举**本战役镜像地图**的格子（实例行 target_id 仍是来源格 id）。
        List<CellRef> allCells = new ArrayList<>();
        com.flyfish.prd.campaignsnapshot.CampaignMirrorReader.MapRef map =
                mirror.mapOfSourceMap(campaignId, mapId);
        if (map != null) {
            for (com.flyfish.prd.campaignsnapshot.CampaignMirrorReader.Cell cell
                    : mirror.cells(map.mapSnapshotId())) {
                if (cell.sourceMapCellId() != null) {
                    allCells.add(new CellRef(cell.sourceMapCellId(), cell.rowNo(), cell.colNo()));
                }
            }
        }
        List<CellRef> inRange = new ArrayList<>();
        for (CellRef cell : allCells) {
            if (Math.abs(cell.rowNo() - releaseRowNo) <= range
                    && Math.abs(cell.colNo() - releaseColNo) <= range) {
                inRange.add(cell);
            }
        }
        return inRange;
    }

    /**
     * 本战役**在用且在该图有位置**的角色里，与释放点切比雪夫距离 ≤ `effectRange` 的全部角色
     * （含施放者 / 使用者本人、不分敌我；规则 6 / 12）。
     *
     * 「在该图有位置」= `T_CHARACTER_POSITION.status = ON_MAP`（与 `MovementManager` / `BattleService`
     * 同一口径）；**0 血不可战斗者不参与**（`combat_status = UNFIGHTABLE` 过滤，避免撤销 §32 R2 的
     * 归零清空；复活后从下一回合开始自然重挂）；同一角色该图多行时只收一次（确定性按查询顺序）。
     */
    private List<String> activeCharacterIdsWithin(String campaignId, String mapId,
                                                  int releaseRowNo, int releaseColNo,
                                                  int effectRange) {
        int range = Math.max(0, effectRange);
        List<PositionedCharacter> positioned = jdbc.query(
                "select cc.campaign_character_id as campaign_character_id,"
                        + " p.row_no as row_no, p.col_no as col_no"
                        + " from public.t_campaign_character cc"
                        + " join public.t_character_position p on p.character_id = cc.character_id"
                        + " where cc.campaign_id = ? and cc.status = ?"
                        + "   and (cc.combat_status is null or cc.combat_status <> ?)"
                        + "   and p.map_id = ? and p.status = ?"
                        + " order by cc.created_at, cc.campaign_character_id",
                (rs, rowNum) -> new PositionedCharacter(rs.getString("campaign_character_id"),
                        rs.getInt("row_no"), rs.getInt("col_no")),
                campaignId, CampaignCharacterStatuses.ACTIVE, CombatStatuses.UNFIGHTABLE,
                mapId, POSITION_ON_MAP);
        Map<String, String> inRange = new LinkedHashMap<>();
        for (PositionedCharacter character : positioned) {
            if (Math.abs(character.rowNo() - releaseRowNo) <= range
                    && Math.abs(character.colNo() - releaseColNo) <= range) {
                inRange.putIfAbsent(character.campaignCharacterId(), character.campaignCharacterId());
            }
        }
        return new ArrayList<>(inRange.values());
    }

    // ==================== 七、取值工具 ====================

    /**
     * 有限回合归一：`NULL` / `< 1` 按 1 读、上限 99（物品行 / 目标行没有「无限」口径；
     * 与 `T_ITEM_BUFF.duration_rounds` / `T_SKILL_BUFF.duration_rounds` 的注释一致）。
     */
    private static int finiteRounds(Integer rounds) {
        if (rounds == null || rounds < 1) {
            return 1;
        }
        return Math.min(rounds, 99);
    }

    /** 「某战役角色 × 某增减益」的去重键（只在本类内部用，不对外）。 */
    private record HangRow(String campaignCharacterId, String buffId) {
    }

    /** 持有物品行的候选（带行值回合数）。 */
    private record ItemHangRow(String campaignCharacterId, String buffId, Integer durationRounds) {
    }

    /** 一条技能 / 物品增减益行（只取挂载需要的三列）。 */
    private record BuffRow(String buffId, Integer durationRounds, String targetType) {
    }

    /** 一个地图格（`map_cell_id` + 坐标）。 */
    private record CellRef(String mapCellId, int rowNo, int colNo) {
    }

    /** 一个「在该图有位置」的在用角色（`campaign_character_id` + 坐标）。 */
    private record PositionedCharacter(String campaignCharacterId, int rowNo, int colNo) {
    }
}

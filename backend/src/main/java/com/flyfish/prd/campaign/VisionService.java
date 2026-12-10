package com.flyfish.prd.campaign;

import com.flyfish.prd.building.BuildingZoneLookup;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 角色视野的**唯一实现**（D167 / 契约 §140.2；业务规则 §84）。
 *
 * <p>三条必须成立的口径：
 * <ol>
 *   <li><b>观察者集合</b>：玩家视角 = 本战役在用的**全部玩家卡** ∪ 店家开了共享的 NPC / 固定物建筑；
 *       主持人（本战役店家）<b>不受限</b>（不计算、不画迷雾）。</li>
 *   <li><b>可见性判定顺序固定</b>：① 建筑分区（同处一个完好建筑 / 都在室外；入口格同时在内与外）
 *       → ② 固定物建筑遮挡（Bresenham 超覆盖视线，中间格落在遮挡格上则不可见）。</li>
 *   <li><b>可见集合 = 全部观察者可见格的并集</b>；已探索 = 持久化记忆 ∪ 本次可见。</li>
 * </ol>
 *
 * <p>为什么单独一个服务：{@code /board} 的 {@code vision} 块、探索记忆写入与未来的服务端裁剪
 * （契约 §140.6 预留的切换点）都读同一份判定。两份实现迟早改岔。
 */
@Service
public class VisionService {

    /** 缺省视野距离（契约 §140.1；用户口径「默认距离为 5」）。 */
    public static final int DEFAULT_VISION_RANGE = 5;

    /** 位置行「在图中」（字典 {@code POSITION_STATUS}）。 */
    private static final String POSITION_ON_MAP = "ON_MAP";

    /** 战役角色卡「在用」（字典 {@code CAMPAIGN_CHARACTER_STATUS}）。 */
    private static final String CAMPAIGN_CHARACTER_ACTIVE = "ACTIVE";

    private final JdbcTemplate jdbc;
    private final BuildingZoneLookup buildingZoneLookup;
    private final CampaignService campaignService;
    /**
     * （批次 159 / 契约 §149.3）战役镜像只读口：地图尺寸 / 章节号 / 格子（建筑分区）只读快照表，
     * 不回查 {@code T_MAP} / {@code T_CHAPTER}（业务规则 §90 R2）。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignMirrorReader mirror;

    public VisionService(JdbcTemplate jdbc, BuildingZoneLookup buildingZoneLookup,
                         CampaignService campaignService,
                         com.flyfish.prd.campaignsnapshot.CampaignMirrorReader mirror) {
        this.jdbc = jdbc;
        this.buildingZoneLookup = buildingZoneLookup;
        this.campaignService = campaignService;
        this.mirror = mirror;
    }

    /** 视野距离归一：空 / 非正数一律按 {@link #DEFAULT_VISION_RANGE}（契约 §140.1）。 */
    public static int rangeOf(Integer value) {
        return value == null || value <= 0 ? DEFAULT_VISION_RANGE : value;
    }

    /** 一个观察者：位置 + 视野距离。 */
    public record Observer(String campaignCharacterId, int rowNo, int colNo, int visionRange) {
    }

    /**
     * 整张图的视野结果（{@code /board} 的 {@code vision} 块由它拼）。
     *
     * @param fogPreview 本块是不是**店家的雾预览**（批次 161 / 契约 §151）：
     *                   主持人打开预览时按玩家口径算掩码，前端据此区分「真迷雾」与「预览迷雾」。
     */
    public record VisionResult(boolean enabled, int visionRange, List<MaskRow> visibleRows,
                               List<MaskRow> exploredRows, List<String> sharedCampaignCharacterIds,
                               boolean fogPreview) {
    }

    /** 一行位掩码：第 {@code c} 个字符对应 {@code colNo = c}，{@code '1'} = 命中。 */
    public record MaskRow(int rowNo, String mask) {
    }

    /** 一个格坐标。 */
    public record Cell(int rowNo, int colNo) {
    }

    // ==================== /board 的 vision 块 ====================

    /**
     * 组装 {@code /board} 的 {@code vision} 块。
     *
     * @param viewerIsHost 调用者是不是本战役店家（主持人看全图、不受限）
     */
    @Transactional(readOnly = true)
    public VisionResult boardVision(String campaignId, String mapId, Integer rowCount, Integer colCount,
                                    boolean viewerIsHost, boolean fogPreview) {
        // 批次 161 / 契约 §151：主持人打开「雾预览」时，按**玩家口径**算一遍给他看。
        // 这不是放宽权限（他还是店家、写口不变），只是让同一份判定换一个视角输出。
        boolean asHost = viewerIsHost && !fogPreview;
        if (asHost) {
            // 主持人不受限：enabled = false，前端不画迷雾。
            return new VisionResult(false, DEFAULT_VISION_RANGE, List.of(), List.of(), List.of(), false);
        }
        if (mapId == null || rowCount == null || colCount == null || rowCount <= 0 || colCount <= 0) {
            return new VisionResult(true, DEFAULT_VISION_RANGE, List.of(), List.of(), List.of(),
                    viewerIsHost);
        }
        List<Observer> observers = observers(campaignId, mapId);
        Set<Cell> visible = visibleCells(campaignId, mapId, rowCount, colCount, observers);
        Set<Cell> explored = new HashSet<>(exploredCells(campaignId, mapId));
        explored.addAll(visible);
        return new VisionResult(true, DEFAULT_VISION_RANGE, toMaskRows(visible, rowCount, colCount),
                toMaskRows(explored, rowCount, colCount), sharedCampaignCharacterIds(campaignId),
                viewerIsHost);
    }

    // ==================== 行动者阵营视野（批次 163 / 契约 §153）====================

    /**
     * 行动者所属阵营（批次 162 / 契约 §152.1；批次 163 从 BattleService 搬来成为唯一实现）。
     *
     * <p>玩家卡 → PLAYER，其余（NPC / 固定物建筑）→ NPC。
     * 搬过来的理由与 {@code isCellVisible} 一样：桌面预过滤与动作闸门必须用**同一份**阵营判定，
     * 两份实现迟早会改岔（改了闸门没改桌面 = 又回到「点了必然被拒」）。
     *
     * @param characterId 角色卡 id（T_CHARACTER.character_id），不是战役角色行 id
     */
    public Faction factionOf(String characterId) {
        String kind = jdbc.queryForObject(
                "select character_kind from public.t_character where character_id = ?",
                String.class, characterId);
        return CharacterKinds.PLAYER.equals(kind) ? Faction.PLAYER : Faction.NPC;
    }

    /**
     * 行动者阵营视野结果（批次 163 / 契约 §153）。
     *
     * <p>{@code enabled = false} 表示**没有可用的掩码**（没有行动者 / 没有地图），
     * 前端此时**不得**预过滤（与「判不了就不判」同一条纪律）。
     *
     * @param actorCampaignCharacterId 这份掩码是给哪个行动者算的（回显用）
     * @param faction                  PLAYER / NPC；enabled = false 时为 null
     */
    public record ActorVisionResult(String actorCampaignCharacterId, boolean enabled, String faction,
                                    int visionRange, List<MaskRow> visibleRows, List<MaskRow> exploredRows,
                                    List<TargetVisibility> targets) {
    }

    /**
     * 一个可交互目标对**行动者阵营**是否可见（批次 163 / 契约 §153）。
     *
     * <p>为什么必须逐目标给，不能只用一张掩码：**目标自己也是观察者**。
     * 批次 162 已经踩过一次（{@code isCellVisible} 的 exclude 参数）——不排除目标，
     * 任何角色都「看得见自己」，于是「看不见的目标不能交互」对同阵营目标永远放行。
     * 单张并集掩码里必然包含目标自己的格，前端拿它过滤等于没过滤。
     *
     * @param campaignCharacterId 目标的战役角色行 id
     * @param visible             除它自己以外的同阵营观察者里，有任何一个看得见它吗
     */
    public record TargetVisibility(String campaignCharacterId, boolean visible) {
    }

    /**
     * 桌面预过滤用的**行动者阵营视野**（批次 163 / 契约 §153）。
     *
     * <p>与 {@link #boardVision} 的分工：那个是「**看的人**能看见什么」（画迷雾，玩家口径 + 店家共享），
     * 这个是「**动的这个角色**能感知什么」（判动作，按阵营并集）。两者判定共用
     * {@link #visibleCells}，只有观察者集合不同——这正是批次 162 已经定下的两条口径。
     *
     * <p>为什么必须由后端给：店家视角 {@code boardVision} 的 {@code enabled = false}（他不画迷雾），
     * 前端手里就没有任何已探索掩码；而店家**代打 NPC** 同样要过 §152 的闸门。
     * 所以行动者掩码与「谁在看」无关，恒按行动者阵营算。
     */
    @Transactional(readOnly = true)
    public ActorVisionResult actorBoardVision(String campaignId, String mapId, Integer rowCount, Integer colCount,
                                              String actorCampaignCharacterId) {
        if (mapId == null || rowCount == null || colCount == null || rowCount <= 0 || colCount <= 0
                || actorCampaignCharacterId == null || actorCampaignCharacterId.isBlank()) {
            return new ActorVisionResult(actorCampaignCharacterId, false, null, DEFAULT_VISION_RANGE,
                    List.of(), List.of(), List.of());
        }
        String characterId = characterIdOfCampaignCharacter(campaignId, actorCampaignCharacterId);
        if (characterId == null) {
            // 行动者不是本战役在用卡（脏数据 / 已停用）：不给掩码，前端不预过滤。
            return new ActorVisionResult(actorCampaignCharacterId, false, null, DEFAULT_VISION_RANGE,
                    List.of(), List.of(), List.of());
        }
        Faction faction = factionOf(characterId);
        List<Observer> observers = observersOfFaction(campaignId, mapId, faction);
        Set<Cell> visible = visibleCells(campaignId, mapId, rowCount, colCount, observers);
        // 与 requireMovePathExplored 同口径：可走 = 探索记忆 ∪ 当前阵营视野。
        Set<Cell> explored = new HashSet<>(exploredCells(campaignId, mapId));
        explored.addAll(visible);
        return new ActorVisionResult(actorCampaignCharacterId, true, faction.name(), DEFAULT_VISION_RANGE,
                toMaskRows(visible, rowCount, colCount), toMaskRows(explored, rowCount, colCount),
                targetVisibilities(campaignId, mapId, rowCount, colCount, observers, actorCampaignCharacterId));
    }

    /**
     * 逐目标算「行动者阵营看不看得见它」（批次 163 / 契约 §153）。
     *
     * <p><b>必须排除目标自己</b>：它也是观察者，不排除就永远看得见（批次 162 已踩过）。
     * 实现上先按**单个观察者**算一遍可见集（每人只算一次），再对每个目标把「除它自己以外的
     * 同阵营观察者」并起来看是否命中它的格——不能拿整张并集掩码代替，那里面必然含目标自己的格。
     *
     * <p>行动者本人恒为 {@code visible = true}（对自身使用 / 施放恒合法，与后端同口径）。
     */
    private List<TargetVisibility> targetVisibilities(String campaignId, String mapId, int rowCount, int colCount,
                                                      List<Observer> observers, String actorCampaignCharacterId) {
        Map<String, Set<Cell>> visibleByObserver = new HashMap<>();
        for (Observer observer : observers) {
            visibleByObserver.put(observer.campaignCharacterId(),
                    visibleCells(campaignId, mapId, rowCount, colCount, List.of(observer)));
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select cc.campaign_character_id, p.row_no, p.col_no"
                        + " from public.t_campaign_character cc"
                        + " join public.t_character_position p on p.character_id = cc.character_id"
                        + "   and p.map_id = ? and p.status = ?"
                        + " where cc.campaign_id = ? and cc.status = ?",
                mapId, POSITION_ON_MAP, campaignId, CAMPAIGN_CHARACTER_ACTIVE);
        List<TargetVisibility> targets = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String targetId = stringOf(row.get("CAMPAIGN_CHARACTER_ID"));
            Cell cell = new Cell(numberOf(row.get("ROW_NO")), numberOf(row.get("COL_NO")));
            if (targetId != null && targetId.equals(actorCampaignCharacterId)) {
                targets.add(new TargetVisibility(targetId, true));   // 行动者对自己恒合法
                continue;
            }
            boolean seen = false;
            for (Map.Entry<String, Set<Cell>> entry : visibleByObserver.entrySet()) {
                if (entry.getKey().equals(targetId)) {
                    continue;   // 排除目标自己：它就是「永远看得见自己」的来源
                }
                if (entry.getValue().contains(cell)) {
                    seen = true;
                    break;
                }
            }
            targets.add(new TargetVisibility(targetId, seen));
        }
        return targets;
    }

    /** 战役角色行 id → 角色卡 id；不是本战役在用卡 → null。 */
    private String characterIdOfCampaignCharacter(String campaignId, String campaignCharacterId) {
        List<String> rows = jdbc.queryForList(
                "select character_id from public.t_campaign_character"
                        + " where campaign_id = ? and campaign_character_id = ? and status = ?",
                String.class, campaignId, campaignCharacterId, CAMPAIGN_CHARACTER_ACTIVE);
        return rows.isEmpty() ? null : rows.get(0);
    }

    // ==================== 探索记忆写入 ====================

    /**
     * 把本次可见格写进探索记忆（契约 §140.4）：<b>幂等</b>，只插入记忆里没有的格。
     *
     * @return {@code newlyExplored} = 本次新写入的格数；主持人调用返回 0 且不写库
     */
    @Transactional
    public VisionDtos.ExploreView explore(String campaignId, String mapId, String operatorId) {
        CampaignEntity campaign = campaignService.requireVisibleCampaign(campaignId, operatorId);   // 40411 / 40302
        if (mapId == null || mapId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "mapId 必填");
        }
        // （批次 159 / 契约 §149.3）：图必须在本战役的**镜像地图**里（实际图删了也照常可探索）。
        com.flyfish.prd.campaignsnapshot.CampaignMirrorReader.MapRef map = requireMapOfCampaign(campaignId, mapId);
        int rowCount = map.rowCount();
        int colCount = map.colCount();
        // 章节未推进到 → 40952（与 /board 的 ?chapterNo 同一道门）；章节号取镜像章节行。
        Integer chapterNo = map.chapterNo();
        int currentChapterNo = campaign.getCurrentChapterNo() == null ? 1 : campaign.getCurrentChapterNo();
        if (chapterNo != null && chapterNo > currentChapterNo) {
            throw new BizException(ErrorCode.CHAPTER_NOT_SWITCHABLE,
                    "第 " + chapterNo + " 章尚未推进到，不能探索其地图");
        }
        boolean host = campaign.getShopId().equals(operatorId);
        if (host) {
            // 主持人不受限：没有迷雾，也就没有「本次可见」可写。
            return new VisionDtos.ExploreView(0, exploredCells(campaignId, mapId).size());
        }
        Set<Cell> visible = visibleCells(campaignId, mapId, rowCount, colCount,
                observers(campaignId, mapId));
        Set<Cell> known = new HashSet<>(exploredCells(campaignId, mapId));
        List<Cell> missing = new ArrayList<>();
        for (Cell cell : visible) {
            if (!known.contains(cell)) {
                missing.add(cell);
            }
        }
        if (!missing.isEmpty()) {
            LocalDateTime now = LocalDateTime.now();
            jdbc.batchUpdate(
                    "insert into public.t_campaign_vision_explored"
                            + " (explored_id, campaign_id, map_id, row_no, col_no, explored_at)"
                            + " values (?, ?, ?, ?, ?, ?)",
                    missing, missing.size(), (ps, cell) -> {
                        ps.setString(1, com.flyfish.prd.user.UserService.newId());
                        ps.setString(2, campaignId);
                        ps.setString(3, mapId);
                        ps.setInt(4, cell.rowNo());
                        ps.setInt(5, cell.colNo());
                        ps.setObject(6, now);
                    });
        }
        return new VisionDtos.ExploreView(missing.size(), known.size() + missing.size());
    }

    // ==================== 探索记忆删除 ====================

    /**
     * 删除**一张地图**上的全部探索记忆（批次 158：删除地图的级联清理）。
     *
     * <p>为什么放在这个服务里：`T_CAMPAIGN_VISION_EXPLORED` 没有实体 / 仓储（读、写两条路径
     * 本来就是这里的裸 SQL），表知识的唯一出口就在本类；地图模块只调用，不另写一份 SQL。
     *
     * <p>只按 `map_id` 删：记忆按「战役 × 地图 × 格」存（D167），图被删掉之后这些格已无意义；
     * 同一战役其它地图的记忆不受影响。
     *
     * @return 删除的行数（删除地图的调用方不关心这个数，返回它是为了让测试 / 排查能直接对账）
     */
    @Transactional
    public int deleteExploredOfMap(String mapId) {
        return jdbc.update("delete from public.t_campaign_vision_explored where map_id = ?", mapId);
    }

    // ==================== 共享开关 ====================

    /**
     * 店家开 / 关某个 NPC 的视野共享（契约 §140.4）。
     *
     * <p>判序与 {@code FixedBuildingService} 的店家写口同形：战役可见 → 本战役店家 → 行属于本战役
     * → 目标是 NPC / 固定物建筑 → 战役非终态。
     */
    @Transactional
    public void shareVision(String campaignId, String campaignCharacterId, String operatorId, boolean shared) {
        CampaignEntity campaign = campaignService.requireVisibleCampaign(campaignId, operatorId);   // 40411
        if (!campaign.getShopId().equals(operatorId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能改自己开的战役的视野共享");               // 40302
        }
        List<String> kinds = jdbc.queryForList(
                "select c.character_kind from public.t_campaign_character cc"
                        + " join public.t_character c on c.character_id = cc.character_id"
                        + " where cc.campaign_id = ? and cc.campaign_character_id = ?",
                String.class, campaignId, campaignCharacterId);
        if (kinds.isEmpty()) {
            throw new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);                          // 40414
        }
        if (!CharacterKinds.isNpcLine(kinds.get(0))) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "玩家卡的视野不参与共享：只能对 NPC 与固定物建筑开共享");                        // 40000
        }
        if (CampaignStatuses.isTerminal(campaign.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已经是 " + campaign.getStatus() + "，不能改视野共享");                      // 40902
        }
        jdbc.update("update public.t_campaign_character set vision_shared_to_players = ?, updated_at = ?"
                        + " where campaign_id = ? and campaign_character_id = ?",
                shared ? 1 : 0, LocalDateTime.now(), campaignId, campaignCharacterId);
    }

    // ==================== 观察者 ====================

    /** 本战役在图上的观察者（玩家卡全部 + 已开共享的 NPC / 固定物建筑）。 */
    public List<Observer> observers(String campaignId, String mapId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select cc.campaign_character_id, p.row_no, p.col_no, c.character_kind,"
                        + " c.vision_range as actual_range, s.vision_range as mirror_range,"
                        + " cc.vision_shared_to_players"
                        + " from public.t_campaign_character cc"
                        + " join public.t_character c on c.character_id = cc.character_id"
                        + " join public.t_character_position p on p.character_id = cc.character_id"
                        + "   and p.map_id = ? and p.status = ?"
                        + " left join public.t_campaign_character_snapshot s"
                        + "   on s.campaign_character_id = cc.campaign_character_id"
                        + " where cc.campaign_id = ? and cc.status = ?",
                mapId, POSITION_ON_MAP, campaignId, CAMPAIGN_CHARACTER_ACTIVE);
        List<Observer> observers = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String kind = stringOf(row.get("CHARACTER_KIND"));
            boolean player = CharacterKinds.PLAYER.equals(kind);
            boolean shared = numberOf(row.get("VISION_SHARED_TO_PLAYERS")) == 1;
            if (!player && !shared) {
                continue;
            }
            // 玩家卡读实际卡、NPC / 固定物建筑读镜像副本（照 D95 镜像原则）；缺镜像时回退实际卡。
            Object range = row.get("MIRROR_RANGE") != null ? row.get("MIRROR_RANGE") : row.get("ACTUAL_RANGE");
            observers.add(new Observer(stringOf(row.get("CAMPAIGN_CHARACTER_ID")),
                    numberOf(row.get("ROW_NO")), numberOf(row.get("COL_NO")),
                    rangeOf(range instanceof Number n ? n.intValue() : null)));
        }
        return observers;
    }

    /**
     * 阵营（批次 162 / 契约 §152）：**按行动的角色**取视野，不按操作者取。
     *
     * <p>用户 2026-12-10 口径：「店家用全体NPC视野，玩家用全体玩家视野」。
     * 所以视野来源只看**这个角色属于哪一阵营**，与是谁在点按钮无关。
     */
    public enum Faction {
        /** 玩家角色：取本战役**全部玩家卡**的视野并集。 */
        PLAYER,
        /** NPC / 固定物建筑：取本战役**全部 NPC 线角色**的视野并集。 */
        NPC
    }

    /**
     * 按**阵营**取观察者集合（批次 162 / 契约 §152.1）：同一阵营全部角色的视野并集。
     *
     * <p>与 {@link #observers} 的区别：那个是「玩家视角能看到什么」（玩家卡 + 店家共享的 NPC），
     * 用于画桌面迷雾；这个是「这个角色能不能感知到那个格」，用于动作校验。
     * 两者的**判定规则**（切比雪夫距离 / 建筑分区 / 遮挡）共用 {@link #visibleCells}，不另写一份。
     */
    public List<Observer> observersOfFaction(String campaignId, String mapId, Faction faction) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select cc.campaign_character_id, p.row_no, p.col_no, c.character_kind,"
                        + " c.vision_range as actual_range, s.vision_range as mirror_range"
                        + " from public.t_campaign_character cc"
                        + " join public.t_character c on c.character_id = cc.character_id"
                        + " join public.t_character_position p on p.character_id = cc.character_id"
                        + "   and p.map_id = ? and p.status = ?"
                        + " left join public.t_campaign_character_snapshot s"
                        + "   on s.campaign_character_id = cc.campaign_character_id"
                        + " where cc.campaign_id = ? and cc.status = ?",
                mapId, POSITION_ON_MAP, campaignId, CAMPAIGN_CHARACTER_ACTIVE);
        List<Observer> observers = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String kind = stringOf(row.get("CHARACTER_KIND"));
            boolean player = CharacterKinds.PLAYER.equals(kind);
            if (faction == Faction.PLAYER ? !player : player) {
                continue;
            }
            Object range = row.get("MIRROR_RANGE") != null ? row.get("MIRROR_RANGE") : row.get("ACTUAL_RANGE");
            observers.add(new Observer(stringOf(row.get("CAMPAIGN_CHARACTER_ID")),
                    numberOf(row.get("ROW_NO")), numberOf(row.get("COL_NO")),
                    rangeOf(range instanceof Number n ? n.intValue() : null)));
        }
        return observers;
    }

    /**
     * 一个格是否在某阵营的**当前视野**内（批次 162 / 契约 §152）。
     *
     * <p>判定完全复用 {@link #visibleCells}（切比雪夫距离 + 建筑分区 + Bresenham 遮挡），
     * 不另写一份——两份实现迟早会改岔。
     *
     * <p>地图尺寸从**镜像地图**读（批次 159 / 契约 §149.3）：实际图删了也照常判。
     *
     * @return 该格是否可见；地图不存在 / 尺寸非法时返回 {@code true}（判不了就不拦，
     *         与既有「任一方没有位置行时不判」同一纪律）
     */
    @Transactional(readOnly = true)
    public boolean isCellVisible(String campaignId, String mapId, Faction faction, int rowNo, int colNo) {
        return isCellVisible(campaignId, mapId, faction, rowNo, colNo, null);
    }

    /**
     * 同上，但**排除一个观察者**（批次 162 / 契约 §152.1）。
     *
     * <p>为什么要排除：判「目标在不在视野里」时，**目标自己就是一个观察者**——
     * 不排除的话，任何角色都能「看见自己」，于是「看不见的对象不能交互」这条闸门
     * 对同阵营角色永远形同虚设（实测：NPC 打 6 格外的 NPC 直接放行）。
     * 判目标可见性时传目标自己的战役角色卡 id，语义才成立。
     */
    @Transactional(readOnly = true)
    public boolean isCellVisible(String campaignId, String mapId, Faction faction, int rowNo, int colNo,
                                 String excludeCampaignCharacterId) {
        if (mapId == null) {
            return true;
        }
        com.flyfish.prd.campaignsnapshot.CampaignMirrorReader.MapRef map = mirror.mapOfSourceMap(campaignId, mapId);
        if (map == null || map.rowCount() <= 0 || map.colCount() <= 0) {
            return true;
        }
        if (rowNo < 0 || colNo < 0 || rowNo >= map.rowCount() || colNo >= map.colCount()) {
            return false;
        }
        List<Observer> observers = observersOfFaction(campaignId, mapId, faction);
        if (excludeCampaignCharacterId != null) {
            observers = observers.stream()
                    .filter(observer -> !excludeCampaignCharacterId.equals(observer.campaignCharacterId()))
                    .toList();
        }
        if (observers.isEmpty()) {
            return false;
        }
        Set<Cell> visible = visibleCells(campaignId, mapId, map.rowCount(), map.colCount(), observers);
        return visible.contains(new Cell(rowNo, colNo));
    }

    /** 店家已开共享的战役角色卡（给主持区面板回显；主持人视角的 {@code vision} 块用）。 */
    public List<String> sharedCampaignCharacterIds(String campaignId) {
        return jdbc.queryForList(
                "select campaign_character_id from public.t_campaign_character"
                        + " where campaign_id = ? and status = ? and vision_shared_to_players = 1"
                        + " order by created_at, campaign_character_id",
                String.class, campaignId, CAMPAIGN_CHARACTER_ACTIVE);
    }

    // ==================== 可见性判定 ====================

    /** 全部观察者可见格的并集。 */
    public Set<Cell> visibleCells(String campaignId, String mapId, int rowCount, int colCount,
                                  List<Observer> observers) {
        Set<Cell> blockers = blockerCells(mapId);
        Map<Cell, BuildingZoneLookup.Zone> zones = new HashMap<>();
        Set<Cell> visible = new LinkedHashSet<>();
        for (Observer observer : observers) {
            BuildingZoneLookup.Zone observerZone =
                    zoneOf(campaignId, mapId, observer.rowNo(), observer.colNo(), zones);
            for (int row = Math.max(0, observer.rowNo() - observer.visionRange());
                 row <= Math.min(rowCount - 1, observer.rowNo() + observer.visionRange()); row++) {
                for (int col = Math.max(0, observer.colNo() - observer.visionRange());
                     col <= Math.min(colCount - 1, observer.colNo() + observer.visionRange()); col++) {
                    Cell target = new Cell(row, col);
                    if (visible.contains(target)) {
                        continue;
                    }
                    if (Math.max(Math.abs(row - observer.rowNo()), Math.abs(col - observer.colNo()))
                            > observer.visionRange()) {
                        continue;
                    }
                    if (!sameZone(observerZone, zoneOf(campaignId, mapId, row, col, zones))) {
                        continue;   // R3：建筑内外互不可见（入口格同时在内与外）
                    }
                    if (!lineOfSightClear(observer, target, blockers)) {
                        continue;   // R4：固定物建筑遮挡后方视线
                    }
                    visible.add(target);
                }
            }
        }
        return visible;
    }

    /**
     * 遮挡格 = 本图上 {@code ON_MAP} 的固定物建筑所在格，且<b>生效生命值 &gt; 0</b>。
     * 生命归 0（不可战斗、格可通行）后不再遮挡（契约 §140.2 R4）。
     */
    private Set<Cell> blockerCells(String mapId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select p.row_no, p.col_no, c.character_id, s.health as mirror_health,"
                        + " c.health_point as actual_health"
                        + " from public.t_character_position p"
                        + " join public.t_character c on c.character_id = p.character_id"
                        + " left join public.t_campaign_character_snapshot s"
                        + "   on s.source_character_id = c.character_id"
                        + " where p.map_id = ? and p.status = ? and c.character_kind = ?",
                mapId, POSITION_ON_MAP, CharacterKinds.FIXED_BUILDING);
        Set<Cell> blockers = new HashSet<>();
        for (Map<String, Object> row : rows) {
            Object health = row.get("MIRROR_HEALTH") != null ? row.get("MIRROR_HEALTH") : row.get("ACTUAL_HEALTH");
            if (numberOf(health) > 0) {
                blockers.add(new Cell(numberOf(row.get("ROW_NO")), numberOf(row.get("COL_NO"))));
            }
        }
        return blockers;
    }

    private BuildingZoneLookup.Zone zoneOf(String campaignId, String mapId, int rowNo, int colNo,
                                           Map<Cell, BuildingZoneLookup.Zone> cache) {
        Cell key = new Cell(rowNo, colNo);
        return cache.computeIfAbsent(key,
                cell -> buildingZoneLookup.zoneAt(campaignId, mapId, cell.rowNo(), cell.colNo()));
    }

    /**
     * 两个格是否同处一个分区（契约 §140.2 R3）。
     *
     * <p>入口格**同时在内与外**：它与同建筑内的格互通，也与室外的格互通。
     * 所以判定不是「分区相等」，而是「两侧各自能触达同一个分区」：
     * 都在室外 → 互通；同属一栋建筑 → 互通；一方在入口格 → 与两侧都互通。
     */
    private static boolean sameZone(BuildingZoneLookup.Zone a, BuildingZoneLookup.Zone b) {
        if (a == null && b == null) {
            return true;                 // 都在室外
        }
        if (a == null) {
            return b.entrance();         // 室外 ↔ 入口格
        }
        if (b == null) {
            return a.entrance();
        }
        if (a.mapBuildingId().equals(b.mapBuildingId())) {
            return true;                 // 同处一个建筑（入口格也算在内）
        }
        return a.entrance() || b.entrance();
    }

    /**
     * Bresenham 超覆盖视线：起点格与终点格之间（<b>不含两端</b>）没有遮挡格才算可见。
     * 遮挡物<b>自身格可见</b>（它是终点，不参与中间格判定）；斜向同样遮挡（含对角步）。
     */
    private static boolean lineOfSightClear(Observer observer, Cell target, Set<Cell> blockers) {
        if (blockers.isEmpty()) {
            return true;
        }
        List<Cell> line = superCover(observer.rowNo(), observer.colNo(), target.rowNo(), target.colNo());
        for (int i = 1; i < line.size() - 1; i++) {
            if (blockers.contains(line.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** Bresenham 超覆盖直线（supercover）：返回线段穿过的所有格（含对角步），首尾是起点与终点。 */
    static List<Cell> superCover(int row0, int col0, int row1, int col1) {
        List<Cell> points = new ArrayList<>();
        int deltaRow = row1 - row0;
        int deltaCol = col1 - col0;
        int rowSteps = Math.abs(deltaRow);
        int colSteps = Math.abs(deltaCol);
        int rowStep = Integer.signum(deltaRow);
        int colStep = Integer.signum(deltaCol);
        int row = row0;
        int col = col0;
        points.add(new Cell(row, col));
        int rowStepped = 0;
        int colStepped = 0;
        while (rowStepped < rowSteps || colStepped < colSteps) {
            long decision = (1L + 2L * rowStepped) * colSteps - (1L + 2L * colStepped) * rowSteps;
            if (decision == 0) {
                row += rowStep;
                col += colStep;
                rowStepped++;
                colStepped++;
            } else if (decision < 0) {
                row += rowStep;
                rowStepped++;
            } else {
                col += colStep;
                colStepped++;
            }
            points.add(new Cell(row, col));
        }
        return points;
    }

    // ==================== 探索记忆读取 ====================

    /** 本战役 × 本图的已探索记忆格。 */
    public List<Cell> exploredCells(String campaignId, String mapId) {
        return jdbc.query(
                "select row_no, col_no from public.t_campaign_vision_explored"
                        + " where campaign_id = ? and map_id = ?",
                (rs, i) -> new Cell(rs.getInt("row_no"), rs.getInt("col_no")),
                campaignId, mapId);
    }

    // ==================== 工具 ====================

    /** 格集合 → 按行位掩码（只列有命中格的行；体积纪律见契约 §140.3）。 */
    static List<MaskRow> toMaskRows(Set<Cell> cells, int rowCount, int colCount) {
        char[][] masks = new char[rowCount][];
        for (Cell cell : cells) {
            if (cell.rowNo() < 0 || cell.rowNo() >= rowCount || cell.colNo() < 0 || cell.colNo() >= colCount) {
                continue;
            }
            if (masks[cell.rowNo()] == null) {
                masks[cell.rowNo()] = new char[colCount];
                java.util.Arrays.fill(masks[cell.rowNo()], '0');
            }
            masks[cell.rowNo()][cell.colNo()] = '1';
        }
        List<MaskRow> rows = new ArrayList<>();
        for (int row = 0; row < rowCount; row++) {
            if (masks[row] != null) {
                rows.add(new MaskRow(row, new String(masks[row])));
            }
        }
        return rows;
    }

    /**
     * 目标图必须属于**本战役的镜像地图**（与 {@code FixedBuildingService} 同一口径）。
     *
     * <p>（批次 159 / 契约 §149.3）只读 {@code T_CAMPAIGN_MAP_SNAPSHOT}：实际地图被删除后镜像仍在，
     * 战役里的视野 / 探索照常可用。
     */
    private com.flyfish.prd.campaignsnapshot.CampaignMirrorReader.MapRef requireMapOfCampaign(
            String campaignId, String mapId) {
        com.flyfish.prd.campaignsnapshot.CampaignMirrorReader.MapRef map =
                mirror.mapOfSourceMap(campaignId, mapId);
        if (map == null) {
            throw new BizException(ErrorCode.MAP_NOT_FOUND, "这张图不在本战役所挂剧本里");
        }
        return map;
    }

    private static String stringOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static int numberOf(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }
}

package com.flyfish.prd.dialogue;

import com.flyfish.prd.building.BuildingZoneLookup;
import com.flyfish.prd.campaign.CampaignCharacterNames;
import com.flyfish.prd.campaign.CampaignVisibilityGuard;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.common.SearchKeywords;
import com.flyfish.prd.fixedbuilding.FixedBuildingSupport;
import com.flyfish.prd.user.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 战役对话记录（D150 / 批次 146）：说出的话落成「一句 + 若干听者」两行。
 *
 * <h2>为什么要独立成服务</h2>
 *
 * 行动流水（{@code T_CAMPAIGN_ACTION}）只记「谁在第几回合说过什么」，答不了
 * 「这句话被谁听见了」。而「听见」不是一件可以用一个距离公式算完的事——
 * 它同时受<b>邻格</b>与<b>建筑</b>两条约束（见 {@link #hearersOf}）。
 * 把这套判断收在这一个类里、只写一份，是为了让「谁能听见」永远只有一个答案：
 * 写记录与将来的推送 / 提示都从这里取，不会各算各的。
 *
 * <h2>三条已经拍板的口径（用户 2026-12-02，不得改动）</h2>
 *
 * <ol>
 *   <li><b>对话对象最多一个</b>，不指定 = 自言自语（{@code listener_campaign_character_id} 为空）；</li>
 *   <li><b>听觉 = 8 邻格（切比雪夫 ≤ 1）且受建筑影响</b>：说话者与听者必须同处一个建筑，
 *       或<b>都在室外</b>；隔建筑墙听不见；<b>站在建筑入口格</b>的人视为同时在建筑内与室外，
 *       可与两侧互通；</li>
 *   <li>AI 托管的 SAY 走<b>同一通道</b>并入对话记录（所以这里不需要任何 AI 分支——
 *       AI 决策最终也走 {@code BattleService#executeCampaignAction}）；
 *       {@code NARRATE} 旁白<b>不并入</b>（它不是对话）。</li>
 * </ol>
 *
 * <h2>依赖方向</h2>
 *
 * 只依赖三条通用口子：可见性（{@code CampaignVisibilityGuard}）、建筑落位
 * （{@code BuildingZoneLookup}）、角色名（{@code CampaignCharacterNames}），
 * 以及 {@code FixedBuildingSupport} 的「这张卡是不是固定物建筑」。
 * <b>不依赖 {@code BattleService}</b>（它是调用方，反向注入会成环）。
 */
@Service
public class CampaignDialogueService {

    /** 列表上限（一次最多回这么多行，防止无过滤的历史把响应撑爆）。 */
    private static final int MAX_ROWS = 1000;

    /** 字典 {@code CAMPAIGN_CHARACTER_STATUS} 的「在用」。 */
    private static final String CAMPAIGN_CHARACTER_ACTIVE = "ACTIVE";

    /** 字典 {@code POSITION_STATUS} 的「在图中」。 */
    private static final String POSITION_ON_MAP = "ON_MAP";

    private final CampaignDialogueRepository dialogueRepository;
    private final CampaignDialogueHeardRepository heardRepository;
    private final CampaignVisibilityGuard visibilityGuard;
    private final CampaignCharacterNames characterNames;
    private final BuildingZoneLookup buildingZoneLookup;
    private final FixedBuildingSupport fixedBuildingSupport;
    private final JdbcTemplate jdbc;
    private final CampaignDialogueAccess dialogueAccess;

    public CampaignDialogueService(CampaignDialogueRepository dialogueRepository,
                                   CampaignDialogueHeardRepository heardRepository,
                                   CampaignVisibilityGuard visibilityGuard,
                                   CampaignCharacterNames characterNames,
                                   BuildingZoneLookup buildingZoneLookup,
                                   FixedBuildingSupport fixedBuildingSupport,
                                   JdbcTemplate jdbc,
                                   CampaignDialogueAccess dialogueAccess) {
        this.dialogueRepository = dialogueRepository;
        this.heardRepository = heardRepository;
        this.visibilityGuard = visibilityGuard;
        this.characterNames = characterNames;
        this.buildingZoneLookup = buildingZoneLookup;
        this.fixedBuildingSupport = fixedBuildingSupport;
        this.jdbc = jdbc;
        this.dialogueAccess = dialogueAccess;
    }

    // ==================== 写：一句 SAY ====================

    /**
     * 记一句对话：写 1 行 {@code T_CAMPAIGN_DIALOGUE} + 逐听者 1 行
     * {@code T_CAMPAIGN_DIALOGUE_HEARD}，{@code heard_count} = 写出的收听行数。
     *
     * <p>由 {@code BattleService} 在两个 SAY 入口（战斗内 {@code say()} / 战役层
     * {@code campaignSay()}）的 <b>{@code actionRepository.save(action)} 之后</b>调用——
     * 必须在行动落库之后：本行要引用 {@code action_id}，而且「行动成功」才是「说出来了」
     * （被校验挡掉的 SAY 不该留一句对话）。同一事务：任何一步失败整笔回滚，
     * 不会出现「有对话没有行动」或「有听者没有对话」。
     *
     * <p><b>幂等</b>：同一 {@code actionId} 已经有对话行时直接返回，不重复写——
     * 重试 / 对账重放不会让一句话说两遍。
     *
     * @param listenerCampaignCharacterId 对话对象；{@code null} = 自言自语
     * @param mapId                       这句发生在哪张图（无战斗动作取
     *                                    {@code CampaignActionContext#mapId()}）；
     *                                    为空则算不出听者，只记本行
     */
    @Transactional
    public void recordSay(String campaignId, Integer roundNo, String actionId,
                          String speakerCampaignCharacterId, String listenerCampaignCharacterId,
                          String sayText, String mapId) {
        if (campaignId == null || actionId == null || speakerCampaignCharacterId == null) {
            return;     // 数据不完整不写：这里只做记录，不承担校验（校验在 action 入口已做完）
        }
        if (!dialogueRepository.findByCampaignIdAndActionId(campaignId, actionId).isEmpty()) {
            return;     // 幂等：这一条 SAY 已经记过
        }

        LocalDateTime now = LocalDateTime.now();
        CampaignDialogueEntity dialogue = CampaignDialogueEntity.create(
                UserService.newId(), campaignId, roundNo, actionId, speakerCampaignCharacterId,
                blankToNull(listenerCampaignCharacterId), sayText, now);
        dialogueRepository.save(dialogue);

        // 听者集合：本图同处一个建筑 / 都在室外、切比雪夫 ≤ 1、排除自己与固定物建筑
        List<String> hearers = hearersOf(campaignId, mapId, speakerCampaignCharacterId);
        for (String hearerId : hearers) {
            heardRepository.save(CampaignDialogueHeardEntity.create(
                    UserService.newId(), campaignId, dialogue.getDialogueId(), roundNo, hearerId, now));
        }
        // 冗余列 = 明细的条数（明细才是真源；这一列只是它的缓存）
        dialogue.setHeardCount(hearers.size());
        dialogue.setUpdatedAt(now);
        dialogueRepository.save(dialogue);
    }

    /**
     * <b>听者集合的唯一实现</b>。每一条判据都对应一个已经拍板的规则，逐条说明由来：
     *
     * <ol>
     *   <li><b>候选</b> = 本战役 {@code status = ACTIVE} 的战役角色卡。
     *       已停用的卡不参与任何战役内的事情（§18），当然也听不见；</li>
     *   <li><b>排除固定物建筑</b>（{@link FixedBuildingSupport#isFixedBuildingCampaignCharacter}）：
     *       它是建筑本身，不是"人"，没有耳朵（契约 §132 同一口径：不参与行动、不可被对话）；</li>
     *   <li><b>说话者必须在本图有 ON_MAP 位置</b>，否则整句不记收听——
     *       连说话者在哪都不知道，任何"距离"都是编的（与 {@code requireActorOnMap}
     *       的「判不了不判」相反方向：这里判不了就<b>什么都不记</b>，宁可漏记也不错记）；</li>
     *   <li><b>听者也必须在本图有 ON_MAP 位置</b>：人在别的图上，物理距离没有意义；</li>
     *   <li><b>切比雪夫距离 ≤ 1</b>（8 邻，含对角；同格距离 0 也算）：一条已经用惯的判据
     *       （契约 §60.1 / 业务规则 §21.1 第 4 条），对话与移动 / 交互共用同一套"邻格"；</li>
     *   <li><b>≠ 说话者本人</b>：自己说的话不回灌进"我听到了什么"；</li>
     *   <li><b>听觉的建筑规则</b>（用户 2026-12-02 口径②）：
     *       <ul>
     *         <li>{@code zs} / {@code zl} = 说话者 / 听者所在格的<b>完好落位</b>（可空）；</li>
     *         <li>{@code sameBuilding} = 两者都非空且是同一 {@code map_building_id}
     *             —— 同一栋楼里隔房间也听得见，这是"同处一个建筑"的直译；</li>
     *         <li>{@code outdoorBoth} = 两者都在室外（{@code zs} 为空，或站的是<b>入口格</b>）
     *             且同条件适用于 {zl} —— <b>入口格视为同时在建筑内与室外</b>，
     *             所以站在门口的人可以和楼里的人说话、也可以和街上的人说话；</li>
     *         <li>{@code 通过 = sameBuilding 或 outdoorBoth}——两条都不满足即"隔了一道建筑墙"，
     *             听不见（哪怕物理上是邻格）。</li>
     *       </ul>
     *   </li>
     * </ol>
     *
     * <p><b>为什么固定物建筑的排除放在最后</b>：它是唯一一次按卡逐条的查询（
     * {@code isFixedBuildingCampaignCharacter} 是既有实现，不在这里复制它的 SQL）。
     * 前面的邻格 / 建筑筛完，候选最多 8 个（9 格减自己），所以这一步最多 8 次查询；
     * 放在前面就要对全战役的卡各查一次（同样的集合，代价大一个数量级）。
     */
    private List<String> hearersOf(String campaignId, String mapId, String speakerCampaignCharacterId) {
        if (mapId == null || mapId.isBlank() || speakerCampaignCharacterId == null) {
            return List.of();
        }
        // 判据 3：说话者必须在本图有 ON_MAP 位置；没有 → 整句不记收听（判不了就不臆造距离）
        List<Position2D> speakerRows = jdbc.query(
                "select p.row_no, p.col_no"
                        + " from public.t_campaign_character cc"
                        + " join public.t_character_position p on p.character_id = cc.character_id"
                        + " where cc.campaign_character_id = ? and p.map_id = ? and p.status = ?",
                (rs, i) -> new Position2D(rs.getInt("row_no"), rs.getInt("col_no")),
                speakerCampaignCharacterId, mapId, POSITION_ON_MAP);
        if (speakerRows.isEmpty()) {
            return List.of();
        }
        Position2D speakerPos = speakerRows.get(0);

        // 候选：本战役在用的卡 + 本图 ON_MAP + 切比雪夫 ≤ 1（SQL 只做能做的粗筛，
        // 建筑与固定物建筑两条留给下面，因为前者要逐格查、后者是既有实现的逐条查询）
        List<HearerCandidate> candidates = jdbc.query(
                "select cc.campaign_character_id, cc.character_id, p.row_no, p.col_no"
                        + " from public.t_campaign_character cc"
                        + " join public.t_character_position p on p.character_id = cc.character_id"
                        + " where cc.campaign_id = ? and cc.status = ?"
                        + "   and p.map_id = ? and p.status = ?"
                        + "   and p.row_no between ? and ? and p.col_no between ? and ?",
                (rs, i) -> new HearerCandidate(rs.getString("campaign_character_id"),
                        rs.getString("character_id"), rs.getInt("row_no"), rs.getInt("col_no")),
                campaignId, CAMPAIGN_CHARACTER_ACTIVE, mapId, POSITION_ON_MAP,
                speakerPos.rowNo() - 1, speakerPos.rowNo() + 1,
                speakerPos.colNo() - 1, speakerPos.colNo() + 1);

        BuildingZoneLookup.Zone speakerZone =
                buildingZoneLookup.zoneAt(campaignId, mapId, speakerPos.rowNo(), speakerPos.colNo());
        Set<String> hearers = new LinkedHashSet<>();
        for (HearerCandidate candidate : candidates) {
            // 判据 6：自己说的话不回灌（按**战役角色卡**比，不是 character_id：
            // 同一张卡在自己战役里是另一行）
            if (speakerCampaignCharacterId.equals(candidate.campaignCharacterId())) {
                continue;
            }
            // 判据 4：听者本图无位置（清单元数据缺行）→ 跳过
            if (candidate.characterId() == null) {
                continue;
            }
            // SQL 已经限定在同图，但同一 character 可能有多条位置行（脏数据），再判一次距离
            if (chebyshev(speakerPos.rowNo(), speakerPos.colNo(),
                    candidate.rowNo(), candidate.colNo()) > 1) {
                continue;
            }
            // 判据 7：听觉的建筑规则（用户 2026-12-02 口径②）
            BuildingZoneLookup.Zone hearerZone =
                    buildingZoneLookup.zoneAt(campaignId, mapId, candidate.rowNo(), candidate.colNo());
            if (!audibleAcrossBuildings(speakerZone, hearerZone)) {
                continue;
            }
            // 判据 2：固定物建筑不是"人"
            if (fixedBuildingSupport.isFixedBuildingCampaignCharacter(candidate.campaignCharacterId())) {
                continue;
            }
            hearers.add(candidate.campaignCharacterId());
        }
        return new ArrayList<>(hearers);
    }

    /**
     * 听觉的建筑规则：<b>同一栋楼</b>，或<b>两边都在室外（入口格两边算）</b>。
     *
     * <p>抽成静态方法是为了让"什么算隔墙"只有一处定义——判断只有两条，
     * 但它是本批最容易被改错的口径（入口格那条尤其反直觉）。
     */
    private static boolean audibleAcrossBuildings(BuildingZoneLookup.Zone speakerZone,
                                                  BuildingZoneLookup.Zone hearerZone) {
        boolean sameBuilding = speakerZone != null && hearerZone != null
                && speakerZone.mapBuildingId().equals(hearerZone.mapBuildingId());
        // 入口格 = 同时在建筑内与室外，所以它对"室外"这一侧也是开放的
        boolean speakerOutdoor = speakerZone == null || speakerZone.entrance();
        boolean hearerOutdoor = hearerZone == null || hearerZone.entrance();
        return sameBuilding || (speakerOutdoor && hearerOutdoor);
    }

    private static int chebyshev(int fromRow, int fromCol, int toRow, int toCol) {
        return Math.max(Math.abs(toRow - fromRow), Math.abs(toCol - fromCol));
    }

    // ==================== 读：对话列表 ====================

    /**
     * 对话列表（{@code GET /api/campaigns/{campaignId}/dialogues}）：
     * 按 {@code created_at} 升序，最多 {@value #MAX_ROWS} 行。
     *
     * <p>可见性走 {@code CampaignVisibilityGuard}——与行动流水<b>同一份</b>判定
     * （{@code 40302} / {@code 40411}），不在这里另写一段 {@code shop_id} 比较。
     *
     * <p>过滤（都可选，与行动流水端点的 {@code roundNo} 叠加）：
     * <ul>
     *   <li>{@code roundNo}：{@code < 1} → {@code 40000}（回合号从 1 起，0 不是"全部"而是错值）；</li>
     *   <li>{@code characterId}：<b>说话者或对话对象任一匹配</b>（"与我有关的对话"）——
     *       刻意不按收听明细筛：那会把"我旁听到的别人的对话"也算成我的对话，
     *       而 {@code T_CAMPAIGN_DIALOGUE_HEARD} 回答的是另一个问题（"这句被谁听见了"）；</li>
     *   <li>{@code keyword}：trim 后 ≤ 200 字（超出 {@code 40000}），
     *       大小写不敏感地匹配 {@code say_text} 与角色名（前端"搜一个人说过的话"）。</li>
     * </ul>
     */
    @Transactional(readOnly = true)
    public List<CampaignDialogueDtos.CampaignDialogueView> list(String campaignId, String viewerId,
                                                                Integer roundNo, String characterId,
                                                                String keyword) {
        visibilityGuard.requireReadable(campaignId, viewerId, "只能看自己开的战役下的对话");   // 40302 / 40411
        if (roundNo != null && roundNo < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "roundNo 必须 ≥ 1，收到 " + roundNo);   // 40000
        }
        String like = SearchKeywords.likeOrNull(keyword);      // 40000（超长）
        String viewerCharacterId = blankToNull(characterId);
        // 2026-12-23（用户口径）：操作者只能查询自己名下角色「说出或收到」的对话。
        // 名下角色按 T_CHARACTER.user_id 判定；没有任何名下角色 → 空列表（权限错误仍按上面的可见性先判）。
        Set<String> owned = dialogueAccess.ownedCampaignCharacterIds(campaignId, viewerId);
        if (owned.isEmpty()) {
            return List.of();
        }
        if (viewerCharacterId != null && !owned.contains(viewerCharacterId)) {
            // 指定了别人名下的角色：不承认它属于操作者，直接空列表（不泄露该角色是否收到过对话）。
            return List.of();
        }

        StringBuilder sql = new StringBuilder(
                "select d.dialogue_id, d.campaign_id, d.round_no, d.action_id,"
                        + " d.speaker_campaign_character_id, d.listener_campaign_character_id,"
                        + " d.say_text, d.heard_count, d.created_at"
                        + " from public.t_campaign_dialogue d where d.campaign_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(campaignId);
        // 只留「名下角色参与」的对话：说话者 / 对话对象 / 收听明细里的任一角色属于操作者。
        String ownedPlaceholders = String.join(",", java.util.Collections.nCopies(owned.size(), "?"));
        sql.append(" and (d.speaker_campaign_character_id in (").append(ownedPlaceholders).append(")")
                .append(" or d.listener_campaign_character_id in (").append(ownedPlaceholders).append(")")
                .append(" or exists (select 1 from public.t_campaign_dialogue_heard h"
                        + " where h.dialogue_id = d.dialogue_id"
                        + " and h.hearer_campaign_character_id in (").append(ownedPlaceholders).append(")))");
        for (int i = 0; i < 3; i++) {
            args.addAll(owned);
        }
        if (roundNo != null) {
            sql.append(" and d.round_no = ?");
            args.add(roundNo);
        }
        if (viewerCharacterId != null) {
            // 角色筛选沿用 D150 既有语义：说话者或对话对象任一匹配（收窄，不换一批）。
            // 2026-12-23 只在其外再叠加「操作者名下角色」范围，不改变这个筛选字段本身的含义；
            // 旁听到的对话仍在不带 characterId 的列表里，按角色筛选时不会被当成「该角色说的话」。
            sql.append(" and (d.speaker_campaign_character_id = ?"
                    + " or d.listener_campaign_character_id = ?)");
            args.add(viewerCharacterId);
            args.add(viewerCharacterId);
        }
        if (like != null) {
            sql.append(" and (lower(d.say_text) like ?"
                    + " or exists (select 1 from public.t_campaign_character scc"
                    + "   join public.t_character sc on sc.character_id = scc.character_id"
                    + "   where scc.campaign_character_id = d.speaker_campaign_character_id"
                    + "     and lower(sc.character_name) like ?)"
                    + " or exists (select 1 from public.t_campaign_character lcc"
                    + "   join public.t_character lc on lc.character_id = lcc.character_id"
                    + "   where lcc.campaign_character_id = d.listener_campaign_character_id"
                    + "     and lower(lc.character_name) like ?))");
            args.add(like);
            args.add(like);
            args.add(like);
        }
        sql.append(" order by d.created_at, d.dialogue_id");
        // 上限用 LIMIT（H2 与项目既有 SQL 都用它；FETCH FIRST 在部分方言下不被 pg 风格 SQL 接受）
        sql.append(" limit ").append(MAX_ROWS);

        List<DialogueRow> rows = jdbc.query(sql.toString(),
                (rs, i) -> new DialogueRow(
                        rs.getString("dialogue_id"), rs.getString("campaign_id"),
                        rs.getObject("round_no", Integer.class),
                        rs.getString("action_id"),
                        rs.getString("speaker_campaign_character_id"),
                        rs.getString("listener_campaign_character_id"),
                        rs.getString("say_text"), rs.getObject("heard_count", Integer.class),
                        rs.getObject("created_at", LocalDateTime.class)),
                args.toArray());
        return toViews(rows);
    }

    /**
     * 装配视图：名字一次批量补、听者 id 一次批量取——两处都<b>不做 N+1</b>
     * （列表最多 {@value #MAX_ROWS} 行，逐行查名字会变成上千次往返）。
     */
    private List<CampaignDialogueDtos.CampaignDialogueView> toViews(List<DialogueRow> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        List<String> dialogueIds = new ArrayList<>(rows.size());
        for (DialogueRow row : rows) {
            dialogueIds.add(row.dialogueId());
            addIfPresent(ids, row.speakerCampaignCharacterId());
            addIfPresent(ids, row.listenerCampaignCharacterId());
        }
        Map<String, String> names = characterNames.namesOf(ids);
        Map<String, List<String>> heardMap = new HashMap<>();
        for (CampaignDialogueHeardEntity heard : heardRepository.findByDialogueIdIn(dialogueIds)) {
            heardMap.computeIfAbsent(heard.getDialogueId(), key -> new ArrayList<>())
                    .add(heard.getHearerCampaignCharacterId());
        }
        List<CampaignDialogueDtos.CampaignDialogueView> views = new ArrayList<>(rows.size());
        for (DialogueRow row : rows) {
            List<String> heard = heardMap.getOrDefault(row.dialogueId(), List.of()).stream()
                    .filter(java.util.Objects::nonNull)
                    .sorted(Comparator.naturalOrder())
                    .collect(Collectors.toList());
            views.add(new CampaignDialogueDtos.CampaignDialogueView(
                    row.dialogueId(), row.campaignId(), row.roundNo(), row.actionId(),
                    row.speakerCampaignCharacterId(), nameOrNull(names, row.speakerCampaignCharacterId()),
                    row.listenerCampaignCharacterId(), nameOrNull(names, row.listenerCampaignCharacterId()),
                    row.sayText(),
                    // 冗余列与明细同源：读的时候以明细为准（明细是真源，冗余列可能被历史数据写偏）
                    heard.size(),
                    heard, row.createdAt()));
        }
        return views;
    }

    // ==================== 小工具 ====================

    private static void addIfPresent(Set<String> ids, String id) {
        if (id != null && !id.isBlank()) {
            ids.add(id);
        }
    }

    private static String nameOrNull(Map<String, String> names, String id) {
        return id == null ? null : names.get(id);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /** 列表行的原始读数（装配视图前的中转；不让读端点直接依赖实体，避免实体被 JPA 托管）。 */
    private record DialogueRow(String dialogueId, String campaignId, Integer roundNo, String actionId,
                               String speakerCampaignCharacterId, String listenerCampaignCharacterId,
                               String sayText, Integer heardCount, LocalDateTime createdAt) {
    }

    /** 听者候选（战役角色卡 + 本图位置格）。 */
    private record HearerCandidate(String campaignCharacterId, String characterId, int rowNo, int colNo) {
    }

    /** 一格坐标（只在本类内部流转，不暴露成领域概念）。 */
    private record Position2D(int rowNo, int colNo) {
    }
}

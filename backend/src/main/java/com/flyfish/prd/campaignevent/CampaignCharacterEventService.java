package com.flyfish.prd.campaignevent;

import com.flyfish.prd.battle.CampaignActionEntity;
import com.flyfish.prd.campaign.CampaignCharacterNames;
import com.flyfish.prd.campaign.CampaignVisibilityGuard;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.common.SearchKeywords;
import com.flyfish.prd.user.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 战役角色事件（D150 / 批次 146）：把每一次行动记成「角色 × 这次行动 × 他在其中的身份」。
 *
 * <h2>为什么必须两张身份行</h2>
 *
 * 用户口径④：「角色事件记录<b>全部行动 + 波及与影响</b>」。
 * 「发起」与「被波及」是两个主角不同的事实：
 *
 * <ul>
 *   <li>{@code ACTOR} 行回答「我做了什么」（移动、说了什么、对谁放了技能）；</li>
 *   <li>{@code AFFECTED} 行回答「我经历了什么」（我掉了多少血、被治疗了多少）。</li>
 * </ul>
 *
 * 二者**不能合并成一行**：一次范围技能有 1 个发起者与 N 个被波及者，
 * 把 N 个生命值变化塞进发起者那一行是不可能的；反过来，发起者自己的行也没有生命值可填
 * （他没受伤）。所以一次行动最多写出 1 条 ACTOR + N 条 AFFECTED。
 *
 * <h2>两条写入口的分工（调用方不许混用）</h2>
 *
 * <ul>
 *   <li>{@link #recordActor}：**每个行动记录行最多一次**。多目标动作（一次技能打三个人 =
 *       三条行动记录行）会让调用方自然地调三次——所以本方法的幂等判据是
 *       「{@code action_id} + {@code ACTOR}」**已有行就不再写**，
 *       于是"每个动作只记一条发起事件"这条口径由服务自己保证，不靠调用方数循环次数；</li>
 *   <li>{@link #recordAffected}：**每个被作用的目标各一次**，幂等键带角色 id
 *       （与库里的唯一键逐列一致）。</li>
 * </ul>
 *
 * <h2>effect_text 的写法纪律</h2>
 *
 * <b>中文、不含角色名、只带数字</b>。名字由读端点 join 出来——文本里再写一遍，
 * 角色改名后那句话就成了谎话；而数字是事实，会永远正确。
 *
 * <p>依赖方向：只依赖 {@code battle} 包的实体（只读它的字段，不调服务）、
 * 可见性与取名两个通用组件、{@code JdbcTemplate}。<b>不依赖 {@code BattleService}</b>
 * ——它是调用方，反向注入会成环。
 */
@Service
public class CampaignCharacterEventService {

    /** 列表上限（同对话列表：防止无过滤的历史把响应撑爆）。 */
    private static final int MAX_ROWS = 1000;

    private final CampaignCharacterEventRepository eventRepository;
    private final CampaignVisibilityGuard visibilityGuard;
    private final CampaignCharacterNames characterNames;
    private final JdbcTemplate jdbc;

    public CampaignCharacterEventService(CampaignCharacterEventRepository eventRepository,
                                         CampaignVisibilityGuard visibilityGuard,
                                         CampaignCharacterNames characterNames,
                                         JdbcTemplate jdbc) {
        this.eventRepository = eventRepository;
        this.visibilityGuard = visibilityGuard;
        this.characterNames = characterNames;
        this.jdbc = jdbc;
    }

    // ==================== 写：发起 ====================

    /**
     * 记一条<b>发起</b>事件：{@code character_role = ACTOR}，归属 = 行动者，
     * 对端 = 行动的目标（没有目标时为空），生命两列<b>留空</b>。
     *
     * <p><b>幂等</b>：同一 {@code action_id} 已有 {@code ACTOR} 行 → 直接返回。
     * 这样"一次行动只记一条发起事件"由本服务保证：多目标动作会在循环里对同一行动调多次
     * （循环那条**行动记录行**其实每条都有各自的 {@code actionId}，但调用方若按"逻辑上一个动作"
     * 传同一个 id，也不会重复记）。
     *
     * @param action     刚 {@code save} 过的行动记录行（读它的 campaign / 回合 / 类型 / 对端）
     * @param effectText 中文影响说明，<b>不含角色名、只带数字</b>（如「移动到 (3, 4)」）
     */
    @Transactional
    public void recordActor(CampaignActionEntity action, String effectText) {
        if (action == null || action.getActionId() == null
                || action.getCampaignId() == null || action.getActorCampaignCharacterId() == null) {
            return;     // 数据不完整不写：这里只做记录，不承担校验
        }
        if (!eventRepository.findByActionIdAndCharacterRoleAndCampaignCharacterId(
                action.getActionId(), CampaignEventRoles.ACTOR, action.getActorCampaignCharacterId()).isEmpty()) {
            return;     // 幂等：这次行动已经记过一条发起事件
        }
        LocalDateTime now = actionTimeOf(action);
        eventRepository.save(CampaignCharacterEventEntity.create(
                UserService.newId(), action.getCampaignId(), action.getRoundNo(), action.getActionId(),
                action.getActionType(), CampaignEventRoles.ACTOR, action.getActorCampaignCharacterId(),
                action.getTargetCampaignCharacterId(), null, null, effectText, now));
    }

    // ==================== 写：被波及 ====================

    /**
     * 记一条<b>被波及</b>事件：{@code character_role = AFFECTED}，归属 = 被作用的目标，
     * 对端 = 行动者，生命两列填目标在这次行动前后的值。
     *
     * <p>调用方在一次多目标行动里<b>逐目标</b>调它（每个目标一条），幂等键带角色 id。
     *
     * @param healthBefore 目标行动前生命值；{@code null} = 这次没有生命变化（如未命中）——
     *                     此时两列都留空，由 {@code effectText} 说明发生了什么
     * @param effectText   中文影响说明，<b>不含角色名、只带数字</b>
     *                     （如「受到 5 点伤害（生命 12 → 7）」）
     */
    @Transactional
    public void recordAffected(CampaignActionEntity action, String characterId, Integer healthBefore,
                               Integer healthAfter, String effectText) {
        if (action == null || action.getActionId() == null || action.getCampaignId() == null
                || characterId == null || characterId.isBlank()) {
            return;
        }
        if (!eventRepository.findByActionIdAndCharacterRoleAndCampaignCharacterId(
                action.getActionId(), CampaignEventRoles.AFFECTED, characterId).isEmpty()) {
            return;     // 幂等：这个目标在这次行动里已经记过
        }
        eventRepository.save(CampaignCharacterEventEntity.create(
                UserService.newId(), action.getCampaignId(), action.getRoundNo(), action.getActionId(),
                action.getActionType(), CampaignEventRoles.AFFECTED, characterId,
                action.getActorCampaignCharacterId(), healthBefore, healthAfter, effectText,
                actionTimeOf(action)));
    }

    /**
     * 事件时间取<b>行动记录行自己的 {@code createdAt}</b>，不另取 {@code now()}。
     *
     * <p>理由：同一行动的多条行动记录行按 {@code createdAt} 递增（多目标动作逐条 +1ms，
     * 见 {@code BattleService} 里「结算时刻按作用对象递增」的注释）。事件沿用同一个时刻，
     * 「行动流水」与「角色事件」两条时间线才对得上，同一行动内的事件也按目标顺序稳定读回。
     * 只在行动行没写时间（脏数据）时才用当前时间兜底。
     */
    private static LocalDateTime actionTimeOf(CampaignActionEntity action) {
        return action.getCreatedAt() == null ? LocalDateTime.now() : action.getCreatedAt();
    }

    // ==================== 读：事件列表 ====================

    /**
     * 角色事件列表（{@code GET /api/campaigns/{campaignId}/events}）：
     * 按 {@code created_at} 升序，最多 {@value #MAX_ROWS} 行。
     *
     * <p>可见性与对话 / 行动流水<b>同一份</b>判定（{@code 40302} / {@code 40411}）。
     *
     * <p>过滤：
     * <ul>
     *   <li>{@code roundNo}：{@code < 1} → {@code 40000}；</li>
     *   <li>{@code characterId}：<b>归属角色或对端角色任一匹配</b>——"我做了什么"与
     *       "谁对我做了什么"是同一个人的两半经历，只按归属筛会漏掉后半；</li>
     *   <li>{@code keyword}：trim 后 ≤ 200 字（超出 {@code 40000}），
     *       大小写不敏感地匹配 {@code effect_text}、{@code action_type} 与
     *       归属 / 对端的角色名。</li>
     * </ul>
     */
    @Transactional(readOnly = true)
    public List<CampaignCharacterEventDtos.CampaignCharacterEventView> list(
            String campaignId, String viewerId, Integer roundNo, String characterId, String keyword) {
        visibilityGuard.requireReadable(campaignId, viewerId, "只能看自己开的战役下的角色事件");   // 40302 / 40411
        if (roundNo != null && roundNo < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "roundNo 必须 ≥ 1，收到 " + roundNo);   // 40000
        }
        String like = SearchKeywords.likeOrNull(keyword);      // 40000（超长）
        String filterCharacterId = blankToNull(characterId);

        StringBuilder sql = new StringBuilder(
                "select e.campaign_event_id, e.campaign_id, e.round_no, e.action_id, e.action_type,"
                        + " e.character_role, e.campaign_character_id,"
                        + " e.counterpart_campaign_character_id, e.health_before, e.health_after,"
                        + " e.effect_text, e.created_at"
                        + " from public.t_campaign_character_event e where e.campaign_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(campaignId);
        if (roundNo != null) {
            sql.append(" and e.round_no = ?");
            args.add(roundNo);
        }
        if (filterCharacterId != null) {
            sql.append(" and (e.campaign_character_id = ? or e.counterpart_campaign_character_id = ?)");
            args.add(filterCharacterId);
            args.add(filterCharacterId);
        }
        if (like != null) {
            sql.append(" and (lower(e.effect_text) like ?"
                    + " or lower(e.action_type) like ?"
                    + " or exists (select 1 from public.t_campaign_character occ"
                    + "   join public.t_character oc on oc.character_id = occ.character_id"
                    + "   where occ.campaign_character_id = e.campaign_character_id"
                    + "     and lower(oc.character_name) like ?)"
                    + " or exists (select 1 from public.t_campaign_character pcc"
                    + "   join public.t_character pc on pc.character_id = pcc.character_id"
                    + "   where pcc.campaign_character_id = e.counterpart_campaign_character_id"
                    + "     and lower(pc.character_name) like ?))");
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        sql.append(" order by e.created_at, e.campaign_event_id");
        // 上限用 LIMIT（与项目既有 SQL 同一种写法）
        sql.append(" limit ").append(MAX_ROWS);

        List<EventRow> rows = jdbc.query(sql.toString(),
                (rs, i) -> new EventRow(
                        rs.getString("campaign_event_id"), rs.getString("campaign_id"),
                        rs.getObject("round_no", Integer.class), rs.getString("action_id"),
                        rs.getString("action_type"), rs.getString("character_role"),
                        rs.getString("campaign_character_id"),
                        rs.getString("counterpart_campaign_character_id"),
                        rs.getObject("health_before", Integer.class),
                        rs.getObject("health_after", Integer.class),
                        rs.getString("effect_text"),
                        rs.getObject("created_at", LocalDateTime.class)),
                args.toArray());
        return toViews(rows);
    }

    /** 装配视图：归属 / 对端两种角色的名字<b>一次批量补</b>，不做 N+1。 */
    private List<CampaignCharacterEventDtos.CampaignCharacterEventView> toViews(List<EventRow> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        for (EventRow row : rows) {
            addIfPresent(ids, row.campaignCharacterId());
            addIfPresent(ids, row.counterpartCampaignCharacterId());
        }
        Map<String, String> names = characterNames.namesOf(ids);
        List<CampaignCharacterEventDtos.CampaignCharacterEventView> views = new ArrayList<>(rows.size());
        for (EventRow row : rows) {
            // 只回库里真有的事件（roles 只有两个码值，脏数据原样回给前端，界面按未知角色显示）
            views.add(new CampaignCharacterEventDtos.CampaignCharacterEventView(
                    row.campaignEventId(), row.campaignId(), row.roundNo(), row.actionId(),
                    row.actionType(), row.characterRole(), row.campaignCharacterId(),
                    nameOrNull(names, row.campaignCharacterId()),
                    row.counterpartCampaignCharacterId(),
                    nameOrNull(names, row.counterpartCampaignCharacterId()),
                    row.healthBefore(), row.healthAfter(), row.effectText(), row.createdAt()));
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

    /** 列表行的原始读数（装配视图前的中转）。 */
    private record EventRow(String campaignEventId, String campaignId, Integer roundNo, String actionId,
                            String actionType, String characterRole, String campaignCharacterId,
                            String counterpartCampaignCharacterId, Integer healthBefore,
                            Integer healthAfter, String effectText, LocalDateTime createdAt) {
    }
}

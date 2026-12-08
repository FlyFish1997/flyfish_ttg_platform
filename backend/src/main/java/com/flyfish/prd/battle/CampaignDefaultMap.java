package com.flyfish.prd.battle;

import com.flyfish.prd.campaignsnapshot.CampaignMirrorReader;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 战役层「桌面默认地图」的**唯一**解析实现（批次 85 / D107；契约 §82 / 业务规则 §38）。
 *
 * # 为什么是一个包内静态工具，而不是再抄一遍 SQL
 *
 * 批次 85 起，同一张「默认地图」被两个入口消费：
 * <ul>
 *   <li>{@code CampaignBoardService#board}：不传 {@code chapterNo} 时桌面显示哪张图；</li>
 *   <li>{@code BattleService#campaignActionContext}：无战斗的战役层动作（`MOVE` / `SKILL_DAMAGE` /
 *       `WEAPON_DAMAGE` / `ITEM_USE` / `SKILL_CAST` / `SAY`）按哪张图判距离、格加成与目标格。</li>
 * </ul>
 * 用户拍板口径是「两者一致」（kickoff §1 第 5 条）。一旦各写一份，「桌面画的是 A 图、动作用 B 图判」
 * 这类错位迟早出现，而且两个入口的错误码各不相同、很难靠一条用例抓全。所以本类**只有一份**实现。
 *
 * 选择静态工具而不是 Spring bean：两个调用方都已经有 {@link CampaignMirrorReader} 与
 * {@link JdbcTemplate}，注入一个新 bean 只会增加一条依赖边；本类没有任何状态、没有事务边界，
 * 静态方法最直接。**不构成 bean 循环**。
 *
 * # 口径（kickoff §2.1 / §2.2，逐条；批次 159 起只读镜像）
 *
 * 1. 取当前回合行动者（{@code BattleService#currentActorCampaignCharacterId}，由调用方传进来）；
 * 2. 行动者为空（先手未结算 / 回合未排 / 全员已结束）→ 回退；
 * 3. 行动者的 {@code T_CHARACTER_POSITION} 里 {@code status = ON_MAP} 的行，按**来源地图 id**
 *    匹配本战役的**镜像地图**（{@code T_CAMPAIGN_MAP_SNAPSHOT.source_map_id}），且镜像章节
 *    {@code chapter_no ≤ 当前进度章}（脏数据 / 别组图 / 未来章图一律不算）→ 该图；
 *    **不回查** {@code T_MAP} / {@code T_CHAPTER}（业务规则 §90 R2）：实际地图被删后，
 *    位置行仍在、镜像仍在，默认地图照常解析。
 * 4. 行动者没有可用行 → 回退；**回退 = 当前进度章节（`current_chapter_no`，空按 1 读）的镜像地图**，
 *    该章没图 → 地图分量全 {@code null}（既有空态，不是错误）。
 *
 * 历史脏数据可能让一张卡有多行 `ON_MAP`（正常路径已由「全局站位唯一」收敛成一行）：定序是
 * **优先当前进度章 → 章节号最大 → 来源 map_id**，保证同一份数据永远解析出同一张图。
 *
 * # 与「显式 `?chapterNo=`」的关系
 *
 * 显式章节参数只影响**读**（浏览），不走本类：`CampaignBoardService` 的显式分支逐字保留批次 64 的
 * 原逻辑，且**不改变动作判定地图**（kickoff §2.4 / §9）。
 */
final class CampaignDefaultMap {

    /** 跟随行动者（行动者在本战役某张图上有可用站位行）。 */
    static final String SOURCE_ACTOR = "ACTOR";
    /** 回退当前进度章节（行动者为空 / 无站位 / 站位图不可用）。 */
    static final String SOURCE_ACTOR_FALLBACK = "ACTOR_FALLBACK";
    /** 显式手动查看某一章（`GET /board?chapterNo=n`；本类不产出，由 `CampaignBoardService` 使用）。 */
    static final String SOURCE_CHAPTER = "CHAPTER";

    /** 生效站位状态（与 `CampaignBoardService` / `BattleService` / `PositionService` 同一口径）。 */
    private static final String POSITION_ON_MAP = "ON_MAP";

    private CampaignDefaultMap() {
    }

    /**
     * 解析默认地图：先看行动者站位图，取不到就回退当前进度章节图。
     *
     * @param campaignId                本战役（行动者必须属于它；剧本 / 进度章也从它读）
     * @param actorCampaignCharacterId  当前回合行动者的战役角色卡 ID；`null` = 没有当前行动者（回退）
     * @return 永远非 `null`：`mapId` / `chapterId` 可空（该章没图 / 剧本没有这一章），`chapterNo` 是
     *         **本次解析结果所在章节**（回退时 = 当前进度章节号），`source` 是
     *         {@link #SOURCE_ACTOR} 或 {@link #SOURCE_ACTOR_FALLBACK}
     */
    static Resolved resolve(JdbcTemplate jdbc, CampaignMirrorReader reader, String campaignId,
                            String actorCampaignCharacterId) {
        CampaignHead head = headOf(jdbc, campaignId);
        // 调用方（board / 战役层动作）都已经判过战役存在；这里对「行没了」只做防御性降级，不另造错误码。
        int currentChapterNo = head == null || head.currentChapterNo() == null ? 1 : head.currentChapterNo();

        Resolved byActor = actorMapOf(jdbc, campaignId, currentChapterNo, actorCampaignCharacterId);
        if (byActor != null) {
            return byActor;
        }
        return progressChapterMapOf(reader, campaignId, currentChapterNo);
    }

    /** 战役表上的解析输入：当前进度章节号（剧本 / 图归属一律由镜像表判定）。 */
    private static CampaignHead headOf(JdbcTemplate jdbc, String campaignId) {
        return jdbc.query(
                "select scenario_id, current_chapter_no from public.t_campaign where campaign_id = ?",
                rs -> rs.next() ? new CampaignHead(
                        rs.getString("scenario_id"), rs.getObject("current_chapter_no", Integer.class)) : null,
                campaignId);
    }

    /**
     * 行动者所在地图：一次查询拿齐「行动者 → 角色卡 → `ON_MAP` 站位行 → 镜像地图 → 镜像章节」，
     * **不在行回调里再查**。
     *
     * 过滤四件套（缺一条都会把脏数据算成「行动者的图」）：
     * `p.status = ON_MAP`、镜像地图属于本战役、镜像章节启用且 `chapter_no <= 当前进度章`、
     * `cc.campaign_id = 本战役`。多行时的定序见类注释（当前进度章 > 章节号大 > 来源 map_id）。
     *
     * @return 解析到可用图 → 记录；行动者为空 / 没有可用行 → {@code null}（调用方回退）
     */
    private static Resolved actorMapOf(JdbcTemplate jdbc, String campaignId, int currentChapterNo,
                                       String actorCampaignCharacterId) {
        if (actorCampaignCharacterId == null || actorCampaignCharacterId.isBlank()) {
            return null;
        }
        return jdbc.query(
                "select m.source_map_id, m.chapter_id, s.chapter_no"
                        + " from public.t_campaign_character cc"
                        + " join public.t_character_position p on p.character_id = cc.character_id"
                        + " join public.t_campaign_map_snapshot m"
                        + "   on m.campaign_id = ? and m.source_map_id = p.map_id"
                        + " join public.t_campaign_scenario_snapshot s"
                        + "   on s.campaign_id = m.campaign_id and s.chapter_id = m.chapter_id"
                        + " where cc.campaign_character_id = ? and cc.campaign_id = ?"
                        + "   and p.status = ? and m.status = ? and s.status = ?"
                        + "   and s.chapter_no is not null and s.chapter_no <= ?"
                        // 定序：当前进度章优先，其次章节号最大，最后来源 map_id（同一份脏数据永远解析成同一张图）
                        + " order by case when s.chapter_no = ? then 0 else 1 end,"
                        + "          s.chapter_no desc, m.source_map_id",
                rs -> rs.next() ? new Resolved(
                        rs.getString("source_map_id"), rs.getString("chapter_id"),
                        rs.getObject("chapter_no", Integer.class), SOURCE_ACTOR) : null,
                campaignId, actorCampaignCharacterId, campaignId,
                POSITION_ON_MAP, "ENABLED", "ENABLED", currentChapterNo, currentChapterNo);
    }

    /**
     * 回退地图 = 当前进度章节（`current_chapter_no`）的**镜像地图**（kickoff §2.2，与批次 64 起现状一致）。
     *
     * 该章存在但没画图时 `mapId` 为 `null` 而 `chapterNo` 仍是当前进度章——桌面据此显示
     * 「这一章还没有地图」的空态，`chapterNo` 不会因为没图而变成 `null`。
     * 该章连镜像章节行都没有（老战役 / 剧本还没章节）→ 同样空态，`chapterNo` 仍给当前进度章号。
     */
    private static Resolved progressChapterMapOf(CampaignMirrorReader reader, String campaignId,
                                                 int currentChapterNo) {
        CampaignMirrorReader.Chapter chapter = reader.chapterOf(campaignId, currentChapterNo);
        if (chapter == null) {
            return new Resolved(null, null, currentChapterNo, SOURCE_ACTOR_FALLBACK);
        }
        CampaignMirrorReader.MapRef map = reader.mapOfChapter(campaignId, chapter.chapterId());
        return new Resolved(map == null ? null : map.sourceMapId(), chapter.chapterId(),
                chapter.chapterNo() == null ? currentChapterNo : chapter.chapterNo(),
                SOURCE_ACTOR_FALLBACK);
    }

    /** 默认地图解析结果（`mapId` / `chapterId` 可空；`chapterNo` 与 `source` 恒有值）。 */
    record Resolved(String mapId, String chapterId, Integer chapterNo, String source) {
    }

    /** 解析输入：战役所属剧本 + 当前进度章节号（空章节号按 1 读在 {@link #resolve} 里做）。 */
    private record CampaignHead(String scenarioId, Integer currentChapterNo) {
    }
}

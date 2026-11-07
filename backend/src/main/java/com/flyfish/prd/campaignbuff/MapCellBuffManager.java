package com.flyfish.prd.campaignbuff;

import com.flyfish.prd.campaign.CampaignEntity;
import com.flyfish.prd.campaign.CampaignRepository;
import com.flyfish.prd.map.MapEntity;
import com.flyfish.prd.map.MapRepository;
import com.flyfish.prd.scenario.ChapterEntity;
import com.flyfish.prd.scenario.ChapterRepository;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * **地图格增减益管理器 —— 契约 §70.8 的唯一实现**（D74；业务规则 §28 R6 / R7）。
 *
 * 两个入口，都在调用方的**同一事务**链路里：
 *
 * | 入口 | 做什么 |
 * |---|---|
 * | {@link #materializeChapter} | 把某章地图上的 {@code T_MAP_CELL_BUFF} 模板行复制成本战役的 {@code T_CAMPAIGN_BUFF} 实例行 |
 * | {@link #tickCampaignRound} | 本战役**全部**实例行 `remaining_rounds − 1`，**归零的行物理删除** |
 *
 * ## 为什么「只处理已开放章节」不需要按章节过滤
 *
 * 用户口径是「轮询所有已开放（第 1 章到当前章节）地图的格增减益」。本条用**物化**落地：
 * 只有在某章开放时才把它的模板复制成实例行，于是不存在的章节**根本没有实例行**，
 * {@link #tickCampaignRound} 只处理本战役已存在的行，自然等于「只处理已开放章节」。
 * 再按章节过滤一遍等价于同一件事写两遍（契约 §70.8 明写这是推导而非取舍）。
 *
 * ## 到期为什么删行
 *
 * `T_BATTLE_BUFF` / `T_CHARACTER_STATE` 到期是「行保留、置 0」，本表**物理删除**——
 * 这是用户原话「持续回合为 0 则将其从地图格上删除」的直接落地，也是全库唯一的例外，
 * 理由见业务规则 §28 R6（短期状态不是历史记录）。代价是**没有痕迹**（契约 §70.13 第 1 条）。
 *
 * ## 依赖方向
 *
 * 只依赖**仓储**（战役 / 章节 / 地图 / 两张增减益表），**绝不依赖 `CampaignService`**：
 * 那个服务反过来要调本类做物化（建战役、抬升章节），两边互相注入会直接让 Spring 起不来。
 * 调用方把 `campaignId` 传进来，本类自己去读它需要的两个派生值（剧本 id、章节 id）。
 */
@Service
public class MapCellBuffManager {

    /** 模板行的 `duration_rounds` 为空（脏数据）时的兜底：用户口径「默认 1 回合」（契约 §70.1 第 4 条）。 */
    private static final int DEFAULT_DURATION_ROUNDS = 1;

    private final CampaignRepository campaignRepository;
    private final ChapterRepository chapterRepository;
    private final MapRepository mapRepository;
    private final MapCellBuffRepository mapCellBuffRepository;
    private final CampaignBuffRepository campaignBuffRepository;

    public MapCellBuffManager(CampaignRepository campaignRepository,
                              ChapterRepository chapterRepository,
                              MapRepository mapRepository,
                              MapCellBuffRepository mapCellBuffRepository,
                              CampaignBuffRepository campaignBuffRepository) {
        this.campaignRepository = campaignRepository;
        this.chapterRepository = chapterRepository;
        this.mapRepository = mapRepository;
        this.mapCellBuffRepository = mapCellBuffRepository;
        this.campaignBuffRepository = campaignBuffRepository;
    }

    /**
     * **物化第 `chapterNo` 章**：该章地图上的每条模板挂靠 → 一条本战役的实例行
     * （`target_type = MAP_CELL`、`target_id = map_cell_id`、`remaining_rounds` = 模板 `duration_rounds`）。
     *
     * **幂等**：唯一键 `(campaign_id, target_type, target_id, buff_id)` 命中即跳过——
     * 所以「同一次推进重复调用」与「章节进度倒退后又推回来」都不会多出行，也不会重置剩余回合
     * （重置等于让一条快到期的毒沼凭空续命，与「只向前生效」冲突）。
     *
     * **空转不报错**：章节不存在（比如该剧本的章号被摘章节重排掉了）、该章没有地图、
     * 地图上没有挂靠——三种情况都只是「没东西可物化」。物化不是业务动作，不该因为
     * 「这一章玩家没配毒沼」而让建战役或推进章节失败。
     *
     * 战役不存在时同样空转：调用方（{@code CampaignService}）手里的战役实体一定存在，
     * 走到这里还缺失属于数据被外力改坏，抛错只会把一次正常建团打成 500。
     *
     * @return 本次**新建**的实例行数（幂等命中与空转都是 0），仅供测试与日志用
     */
    @Transactional
    public int materializeChapter(String campaignId, int chapterNo) {
        CampaignEntity campaign = campaignRepository.findById(campaignId).orElse(null);
        if (campaign == null) {
            return 0;
        }
        ChapterEntity chapter = chapterOf(campaign.getScenarioId(), chapterNo);
        if (chapter == null) {
            return 0;
        }
        Optional<MapEntity> map = mapRepository.findByChapterId(chapter.getChapterId());
        if (map.isEmpty()) {
            return 0;
        }
        List<MapCellBuffEntity> templates = mapCellBuffRepository.findByMapId(map.get().getMapId());
        if (templates.isEmpty()) {
            return 0;
        }

        // 一次把本战役已物化过的「目标 × 增减益」取回来，而不是每条模板查一次（N+1）
        List<String> cellIds = templates.stream().map(MapCellBuffEntity::getMapCellId).distinct().toList();
        Set<String> materialized = new HashSet<>();
        for (CampaignBuffEntity existing : campaignBuffRepository
                .findByCampaignIdAndTargetTypeAndTargetIdIn(
                        campaignId, CampaignBuffTypes.MAP_CELL, cellIds)) {
            materialized.add(key(existing.getTargetId(), existing.getBuffId()));
        }

        LocalDateTime now = LocalDateTime.now();
        List<CampaignBuffEntity> created = new ArrayList<>();
        for (MapCellBuffEntity template : templates) {
            if (materialized.contains(key(template.getMapCellId(), template.getBuffId()))) {
                continue;   // 幂等：唯一键命中即跳过（不刷新剩余回合）
            }
            int rounds = template.getDurationRounds() == null
                    ? DEFAULT_DURATION_ROUNDS : template.getDurationRounds();
            created.add(CampaignBuffEntity.create(UserService.newId(), campaignId,
                    CampaignBuffTypes.MAP_CELL, template.getMapCellId(), template.getBuffId(),
                    rounds, now));
        }
        if (created.isEmpty()) {
            return 0;
        }
        campaignBuffRepository.saveAll(created);
        return created.size();
    }

    /**
     * **战役回合推进时的递减**：本战役**全部**实例行 `remaining_rounds − 1`，**归零的行物理删除**。
     *
     * - `MAP_CELL` 与 `CHARACTER` **同一规则**：同一条生命周期口径只写一份（契约 §70.8 第 2 条）；
     * - 调用时机由调用方保证：{@code BattleService#advanceCampaignRound} 里**先**调本方法、
     *   **再** `round_no + 1`——即用户口径「当前回合结束、下一回合开始前」（业务规则 §28 R6）。
     *   所以本类**不碰** `T_CAMPAIGN.round_no`，那一步不归它管；
     * - **`-1`（无限回合）跳过**（契约 §78.1 / 业务规则 §35 R8）：负值不递减、不删除，
     *   被动技能作用于自身的增减益因此永不消失；
     * - 归零判定只认 `= 0`（递减后为 0 → 删；历史行本来就是 0 → 也删）：`remaining_rounds`
     *   被外部改成其它负数时同样不删（负值只可能是无限哨兵，没有第二条语义）。
     *
     * @return 被删除的行数（仅供测试与日志用）
     */
    @Transactional
    public int tickCampaignRound(String campaignId) {
        List<CampaignBuffEntity> rows = campaignBuffRepository.findByCampaignId(campaignId);
        if (rows.isEmpty()) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        List<CampaignBuffEntity> expired = new ArrayList<>();
        List<CampaignBuffEntity> alive = new ArrayList<>();
        for (CampaignBuffEntity row : rows) {
            int remaining = row.getRemainingRounds() == null ? 0 : row.getRemainingRounds();
            if (remaining < 0) {
                continue;   // -1（无限回合）：永不递减、永不删除（契约 §78.1）
            }
            if (remaining == 0) {
                expired.add(row);   // 历史 0 行：本行已到期，物理删除
                continue;
            }
            int next = remaining - 1;
            if (next == 0) {
                expired.add(row);
            } else {
                row.setRemainingRounds(next);
                row.setUpdatedAt(now);
                alive.add(row);
            }
        }
        // 两类行的处理互不影响：到期的**物理删除**、没到期的**改小剩余回合**。
        // 顺序在代码里写清楚只是可读性；Hibernate 会按自己的动作队列落库（delete 排在 update 之后），
        // 两者作用在不相交的行上，所以谁先谁后都不改变结果。
        if (!expired.isEmpty()) {
            campaignBuffRepository.deleteAll(expired);
        }
        if (!alive.isEmpty()) {
            campaignBuffRepository.saveAll(alive);
        }
        return expired.size();
    }

    /** 剧本里 `chapter_no = chapterNo` 的那一章；没有（章号被摘章节重排掉了）返回 null。 */
    private ChapterEntity chapterOf(String scenarioId, int chapterNo) {
        if (scenarioId == null) {
            return null;
        }
        for (ChapterEntity chapter : chapterRepository.findByScenarioIdOrderByChapterNoAsc(scenarioId)) {
            if (Integer.valueOf(chapterNo).equals(chapter.getChapterNo())) {
                return chapter;
            }
        }
        return null;
    }

    /** 「目标 × 增减益」的复合键（只用在本类内部做幂等比对，不是对外口径）。 */
    private static String key(String targetId, String buffId) {
        return targetId + '\u0000' + buffId;
    }
}

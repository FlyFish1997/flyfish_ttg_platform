package com.flyfish.prd.campaign;

import com.flyfish.prd.ai.AiPendingGuard;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.scenario.ContentStatuses;
import com.flyfish.prd.scenario.ScenarioEntity;

import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.shelf.BookshelfEntity;
import com.flyfish.prd.shelf.BookshelfRepository;
import com.flyfish.prd.shelf.BookshelfScenarioEntity;
import com.flyfish.prd.shelf.BookshelfScenarioRepository;
import com.flyfish.prd.shelf.ShelfStatuses;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 开团：战役 / 成员 / 场次 / 出勤（§14.3 端点、§14.4 字段、§14.6 裁定）。
 *
 * **最容易做错的四条，这里是明确落地的口径**：
 *
 * 1. **开团的剧本必须在这个店家的书架上**（应用层校验第 2 条）：判据是
 *    `T_BOOKSHELF_SCENARIO` 里存在一条 **`SHELVED`** 的行（**已下架不算**，§14.6）——
 *    不是"剧本是不是我创建的"（别人分享给我上架的剧本，我照样能开）。
 *    另沿用校验第 15 条 / Q-22：**剧本必须已发布**。
 *    （契约 §34.2 第 2 行）：命中的书架还必须是**启用**的，全停用 → `40931`。
 * 2. **拉人只能店家拉**（用户明确口径）：只有该战役的 `shop_id` 能调，**不做玩家自助报名**；
 *    目标必须是**玩家**；重复拉 → **40912**。
 * 3. **战役进度**：契约 §41 起由最新一场已结束场次的 `progress_chapter_id` 推导（契约 §64.2）
 *    用户要求「不结束场次也能推进章节」，于是改由 `T_CAMPAIGN.current_chapter_no` 持有当前值，
 *    两条路抬升它（结束场次写进度章节、`PUT /{id}/current-chapter`），**只升不降**；
 *    进度章节必须属于该战役的剧本（校验第 5 条）。
 * 4. **出勤以"是该战役在团成员"为前提**（校验第 6 条）；结束 / 取消战役是**改状态**，不删行。
 *
 * **可见性**（§14.1 判法：不可见 → **40411**）：
 * 店家看自己的战役；玩家看**自己参加的、且还在团（`ACTIVE`）的**——判定只有一处
 * （{@link #requireVisibleCampaign}）。**已退团（`LEFT`）→ 40411**：移出的语义就是"他不再参与"，
 * 还留着能看排期与名单等于没移出（§14.6 裁定 D5b）；但**他的历史对局不回收**
 * （{@link #listMyHistory} 按"有没有成员行"取，含已退团）。
 * 其余人一律 {@link ErrorCode#CAMPAIGN_NOT_FOUND}。写接口是店家专属，在 Controller 上用
 * {@code Roles.SHOP_OR_ADMIN} 挡住玩家（→ 40300），进服务层后再判"是不是我的战役"
 * （不是我的 → 同样 40411——对非归属方这张战役根本不可见，不该用 403 承认它存在）。
 *
 * **本类刻意不发明规则**：所有"契约里没写"的地方都在方法注释里点名，集中汇报给 Lead 裁定。
 */
@Service
public class CampaignService {

    private final CampaignRepository campaignRepository;
    private final CampaignMemberRepository memberRepository;
    private final SessionRepository sessionRepository;
    private final SessionAttendanceRepository attendanceRepository;
    /**
     * 契约 §18 只为一件事注入它：**退团时把该成员的玩家卡置停用**（§18.3 R10）。
     *
     * ⚠️ 依赖方向是单向的：{@link CampaignCharacterService} 依赖本服务（借可见性），
     * 本服务**只注入它的仓储**、绝不注入那个服务——否则两个 bean 互相注入，Spring 起不来。
     */
    private final CampaignCharacterRepository campaignCharacterRepository;

    private final BookshelfRepository bookshelfRepository;
    private final BookshelfScenarioRepository shelfScenarioRepository;
    private final ScenarioService scenarioService;
    /**
     * （批次 159 / 契约 §149.3）战役镜像只读口：剧本名 / 章节名 / 章节校验全部读
     * {@code T_CAMPAIGN_SCENARIO_SNAPSHOT}，不回查 {@code T_SCENARIO} / {@code T_CHAPTER}
     * （业务规则 §90 R2：实际后来新增的章节在战役内不可推进、不可查看）。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignMirrorReader mirror;
    /**
     * 剧本发布时冻结的世界观快照读口（契约 §149.5 / 业务规则 §90 R4）：只读
     * {@code T_SCENARIO_WORLDVIEW_SNAPSHOT}，不新增战役级世界观表、不回查实际世界观。
     */
    private final com.flyfish.prd.worldview.ScenarioWorldviewSnapshotService scenarioWorldviewSnapshotService;
    private final UserRepository userRepository;
    /**
     * （契约 §47.2）：**待审窗口闸门**——结束 / 取消战役、结束 / 取消场次都会改变战役状态，
     * 与战斗行动同一口径，先过 {@code AiPendingGuard}。只调用，不改 ai 包。
     */
    private final AiPendingGuard aiPendingGuard;

    /**
     * （契约 §70.8）：**地图格增减益的物化器**。
     *
     * 依赖方向是单向的：它只依赖仓储（战役 / 章节 / 地图 / 两张增减益表），**不依赖本服务**；
     * 本服务注入它做物化，没有回边，不会成环。
     */
    private final com.flyfish.prd.campaignbuff.MapCellBuffManager mapCellBuffManager;

    /**
     * （契约 §72，D95 战役镜像）：**战役镜像的唯一写入口**。
     *
     * 依赖方向与 {@link #mapCellBuffManager} 同一条纪律：镜像管理器只依赖仓储，
     * 不依赖本服务；本服务只在「建战役 / 推进章节」两个时机调它，没有回边。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager;

    /**
     * **增减益管理器**（批次 81 / D102，契约 §78.3 / §78.4 第 1 条）：战役 `PREPARING → ONGOING`
     * 那一下对全部在用角色挂载一次「被动技能自身行 + 持有物品 HOLD 行」（只挂不结算）。
     *
     * 依赖方向与 {@link #mapCellBuffManager} 同一条纪律：它只依赖 `CampaignBuffService` +
     * `JdbcTemplate`，**不依赖本服务**；本服务注入它，没有回边，不会成环。
     */
    private final com.flyfish.prd.campaignbuff.CampaignBuffManager campaignBuffManager;

    public CampaignService(com.flyfish.prd.campaignsnapshot.CampaignMirrorReader mirror,
                           com.flyfish.prd.worldview.ScenarioWorldviewSnapshotService scenarioWorldviewSnapshotService,
                           CampaignRepository campaignRepository,
                           CampaignMemberRepository memberRepository,
                           SessionRepository sessionRepository,
                           SessionAttendanceRepository attendanceRepository,
                           CampaignCharacterRepository campaignCharacterRepository,
                           BookshelfRepository bookshelfRepository,
                           BookshelfScenarioRepository shelfScenarioRepository,
                           ScenarioService scenarioService,
                           UserRepository userRepository,
                           AiPendingGuard aiPendingGuard,
                           com.flyfish.prd.campaignbuff.MapCellBuffManager mapCellBuffManager,
                           com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager,
                           com.flyfish.prd.campaignbuff.CampaignBuffManager campaignBuffManager) {
        this.mirror = mirror;
        this.scenarioWorldviewSnapshotService = scenarioWorldviewSnapshotService;
        this.campaignRepository = campaignRepository;
        this.memberRepository = memberRepository;
        this.sessionRepository = sessionRepository;
        this.attendanceRepository = attendanceRepository;
        this.campaignCharacterRepository = campaignCharacterRepository;
        this.bookshelfRepository = bookshelfRepository;
        this.shelfScenarioRepository = shelfScenarioRepository;
        this.scenarioService = scenarioService;
        this.userRepository = userRepository;
        this.aiPendingGuard = aiPendingGuard;
        this.mapCellBuffManager = mapCellBuffManager;
        this.campaignSnapshotManager = campaignSnapshotManager;
        this.campaignBuffManager = campaignBuffManager;
    }

    // ---------- 战役 ----------

    /**
     * 建战役：`shop_id` = 当前店家（请求体里没有这一项，也**不可能**替别人开团）。
     *
     * 三道校验，顺序即优先级：**剧本存在**（40401）→ **在我书架上**（40405，校验 2）→
     * **已发布**（40903，校验 15 / Q-22）。先"有没有这个剧本"、再"我能不能开它"、
     * 最后才判状态——错误信息才不会把人引到错的方向。
     */
    @Transactional
    public CampaignDtos.CampaignView create(String shopId, CampaignDtos.CreateCampaignRequest request) {
        ScenarioEntity scenario = scenarioService.requireById(request.scenarioId());   // 40401
        requireScenarioOnMyShelf(shopId, scenario.getScenarioId());                    // 40405（校验 2）
        if (!ContentStatuses.SCENARIO_PUBLISHED.equals(scenario.getStatus())) {        // 40903（校验 15）
            throw new BizException(ErrorCode.SCENARIO_NOT_PUBLISHED,
                    "剧本必须先「已发布」才能开团，当前状态是 " + scenario.getStatus());
        }
        assertPlayerLimit(request.playerLimit());
        assertDateOrder(request.startDate(), request.endDate());

        LocalDateTime now = LocalDateTime.now();
        CampaignEntity campaign = new CampaignEntity();
        campaign.setCampaignId(UserService.newId());
        campaign.setCampaignName(request.campaignName());
        campaign.setShopId(shopId);
        campaign.setScenarioId(scenario.getScenarioId());
        campaign.setStatus(CampaignStatuses.PREPARING);
        campaign.setStartDate(request.startDate());
        campaign.setEndDate(request.endDate());
        campaign.setPlayerLimit(request.playerLimit());
        campaign.setSummary(request.summary());
        // （契约 §64.2）：开团 = 第 1 章；之后只被「结束场次」与「推进章节」两条路抬升（只升不降）。
        campaign.setCurrentChapterNo(1);
        campaign.setRoundNo(1);
        campaign.setRandomSeed(java.util.concurrent.ThreadLocalRandom.current().nextInt());
        campaign.setCreatedAt(now);
        campaign.setUpdatedAt(now);
        campaignRepository.save(campaign);

        // （契约 §72 / 业务规则 §29 R2，D95）：建战役即镜像剧本名 + 全部已发布章节行。
        // （契约 §149.1 / 业务规则 §90 R1，批次 159）：同一时机**一次性冻结全部已发布章节及其地图**
        // ——每章地图 + 全部格子 + 生效落位物化格 + 建筑定义，不再只物化第 1 章。
        // 镜像幂等（唯一键命中即跳过）；空转不报错——镜像不是业务动作，不影响建团成败。
        // ⚠️ 镜像内部走 jdbc（同形制 MapCellBuffManager 的 jdbc 查询），**看不到 JPA 一级缓存**
        // 里尚未 flush 的战役行——先 saveAndFlush，否则镜像侧查不到本战役而空转。
        campaignRepository.saveAndFlush(campaign);
        campaignSnapshotManager.snapshotScenarioIfNeeded(campaign.getCampaignId());
        campaignSnapshotManager.materializeAllChapterMapsIfNeeded(campaign.getCampaignId());

        // （契约 §70.8 / §149.1，批次 159）：建战役即物化**全部镜像章节**的地图格增减益实例行
        // （原先只物化「第 1 章」）。模板之后改动不进战役；逐章物化幂等（唯一键命中即跳过），
        // 章节开放时的既有调用点（raiseCurrentChapterTo / advanceCurrentChapter）保留不变。
        // 遍历的是**镜像章节**（快照表），不回查实际章节（业务规则 §90 R2）。
        for (Integer chapterNo : campaignSnapshotManager.mirroredChapterNos(campaign.getCampaignId())) {
            materializeChapterBuffs(campaign.getCampaignId(), chapterNo);
        }

        return toViews(List.of(campaign)).get(0);
    }

    /**
     * 我的战役：**只返回未结束的**（筹备中 / 进行中，§14.6 明确不让前端自己筛）。
     * 已完结 / 已取消走 {@link #listHistory}。
     */
    @Transactional(readOnly = true)
    public List<CampaignDtos.CampaignView> listMine(String shopId) {
        return toViews(campaignRepository
                .findByShopIdAndStatusInOrderByCreatedAtDesc(shopId, CampaignStatuses.OPEN));
    }

    /**
     * 店家的**历史战役**（用户要的"管理历史战役"）：已完结 ∪ 已取消，
     * 每个团带 `attendanceSummary`——**只统计已结束场次**的出勤（§14.4 明确）。
     */
    @Transactional(readOnly = true)
    public List<CampaignDtos.CampaignHistoryView> listHistory(String shopId) {
        List<CampaignEntity> campaigns = campaignRepository
                .findByShopIdAndStatusInOrderByCreatedAtDesc(shopId, CampaignStatuses.TERMINAL);
        List<CampaignDtos.CampaignView> views = toViews(campaigns);

        List<CampaignDtos.CampaignHistoryView> result = new ArrayList<>(campaigns.size());
        for (int i = 0; i < campaigns.size(); i++) {
            List<SessionEntity> finished = finishedSessionsOf(campaigns.get(i).getCampaignId());
            result.add(CampaignDtos.CampaignHistoryView.of(views.get(i),
                    CampaignDtos.AttendanceSummary.of(attendanceOfSessions(finished))));
        }
        return result;
    }

    /** 详情：**店家或成员**可见，其余人 → 40411。 */
    @Transactional(readOnly = true)
    public CampaignDtos.CampaignView detail(String campaignId, String viewerId) {
        return toViews(List.of(requireVisibleCampaign(campaignId, viewerId))).get(0);
    }

    /**
     * 战役详情里的**只读世界观**（契约 §149.5 / 业务规则 §90 R4；批次 159）。
     *
     * <p>权限与详情同一份可见性：{@link #requireVisibleCampaign} → 别人读 **40411**
     * （不可见即 404，与 §14.1 判法一致）。
     *
     * <p>数据源只有剧本发布时冻结的 {@code T_SCENARIO_WORLDVIEW_SNAPSHOT}：实际世界观改名 / 改正文 /
     * 停用都不影响；剧本发布时没有挂世界观（或历史剧本没有快照）→ {@code null}（接口 {@code data = null}，
     * 不是 404——空态是正常结果）。
     */
    @Transactional(readOnly = true)
    public CampaignDtos.CampaignWorldviewView worldview(String campaignId, String viewerId) {
        CampaignEntity campaign = requireVisibleCampaign(campaignId, viewerId);   // 40411
        if (campaign.getScenarioId() == null) {
            return null;
        }
        return scenarioWorldviewSnapshotService.findByScenarioId(campaign.getScenarioId())
                .map(snapshot -> new CampaignDtos.CampaignWorldviewView(
                        snapshot.getWorldviewId(), snapshot.getWorldviewTitle(),
                        snapshot.getWorldviewContent(), snapshot.getCreatedAt()))
                .orElse(null);
    }

    /**
     * 改名字 / 简介 / 人数上限 / 起止日期（`null` = 不改）。**换剧本改不了**（§14.6）。
     *
     * ❓ 契约没写"历史战役能不能改"——**这里不拦**：用户明确要的是"管理历史战役"，
     * 把改错的日期/简介补回来是管理的正当动作（要冻结历史的话得另定口径）。
     */
    @Transactional
    public CampaignDtos.CampaignView update(String campaignId, String shopId,
                                            CampaignDtos.UpdateCampaignRequest request) {
        CampaignEntity campaign = requireOwned(campaignId, shopId);
        if (request.campaignName() != null) {
            if (request.campaignName().isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "战役名不能为空");
            }
            campaign.setCampaignName(request.campaignName());
        }
        if (request.summary() != null) {
            campaign.setSummary(request.summary());
        }
        if (request.playerLimit() != null) {
            assertPlayerLimit(request.playerLimit());
            campaign.setPlayerLimit(request.playerLimit());
        }
        LocalDate startDate = request.startDate() != null ? request.startDate() : campaign.getStartDate();
        LocalDate endDate = request.endDate() != null ? request.endDate() : campaign.getEndDate();
        assertDateOrder(startDate, endDate);
        campaign.setStartDate(startDate);
        campaign.setEndDate(endDate);
        campaign.setUpdatedAt(LocalDateTime.now());

        return toViews(List.of(campaign)).get(0);
    }

    /**
     * 主持人推进章节（`PUT /api/campaigns/{campaignId}/current-chapter` 契约 §64.2 / ②.3）。
     *
     * 用户第 2 条要求：**不结束场次也能把战役进度往前推**，桌面因此能立刻切到新一章的地图。
     * 这是 {@code current_chapter_no} 的第二条（也是唯一一条可以不经场次的）抬升路径；
     * 第一条是「结束场次写进度章节」，两条都只升不降（{@link #raiseCurrentChapterTo}）。
     *
     * 判定顺序（Lead 2026-11-01 明确，改了顺序相关用例会红）：
     * 归属（不存在 → `40411`；别店店家 → `40302`；玩家 / 无权限 → `40300`）
     * → 待审闸门（`40942`，§47.2：改战役状态的写请求一律先过它）
     * → 闸门：战役必须 `ONGOING`（`40902`，**不是** 40905——那是落位重叠）
     * → 参数（`40000`：必填、正整数、必须真实存在且不超过本剧本最后一章）
     * → 只能往前（`40951`：小于当前值才是"倒回去"，等于当前值是幂等成功）。
     *
     * 幂等分支刻意**不写库**：`updated_at` 不变——"原地推进"不是一次修改，
     * 把它算成修改会让前端看到一次无意义的"最后修改时间"跳动。
     */
    @Transactional
    public CampaignDtos.CurrentChapterView advanceCurrentChapter(String campaignId, String operatorId,
                                                                 Integer chapterNo) {
        CampaignEntity campaign = requireById(campaignId);                    // 40411
        requireCampaignOperator(campaign, operatorId);                        // 40302 / 40300
        // （契约 §47.2）：待审窗口内不得改变战役状态。
        aiPendingGuard.requireClear(campaignId);                              // 40942
        // 契约 ②.3 的闸门是「战役必须 ONGOING」：筹备中（还没开始第一场）与终态都不放行。
        // 为什么不是"终态才拦"：进度推进是给**已经在跑的团**用的；筹备中的团连第一场都没开，
        // 此时往前推进等于把"还没跑过的章"写成已达成，桌面会直接跳图。
        if (!CampaignStatuses.ONGOING.equals(campaign.getStatus())) {         // 40902
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役当前状态是 " + campaign.getStatus() + "，只有进行中（ONGOING）才能推进章节");
        }
        int current = currentChapterNoOf(campaign);
        // （批次 159 / 契约 §149.1 / §149.3）：只认**本战役镜像章节**——实际后来新增的章节
        // 不进战役，推进到它就是 40000（既有语义：本剧本没有这一章）。
        int target = requireChapterNoOfCampaign(chapterNo, campaign.getCampaignId());   // 40000
        if (target < current) {                                              // 40951
            throw new BizException(ErrorCode.CHAPTER_PROGRESS_BACKWARD,
                    "章节进度只能往前推进，当前是第 " + current + " 章，收到第 " + target + " 章");
        }
        if (target > current) {
            campaign.setCurrentChapterNo(target);
            campaign.setUpdatedAt(LocalDateTime.now());
            // （批次 159 / 契约 §149.1 冻结口径）**章节开放不再从实际表补镜像 / 补实例**：
            // 建战役时已一次性物化全部镜像章节的地图（含建筑快照）与格增减益实例，
            // 实际后来新增的章节不进战役，所以这里只抬进度数字。
        }
        return new CampaignDtos.CurrentChapterView(campaign.getCampaignId(), campaign.getCurrentChapterNo());
    }

    /** 战役当前章节序号（列非空，`null` 只是历史数据 / 外部改坏时的兜底，按 1 读）。 */
    private static int currentChapterNoOf(CampaignEntity campaign) {
        return campaign.getCurrentChapterNo() == null ? 1 : campaign.getCurrentChapterNo();
    }

    /**
     * 校验「推进到第几章」：必填、正整数、且**该章存在于本战役的镜像章节**。否则 `40000`。
     *
     * <p>（批次 159 / 契约 §149.1 / §149.3）只认建战役时冻结的镜像章节：
     * 实际后来新增的章节**不进战役**，推进到它就是「本战役没有这一章」。
     * 镜像章节序号可能有空洞（实际摘下 / 重排后冻结的行仍按原序号），所以按存在性判、不按最大值判。
     *
     * @return 命中的章节序号（用镜像里的真实值，不用请求值）
     */
    private int requireChapterNoOfCampaign(Integer chapterNo, String campaignId) {
        if (chapterNo == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "chapterNo 必填");
        }
        if (chapterNo < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "chapterNo 必须是正整数，收到 " + chapterNo);
        }
        List<com.flyfish.prd.campaignsnapshot.CampaignMirrorReader.Chapter> chapters =
                mirror.chapters(campaignId);
        if (chapters.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "这个战役还没有冻结的章节，无处可推进");
        }
        for (com.flyfish.prd.campaignsnapshot.CampaignMirrorReader.Chapter chapter : chapters) {
            if (Integer.valueOf(chapterNo).equals(chapter.chapterNo())) {
                return chapterNo;
            }
        }
        int last = chapters.get(chapters.size() - 1).chapterNo() == null
                ? 0 : chapters.get(chapters.size() - 1).chapterNo();
        throw new BizException(ErrorCode.PARAM_INVALID,
                "本战役只有第 1 ~ " + last + " 章（建战役时冻结的章节），没有第 " + chapterNo + " 章");
    }

    /**
     * 「本战役店家 / 管理员」才可写的判定（契约 §64 新端点专用）。
     *
     * 与其它战役写接口的 {@link #requireOwned} 不同——那里对别店店家给 `40411`（不可见即 404）；
     * 本端点契约明确要求给 `40302`（"别店店家"），因为「推进章节」这个动作对别店店家是**已知存在**
     * 的战役（他从桌面进去的），说"不存在"会把前端引向错误方向。
     * 管理员是特殊的店家（跨表决策 24），可以推进任何战役。
     */
    private void requireCampaignOperator(CampaignEntity campaign, String operatorId) {
        if (campaign.getShopId().equals(operatorId)) {
            return;
        }
        UserEntity operator = userRepository.findById(operatorId).orElse(null);
        if (operator != null && Roles.ADMIN.equals(operator.getUserType())) {
            return;
        }
        if (operator != null && Roles.SHOP.equals(operator.getUserType())) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能推进自己开的战役");     // 40302
        }
        throw new BizException(ErrorCode.FORBIDDEN, "只有本战役的店家 / 管理员能推进章节");   // 40300
    }

    /** 结束战役：状态 → 已完结 + `end_date` = 今天。**改状态，不删行**（约定 2）。 */
    @Transactional
    public CampaignDtos.CampaignView finish(String campaignId, String shopId) {
        return transitToTerminal(campaignId, shopId, CampaignStatuses.COMPLETED);
    }

    /** 取消战役：状态 → 已取消 + `end_date`。与结束同一套守卫。 */
    @Transactional
    public CampaignDtos.CampaignView cancel(String campaignId, String shopId) {
        return transitToTerminal(campaignId, shopId, CampaignStatuses.CANCELLED);
    }

    /**
     * 暂停战役（用户 2026-12-13）：进行中 → 暂停中。
     *
     * 暂停后**所有角色都不能再行动**——闸门在动作链路里按 ONGOING 判（见 CampaignStatuses#canAct），
     * 不是一个独立开关；这样「暂停」只有一份真源，不会出现「状态暂停了但某个动作忘了拦」。
     *
     * 判定顺序与结束 / 取消同一套：归属（40411）→ 待审窗口（40942）→ 状态（40902）。
     * 只允许从 ONGOING 暂停：筹备中的战役本来就不能行动，暂停它没有语义；
     * 终态不可暂停（isTerminal 已在下面拦住）。
     */
    @Transactional
    public CampaignDtos.CampaignView pause(String campaignId, String shopId) {
        return transitPaused(campaignId, shopId, true);
    }

    /** 恢复战役：暂停中 → 进行中。恢复后角色可以继续行动。 */
    @Transactional
    public CampaignDtos.CampaignView resume(String campaignId, String shopId) {
        return transitPaused(campaignId, shopId, false);
    }

    private CampaignDtos.CampaignView transitPaused(String campaignId, String shopId, boolean pause) {
        CampaignEntity campaign = requireOwned(campaignId, shopId);
        // 契约 §47.2 第 1、2 条：待审窗口内任何会改变战役状态的写请求一律 40942。
        // 顺序同 transitToTerminal：归属（40411）→ 闸门（40942）→ 业务状态（40902）。
        aiPendingGuard.requireClear(campaignId);
        String current = campaign.getStatus();
        if (CampaignStatuses.isTerminal(current)) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已经是 " + current + "，不能再" + (pause ? "暂停" : "恢复"));
        }
        String target = pause ? CampaignStatuses.PAUSED : CampaignStatuses.ONGOING;
        if (pause && !CampaignStatuses.ONGOING.equals(current)) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "只有进行中的战役能暂停，当前是 " + current);
        }
        if (!pause && !CampaignStatuses.PAUSED.equals(current)) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "只有暂停中的战役能恢复，当前是 " + current);
        }
        campaign.setStatus(target);
        campaign.setUpdatedAt(LocalDateTime.now());
        return toViews(List.of(campaign)).get(0);
    }

    private CampaignDtos.CampaignView transitToTerminal(String campaignId, String shopId, String target) {
        CampaignEntity campaign = requireOwned(campaignId, shopId);
        // （契约 §47.2 第 1、2 条）：待审窗口内任何会改变战役状态的写请求一律 40942。
        // 顺序按 §47.2 第 3 条：归属（40411）先于闸门，闸门先于其余业务校验（40902）。
        aiPendingGuard.requireClear(campaignId);
        if (CampaignStatuses.isTerminal(campaign.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已经是 " + campaign.getStatus() + "，不能再" +
                            (CampaignStatuses.COMPLETED.equals(target) ? "结束" : "取消"));
        }
        campaign.setStatus(target);
        campaign.setEndDate(LocalDate.now());
        campaign.setUpdatedAt(LocalDateTime.now());
        return toViews(List.of(campaign)).get(0);
    }

    // ---------- 玩家侧（只读） ----------

    /** 我参加的战役：**在团** + 战役还没结束。`myAttendance` 为 null（§14.4）。 */
    @Transactional(readOnly = true)
    public List<CampaignDtos.JoinedCampaignView> listJoined(String userId) {
        List<String> campaignIds = activeCampaignIdsOf(userId);
        if (campaignIds.isEmpty()) {
            return List.of();
        }
        return toJoinedViews(campaignRepository.findByCampaignIdIn(campaignIds).stream()
                .filter(campaign -> CampaignStatuses.OPEN.contains(campaign.getStatus()))
                .sorted((a, b) -> b.getCreatedAt().compareTo(a.getCreatedAt()))
                .toList(), userId, false);
    }

    /**
     * 我的**历史对局**：我**参加过的**（只要有成员行，含已退团——退团不该抹掉打过的那几场）
     * 已完结 / 已取消战役，带 `myAttendance` = **我在其中的出勤**。
     */
    @Transactional(readOnly = true)
    public List<CampaignDtos.JoinedCampaignView> listMyHistory(String userId) {
        List<String> campaignIds = memberRepository.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(CampaignMemberEntity::getCampaignId)
                .distinct()
                .toList();
        if (campaignIds.isEmpty()) {
            return List.of();
        }
        return toJoinedViews(campaignRepository.findByCampaignIdIn(campaignIds).stream()
                .filter(campaign -> CampaignStatuses.TERMINAL.contains(campaign.getStatus()))
                .sorted((a, b) -> b.getUpdatedAt().compareTo(a.getUpdatedAt()))
                .toList(), userId, true);
    }

    /**
     * 我在这一场里的出勤。
     *
     * **没记过就返回 `status = null` 的 200**（不是 404）：与店家侧
     * `GET /sessions/{id}/attendance` 的"还没记的人 status = null"是同一个表达，
     * 前端才能显示"未记录"而不是把页面打成错误页（§14.6 的意图）。
     * 看不到这一场（不是这个战役的店家 / 成员）→ 40411。
     */
    @Transactional(readOnly = true)
    public CampaignDtos.MyAttendanceView myAttendance(String sessionId, String userId) {
        SessionEntity session = requireSession(sessionId);
        requireVisibleCampaign(session.getCampaignId(), userId);
        String status = attendanceRepository.findBySessionIdAndUserId(sessionId, userId)
                .map(SessionAttendanceEntity::getStatus)
                .orElse(null);
        return new CampaignDtos.MyAttendanceView(session.getSessionId(), session.getSessionNo(),
                status, session.getPlannedStartAt());
    }

    // ---------- 成员 ----------

    /**
     * 拉人进战役。**只有该战役的店家能拉**（用户明确口径）；**目标必须是玩家**；
     * **不做玩家自助报名**（没有"我加入"的接口，这是有意的）。
     *
     * （D40，应用层校验第 43 条 / 契约 §29.3）：目标玩家必须与该战役店家**同组**，
     * 否则 `40925`。**两侧 group 都为 NULL 视为同组**——这是为历史数据与既有测试账号
     * （它们走 `userService.createUser` 造，没有分组）留的兼容分支；**只有一侧为 NULL 是不同组**，
     * NULL 不是通配符。判定见 {@link #sameShopGroup}。
     *
     * 重复拉 → **40912**。"重复"指**他还在这团**（`ACTIVE`）：一个已退团的人再被拉回来，
     * 是**复用那一行**改回在团——唯一约束 `(campaign_id,user_id)` 不允许插新行
     * （与"下架后再上架"同一类 upsert），否则这一团就成了"退一次就永远回不来"的死路。
     */
    @Transactional
    public CampaignDtos.CampaignMemberView addMember(String campaignId, String shopId, String targetUserId) {
        CampaignEntity campaign = requireOwned(campaignId, shopId);
        if (CampaignStatuses.isTerminal(campaign.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已经是 " + campaign.getStatus() + "，不能再拉人");
        }
        UserEntity target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "用户不存在"));
        if (!Roles.PLAYER.equals(target.getUserType())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "只能拉玩家账号进战役");
        }
        // 校验第 43 条：目标玩家必须与该战役店家同组（两侧 NULL 视为同组，见方法注释）
        UserEntity shop = userRepository.findById(campaign.getShopId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "战役店家不存在"));
        if (!sameShopGroup(shop, target)) {
            throw new BizException(ErrorCode.SHOP_GROUP_MISMATCH);
        }

        LocalDateTime now = LocalDateTime.now();
        CampaignMemberEntity member = memberRepository
                .findByCampaignIdAndUserId(campaignId, targetUserId)
                .orElse(null);
        if (member != null && MemberStatuses.ACTIVE.equals(member.getStatus())) {
            throw new BizException(ErrorCode.CAMPAIGN_MEMBER_EXISTS);
        }
        if (member == null) {
            member = new CampaignMemberEntity();
            member.setMemberId(UserService.newId());
            member.setCampaignId(campaignId);
            member.setUserId(targetUserId);
            member.setCreatedAt(now);
        }
        member.setStatus(MemberStatuses.ACTIVE);
        member.setUpdatedAt(now);
        try {
            memberRepository.saveAndFlush(member);
        } catch (DataIntegrityViolationException ex) {
            // 并发下"先查后插"可能双双通过：唯一约束才是最终防线（与章节序号同一套处理）
            throw new BizException(ErrorCode.CAMPAIGN_MEMBER_EXISTS);
        }
        return CampaignDtos.CampaignMemberView.of(member, target.getLoginName(), target.getNickname());
    }

    /**
     * 应用层校验第 43 条（契约 §29）：**同组**判定，且**两侧都为 NULL 视为同组**。
     *
     * 为什么 NULL 兼容不是"偷懒"：分组是（契约 §29）才有的，历史用户行与既有测试造出来的账号
     * 都是 NULL；若无条件把 NULL 当不同组，升级后会有一大批老账号突然拉不进任何战役。
     * 但**只有一侧为 NULL 仍是不同组**——NULL 不是通配符，真实注册 / 建店家都强制选组
     * （校验第 42 条），所以「店家有组、玩家没组」只可能是数据异常，拒绝才是对的。
     */
    private static boolean sameShopGroup(UserEntity shop, UserEntity player) {
        String shopGroup = shop.getGroupId();
        String playerGroup = player.getGroupId();
        if (shopGroup == null && playerGroup == null) {
            return true;
        }
        return shopGroup != null && shopGroup.equals(playerGroup);
    }

    /**
     * 成员列表（含登录名与昵称）。**店家或成员**可见；
     * **已退团的行也返回**（状态里有"已退团"，店家要看得见谁退过、玩家看得见谁走了）。
     */
    @Transactional(readOnly = true)
    public List<CampaignDtos.CampaignMemberView> listMembers(String campaignId, String viewerId) {
        requireVisibleCampaign(campaignId, viewerId);
        List<CampaignMemberEntity> members = memberRepository.findByCampaignIdOrderByCreatedAtAsc(campaignId);
        Map<String, UserEntity> users = usersOf(members.stream().map(CampaignMemberEntity::getUserId).toList());
        return members.stream()
                .map(member -> {
                    UserEntity user = users.get(member.getUserId());
                    return CampaignDtos.CampaignMemberView.of(member,
                            user == null ? null : user.getLoginName(),
                            user == null ? null : user.getNickname());
                })
                .toList();
    }

    /**
     * 移出成员：状态 → 已退团，**不删行**（约定 2）。已经退过 → 40902。
     *
     * **顺带把该成员在本战役的玩家卡全部置 `INACTIVE`**（§18.3 R10，契约 §18 补）：
     * 校验 14 只看"未结束战役里的 `ACTIVE` 行"，而退团者已经**看不到这个战役**
     * （{@link #requireVisibleCampaign} → 40411），**没法自行停用**——不自动停用，
     * 他的卡就被一个他已看不见的战役永久占住。
     *
     * ⚠️ 这里**调仓储的一条批量 update**，不是调 {@link CampaignCharacterService}：
     * 那个服务依赖本服务的可见性，再反向注入就成了循环依赖。
     *
     * ❓ "已完结 / 已取消的战役能不能移人"契约没写：这里拦（→ 40902），理由是
     * 终结态的成员名单是历史对局的一部分（Q-18 未定，先按不退历史的读法）。
     */
    @Transactional
    public CampaignDtos.CampaignMemberView removeMember(String campaignId, String shopId, String memberId) {
        CampaignEntity campaign = requireOwned(campaignId, shopId);
        if (CampaignStatuses.isTerminal(campaign.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已经是 " + campaign.getStatus() + "，成员名单冻结");
        }
        CampaignMemberEntity member = memberRepository.findById(memberId)
                .filter(row -> row.getCampaignId().equals(campaignId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "这个成员不在该战役里"));
        if (!MemberStatuses.ACTIVE.equals(member.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED, "这个人已经退团了");
        }
        LocalDateTime now = LocalDateTime.now();
        member.setStatus(MemberStatuses.LEFT);
        member.setUpdatedAt(now);
        // R10：只停用**玩家卡**——店家的 NPC 卡不随某个玩家的去留而变（`character_kind` 在卡上）
        campaignCharacterRepository.deactivatePlayerCardsOf(campaignId, member.getUserId(),
                CharacterKinds.PLAYER, CampaignCharacterStatuses.INACTIVE, now);
        UserEntity user = userRepository.findById(member.getUserId()).orElse(null);
        return CampaignDtos.CampaignMemberView.of(member,
                user == null ? null : user.getLoginName(),
                user == null ? null : user.getNickname());
    }

    // ---------- 场次 ----------

    /** 排一场：`session_no` = 该战役已有最大 + 1（服务端给，请求体里没有）。 */
    @Transactional
    public CampaignDtos.SessionView createSession(String campaignId, String shopId,
                                                  CampaignDtos.CreateSessionRequest request) {
        CampaignEntity campaign = requireOwned(campaignId, shopId);
        if (CampaignStatuses.isTerminal(campaign.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已经是 " + campaign.getStatus() + "，不能再排场次");
        }
        int nextNo = sessionRepository.findFirstByCampaignIdOrderBySessionNoDesc(campaignId)
                .map(last -> last.getSessionNo() + 1)
                .orElse(1);

        LocalDateTime now = LocalDateTime.now();
        SessionEntity session = new SessionEntity();
        session.setSessionId(UserService.newId());
        session.setCampaignId(campaignId);
        session.setSessionNo(nextNo);
        session.setPlannedStartAt(request.plannedStartAt());
        session.setPlannedEndAt(request.plannedEndAt());
        session.setStatus(SessionStatuses.PLANNED);
        session.setCreatedAt(now);
        session.setUpdatedAt(now);
        try {
            sessionRepository.saveAndFlush(session);
        } catch (DataIntegrityViolationException ex) {
            // 唯一约束 (campaign_id, session_no)：并发下"取最大 +1"可能撞车
            throw new BizException(ErrorCode.CONFLICT, "该战役下已存在这个场次序号，请重试");
        }
        return CampaignDtos.SessionView.of(session, null);
    }

    /** 场次列表。**店家或在团成员**可见（已退团者 40411，§14.6 D5b）。 */
    @Transactional(readOnly = true)
    public List<CampaignDtos.SessionView> listSessions(String campaignId, String viewerId) {
        requireVisibleCampaign(campaignId, viewerId);
        return toSessionViews(sessionRepository.findByCampaignIdOrderBySessionNoAsc(campaignId));
    }

    /**
     * 改场次：计划起止时间 / 纪要（`null` = 不改）。
     * ❓ 契约没写"已结束 / 已取消的场次能不能改"：这里**不拦**——补一句纪要、
     * 修一个记错的时间都是正当动作，而拦了也没有可依据的口径。
     */
    @Transactional
    public CampaignDtos.SessionView updateSession(String sessionId, String shopId,
                                                  CampaignDtos.UpdateSessionRequest request) {
        SessionEntity session = requireOwnedSession(sessionId, shopId);
        if (request.plannedStartAt() != null) {
            session.setPlannedStartAt(request.plannedStartAt());
        }
        if (request.plannedEndAt() != null) {
            session.setPlannedEndAt(request.plannedEndAt());
        }
        if (request.summary() != null) {
            session.setSummary(request.summary());
        }
        session.setUpdatedAt(LocalDateTime.now());
        return toSessionViews(List.of(session)).get(0);
    }

    /**
     * 开始本场：写 `actual_start_at`。**状态仍是 `PLANNED`**（§14.6：`SESSION_STATUS`
     * 没有"进行中"，界面靠"开始了没结束"自己加标签）。
     *
     * 顺带把战役从**筹备中**推到**进行中**（状态图里的「筹备中 → 进行中」没有别的落点，
     * "开始一场"是唯一的触发动作）；已经是进行中 / 终态的战役不动。
     */
    @Transactional
    public CampaignDtos.SessionView startSession(String sessionId, String shopId) {
        SessionEntity session = requireOwnedSession(sessionId, shopId);
        requirePlanned(session, "开始");
        session.setActualStartAt(LocalDateTime.now());
        session.setUpdatedAt(LocalDateTime.now());

        CampaignEntity campaign = requireById(session.getCampaignId());
        if (CampaignStatuses.PREPARING.equals(campaign.getStatus())) {
            campaign.setStatus(CampaignStatuses.ONGOING);
            campaign.setUpdatedAt(LocalDateTime.now());
            // （契约 §78.4 第 1 条 / 业务规则 §35 R3）：战役开始 = 第一个「回合开始」——
            // 对全部在用角色挂载「被动技能自身行（无限 -1）」+「持有物品自身 HOLD 行」，
            // **只挂不结算**（首回合的结算等各角色自己的行动回合开始）。
            campaignBuffManager.onCampaignStarted(campaign.getCampaignId());
        }
        return toSessionViews(List.of(session)).get(0);
    }

    /**
     * 结束本场：`actual_end_at` + **进度章节** + 本场纪要。
     *
     * 进度章节必须**属于该战役的剧本**（校验第 5 条）——对这个战役而言它就是"不存在的章节"，
     * 所以给 **40402**。章节与纪要都可选（§14.6）：不传就是"本场没推进 / 没写纪要"。
     *
     * **（契约 §47.2 第 2 条）**：结束场次也改变战役状态，待审窗口内 → `40942`。
     * 顺序：归属（`40400` / `40411`）→ 闸门 → 其余业务校验（`40902` / `40402`）。
     */
    @Transactional
    public CampaignDtos.SessionView finishSession(String sessionId, String shopId,
                                                  CampaignDtos.FinishSessionRequest request) {
        SessionEntity session = requireOwnedSession(sessionId, shopId);   // 40400 / 40411
        CampaignEntity campaign = requireById(session.getCampaignId());
        // （契约 §47.2）：待审窗口内任何会改变战役状态的写请求一律 40942。
        aiPendingGuard.requireClear(campaign.getCampaignId());
        requirePlanned(session, "结束");                                   // 40902
        if (request.progressChapterId() != null && !request.progressChapterId().isBlank()) {
            com.flyfish.prd.campaignsnapshot.CampaignMirrorReader.Chapter progressChapter =
                    requireMirrorChapterOf(campaign.getCampaignId(), request.progressChapterId());
            session.setProgressChapterId(request.progressChapterId());
            // （契约 §64.2 第 1 条）：写了进度章节就**同事务**把战役当前章节抬到该章（只升不降）。
            // 这是（契约 §41）「结束场次推进」的落点，原来的推导来源（最新已结束场次）改成本列后行为不变，
            // 但「主持人推进章节」才能与它共用同一个真源。
            raiseCurrentChapterTo(campaign, progressChapter.chapterNo());
        }
        if (request.summary() != null) {
            session.setSummary(request.summary());
        }
        session.setStatus(SessionStatuses.FINISHED);
        session.setActualEndAt(LocalDateTime.now());
        session.setUpdatedAt(LocalDateTime.now());
        return toSessionViews(List.of(session)).get(0);
    }

    /** 取消本场：计划中 → 已取消。已经结束 / 已取消 → 40902。待审窗口内 → 40942（契约 §47，§47.2）。 */
    @Transactional
    public CampaignDtos.SessionView cancelSession(String sessionId, String shopId) {
        SessionEntity session = requireOwnedSession(sessionId, shopId);   // 40400 / 40411
        // （契约 §47.2）：与 end 同一闸门；顺序同 finishSession。
        aiPendingGuard.requireClear(session.getCampaignId());
        requirePlanned(session, "取消");                                   // 40902
        session.setStatus(SessionStatuses.CANCELLED);
        session.setUpdatedAt(LocalDateTime.now());
        return toSessionViews(List.of(session)).get(0);
    }

    /**
     * 一个"计划中"的场次才允许开始 / 结束 / 取消。
     *
     * 注意**开始过的场次状态仍是 `PLANNED`**（§14.6），所以"开始 → 结束"这条路是通的；
     * 结束过的再结束、取消过的再取消都落在这条守卫上（40902）。
     */
    private void requirePlanned(SessionEntity session, String action) {
        if (!SessionStatuses.PLANNED.equals(session.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "场次当前状态是 " + session.getStatus() + "，不能" + action);
        }
    }

    // ---------- 出勤 ----------

    /**
     * 某一场的出勤名单（**店家侧**，§14.6 新增）：列出该战役**在团成员**，
     * **这一场还没记的人 `status = null`**。
     *
     * ❓ 名单以**在团成员**为准（§14.6 原话）：已经退团的人，即使库里还有他的出勤行，
     * 也不再出现在这份名单里（他的行还在，只是这份"当前名单"不含他）。
     */
    @Transactional(readOnly = true)
    public List<CampaignDtos.AttendanceView> listAttendance(String sessionId, String shopId) {
        SessionEntity session = requireOwnedSession(sessionId, shopId);
        return attendanceRoster(session);
    }

    /**
     * 批量记出勤：`status` 只收四个码值；`userId` **必须是这个战役的在团成员**（校验第 6 条）。
     *
     * 与地图格子同一套写法：**先整批校验、再落值**——任何一条不合法都整批拒绝，
     * 不会出现"前两个人的出勤写进去了、第三个人报错"的半截状态。
     * 按 `(session_id, user_id)` upsert（唯一约束决定不能插新行）。
     * **返回保存后的全量名单**（§14.6），与 GET 同一个形状。
     */
    @Transactional
    public List<CampaignDtos.AttendanceView> recordAttendance(String sessionId, String shopId,
                                                              List<CampaignDtos.AttendanceEntry> records) {
        SessionEntity session = requireOwnedSession(sessionId, shopId);
        if (!records.isEmpty()) {
            Set<String> activeUserIds = new HashSet<>();
            memberRepository
                    .findByCampaignIdAndStatusOrderByCreatedAtAsc(session.getCampaignId(), MemberStatuses.ACTIVE)
                    .forEach(member -> activeUserIds.add(member.getUserId()));

            // ---- 第一段：整批校验 ----
            for (CampaignDtos.AttendanceEntry entry : records) {
                if (!AttendanceStatuses.isValid(entry.status())) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "出勤状态只接受 " + AttendanceStatuses.ALL + "，收到 " + entry.status());
                }
                if (!activeUserIds.contains(entry.userId())) {
                    throw new BizException(ErrorCode.PARAM_INVALID,
                            "用户 " + entry.userId() + " 不是这个战役的在团成员，不能记出勤");
                }
            }

            // ---- 第二段：落值 ----
            Map<String, SessionAttendanceEntity> byUser = new HashMap<>();
            for (SessionAttendanceEntity record
                    : attendanceRepository.findBySessionIdOrderByCreatedAtAsc(sessionId)) {
                byUser.put(record.getUserId(), record);
            }
            LocalDateTime now = LocalDateTime.now();
            for (CampaignDtos.AttendanceEntry entry : records) {
                SessionAttendanceEntity record = byUser.get(entry.userId());
                if (record == null) {
                    record = new SessionAttendanceEntity();
                    record.setAttendanceId(UserService.newId());
                    record.setSessionId(sessionId);
                    record.setUserId(entry.userId());
                    record.setCreatedAt(now);
                    byUser.put(entry.userId(), record);
                }
                record.setStatus(entry.status());
                record.setUpdatedAt(now);
                attendanceRepository.save(record);
            }
        }
        return attendanceRoster(session);
    }

    /** 名单 = 在团成员 × 这一场的出勤行；没记的行用 {@code status = null} 占位。 */
    private List<CampaignDtos.AttendanceView> attendanceRoster(SessionEntity session) {
        List<CampaignMemberEntity> activeMembers = memberRepository
                .findByCampaignIdAndStatusOrderByCreatedAtAsc(session.getCampaignId(), MemberStatuses.ACTIVE);
        Map<String, SessionAttendanceEntity> recorded = new HashMap<>();
        for (SessionAttendanceEntity record
                : attendanceRepository.findBySessionIdOrderByCreatedAtAsc(session.getSessionId())) {
            recorded.put(record.getUserId(), record);
        }
        Map<String, UserEntity> users = usersOf(activeMembers.stream()
                .map(CampaignMemberEntity::getUserId).toList());

        List<CampaignDtos.AttendanceView> roster = new ArrayList<>(activeMembers.size());
        for (CampaignMemberEntity member : activeMembers) {
            UserEntity user = users.get(member.getUserId());
            String loginName = user == null ? null : user.getLoginName();
            String nickname = user == null ? null : user.getNickname();
            SessionAttendanceEntity record = recorded.get(member.getUserId());
            roster.add(record == null
                    ? CampaignDtos.AttendanceView.unrecorded(session.getSessionId(), member.getUserId(),
                            loginName, nickname)
                    : CampaignDtos.AttendanceView.of(record, loginName, nickname));
        }
        return roster;
    }

    // ---------- 校验 ----------

    /**
     * **应用层校验第 2 条**：这个剧本必须挂在这个店家的一张书架上，且那一条是**上架**状态
     * （§14.6：已下架不算）。
     *
     * 刻意不用"剧本是我创建的"代替：**别人分享给我上架的剧本，我照样能开团**；
     * 反过来，我自己创作的剧本只要没上架就不能开团——书架是"我现在在卖什么"的清单，
     * 不是"我历史上写过什么"。
     *
     * （契约 §34.2 第 2 行 / D43-③ / Q-58）：条目上架还不够，**命中的书架必须是启用状态**；
     * 三种情形分开报，前端才知道往哪修：
     * - 命中「启用书架 + SHELVED 条目」→ 通过（同一剧本同时在启用 / 停用书架上时也算通过）；
     * - 有 SHELVED 条目、但命中的书架**全部停用** → `40931`（去启用书架）；
     * - 压根没有 SHELVED 条目 → 维持 `40405`（去上架剧本，区别于「书架上根本没有」）。
     *
     * 只在**建战役**时判：已在进行的战役不受书架后续停用影响（§34.7 效力边界②）。
     */
    private void requireScenarioOnMyShelf(String shopId, String scenarioId) {
        boolean shelvedOnDisabledShelf = false;
        for (BookshelfEntity shelf : bookshelfRepository.findByShopIdOrderByCreatedAtAsc(shopId)) {
            Optional<BookshelfScenarioEntity> entry = shelfScenarioRepository
                    .findByBookshelfIdAndScenarioId(shelf.getBookshelfId(), scenarioId);
            if (entry.isEmpty() || !ShelfStatuses.SHELF_SHELVED.equals(entry.get().getStatus())) {
                continue;
            }
            // 上架条目落在**启用**的书架上才算"能开新团"
            if (ShelfStatuses.BOOKSHELF_ENABLED.equals(shelf.getStatus())) {
                return;
            }
            shelvedOnDisabledShelf = true;
        }
        if (shelvedOnDisabledShelf) {
            throw new BizException(ErrorCode.BOOKSHELF_DISABLED);
        }
        throw new BizException(ErrorCode.SHELF_ENTRY_NOT_FOUND, "这个剧本不在你的书架上，不能开团");
    }

    /**
     * 进度章节必须属于这个战役的剧本（校验第 5 条）。
     *
     * 契约 §64 起把命中的章节行**返回**给调用方：结束场次要拿它的 `chapter_no` 抬战役当前章节
     * （同一件事只查一次，别让调用方再查第二遍）。
     */
    private com.flyfish.prd.campaignsnapshot.CampaignMirrorReader.Chapter requireMirrorChapterOf(
            String campaignId, String chapterId) {
        // （批次 159 / 契约 §149.3）：进度章节必须是**本战役镜像章节**；实际章节被删 / 重排 /
        // 后来新增都不影响判定（战役只认冻结副本）。
        com.flyfish.prd.campaignsnapshot.CampaignMirrorReader.Chapter chapter =
                mirror.chapterOfId(campaignId, chapterId);
        if (chapter == null) {
            throw new BizException(ErrorCode.CHAPTER_NOT_FOUND,
                    "进度章节不存在或不属于这个战役（战役只认建团时冻结的章节）");
        }
        return chapter;
    }

    /**
     * 把战役的「当前进度章节」抬到 `chapterNo`：**取 `max(现值, 该章序号)`，只升不降**（契约 §64.2）。
     *
     * 为什么只升不降：进度是给玩家看的事实（"这个团打到第几章了"），它不该被一次结束场次或
     * 一条过期请求倒回去。要往前推只能走 {@link #advanceCurrentChapter}，那个端点自己拒绝倒退（`40951`）。
     *
     * `chapterNo` 为空（数据被外力改坏）时不动——宁可保持现值，也不把进度写成一个不知道是什么的数。
     */
    private void raiseCurrentChapterTo(CampaignEntity campaign, Integer chapterNo) {
        if (chapterNo == null) {
            return;
        }
        int current = campaign.getCurrentChapterNo() == null ? 1 : campaign.getCurrentChapterNo();
        if (chapterNo > current) {
            campaign.setCurrentChapterNo(chapterNo);
            // （批次 159 / 契约 §149.1 冻结口径）章节开放不再补镜像 / 补实例：
            // 建战役时已一次性冻结全部镜像章节（地图 + 建筑 + 格增减益实例），之后只抬进度数字。
            // 只升不降沿（契约 §64）口径：章节进度倒退时不回收已物化的实例行（回收会凭空产生"负回合"）。
        }
    }

    /**
     * 单章物化的唯一调用形状（**只有建战役一次性冻结**经它）。
     *
     * <p>（批次 159 / 契约 §149.1）不再有「章节开放时补镜像」的调用点：建战役时已对全部镜像章节
     * 调用本方法；之后实际新增章节不进战役，开放新章只抬进度数字。
     */
    private void materializeChapterBuffs(String campaignId, int chapterNo) {
        mapCellBuffManager.materializeChapter(campaignId, chapterNo);
        // （契约 §72 / 业务规则 §29 R2，D95）：同一时机镜像该章地图（含格子与生效落位物化格）。
        // 与增减益物化共用「第 1 章 / 新开放章各一次」的节奏；幂等由快照唯一键保证。
        campaignSnapshotManager.materializeMapIfNeeded(campaignId, chapterNo);
    }

    private void assertPlayerLimit(Integer playerLimit) {
        if (playerLimit != null && playerLimit < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "人数上限不能为负");
        }
    }

    /**
     * ❓ 契约没写"结团日期不能早于开团日期"——这里判一次（40000）：两个日期都给了还倒着，
     * 是明确的输入错误，放过去只会在历史列表里显示成负时长。
     */
    private void assertDateOrder(LocalDate startDate, LocalDate endDate) {
        if (startDate != null && endDate != null && endDate.isBefore(startDate)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "结团日期不能早于开团日期");
        }
    }

    /**
     * 取战役并断言"这是我开的"。**不是我的 → 40411**（不是 40302）：战役对非归属方不可见，
     * 而 §14.1 的判法是「不可见 → 404」。玩家连写接口都进不来（Controller 上 40300）。
     */
    private CampaignEntity requireOwned(String campaignId, String shopId) {
        CampaignEntity campaign = campaignRepository.findById(campaignId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_NOT_FOUND));
        if (!campaign.getShopId().equals(shopId)) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);
        }
        return campaign;
    }

    /**
     * **读接口唯一的可见性入口**：店家（自己开的战役）或**在团成员**可见，其余人一律 **40411**。
     *
     * 四个读口子全部走它：详情、成员名单、场次列表、`attendance/me`——**只有这一处判定**，
     * 口径不可能在四个端点之间漂移。
     *
     * ⚠️ **在团**是关键（§14.6 裁定 D5b）：**已退团者（`LEFT`）看不到**详情 / 名单 / 排期，
     * 否则"移出成员"这个动作等于没做（他还留在群里看排期）。
     * 但**历史数据不回收**：「我的历史对局」`/joined/history` 走
     * {@link #listMyHistory} 的"有没有成员行"口径，退团者照样看得到他打过的那几场与自己的出勤。
     *
     * ⚠️ （契约 §18）起**放宽为包内可见**（不加 `public`）：角色卡服务
     * （{@code CampaignCharacterService}）的 5 个端点**也用它**做 R1 判定——
     * §18.3 R1 明写"判定必须复用，不得写第二份实现"，两份实现迟早漂移。
     *
     * ⚠️ **（契约 §70.7）起改回 `public`**：战役增减益模块（`campaignbuff` 包）的列表端点
     * 也要判"能不能看这个战役"，同样只能复用这一份实现。放宽可见性而不是在那边再写一份
     * `shop_id / 在团成员` 的判定——那正是上面这条纪律要禁止的事。
     */
    @Transactional(readOnly = true)
    public CampaignEntity requireVisibleCampaign(String campaignId, String viewerId) {
        CampaignEntity campaign = campaignRepository.findById(campaignId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_NOT_FOUND));
        if (campaign.getShopId().equals(viewerId) || isActiveMember(campaignId, viewerId)) {
            return campaign;
        }
        throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);
    }

    /**
     * 是不是这个战役的**在团**成员——"能看什么"的统一判据。
     *
     * ⚠️ （契约 §18）起**放宽为包内可见**：角色卡服务用它判"玩家能不能把玩家卡放进这个战役"
     * （§18.3 R3 / 校验 18），同样是"只此一份实现"。
     */
    boolean isActiveMember(String campaignId, String userId) {
        return memberRepository.existsByCampaignIdAndUserIdAndStatus(campaignId, userId, MemberStatuses.ACTIVE);
    }

    private CampaignEntity requireById(String campaignId) {
        return campaignRepository.findById(campaignId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_NOT_FOUND));
    }

    /**
     * 取场次。❓ 不存在的 sessionId 给 **40400**（通用的"资源不存在"）而不是 40411
     * （那个码的定义是"**战役**不存在或不可见"）；而"别人的场次"会经过
     * {@link #requireOwned} 拿到 **40411** —— 两种情形在码上可区分。
     */
    private SessionEntity requireSession(String sessionId) {
        return sessionRepository.findById(sessionId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "场次不存在"));
    }

    /** 取场次并断言"它属于我开的战役"——场次的写权限全部来自它所属的战役。 */
    private SessionEntity requireOwnedSession(String sessionId, String shopId) {
        SessionEntity session = requireSession(sessionId);
        requireOwned(session.getCampaignId(), shopId);
        return session;
    }

    // ---------- 装配（批量取名字与计数，绝不 N+1 到前端） ----------

    /**
     * 战役视图。`memberCount` 只数**在团**；`sessionCount` 数全部场次
     * （含已取消——"我们排过几场"是事实）；`nextSessionAt` = 计划中场次里最早的计划开始时间。
     */
    private List<CampaignDtos.CampaignView> toViews(List<CampaignEntity> campaigns) {
        if (campaigns.isEmpty()) {
            return List.of();
        }
        List<String> campaignIds = campaigns.stream().map(CampaignEntity::getCampaignId).toList();
        // （批次 159 / 契约 §149.3）剧本名读**战役镜像**（T_CAMPAIGN_SCENARIO_SNAPSHOT 剧本级行），
        // 实际剧本改名 / 归档后战役照常显示冻结时的名字。
        Map<String, String> scenarioNames = mirror.scenarioNamesOfCampaigns(campaignIds);

        Map<String, Long> activeMembers = new HashMap<>();
        for (CampaignMemberEntity member : memberRepository.findByCampaignIdIn(campaignIds)) {
            if (MemberStatuses.ACTIVE.equals(member.getStatus())) {
                activeMembers.merge(member.getCampaignId(), 1L, Long::sum);
            }
        }
        Map<String, List<SessionEntity>> sessionsByCampaign = new HashMap<>();
        for (SessionEntity session : sessionRepository.findByCampaignIdInOrderBySessionNoAsc(campaignIds)) {
            sessionsByCampaign.computeIfAbsent(session.getCampaignId(), key -> new ArrayList<>()).add(session);
        }

        List<CampaignDtos.CampaignView> views = new ArrayList<>(campaigns.size());
        for (CampaignEntity campaign : campaigns) {
            List<SessionEntity> sessions = sessionsByCampaign.getOrDefault(campaign.getCampaignId(), List.of());
            views.add(new CampaignDtos.CampaignView(
                    campaign.getCampaignId(), campaign.getCampaignName(), campaign.getShopId(),
                    campaign.getScenarioId(), scenarioNames.get(campaign.getCampaignId()),
                    campaign.getStatus(), campaign.getStartDate(), campaign.getEndDate(),
                    campaign.getPlayerLimit(), campaign.getSummary(),
                    activeMembers.getOrDefault(campaign.getCampaignId(), 0L),
                    sessions.size(), nextSessionAt(sessions),
                    campaign.getCreatedAt(), campaign.getUpdatedAt(),
                    // 契约 §64（契约 ②.5）：管理页的「推进章节」弹窗要真值，不能按"最新场次进度"自己推
                    campaign.getCurrentChapterNo()));
        }
        return views;
    }

    /** 下一场 = **计划中**场次里 `planned_start_at` 最早的一个；没有（或都没填时间）则 null。 */
    private LocalDateTime nextSessionAt(List<SessionEntity> sessions) {
        LocalDateTime earliest = null;
        for (SessionEntity session : sessions) {
            if (!SessionStatuses.PLANNED.equals(session.getStatus())
                    || session.getPlannedStartAt() == null) {
                continue;
            }
            if (earliest == null || session.getPlannedStartAt().isBefore(earliest)) {
                earliest = session.getPlannedStartAt();
            }
        }
        return earliest;
    }

    /**
     * 玩家侧视图（§14.4 `JoinedCampaignView`）：多带 `shopName`（店家的昵称）；
     * `myAttendance` 只在历史对局时给值。
     */
    private List<CampaignDtos.JoinedCampaignView> toJoinedViews(List<CampaignEntity> campaigns,
                                                                String userId,
                                                                boolean withMyAttendance) {
        if (campaigns.isEmpty()) {
            return List.of();
        }
        List<String> campaignIds = campaigns.stream().map(CampaignEntity::getCampaignId).toList();
        // （批次 159 / 契约 §149.3）剧本名读战役镜像（与 toViews 同一份口径）。
        Map<String, String> scenarioNames = mirror.scenarioNamesOfCampaigns(campaignIds);
        Map<String, UserEntity> shops = usersOf(campaigns.stream().map(CampaignEntity::getShopId).toList());

        Map<String, Long> activeMembers = new HashMap<>();
        for (CampaignMemberEntity member : memberRepository.findByCampaignIdIn(campaignIds)) {
            if (MemberStatuses.ACTIVE.equals(member.getStatus())) {
                activeMembers.merge(member.getCampaignId(), 1L, Long::sum);
            }
        }
        Map<String, List<SessionEntity>> sessionsByCampaign = new HashMap<>();
        for (SessionEntity session : sessionRepository.findByCampaignIdInOrderBySessionNoAsc(campaignIds)) {
            sessionsByCampaign.computeIfAbsent(session.getCampaignId(), key -> new ArrayList<>()).add(session);
        }

        List<CampaignDtos.JoinedCampaignView> views = new ArrayList<>(campaigns.size());
        for (CampaignEntity campaign : campaigns) {
            List<SessionEntity> sessions = sessionsByCampaign.getOrDefault(campaign.getCampaignId(), List.of());
            CampaignDtos.AttendanceSummary myAttendance = null;
            if (withMyAttendance) {
                // 与店家的 attendanceSummary **同一口径**（§14.6 裁定）：只数**已结束**场次——
                // `/joined/history` 是"历史对局"，取消 / 计划中的场次不是对局。
                // 两处口径若不一致，下次一定有人问"为什么差一场"。
                myAttendance = CampaignDtos.AttendanceSummary.of(attendanceOfSessions(finishedOnly(sessions)).stream()
                        .filter(record -> record.getUserId().equals(userId))
                        .toList());
            }
            UserEntity shop = shops.get(campaign.getShopId());
            views.add(new CampaignDtos.JoinedCampaignView(
                    campaign.getCampaignId(), campaign.getCampaignName(), campaign.getStatus(),
                    campaign.getScenarioId(), scenarioNames.get(campaign.getCampaignId()),
                    campaign.getShopId(), shop == null ? null : shop.getNickname(),
                    activeMembers.getOrDefault(campaign.getCampaignId(), 0L), sessions.size(),
                    campaign.getStartDate(), campaign.getEndDate(), nextSessionAt(sessions),
                    myAttendance));
        }
        return views;
    }

    /** 场次视图：`progressChapterName` 派生（一次批量取章节名，不逐条查）。 */
    private List<CampaignDtos.SessionView> toSessionViews(List<SessionEntity> sessions) {
        if (sessions.isEmpty()) {
            return List.of();
        }
        // （批次 159 / 契约 §149.3）进度章节名读**战役章节镜像**（T_CAMPAIGN_SCENARIO_SNAPSHOT），
        // 实际章节改名 / 删除后场次列表照常显示冻结时的名字。
        Map<String, String> chapterNames = mirror.chapterNamesOfIds(sessions.stream()
                .map(SessionEntity::getProgressChapterId)
                .filter(java.util.Objects::nonNull)
                .toList());
        return sessions.stream()
                .map(session -> CampaignDtos.SessionView.of(session,
                        session.getProgressChapterId() == null
                                ? null
                                : chapterNames.get(session.getProgressChapterId())))
                .toList();
    }

    /**
     * 已结束的场次——**出勤统计的统一口径**（§14.4 的 `attendanceSummary` 与 §14.6 裁定的
     * `myAttendance` 都只数它们；计划中 / 已取消的场次不是"对局"）。
     */
    private List<SessionEntity> finishedOnly(List<SessionEntity> sessions) {
        return sessions.stream()
                .filter(session -> SessionStatuses.FINISHED.equals(session.getStatus()))
                .toList();
    }

    /** 某战役的已结束场次。 */
    private List<SessionEntity> finishedSessionsOf(String campaignId) {
        return finishedOnly(sessionRepository.findByCampaignIdOrderBySessionNoAsc(campaignId));
    }

    private List<SessionAttendanceEntity> attendanceOfSessions(List<SessionEntity> sessions) {
        if (sessions.isEmpty()) {
            return List.of();
        }
        return attendanceRepository.findBySessionIdIn(
                sessions.stream().map(SessionEntity::getSessionId).toList());
    }

    private List<String> activeCampaignIdsOf(String userId) {
        return memberRepository.findByUserIdAndStatusOrderByCreatedAtDesc(userId, MemberStatuses.ACTIVE).stream()
                .map(CampaignMemberEntity::getCampaignId)
                .distinct()
                .toList();
    }

    private Map<String, UserEntity> usersOf(Collection<String> userIds) {
        Map<String, UserEntity> users = new HashMap<>();
        for (UserEntity user : userRepository.findAllById(userIds.stream().distinct().toList())) {
            users.put(user.getUserId(), user);
        }
        return users;
    }
}

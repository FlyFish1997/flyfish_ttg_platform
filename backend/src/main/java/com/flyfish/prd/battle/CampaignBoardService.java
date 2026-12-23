package com.flyfish.prd.battle;

import com.flyfish.prd.asset.DefaultAssets;
import com.flyfish.prd.campaignsnapshot.CampaignMirrorReader;
import com.flyfish.prd.campaignbuff.CampaignBuffDtos;
import com.flyfish.prd.campaignbuff.CampaignBuffService;
import com.flyfish.prd.campaignbuff.CampaignBuffTypes;
import com.flyfish.prd.characterability.CharacterAbilityService;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.position.CharacterStaminaStore;
import com.flyfish.prd.security.Roles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 战役桌面聚合读口（契约 §54.4 第二行 / §54.5）。
 *
 * # 为什么是一个聚合接口而不是让前端 join 五个接口
 *
 * 桌面要同时画：最新进度章节的地图 + 格子 + 落位 + 全部在场角色 + 进行中战斗与当前行动者。
 * 让前端分别拉五个接口（战役 / 场次 / 地图 / 角色卡 / 战斗）意味着**前端要自己推导进度章节**
 * （§34.5 的「最新进度由前端推导」在桌面这一层已经不成立：多人打开同一张桌面必须看到同一份进度），
 * 而且 N 个角色的位置还要再逐个查。§54.5 因此把派生全部收在服务端。
 *
 * # 权限（§54.4 / §54.8）
 *
 * - **战役店家 / 管理员（本战役的）** 或 **在团玩家** → 可见；
 * - **别的店家** → `40302`（`NOT_OWNER`：「只能改自己创建的内容」，与战斗写端点同口径）；
 * - **其余人（不在团的玩家 / 匿名已在过滤器挡掉）** → `40411`（不承认这个战役存在）。
 *
 * 判定顺序与 `CampaignService#requireVisibleCampaign` 一致（先可见性、再区分 40302），
 * 但**没有复用**那个方法：它把「别的店家」也判成 `40411`，而 §54 要求本端点对别的店家给
 * `40302`（战斗端点 §16.5 / §38.3 的既有口径）。§18.3 R1 的「不得写第二份可见性实现」
 * 约束的是**同一口径**；这里是**不同口径**（契约明确分了两档），所以按 §54 的逐字要求实现，
 * 并在交付报告里点名这处差异。
 *
 * # 进度章节怎么定（契约 §64 改写）
 *
 * 契约 §54 的口径是「最新进度章节 = 已结束场次里 `session_no` 最大且写了 `progress_chapter_id` 的那一场」。
 * （契约 §64.2）用户要求「主持人可以在不结束场次的条件下推进章节」，推导不出一个可写进度，
 * 于是当前章节改由 **`T_CAMPAIGN.current_chapter_no`** 决定（开团 = 1，结束场次 / 推进章节端点
 * 都只把它往大里抬）。`progressChapterId/progressChapterName` 两个字段**保留**，但取值改成
 * 「`current_chapter_no` 那一章」——这样「推进章节」按钮一按，桌面立刻跟着变。
 *
 * `GET /board?chapterNo=<n>` 是**查看参数、不落库**（§64.9 效力边界③）：不同用户可同时看不同章的地图。
 * 合法范围是 `1 ≤ n ≤ current_chapter_no`，否则 `40952`——「第 X 章以后不能切换」在
 * 接口层挡两次（章节清单里不出现 + 越界直接拒），防止前端被改坏后越权读未来章节的地图。
 * 章节 → 地图仍走 `T_MAP.chapter_id`（唯一索引 `uq_t_map_chapter`：一个章节最多一张图）；
 * 该章没有地图**不是错误**，五项地图字段全 `null`。
 *
 * # 默认地图跟着当前回合行动者（批次 85 / D107，契约 §82）
 *
 * 用户原话：「战役桌面展示哪张地图，取决于当前回合的行动者位于哪张地图。」所以**不传** `chapterNo`
 * 时，地图不再固定是「当前进度章节」，而是走 {@link CampaignDefaultMap#resolve}：
 * 行动者所在的 `ON_MAP` 图（本剧本、≤ 当前进度章）→ 否则回退当前进度章节图。
 * 显式 `?chapterNo=` 的查看逻辑逐字保留（只管读，不影响动作判定地图）。
 * 响应用末尾新增的 `mapSource` 告诉前端这一张图是怎么来的（`ACTOR` / `ACTOR_FALLBACK` / `CHAPTER`）。
 */
@Service
public class CampaignBoardService {

    private static final String CAMPAIGN_CHARACTER_ACTIVE = "ACTIVE";
    private static final String MEMBER_ACTIVE = "ACTIVE";
    private static final String POSITION_ON_MAP = "ON_MAP";
    private final JdbcTemplate jdbc;
    private final BattleService battleService;

    /**
     * （契约 §61）：桌面状态页要展示每个角色的天赋 / 技能。**不在这里读行、摊定义**——
     * 直接复用能力模块的读实现 `CharacterAbilityService#abilityRowsOf`，
     * 保证 board 的 `talents[]` / `skills[]` 与 abilities 端点同源同形状。
     *
     * 它是**裸读**（不判权限）：桌面的可见性已由本类的 `requireVisibleCampaign` 判定，
     * 这里的角色卡都在该战役下，不需要再过一次「卡主」判定（店家看玩家卡也能读）。
     */
    private final CharacterAbilityService characterAbilityService;

    /**
     * 体力仓（Lead 2026-10-29 批准补进桌面）。桌面算**可达格**要体力，而店家读不了玩家卡的
     * `GET /characters/{id}/position`（卡主专属），所以由聚合口带出。
     * 体力读写只有 {@link CharacterStaminaStore} 一份实现（kickoff §9 修订 3），这里不自写 SQL。
     */
    private final CharacterStaminaStore staminaStore;
    private final com.flyfish.prd.persona.CharacterPersonaService characterPersonaService;

    /**
     * （D95 双轨）生效卡面读口：本方法读出角色后，**数值段改从镜像读口取**——
     * NPC（有副本）读副本行、玩家读实际卡。形状不变（数值来源变了而已，契约 §72.6）。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader campaignSnapshotReader;

    /**
     * （批次 84，契约 §81.4）成长派生口径的唯一实现：`attrCap` / `expToNextLevel` /
     * `professionExpToNextLevel` / 两轨「现在可升」都借 {@code CharacterProgressService}
     * 的同一组方法算——门槛公式若在本类再写一份，桌面按钮与手动升级端点迟早对不上。
     */
    private final com.flyfish.prd.character.CharacterProgressService characterProgressService;

    /**
     * （批次 96，契约 §89.3 / 业务规则 §41 R3；批次 105 起公式改为按十取整）**心灵点上限的唯一公式实现**：
     * `/board` 的 `maxMindPoint` = `mindCapOf(生效卡面等级)`（等级空按 0；0 就是 0）。
     * 本类只调用，不复制公式（与 {@link com.flyfish.prd.character.CharacterCapService} 同一条纪律）。
     */
    private final com.flyfish.prd.character.CharacterCapService characterCapService;

    /**
     * （契约 §73 / 批次 76 §1.2）格增减益的唯一读实现：`/board` 的 `cellBuffs[]` 直接复用
     * {@link CampaignBuffService#list}（§70.7 的唯一读实现），不在本类重写"读实例行 + 展开定义"。
     *
     * **不构成 bean 循环**：它只依赖增减益仓储 / 定义服务 / 镜像管理器，不依赖本类。
     * 归属与可见性仍由本类的 `requireVisibleCampaign` 判完，这里只是裸读。
     */
    private final CampaignBuffService campaignBuffService;

    /**
     * （D167 / 契约 §140.2）视野判定的**唯一实现**：`/board` 的 `vision` 块由它拼，
     * 本类不重写任何一条可见性规则（与 §82 听觉复用 `BuildingZoneLookup` 同一条纪律）。
     */
    private final com.flyfish.prd.campaign.VisionService visionService;

    /**
     * （批次 159 / 契约 §149.3）**战役镜像只读口**：章节 / 地图 / 格子 / 建筑一律读快照表，
     * 不回查实际 {@code T_CHAPTER} / {@code T_MAP} / {@code T_MAP_CELL} / {@code T_MAP_BUILDING} /
     * {@code T_BUILDING}（业务规则 §90 R2）。
     */
    private final CampaignMirrorReader mirror;

    /**
     * 2026-12-23（对话隐私）：气泡只给「名下角色说出或听见这句」的操作者看。
     * 与对话记录查询、实时事件共用同一份资格判定，不在这里另写 SQL 口径。
     */
    private final com.flyfish.prd.dialogue.CampaignDialogueAccess dialogueAccess;

    public CampaignBoardService(JdbcTemplate jdbc, BattleService battleService,
                                CharacterStaminaStore staminaStore,
                                CharacterAbilityService characterAbilityService,
                                com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader campaignSnapshotReader,
                                CampaignBuffService campaignBuffService,
                                com.flyfish.prd.character.CharacterProgressService characterProgressService,
                                com.flyfish.prd.character.CharacterCapService characterCapService,
                         com.flyfish.prd.campaign.VisionService visionService,
                         CampaignMirrorReader mirror,
                         com.flyfish.prd.persona.CharacterPersonaService characterPersonaService,
                         com.flyfish.prd.dialogue.CampaignDialogueAccess dialogueAccess) {
        this.jdbc = jdbc;
        this.battleService = battleService;
        this.staminaStore = staminaStore;
        this.characterAbilityService = characterAbilityService;
        this.campaignSnapshotReader = campaignSnapshotReader;
        this.campaignBuffService = campaignBuffService;
        this.characterProgressService = characterProgressService;
        this.characterCapService = characterCapService;
        this.visionService = visionService;
        this.mirror = mirror;
        this.characterPersonaService = characterPersonaService;
        this.dialogueAccess = dialogueAccess;
    }

    /**
     * 战役桌面（§54.5 + 契约 §64 的章节切换 + 批次 85 / D107 的「默认跟随行动者」）。
     *
     * @param chapterNo 想看第几章；`null` = 默认展示**当前回合行动者所在地图**
     *                  （解析不到回退当前进度章节 —— {@link CampaignDefaultMap}）
     */
    @Transactional(readOnly = true)
    public CampaignBoardDtos.CampaignBoardView board(String campaignId, String viewerId, Integer chapterNo,
                                                     boolean fogPreview) {
        CampaignRow campaign = requireVisibleCampaign(campaignId, viewerId);   // 40411 / 40302

        int currentChapterNo = campaign.currentChapterNo() == null ? 1 : campaign.currentChapterNo();
        // 进度章节（`progressChapterId/Name` 两个字段）**永远由 current_chapter_no 决定**，
        // 与"正在看第几章"无关（契约 §64.2 / ②.4：按了「推进章节」桌面立刻跟着变，看旧章时进度不变）。
        ChapterRef progress = chapterOf(campaignId, currentChapterNo);
        // 当前回合行动者只取自一个实现（`BattleService#currentActorCampaignCharacterId`）：
        // 响应字段要它、批次 85 的默认地图解析也要它，读一次共用，不重复问回合引擎。
        String currentActorCampaignCharacterId =
                battleService.currentActorCampaignCharacterId(campaignId);

        MapRef map;
        int displayedChapterNo;
        String mapSource;
        if (chapterNo == null) {
            // （批次 85 / D107，契约 §82）默认地图 = **当前回合行动者所在地图**；解析不到回退当前进度章节图。
            // 两个字段的语义（kickoff §2.3）：
            // - `chapterNo` = **本次展示地图所在章节**（行动者还站在旧章图上时就是旧章号）；
            // - `progressChapterId/Name` 仍是当前进度章节（上面的 `progress`，不跟着变）。
            // 解析实现只有 `CampaignDefaultMap` 一份：无战斗的战役层动作也用同一份（`BattleService`），
            // 否则会出现「桌面画 A 图、动作用 B 图判距离」的错位。
            CampaignDefaultMap.Resolved resolved = CampaignDefaultMap.resolve(
                    jdbc, mirror, campaignId, currentActorCampaignCharacterId);
            map = resolved.chapterId() == null ? null : mapOfChapter(campaignId, resolved.chapterId());
            displayedChapterNo = resolved.chapterNo() == null ? currentChapterNo : resolved.chapterNo();
            mapSource = resolved.source();
        } else {
            // 显式 `?chapterNo=n`：批次 64 的查看逻辑**逐字不变**（只影响读，不改变动作判定地图）。
            int targetChapterNo = chapterNo;
            // 契约 §64.2：1 ≤ chapterNo ≤ current_chapter_no，否则 40952（越界与"未来章节"同一个答案）
            if (targetChapterNo < 1 || targetChapterNo > currentChapterNo) {
                throw new BizException(ErrorCode.CHAPTER_NOT_SWITCHABLE,
                        "第 " + targetChapterNo + " 章尚未推进到，本战役当前进度是第 " + currentChapterNo
                                + " 章，只能查看第 1 ~ " + currentChapterNo + " 章");
            }
            ChapterRef viewed = targetChapterNo == currentChapterNo
                    ? progress : chapterOf(campaignId, targetChapterNo);
            if (viewed == null) {
                // 显式点了某一章却没有这一章（剧本章节被删 / 重排）：同样是"不能查看"
                throw new BizException(ErrorCode.CHAPTER_NOT_SWITCHABLE,
                        "本剧本没有第 " + targetChapterNo + " 章");
            }
            map = mapOfChapter(campaignId, viewed.chapterId());
            displayedChapterNo = targetChapterNo;
            mapSource = CampaignDefaultMap.SOURCE_CHAPTER;
        }
        // 默认路径下章节行可能不存在（历史数据 / 剧本还没有章节）：按"没有进度章节"降级，
        // 不拿 40952 把整张桌面打死——桌面没图是正常空态，打不开不是。
        // （批次 85 起默认路径的降级由 `CampaignDefaultMap` 完成：地图分量全 null、chapterNo 仍是进度章。）

        List<CampaignBoardDtos.CellView> cells = map == null ? List.of() : cellsOf(map.mapSnapshotId());
        List<CampaignBoardDtos.BuildingView> buildings =
                map == null ? List.of() : buildingsOf(campaignId, map.mapSnapshotId());
        // （批次 125 / 契约 §118）：参与行动排序的卡集合——不在集合里的卡 `turnOrder` 按空读，
        // 与回合引擎的当前行动者判定（`BattleService#campaignActors`）同一口径，避免「面板写着 3、
        // 但回合永远轮不到它」这种两套真源。
        java.util.Set<String> turnParticipants = battleService.campaignTurnParticipantIds(campaignId);
        // （批次 147 口径①②）气泡判定要「当前回合」的回合号：与写侧 `BattleService#campaignRoundNo`
        // 同一口径（空按 1），不另起一次查询——这行本来就已经读出来了。
        int bubbleRoundNo = campaign.roundNo() == null ? 1 : campaign.roundNo();
        List<CampaignBoardDtos.CharacterView> characters =
                charactersOf(campaignId, map == null ? null : map.mapId(), turnParticipants, bubbleRoundNo,
                        viewerId);
        // 契约 §73：格增减益是**稀疏顶层数组**（不塞进 cells[]，守住桌面画布的体积纪律）
        List<CampaignBoardDtos.CellBuffView> cellBuffs =
                cellBuffsOf(campaignId, map == null ? null : map.mapSnapshotId());

        return new CampaignBoardDtos.CampaignBoardView(
                campaign.campaignId(), campaign.campaignName(), campaign.status(),
                // （契约 §57.6）：回合号与当前行动者从**战役层**读（战斗内 `battle.roundNo` 保留做兼容）
                campaign.roundNo(),
                currentActorCampaignCharacterId,
                progress == null ? null : progress.chapterId(),
                progress == null ? null : progress.chapterName(),
                map == null ? null : map.mapId(),
                map == null ? null : map.mapName(),
                map == null ? null : map.rowCount(),
                map == null ? null : map.colCount(),
                map == null ? null : map.mapType(),
                cells, buildings, characters,
                displayedChapterNo,
                chaptersOf(campaignId, currentChapterNo),
                cellBuffs,
                // （批次 85 / D107）这一张图是怎么来的：ACTOR / ACTOR_FALLBACK / CHAPTER
                mapSource,
                // （D167 / 契约 §140.3）视野块：玩家给掩码表，主持人 enabled = false
                // （批次 161 / 契约 §151）主持人可开「雾预览」，按玩家口径算一遍给自己看
                visionOf(campaign, viewerId, map, cells, fogPreview),
                // （批次 163 / 契约 §153）行动者阵营视野：桌面预过滤的读点（与观看者无关）
                actorVisionOf(campaign.campaignId(), map, currentActorCampaignCharacterId));
    }

    /**
     * （D167 / 契约 §140.3）视野块：判定全部委托给 {@code VisionService}。
     *
     * <p>主持人（本战役店家）`enabled = false`；玩家按观察者并集算可见格，
     * 已探索 = 持久化记忆 ∪ 本次可见。
     */
    private CampaignBoardDtos.VisionView visionOf(CampaignRow campaign, String viewerId,
                                                 MapRef map, List<CampaignBoardDtos.CellView> cells,
                                                 boolean fogPreview) {
        boolean host = campaign.shopId().equals(viewerId);
        Integer rowCount = map == null ? null : map.rowCount();
        Integer colCount = map == null ? null : map.colCount();
        com.flyfish.prd.campaign.VisionService.VisionResult result = visionService.boardVision(
                campaign.campaignId(), map == null ? null : map.mapId(), rowCount, colCount, host, fogPreview);
        return new CampaignBoardDtos.VisionView(result.enabled(), result.visionRange(),
                result.visibleRows().stream()
                        .map(row -> new CampaignBoardDtos.VisionRowView(row.rowNo(), row.mask())).toList(),
                result.exploredRows().stream()
                        .map(row -> new CampaignBoardDtos.VisionRowView(row.rowNo(), row.mask())).toList(),
                result.sharedCampaignCharacterIds(), result.fogPreview());
    }

    /**
     * （批次 163 / 契约 §153）行动者阵营视野：判定全部委托 {@code VisionService#actorBoardVision}。
     *
     * <p>为什么不复用上面的 {@code vision} 块：那块是「看的人能看见什么」，店家视角直接
     * {@code enabled = false}（不画迷雾）——但店家**代打**时仍要按被操作角色的阵营判。
     * 两块各算各的，判定规则仍是同一份（{@code VisionService#visibleCells}）。
     */
    private CampaignBoardDtos.ActorVisionView actorVisionOf(String campaignId, MapRef map,
                                                          String actorCampaignCharacterId) {
        com.flyfish.prd.campaign.VisionService.ActorVisionResult result = visionService.actorBoardVision(
                campaignId, map == null ? null : map.mapId(),
                map == null ? null : map.rowCount(), map == null ? null : map.colCount(),
                actorCampaignCharacterId);
        return new CampaignBoardDtos.ActorVisionView(result.actorCampaignCharacterId(), result.enabled(),
                result.faction(), result.visionRange(),
                result.visibleRows().stream()
                        .map(row -> new CampaignBoardDtos.VisionRowView(row.rowNo(), row.mask())).toList(),
                result.exploredRows().stream()
                        .map(row -> new CampaignBoardDtos.VisionRowView(row.rowNo(), row.mask())).toList(),
                result.targets().stream()
                        .map(target -> new CampaignBoardDtos.TargetVisibilityView(
                                target.campaignCharacterId(), target.visible())).toList());
    }

    // ---------- 权限 ----------

    /**
     * 可见性（§54.4）：本战役店家 / 本战役在团成员可见；**别的店家 → `40302`**；其余 → `40411`。
     *
     * 顺序刻意是「先判可见（含店家自己）→ 再判是不是店家」，与战斗读端点
     * （`BattleService#requireBattleReadable`）逐字同序，前端拿到的码在两处一致。
     */
    private CampaignRow requireVisibleCampaign(String campaignId, String viewerId) {
        CampaignRow campaign = findCampaign(campaignId);
        if (campaign == null) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);          // 40411
        }
        if (campaign.shopId().equals(viewerId) || isActiveMember(campaignId, viewerId)) {
            return campaign;
        }
        if (isShopOrAdmin(viewerId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能看自己开的战役");   // 40302
        }
        throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);              // 40411
    }

    private CampaignRow findCampaign(String campaignId) {
        return jdbc.query(
                "select campaign_id, campaign_name, shop_id, scenario_id, status, round_no, current_chapter_no"
                        + " from public.t_campaign where campaign_id = ?",
                rs -> rs.next() ? new CampaignRow(
                        rs.getString("campaign_id"), rs.getString("campaign_name"),
                        rs.getString("shop_id"), rs.getString("scenario_id"),
                        rs.getString("status"), rs.getObject("round_no", Integer.class),
                        rs.getObject("current_chapter_no", Integer.class)) : null,
                campaignId);
    }

    private boolean isActiveMember(String campaignId, String userId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_member"
                        + " where campaign_id = ? and user_id = ? and status = ?",
                Integer.class, campaignId, userId, MEMBER_ACTIVE);
        return count != null && count > 0;
    }

    private boolean isShopOrAdmin(String userId) {
        List<String> types = jdbc.queryForList(
                "select user_type from public.t_user where user_id = ?", String.class, userId);
        return types.stream().anyMatch(type -> Roles.SHOP.equals(type) || Roles.ADMIN.equals(type));
    }

    // ---------- 进度章节 / 地图 ----------

    /**
     * 「第几章 → 哪一章」：按战役所用剧本 + 章节序号查章节行；没有这一章 → `null`。
     *
     * 查的是 `T_CHAPTER.scenario_id`（不是"最新已结束场次"）——（契约 §64）起当前章节是战役表上的
     * 一个明确数值，桌面只负责把它翻译成章节行，不再自己推导进度（契约 §64.2）。
     */
    private ChapterRef chapterOf(String campaignId, int chapterNo) {
        // （批次 159 / 契约 §149.3）：章节只认**本战役的镜像章节**；实际后来新增的章节不在清单里。
        CampaignMirrorReader.Chapter chapter = mirror.chapterOf(campaignId, chapterNo);
        return chapter == null ? null : new ChapterRef(chapter.chapterId(), chapter.chapterName());
    }

    /**
     * 章节清单（章节切换器的数据源，契约 §64.2 / ②.2）：第 1 章 ~ 当前进度章节，
     * 按 `chapterNo` 升序，每项带「有没有地图」与「是不是当前进度章节」。
     *
     * **一次查询**把地图带出来（`left join t_map`，`uq_t_map_chapter` 保证一章最多一张图）：
     * 逐章再查一次地图会变成「章节数 + 1」次查询，切换器的数据量虽小，但没必要开这个头。
     *
     * 只放**真实存在**的章节行：章节序号可能有空洞（摘下 / 重排），列出不存在的章号会让切换器
     * 点进去就 40952。
     */
    private List<CampaignBoardDtos.BoardChapterView> chaptersOf(String campaignId, int currentChapterNo) {
        // （批次 159 / 契约 §149.1 / §149.3）：章节清单只列**镜像章节**（1..当前进度章），
        // hasMap 由镜像地图行的存在与否决定；实际后来新增的章节不进清单，也就不可切换、不可推进。
        List<CampaignMirrorReader.MapRef> maps = mirror.maps(campaignId);
        java.util.Set<String> mappedChapterIds = new java.util.HashSet<>();
        for (CampaignMirrorReader.MapRef map : maps) {
            if (map.chapterId() != null) {
                mappedChapterIds.add(map.chapterId());
            }
        }
        List<CampaignBoardDtos.BoardChapterView> views = new ArrayList<>();
        for (CampaignMirrorReader.Chapter chapter : mirror.chapters(campaignId)) {
            Integer no = chapter.chapterNo();
            if (no == null || no > currentChapterNo) {
                continue;   // 未来章不在清单里（契约 §64.2 两道门之一）
            }
            views.add(new CampaignBoardDtos.BoardChapterView(
                    no, chapter.chapterId(), chapter.chapterName(),
                    mappedChapterIds.contains(chapter.chapterId()), true,
                    Integer.valueOf(currentChapterNo).equals(no)));
        }
        return views;
    }

    /** 章节的地图（`uq_t_map_chapter` 保证最多一张）；该章没画图 → `null`。 */
    private MapRef mapOfChapter(String campaignId, String chapterId) {
        CampaignMirrorReader.MapRef map = mirror.mapOfChapter(campaignId, chapterId);
        return map == null ? null : new MapRef(map.sourceMapId(), map.mapSnapshotId(),
                map.mapName(), map.rowCount(), map.colCount(), map.mapType());
    }

    // ---------- 地形 / 落位 ----------

    private List<CampaignBoardDtos.CellView> cellsOf(String mapSnapshotId) {
        // （批次 159 / 契约 §149.3 收口）：返回**镜像的生效地形**——落位物化格已覆盖，
        // passable / moveCost 就是这一格的实际值（不再是未合并的底色格）。
        List<CampaignBoardDtos.CellView> views = new ArrayList<>();
        for (CampaignMirrorReader.Cell cell : mirror.cells(mapSnapshotId)) {
            views.add(new CampaignBoardDtos.CellView(cell.rowNo(), cell.colNo(),
                    cell.cellType(), cell.passable(), cell.moveCost()));
        }
        return views;
    }

    /**
     * 生效落位 + 它的物化格（§54.5 的 `buildings[]`）。
     *
     * 先查落位、再一次查出全部物化格再分组（不在行回调里嵌套查询：同一连接上边读
     * `ResultSet` 边发新查询不可移植——与 `BattleService#initiativeRows` 同一条做法）。
     */
    private List<CampaignBoardDtos.BuildingView> buildingsOf(String campaignId, String mapSnapshotId) {
        // （批次 159 / 契约 §149.3）：名称 / 状态读建筑镜像；形状在格快照（map_building_id = 来源落位）。
        List<CampaignBoardDtos.BuildingView> views = new ArrayList<>();
        for (CampaignMirrorReader.Building building : mirror.buildings(campaignId, mapSnapshotId)) {
            views.add(new CampaignBoardDtos.BuildingView(
                    building.sourceMapBuildingId(), building.buildingName(), building.status(),
                    placementCellsOf(mapSnapshotId, building.sourceMapBuildingId())));
        }
        return views;
    }

    private List<CampaignBoardDtos.BuildingCellView> placementCellsOf(String mapSnapshotId,
                                                                      String mapBuildingId) {
        List<CampaignBoardDtos.BuildingCellView> views = new ArrayList<>();
        for (CampaignMirrorReader.Cell cell : mirror.buildingCells(mapSnapshotId, mapBuildingId)) {
            views.add(new CampaignBoardDtos.BuildingCellView(cell.rowNo(), cell.colNo(),
                    cell.cellType(), cell.isEntrance(), cell.passable(), cell.moveCost()));
        }
        return views;
    }

    // ---------- 格增减益（契约 §73 / 批次 76 §1） ----------

    /**
     * 本章地图上**已物化**的格增减益（`/board.cellBuffs[]`，契约 §73）。
     *
     * 三段：
     * 1. `mapId == null`（这一章还没画图）→ **空数组**：没有图就没有"格子上挂着什么"这回事；
     * 2. 一次查出本章 `map_cell_id → (row_no, col_no)` 索引（不逐条实例回查地图格）；
     * 3. 实例行走 {@link CampaignBuffService#list}（§70.7 的唯一读实现，只取 `MAP_CELL` 类——
     *    角色实例行由 `/campaigns/{id}/buffs` 出，这里不重复列）。
     *
     * **不属于本章地图的 `targetId` 直接跳过**：脏数据（别的图的格子、格子已被删）不该让整张桌面 500，
     * 与 `CampaignBuffService#viewsOf` 对缺失派生数据「宁可显示成空」同一条口径。
     *
     * 排序 `rowNo → colNo → buffId`：稳定、可断言，也让前端按行扫过去就是显示顺序。
     */
    private List<CampaignBoardDtos.CellBuffView> cellBuffsOf(String campaignId, String mapSnapshotId) {
        if (mapSnapshotId == null) {
            return List.of();
        }
        // （批次 159 / 契约 §149.3）：实例行的 target_id 仍是**来源** map_cell_id，
        // 坐标从镜像格（source_map_cell_id ↔ row/col）取，不回查 T_MAP_CELL。
        Map<String, PositionRef> cellCoords = new HashMap<>();
        for (CampaignMirrorReader.Cell cell : mirror.cells(mapSnapshotId)) {
            if (cell.sourceMapCellId() != null) {
                cellCoords.put(cell.sourceMapCellId(),
                        new PositionRef(cell.rowNo(), cell.colNo()));
            }
        }

        List<CampaignBoardDtos.CellBuffView> views = new ArrayList<>();
        for (CampaignBuffDtos.CampaignBuffView instance
                : campaignBuffService.list(campaignId, CampaignBuffTypes.MAP_CELL)) {
            PositionRef coords = instance.targetId() == null ? null : cellCoords.get(instance.targetId());
            if (coords == null) {
                continue;   // 脏行：目标格不在本章地图上（另一张图 / 已删格）→ 跳过，不 500
            }
            views.add(new CampaignBoardDtos.CellBuffView(
                    coords.rowNo(), coords.colNo(),
                    instance.buffId(), instance.buffName(), instance.buffCategory(),
                    instance.remainingRounds(), instance.effects()));
        }
        // 显式类型参数：nullsLast 与 comparing 叠加时 javac 推不出 naturalOrder 的元素类型
        // （与 CampaignBuffService#list 的排序写法同一理由）。
        views.sort(Comparator
                .comparing(CampaignBoardDtos.CellBuffView::rowNo,
                        Comparator.nullsLast(Comparator.<Integer>naturalOrder()))
                .thenComparing(CampaignBoardDtos.CellBuffView::colNo,
                        Comparator.nullsLast(Comparator.<Integer>naturalOrder()))
                .thenComparing(CampaignBoardDtos.CellBuffView::buffId,
                        Comparator.nullsLast(Comparator.<String>naturalOrder())));
        return views;
    }

    // ---------- 角色 ----------

    /**
     * 全部在场角色（§54.5）：本战役**在用**的战役角色卡 + 角色卡 + 在本战斗地图上的位置。
     *
     * 位置按 `(character_id,map_id)` 一次查全再分组；`mapId == null`（这一章还没图）时
     * 位置一律 `null`——没有图就没有"在图上"这回事。
     *
     * （契约 §60.1 第 3 条）：角色详情字段由**这一次查询**补齐（`T_CHARACTER` 的数值列
     * + `T_PROFESSION.profession_name` + `T_USER.nickname`），不新增接口、也不在前端 join。
     * 体力两项走 {@link CharacterStaminaStore}（上限是推导值：等级 × 2 + 有效敏捷）。
     *
     * （契约 §61）：天赋 / 技能数组由 {@link CharacterAbilityService#abilityRowsOf} 补
     * （与 abilities 端点**同源**，含失效 / 未装配行）。这里是一个「角色数 × 4 次查询」的循环，
     * 没有新增批量读口：桌面在场角色数量很小（一个战役的参战卡），且既有能力模块只有单卡读实现；
     * 要批量化应改在能力模块里一次查全，那属于后续批次。
     *
     * （契约 §75.3 / 业务规则 §32 R1）：**鬼魂态**在这里派生——生效生命值 ≤ 0 时
     * `ghost = true`、`portraitUrl` 换成鬼魂立绘、`portraitIsDefault = false`。
     * 判定用的是**同一次查询已经读到的 `stats`**（NPC 副本 / 玩家实际卡），
     * 所以鬼魂态与数值段不可能各算各的；读侧派生，一个字节都不回写。
     */
    private List<CampaignBoardDtos.CharacterView> charactersOf(String campaignId, String mapId,
                                                               java.util.Set<String> turnParticipants,
                                                               int roundNo, String viewerId) {
        List<CharacterRow> rows = jdbc.query(
                "select cc.campaign_character_id, cc.character_id, cc.status, cc.combat_status,"
                        + " cc.turn_order, c.character_name, c.character_kind, c.user_id,"
                        + " c.level, c.profession_id, p.profession_name, c.profession_level,"
                        + " c.exp, c.profession_exp, c.health_point, c.max_health_point,"
                        + " c.spirit_point, c.max_spirit_point, c.profession_point, c.mind_point,"
                        + " c.portrait_url, c.portrait_low_url, c.portrait_dead_url, c.gender, r.race_name,"
                        // （批次 118）：角色介绍随同一次查询带出（NPC 读镜像、玩家卡读实际卡，见装配处）。
                        + " c.background,"
                        + " u.nickname as owner_nickname,"
                        // （批次 132 / 契约 §125）：角色当前所在地图——前端据此判「不在本图不可交互」。
                        // （批次 155 / 契约 §146）：**只认本战役剧本章节图上的位置**。NPC 卡跨战役共用，
                        // 同一张卡可能还站在别的剧本的图上；那种位置对**这个**战役没有意义，
                        // 都不能算「已落位」（否则「新角色落位」选不到它、地图上也看不到它）。
                        // （批次 159 / 契约 §149.3）：位置行仍按**来源地图 id** 匹配镜像地图
                        // （m.source_map_id = p.map_id），章节号来自镜像章节行——不回查 T_MAP / T_CHAPTER。
                        + " (select m.source_map_id from public.t_character_position p"
                        + "    join public.t_campaign_map_snapshot m"
                        + "      on m.campaign_id = ? and m.source_map_id = p.map_id"
                        + "    join public.t_campaign_scenario_snapshot s"
                        + "      on s.campaign_id = m.campaign_id and s.chapter_id = m.chapter_id"
                        + "    where p.character_id = cc.character_id and p.status = 'ON_MAP'"
                        + "      and m.status = 'ENABLED' and s.status = 'ENABLED'"
                        + "    order by p.updated_at desc, p.position_id limit 1) as on_map_id,"
                        // （批次 153 / 契约 §144.5）：角色当前所在地图**属于第几章**——
                        // 桌面点行动顺序立绘要「跳到它所在的地图」，而 `/board` 一次只返回一张图，
                        // 前端必须知道该切到哪一章。没有本战役镜像地图上的位置 → null（= 还没落位）。
                        + " (select s.chapter_no from public.t_character_position p"
                        + "    join public.t_campaign_map_snapshot m"
                        + "      on m.campaign_id = ? and m.source_map_id = p.map_id"
                        + "    join public.t_campaign_scenario_snapshot s"
                        + "      on s.campaign_id = m.campaign_id and s.chapter_id = m.chapter_id"
                        + "    where p.character_id = cc.character_id and p.status = 'ON_MAP'"
                        + "      and m.status = 'ENABLED' and s.status = 'ENABLED'"
                        + "    order by p.updated_at desc, p.position_id limit 1) as on_map_chapter_no,"
                        // （D167 / 契约 §140.3）：视野距离（实际卡列）与共享开关（本战役行自己的列）
                        + " c.vision_range, cc.vision_shared_to_players, cc.turn_designated, cc.ai_hosted, c.persona_id"
                        + " from public.t_campaign_character cc"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " left join public.t_profession p on p.profession_id = c.profession_id"
                        // （契约 §5）：默认立绘按「种族名 × 性别」挑图，所以种族名要在**这一次查询**里
                        // 带出来。刻意不逐行回调角色服务：那会变成「角色数 × 1」次额外查询（N+1）。
                        // 种族可能已停用，`left join` 不过滤状态——停用不改变"这张卡是什么种族"。
                        + " left join public.t_race r on r.race_id = c.race_id"
                        + " left join public.t_user u on u.user_id = c.user_id"
                        + " where cc.campaign_id = ? and cc.status = ?"
                        + " order by cc.created_at, cc.campaign_character_id",
                (rs, rowNum) -> new CharacterRow(
                        rs.getString("campaign_character_id"), rs.getString("character_id"),
                        rs.getString("character_name"), rs.getString("character_kind"),
                        rs.getString("user_id"), rs.getString("combat_status"), rs.getString("status"),
                        rs.getObject("turn_order", Integer.class),
                        rs.getObject("owner_nickname", String.class),
                        rs.getObject("level", Integer.class),
                        rs.getString("profession_id"), rs.getString("profession_name"),
                        rs.getObject("profession_level", Integer.class),
                        rs.getObject("exp", Integer.class), rs.getObject("profession_exp", Integer.class),
                        rs.getObject("health_point", Integer.class),
                        rs.getObject("max_health_point", Integer.class),
                        rs.getObject("spirit_point", Integer.class),
                        rs.getObject("max_spirit_point", Integer.class),
                        rs.getObject("profession_point", Integer.class),
                        rs.getObject("mind_point", Integer.class),
                        rs.getString("portrait_url"), rs.getString("portrait_low_url"),
                        rs.getString("portrait_dead_url"),
                        rs.getString("gender"), rs.getString("race_name"),
                        rs.getString("background"), rs.getString("on_map_id"),
                        rs.getObject("on_map_chapter_no", Integer.class),
                        rs.getObject("vision_range", Integer.class),
                        rs.getObject("vision_shared_to_players", Integer.class),
                        rs.getObject("turn_designated", Integer.class),
                        rs.getObject("ai_hosted", Integer.class),
                        rs.getString("persona_id")),
                campaignId, campaignId, campaignId, CAMPAIGN_CHARACTER_ACTIVE);
        if (rows.isEmpty()) {
            return List.of();
        }
        // （批次 147 用户口径①②）气泡：**一次查询**取本回合全部行动，Java 内按时间顺序覆盖成
        // 「每个角色的最后一条」，再据它判气泡。刻意不逐角色查一次（那是 N+1），
        // 也不在 SQL 里写窗口函数——H2 / 生产库都要能跑，且这段逻辑要在「最后一条是不是 SAY」
        // 这一条判断上保持可读。
        java.util.Map<String, CampaignActionRow> lastActions =
                lastActionsOfRound(campaignId, roundNo);
        // 2026-12-23（对话隐私）：一次算出当前观看者能看到哪些 SAY 气泡的行动 id。
        // 不在说话者 / 对话对象 / 听者名下的观看者：这些角色的 speechBubbleText 与回合号都为 null。
        java.util.Set<String> sayActionIds = new java.util.LinkedHashSet<>();
        for (CampaignActionRow action : lastActions.values()) {
            if (BattleActionTypes.SAY.equals(action.actionType())
                    && action.sayText() != null && !action.sayText().isBlank()) {
                sayActionIds.add(action.actionId());
            }
        }
        java.util.Set<String> visibleSayActionIds = sayActionIds.isEmpty()
                ? java.util.Set.of()
                : dialogueAccess.visibleSayActionIds(campaignId, viewerId, sayActionIds);
        Map<String, String> aiFailureByCharacter = latestAiFailureReasons(campaignId);
        List<CampaignBoardDtos.CharacterView> views = new ArrayList<>(rows.size());
        for (CharacterRow row : rows) {
            PositionRef position = mapId == null ? null : positionOf(row.characterId(), mapId);
            // （D95 双轨）：体力与生效卡面数值都按「战役角色」读——NPC 读副本行、玩家读实际卡。
            CharacterStaminaStore.Stamina stamina =
                    staminaStore.ofByCampaignCharacter(row.campaignCharacterId());
            com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader.EffectiveStats stats =
                    campaignSnapshotReader.statsOf(row.campaignCharacterId());
            boolean mirrored = stats != null
                    && stats.source() == com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader.EffectiveStats.Source.SNAPSHOT;
            CharacterAbilityService.AbilityRows abilities =
                    characterAbilityService.abilityRowsOf(row.characterId());
            // （契约 §75.3 / 业务规则 §32 R1；批次 95 / 契约 §88.2 第 4 条改口径）：鬼魂态 =
            // **生效生命值 ≤ 0（空按 0）**——「未初始化」与「真的是 0」不再区分（原「NULL 不算鬼魂态」已废止）。
            // NPC 读副本行、玩家卡读实际卡（与数值段同一份 stats，不另写第三条读法）。
            Integer effectiveHealth = mirrored ? stats.healthPoint() : row.healthPoint();
            boolean ghost = zero(effectiveHealth) <= 0;
            // 立绘生效值：与 NpcCharacterView 同一个解析实现（契约 §1.3 的唯一实现）；
            // （D95）镜像行的 portrait_url / race_id / gender 以镜像时刻为准。
            // 鬼魂态例外（契约 §75.3）：换成那张通用鬼魂图，且 `portraitIsDefault = false`
            // （展示的不是「默认立绘」，是状态派生的一张图）。
            // （D165 / 契约 §135）：三态立绘——状态按**生效卡面**的生命值 / 上限判，
            // 图片有自定义用自定义、否则用该状态的默认图（唯一判定在 CharacterPortraits）。
            Integer effectiveMaxHealth = mirrored ? stats.maxHealthPoint() : row.maxHealthPoint();
            com.flyfish.prd.character.CharacterPortraits.State portraitState =
                    com.flyfish.prd.character.CharacterPortraits.stateOf(effectiveHealth, effectiveMaxHealth);
            String portraitUrl = com.flyfish.prd.character.CharacterPortraits.resolve(
                    portraitState,
                    mirrored ? stats.mirror().getPortraitUrl() : row.portraitUrl(),
                    mirrored ? stats.mirror().getPortraitLowUrl() : row.portraitLowUrl(),
                    mirrored ? stats.mirror().getPortraitDeadUrl() : row.portraitDeadUrl(),
                    mirrored ? raceNameOfMirror(stats.mirror().getRaceId()) : row.raceName(),
                    mirrored ? stats.mirror().getGender() : row.gender());
            boolean portraitIsDefault = portraitState == com.flyfish.prd.character.CharacterPortraits.State.NORMAL
                    && (mirrored
                            ? DefaultAssets.isDefaultPortrait(stats.mirror().getPortraitUrl())
                            : DefaultAssets.isDefaultPortrait(row.portraitUrl()));
            // （批次 84，契约 §81.4）成长字段统一用「战役生效值」：NPC 从副本行取、玩家卡从实际卡取，
            // 与上面的数值段同一份 stats，不另写第三条读法。
            // （批次 95 / 契约 §88.2 第 2 条）：数值段与成长字段**空值一律按 0**。
            // （批次 96 / 契约 §89.3；批次 105 起公式改为按十取整）：`maxMindPoint` 不再是 null——它是**推导值**（floor(等级 / 10)），
            // 上限公式唯一实现在 {@code CharacterCapService#mindCapOf}，用下面的生效卡面等级算。
            // 等级空按 0 也让派生上限 / 升级判定跟着按 0 算。
            Integer levelValue = zero(mirrored ? stats.level() : row.level());
            String professionIdValue = mirrored ? stats.mirror().getProfessionId() : row.professionId();
            Integer professionLevelValue = zero(mirrored ? stats.professionLevel() : row.professionLevel());
            Integer expValue = zero(mirrored ? stats.exp() : row.exp());
            Integer professionExpValue = zero(mirrored ? stats.professionExp() : row.professionExp());
            // （批次 86，契约 §83.3）：行动点上限按**生效卡面**的等级 / 职业等级推导
            // （唯一公式在 CharacterProgressService）；当前值 NULL 按上限读（唯一例外，见 §88.2 第 1 条）。
            Integer actionPointCapValue = characterProgressService.actionPointCapOf(
                    levelValue, professionIdValue, professionLevelValue);
            Integer actionPointValue = stats != null && stats.actionPoint() != null
                    ? stats.actionPoint() : actionPointCapValue;
            // （批次 118）角色介绍 = 生效值：NPC 读镜像行（拉卡那一刻的快照，与名字 / 数值段同源），
            // 玩家卡读实际卡；空按空串（视图字段永不为 null）。
            String backgroundValue = mirrored ? stats.mirror().getBackground() : row.background();
            if (backgroundValue == null) {
                backgroundValue = "";
            }
            // （批次 147 口径①②）气泡文本 = 「本回合最后一条行动是 SAY 且写了台词」时的那句台词；
            // 最后一条是别的行动（移动 / 攻击 / 结束回合…）或 SAY 却没台词 → 无气泡。
            // 因此「说完话再行动，气泡自动消失」不需要任何额外的清除动作，也不落库。
            CampaignActionRow lastAction = lastActions.get(row.campaignCharacterId());
            boolean bubbled = lastAction != null
                    && BattleActionTypes.SAY.equals(lastAction.actionType())
                    && lastAction.sayText() != null && !lastAction.sayText().isBlank()
                    && visibleSayActionIds.contains(lastAction.actionId());
            String speechText = bubbled ? lastAction.sayText() : null;
            Integer speechRoundNo = bubbled ? lastAction.roundNo() : null;
            views.add(new CampaignBoardDtos.CharacterView(
                    row.campaignCharacterId(), row.characterId(),
                    // （D95 双轨）：NPC 的名字以镜像时刻为准（副本行不回实际卡刷新）
                    mirrored ? stats.characterName() : row.characterName(),
                    row.characterKind(),
                    portraitUrl,
                    portraitIsDefault,
                    row.ownerUserId(), row.combatStatus(), row.status(),
                    // （批次 125 / 契约 §118）：不参与行动排序的卡不展示行动顺序（null = 不参与 / 未结算）
                    turnParticipants.contains(row.campaignCharacterId()) ? row.turnOrder() : null,
                    position == null ? null : position.rowNo(),
                    position == null ? null : position.colNo(),
                    stamina.current(), stamina.cap(),
                    row.ownerNickname(),
                    // ---- （D95 双轨）数值段：NPC 全部从镜像行取；空值按 0（§88.2 第 2 条） ----
                    levelValue,
                    professionIdValue,
                    row.professionName(),
                    professionLevelValue,
                    expValue,
                    professionExpValue,
                    zero(mirrored ? stats.healthPoint() : row.healthPoint()),
                    zero(mirrored ? stats.maxHealthPoint() : row.maxHealthPoint()),
                    zero(mirrored ? stats.spiritPoint() : row.spiritPoint()),
                    zero(mirrored ? stats.maxSpiritPoint() : row.maxSpiritPoint()),
                    zero(mirrored ? stats.professionPoint() : row.professionPoint()),
                    // （批次 121）职业点上限 = floor(职业等级 / 10) + 1：入参是**职业等级**（不是角色等级），
                    // 唯一公式实现在 CharacterCapService#professionCapOf（与战斗侧同源）。
                    characterCapService.professionCapOf(professionLevelValue),
                    zero(mirrored ? stats.mindPoint() : row.mindPoint()),
                    // （批次 96，契约 §89.3 / 业务规则 §41 R3；批次 105 起）心灵点上限 = `floor(max(0, 生效等级) / 10)`
                    // （等级空按 0；**0 就是 0**，不表示无上限）。推导值、不建列；唯一公式实现在
                    // CharacterCapService#mindCapOf，本类只调用。
                    characterCapService.mindCapOf(levelValue),
                    abilities.talents(), abilities.skills(),
                    // （契约 §75.3 / §88.2 第 4 条）鬼魂态：生效生命值 ≤ 0（空按 0）；与 portraitUrl 同一次判定
                    ghost,
                    // ---- （批次 84，契约 §81.4）：成长字段（生效卡面；与数值段同一份 stats） ----
                    zero(stats == null ? null : stats.strength()),
                    zero(stats == null ? null : stats.constitution()),
                    zero(stats == null ? null : stats.spirit()),
                    zero(stats == null ? null : stats.agility()),
                    zero(stats == null ? null : stats.charm()),
                    zero(stats == null ? null : stats.attrPoint()),
                    characterProgressService.attrCapOf(levelValue),
                    characterProgressService.roleExpToNextLevel(levelValue),
                    // 无职业 / 曲线缺失 → 空 → 按 0（§88.2 第 2 条；角色卡视图 §88.2 第 1 条同口径）
                    zero(characterProgressService.professionExpToNextLevel(
                            professionIdValue, professionLevelValue)),
                    characterProgressService.roleLevelUpAvailable(expValue, levelValue),
                    characterProgressService.professionLevelUpAvailable(
                            professionIdValue, professionLevelValue, professionExpValue),
                    // （批次 86，契约 §83.3）：当前行动点（NULL 已兜底为上限；这是 §88.2 的唯一例外）
                    actionPointValue, actionPointCapValue,
                    // （批次 118）：角色介绍（生效值；空按空串）
                    backgroundValue, row.onMapId(), row.onMapChapterNo(),
                    // （批次 147 口径①②）派生值：没有气泡时两项都是 null
                    speechText, speechRoundNo,
                    // （D167 / 契约 §140.3）视野距离：NPC / 固定物建筑读镜像、玩家卡读实际卡；空按 5
                    com.flyfish.prd.campaign.VisionService.rangeOf(
                            mirrored ? stats.mirror().getVisionRange() : row.visionRange()),
                    // （D167 / 契约 §140.3）共享开关：只读本战役行自己的列，空按 0
                    row.visionSharedToPlayers() == null ? 0 : row.visionSharedToPlayers(),
                    // （用户 2026-12-19）主持人指定参与行动排序：只读本战役行自己的列，空按 0
                    row.turnDesignated() == null ? 0 : row.turnDesignated(),
                    row.aiHosted() == null ? 0 : row.aiHosted(),
                    (row.aiHosted() != null && row.aiHosted() == 1)
                            ? null : aiFailureByCharacter.get(row.campaignCharacterId()),
                    aiHostingBlockedReason(row)));
        }
        return views;
    }

    /**
     * （批次 147 用户口径①②）本回合**每个角色的最后一条行动**（`action_type` + `say_text`）。
     *
     * <p>一次查询取全：`campaign_id + round_no` 过滤、按 `created_at, action_id` 升序——
     * 与写侧判定「本回合该角色最后一条行动」的顺序**完全一致**（同一时刻写下的两条也靠
     * `action_id` 定先后，不会因为排序不稳定而出错）。随后用 `LinkedHashMap` 逐条覆盖，
     * 同一角色后出现的行动自然顶掉前一条。
     *
     * <p>为什么不用 SQL 窗口函数 / `group by` 取最大：这段判断的语义是「最后一条**是不是 SAY**」，
     * 用 Java 顺序覆盖能让它与 `CampaignBoardService` 的其余读法保持同一可读层次，
     * 也不需要为 H2 与生产库写两份方言。查询次数与角色数无关（恒为 1 次）。
     */
    private Map<String, CampaignActionRow> lastActionsOfRound(String campaignId, int roundNo) {
        List<RoundActionRow> rows = jdbc.query(
                "select action_id, actor_campaign_character_id, action_type, say_text, round_no"
                        + " from public.t_campaign_action"
                        + " where campaign_id = ? and round_no = ?"
                        + " order by created_at, action_id",
                (rs, rowNum) -> new RoundActionRow(
                        rs.getString("actor_campaign_character_id"),
                        new CampaignActionRow(rs.getString("action_id"), rs.getString("action_type"),
                                rs.getString("say_text"),
                                rs.getObject("round_no", Integer.class))),
                campaignId, roundNo);
        LinkedHashMap<String, CampaignActionRow> last = new LinkedHashMap<>();
        for (RoundActionRow row : rows) {
            if (row.actorCampaignCharacterId() != null) {
                // 顺序遍历 + 覆盖 = 「每角色最后一条」；本回合没行动过的角色不会出现在这里
                last.put(row.actorCampaignCharacterId(), row.action());
            }
        }
        return last;
    }

    /** （D95）镜像行的种族名：立绘默认值要按「种族名 × 性别」挑图，镜像只存 race_id，回查一次名字。 */
    private String raceNameOfMirror(String raceId) {
        if (raceId == null) {
            return null;
        }
        List<String> names = jdbc.queryForList(
                "select race_name from public.t_race where race_id = ?", String.class, raceId);
        return names.isEmpty() ? null : names.get(0);
    }

    /** 角色数值列「读出空值按 0」（批次 95 / 契约 §88.2 第 2 条）；唯一例外是 actionPoint。 */
    private static Integer zero(Integer value) {
        return value == null ? 0 : value;
    }

    // ---------- 战斗 ----------


    /** 角色在指定地图上的 `ON_MAP` 位置行；没有则 `null`（与 `BattleService#positionOf` 同判据）。 */
    private PositionRef positionOf(String characterId, String mapId) {
        if (characterId == null || mapId == null) {
            return null;
        }
        return jdbc.query(
                "select row_no, col_no from public.t_character_position"
                        + " where character_id = ? and map_id = ? and status = ?",
                rs -> rs.next() ? new PositionRef(
                        rs.getObject("row_no", Integer.class), rs.getObject("col_no", Integer.class)) : null,
                characterId, mapId, POSITION_ON_MAP);
    }

    // ---------- 内部取值对象 ----------

    private record CampaignRow(String campaignId, String campaignName, String shopId, String scenarioId,
                               String status, Integer roundNo, Integer currentChapterNo) {
    }

    private record ChapterRef(String chapterId, String chapterName) {
    }

    private record MapRef(String mapId, String mapSnapshotId, String mapName,
                          Integer rowCount, Integer colCount, String mapType) {
    }

    private record CharacterRow(String campaignCharacterId, String characterId, String characterName,
                                String characterKind, String ownerUserId, String combatStatus, String status,
                                Integer turnOrder,
                                // ---- （契约 §60.1 第 3 条）：角色详情 ----
                                String ownerNickname, Integer level, String professionId,
                                String professionName, Integer professionLevel,
                                Integer exp, Integer professionExp,
                                Integer healthPoint, Integer maxHealthPoint,
                                Integer spiritPoint, Integer maxSpiritPoint,
                                Integer professionPoint, Integer mindPoint,
                                // ---- （契约 §5）：立绘解析要用的三列 ----
                                // portrait_url 是**用户填的值**（不是生效值），gender / race_name 供
                                // DefaultAssets 挑默认图；三者一起算出视图里的 portraitUrl。
                                String portraitUrl, String portraitLowUrl, String portraitDeadUrl,
                                String gender, String raceName,
                                // ---- （批次 118）：角色介绍（玩家卡侧取 T_CHARACTER.background）----
                                String background,
                                // （批次 132）：角色当前所在地图（最近一条 ON_MAP 行）
                                String onMapId,
                                // （批次 153）：角色当前所在地图属于第几章（没有位置行 → null）
                                Integer onMapChapterNo,
                                // （D167 / 契约 §140.3）：视野距离（实际卡列）与共享开关（本战役行）
                                Integer visionRange, Integer visionSharedToPlayers,
                                // （用户 2026-12-19）：主持人指定参与行动排序（本战役行）
                                Integer turnDesignated,
                                Integer aiHosted,
                                String personaId) {
    }

    /** 仅对在用普通 NPC 计算「不可指定 AI 托管」的可读原因；玩家卡 / 固定物 / 停用卡为 null。 */
    private String aiHostingBlockedReason(CharacterRow row) {
        if (!CharacterKinds.NPC.equals(row.characterKind()) || !CAMPAIGN_CHARACTER_ACTIVE.equals(row.status())) {
            return null;
        }
        return characterPersonaService.bindableBlockedReason(row.personaId(), row.ownerUserId());
    }

    /**
     * 每个战役角色最近一次「降级类」终态留痕的失败原因（按时间倒序取第一条）。
     * 只取 FAILED 或已达动作上限的 EXECUTED；REQUESTING / REJECTED / ABANDONED 不算降级，
     * 避免主持人手动取消托管后，迟到响应作废的原因被显示成「AI 已降级并关闭」。
     */
    private Map<String, String> latestAiFailureReasons(String campaignId) {
        Map<String, String> result = new HashMap<>();
        jdbc.query("select campaign_character_id, failure_reason from public.t_ai_action_call"
                        + " where campaign_id = ? and campaign_character_id is not null"
                        + " and (status = 'FAILED' or (status = 'EXECUTED' and failure_reason is not null))"
                        + " order by created_at desc, call_id desc",
                rs -> {
                    String ccId = rs.getString("campaign_character_id");
                    if (ccId != null && !result.containsKey(ccId)) {
                        result.put(ccId, rs.getString("failure_reason"));
                    }
                }, campaignId);
        return result;
    }

    /** （批次 147）本回合某角色最后一条行动的判定依据：气泡只看 `actionType` 与 `sayText`。 */
    private record CampaignActionRow(String actionId, String actionType, String sayText, Integer roundNo) {
    }

    /** （批次 147）本回合行动行的读取载体：行动者 + 该行的判定依据（用于逐角色覆盖）。 */
    private record RoundActionRow(String actorCampaignCharacterId, CampaignActionRow action) {
    }


    private record PositionRef(Integer rowNo, Integer colNo) {
    }
}

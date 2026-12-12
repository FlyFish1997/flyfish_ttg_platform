package com.flyfish.prd.campaign;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 战役接口（§14.3 店家侧 + 玩家侧的战役部分）。
 *
 * 权限分两层，别写混：
 * - **写接口一律 {@code Roles.SHOP_OR_ADMIN}**（建战役 / 改战役 / 拉人 / 移人 / 排场次 /
 *   结束 / 取消）——玩家调 → **40300**，在进服务层之前就被挡下；
 * - **读接口**里，店家侧的两个列表（`/mine`、`/history`）也挂 {@code SHOP_OR_ADMIN}；
 *   而**玩家要用的三个**（`/joined`、`/joined/history`、`/{campaignId}`）只要求登录——
 *   能看到什么由**归属与成员关系**决定：不是自己的战役 → **40411**
 *   （不可见即 404，与 §14.1 的判法一致）。
 *
 * ⚠️ **`/history` 与 `/{campaignId}` 的声明顺序**在本类里是安全的：Spring 的路径匹配
 * **字面量优先于模板变量**，`/mine`、`/history`、`/joined` 不会被 `/{campaignId}` 吃掉。
 * （§14.6 提醒的是前端路由顺序，那是另一回事。）
 */
@RestController
@RequestMapping("/api/campaigns")
public class CampaignController {

    private final CampaignService campaignService;
    /**
     * 成员回归（批次 153 / 契约 §144.6）：拉人后要把该成员此前的玩家卡恢复在用（R10 的反向）。
     *
     * <p>为什么编排放在 {@link CampaignCharacterService}：它本来就依赖 `CampaignService`（借可见性），
     * 反向注入会成环；控制器同时持有两边，只负责选入口。
     */
    private final CampaignCharacterService campaignCharacterService;

    public CampaignController(CampaignService campaignService,
                              CampaignCharacterService campaignCharacterService) {
        this.campaignService = campaignService;
        this.campaignCharacterService = campaignCharacterService;
    }

    /** 建战役：`shop_id` = 当前店家；剧本必须在这个店家的书架上（校验 2）。 */
    @PostMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.CampaignView> create(
            @Valid @RequestBody CampaignDtos.CreateCampaignRequest request) {
        return ApiResponse.ok(campaignService.create(CurrentUser.id(), request));
    }

    /** 我的战役：**只返回未结束的**（筹备中 / 进行中，§14.6）；历史走 {@code /history}。 */
    @GetMapping("/mine")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<CampaignDtos.CampaignView>> mine() {
        return ApiResponse.ok(campaignService.listMine(CurrentUser.id()));
    }

    /**
     * 我的**历史战役**（含场次数与出勤概况）——用户要的"管理历史战役"就是它。
     * 必须在 `/{campaignId}` 之前被匹配到；Spring 按字面量优先，无需手工排序。
     */
    @GetMapping("/history")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<CampaignDtos.CampaignHistoryView>> history() {
        return ApiResponse.ok(campaignService.listHistory(CurrentUser.id()));
    }

    /** 玩家侧：我参加的战役（在团 + 战役未结束），`myAttendance` 为 null。 */
    @GetMapping("/joined")
    public ApiResponse<List<CampaignDtos.JoinedCampaignView>> joined() {
        return ApiResponse.ok(campaignService.listJoined(CurrentUser.id()));
    }

    /** 玩家侧：我的历史对局（含我在其中的出勤）。 */
    @GetMapping("/joined/history")
    public ApiResponse<List<CampaignDtos.JoinedCampaignView>> joinedHistory() {
        return ApiResponse.ok(campaignService.listMyHistory(CurrentUser.id()));
    }

    /** 详情：店家或**成员**可见，其他人 → 40411。 */
    @GetMapping("/{campaignId}")
    public ApiResponse<CampaignDtos.CampaignView> detail(@PathVariable String campaignId) {
        return ApiResponse.ok(campaignService.detail(campaignId, CurrentUser.id()));
    }

    /**
     * **战役世界观（只读）**（契约 §149.5 / 业务规则 §90 R4；批次 159）。
     *
     * <p>战役可见者（店家 / 管理员 / 本战役成员）可读，别人 → {@code 40411}；
     * 数据源只有剧本发布时冻结的 {@code T_SCENARIO_WORLDVIEW_SNAPSHOT}，
     * **没有世界观时 {@code data = null}**（不是 404，前端按空态展示）。
     */
    @GetMapping("/{campaignId}/worldview")
    public ApiResponse<CampaignDtos.CampaignWorldviewView> worldview(@PathVariable String campaignId) {
        return ApiResponse.ok(campaignService.worldview(campaignId, CurrentUser.id()));
    }

    /** 改战役：名字 / 简介 / 人数上限 / 起止日期（**换剧本不做**）。 */
    @PutMapping("/{campaignId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.CampaignView> update(
            @PathVariable String campaignId,
            @Valid @RequestBody CampaignDtos.UpdateCampaignRequest request) {
        return ApiResponse.ok(campaignService.update(campaignId, CurrentUser.id(), request));
    }

    /**
     * **主持人推进章节**（契约 §64.2）：`{ "chapterNo":2 }`，不结束场次也能推。
     *
     * 挂 `SHOP_OR_ADMIN` → 玩家在这里就被挡成 `40300`；进服务层再判「是不是本战役的」，
     * **别的店家给 `40302`**（契约明确，与其它战役写接口的 40411 不同，见
     * `CampaignService#requireCampaignOperator` 的注释）。
     */
    @PutMapping("/{campaignId}/current-chapter")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.CurrentChapterView> advanceCurrentChapter(
            @PathVariable String campaignId,
            @Valid @RequestBody CampaignDtos.CurrentChapterRequest request) {
        return ApiResponse.ok(campaignService.advanceCurrentChapter(
                campaignId, CurrentUser.id(), request.chapterNo()));
    }

    /** **拉人**：只有该战役的店家能拉；目标必须是玩家；重复拉 → 40912。 */
    @PostMapping("/{campaignId}/members")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.CampaignMemberView> addMember(
            @PathVariable String campaignId,
            @Valid @RequestBody CampaignDtos.AddMemberRequest request) {
        // 批次 153 / 契约 §144.6：拉回一个曾经退团的玩家时，R10 停用的玩家卡要一并恢复在用
        // （否则「人在团里、角色栏没有他的卡」）。入口仍只有这一个。
        return ApiResponse.ok(campaignCharacterService.rejoinMember(
                campaignId, CurrentUser.id(), request.userId()));
    }

    /** 成员列表（含登录名与昵称）。店家或成员可见。 */
    @GetMapping("/{campaignId}/members")
    public ApiResponse<List<CampaignDtos.CampaignMemberView>> members(@PathVariable String campaignId) {
        return ApiResponse.ok(campaignService.listMembers(campaignId, CurrentUser.id()));
    }

    /** 移出成员：状态 → 已退团，**不删行**。 */
    @PostMapping("/{campaignId}/members/{memberId}/remove")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.CampaignMemberView> removeMember(
            @PathVariable String campaignId,
            @PathVariable String memberId) {
        return ApiResponse.ok(campaignService.removeMember(campaignId, CurrentUser.id(), memberId));
    }

    /** 排一场：`session_no` 服务端自增。 */
    @PostMapping("/{campaignId}/sessions")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.SessionView> createSession(
            @PathVariable String campaignId,
            @Valid @RequestBody CampaignDtos.CreateSessionRequest request) {
        return ApiResponse.ok(campaignService.createSession(campaignId, CurrentUser.id(), request));
    }

    /** 场次列表。店家或成员可见。 */
    @GetMapping("/{campaignId}/sessions")
    public ApiResponse<List<CampaignDtos.SessionView>> sessions(@PathVariable String campaignId) {
        return ApiResponse.ok(campaignService.listSessions(campaignId, CurrentUser.id()));
    }

    /** 结束战役（→ 已完结 + `end_date`）。 */
    @PostMapping("/{campaignId}/finish")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.CampaignView> finish(@PathVariable String campaignId) {
        return ApiResponse.ok(campaignService.finish(campaignId, CurrentUser.id()));
    }

    /** 取消战役（→ 已取消 + `end_date`）。 */
    @PostMapping("/{campaignId}/cancel")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.CampaignView> cancel(@PathVariable String campaignId) {
        return ApiResponse.ok(campaignService.cancel(campaignId, CurrentUser.id()));
    }

    /**
     * 暂停战役（用户 2026-12-13）：进行中 → 暂停中；暂停后所有角色都不能再行动，
     * 恢复（下面的 resume）后才可继续。
     *
     * 为什么是「同地址两个动作」而不是一个带参端点：暂停 / 恢复是两条独立的状态迁移，
     * 各自的前置状态不同（只能暂停进行中、只能恢复暂停中），做成两个端点后
     * 前端按钮与后端判据一一对应，不存在「传错参数把恢复当暂停」的余地。
     */
    @PostMapping("/{campaignId}/pause")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.CampaignView> pause(@PathVariable String campaignId) {
        return ApiResponse.ok(campaignService.pause(campaignId, CurrentUser.id()));
    }

    /** 恢复战役（暂停中 → 进行中）：恢复后角色可以继续行动。 */
    @PostMapping("/{campaignId}/resume")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignDtos.CampaignView> resume(@PathVariable String campaignId) {
        return ApiResponse.ok(campaignService.resume(campaignId, CurrentUser.id()));
    }
}

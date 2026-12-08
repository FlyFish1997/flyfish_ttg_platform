package com.flyfish.prd.campaign;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 开团的传输对象（§14.3 端点 + **§14.4 冻结的字段名**）。
 *
 * 两条纪律：
 * 1. **入参里没有 `campaignId` / `shopId` / `status`**——主键、归属与状态由服务端决定；
 * 2. **派生字段一律在 DTO 里拼好**（`scenarioName` / `shopName` / `memberCount` /
 *    `sessionCount` / `nextSessionAt` / `progressChapterName` / `attendanceSummary` /
 *    `myAttendance`）——§14.4 明写"前端不允许多次请求自己 join"。这也是本模块的读取方法
 *    为什么要批量取名字与计数，而不是把实体直接丢给前端。
 *
 * 出参一律**扁平**（战役字段不套 `campaign` 外壳），只有统计对象
 * {@link AttendanceSummary} 是嵌套的小对象（§14.6 明确要求嵌套，不摊平成四个字段）。
 */
public final class CampaignDtos {

    private CampaignDtos() {
    }

    // ---------- 读：战役世界观（契约 §149.5） ----------

    /**
     * 战役详情的**只读**世界观（契约 §149.5 / 业务规则 §90 R4）。
     *
     * <p>数据源只有 {@code T_SCENARIO_WORLDVIEW_SNAPSHOT}（剧本首次发布时冻结，**不新增战役级世界观表**）：
     * 实际世界观改了标题 / 正文 / 停用后，这里仍是发布快照。剧本发布时没有世界观 → 接口 {@code data = null}
     * （不是 404，前端按空态展示）。
     *
     * @param snapshotAt 快照创建时间（= 剧本首次发布时刻）；历史行可能为 {@code null}
     */
    public record CampaignWorldviewView(
            String worldviewId,
            String title,
            String content,
            LocalDateTime snapshotAt) {
    }

    // ---------- 请求：战役 ----------

    /** 建战役：`campaignName` / `scenarioId` 必填，其余可选（§14.6 的字段清单）。 */
    public record CreateCampaignRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 200) String campaignName,

            @jakarta.validation.constraints.NotBlank String scenarioId,

            @jakarta.validation.constraints.Size(max = 1000) String summary,

            Integer playerLimit,

            LocalDate startDate,

            LocalDate endDate) {
    }

    /**
     * 改战役：**除 `scenarioId` 外都可选**（`null` = 不改）。
     * **换剧本不做**——会让已有场次的进度章节悬空（§14.6）。
     */
    public record UpdateCampaignRequest(
            @jakarta.validation.constraints.Size(max = 200) String campaignName,

            @jakarta.validation.constraints.Size(max = 1000) String summary,

            Integer playerLimit,

            LocalDate startDate,

            LocalDate endDate) {
    }

    // ---------- 请求：成员 ----------

    /** 拉人：只传要拉进来的人；**只有该战役的店家能调**（用户明确口径）。 */
    public record AddMemberRequest(
            @jakarta.validation.constraints.NotBlank String userId) {
    }

    // ---------- 请求：场次 / 出勤 ----------

    public record CreateSessionRequest(
            LocalDateTime plannedStartAt,
            LocalDateTime plannedEndAt) {
    }

    public record UpdateSessionRequest(
            LocalDateTime plannedStartAt,
            LocalDateTime plannedEndAt,

            @jakarta.validation.constraints.Size(max = 2000) String summary) {
    }

    /**
     * 结束本场：`progressChapterId` 与 `summary` **都可选**（§14.6）——
     * 强制必填会让"本场没推进"没法记录。传了章节就必须属于该战役的剧本（校验第 5 条）。
     */
    public record FinishSessionRequest(
            String progressChapterId,

            @jakarta.validation.constraints.Size(max = 2000) String summary) {
    }

    /** 批量记出勤。请求体字段名是 **`records`**（§14.6 冻结）。 */
    public record AttendanceRequest(
            @jakarta.validation.constraints.NotNull @jakarta.validation.Valid List<AttendanceEntry> records) {
    }

    public record AttendanceEntry(
            @jakarta.validation.constraints.NotBlank String userId,

            @jakarta.validation.constraints.NotBlank String status) {
    }

    // ---------- 请求 / 出参：推进章节（契约 §64.2） ----------

    /**
     * 主持人推进章节的请求体：`{ "chapterNo": 2 }`（契约 §64.2 冻结的形状）。
     *
     * **刻意不用 `@NotNull`**：契约要求「参数不合法 → `40000`」发生在**归属与闸门判定之后**
     * （Lead 2026-11-01 明确了拒绝顺序：归属 → 闸门 → 参数 → 只能往前）。
     * 把必填校验挂在这里会让 Spring 在进服务层之前就答 `40000`，
     * 于是「已完结战役缺 chapterNo」会得到 `40000` 而不是 `40902`。与 `BattleActionRequest`
     * 「缺字段同样是 40000，但判断写在服务层」同一条做法。
     */
    public record CurrentChapterRequest(Integer chapterNo) {
    }

    /** 推进章节的成功响应：`{ campaignId, currentChapterNo }`。 */
    public record CurrentChapterView(
            String campaignId,
            Integer currentChapterNo) {
    }

    // ---------- 出参（§14.4） ----------

    /**
     * 店家侧的列表 / 详情共用视图。
     *
     * `nextSessionAt` = **计划中**场次里 `planned_start_at` 最早的一个（没有则 null）——
     * 前端"下一场什么时候"直接读它，不再自己扫场次列表。
     */
    public record CampaignView(
            String campaignId,
            String campaignName,
            String shopId,
            String scenarioId,
            String scenarioName,
            String status,
            LocalDate startDate,
            LocalDate endDate,
            Integer playerLimit,
            String summary,
            long memberCount,
            long sessionCount,
            LocalDateTime nextSessionAt,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            /**
             * 战役当前进度章节序号（契约 §64.2 / ②.5）：`T_CAMPAIGN.current_chapter_no`。
             *
             * **追加在最后**（不动既有字段顺序）：管理页的「推进章节」弹窗要列「当前进度之后的章节」。
             * 没有这个字段时前端只能按"最新场次进度"推——别人推进过、页面重新打开就会低估进度，
             * 候选里混进已推进过的章、点了报 `40951`；为拿真值去拉 `/board`（最大 4 万格）不值得。
             */
            Integer currentChapterNo) {
    }

    /**
     * 历史战役 = {@link CampaignView} 的全部字段 + {@link AttendanceSummary}。
     *
     * 契约 §64 同样在末尾追加 `currentChapterNo`（历史战役也有进度值，前端复用同一个详情组件时
     * 不必区分"这个战役是不是还在进行中"）。
     */
    public record CampaignHistoryView(
            String campaignId,
            String campaignName,
            String shopId,
            String scenarioId,
            String scenarioName,
            String status,
            LocalDate startDate,
            LocalDate endDate,
            Integer playerLimit,
            String summary,
            long memberCount,
            long sessionCount,
            LocalDateTime nextSessionAt,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            AttendanceSummary attendanceSummary,
            /** 当前进度章节序号（契约 §64 / 契约 ②.5）：口径同 {@link CampaignView#currentChapterNo}。 */
            Integer currentChapterNo) {

        public static CampaignHistoryView of(CampaignView view, AttendanceSummary attendanceSummary) {
            return new CampaignHistoryView(
                    view.campaignId(), view.campaignName(), view.shopId(), view.scenarioId(),
                    view.scenarioName(), view.status(), view.startDate(), view.endDate(),
                    view.playerLimit(), view.summary(), view.memberCount(), view.sessionCount(),
                    view.nextSessionAt(), view.createdAt(), view.updatedAt(), attendanceSummary,
                    view.currentChapterNo());
        }
    }

    /** 成员一项：带上登录名与昵称，前端不用再查账号。 */
    public record CampaignMemberView(
            String memberId,
            String campaignId,
            String userId,
            String loginName,
            String nickname,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static CampaignMemberView of(CampaignMemberEntity entity, String loginName, String nickname) {
            return new CampaignMemberView(entity.getMemberId(), entity.getCampaignId(), entity.getUserId(),
                    loginName, nickname, entity.getStatus(), entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    /**
     * 场次视图。
     *
     * `progressChapterName` 是派生字段（按 `progressChapterId` 取章节名，取不到就 null）。
     * **注意这里没有 `attendance`**：出勤走 `GET /api/sessions/{id}/attendance`（§14.6 新增），
     * 免得每次拉场次列表都拖着一堆出勤行。
     *
     * `SESSION_STATUS` 里**没有"进行中"**（§14.6）：开始后仍是 `PLANNED`，
     * "进行中"由 `actualStartAt != null && actualEndAt == null` 表达。
     */
    public record SessionView(
            String sessionId,
            String campaignId,
            Integer sessionNo,
            String progressChapterId,
            String progressChapterName,
            LocalDateTime plannedStartAt,
            LocalDateTime plannedEndAt,
            LocalDateTime actualStartAt,
            LocalDateTime actualEndAt,
            String status,
            String summary,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static SessionView of(SessionEntity entity, String progressChapterName) {
            return new SessionView(entity.getSessionId(), entity.getCampaignId(), entity.getSessionNo(),
                    entity.getProgressChapterId(), progressChapterName,
                    entity.getPlannedStartAt(), entity.getPlannedEndAt(),
                    entity.getActualStartAt(), entity.getActualEndAt(), entity.getStatus(),
                    entity.getSummary(), entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    /**
     * 某一场的出勤一项（店家侧）。
     *
     * **`status = null` 表示"这个人这一场还没记"**（§14.6 明确要求"前端能显示未记录"），
     * 这时 `attendanceId` / `createdAt` / `updatedAt` 也一并是 `null`——因为**库里还没有行**，
     * 不能假装有一条 blank 记录。
     */
    public record AttendanceView(
            String attendanceId,
            String sessionId,
            String userId,
            String loginName,
            String nickname,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static AttendanceView of(SessionAttendanceEntity entity, String loginName, String nickname) {
            return new AttendanceView(entity.getAttendanceId(), entity.getSessionId(), entity.getUserId(),
                    loginName, nickname, entity.getStatus(), entity.getCreatedAt(), entity.getUpdatedAt());
        }

        /** 还没记的成员：占位一行，`status` 与三个 id / 时间字段都是 null。 */
        public static AttendanceView unrecorded(String sessionId, String userId,
                                                String loginName, String nickname) {
            return new AttendanceView(null, sessionId, userId, loginName, nickname, null, null, null);
        }
    }

    /**
     * 玩家侧的「我参加的战役」/「历史对局」。
     *
     * `myAttendance` **只有 `/joined/history` 有值**，进行中的列表里为 `null`（§14.4）——
     * 正在打的团还没有"这局的出勤成绩"可言。
     */
    public record JoinedCampaignView(
            String campaignId,
            String campaignName,
            String status,
            String scenarioId,
            String scenarioName,
            String shopId,
            String shopName,
            long memberCount,
            long sessionCount,
            LocalDate startDate,
            LocalDate endDate,
            LocalDateTime nextSessionAt,
            AttendanceSummary myAttendance) {
    }

    /** 玩家看自己的单场出勤：`status = null` = 这一场还没记我。 */
    public record MyAttendanceView(
            String sessionId,
            Integer sessionNo,
            String status,
            LocalDateTime plannedStartAt) {
    }

    /** 出勤概况：四个状态各多少条（§14.4：**就四个整数**，没有 total）。 */
    public record AttendanceSummary(int present, int late, int absent, int leave) {

        public static AttendanceSummary of(List<SessionAttendanceEntity> records) {
            int present = 0;
            int late = 0;
            int absent = 0;
            int leave = 0;
            for (SessionAttendanceEntity record : records) {
                switch (record.getStatus()) {
                    case AttendanceStatuses.PRESENT -> present++;
                    case AttendanceStatuses.LATE -> late++;
                    case AttendanceStatuses.ABSENT -> absent++;
                    case AttendanceStatuses.LEAVE -> leave++;
                    default -> {
                        // 未知状态不进四个数：字典之外的码值不该被悄悄算进任何一类
                    }
                }
            }
            return new AttendanceSummary(present, late, absent, leave);
        }
    }
}

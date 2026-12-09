package com.flyfish.prd.battle;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 战役桌面聚合读口（契约 §54.4 第二行 / §54.5）。
 *
 * 路径挂在战役下（`/api/campaigns/{campaignId}/board`），但**实现落在 battle 包**：
 * 桌面要拼的主体是「进行中战斗 + 当前行动者 + 参战者位置」——当前行动者只能问回合引擎
 * （{@link BattleService#currentActorParticipantId}），把它放进 campaign 包会让
 * 战役服务反向依赖战斗服务（与 `CampaignService` 刻意不注入 `CampaignCharacterService`
 * 的同一条依赖方向纪律相悖）。
 *
 * 权限：**只要求登录**，可见性由服务层判（§54.4：战役店家 / 在团玩家；别的店家 `40302`、
 * 其余 `40411`）——与其它读端点同一手法（Controller 挡匿名、Service 判归属）。
 *
 * ⚠️ 与 `CampaignController` 的 `/{campaignId}` 不冲突：那是 `GET /api/campaigns/{id}` 本身，
 * 这是它下面的 `/board` 子路径。
 */
@RestController
@RequestMapping("/api/campaigns")
public class CampaignBoardController {

    private final CampaignBoardService boardService;

    public CampaignBoardController(CampaignBoardService boardService) {
        this.boardService = boardService;
    }

    /**
     * 战役桌面：战役进度章节 + 该章地图 + 格子 + 落位 + 全部在场角色 + 进行中战斗（§54.5）。
     *
     * （契约 §64.2）：新增可选 `chapterNo` 查询参数——想看第几章的地图。
     * **不传 = 当前进度章节**；`1 ≤ chapterNo ≤ currentChapterNo`，否则 `40952`。
     * 章节切换是**查看参数、不落库**：不同用户可同时看不同章的地图，互不影响。
     */
    @GetMapping("/{campaignId}/board")
    public ApiResponse<CampaignBoardDtos.CampaignBoardView> board(
            @PathVariable String campaignId,
            @RequestParam(required = false) Integer chapterNo,
            /**
             * （批次 161 / 契约 §151）店家的「雾预览」：只看**渲染视角**，不改任何判定。
             *
             * <p>不传 / false = 主持人看全图（批次 148 口径）；true = 按玩家口径算一遍掩码。
             * 玩家传 true 无效果（他本来就是玩家口径）。这是**查看参数、不落库**。
             */
            @RequestParam(required = false, defaultValue = "false") boolean fogPreview) {
        return ApiResponse.ok(boardService.board(campaignId, CurrentUser.id(), chapterNo, fogPreview));
    }
}

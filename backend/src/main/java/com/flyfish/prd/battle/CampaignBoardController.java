package com.flyfish.prd.battle;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 战役桌面聚合读口（批次 49 / 契约 §54.4 第二行 / §54.5）。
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

    /** 战役桌面：战役进度章节 + 该章地图 + 格子 + 落位 + 全部在场角色 + 进行中战斗（§54.5）。 */
    @GetMapping("/{campaignId}/board")
    public ApiResponse<CampaignBoardDtos.CampaignBoardView> board(@PathVariable String campaignId) {
        return ApiResponse.ok(boardService.board(campaignId, CurrentUser.id()));
    }
}

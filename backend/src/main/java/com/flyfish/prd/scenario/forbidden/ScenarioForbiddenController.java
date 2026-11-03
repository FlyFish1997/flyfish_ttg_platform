package com.flyfish.prd.scenario.forbidden;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 剧本禁用清单接口（批次 70，契约 §69.3）。三个端点，接口数 236 → 239：
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/scenarios/{scenarioId}/forbidden` | `SHOP_OR_ADMIN`（**读也收紧**） |
 * | GET | `/api/scenarios/{scenarioId}/forbidden/candidates?forbiddenType=` | `SHOP_OR_ADMIN` |
 * | PUT | `/api/scenarios/{scenarioId}/forbidden` | `SHOP_OR_ADMIN` |
 *
 * **为什么读也挂 `SHOP_OR_ADMIN`**：剧本内容对玩家整体不可读，这是 2026-10-11 用户要求
 * 「玩家不能有这些权限」之后收紧的（见 {@link com.flyfish.prd.scenario.ScenarioController}
 * 类注释里的已知推论）。清单是剧本的一部分——玩家能从清单反推出这个剧本里有哪些技能 / 天赋 / 物品，
 * 那等于绕过「玩家看不到剧本内容」。玩家调用 → `40300`。
 *
 * **归属判定全在服务层**（`ScenarioService#requireOwnedBy`，由
 * {@link ScenarioForbiddenService} 调用）：剧本不存在 → `40400`；不是创建者 → `40302`。
 * **管理员不特殊**——他要改清单得自己就是剧本创建者（与 §68 的剧本写权同口径）。
 * 控制器里不写任何归属判断：那是服务层的唯一实现。
 *
 * 放在独立包 `scenario.forbidden` 而不是塞进 {@code scenario} 包：那个包已经承载剧本 / 章节 /
 * 转让 / 世界观挂载四件事，再加一张表 + 三个端点会让 `ScenarioService` 之外的类继续膨胀；
 * 而本模块自己有两处规则（第 82 / 83 条）与四个依赖模块（技能 / 天赋 / 物品 / 角色关联）。
 */
@RestController
@RequestMapping("/api/scenarios/{scenarioId}/forbidden")
public class ScenarioForbiddenController {

    private final ScenarioForbiddenService forbiddenService;

    public ScenarioForbiddenController(ScenarioForbiddenService forbiddenService) {
        this.forbiddenService = forbiddenService;
    }

    /** 读三份清单（每条带定义视图，列表页不许前端再打一次）。 */
    @GetMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioForbiddenDtos.ForbiddenView> view(@PathVariable String scenarioId) {
        return ApiResponse.ok(forbiddenService.view(scenarioId, CurrentUser.id()));
    }

    /**
     * 「加进清单」下拉的候选定义，**已按候选范围（第 82 条）过滤**、只出启用中的定义。
     *
     * `forbiddenType` 缺失 / 空白 / 不在字典 `FORBIDDEN_TYPE` 里 → `40000`（服务层判）。
     */
    @GetMapping("/candidates")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<ScenarioForbiddenDtos.ForbiddenEntryView>> candidates(
            @PathVariable String scenarioId,
            @RequestParam(required = false) String forbiddenType) {
        return ApiResponse.ok(forbiddenService.candidates(scenarioId, forbiddenType, CurrentUser.id()));
    }

    /**
     * **整体替换**三份清单：请求体给的是「这个剧本最终应该有哪些」，不是增量。
     * `null` 与空数组都按「清空」处理。判序与错误码见 {@link ScenarioForbiddenService} 类注释。
     *
     * **请求体是必填的**（默认 {@code required = true}）：整个 body 缺失时让框架抛
     * `HttpMessageNotReadableException` → `40000`（`GlobalExceptionHandler` 的统一翻译），
     * 而不是当成「三个列表都为 null」把清单清空——那是「漏传一个参数」变成一个破坏性操作。
     * 清空要显式写 `{"talentIds":[],"skillIds":[],"itemIds":[]}`。
     */
    @PutMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<ScenarioForbiddenDtos.ForbiddenView> replace(
            @PathVariable String scenarioId,
            @RequestBody ScenarioForbiddenDtos.SaveForbiddenRequest request) {
        return ApiResponse.ok(forbiddenService.replace(scenarioId, CurrentUser.id(), request));
    }
}

package com.flyfish.prd.race;

import com.flyfish.prd.common.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 种族数值接口（契约 §25.5，批次 17 新增 2 个端点；接口数 84 → 86）。
 *
 * | 方法 | 路径 | 谁 |
 * |---|---|---|
 * | GET | `/api/race-attrs` | **登录用户**（店家建 NPC 时要用种族值） |
 * | PUT | `/api/race-attrs/{raceId}` | **管理员** |
 *
 * GET 为什么只要登录、不要 {@code SHOP_OR_ADMIN}：玩家查看自己的角色卡时也要能显示
 * 「种族值」，而且它不含任何写能力；写那一侧才是管理员专属（种族是全局定义数据）。
 *
 * ⚠️ 契约 §25.5 把 PUT 的注解写成 {@code @PreAuthorize(Roles.ADMIN)}——`Roles.ADMIN` 的值是
 * 裸字符串 {@code "ADMIN"}，不是 SpEL，直接写进注解会启动即报错。项目里管理员专属的既有写法是
 * {@code @PreAuthorize("hasRole('ADMIN')")}（见 {@code AdminController}），这里沿用那一份。
 */
@RestController
@RequestMapping("/api")
public class RaceAttrController {

    private final RaceAttrService raceAttrService;

    public RaceAttrController(RaceAttrService raceAttrService) {
        this.raceAttrService = raceAttrService;
    }

    @GetMapping("/race-attrs")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<List<RaceAttrDtos.RaceAttrView>> list() {
        return ApiResponse.ok(raceAttrService.listAll());
    }

    @PutMapping("/race-attrs/{raceId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<RaceAttrDtos.RaceAttrView> replace(
            @PathVariable String raceId,
            @RequestBody RaceAttrDtos.ReplaceRaceAttrRequest request) {
        return ApiResponse.ok(raceAttrService.replace(raceId,
                request.strength(), request.constitution(), request.spirit(),
                request.agility(), request.charm()));
    }
}

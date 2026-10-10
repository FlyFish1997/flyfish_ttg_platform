package com.flyfish.prd.dict;

import com.flyfish.prd.common.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 字典查询接口。两个端点，都是只读：
 *
 * | 方法 | 路径 | 说明 |
 * |---|---|---|
 * | GET | `/api/dicts` | 全量，按 `dictType` 分组，只含启用项 |
 * | GET | `/api/dicts/{dictType}` | 单个类型；类型不存在 → **空数组**（不是 404） |
 *
 * **两个都要求登录**（任何登录用户可读），但**刻意不挂 `@PreAuthorize`**——
 * 它们对角色没有要求，挂上只会多一层无用判定。
 *
 * ⚠️ 也**刻意不把它们加进 SecurityConfig 的 permitAll**：字典是内部码表，
 * 匿名不该能枚举出系统里有哪些枚举值。
 */
@RestController
@RequestMapping("/api")
public class DictController {

    private final DictService dictService;

    public DictController(DictService dictService) {
        this.dictService = dictService;
    }

    @GetMapping("/dicts")
    public ApiResponse<List<DictDtos.DictGroupView>> all() {
        return ApiResponse.ok(dictService.listGrouped());
    }

    @GetMapping("/dicts/{dictType}")
    public ApiResponse<List<DictDtos.DictItemView>> byType(@PathVariable String dictType) {
        return ApiResponse.ok(dictService.listByType(dictType));
    }
}

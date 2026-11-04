package com.flyfish.prd.dict;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 字典查询（只读）。
 *
 * 两条已冻结的读口径：
 *
 * 1. **只出启用项**（`status = 1`）——停用项不出接口，前端不需要自己筛；
 * 2. **顺序是契约的一部分**：先按 `dictType` 分组，组内按 `sortNo` 升序、
 *    同一 `sortNo` 时按 `itemCode`。排序在 SQL 里做（见 {@link DictItemRepository}），
 *    这里只负责"同类型归到一起且保持已有顺序"。
 *
 * 访问控制：**任何登录用户都能读**（下拉框人人都要），所以不挂 `@PreAuthorize`；
 * 但**不放 permitAll**——匿名仍然拿 401，见 SecurityConfig 的 `anyRequest().authenticated()`。
 *
 * 本类**只有读**：码值的维护（新增 / 修改 / 启停）在契约 §35 起由 {@link DictAdminService}
 * 承担（契约 §35.2）——写侧必须能看见停用项、判重时**不能**带 `status` 条件，
 * 混进这里迟早会把"只出启用项"的读口径带歪。
 */
@Service
public class DictService {

    private final DictItemRepository repository;

    public DictService(DictItemRepository repository) {
        this.repository = repository;
    }

    /**
     * 全量，按 `dictType` 分组。
     *
     * 为什么外层顺序也就是 `dictType` 升序：查询已经按它排好序，`LinkedHashMap` 保持插入顺序，
     * 于是"分组"这一步不会打乱它。**顺序确定**很要紧——否则前端每次刷新拿到的组序都可能不同。
     */
    @Transactional(readOnly = true)
    public List<DictDtos.DictGroupView> listGrouped() {
        List<DictItemEntity> enabled = repository
                .findByStatusOrderByDictTypeAscSortNoAscItemCodeAsc(DictItemEntity.STATUS_ENABLED);

        Map<String, List<DictDtos.DictItemView>> grouped = new LinkedHashMap<>();
        for (DictItemEntity item : enabled) {
            grouped.computeIfAbsent(item.getDictType(), key -> new ArrayList<>())
                    .add(DictDtos.DictItemView.of(item));
        }

        return grouped.entrySet().stream()
                .map(entry -> new DictDtos.DictGroupView(entry.getKey(), List.copyOf(entry.getValue())))
                .toList();
    }

    /**
     * 单个字典类型。
     *
     * **类型不存在（或它的项全被停用）时返回空数组，不是 404**：字典类型是"取值集合"，
     * 前端会拿它去渲染一个空下拉框，404 会逼前端把"没配字典"当成错误处理。
     */
    @Transactional(readOnly = true)
    public List<DictDtos.DictItemView> listByType(String dictType) {
        return repository
                .findByDictTypeAndStatusOrderBySortNoAscItemCodeAsc(dictType, DictItemEntity.STATUS_ENABLED)
                .stream()
                .map(DictDtos.DictItemView::of)
                .toList();
    }

    /**
     * **码值归属校验**（契约 §26 起使用）：某个字段的值必须取指定字典的**启用**码值。
     *
     * 为什么要有它：写接口的字段（物品类型 / 防具部位 / 装备槽 / 属性码）都是"取字典 X"，
     * 而**数据库不做字典约束**（约定 6 只要求码值集中管理，没有外键）。不校验就等于
     * 允许把 {@code "SWORD"} 这种拼错的值落库，之后所有按码值分支的判断都静默走偏。
     *
     * 失败报 {@code 40000}（字段值不合法），与契约 §26.4「其余参数非法」同档——
     * 这是一个**字段值**问题，不是"这东西不存在"。停用项也算不存在：码值的启用状态由
     * 字典维护方决定，接口只出启用项（{@link #listByType}），写入口不能比读入口更宽。
     *
     * 读全部同类型项再比对（一条小查询）：字典类型是几十条量级的小表，比给
     * {@code exists} 再拼一条 SQL 更直白；数量真长起来时这里是一次显式替换。
     */
    @Transactional(readOnly = true)
    public void requireCode(String dictType, String code, String fieldLabel) {
        boolean found = repository
                .findByDictTypeAndStatusOrderBySortNoAscItemCodeAsc(dictType, DictItemEntity.STATUS_ENABLED)
                .stream()
                .anyMatch(item -> item.getItemCode().equals(code));
        if (!found) {
            throw new BizException(ErrorCode.PARAM_INVALID, fieldLabel + " 必须取字典 " + dictType);
        }
    }
}

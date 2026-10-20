package com.flyfish.prd.dict;

import java.math.BigDecimal;
import java.util.List;

/**
 * 字典的传输对象。
 *
 * ⚠️ {@link DictItemView} 的**字段名是冻结契约**：前端 `frontend/src/api/types.ts` 里的
 * `DictItemView` 按这 11 个名字写死了，改名字等于同时改前端，不能单方面动。
 *
 * 公开读**不做"停用项也带上 status 让前端自己筛"**这种设计：停用项根本不出公开读，
 * 这样下拉框拿到的每一项都是可直接渲染的。批次 28 的管理员全量查询是**另一个出口**
 * （§35.2）：它含停用项，维护页靠 `status` 标记区分——两个出口共用同一个 11 字段视图。
 */
public final class DictDtos {

    private DictDtos() {
    }

    public record DictItemView(
            String dictId,
            String dictType,
            String itemCode,
            String itemLabel,
            String itemShort,
            Integer sortNo,
            Integer status,
            String colorValue,
            BigDecimal numValue,
            String parentCode,
            String remark) {

        public static DictItemView of(DictItemEntity entity) {
            return new DictItemView(
                    entity.getDictId(), entity.getDictType(), entity.getItemCode(),
                    entity.getItemLabel(), entity.getItemShort(), entity.getSortNo(),
                    entity.getStatus(), entity.getColorValue(), entity.getNumValue(),
                    entity.getParentCode(), entity.getRemark());
        }
    }

    /** 一个字典类型 + 它的码值项。公开读只含**启用项**；管理员全量查询（批次 28，§35.2）含停用项，项的形状相同。 */
    public record DictGroupView(String dictType, List<DictItemView> items) {
    }

    // ---------- 管理员写入口（批次 28，契约 §35.2）----------

    /**
     * 新建码值（`POST /api/dicts/{dictType}`）。
     *
     * 不收 `status`（新建恒 `1` 启用）也不收 `dictId`（主键服务端生成）；
     * `sortNo` 缺省按 0 读、`colorValue` 缺省 null。校验顺序见 {@code DictAdminService#create}。
     */
    public record CreateDictItemRequest(
            String itemCode,
            String itemLabel,
            Integer sortNo,
            String colorValue) {
    }

    /**
     * 改名称 / 排序 / 颜色（`PUT /api/dicts/{dictType}/items/{dictId}`）。
     *
     * **整体替换**：`sortNo` 缺省 0、`colorValue` 缺省 null = 清空，不是"这一项不改"。
     * 刻意**不收 `itemCode`**（码值是落库真值，改它等于换一个码）与 `status`（启停是独立端点）；
     * 请求体里多传这两个字段会被容器忽略、不生效（契约 §35.2 末段，不作为判据）。
     */
    public record UpdateDictItemRequest(
            String itemLabel,
            Integer sortNo,
            String colorValue) {
    }
}

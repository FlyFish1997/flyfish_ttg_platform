package com.flyfish.prd.dict;

import java.math.BigDecimal;
import java.util.List;

/**
 * 字典的传输对象。
 *
 * ⚠️ {@link DictItemView} 的**字段名是冻结契约**：前端 `frontend/src/api/types.ts` 里的
 * `DictItemView` 按这 11 个名字写死了，改名字等于同时改前端，不能单方面动。
 *
 * 出参**不做"停用项也带上 status 让前端自己筛"**这种设计：停用项根本不出接口，
 * 这样前端拿到的每一项都是可直接渲染的。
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

    /** 一个字典类型 + 它的启用项。`GET /api/dicts` 返回的就是它的数组。 */
    public record DictGroupView(String dictType, List<DictItemView> items) {
    }
}

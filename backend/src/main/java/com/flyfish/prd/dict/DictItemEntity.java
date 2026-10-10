package com.flyfish.prd.dict;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/**
 * 数据字典项。对应 {@code T_DICT_ITEM}——**码值与中文含义的对照表**。
 *
 * 真源是 {@code tools/schema/designs/t-dict-item.json}，这里只映射，不靠 JPA 反改表。
 *
 * 只映射**接口要出的 11 列**：`reserve_1/2/3` 与时间戳不映射——本期没有对外的读写口径，
 * 映射了也只是多一处要维护的空字段。
 *
 * 约定 6（枚举值走字典，不写死在代码里）的落点：前端所有下拉框都从这个接口拿数据，
 * 所以这张表里的 `item_label` / `color_value` 是**显示层唯一真源**。
 */
@Entity
@Table(name = "T_DICT_ITEM")
public class DictItemEntity {

    /** `status` 列的语义：1 启用 / 0 停用。查询恒带这个条件，停用项不出接口。 */
    public static final int STATUS_ENABLED = 1;

    @Id
    @Column(name = "DICT_ID", length = 32, nullable = false)
    private String dictId;

    /** 字典类型编码，如 {@code CAMPAIGN_STATUS}。分组查询就是按它归堆。 */
    @Column(name = "DICT_TYPE", length = 64)
    private String dictType;

    /** 代码，如 {@code IN_PROGRESS}。**落库的是它**，不是中文含义。 */
    @Column(name = "ITEM_CODE", length = 64)
    private String itemCode;

    @Column(name = "ITEM_LABEL", length = 200)
    private String itemLabel;

    @Column(name = "ITEM_SHORT", length = 64)
    private String itemShort;

    /** 同类型内排序号，升序。 */
    @Column(name = "SORT_NO")
    private Integer sortNo;

    /** 0 停用 / 1 启用。 */
    @Column(name = "STATUS")
    private Integer status;

    /** 显示颜色，约定存 {@code #RRGGBB}。 */
    @Column(name = "COLOR_VALUE", length = 32)
    private String colorValue;

    /** 参与计算的数值（`numeric(18,2)`）。用 {@link BigDecimal} 而不是 double，避免二进制浮点误差。 */
    @Column(name = "NUM_VALUE", precision = 18, scale = 2)
    private BigDecimal numValue;

    /** 上级代码，非树形字典留空。 */
    @Column(name = "PARENT_CODE", length = 64)
    private String parentCode;

    @Column(name = "REMARK", length = 500)
    private String remark;

    protected DictItemEntity() {
    }

    public String getDictId() {
        return dictId;
    }

    public void setDictId(String dictId) {
        this.dictId = dictId;
    }

    public String getDictType() {
        return dictType;
    }

    public void setDictType(String dictType) {
        this.dictType = dictType;
    }

    public String getItemCode() {
        return itemCode;
    }

    public void setItemCode(String itemCode) {
        this.itemCode = itemCode;
    }

    public String getItemLabel() {
        return itemLabel;
    }

    public void setItemLabel(String itemLabel) {
        this.itemLabel = itemLabel;
    }

    public String getItemShort() {
        return itemShort;
    }

    public void setItemShort(String itemShort) {
        this.itemShort = itemShort;
    }

    public Integer getSortNo() {
        return sortNo;
    }

    public void setSortNo(Integer sortNo) {
        this.sortNo = sortNo;
    }

    public Integer getStatus() {
        return status;
    }

    public void setStatus(Integer status) {
        this.status = status;
    }

    public String getColorValue() {
        return colorValue;
    }

    public void setColorValue(String colorValue) {
        this.colorValue = colorValue;
    }

    public BigDecimal getNumValue() {
        return numValue;
    }

    public void setNumValue(BigDecimal numValue) {
        this.numValue = numValue;
    }

    public String getParentCode() {
        return parentCode;
    }

    public void setParentCode(String parentCode) {
        this.parentCode = parentCode;
    }

    public String getRemark() {
        return remark;
    }

    public void setRemark(String remark) {
        this.remark = remark;
    }
}

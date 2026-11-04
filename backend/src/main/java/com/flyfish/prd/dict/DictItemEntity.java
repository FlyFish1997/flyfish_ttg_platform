package com.flyfish.prd.dict;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 数据字典项。对应 {@code T_DICT_ITEM}——**码值与中文含义的对照表**。
 *
 * 真源是 {@code tools/schema/designs/t-dict-item.json}，这里只映射，不靠 JPA 反改表。
 *
 * 映射**接口要出的 11 列** + 两个审计列。审计列（`created_at` / `updated_at`）**不对外**：
 * {@code DictItemView} 恒定 11 个字段（契约 §35.2）；但（契约 §35）起字典有了管理员写入口，
 * 新建 / 修改要落时间，否则维护页产生的行会缺「什么时候建的」。
 * `reserve_1/2/3` 仍不映射（没有用途就先别加噪声）。
 *
 * 约定 6（枚举值走字典，不写死在代码里）的落点：前端所有下拉框都从这个接口拿数据，
 * 所以这张表里的 `item_label` / `color_value` 是**显示层唯一真源**。
 */
@Entity
@Table(name = "T_DICT_ITEM")
public class DictItemEntity {

    /**
     * `status` 列的语义：1 启用 / 0 停用。
     * **公开读**恒带这个条件（停用项不出公开读）；管理员全量查询（契约 §35.2）是另一个出口。
     */
    public static final int STATUS_ENABLED = 1;

    /** 管理员 `/disable` 写入的停用态（契约 §35.2）：停用项不出公开读，但**仍占码值名**（§35.3）。 */
    public static final int STATUS_DISABLED = 0;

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

    /** 审计列：只写不读（不出接口），（契约 §35）起由管理员写入口维护。 */
    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected DictItemEntity() {
    }

    /** 新建一个字典项（管理员 `POST /api/dicts/{dictType}`）：主键与审计时间由服务层给，不靠数据库默认值。 */
    static DictItemEntity create(String dictId, LocalDateTime now) {
        DictItemEntity item = new DictItemEntity();
        item.dictId = dictId;
        item.createdAt = now;
        item.updatedAt = now;
        return item;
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

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}

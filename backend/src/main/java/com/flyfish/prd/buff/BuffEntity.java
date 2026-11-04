package com.flyfish.prd.buff;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 增减益定义。对应 {@code T_BUFF}（批次 71 / D74，契约 §70.2 / 业务规则契约 §28 R1）。
 *
 * 真源是 {@code tools/schema/designs/t-buff.json}，这里只映射，不靠 JPA 反改表（{@code ddl-auto: none}）。
 *
 * ## 这张表是「定义层」，效果行在 {@code T_BUFF_EFFECT}
 *
 * 效果**不在本表上**：一个增减益可以同时改多项（生命值 / 精神值 / 体力点 / 心灵点 / 职业点 / 五项属性），
 * 一行一种效果，见 {@link BuffEffectEntity} 与 {@link BuffService}。所以「方向」也不在本表：
 * {@link #buffCategory} 只是展示分类，正负由效果行的 {@code effect_value} 表达
 * （业务规则 §28 R3——一个 `DEBUFF` 完全可以带 `+5` 的精神值效果）。
 *
 * ## 三层结构里它是唯一的「模板库」
 *
 * 定义层（本表 + 效果行）→ 模板层（`T_MAP_CELL_BUFF`，地图编辑里挂靠）→ 实例层（`T_CAMPAIGN_BUFF`，
 * 按战役隔离的副本）。**实例行只存 `buff_id` 与剩余回合，效果行在读取时按本定义展开**——
 * 所以改本表的效果会立刻反映到未到期的实例上，这正是「只向前生效」纪律在定义层的落点（§70.7 第 3 条）。
 *
 * `reserve_1/2/3` 刻意不映射：本期没有对外的读写口径（与 {@code ItemEntity} / {@code SkillEntity}
 * 同一条纪律）。
 *
 * ## 创建者归属（契约 §70.3 / 业务规则 §28 R5）
 *
 * {@link #creatorId} 只决定**谁能维护**（写权，`40302`）与**与哪张地图同组**（组闸，`40311`），
 * 不决定「谁能用」：内部入口（{@link BuffService#requireExists} 一族）对历史定义不做任何过滤，
 * 停用也只在「新施加 / 新挂靠」时拦。
 */
@Entity
@Table(name = "T_BUFF")
public class BuffEntity {

    @Id
    @Column(name = "BUFF_ID", length = 32, nullable = false)
    private String buffId;

    /**
     * 创建人（存 {@code T_USER.user_id}，**可空**）。
     *
     * 可空是**兼容语义**：为空 = 归属列引入之前的历史增减益 / 平台官方内容，只有管理员能维护；
     * 店家对空归属的定义一律 `40302`（契约 §70.3，与技能 / 物品同一条）。
     * 列顺序排在 {@code buff_id} 之后，与 {@code T_ITEM} / {@code T_SKILL} / {@code T_TALENT} 同一位置口径。
     */
    @Column(name = "CREATOR_ID", length = 32)
    private String creatorId;

    @Column(name = "BUFF_NAME", length = 200)
    private String buffName;

    @Column(name = "BUFF_DESC", length = 2000)
    private String buffDesc;

    /**
     * 类别，取字典 {@code BUFF_CATEGORY}（{@link BuffCategories}）。
     *
     * **纯展示分类，不参与任何计算**：效果方向由 {@link BuffEffectEntity#getEffectValue()} 的正负表达。
     */
    @Column(name = "BUFF_CATEGORY", length = 64)
    private String buffCategory;

    /**
     * 默认持续回合（1..99）。
     *
     * 「默认」二字是判据：施加到角色（§70.7）与挂靠到地图格（§70.6）时都可以覆盖，
     * 只有在调用方没给持续回合时才取这一列。定义上**不存 0**——0 只可能出现在实例行的倒计时里。
     */
    @Column(name = "DURATION_ROUNDS")
    private Integer durationRounds;

    /** 效果说明（规则相关，先用文本描述；数值部分在 {@link BuffEffectEntity}）。 */
    @Column(name = "EFFECT_DESC", length = 2000)
    private String effectDesc;

    /** 状态，取字典 {@code ENABLE_STATUS}（{@link BuffStatuses}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected BuffEntity() {
    }

    /**
     * 新建一个定义：主键与审计时间由服务层给，状态由服务层定（新建恒启用）。
     *
     * {@code creatorId} 由写入口按令牌传（契约 §70.3：请求体里没有这一项）；
     * `null` 只给服务端自己的种子 / 夹具用，语义上是「平台官方内容」（对所有人可用、只有管理员能维护）。
     */
    static BuffEntity create(String buffId, String creatorId, LocalDateTime now) {
        BuffEntity buff = new BuffEntity();
        buff.buffId = buffId;
        buff.creatorId = creatorId;
        buff.createdAt = now;
        buff.updatedAt = now;
        return buff;
    }

    public String getBuffId() {
        return buffId;
    }

    public String getCreatorId() {
        return creatorId;
    }

    public String getBuffName() {
        return buffName;
    }

    public void setBuffName(String buffName) {
        this.buffName = buffName;
    }

    public String getBuffDesc() {
        return buffDesc;
    }

    public void setBuffDesc(String buffDesc) {
        this.buffDesc = buffDesc;
    }

    public String getBuffCategory() {
        return buffCategory;
    }

    public void setBuffCategory(String buffCategory) {
        this.buffCategory = buffCategory;
    }

    public Integer getDurationRounds() {
        return durationRounds;
    }

    public void setDurationRounds(Integer durationRounds) {
        this.durationRounds = durationRounds;
    }

    public String getEffectDesc() {
        return effectDesc;
    }

    public void setEffectDesc(String effectDesc) {
        this.effectDesc = effectDesc;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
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

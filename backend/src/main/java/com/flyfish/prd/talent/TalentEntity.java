package com.flyfish.prd.talent;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 天赋定义。对应 {@code T_TALENT}——真源是 {@code tools/schema/designs/t-talent.json}，
 * 这里只映射，不靠 JPA 反改表（{@code ddl-auto: none}）。
 *
 * 三条要读的口径（批次 29，契约 §36.2 / §36.3）：
 *
 * 1. `talent_type` 取字典 {@code TALENT_TYPE}，`talent_level` 从 1 起；
 *    **等级上限不在表上**：它是「类型字典项」的 `num_value`（为空 = 不限）——
 *    这是应用层校验第 51 条的落点，规则改上限只改字典，不改表（决策 38）。
 * 2. `effects`（天赋固有数值修正）**不在这张表上**：写进通用属性子表 {@code T_ATTR_VALUE}
 *    （{@code owner_type = TALENT}、属性码取字典 {@code CHAR_ATTR}），见 {@link TalentService}。
 * 3. 状态取字典 {@code ENABLE_STATUS}（{@link TalentStatuses}）；**没有删除**，只有启停。
 *
 * `reserve_1/2/3` 刻意不映射：本期没有对外的读写口径（与 {@code ItemEntity} 同一条纪律）。
 *
 * ## 创建者归属（接口契约 §68.2 / 业务规则契约 §26 R1）
 *
 * `creator_id` 只决定**谁能维护**（写权），不决定「谁能用」——后者看组，判定在
 * {@link com.flyfish.prd.ability.AbilityGroupGate}。新建时由服务端按令牌填，请求体里没有这一项。
 */
@Entity
@Table(name = "T_TALENT")
public class TalentEntity {

    @Id
    @Column(name = "TALENT_ID", length = 32, nullable = false)
    private String talentId;

    /**
     * 创建人（存 {@code T_USER.user_id}，**可空**）。
     *
     * 可空是**兼容语义**：为空 = 归属列引入之前的历史天赋 / 平台官方内容，只有管理员能维护；
     * 店家对空归属的天赋一律 `40302`（接口契约 §68.3）。列顺序排在 {@code talent_id} 之后
     * （与 {@code T_ITEM.creator_id} 同一位置口径）。
     */
    @Column(name = "CREATOR_ID", length = 32)
    private String creatorId;

    @Column(name = "TALENT_NAME", length = 200)
    private String talentName;

    @Column(name = "TALENT_DESC", length = 2000)
    private String talentDesc;

    /** 取字典 {@code TALENT_TYPE}；该项的 `num_value` 就是此类型允许的最高等级。 */
    @Column(name = "TALENT_TYPE", length = 64)
    private String talentType;

    /** 1 起；上限取类型字典项的 `num_value`（为空 = 不限）。 */
    @Column(name = "TALENT_LEVEL")
    private Integer talentLevel;

    /** 效果说明（规则相关，先用文本描述；数值部分在 {@code T_ATTR_VALUE}）。 */
    @Column(name = "EFFECT_DESC", length = 2000)
    private String effectDesc;

    /**
     * 必然先手（批次 47 / 契约 §52.2 / 应用层校验第 68 条）：**0 不声明 / 1 必然先手**；
     * `NULL`（历史行 / 未填）按 **0** 读，落库与视图都归一成 0 / 1。
     *
     * 它**不进有效属性**（不是 `CHAR_ATTR` 修正项）：只服务先手排序第 1 步，且判定还要求
     * 「角色持有该天赋行且生效 + 本定义启用」（{@link com.flyfish.prd.battle.BattleService}，§52.3）。
     */
    @Column(name = "FIRST_STRIKE")
    private Integer firstStrike;

    /**
     * 天赋图标图片地址（默认素材通用规则 §25 R2 / R3）：**可空**，存的就是"用户填了什么"。
     *
     * 为空 / 空白 = 用默认天赋图标；默认图地址**不落库**，由 {@link com.flyfish.prd.asset.DefaultAssets#talentIconUrl}
     * 在读侧补（§25 R3）——否则以后换默认图，历史天赋不会跟着变。列顺序在设计源里是
     * `first_strike` 之后、`status` 之前。
     */
    @Column(name = "ICON_URL", length = 500)
    private String iconUrl;

    /** 状态，取字典 {@code ENABLE_STATUS}（{@link TalentStatuses}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected TalentEntity() {
    }

    /**
     * 新建一个天赋定义：主键与审计时间由服务层给，状态由服务层定（启用）。
     *
     * `creatorId` 由写入口按令牌传（接口契约 §68.3）；**老签名保留**为「无归属」的重载——
     * 演示种子（{@code DemoDataSeeder}）与历史夹具不属于定义层，它们建出来的行语义上正是
     * 「平台官方内容 / 历史行」（`creator_id` 为空），所以不需要改调用点。
     */
    static TalentEntity create(String talentId, String creatorId, LocalDateTime now) {
        TalentEntity talent = new TalentEntity();
        talent.talentId = talentId;
        talent.creatorId = creatorId;
        talent.createdAt = now;
        talent.updatedAt = now;
        return talent;
    }

    /** 不指定创建者的旧签名（等价于 `create(talentId, null, now)`）。 */
    static TalentEntity create(String talentId, LocalDateTime now) {
        return create(talentId, null, now);
    }

    public String getTalentId() {
        return talentId;
    }

    public String getCreatorId() {
        return creatorId;
    }

    public void setCreatorId(String creatorId) {
        this.creatorId = creatorId;
    }

    public String getTalentName() {
        return talentName;
    }

    public void setTalentName(String talentName) {
        this.talentName = talentName;
    }

    public String getTalentDesc() {
        return talentDesc;
    }

    public void setTalentDesc(String talentDesc) {
        this.talentDesc = talentDesc;
    }

    public String getTalentType() {
        return talentType;
    }

    public void setTalentType(String talentType) {
        this.talentType = talentType;
    }

    public Integer getTalentLevel() {
        return talentLevel;
    }

    public void setTalentLevel(Integer talentLevel) {
        this.talentLevel = talentLevel;
    }

    public String getEffectDesc() {
        return effectDesc;
    }

    public void setEffectDesc(String effectDesc) {
        this.effectDesc = effectDesc;
    }

    public Integer getFirstStrike() {
        return firstStrike;
    }

    public void setFirstStrike(Integer firstStrike) {
        this.firstStrike = firstStrike;
    }

    public String getIconUrl() {
        return iconUrl;
    }

    public void setIconUrl(String iconUrl) {
        this.iconUrl = iconUrl;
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

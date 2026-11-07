package com.flyfish.prd.skill;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 技能定义。对应 {@code T_SKILL}——真源是 {@code tools/schema/designs/t-skill.json}，
 * 这里只映射，不靠 JPA 反改表（{@code ddl-auto:none}）。
 *
 * 三条要读的口径（契约 §36.2 / §36.3）：
 *
 * 1. `skill_type` 取字典 {@code SKILL_TYPE}，`skill_level` 从 1 起；
 *    **等级上限不在表上**：它是「类型字典项」的 `num_value`（为空 = 不限）——
 *    应用层校验第 51 条的落点（与天赋同一条规则）。
 * 2. `cost_point_type` / `cost_amount` 是**成对**的消耗字段（技能特有，§36.2）：
 *    `cost_point_type` 为空 = 不消耗点数，此时 `cost_amount` 必须为 0；
 *    非空时取字典 {@code POINT_TYPE} 的启用码值，`cost_amount` 1~999。
 * 3. `effects`（技能固有数值修正）**不在这张表上**：写进 {@code T_ATTR_VALUE}
 *    （{@code owner_type = SKILL}、属性码取字典 {@code CHAR_ATTR}），见 {@link SkillService}。
 *
 * `reserve_1/2/3` 刻意不映射：本期没有对外的读写口径（与 {@code ItemEntity} 同一条纪律）。
 *
 * ## 创建者归属（接口契约 §68.2 / 业务规则契约 §26 R1）
 *
 * `creator_id` 只决定**谁能维护**（写权），不决定「谁能用」——后者看组，判定在
 * {@link com.flyfish.prd.ability.AbilityGroupGate}。新建时由服务端按令牌填，请求体里没有这一项。
 */
@Entity
@Table(name = "T_SKILL")
public class SkillEntity {

    @Id
    @Column(name = "SKILL_ID", length = 32, nullable = false)
    private String skillId;

    /**
     * 创建人（存 {@code T_USER.user_id}，**可空**）。
     *
     * 可空是**兼容语义**：为空 = 归属列引入之前的历史技能 / 平台官方内容，只有管理员能维护；
     * 店家对空归属的技能一律 `40302`（接口契约 §68.3）。列顺序排在 {@code skill_id} 之后
     * （与 {@code T_ITEM.creator_id} 同一位置口径）。
     */
    @Column(name = "CREATOR_ID", length = 32)
    private String creatorId;

    @Column(name = "SKILL_NAME", length = 200)
    private String skillName;

    @Column(name = "SKILL_DESC", length = 2000)
    private String skillDesc;

    /** 取字典 {@code SKILL_TYPE}；该项的 `num_value` 就是此类型允许的最高等级。 */
    @Column(name = "SKILL_TYPE", length = 64)
    private String skillType;

    /** 1 起；上限取类型字典项的 `num_value`（为空 = 不限）。 */
    @Column(name = "SKILL_LEVEL")
    private Integer skillLevel;

    /** 效果说明（规则相关，先用文本描述；数值部分在 {@code T_ATTR_VALUE}）。 */
    @Column(name = "EFFECT_DESC", length = 2000)
    private String effectDesc;

    /** 消耗说明（规则相关，先用文本描述；数值部分在下面两列）。 */
    @Column(name = "COST_DESC", length = 500)
    private String costDesc;

    /** 施放消耗的点数类型，取字典 {@code POINT_TYPE}；为空 = 不消耗点数。 */
    @Column(name = "COST_POINT_TYPE", length = 64)
    private String costPointType;

    /** 每次施放消耗的点数（0~999；`cost_point_type` 为空时必须为 0）。 */
    @Column(name = "COST_AMOUNT")
    private Integer costAmount;

    /**
     * 施放后增益的持续回合（D53，契约 §39.2 / 应用层校验第 58 条）：
     * **0 或空 = 不产生增益**；1~99；**战斗内施放**时生效，每次进入新回合 `-1`（与 §38.4 的增益递减同一条）。
     *
     * 战斗外施放**不产生任何数值效果**（§39.1 不做；跨战斗持续状态登记 D56），
     * 所以这个字段只在战斗内施放时被读。
     */
    @Column(name = "BUFF_DURATION_ROUNDS")
    private Integer buffDurationRounds;

    /**
     * 必然先手（契约 §52.2 / 应用层校验第 68 条）：**0 不声明 / 1 必然先手**；
     * `NULL`（历史行 / 未填）按 **0** 读，落库与视图都归一成 0 / 1。
     *
     * 它**不进有效属性**：只服务先手排序第 1 步，且判定还要求「角色已装配该技能 + 本定义启用」
     * （{@link com.flyfish.prd.battle.BattleService}，§52.3；主动 / 被动技能都算）。
     */
    @Column(name = "FIRST_STRIKE")
    private Integer firstStrike;

    /**
     * 是否拥有复活效果（业务规则 §32 R4）：**1 有 / 0 无**；`NULL`（历史行 / 未填）按 **0** 读。
     *
     * 语义只有一条：**生命值归 0 的角色只可被拥有复活效果的技能与物品增加生命值**。
     * 本列不参与有效属性、不参与先手排序，也不改任何「能不能施放」的判定——
     * 它只在「给生命值 ≤ 0 的目标加血」这一步被读（见 {@link com.flyfish.prd.item.ItemUseService}）。
     *
     * 当前技能侧没有「增加生命值」的实现路径（`SKILL_CAST` 只生成 `T_BATTLE_BUFF` 的五属性修正），
     * 所以这一列在技能上暂时只是一个**已落库、可在接口与界面维护**的属性；
     * 出现技能加血路径时按同一条闸门生效（契约 §75.2 / §75.6）。
     */
    @Column(name = "REVIVE_EFFECT")
    private Integer reviveEffect;

    /**
     * 技能释放距离（契约 §59 / 应用层校验第 70 条；下界见契约 §77 / 业务规则 §34）：
     * 空 = 1；**0~99**。
     *
     * 只服务 `SKILL_CAST` / `SKILL_DAMAGE` 行动的距离判定
     * （{@link com.flyfish.prd.battle.BattleService}）：目标与本行动者的**切比雪夫距离**
     * （契约 §60.1，邻格 = 8 邻）必须 ≤ 它；
     * 对自身施放恒合法（距离 0）。**`0 = 只可以作用于自身`**：释放点只能是施放者所在格，
     * 距离 ≥ 1 → `40949`。数据库不拦范围，写入口在 {@link SkillService}。
     */
    @Column(name = "USE_RANGE")
    private Integer useRange;

    /**
     * 作用距离（契约 §76.1 / 业务规则 §33 R1）：**0~99**；`NULL`（历史行 / 未填）按 **0** 读。
     *
     * 语义：作用范围 = 与释放点**切比雪夫距离 `max(|行差|, |列差|)` ≤ 作用距离**的地图格
     * （0 = 只作用释放点这一格，即旧单目标行为；1 = 3×3；2 = 5×5）。
     * 距离算法与移动 / 攻击 / 使用物品 / 施放技能**同一口径**（§21.1，邻格 = 8 邻，斜向计入）。
     *
     * 只服务 `SKILL_DAMAGE` / `SKILL_CAST` 的作用集合解析（{@code BattleService}）；
     * 不作「能不能施放」的判定——那是 {@link #useRange}。数据库不拦范围，写入口在 {@link SkillService}。
     */
    @Column(name = "EFFECT_RANGE")
    private Integer effectRange;

    /**
     * 技能图标地址：**只存用户填的值**，可空（默认素材通用规则 §25 R3）。
     *
     * 默认图标**不落库**：为空就表示"用默认技能图标"，生效值在**读侧**由
     * {@link com.flyfish.prd.asset.DefaultAssets#skillIconUrl} 补出来。
     * 这条纪律对四类默认素材一致（剧本封面 / 世界观封面 / 角色立绘 / 技能图标），理由也一样——
     * 默认值一旦写进库，以后换默认图标素材时历史技能还挂着旧文件名，而那种退化要等很久才会有人发现。
     */
    @Column(name = "ICON_URL", length = 500)
    private String iconUrl;

    /** 状态，取字典 {@code ENABLE_STATUS}（{@link SkillStatuses}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected SkillEntity() {
    }

    /**
     * 新建一个技能定义：主键与审计时间由服务层给，状态由服务层定（启用）。
     *
     * `creatorId` 由写入口按令牌传（接口契约 §68.3）；**老签名保留**为「无归属」的重载——
     * 演示种子（{@code DemoDataSeeder}）与历史夹具不属于定义层，它们建出来的行语义上正是
     * 「平台官方内容 / 历史行」（`creator_id` 为空），所以不需要改调用点。
     */
    static SkillEntity create(String skillId, String creatorId, LocalDateTime now) {
        SkillEntity skill = new SkillEntity();
        skill.skillId = skillId;
        skill.creatorId = creatorId;
        skill.createdAt = now;
        skill.updatedAt = now;
        return skill;
    }

    /** 不指定创建者的旧签名（等价于 `create(skillId, null, now)`）。 */
    static SkillEntity create(String skillId, LocalDateTime now) {
        return create(skillId, null, now);
    }

    public String getSkillId() {
        return skillId;
    }

    public String getCreatorId() {
        return creatorId;
    }

    public void setCreatorId(String creatorId) {
        this.creatorId = creatorId;
    }

    public String getSkillName() {
        return skillName;
    }

    public void setSkillName(String skillName) {
        this.skillName = skillName;
    }

    public String getSkillDesc() {
        return skillDesc;
    }

    public void setSkillDesc(String skillDesc) {
        this.skillDesc = skillDesc;
    }

    public String getSkillType() {
        return skillType;
    }

    public void setSkillType(String skillType) {
        this.skillType = skillType;
    }

    public Integer getSkillLevel() {
        return skillLevel;
    }

    public void setSkillLevel(Integer skillLevel) {
        this.skillLevel = skillLevel;
    }

    public String getEffectDesc() {
        return effectDesc;
    }

    public void setEffectDesc(String effectDesc) {
        this.effectDesc = effectDesc;
    }

    public String getCostDesc() {
        return costDesc;
    }

    public void setCostDesc(String costDesc) {
        this.costDesc = costDesc;
    }

    public String getCostPointType() {
        return costPointType;
    }

    public void setCostPointType(String costPointType) {
        this.costPointType = costPointType;
    }

    public Integer getCostAmount() {
        return costAmount;
    }

    public void setCostAmount(Integer costAmount) {
        this.costAmount = costAmount;
    }

    public Integer getBuffDurationRounds() {
        return buffDurationRounds;
    }

    public void setBuffDurationRounds(Integer buffDurationRounds) {
        this.buffDurationRounds = buffDurationRounds;
    }

    public Integer getFirstStrike() {
        return firstStrike;
    }

    public void setFirstStrike(Integer firstStrike) {
        this.firstStrike = firstStrike;
    }

    public Integer getReviveEffect() {
        return reviveEffect;
    }

    public void setReviveEffect(Integer reviveEffect) {
        this.reviveEffect = reviveEffect;
    }

    public Integer getUseRange() {
        return useRange;
    }

    public void setUseRange(Integer useRange) {
        this.useRange = useRange;
    }

    public Integer getEffectRange() {
        return effectRange;
    }

    public void setEffectRange(Integer effectRange) {
        this.effectRange = effectRange;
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

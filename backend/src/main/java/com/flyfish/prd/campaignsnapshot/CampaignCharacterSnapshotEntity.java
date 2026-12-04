package com.flyfish.prd.campaignsnapshot;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 战役 NPC 卡镜像。对应 {@code T_CAMPAIGN_CHARACTER_SNAPSHOT}（契约 §72 / 业务规则 §29，D95）。
 *
 * ## 一行 = 「某个战役里，某个 NPC 战役角色的一份独立数值」
 *
 * - **拉卡即复制**：{@code CampaignCharacterService#add} 落库后（判序 ⑧ 之后）由
 *   {@link CampaignSnapshotManager#snapshotCharacterIfNeeded} 写入；只有
 *   {@code character_kind = NPC} 的卡才复制，玩家卡没有副本（玩家卡写实际卡）。
 * - **之后两边互不影响**：战斗 / 体力 / 经验等数值写入走
 *   {@link CampaignSnapshotManager#assertWritePath} 分流——NPC 写本表、玩家写实际卡
 *   {@code T_CHARACTER}。实际卡后续怎么改都不进战役，副本怎么打都不回实际卡（用户拍板口径）。
 * - **列名与实际卡的两处差异**（生成器落表时定）：实际卡的「当前精神值」
 *   {@code spirit_point} 在副本表叫 {@code spirit}，「精神属性」{@code spirit} 在副本表
 *   叫 {@code spirit_attr}——副本表把「值」与「属性」两个同源不同义的名字拆开了。
 * - **幂等**：唯一键 {@code uq_t_campaign_character_snapshot (campaign_id, source_character_id)}
 *   与 {@code idx_t_campaign_character_snapshot_02 (campaign_character_id)} 保证
 *   「一个战役角色最多一份镜像」；重复拉卡（40920 已挡）或重复镜像调用都是跳过。
 * - {@code reserve_1/2/3} 刻意不映射（与 {@code CampaignBuffEntity} 同一条纪律）。
 */
@Entity
@Table(name = "T_CAMPAIGN_CHARACTER_SNAPSHOT")
public class CampaignCharacterSnapshotEntity {

    @Id
    @Column(name = "SNAPSHOT_ID", length = 32, nullable = false)
    private String snapshotId;

    /** 所属战役。镜像行**按战役隔离**：同一张 NPC 卡在两个战役里是两份副本、各打各的。 */
    @Column(name = "CAMPAIGN_ID", length = 32)
    private String campaignId;

    /** 战役角色（{@code T_CAMPAIGN_CHARACTER.campaign_character_id}），本战役内唯一。 */
    @Column(name = "CAMPAIGN_CHARACTER_ID", length = 32, unique = true)
    private String campaignCharacterId;

    /** 来源角色卡（只作溯源；运行时读本表**不回查**实际卡）。 */
    @Column(name = "SOURCE_CHARACTER_ID", length = 32)
    private String sourceCharacterId;

    @Column(name = "CHARACTER_NAME", length = 200)
    private String characterName;

    @Column(name = "RACE_ID", length = 32)
    private String raceId;

    @Column(name = "GENDER", length = 64)
    private String gender;

    @Column(name = "LEVEL")
    private Integer level;

    @Column(name = "EXP")
    private Integer exp;

    /** 镜像时的视野距离（D167 / 契约 §140.1）：空按 5；战役内 NPC 与固定物建筑读本列。 */
    @Column(name = "VISION_RANGE")
    private Integer visionRange;

    @Column(name = "PROFESSION_ID", length = 32)
    private String professionId;

    @Column(name = "PROFESSION_LEVEL")
    private Integer professionLevel;

    @Column(name = "PROFESSION_EXP")
    private Integer professionExp;

    /** 当前生命值（实际卡的 {@code health_point}；副本侧战斗从这里扣）。 */
    @Column(name = "HEALTH")
    private Integer health;

    @Column(name = "MAX_HEALTH")
    private Integer maxHealth;

    /** 当前精神值（实际卡的 {@code spirit_point}；与精神属性 {@link #spiritAttr} 是两回事）。 */
    @Column(name = "SPIRIT")
    private Integer spirit;

    @Column(name = "MAX_SPIRIT")
    private Integer maxSpirit;

    /** 心灵点（实际卡的 {@code mind_point}）。 */
    @Column(name = "MIND")
    private Integer mind;

    @Column(name = "PROFESSION_POINT")
    private Integer professionPoint;

    /** 当前体力点（实际卡的 {@code stamina_point}）。 */
    @Column(name = "STAMINA")
    private Integer stamina;

    @Column(name = "MAX_STAMINA")
    private Integer maxStamina;

    /**
     * 镜像 / 战役内**当前行动点**（批次 86，契约 §83 / 业务规则 §39）：镜像时从实际卡复制，
     * 之后由「每战役回合推进回满」写副本这一列；上限 = `floor(等级 / 10) + floor(职业等级 / 10) + 1`
     * 是推导值、不建列；**NULL 按上限读**。
     */
    @Column(name = "ACTION_POINT")
    private Integer actionPoint;

    @Column(name = "STRENGTH")
    private Integer strength;

    @Column(name = "CONSTITUTION")
    private Integer constitution;

    /** 精神属性（实际卡的 {@code spirit} 列；与当前精神值 {@link #spirit} 是两回事）。 */
    @Column(name = "SPIRIT_ATTR")
    private Integer spiritAttr;

    @Column(name = "AGILITY")
    private Integer agility;

    @Column(name = "CHARM")
    private Integer charm;

    /**
     * 未分配属性点（批次 84，契约 §81 / 业务规则 §37）：镜像时从实际卡复制；之后战役内升级
     * 只加在副本这一列、实际卡一字不动。**NULL 按 0 读**。
     */
    @Column(name = "ATTR_POINT")
    private Integer attrPoint;

    @Column(name = "BACKGROUND", length = 2000)
    private String background;

    @Column(name = "PORTRAIT_URL", length = 500)
    private String portraitUrl;

    /** 镜像时的残血立绘（D165 / 契约 §135）；空 = 用默认残血立绘。 */
    @Column(name = "PORTRAIT_LOW_URL", length = 500)
    private String portraitLowUrl;

    /** 镜像时的死亡立绘（D165 / 契约 §135）；空 = 用默认死亡立绘。 */
    @Column(name = "PORTRAIT_DEAD_URL", length = 500)
    private String portraitDeadUrl;

    /** 镜像行状态：{@code ENABLED} / {@code DISABLED}（停用 = 本战役不再使用这份镜像，行保留）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CampaignCharacterSnapshotEntity() {
    }

    /**
     * 新建一行：主键与审计时间由 {@link CampaignSnapshotManager} 给（本表的行**只由镜像这一条路**
     * 产生，数值修改走 {@link CampaignSnapshotManager} 的专用写方法，别处不许 {@code save} 本实体）。
     */
    static CampaignCharacterSnapshotEntity create(String snapshotId, String campaignId,
                                                  String campaignCharacterId, String sourceCharacterId,
                                                  LocalDateTime now) {
        CampaignCharacterSnapshotEntity row = new CampaignCharacterSnapshotEntity();
        row.snapshotId = snapshotId;
        row.campaignId = campaignId;
        row.campaignCharacterId = campaignCharacterId;
        row.sourceCharacterId = sourceCharacterId;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getSnapshotId() {
        return snapshotId;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public String getCampaignCharacterId() {
        return campaignCharacterId;
    }

    public String getSourceCharacterId() {
        return sourceCharacterId;
    }

    public String getCharacterName() {
        return characterName;
    }

    public String getRaceId() {
        return raceId;
    }

    public String getGender() {
        return gender;
    }

    public Integer getLevel() {
        return level;
    }

    public Integer getExp() {
        return exp;
    }

    public String getProfessionId() {
        return professionId;
    }

    public Integer getProfessionLevel() {
        return professionLevel;
    }

    public Integer getProfessionExp() {
        return professionExp;
    }

    public Integer getHealth() {
        return health;
    }

    public Integer getMaxHealth() {
        return maxHealth;
    }

    public Integer getSpirit() {
        return spirit;
    }

    public Integer getMaxSpirit() {
        return maxSpirit;
    }

    public Integer getMind() {
        return mind;
    }

    public Integer getProfessionPoint() {
        return professionPoint;
    }

    public Integer getStamina() {
        return stamina;
    }

    public Integer getMaxStamina() {
        return maxStamina;
    }

    /** 当前行动点（镜像 / 战役内；NULL 按上限读在服务层）。 */
    public Integer getActionPoint() {
        return actionPoint;
    }

    public Integer getStrength() {
        return strength;
    }

    public Integer getConstitution() {
        return constitution;
    }

    public Integer getSpiritAttr() {
        return spiritAttr;
    }

    public Integer getAgility() {
        return agility;
    }

    public Integer getCharm() {
        return charm;
    }

    /** 未分配属性点（镜像时刻复制；之后由战役内升级加到副本）；NULL 按 0 读在服务层。 */
    public Integer getAttrPoint() {
        return attrPoint;
    }

    public String getBackground() {
        return background;
    }

    public String getPortraitUrl() {
        return portraitUrl;
    }

    public String getPortraitLowUrl() {
        return portraitLowUrl;
    }

    public String getPortraitDeadUrl() {
        return portraitDeadUrl;
    }

    public String getStatus() {
        return status;
    }

    /** 镜像时的视野距离（D167 / 契约 §140.1）；空按 5 读。 */
    public Integer getVisionRange() {
        return visionRange;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    /** 镜像行只许本包内改数值（Manager 的写方法），字段的 setter 不外放——逐一按需开。 */
    void applySnapshotOf(com.flyfish.prd.character.CharacterEntity source) {
        this.characterName = source.getCharacterName();
        this.raceId = source.getRaceId();
        this.gender = source.getGender();
        this.level = source.getLevel();
        this.exp = source.getExp();
        this.professionId = source.getProfessionId();
        this.professionLevel = source.getProfessionLevel();
        this.professionExp = source.getProfessionExp();
        this.health = source.getHealthPoint();
        this.maxHealth = source.getMaxHealthPoint();
        this.spirit = source.getSpiritPoint();
        this.maxSpirit = source.getMaxSpiritPoint();
        this.mind = source.getMindPoint();
        this.professionPoint = source.getProfessionPoint();
        this.stamina = source.getStaminaPoint();
        this.maxStamina = source.getMaxStaminaPoint();
        // （批次 86，契约 §83.2）：行动点同样随镜像复制（拉卡时若为空，归一化步骤会按上限补满）。
        this.actionPoint = source.getActionPoint();
        this.strength = source.getStrength();
        this.constitution = source.getConstitution();
        this.spiritAttr = source.getSpirit();
        this.agility = source.getAgility();
        this.charm = source.getCharm();
        // （批次 84，契约 §81.2）：属性点也随镜像复制——战役内升级只加到副本这一列。
        this.attrPoint = source.getAttrPoint();
        this.background = source.getBackground();
        this.portraitUrl = source.getPortraitUrl();
        // （D165 / 契约 §135）：三态立绘按同一时刻镜像——战役内换血只换"用哪张"，不改镜像来源。
        this.portraitLowUrl = source.getPortraitLowUrl();
        this.portraitDeadUrl = source.getPortraitDeadUrl();
        // （D167 / 契约 §140.1）：视野距离随镜像复制——战役内读副本，与数值段同源。
        this.visionRange = source.getVisionRange();
        this.status = "ENABLED";
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    void setHealth(Integer health) {
        this.health = health;
    }

    void setMaxHealth(Integer maxHealth) {
        this.maxHealth = maxHealth;
    }

    void setStamina(Integer stamina) {
        this.stamina = stamina;
    }

    void setMaxStamina(Integer maxStamina) {
        this.maxStamina = maxStamina;
    }

    /** 副本侧当前行动点（镜像归一化 / 每回合回满写这一列；只作用于本战役副本）。 */
    void setActionPoint(Integer actionPoint) {
        this.actionPoint = actionPoint;
    }

    void setMaxSpirit(Integer maxSpirit) {
        this.maxSpirit = maxSpirit;
    }

    void setSpirit(Integer spirit) {
        this.spirit = spirit;
    }

    void setMind(Integer mind) {
        this.mind = mind;
    }

    void setExp(Integer exp) {
        this.exp = exp;
    }

    void setLevel(Integer level) {
        this.level = level;
    }

    /** （D95 职业轨）副本侧职业经验：与角色轨同一套算法，落副本列（契约 §72 职业轨）。 */
    void setProfessionExp(Integer professionExp) {
        this.professionExp = professionExp;
    }

    /** （D95 职业轨）副本侧职业等级。 */
    void setProfessionLevel(Integer professionLevel) {
        this.professionLevel = professionLevel;
    }

    void setProfessionPointInternal(Integer professionPoint) {
        this.professionPoint = professionPoint;
    }

    // ---------- （批次 84，契约 §81）升级 / 加点只写副本的这几列 ----------

    /** 副本侧未分配属性点（升级 +5、加点扣减；只作用于本战役副本）。 */
    void setAttrPoint(Integer attrPoint) {
        this.attrPoint = attrPoint;
    }

    void setStrength(Integer strength) {
        this.strength = strength;
    }

    void setConstitution(Integer constitution) {
        this.constitution = constitution;
    }

    void setSpiritAttr(Integer spiritAttr) {
        this.spiritAttr = spiritAttr;
    }

    void setAgility(Integer agility) {
        this.agility = agility;
    }

    void setCharm(Integer charm) {
        this.charm = charm;
    }
}

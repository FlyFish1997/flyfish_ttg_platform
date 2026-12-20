package com.flyfish.prd.character;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 角色卡。对应 {@code T_CHARACTER}——**玩家角色与 NPC 共用一张表**，靠 {@code character_kind} 区分。
 *
 * 真源是 {@code tools/schema/designs/t-character.json}，这里只映射，不靠 JPA 反改表。
 *
 * ⚠️ **数值列的地位在变了**（契约 §25）：列**早就在表里**，本批开始把它们映射出来。
 * 契约 §28（D35，§28.2）起，**NPC 与玩家卡建卡共用同一个 {@code CharacterService.applyNumbers}**：
 * 只写等级 + 五项属性 + 由服务端推导的三种上限与当前值；建卡请求**不给数值**时这些列仍全 `null`
 * （旧请求行为一字不变）。建卡仍**一个都不写**：经验 / 职业等级 / 职业经验 / 心灵点 / 职业点
 * ——前三个从（契约 §45）起由经验到账流程
 * {@link CharacterProgressService#applyExperience} 写，后两个仍属 Q-76 续项。
 *
 * 改卡接口：玩家卡（`PUT /api/characters/{id}`）**不收**数值字段；NPC 卡
 * （`PUT /api/npc-characters/{id}`）**批次 95（契约 §88.1）起收**等级 / 职业等级 / 五项属性
 * （仍「只改非空项」，校验与派生重算在 {@link CharacterService}）。映射出这些列不等于别处能改。
 */
@Entity
@Table(name = "T_CHARACTER")
public class CharacterEntity {

    @Id
    @Column(name = "CHARACTER_ID", length = 32, nullable = false)
    private String characterId;

    /** 卡主。**只能由服务端按当前登录用户填**，绝不从请求体里收（应用层校验第 8 条从根上断掉）。 */
    @Column(name = "USER_ID", length = 32, nullable = false)
    private String userId;

    /** 角色类别，取字典 {@code CHARACTER_KIND}；本期只产生 {@link CharacterKinds#NPC}。 */
    @Column(name = "CHARACTER_KIND", length = 64, nullable = false)
    private String characterKind;

    @Column(name = "CHARACTER_NAME", length = 200, nullable = false)
    private String characterName;

    @Column(name = "RACE_ID", length = 32)
    private String raceId;

    @Column(name = "GENDER", length = 64)
    private String gender;

    @Column(name = "PROFESSION_ID", length = 32)
    private String professionId;

    // -----：数值列（契约 §25；列早已存在，本批只是打开写入与校验）-----
    // （契约 §28.2）起写入面扩到玩家卡建卡，但仍是 CharacterService 里同一个 applyNumbers；
    // 批次 95（契约 §88.1）起 NPC 改卡也能写这些列（CharacterService#applyNumericEdit）。
    //
    // 全部用 Integer（可空）而不是 int：**列**上「没初始化」与「填了 0」仍是两回事
    // （写入路径不变，§88.2 第 7 条）；但**读出时 NULL 一律按 0**（§88.2，原按 1 的读法已废止）。

    /** 等级。不填存 NULL；**读侧按 0 读**（批次 95 / 契约 §88.2 第 3 条，原按 1）。**本批不给等级加上限**。 */
    @Column(name = "LEVEL")
    private Integer level;

    /** 职业等级。建卡时不写（契约 §45）起由经验到账流程按职业曲线升级时写。 */
    @Column(name = "PROFESSION_LEVEL")
    private Integer professionLevel;

    /** 现有经验值（累计值）。契约 §45 起由 {@link CharacterProgressService#applyExperience} 只增不减地写。 */
    @Column(name = "EXP")
    private Integer exp;

    /** 职业现有经验值（累计值）。契约 §45 起与角色经验**同值**累加；无职业时不写。 */
    @Column(name = "PROFESSION_EXP")
    private Integer professionExp;

    /** 力量属性（最终值，已含种族值 + 自由分配点）。 */
    @Column(name = "STRENGTH")
    private Integer strength;

    /** 体质属性。生命值上限由它推导。 */
    @Column(name = "CONSTITUTION")
    private Integer constitution;

    /** 精神属性（与「精神值 spirit_point」是两回事）。精神值上限由它推导。 */
    @Column(name = "SPIRIT")
    private Integer spirit;

    /** 敏捷属性。体力点上限的公式里用到它。 */
    @Column(name = "AGILITY")
    private Integer agility;

    /** 魅力属性。 */
    @Column(name = "CHARM")
    private Integer charm;

    /**
     * 未分配属性点（批次 84，契约 §81 / 业务规则 §37）：角色等级每升 1 级 +5，加点时扣减；
     * **NULL 按 0 读**（历史卡与「建卡没给数值」都落在这里）。
     *
     * <p>建卡接口不写这一列（它只由升级发放、由加点消耗）；镜像时从实际卡复制到副本行。
     */
    @Column(name = "ATTR_POINT")
    private Integer attrPoint;

    /** 当前生命值。建卡 / 编辑数值保存时初始化为上限（§25.3 / §88.1）；其余入口不补满、不夹取（§89.2）。 */
    @Column(name = "HEALTH_POINT")
    private Integer healthPoint;

    /**
     * 生命值上限（批次 96，契约 §89 / 业务规则 §41 的**公式落点列**）：
     * `体质 × 10 + 等级 + floor(职业等级 / 2) + 种族体质族值 + 体质常驻三路修正`。
     * 唯一实现在 {@code CharacterCapService}；读侧继续读本列。
     */
    @Column(name = "MAX_HEALTH_POINT")
    private Integer maxHealthPoint;

    /** 当前精神值。建卡 / 编辑数值保存时初始化为上限（§25.3 / §88.1）；其余入口不补满、不夹取（§89.2）。 */
    @Column(name = "SPIRIT_POINT")
    private Integer spiritPoint;

    /**
     * 精神值上限（批次 96，契约 §89 / 业务规则 §41 的**公式落点列**）：
     * `精神 × 10 + 等级 + floor(职业等级 / 2) + 种族精神族值 + 精神常驻三路修正`。
     * 唯一实现在 {@code CharacterCapService}；读侧继续读本列。
     */
    @Column(name = "MAX_SPIRIT_POINT")
    private Integer maxSpiritPoint;

    /** 心灵点。本批不写（§4.5 第 5 条）。 */
    @Column(name = "MIND_POINT")
    private Integer mindPoint;

    /** 职业点。本批不写。 */
    @Column(name = "PROFESSION_POINT")
    private Integer professionPoint;

    /** 当前体力点。本批一律初始化为上限。 */
    @Column(name = "STAMINA_POINT")
    private Integer staminaPoint;

    /** 体力点上限 = `(level ?? 0) × 2 + 敏捷值`（§25.3；等级空按 0 见批次 95 / §88.2）。 */
    @Column(name = "MAX_STAMINA_POINT")
    private Integer maxStaminaPoint;

    /**
     * 当前行动点（批次 86，契约 §83 / 业务规则 §39）：**只存当前值**，
     * 上限 = `floor(等级 / 10) + floor(职业等级 / 10) + 1` 是推导值、不建列；
     * 每战役回合推进时回满；**NULL 按上限读**（历史卡 / 未初始化 = 满值，不是 0）。
     *
     * <p>本批**不消耗**行动点、不拦截任何动作（用户拍板「先把字段加上去，怎么消耗之后会再定」）。
     */
    @Column(name = "ACTION_POINT")
    private Integer actionPoint;

    @Column(name = "BACKGROUND", length = 2000)
    private String background;


    /**
     * 来源模板卡（D164 追加 / 契约 §137）：固定物建筑**实例**记录它从哪张模板卡复制而来；
     * 模板本身为空。引入战役 / 地图编辑放置都**新建实例**，所以同一模板可以被多次引入 / 多次放置。
     */
    @Column(name = "SOURCE_CHARACTER_ID", length = 32)
    private String sourceCharacterId;

    @Column(name = "PORTRAIT_URL", length = 500)
    private String portraitUrl;

    /** 残血状态立绘（D165 / 契约 §135）：生命值低于上限 20% 时展示；空 = 用默认残血立绘。 */
    @Column(name = "PORTRAIT_LOW_URL", length = 500)
    private String portraitLowUrl;

    /** 死亡状态立绘（D165 / 契约 §135）：生命值归零时展示；空 = 用默认死亡立绘。 */
    @Column(name = "PORTRAIT_DEAD_URL", length = 500)
    private String portraitDeadUrl;

    /**
     * 绑定人格引用：存 PRD 本地 {@code T_PERSONA.persona_id}。只有 NPC 可绑定，为空 = 未绑定；
     * 要让 AI 决策生效，该人格必须已启用、已同步（有 ai_center_persona_id）且所属世界观已同步；
     * 发往 AI 中心时取该人格的 ai_center_persona_id。玩家卡一律为空。
     */
    @Column(name = "PERSONA_ID", length = 128)
    private String personaId;

    /**
     * 视野距离（D167 / 契约 §140.1）：战役桌面中能获得最远多少邻格的视野；缺省 5、空按 5。
     * **只读**：建卡不填、角色详情只展示不给编辑控件、MCP 不暴露。
     */
    @Column(name = "VISION_RANGE")
    private Integer visionRange;

    /** 状态，取字典 {@code CHARACTER_STATUS}：{@code DRAFT} / {@code ACTIVE} / {@code DISABLED}。 */
    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CharacterEntity() {
    }

    public String getCharacterId() {
        return characterId;
    }

    public void setCharacterId(String characterId) {
        this.characterId = characterId;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getCharacterKind() {
        return characterKind;
    }

    public void setCharacterKind(String characterKind) {
        this.characterKind = characterKind;
    }

    public String getCharacterName() {
        return characterName;
    }

    public void setCharacterName(String characterName) {
        this.characterName = characterName;
    }

    public String getRaceId() {
        return raceId;
    }

    public void setRaceId(String raceId) {
        this.raceId = raceId;
    }

    public String getGender() {
        return gender;
    }

    public void setGender(String gender) {
        this.gender = gender;
    }

    public String getProfessionId() {
        return professionId;
    }

    public void setProfessionId(String professionId) {
        this.professionId = professionId;
    }

    public String getBackground() {
        return background;
    }

    public void setBackground(String background) {
        this.background = background;
    }

    public String getSourceCharacterId() {
        return sourceCharacterId;
    }

    public void setSourceCharacterId(String sourceCharacterId) {
        this.sourceCharacterId = sourceCharacterId;
    }

    public String getPortraitUrl() {
        return portraitUrl;
    }

    public void setPortraitUrl(String portraitUrl) {
        this.portraitUrl = portraitUrl;
    }

    public String getPortraitLowUrl() {
        return portraitLowUrl;
    }

    public void setPortraitLowUrl(String portraitLowUrl) {
        this.portraitLowUrl = portraitLowUrl;
    }

    public String getPortraitDeadUrl() {
        return portraitDeadUrl;
    }

    public void setPortraitDeadUrl(String portraitDeadUrl) {
        this.portraitDeadUrl = portraitDeadUrl;
    }

    public String getPersonaId() {
        return personaId;
    }

    public void setPersonaId(String personaId) {
        this.personaId = personaId;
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

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    // ----- （契约 §25）：数值列的读写（写入口是 CharacterService.applyNumbers，NPC 与玩家卡建卡共用）-----

    public Integer getLevel() {
        return level;
    }

    public void setLevel(Integer level) {
        this.level = level;
    }

    public Integer getProfessionLevel() {
        return professionLevel;
    }

    public void setProfessionLevel(Integer professionLevel) {
        this.professionLevel = professionLevel;
    }

    public Integer getExp() {
        return exp;
    }

    public void setExp(Integer exp) {
        this.exp = exp;
    }

    public Integer getProfessionExp() {
        return professionExp;
    }

    public void setProfessionExp(Integer professionExp) {
        this.professionExp = professionExp;
    }

    public Integer getStrength() {
        return strength;
    }

    public void setStrength(Integer strength) {
        this.strength = strength;
    }

    public Integer getConstitution() {
        return constitution;
    }

    public void setConstitution(Integer constitution) {
        this.constitution = constitution;
    }

    public Integer getSpirit() {
        return spirit;
    }

    public void setSpirit(Integer spirit) {
        this.spirit = spirit;
    }

    public Integer getAgility() {
        return agility;
    }

    public void setAgility(Integer agility) {
        this.agility = agility;
    }

    /** 视野距离（D167 / 契约 §140.1）；空按 5 读（消费方用 {@code VisionService} 归一）。 */
    public Integer getVisionRange() {
        return visionRange;
    }

    public void setVisionRange(Integer visionRange) {
        this.visionRange = visionRange;
    }

    public Integer getCharm() {
        return charm;
    }

    public void setCharm(Integer charm) {
        this.charm = charm;
    }

    /** 未分配属性点；**NULL 按 0 读**（读法在服务层，列本身保持可空）。 */
    public Integer getAttrPoint() {
        return attrPoint;
    }

    public void setAttrPoint(Integer attrPoint) {
        this.attrPoint = attrPoint;
    }

    public Integer getHealthPoint() {
        return healthPoint;
    }

    public void setHealthPoint(Integer healthPoint) {
        this.healthPoint = healthPoint;
    }

    public Integer getMaxHealthPoint() {
        return maxHealthPoint;
    }

    public void setMaxHealthPoint(Integer maxHealthPoint) {
        this.maxHealthPoint = maxHealthPoint;
    }

    public Integer getSpiritPoint() {
        return spiritPoint;
    }

    public void setSpiritPoint(Integer spiritPoint) {
        this.spiritPoint = spiritPoint;
    }

    public Integer getMaxSpiritPoint() {
        return maxSpiritPoint;
    }

    public void setMaxSpiritPoint(Integer maxSpiritPoint) {
        this.maxSpiritPoint = maxSpiritPoint;
    }

    public Integer getMindPoint() {
        return mindPoint;
    }

    public void setMindPoint(Integer mindPoint) {
        this.mindPoint = mindPoint;
    }

    public Integer getProfessionPoint() {
        return professionPoint;
    }

    public void setProfessionPoint(Integer professionPoint) {
        this.professionPoint = professionPoint;
    }

    public Integer getStaminaPoint() {
        return staminaPoint;
    }

    public void setStaminaPoint(Integer staminaPoint) {
        this.staminaPoint = staminaPoint;
    }

    public Integer getMaxStaminaPoint() {
        return maxStaminaPoint;
    }

    public void setMaxStaminaPoint(Integer maxStaminaPoint) {
        this.maxStaminaPoint = maxStaminaPoint;
    }

    /** 当前行动点；**NULL 按上限读**（读法在服务层，列本身保持可空）。 */
    public Integer getActionPoint() {
        return actionPoint;
    }

    public void setActionPoint(Integer actionPoint) {
        this.actionPoint = actionPoint;
    }
}

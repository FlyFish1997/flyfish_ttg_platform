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
 * ⚠️ **本类刻意只映射「身份类」列**：等级 / 经验 / 职业等级 / 职业经验 / 五项属性 / 四种资源点
 * **一个字段都不映射**。这不是漏了，而是本期口径「数值列一律不写」的直接落点——
 * 实体上没有这个字段，就没有写入口，比"写了之后记得别赋值"可靠得多
 * （数值规则未定：Q-04 / Q-05 / Q-06 / Q-08）。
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

    @Column(name = "BACKGROUND", length = 2000)
    private String background;

    @Column(name = "PORTRAIT_URL", length = 500)
    private String portraitUrl;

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

    public String getPortraitUrl() {
        return portraitUrl;
    }

    public void setPortraitUrl(String portraitUrl) {
        this.portraitUrl = portraitUrl;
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
}

package com.flyfish.prd.campaignskillcooldown;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.user.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * **战役技能冷却的唯一实现**（契约 §128.4 / 业务规则 §75）。
 *
 * 三条口径：
 *
 * 1. **按角色各自算**：冷却行键 = (campaign_character_id, skill_id)；A 卡施放 X 进入冷却，
 *    B 卡上的同一个 X 不受影响（用户 2026-11-29 明确要求的角色维度语义）。
 * 2. **回合口径 = 战役层回合号**（T_CAMPAIGN.round_no，唯一真源，§57.3）：施放时记
 *    ready_round_no = 当前回合号 + 技能冷却时长；当前回合号 >= 它就恢复。
 *    cooldown_rounds = 0 → 不落行（可连续施放）；1 → 下一个战役回合才可再放。
 * 3. **只在战役内的技能路径生效**：角色卡范围的施放没有回合概念，不读本表（§128.4 效力边界）。
 *
 * 冷却行不随回合递减：比较 ready_round_no 即可，避免「每回合扫全表 −1」的多余写。
 */
@Service
public class CampaignSkillCooldownService {

    private final JdbcTemplate jdbc;

    public CampaignSkillCooldownService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 当前战役回合号（round_no 为空按 1 读；战役不存在 → 40411）。 */
    @Transactional(readOnly = true)
    public int campaignRoundNo(String campaignId) {
        List<Integer> rows = jdbc.query(
                "select round_no from public.t_campaign where campaign_id = ?",
                (rs, rowNum) -> rs.getObject(1, Integer.class), campaignId);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);
        }
        Integer roundNo = rows.get(0);
        return roundNo == null ? 1 : roundNo;
    }

    /**
     * 施放前的冷却闸（契约 §128.4 判序：定义 / 被动 / 已装配之后、扣点之前）：
     * 行不存在或 ready_round_no <= roundNo 放行；还在冷却 → 40965。
     */
    @Transactional(readOnly = true)
    public void requireReady(String campaignId, String campaignCharacterId, String skillId, int roundNo) {
        if (isBlank(campaignId) || isBlank(campaignCharacterId) || isBlank(skillId)) {
            return;     // 参数不齐不在这里判——交给施放入口按既有判序报 40000 / 40423
        }
        List<Integer> ready = jdbc.query(
                "select ready_round_no from public.t_campaign_skill_cooldown"
                        + " where campaign_character_id = ? and skill_id = ?",
                (rs, rowNum) -> rs.getObject(1, Integer.class), campaignCharacterId, skillId);
        if (ready.isEmpty() || ready.get(0) == null) {
            return;
        }
        int readyRoundNo = ready.get(0);
        if (readyRoundNo > roundNo) {
            int remaining = readyRoundNo - roundNo;
            throw new BizException(ErrorCode.SKILL_ON_COOLDOWN,
                    "技能冷却中：还需 " + remaining + " 个战役回合（第 " + readyRoundNo
                            + " 回合起可再次施放）");
        }
    }

    /**
     * 施放成功后起冷却（同一事务；后续任何一步抛异常都会让本行一起回滚）。
     *
     * 冷却时长读 T_SKILL.cooldown_rounds（NULL / ≤ 0 → 删除旧行 = 不冷却）；
     * 否则 ready_round_no = roundNo + cooldown_rounds，同键已有行就**刷新**（不新增行）。
     */
    @Transactional
    public void startCooldown(String campaignId, String campaignCharacterId, String skillId, int roundNo) {
        if (isBlank(campaignId) || isBlank(campaignCharacterId) || isBlank(skillId)) {
            return;
        }
        List<Integer> values = jdbc.query(
                "select cooldown_rounds from public.t_skill where skill_id = ?",
                (rs, rowNum) -> rs.getObject(1, Integer.class), skillId);
        Integer cooldownRounds = values.isEmpty() ? null : values.get(0);
        int rounds = cooldownRounds == null ? 0 : cooldownRounds;
        if (rounds <= 0) {
            jdbc.update("delete from public.t_campaign_skill_cooldown"
                            + " where campaign_character_id = ? and skill_id = ?",
                    campaignCharacterId, skillId);
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        int readyRoundNo = roundNo + rounds;
        int updated = jdbc.update(
                "update public.t_campaign_skill_cooldown"
                        + " set campaign_id = ?, ready_round_no = ?, updated_at = ?"
                        + " where campaign_character_id = ? and skill_id = ?",
                campaignId, readyRoundNo, now, campaignCharacterId, skillId);
        if (updated == 0) {
            jdbc.update("insert into public.t_campaign_skill_cooldown"
                            + " (campaign_skill_cooldown_id, campaign_id, campaign_character_id,"
                            + " skill_id, ready_round_no, created_at, updated_at)"
                            + " values (?, ?, ?, ?, ?, ?, ?)",
                    UserService.newId(), campaignId, campaignCharacterId, skillId, readyRoundNo, now, now);
        }
    }

    /**
     * 一张战役角色卡**仍在冷却中**的技能清单（契约 §128.5）：只返回 ready_round_no > roundNo 的行，
     * 按 ready_round_no 再 skill_id 升序（稳定回显）。技能定义已物理缺失时名字 / 冷却时长返回 null，不报错。
     */
    @Transactional(readOnly = true)
    public CampaignSkillCooldownDtos.SkillCooldownsView list(String campaignId,
                                                             String campaignCharacterId,
                                                             int roundNo) {
        List<CampaignSkillCooldownDtos.SkillCooldownView> rows = jdbc.query(
                "select c.skill_id, s.skill_name, s.cooldown_rounds, c.ready_round_no"
                        + " from public.t_campaign_skill_cooldown c"
                        + " left join public.t_skill s on s.skill_id = c.skill_id"
                        + " where c.campaign_character_id = ? and c.ready_round_no > ?"
                        + " order by c.ready_round_no, c.skill_id",
                (rs, rowNum) -> {
                    Integer readyRoundNo = rs.getObject("ready_round_no", Integer.class);
                    return new CampaignSkillCooldownDtos.SkillCooldownView(
                            rs.getString("skill_id"),
                            rs.getString("skill_name"),
                            rs.getObject("cooldown_rounds", Integer.class),
                            readyRoundNo,
                            readyRoundNo == null ? null : readyRoundNo - roundNo);
                },
                campaignCharacterId, roundNo);
        return new CampaignSkillCooldownDtos.SkillCooldownsView(
                campaignId, campaignCharacterId, roundNo, rows);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

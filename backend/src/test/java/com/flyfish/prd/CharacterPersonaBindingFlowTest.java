package com.flyfish.prd;

import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterRepository;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.persona.CharacterPersonaService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 决策协议 v2.0 第二步：NPC 绑定本地有效人格的 REST 端到端守卫。
 * 覆盖：任意外部字符串被拒、未同步/停用/世界观未同步/他人人格被拒、有效绑定返回本地引用、决策解析出 aicenter ID、清空绑定。
 */
class CharacterPersonaBindingFlowTest extends AbstractApiTest {

    @Autowired
    CharacterPersonaService characterPersonaService;

    @Autowired
    CharacterRepository characterRepository;

    private record Fixture(String token, String userId, String npcId, String worldviewId, String personaId) {
    }

    @Test
    void npcCanOnlyBindOwnEnabledSyncedLocalPersonaAndDecisionResolvesAiCenterId() {
        String loginName = "it_pb_shop_" + suffix;
        String token = createShopAndLogin(loginName);
        String userId = jdbc.queryForObject("select user_id from public.t_user where login_name = ?",
                String.class, loginName);
        String npcId = "npc-" + suffix;
        jdbc.update("insert into public.t_character (character_id, user_id, character_kind, character_name, status) "
                + "values (?, ?, 'NPC', ?, 'ACTIVE')", npcId, userId, "人格绑定NPC-" + suffix);

        String worldviewId = "wv-" + suffix;
        String personaId = "per-" + suffix;
        String aiCenterPersonaId = "aicp-" + suffix;
        insertWorldview(worldviewId, userId, null);
        insertPersona(personaId, userId, worldviewId, "ENABLED", aiCenterPersonaId);

        // 初始未绑定：GET 返回 personaId=null
        assertThat(persona(token, npcId).get("personaId")).isNull();

        // 任意外部字符串（旧口径的 AI 中心人格 ID）不是本地人格主键，拒绝
        ResponseEntity<Map> legacy = put("/api/characters/" + npcId + "/persona",
                Map.of("personaId", "persona-" + suffix), token);
        assertThat(codeOf(legacy)).isEqualTo(ErrorCode.PERSONA_NOT_FOUND.code());

        // 世界观尚未同步 → 400 / 40000
        jdbc.update("update public.t_persona set ai_center_persona_id = null where persona_id = ?", personaId);
        jdbc.update("update public.t_worldview set ai_center_worldview_id = null where worldview_id = ?", worldviewId);
        assertThat(codeOf(putPersona(token, npcId, personaId))).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 世界观已同步，但人格未同步 → 400 / 40000
        jdbc.update("update public.t_worldview set ai_center_worldview_id = ? where worldview_id = ?", "awv-" + suffix, worldviewId);
        assertThat(codeOf(putPersona(token, npcId, personaId))).isEqualTo(ErrorCode.PARAM_INVALID.code());

        // 人格已同步但停用 → 400 / 40000
        jdbc.update("update public.t_persona set ai_center_persona_id = ? where persona_id = ?", aiCenterPersonaId, personaId);
        jdbc.update("update public.t_persona set status = 'DISABLED' where persona_id = ?", personaId);
        assertThat(codeOf(putPersona(token, npcId, personaId))).isEqualTo(ErrorCode.PARAM_INVALID.code());
        jdbc.update("update public.t_persona set status = 'ENABLED' where persona_id = ?", personaId);

        // 人格属于别人（即使同组店家）→ 40302
        String otherPersonaId = "perb-" + suffix;
        insertPersona(otherPersonaId, "other-" + suffix, worldviewId, "ENABLED", "aicpb-" + suffix);
        assertThat(codeOf(putPersona(token, npcId, otherPersonaId))).isEqualTo(ErrorCode.NOT_OWNER.code());

        // 有效人格：200 返回本地 T_PERSONA.persona_id，而不是 ai_center_persona_id
        ResponseEntity<Map> bound = putPersona(token, npcId, personaId);
        assertThat(bound.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(bound).get("personaId")).isEqualTo(personaId);
        assertThat(persona(token, npcId).get("personaId")).isEqualTo(personaId);
        assertThat(jdbc.queryForObject("select persona_id from public.t_character where character_id = ?", String.class, npcId))
                .isEqualTo(personaId);

        // 决策侧解析：取本地人格的 ai_center_persona_id
        CharacterEntity entity = characterRepository.findById(npcId).orElseThrow();
        CharacterPersonaService.BoundPersona resolved = characterPersonaService.requireDecisionPersona(entity);
        assertThat(resolved.localPersonaId()).isEqualTo(personaId);
        assertThat(resolved.aiCenterPersonaId()).isEqualTo(aiCenterPersonaId);

        // 绑定后人格停用：决策解析立即失效（400 / 40000）
        jdbc.update("update public.t_persona set status = 'DISABLED' where persona_id = ?", personaId);
        assertThatThrownBy(() -> characterPersonaService.requireDecisionPersona(
                characterRepository.findById(npcId).orElseThrow()))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).errorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        jdbc.update("update public.t_persona set status = 'ENABLED' where persona_id = ?", personaId);

        // 清空绑定：允许空串 / null → personaId=null
        ResponseEntity<Map> cleared = put("/api/characters/" + npcId + "/persona", Map.of("personaId", ""), token);
        assertThat(cleared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(cleared).get("personaId")).isNull();
        assertThat(persona(token, npcId).get("personaId")).isNull();
    }

    @Test
    void playerCardCannotBindPersonaAndMissingCharacterIs404() {
        String token = createShopAndLogin("it_pb_shop2_" + suffix);
        String userId = jdbc.queryForObject("select user_id from public.t_user where login_name = ?",
                String.class, "it_pb_shop2_" + suffix);
        String playerId = "ply-" + suffix;
        jdbc.update("insert into public.t_character (character_id, user_id, character_kind, character_name, status) "
                + "values (?, ?, 'PLAYER', ?, 'ACTIVE')", playerId, userId, "玩家卡-" + suffix);
        assertThat(codeOf(putPersona(token, playerId, "whatever"))).isEqualTo(ErrorCode.PARAM_INVALID.code());
        assertThat(codeOf(putPersona(token, "missing-" + suffix, "whatever"))).isEqualTo(ErrorCode.CHARACTER_NOT_FOUND.code());
    }

    private ResponseEntity<Map> putPersona(String token, String characterId, String personaId) {
        return put("/api/characters/" + characterId + "/persona", Map.of("personaId", personaId), token);
    }

    private Map<String, Object> persona(String token, String characterId) {
        ResponseEntity<Map> resp = get("/api/characters/" + characterId + "/persona", token);
        assertThat(resp.getStatusCode()).as("读取绑定应成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    private Integer codeOf(ResponseEntity<Map> resp) {
        Object code = resp.getBody() == null ? null : resp.getBody().get("code");
        assertThat(code).as("错误响应应含业务码 code：%s", resp.getBody()).isInstanceOf(Number.class);
        return ((Number) code).intValue();
    }

    private void insertWorldview(String worldviewId, String creatorId, String aiCenterWorldviewId) {
        jdbc.update("insert into public.t_worldview (worldview_id, worldview_title, creator_id, status, ai_center_worldview_id, created_at, updated_at) "
                        + "values (?, ?, ?, 'ENABLED', ?, current_timestamp, current_timestamp)",
                worldviewId, "绑定测试世界观-" + suffix, creatorId, aiCenterWorldviewId);
    }

    private void insertPersona(String personaId, String creatorId, String worldviewId, String status, String aiCenterPersonaId) {
        jdbc.update("insert into public.t_persona (persona_id, persona_name, worldview_id, status, ai_center_persona_id, creator_id, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, current_timestamp, current_timestamp)",
                personaId, "绑定测试人格-" + personaId, worldviewId, status, aiCenterPersonaId, creatorId);
    }
}

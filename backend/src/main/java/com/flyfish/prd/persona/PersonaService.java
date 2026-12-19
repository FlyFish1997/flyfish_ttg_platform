package com.flyfish.prd.persona;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.common.SearchKeywords;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import com.flyfish.prd.worldview.WorldviewEntity;
import com.flyfish.prd.worldview.WorldviewRepository;
import com.flyfish.prd.worldview.WorldviewService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 内容创作 · 人格（本地 CRUD）。
 *
 * <p>归属口径：列表只返回当前用户自己的未删除人格；详情 / 修改 / 启停 / 删除只有创建者本人可以操作
 * （他人 40302）；管理员在这里同样是普通创建者，不跨用户管理。
 * 状态口径：创建即启用；停用可编辑可重新启用；删除置 DELETED 留痕，之后一律按 40435 不可见。
 */
@Service
public class PersonaService {

    private final PersonaRepository repository;
    private final WorldviewService worldviewService;
    private final WorldviewRepository worldviewRepository;
    private final UserRepository userRepository;

    public PersonaService(PersonaRepository repository,
                          WorldviewService worldviewService,
                          WorldviewRepository worldviewRepository,
                          UserRepository userRepository) {
        this.repository = repository;
        this.worldviewService = worldviewService;
        this.worldviewRepository = worldviewRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public PersonaEntity create(String creatorId, PersonaDtos.CreatePersonaRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请求体必填");
        }
        PersonaEntity persona = new PersonaEntity();
        persona.setPersonaId(UserService.newId());
        persona.setPersonaName(requireName(request.personaName()));
        WorldviewEntity worldview = requireVisibleWorldview(request.worldviewId(), creatorId);
        persona.setWorldviewId(worldview.getWorldviewId());
        persona.setTitle(normalizeTitle(request.title()));
        persona.setDescription(normalizeOptional(request.description(),
                PersonaEntity.MAX_DESCRIPTION_LENGTH, "description"));
        persona.setSystemPrompt(normalizeOptional(request.systemPrompt(),
                PersonaEntity.MAX_SYSTEM_PROMPT_LENGTH, "systemPrompt"));
        persona.setTags(normalizeTags(request.tags()));
        persona.setStatus(PersonaStatuses.ENABLED);
        persona.setCreatorId(creatorId);
        LocalDateTime now = LocalDateTime.now();
        persona.setCreatedAt(now);
        persona.setUpdatedAt(now);
        return repository.save(persona);
    }

    /** 列表视图：附带所属世界观名称（批量取，避免逐行 N+1）。 */
    @Transactional(readOnly = true)
    public List<PersonaDtos.PersonaView> listMineViews(String creatorId, String keyword, String status) {
        List<PersonaEntity> personas = listMine(creatorId, keyword, status);
        Set<String> worldviewIds = new LinkedHashSet<>();
        for (PersonaEntity persona : personas) {
            if (persona.getWorldviewId() != null) {
                worldviewIds.add(persona.getWorldviewId());
            }
        }
        Map<String, String> names = new HashMap<>();
        if (!worldviewIds.isEmpty()) {
            for (WorldviewEntity worldview : worldviewRepository.findAllById(worldviewIds)) {
                names.put(worldview.getWorldviewId(), worldview.getWorldviewTitle());
            }
        }
        return personas.stream()
                .map(p -> PersonaDtos.PersonaView.of(p, names.get(p.getWorldviewId())))
                .toList();
    }

    /** 单条视图：读侧实时解析所属世界观名称。 */
    @Transactional(readOnly = true)
    public PersonaDtos.PersonaView viewOf(PersonaEntity persona) {
        String worldviewName = persona.getWorldviewId() == null ? null
                : worldviewRepository.findById(persona.getWorldviewId())
                .map(WorldviewEntity::getWorldviewTitle).orElse(null);
        return PersonaDtos.PersonaView.of(persona, worldviewName);
    }

    @Transactional(readOnly = true)
    public List<PersonaEntity> listMine(String creatorId, String keyword, String status) {
        String normalizedKeyword = keyword == null ? "" : keyword.trim();
        // 复用全站关键词上限口径（trim 后超过 200 字 → 40000）
        SearchKeywords.likeOrNull(normalizedKeyword);
        String normalizedStatus = status == null || status.trim().isEmpty() ? null : status.trim();
        if (normalizedStatus != null
                && !PersonaStatuses.ENABLED.equals(normalizedStatus)
                && !PersonaStatuses.DISABLED.equals(normalizedStatus)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "status 只能是 ENABLED 或 DISABLED");
        }
        List<PersonaEntity> all = repository
                .findByCreatorIdAndStatusNotOrderByUpdatedAtDesc(creatorId, PersonaStatuses.DELETED);
        if (normalizedStatus == null && normalizedKeyword.isEmpty()) {
            return all;
        }
        String[] tokens = normalizedKeyword.toLowerCase(Locale.ROOT).split("\\s+");
        return all.stream()
                .filter(p -> normalizedStatus == null || normalizedStatus.equals(p.getStatus()))
                .filter(p -> normalizedKeyword.isEmpty() || matchesAll(p, tokens))
                .toList();
    }

    @Transactional(readOnly = true)
    public PersonaEntity requireOwned(String personaId, String userId) {
        PersonaEntity persona = requireActive(personaId);
        if (!persona.getCreatorId().equals(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能查看或修改自己创建的人格");
        }
        return persona;
    }

    /**
     * AI 中心同步的权限闸：未删除的人格对创建者本人开放；管理员可同步任意人格（含店家创建的）。
     * 其它店家一律 40302。是否存在 / 是否已删除先判，统一 40435。
     */
    @Transactional(readOnly = true)
    public PersonaEntity requireSyncable(String personaId, String operatorId) {
        PersonaEntity persona = requireActive(personaId);
        if (persona.getCreatorId().equals(operatorId)) {
            return persona;
        }
        UserEntity operator = userRepository.findById(operatorId).orElse(null);
        if (operator != null && Roles.ADMIN.equals(operator.getUserType())) {
            return persona;
        }
        throw new BizException(ErrorCode.NOT_OWNER, "只能同步自己创建的人格");
    }

    @Transactional
    public PersonaEntity update(String personaId, String userId, PersonaDtos.UpdatePersonaRequest request) {
        PersonaEntity persona = requireOwned(personaId, userId);
        if (request == null) {
            return persona;
        }
        boolean changed = false;
        if (request.personaName() != null) {
            persona.setPersonaName(requireName(request.personaName()));
            changed = true;
        }
        if (request.worldviewId() != null) {
            WorldviewEntity worldview = requireVisibleWorldview(request.worldviewId(), userId);
            persona.setWorldviewId(worldview.getWorldviewId());
            changed = true;
        }
        if (request.title() != null) {
            persona.setTitle(normalizeTitle(request.title()));
            changed = true;
        }
        if (request.description() != null) {
            persona.setDescription(normalizeOptional(request.description(),
                    PersonaEntity.MAX_DESCRIPTION_LENGTH, "description"));
            changed = true;
        }
        if (request.systemPrompt() != null) {
            persona.setSystemPrompt(normalizeOptional(request.systemPrompt(),
                    PersonaEntity.MAX_SYSTEM_PROMPT_LENGTH, "systemPrompt"));
            changed = true;
        }
        if (request.tags() != null) {
            persona.setTags(normalizeTags(request.tags()));
            changed = true;
        }
        if (changed) {
            persona.setUpdatedAt(LocalDateTime.now());
        }
        return repository.save(persona);
    }

    /** 同步成功后只回写 AI 中心人格 ID；内容未变，因此不推进 updatedAt。 */
    @Transactional
    public PersonaEntity saveAiCenterPersonaId(String personaId, String aiCenterPersonaId) {
        PersonaEntity persona = requireActive(personaId);
        persona.setAiCenterPersonaId(aiCenterPersonaId);
        return repository.save(persona);
    }

    @Transactional
    public PersonaEntity enable(String personaId, String userId) {
        return setStatus(personaId, userId, PersonaStatuses.ENABLED);
    }

    @Transactional
    public PersonaEntity disable(String personaId, String userId) {
        return setStatus(personaId, userId, PersonaStatuses.DISABLED);
    }

    /** 软删除：置 DELETED 留痕；已删除 / 不存在统一 40435。 */
    @Transactional
    public PersonaEntity delete(String personaId, String userId) {
        PersonaEntity persona = requireOwned(personaId, userId);
        persona.setStatus(PersonaStatuses.DELETED);
        persona.setUpdatedAt(LocalDateTime.now());
        return repository.save(persona);
    }

    private PersonaEntity setStatus(String personaId, String userId, String status) {
        PersonaEntity persona = requireOwned(personaId, userId);
        if (!status.equals(persona.getStatus())) {
            persona.setStatus(status);
            persona.setUpdatedAt(LocalDateTime.now());
        }
        return repository.save(persona);
    }

    private PersonaEntity requireActive(String personaId) {
        return repository.findById(personaId)
                .filter(p -> !PersonaStatuses.DELETED.equals(p.getStatus()))
                .orElseThrow(() -> new BizException(ErrorCode.PERSONA_NOT_FOUND));
    }

    /** 所属世界观必填；存在性与可见性沿用世界观模块（创建者或有效授权；不可见 / 不存在 → 40425）。 */
    private WorldviewEntity requireVisibleWorldview(String rawWorldviewId, String userId) {
        String worldviewId = requireWorldviewId(rawWorldviewId);
        return worldviewService.requireVisibleBy(worldviewId, userId);
    }

    private static String requireWorldviewId(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "worldviewId 必填：人格必须挂靠一个世界观");
        }
        String value = raw.trim();
        if (value.length() > 32) {
            throw new BizException(ErrorCode.PARAM_INVALID, "worldviewId 最长 32 字符");
        }
        return value;
    }

    private static boolean matchesAll(PersonaEntity p, String[] tokens) {
        String haystack = String.join("\n",
                nullToEmpty(p.getPersonaName()), nullToEmpty(p.getTitle()),
                nullToEmpty(p.getDescription()), nullToEmpty(p.getTags()),
                nullToEmpty(p.getSystemPrompt())).toLowerCase(Locale.ROOT);
        for (String token : tokens) {
            if (!haystack.contains(token)) {
                return false;
            }
        }
        return true;
    }

    private static String requireName(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "personaName 必填");
        }
        String value = raw.trim();
        if (value.length() > PersonaEntity.MAX_NAME_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "personaName 最长 " + PersonaEntity.MAX_NAME_LENGTH + " 字符");
        }
        return value;
    }

    private static String normalizeTitle(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > PersonaEntity.MAX_TITLE_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "title 最长 " + PersonaEntity.MAX_TITLE_LENGTH + " 字符");
        }
        return value;
    }

    private static String normalizeOptional(String raw, int max, String field) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > max) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 最长 " + max + " 字符");
        }
        return value;
    }

    /** 标签归一：支持英文 / 中文逗号分隔，去空白、去空项、去重后以英文逗号连接；全空为 null。 */
    private static String normalizeTags(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        Set<String> values = new LinkedHashSet<>();
        for (String part : raw.split("[,，]")) {
            String tag = part.trim();
            if (!tag.isEmpty()) {
                values.add(tag);
            }
        }
        if (values.isEmpty()) {
            return null;
        }
        String joined = String.join(",", values);
        if (joined.length() > PersonaEntity.MAX_TAGS_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "tags 最长 " + PersonaEntity.MAX_TAGS_LENGTH + " 字符");
        }
        return joined;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}

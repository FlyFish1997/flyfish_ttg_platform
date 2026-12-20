package com.flyfish.prd.persona;

import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterRepository;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 角色卡人格绑定读写（从旧 AI 决策服务抽出的独立入口；REST 与 MCP 共用）。
 * 只处理本地 T_PERSONA 引用，不依赖任何旧审核 / 叙事 / 决策表。
 */
@Service
public class CharacterPersonaBindingService {

    public record PersonaBindingView(String characterId, String personaId) {
    }

    private final CharacterRepository characterRepository;
    private final CharacterPersonaService characterPersonaService;
    private final UserRepository userRepository;

    public CharacterPersonaBindingService(CharacterRepository characterRepository,
                                          CharacterPersonaService characterPersonaService,
                                          UserRepository userRepository) {
        this.characterRepository = characterRepository;
        this.characterPersonaService = characterPersonaService;
        this.userRepository = userRepository;
    }

    @Transactional
    public PersonaBindingView bindPersona(String characterId, String userId, String personaId) {
        CharacterEntity character = characterRepository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        if (!CharacterKinds.NPC.equals(character.getCharacterKind())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "只有 NPC 可以绑定人格");
        }
        if (!canManageCharacter(character, userId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只有卡主 / 同组店家 / 管理员可以绑定人格");
        }
        String localPersonaRef = personaId == null ? "" : personaId.trim();
        if (localPersonaRef.isEmpty()) {
            character.setPersonaId(null);
        } else {
            CharacterPersonaService.BoundPersona bound =
                    characterPersonaService.requireBindable(localPersonaRef, character);
            character.setPersonaId(bound.localPersonaId());
        }
        characterRepository.save(character);
        return new PersonaBindingView(characterId, character.getPersonaId());
    }

    @Transactional(readOnly = true)
    public PersonaBindingView persona(String characterId, String userId) {
        CharacterEntity character = characterRepository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        if (!canManageCharacter(character, userId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只有卡主 / 同组店家 / 管理员可以查看人格绑定");
        }
        return new PersonaBindingView(characterId, character.getPersonaId());
    }

    private boolean canManageCharacter(CharacterEntity character, String userId) {
        if (character.getUserId().equals(userId) || isAdmin(userId)) {
            return true;
        }
        return sameGroup(character.getUserId(), userId) && isShop(userId);
    }

    private boolean isAdmin(String userId) {
        return userRepository.findById(userId).map(UserEntity::getUserType)
                .map(Roles.ADMIN::equals).orElse(false);
    }

    private boolean isShop(String userId) {
        return userRepository.findById(userId).map(UserEntity::getUserType)
                .map(type -> Roles.SHOP.equals(type) || Roles.ADMIN.equals(type)).orElse(false);
    }

    private boolean sameGroup(String userA, String userB) {
        UserEntity a = userRepository.findById(userA).orElse(null);
        UserEntity b = userRepository.findById(userB).orElse(null);
        return a != null && b != null && a.getGroupId() != null && a.getGroupId().equals(b.getGroupId());
    }
}

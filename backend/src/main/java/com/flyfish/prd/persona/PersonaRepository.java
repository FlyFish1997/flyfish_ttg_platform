package com.flyfish.prd.persona;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PersonaRepository extends JpaRepository<PersonaEntity, String> {

    /** 列表只取当前创建者、且不是已删除的行，按最近更新时间倒序。 */
    List<PersonaEntity> findByCreatorIdAndStatusNotOrderByUpdatedAtDesc(String creatorId, String excludedStatus);
}

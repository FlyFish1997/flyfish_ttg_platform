package com.flyfish.prd.user;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UserRepository extends JpaRepository<UserEntity, String> {

    Optional<UserEntity> findByLoginName(String loginName);

    boolean existsByLoginName(String loginName);

    /**
     * 手机号**刻意没有唯一约束**（明确要求：一个手机号可以绑多个账号），
     * 所以这里也只能返回列表语义的查询——不要自作主张改成 findOne。
     */
    java.util.List<UserEntity> findByPhone(String phone);
}

package com.flyfish.prd.user;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<UserEntity, String> {

    Optional<UserEntity> findByLoginName(String loginName);

    boolean existsByLoginName(String loginName);

    /**
     * 手机号**刻意没有唯一约束**（明确要求：一个手机号可以绑多个账号），
     * 所以这里也只能返回列表语义的查询——不要自作主张改成 findOne。
     */
    java.util.List<UserEntity> findByPhone(String phone);

    /**
     * 管理员账号管理用：按用户类型列账号（店家 / 玩家）。
     * keyword 过滤**在服务层做**（要同时匹配 loginName 与 nickname，派生查询写成 Or 条件可读性很差），
     * 本期账号规模小，内存过滤足够；真到几万账号再加服务端分页与索引。
     */
    List<UserEntity> findByUserTypeInOrderByCreatedAtDesc(List<String> userTypes);
}

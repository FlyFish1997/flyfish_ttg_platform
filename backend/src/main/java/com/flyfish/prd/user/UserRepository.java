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

    /**
     * 批次 48（契约 §53.4）：店家侧「玩家仓库」页的名单——**某一类账号的全部**。
     *
     * 排序写进方法名（`created_at` 倒序、`user_id` 升序）而不是调用方 `sort()`：排序是接口契约的一部分
     * （§53.4 明文「确定性」），散在调用处迟早漂移。`user_id` 升序是同一时刻的兜底，
     * 保证同一份数据两次请求顺序一致。
     */
    List<UserEntity> findByUserTypeOrderByCreatedAtDescUserIdAsc(String userType);

    /** 同上，再按**组精确过滤**（店家 `group_id` 非空时用）。 */
    List<UserEntity> findByUserTypeAndGroupIdOrderByCreatedAtDescUserIdAsc(String userType, String groupId);

    /**
     * 同上，但只取 `group_id` 为空的账号（店家自己也没有组时用）。
     *
     * 单独一个方法是因为派生查询里传 `null` **不等于** `is null`（那会变成 `group_id = null` 恒不成立），
     * 必须显式写 `IsNull`；而「无组店家只看到无组玩家、**不得返回全部**」是 §53.4 的明文口径。
     */
    List<UserEntity> findByUserTypeAndGroupIdIsNullOrderByCreatedAtDescUserIdAsc(String userType);
}

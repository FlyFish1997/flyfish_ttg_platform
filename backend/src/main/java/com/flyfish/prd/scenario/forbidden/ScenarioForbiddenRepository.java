package com.flyfish.prd.scenario.forbidden;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

/**
 * 剧本禁用清单仓储（批次 70，契约 §69）。
 *
 * 只有两个用途，各自一个方法——这张表上没有别的读法：
 *
 * 1. {@link #findByScenarioId}：**一次取全三份清单**（一个剧本的行数是「几十条」量级，
 *    分三次查只是多两次往返；分组与排序都放服务层显式做，理由见 {@link ScenarioForbiddenService}）；
 * 2. {@link #deleteAllOfScenario}：`PUT` 整体的「先删后建」那一步。
 *
 * ## 为什么删除写成批量 DML 而不是派生 `deleteByScenarioId`
 *
 * 派生删除是「先查出来再逐行 `remove`」，而 Hibernate 的动作队列**先执行 insert 再执行 delete**——
 * 同一个 `(scenario_id, forbidden_type, target_id)` 在整体替换里会「先插新行、后删旧行」，
 * 撞 `uq_t_scenario_forbidden` 变成 500。批量 `delete` 是直接下发的 DML（配 `flushAutomatically`
 * 先把事务里未落库的改动刷出去），它在语句执行时就生效，顺序问题从根上不存在。
 *
 * `clearAutomatically` 刻意**不开**：本方法之后还要按 id 读技能 / 天赋 / 物品定义，
 * 清空持久化上下文只会让那些实体全部脱离托管态（无谓的重新加载），而本表刚被删的行
 * 本服务一行都没加载过，没有需要失效的旧状态。
 */
public interface ScenarioForbiddenRepository extends JpaRepository<ScenarioForbiddenEntity, String> {

    /** 某个剧本的全部清单行（三份混在一起，由服务层按 `forbiddenType` 分组并排序）。 */
    List<ScenarioForbiddenEntity> findByScenarioId(String scenarioId);

    /**
     * 删掉某个剧本的**全部**清单行（`PUT` 整体替换的第一步，同事务内随后按新列表重建）。
     *
     * 为什么删整张而不是逐类删：三份清单是**一次**整体替换的输入，按类删三次只是把同一句话
     * 说三遍；也避免「某一类的新列表是空的、忘了删它」这种漏洞。
     */
    @Modifying(flushAutomatically = true)
    @Query("delete from ScenarioForbiddenEntity f where f.scenarioId = :scenarioId")
    int deleteAllOfScenario(@Param("scenarioId") String scenarioId);
}

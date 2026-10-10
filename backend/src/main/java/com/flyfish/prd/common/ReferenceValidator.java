package com.flyfish.prd.common;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 定义表的**引用存在性**校验（应用层校验第 8 条：引用的对象必须真实存在）。
 *
 * 为什么用 {@link JdbcTemplate} 而不是给每张定义表建 JPA 实体：`T_RACE` / `T_PROFESSION`
 * 这类定义表**本期还没有自己的模块**，这里只为「引用必须真实存在」服务。
 * 等它们各自的模块落地（规则定稿后要加成长曲线、属性修正等列），再把这里换成各自的 Service——
 * 那时是一次显式的替换，不是两处各写一份规则。
 *
 * ⚠️ 无外键（约定 7）：**数据库一条都不拦**，所以调用方必须显式调这些方法。
 */
@Component
public class ReferenceValidator {

    private final JdbcTemplate jdbc;

    public ReferenceValidator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 种族必须存在；传空表示"不引用"，直接放行（字段本身可空）。 */
    public void requireRace(String raceId) {
        requireExists("public.t_race", "race_id", raceId, "种族不存在");
    }

    /** 职业必须存在；传空表示"不引用"，直接放行。 */
    public void requireProfession(String professionId) {
        requireExists("public.t_profession", "profession_id", professionId, "职业不存在");
    }

    private void requireExists(String table, String column, String id, String message) {
        if (id == null || id.isBlank()) {
            return;
        }
        Integer found = jdbc.queryForObject(
                "select count(*) from " + table + " where " + column + " = ?", Integer.class, id);
        if (found == null || found == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, message);
        }
    }
}

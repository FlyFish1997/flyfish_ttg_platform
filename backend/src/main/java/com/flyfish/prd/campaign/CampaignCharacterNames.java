package com.flyfish.prd.campaign;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 战役角色卡 → 角色名的批量解析（D150）。
 *
 * <p>对话与角色事件两类读端点都要把 {@code campaign_character_id} 显示成人能读的名字，而名字
 * <b>不在战役角色卡上</b>（§18.2：那一行不复制角色卡的任何字段），要 join
 * {@code T_CHARACTER.character_name}。
 *
 * <p>为什么单独成类：两处读端点、四个 id 列（说话者 / 对话对象 / 事件归属 / 对端）都要它。
 * 做成 {@code in (...)} 的<b>一次批量查询</b>——既不做 N+1，也不让两个包各写一份 join。
 * 取不到名字（卡被物理删了这种脏数据）时不放进结果，调用方按 {@code null} 显示：
 * 宁可显示空，也不让一个读端点因为历史脏数据整页 500。
 */
@Component
public class CampaignCharacterNames {

    private final JdbcTemplate jdbc;

    public CampaignCharacterNames(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 空集合直接返回空表（{@code in ()} 不是合法 SQL）；重复 id 先去重。 */
    public Map<String, String> namesOf(Collection<String> campaignCharacterIds) {
        if (campaignCharacterIds == null || campaignCharacterIds.isEmpty()) {
            return Map.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        for (String id : campaignCharacterIds) {
            if (id != null && !id.isBlank()) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        Map<String, String> names = new HashMap<>();
        jdbc.query("select cc.campaign_character_id, c.character_name"
                        + " from public.t_campaign_character cc"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " where cc.campaign_character_id in (" + placeholders + ")",
                (java.sql.ResultSet rs) -> {
                    names.put(rs.getString("campaign_character_id"), rs.getString("character_name"));
                }, ids.toArray());
        return names;
    }
}

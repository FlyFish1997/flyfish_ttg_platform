-- V5__ai_hosted_persona_ref_action_call.sql（已人工审核；提交后冻结，不得再改本文件内容）
-- 对比基线：git HEAD:backend/src/main/resources/schema.sql → 本步目标 schema.sql（决策协议 v2.0 第二步：数据模型与身份底座）
-- 结构变更（全部为安全新增）：新建 T_AI_ACTION_CALL（21 列，AI 行动调用留痕）；T_CAMPAIGN_CHARACTER 新增 ai_hosted；更新 T_CHARACTER.persona_id 与 T_PERSONA 的中文注释。
-- 人工补充：① 旧 T_CHARACTER.persona_id 从 AI 中心侧人格 ID 迁移为本地 T_PERSONA.persona_id，无法解析为有效本地引用的旧值清空；② 新字典 AI_ACTION_CALL_STATUS 的 5 条种子（幂等插入）。

create table if not exists public.t_ai_action_call (
    call_id varchar(32) not null,
    request_id varchar(64),
    campaign_id varchar(32),
    campaign_character_id varchar(32),
    character_id varchar(32),
    persona_id varchar(32),
    round_no int,
    step_no int,
    attempt_no int,
    tool_name varchar(64),
    tool_arguments varchar(4000),
    status varchar(64),
    reject_reason varchar(500),
    action_id varchar(32),
    failure_reason varchar(1000),
    duration_ms int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);
comment on table public.t_ai_action_call is 'AI 行动调用留痕（决策协议 v2.0：每次 HTTP 请求尝试一行，记录工具调用与执行结果；只增不改）';
comment on column public.t_ai_action_call.call_id is '调用留痕ID（单次 HTTP 请求尝试一行）';
comment on column public.t_ai_action_call.request_id is '请求ID（单次 HTTP 请求唯一，与 AI 中心的 request_id 对应；最长 64）';
comment on column public.t_ai_action_call.campaign_id is '所属战役（存战役表的 campaign_id）';
comment on column public.t_ai_action_call.campaign_character_id is '行动的战役角色（存 T_CAMPAIGN_CHARACTER.campaign_character_id）';
comment on column public.t_ai_action_call.character_id is '行动的角色卡（存角色卡的 character_id）';
comment on column public.t_ai_action_call.persona_id is 'AI 中心侧的人格 ID（发起请求时由本地绑定人格的 ai_center_persona_id 解析得到）';
comment on column public.t_ai_action_call.round_no is '战役回合号（存战役表的 round_no）';
comment on column public.t_ai_action_call.step_no is '本回合该角色的第几步（1 起；每成功执行一个动作 +1）';
comment on column public.t_ai_action_call.attempt_no is '同一步的第几次尝试（1..3；非法动作重试时 +1）';
comment on column public.t_ai_action_call.tool_name is '模型返回的工具名（失败或未返回时为空）';
comment on column public.t_ai_action_call.tool_arguments is '模型返回的工具参数 JSON（原样留痕，不用于重放）';
comment on column public.t_ai_action_call.status is '调用状态：待响应 / 已拒绝 / 已执行 / 失败 / 已作废（取字典 AI_ACTION_CALL_STATUS）';
comment on column public.t_ai_action_call.reject_reason is '拒绝原因（工具调用非法或执行被规则拒绝时写入，作为下一次请求的 feedback）';
comment on column public.t_ai_action_call.action_id is '执行成功后对应的行动记录 ID（存 T_CAMPAIGN_ACTION.action_id；未执行时为空）';
comment on column public.t_ai_action_call.failure_reason is '失败原因摘要（超时、连接失败、模型失败、响应非法等；成功时为空）';
comment on column public.t_ai_action_call.duration_ms is '单次 HTTP 请求耗时毫秒数（未发出请求时为空）';
comment on column public.t_ai_action_call.created_at is '创建时间';
comment on column public.t_ai_action_call.updated_at is '最后修改时间';
comment on column public.t_ai_action_call.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_ai_action_call.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_ai_action_call.reserve_3 is '备用字段3（用途待定）';
alter table public.t_ai_action_call add constraint if not exists pk_t_ai_action_call primary key (call_id);
create index if not exists idx_t_ai_action_call_round on public.t_ai_action_call (campaign_id, campaign_character_id, round_no);
create index if not exists idx_t_ai_action_call_request on public.t_ai_action_call (request_id);

alter table public.t_campaign_character add column if not exists ai_hosted int;
comment on column public.t_campaign_character.ai_hosted is '是否由 AI 托管（0 = 未指定或已暂停，1 = 店家指定该角色由 AI 托管；只对战役内在用 NPC 有意义，玩家卡恒 0；缺省 0）';
comment on column public.t_character.persona_id is '绑定人格引用（存 PRD T_PERSONA.persona_id；只有 NPC 可绑定，为空 = 未绑定；决策时取该人格的 ai_center_persona_id 发给 AI 中心）';
comment on column public.t_persona.persona_id is '人格ID（PRD 本地主键；角色卡 T_CHARACTER.persona_id 绑定到这里）';
comment on column public.t_persona.ai_center_persona_id is 'AI 中心返回的人格 ID（同步成功后保存；为空 = 尚未同步；同步失败不改动；决策请求使用它作为 npc.personaId）';
comment on table public.t_persona is '人格（内容创作模块的 AI 人格配置，挂靠 PRD 世界观、按创建者隔离；角色卡 T_CHARACTER.persona_id 绑定到本表 persona_id）';

-- ============================================================
-- 数据迁移：旧 T_CHARACTER.persona_id（AI 中心侧人格 ID）→ 本地 T_PERSONA.persona_id
-- 有效判据：角色为 NPC；同一卡主名下按 ai_center_persona_id 唯一匹配；人格 ENABLED 且有 ai_center_persona_id；
-- 所属世界观存在且已同步（ai_center_worldview_id 非空）。幂等：可重复执行。
-- ============================================================

-- 1) 唯一匹配到有效本地人格的旧外部 ID → 改写为本地 persona_id
update public.t_character c
set persona_id = (
    select p.persona_id
    from public.t_persona p
    join public.t_worldview w on w.worldview_id = p.worldview_id
    where p.ai_center_persona_id = c.persona_id
      and p.creator_id = c.user_id
      and p.status = 'ENABLED'
      and p.ai_center_persona_id is not null and trim(p.ai_center_persona_id) <> ''
      and w.ai_center_worldview_id is not null and trim(w.ai_center_worldview_id) <> ''
)
where c.character_kind = 'NPC'
  and c.persona_id is not null
  and trim(c.persona_id) <> ''
  and (
      select count(*)
      from public.t_persona p
      join public.t_worldview w on w.worldview_id = p.worldview_id
      where p.ai_center_persona_id = c.persona_id
        and p.creator_id = c.user_id
        and p.status = 'ENABLED'
        and p.ai_center_persona_id is not null and trim(p.ai_center_persona_id) <> ''
        and w.ai_center_worldview_id is not null and trim(w.ai_center_worldview_id) <> ''
  ) = 1;

-- 2) 其余无法解析为有效本地人格引用的旧值（查不到、重复、停用、未同步、归属不符、空串）以及非 NPC 的残留绑定一律清空
update public.t_character c
set persona_id = null
where c.persona_id is not null
  and (
      c.character_kind is null
      or c.character_kind <> 'NPC'
      or not exists (
          select 1
          from public.t_persona p
          join public.t_worldview w on w.worldview_id = p.worldview_id
          where p.persona_id = c.persona_id
            and p.creator_id = c.user_id
            and p.status = 'ENABLED'
            and p.ai_center_persona_id is not null and trim(p.ai_center_persona_id) <> ''
            and w.ai_center_worldview_id is not null and trim(w.ai_center_worldview_id) <> ''
      )
  );

-- ============================================================
-- 字典种子：AI_ACTION_CALL_STATUS（AI 行动调用状态）5 条，幂等插入
-- ============================================================
insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_f5c709447316cc119d4061034dc', 'AI_ACTION_CALL_STATUS', 'REQUESTING', '待响应', null, 1, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_ACTION_CALL_STATUS' and item_code = 'REQUESTING');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_9313e512ae24cf4804fb2cfa281', 'AI_ACTION_CALL_STATUS', 'REJECTED', '已拒绝', null, 2, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_ACTION_CALL_STATUS' and item_code = 'REJECTED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_28cf3a77bc949b7aff59f330013', 'AI_ACTION_CALL_STATUS', 'EXECUTED', '已执行', null, 3, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_ACTION_CALL_STATUS' and item_code = 'EXECUTED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_11e8249f02ec57e05444e5f818e', 'AI_ACTION_CALL_STATUS', 'FAILED', '失败', null, 4, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_ACTION_CALL_STATUS' and item_code = 'FAILED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_db0bb30159258d5c78c69b284e7', 'AI_ACTION_CALL_STATUS', 'ABANDONED', '已作废', null, 5, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_ACTION_CALL_STATUS' and item_code = 'ABANDONED');

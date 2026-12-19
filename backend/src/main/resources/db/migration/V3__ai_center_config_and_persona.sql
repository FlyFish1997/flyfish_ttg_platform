-- V3__ai_center_config_and_persona.sql（草稿，由 tools/schema/migration-draft.mjs 生成；人工审核后提交，提交后不得再改本文件内容）
-- 对比基线：git HEAD:backend/src/main/resources/schema.sql → 当前 backend/src/main/resources/schema.sql
-- 只包含可自动生成的安全新增；删除 / 改类型 / 新约束等见文末 TODO，必须人工补齐后才能通过 SchemaMigrationConsistencyTest。

create table if not exists public.t_ai_center_admin_config (
    admin_id varchar(32) not null,
    base_url varchar(500),
    ai_center_user_id varchar(128),
    auth_token_cipher varchar(4000),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);
comment on table public.t_ai_center_admin_config is '平台级 AI 中心接入配置（全平台固定单行，admin_id = PLATFORM；所有管理员与店家同步共用；鉴权 Token 只存 AES-256-GCM 密文，接口永不回显）';
comment on column public.t_ai_center_admin_config.admin_id is '配置行主键（平台级固定单行，恒为 PLATFORM；沿用列名/结构，不再按管理员隔离）';
comment on column public.t_ai_center_admin_config.base_url is '平台级 AI 中心根地址（http/https，末尾斜杠会被去掉；为空 = 未配置）';
comment on column public.t_ai_center_admin_config.ai_center_user_id is '平台级 AI 中心用户ID（同步维度第一段；为空 = 未配置）';
comment on column public.t_ai_center_admin_config.auth_token_cipher is 'AI 中心鉴权 Token 的 AES-256-GCM 密文（v1:Base64(IV|密文+认证标签)；绝不明文存储或回显）';
comment on column public.t_ai_center_admin_config.created_at is '创建时间';
comment on column public.t_ai_center_admin_config.updated_at is '最后修改时间';
comment on column public.t_ai_center_admin_config.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_ai_center_admin_config.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_ai_center_admin_config.reserve_3 is '备用字段3（用途待定）';
alter table public.t_ai_center_admin_config add constraint if not exists pk_t_ai_center_admin_config primary key (admin_id);

create table if not exists public.t_persona (
    persona_id varchar(32) not null,
    persona_name varchar(200),
    title varchar(200),
    description varchar(4000),
    system_prompt varchar(20000),
    tags varchar(1000),
    worldview_id varchar(32),
    status varchar(64),
    ai_center_persona_id varchar(32),
    creator_id varchar(32),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);
comment on table public.t_persona is '人格（内容创作模块的 AI 人格配置，挂靠 PRD 世界观、按创建者隔离；与角色卡上的外部 persona_id 是两件事）';
comment on column public.t_persona.persona_id is '人格ID（PRD 本地主键；与 T_CHARACTER.persona_id 的外部人格 ID 无关）';
comment on column public.t_persona.persona_name is '人格名称';
comment on column public.t_persona.title is '身份 / 定位（可空，如「守门人」「冷静的向导」）';
comment on column public.t_persona.description is '人格简介（可空）';
comment on column public.t_persona.system_prompt is '系统提示词（可空，≤ 20000 字符）';
comment on column public.t_persona.tags is '标签（英文逗号分隔，可空）';
comment on column public.t_persona.worldview_id is '所属世界观（存世界观表的 worldview_id；必填，创建/编辑时校验存在且当前用户可见）';
comment on column public.t_persona.status is '状态：启用 / 停用 / 已删除（取字典 PERSONA_STATUS；已删除仅软删留痕）';
comment on column public.t_persona.ai_center_persona_id is 'AI 中心返回的人格 ID（同步成功后保存；为空 = 尚未同步；同步失败不改动）';
comment on column public.t_persona.creator_id is '创建者（存用户表的 user_id；只有创建者本人可改删，列表只看自己的）';
comment on column public.t_persona.created_at is '创建时间';
comment on column public.t_persona.updated_at is '最后修改时间';
comment on column public.t_persona.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_persona.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_persona.reserve_3 is '备用字段3（用途待定）';
alter table public.t_persona add constraint if not exists pk_t_persona primary key (persona_id);
create index if not exists idx_t_persona_01 on public.t_persona (creator_id);
create index if not exists idx_t_persona_worldview_id on public.t_persona (worldview_id);

alter table public.t_worldview add column if not exists ai_center_worldview_id varchar(32);
comment on column public.t_worldview.ai_center_worldview_id is 'AI 中心返回的世界观 ID（同步成功后保存；为空 = 尚未同步；同步失败不改动）';

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_PERSONA_STATUS_ENABLED', 'PERSONA_STATUS', 'ENABLED', '启用', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'PERSONA_STATUS' and item_code = 'ENABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_PERSONA_STATUS_DISABLED', 'PERSONA_STATUS', 'DISABLED', '停用', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'PERSONA_STATUS' and item_code = 'DISABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_PERSONA_STATUS_DELETED', 'PERSONA_STATUS', 'DELETED', '已删除', null, 3, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'PERSONA_STATUS' and item_code = 'DELETED');

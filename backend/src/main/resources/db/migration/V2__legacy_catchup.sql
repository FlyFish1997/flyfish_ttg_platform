-- 存量老库一次性补齐脚本（由 tools/schema/migration-draft.mjs --catchup 生成，冻结后不得再改）。
-- 用途：老库没有迁移历史时，迁移器把 V1 记为基线跳过；本脚本用「create table if not exists + 逐列 add column if not exists」
--       补齐所有历史上新增的表与列，然后执行注释 / 约束 / 索引 / 种子（与 V1 同源、幂等、不删改任何数据）。
-- 新库：V1 已建全，本脚本全部为空操作。
-- 本文件由 tools/schema/generate.mjs 生成 —— 请勿手工编辑。
-- 表结构来源：tools/schema/designs/*.json（经 ctdutil 生成）
-- 约束来源：tools/schema/manual/constraints.sql（人工维护）
-- 数据来源：tools/schema/seeds/*.json（字典初始码值）
-- 目标库：H2（文件模式） | 生成器：ctdutil 2.2.0
-- 已改写为幂等形态（if not exists），可被 Spring Boot 在每次启动时安全重复执行。

-- ======== oauth2-authorization-consent.json ========
create table if not exists public.oauth2_authorization_consent (
    registered_client_id varchar(100) not null,
    principal_name varchar(200) not null,
    authorities varchar(1000)
);

-- 存量库修复：表 oauth2_authorization_consent 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.oauth2_authorization_consent add column if not exists registered_client_id varchar(100) not null;
alter table public.oauth2_authorization_consent add column if not exists principal_name varchar(200) not null;
alter table public.oauth2_authorization_consent add column if not exists authorities varchar(1000);


comment on table public.oauth2_authorization_consent is 'OAuth 已授予的权限范围（Spring Authorization Server 官方表结构，逐列同构：某客户端对某主体已同意的 authorities。本表只存「同意过哪些 scope」，授权的有效性与解除看 T_OAUTH_AUTHORIZATION）';
comment on column public.oauth2_authorization_consent.registered_client_id is '已注册客户端的内部ID（对应 T_OAUTH_CLIENT.client_pk）';
comment on column public.oauth2_authorization_consent.principal_name is '授权主体（本项目落 user_id）';
comment on column public.oauth2_authorization_consent.authorities is '已同意的权限（逗号分隔的 scope 集合，如 SCOPE_mcp）';

alter table public.oauth2_authorization_consent add constraint if not exists pk_oauth2_authorization_consent primary key (registered_client_id, principal_name);

-- ======== oauth2-authorization.json ========
create table if not exists public.oauth2_authorization (
    id varchar(100) not null,
    registered_client_id varchar(100),
    principal_name varchar(200),
    authorization_grant_type varchar(100),
    authorized_scopes varchar(1000),
    attributes varchar(4000),
    state varchar(500),
    authorization_code_value varchar(4000),
    authorization_code_issued_at timestamp,
    authorization_code_expires_at timestamp,
    authorization_code_metadata varchar(4000),
    access_token_value varchar(4000),
    access_token_issued_at timestamp,
    access_token_expires_at timestamp,
    access_token_metadata varchar(4000),
    access_token_type varchar(100),
    access_token_scopes varchar(1000),
    oidc_id_token_value varchar(4000),
    oidc_id_token_issued_at timestamp,
    oidc_id_token_expires_at timestamp,
    oidc_id_token_metadata varchar(4000),
    refresh_token_value varchar(4000),
    refresh_token_issued_at timestamp,
    refresh_token_expires_at timestamp,
    refresh_token_metadata varchar(4000),
    user_code_value varchar(4000),
    user_code_issued_at timestamp,
    user_code_expires_at timestamp,
    user_code_metadata varchar(4000),
    device_code_value varchar(4000),
    device_code_issued_at timestamp,
    device_code_expires_at timestamp,
    device_code_metadata varchar(4000)
);

-- 存量库修复：表 oauth2_authorization 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.oauth2_authorization add column if not exists id varchar(100) not null;
alter table public.oauth2_authorization add column if not exists registered_client_id varchar(100);
alter table public.oauth2_authorization add column if not exists principal_name varchar(200);
alter table public.oauth2_authorization add column if not exists authorization_grant_type varchar(100);
alter table public.oauth2_authorization add column if not exists authorized_scopes varchar(1000);
alter table public.oauth2_authorization add column if not exists attributes varchar(4000);
alter table public.oauth2_authorization add column if not exists state varchar(500);
alter table public.oauth2_authorization add column if not exists authorization_code_value varchar(4000);
alter table public.oauth2_authorization add column if not exists authorization_code_issued_at timestamp;
alter table public.oauth2_authorization add column if not exists authorization_code_expires_at timestamp;
alter table public.oauth2_authorization add column if not exists authorization_code_metadata varchar(4000);
alter table public.oauth2_authorization add column if not exists access_token_value varchar(4000);
alter table public.oauth2_authorization add column if not exists access_token_issued_at timestamp;
alter table public.oauth2_authorization add column if not exists access_token_expires_at timestamp;
alter table public.oauth2_authorization add column if not exists access_token_metadata varchar(4000);
alter table public.oauth2_authorization add column if not exists access_token_type varchar(100);
alter table public.oauth2_authorization add column if not exists access_token_scopes varchar(1000);
alter table public.oauth2_authorization add column if not exists oidc_id_token_value varchar(4000);
alter table public.oauth2_authorization add column if not exists oidc_id_token_issued_at timestamp;
alter table public.oauth2_authorization add column if not exists oidc_id_token_expires_at timestamp;
alter table public.oauth2_authorization add column if not exists oidc_id_token_metadata varchar(4000);
alter table public.oauth2_authorization add column if not exists refresh_token_value varchar(4000);
alter table public.oauth2_authorization add column if not exists refresh_token_issued_at timestamp;
alter table public.oauth2_authorization add column if not exists refresh_token_expires_at timestamp;
alter table public.oauth2_authorization add column if not exists refresh_token_metadata varchar(4000);
alter table public.oauth2_authorization add column if not exists user_code_value varchar(4000);
alter table public.oauth2_authorization add column if not exists user_code_issued_at timestamp;
alter table public.oauth2_authorization add column if not exists user_code_expires_at timestamp;
alter table public.oauth2_authorization add column if not exists user_code_metadata varchar(4000);
alter table public.oauth2_authorization add column if not exists device_code_value varchar(4000);
alter table public.oauth2_authorization add column if not exists device_code_issued_at timestamp;
alter table public.oauth2_authorization add column if not exists device_code_expires_at timestamp;
alter table public.oauth2_authorization add column if not exists device_code_metadata varchar(4000);


comment on table public.oauth2_authorization is 'OAuth 授权协议状态（Spring Authorization Server 官方表结构，逐列同构。存待决授权、授权码、access / refresh 令牌原文与 PKCE 的 code_challenge 等协议状态。**本项目的判定源不在这里**：吊销与「当前是否有效」看 T_OAUTH_AUTHORIZATION / T_OAUTH_TOKEN，本表随 SAS 自身生命周期走）';
comment on column public.oauth2_authorization.id is '授权记录ID（SAS 生成）';
comment on column public.oauth2_authorization.registered_client_id is '已注册客户端的内部ID（对应 T_OAUTH_CLIENT.client_pk）';
comment on column public.oauth2_authorization.principal_name is '授权主体（SAS 的 principal 名，本项目落 user_id）';
comment on column public.oauth2_authorization.authorization_grant_type is '授权类型（authorization_code / refresh_token 等）';
comment on column public.oauth2_authorization.authorized_scopes is '已同意的权限范围（空格分隔）';
comment on column public.oauth2_authorization.attributes is '协议附加状态（JSON 文本）。**PKCE 的 code_challenge / code_challenge_method 与待决授权就存在这里**——这是本表存在的主要理由，官方实现按它做 PKCE 校验';
comment on column public.oauth2_authorization.state is 'OAuth state 参数（同意页往返用）';
comment on column public.oauth2_authorization.authorization_code_value is '授权码值';
comment on column public.oauth2_authorization.authorization_code_issued_at is '授权码签发时间';
comment on column public.oauth2_authorization.authorization_code_expires_at is '授权码到期时间';
comment on column public.oauth2_authorization.authorization_code_metadata is '授权码元数据（JSON 文本）';
comment on column public.oauth2_authorization.access_token_value is '访问令牌值（JWT 全文）';
comment on column public.oauth2_authorization.access_token_issued_at is '访问令牌签发时间';
comment on column public.oauth2_authorization.access_token_expires_at is '访问令牌到期时间';
comment on column public.oauth2_authorization.access_token_metadata is '访问令牌元数据（JSON 文本）';
comment on column public.oauth2_authorization.access_token_type is '访问令牌类型（Bearer）';
comment on column public.oauth2_authorization.access_token_scopes is '访问令牌的权限范围（空格分隔）';
comment on column public.oauth2_authorization.oidc_id_token_value is 'OIDC ID 令牌值（本系统不用 OIDC，保留官方列）';
comment on column public.oauth2_authorization.oidc_id_token_issued_at is 'OIDC ID 令牌签发时间';
comment on column public.oauth2_authorization.oidc_id_token_expires_at is 'OIDC ID 令牌到期时间';
comment on column public.oauth2_authorization.oidc_id_token_metadata is 'OIDC ID 令牌元数据（JSON 文本）';
comment on column public.oauth2_authorization.refresh_token_value is '刷新令牌值';
comment on column public.oauth2_authorization.refresh_token_issued_at is '刷新令牌签发时间';
comment on column public.oauth2_authorization.refresh_token_expires_at is '刷新令牌到期时间';
comment on column public.oauth2_authorization.refresh_token_metadata is '刷新令牌元数据（JSON 文本）';
comment on column public.oauth2_authorization.user_code_value is '设备码模式的用户码（本系统不用，保留官方列）';
comment on column public.oauth2_authorization.user_code_issued_at is '用户码签发时间';
comment on column public.oauth2_authorization.user_code_expires_at is '用户码到期时间';
comment on column public.oauth2_authorization.user_code_metadata is '用户码元数据（JSON 文本）';
comment on column public.oauth2_authorization.device_code_value is '设备码（本系统不用，保留官方列）';
comment on column public.oauth2_authorization.device_code_issued_at is '设备码签发时间';
comment on column public.oauth2_authorization.device_code_expires_at is '设备码到期时间';
comment on column public.oauth2_authorization.device_code_metadata is '设备码元数据（JSON 文本）';

alter table public.oauth2_authorization add constraint if not exists pk_oauth2_authorization primary key (id);

-- ======== t-ability-grant.json ========
create table if not exists public.t_ability_grant (
    grant_id varchar(32) not null,
    owner_user_id varchar(32),
    ability_type varchar(64),
    ability_id varchar(32),
    trade_id varchar(32),
    status varchar(64),
    granted_character_id varchar(32),
    granted_at timestamp,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_ability_grant 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_ability_grant add column if not exists grant_id varchar(32) not null;
alter table public.t_ability_grant add column if not exists owner_user_id varchar(32);
alter table public.t_ability_grant add column if not exists ability_type varchar(64);
alter table public.t_ability_grant add column if not exists ability_id varchar(32);
alter table public.t_ability_grant add column if not exists trade_id varchar(32);
alter table public.t_ability_grant add column if not exists status varchar(64);
alter table public.t_ability_grant add column if not exists granted_character_id varchar(32);
alter table public.t_ability_grant add column if not exists granted_at timestamp;
alter table public.t_ability_grant add column if not exists created_at timestamp;
alter table public.t_ability_grant add column if not exists updated_at timestamp;
alter table public.t_ability_grant add column if not exists reserve_1 varchar(200);
alter table public.t_ability_grant add column if not exists reserve_2 varchar(200);
alter table public.t_ability_grant add column if not exists reserve_3 varchar(200);


comment on table public.t_ability_grant is '待授予清单（玩家在商城买到的技能 / 天赋先入这里，再由玩家自己授予自己的角色卡；D91）';
comment on column public.t_ability_grant.grant_id is '待授予行ID';
comment on column public.t_ability_grant.owner_user_id is '所属玩家（存用户表的 user_id；只有本人能看到与使用）';
comment on column public.t_ability_grant.ability_type is '能力类型：技能 / 天赋（取字典 ABILITY_TYPE）';
comment on column public.t_ability_grant.ability_id is '能力定义ID（按 ability_type 指向 T_SKILL.skill_id 或 T_TALENT.talent_id）';
comment on column public.t_ability_grant.trade_id is '来源交易ID（T_TRADE；为空 = 非购买来源）';
comment on column public.t_ability_grant.status is '状态：待授予 / 已授予（取字典 ABILITY_GRANT_STATUS；行保留不物理删除）';
comment on column public.t_ability_grant.granted_character_id is '授予到的角色卡ID（T_CHARACTER；为空 = 尚未授予）';
comment on column public.t_ability_grant.granted_at is '授予时间（为空 = 尚未授予）';
comment on column public.t_ability_grant.created_at is '创建时间';
comment on column public.t_ability_grant.updated_at is '最后修改时间';
comment on column public.t_ability_grant.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_ability_grant.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_ability_grant.reserve_3 is '备用字段3（用途待定）';

alter table public.t_ability_grant add constraint if not exists pk_t_ability_grant primary key (grant_id);

create index if not exists idx_t_ability_grant_01 on public.t_ability_grant (owner_user_id, status);

create index if not exists idx_t_ability_grant_02 on public.t_ability_grant (ability_type, ability_id);

-- ======== t-ai-campaign-config.json ========
create table if not exists public.t_ai_campaign_config (
    config_id varchar(32) not null,
    campaign_id varchar(32),
    ai_enabled int,
    auto_rotation_enabled int,
    auto_rotation_interval_seconds int,
    note varchar(200),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_ai_campaign_config 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_ai_campaign_config add column if not exists config_id varchar(32) not null;
alter table public.t_ai_campaign_config add column if not exists campaign_id varchar(32);
alter table public.t_ai_campaign_config add column if not exists ai_enabled int;
alter table public.t_ai_campaign_config add column if not exists auto_rotation_enabled int;
alter table public.t_ai_campaign_config add column if not exists auto_rotation_interval_seconds int;
alter table public.t_ai_campaign_config add column if not exists note varchar(200);
alter table public.t_ai_campaign_config add column if not exists created_at timestamp;
alter table public.t_ai_campaign_config add column if not exists updated_at timestamp;
alter table public.t_ai_campaign_config add column if not exists reserve_1 varchar(200);
alter table public.t_ai_campaign_config add column if not exists reserve_2 varchar(200);
alter table public.t_ai_campaign_config add column if not exists reserve_3 varchar(200);


comment on table public.t_ai_campaign_config is '战役 AI 托管配置（每个战役最多一行；不开托管时 AI 决策通道对该战役一律不可用）';
comment on column public.t_ai_campaign_config.config_id is '配置ID';
comment on column public.t_ai_campaign_config.campaign_id is '所属战役（存战役表的 campaign_id；一个战役最多一行，唯一）';
comment on column public.t_ai_campaign_config.ai_enabled is '是否开启 AI 托管：0 未开启 / 1 已开启（未开启时不能请求 AI 决策，40941）';
comment on column public.t_ai_campaign_config.auto_rotation_enabled is '是否开启自动轮转：0 关 / 1 开（仅在 ai_enabled = 1 时生效；缺省 0 = 关；契约 §51.4）';
comment on column public.t_ai_campaign_config.auto_rotation_interval_seconds is '自动轮转间隔秒数（非战斗叙事两次发起之间的最小间隔；范围 1..60，缺省 3；契约 §51.4）';
comment on column public.t_ai_campaign_config.note is '备注（主持人自由填写）';
comment on column public.t_ai_campaign_config.created_at is '创建时间';
comment on column public.t_ai_campaign_config.updated_at is '最后修改时间';
comment on column public.t_ai_campaign_config.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_ai_campaign_config.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_ai_campaign_config.reserve_3 is '备用字段3（用途待定）';

alter table public.t_ai_campaign_config add constraint if not exists pk_t_ai_campaign_config primary key (config_id);

create unique index if not exists uq_t_ai_campaign_config on public.t_ai_campaign_config (campaign_id);

-- ======== t-ai-decision.json ========
create table if not exists public.t_ai_decision (
    decision_id varchar(32) not null,
    request_id varchar(32),
    attempt_no int,
    campaign_id varchar(32),
    character_id varchar(32),
    persona_id varchar(128),
    round_no int,
    status varchar(64),
    action_type varchar(64),
    request_payload varchar(20000),
    response_payload varchar(20000),
    action_params varchar(4000),
    dialogue_text varchar(4000),
    reason varchar(500),
    feedback varchar(500),
    reviewer_user_id varchar(32),
    reviewed_at timestamp,
    auto_approved int,
    review_deadline_at timestamp,
    executed_at timestamp,
    execution_ref varchar(64),
    objection_by varchar(32),
    objected_at timestamp,
    objection_reason varchar(500),
    rolled_back_at timestamp,
    rolled_back_by varchar(32),
    rollback_reason varchar(500),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_ai_decision 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_ai_decision add column if not exists decision_id varchar(32) not null;
alter table public.t_ai_decision add column if not exists request_id varchar(32);
alter table public.t_ai_decision add column if not exists attempt_no int;
alter table public.t_ai_decision add column if not exists campaign_id varchar(32);
alter table public.t_ai_decision add column if not exists character_id varchar(32);
alter table public.t_ai_decision add column if not exists persona_id varchar(128);
alter table public.t_ai_decision add column if not exists round_no int;
alter table public.t_ai_decision add column if not exists status varchar(64);
alter table public.t_ai_decision add column if not exists action_type varchar(64);
alter table public.t_ai_decision add column if not exists request_payload varchar(20000);
alter table public.t_ai_decision add column if not exists response_payload varchar(20000);
alter table public.t_ai_decision add column if not exists action_params varchar(4000);
alter table public.t_ai_decision add column if not exists dialogue_text varchar(4000);
alter table public.t_ai_decision add column if not exists reason varchar(500);
alter table public.t_ai_decision add column if not exists feedback varchar(500);
alter table public.t_ai_decision add column if not exists reviewer_user_id varchar(32);
alter table public.t_ai_decision add column if not exists reviewed_at timestamp;
alter table public.t_ai_decision add column if not exists auto_approved int;
alter table public.t_ai_decision add column if not exists review_deadline_at timestamp;
alter table public.t_ai_decision add column if not exists executed_at timestamp;
alter table public.t_ai_decision add column if not exists execution_ref varchar(64);
alter table public.t_ai_decision add column if not exists objection_by varchar(32);
alter table public.t_ai_decision add column if not exists objected_at timestamp;
alter table public.t_ai_decision add column if not exists objection_reason varchar(500);
alter table public.t_ai_decision add column if not exists rolled_back_at timestamp;
alter table public.t_ai_decision add column if not exists rolled_back_by varchar(32);
alter table public.t_ai_decision add column if not exists rollback_reason varchar(500);
alter table public.t_ai_decision add column if not exists created_at timestamp;
alter table public.t_ai_decision add column if not exists updated_at timestamp;
alter table public.t_ai_decision add column if not exists reserve_1 varchar(200);
alter table public.t_ai_decision add column if not exists reserve_2 varchar(200);
alter table public.t_ai_decision add column if not exists reserve_3 varchar(200);


comment on table public.t_ai_decision is 'AI 决策记录（三段式：请求快照 / AI 回执 / 审核轨迹；一次请求的每一次尝试各占一行，按 request_id + attempt_no 归组；只增不改，状态变更不物理删除）';
comment on column public.t_ai_decision.decision_id is '决策记录ID（一次尝试一行）';
comment on column public.t_ai_decision.request_id is '幂等键（一次请求的多次尝试共用；项目生成，也是发给 AI 中心的 requestId）';
comment on column public.t_ai_decision.attempt_no is '第几次尝试（1..3；打回后 +1，超过 3 必须主持人代打）';
comment on column public.t_ai_decision.campaign_id is '所属战役（存战役表的 campaign_id）';
comment on column public.t_ai_decision.character_id is '行动的 NPC 角色卡（存角色卡的 character_id）';
comment on column public.t_ai_decision.persona_id is 'AI 中心侧的人格 ID（发起时从角色卡的人格绑定复制一份，便于事后对账）';
comment on column public.t_ai_decision.round_no is '战役回合号（存战役表的 round_no；契约 §57 起回合只属于战役层）';
comment on column public.t_ai_decision.status is '状态：待审 / 已通过 / 已打回 / 已代打 / 已执行 / 超时暂停 / 已回滚 / 回执失败（取字典 AI_DECISION_STATUS）';
comment on column public.t_ai_decision.action_type is '决策动作类型（取字典 AI_ACTION_TYPE；回执非法时为空）';
comment on column public.t_ai_decision.request_payload is '请求原文（发往 AI 中心的完整 JSON，按 NPC 视角裁剪后的感知快照与合法动作清单）';
comment on column public.t_ai_decision.response_payload is '回执原文（AI 中心返回的完整 JSON；调用失败时为空）';
comment on column public.t_ai_decision.action_params is '校验后的动作参数（JSON：目标 / 格子 / 物品 / 技能等；用于执行与回看）';
comment on column public.t_ai_decision.dialogue_text is '台词或叙述正文（已批准后写入叙事消息表）';
comment on column public.t_ai_decision.reason is 'AI 给出的一句话理由（给主持人看，也进审计）';
comment on column public.t_ai_decision.feedback is '打回原因（重试请求带；发给 AI 中心的 feedback 字段）';
comment on column public.t_ai_decision.reviewer_user_id is '处置这条决策的主持人（存用户表的 user_id；自动通过时为空）';
comment on column public.t_ai_decision.reviewed_at is '处置时间（通过 / 打回 / 代打 / 回滚任一处置的时刻）';
comment on column public.t_ai_decision.auto_approved is '是否由审核策略自动通过：0 否 / 1 是（自动通过也写审计）';
comment on column public.t_ai_decision.review_deadline_at is '人审截止时刻（进入待审时 = 当前时间 + 60 秒；超过即惰性判定为超时暂停）';
comment on column public.t_ai_decision.executed_at is '执行时间（校验通过并真正执行业务动作的时刻）';
comment on column public.t_ai_decision.execution_ref is '执行结果引用（战役行动写 action_id；叙事类写叙事消息 message_id）';
comment on column public.t_ai_decision.objection_by is '提出异议的玩家（存 user_id；同一决策只允许一条异议，重复异议 40946）';
comment on column public.t_ai_decision.objected_at is '异议时间';
comment on column public.t_ai_decision.objection_reason is '异议理由（玩家填写）';
comment on column public.t_ai_decision.rolled_back_at is '回滚时间（逻辑回滚：只改状态与可见性，不反算数值与位置）';
comment on column public.t_ai_decision.rolled_back_by is '执行回滚的店家（存 user_id）';
comment on column public.t_ai_decision.rollback_reason is '回滚理由（店家填写）';
comment on column public.t_ai_decision.created_at is '创建时间';
comment on column public.t_ai_decision.updated_at is '最后修改时间';
comment on column public.t_ai_decision.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_ai_decision.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_ai_decision.reserve_3 is '备用字段3（用途待定）';

alter table public.t_ai_decision add constraint if not exists pk_t_ai_decision primary key (decision_id);

create index if not exists idx_t_ai_decision_01 on public.t_ai_decision (campaign_id, status);

create index if not exists idx_t_ai_decision_02 on public.t_ai_decision (request_id);

create index if not exists idx_t_ai_decision_03 on public.t_ai_decision (character_id);

create unique index if not exists uq_t_ai_decision on public.t_ai_decision (request_id, attempt_no);

-- ======== t-ai-narrative-message.json ========
create table if not exists public.t_ai_narrative_message (
    message_id varchar(32) not null,
    campaign_id varchar(32),
    decision_id varchar(32),
    character_id varchar(32),
    message_type varchar(64),
    content varchar(4000),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_ai_narrative_message 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_ai_narrative_message add column if not exists message_id varchar(32) not null;
alter table public.t_ai_narrative_message add column if not exists campaign_id varchar(32);
alter table public.t_ai_narrative_message add column if not exists decision_id varchar(32);
alter table public.t_ai_narrative_message add column if not exists character_id varchar(32);
alter table public.t_ai_narrative_message add column if not exists message_type varchar(64);
alter table public.t_ai_narrative_message add column if not exists content varchar(4000);
alter table public.t_ai_narrative_message add column if not exists status varchar(64);
alter table public.t_ai_narrative_message add column if not exists created_at timestamp;
alter table public.t_ai_narrative_message add column if not exists updated_at timestamp;
alter table public.t_ai_narrative_message add column if not exists reserve_1 varchar(200);
alter table public.t_ai_narrative_message add column if not exists reserve_2 varchar(200);
alter table public.t_ai_narrative_message add column if not exists reserve_3 varchar(200);


comment on table public.t_ai_narrative_message is 'AI 叙事消息（已批准并执行的台词 / 叙述；玩家只看 VISIBLE 行，回滚后置 ROLLED_BACK，不物理删除）';
comment on column public.t_ai_narrative_message.message_id is '消息ID';
comment on column public.t_ai_narrative_message.campaign_id is '所属战役（存战役表的 campaign_id）';
comment on column public.t_ai_narrative_message.decision_id is '来源决策（存 T_AI_DECISION 的 decision_id；一条决策最多产生一条消息）';
comment on column public.t_ai_narrative_message.character_id is '说话 / 行动的 NPC（存角色卡的 character_id）';
comment on column public.t_ai_narrative_message.message_type is '消息类型：台词 / 叙述（取字典 AI_ACTION_TYPE 的 SAY / NARRATE）';
comment on column public.t_ai_narrative_message.content is '正文（已批准的台词或叙述原文）';
comment on column public.t_ai_narrative_message.status is '状态：可见 / 已撤回（取字典 AI_NARRATIVE_STATUS；回滚后由可见改已撤回）';
comment on column public.t_ai_narrative_message.created_at is '创建时间';
comment on column public.t_ai_narrative_message.updated_at is '最后修改时间';
comment on column public.t_ai_narrative_message.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_ai_narrative_message.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_ai_narrative_message.reserve_3 is '备用字段3（用途待定）';

alter table public.t_ai_narrative_message add constraint if not exists pk_t_ai_narrative_message primary key (message_id);

create index if not exists idx_t_ai_narrative_message_01 on public.t_ai_narrative_message (campaign_id, status);

create index if not exists idx_t_ai_narrative_message_02 on public.t_ai_narrative_message (decision_id);

-- ======== t-ai-review-rule.json ========
create table if not exists public.t_ai_review_rule (
    rule_id varchar(32) not null,
    campaign_id varchar(32),
    scope_type varchar(64),
    scope_value varchar(64),
    auto_approve int,
    note varchar(200),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_ai_review_rule 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_ai_review_rule add column if not exists rule_id varchar(32) not null;
alter table public.t_ai_review_rule add column if not exists campaign_id varchar(32);
alter table public.t_ai_review_rule add column if not exists scope_type varchar(64);
alter table public.t_ai_review_rule add column if not exists scope_value varchar(64);
alter table public.t_ai_review_rule add column if not exists auto_approve int;
alter table public.t_ai_review_rule add column if not exists note varchar(200);
alter table public.t_ai_review_rule add column if not exists created_at timestamp;
alter table public.t_ai_review_rule add column if not exists updated_at timestamp;
alter table public.t_ai_review_rule add column if not exists reserve_1 varchar(200);
alter table public.t_ai_review_rule add column if not exists reserve_2 varchar(200);
alter table public.t_ai_review_rule add column if not exists reserve_3 varchar(200);


comment on table public.t_ai_review_rule is 'AI 审核策略规则（战役维度：按内容类别或指定 NPC 关闭人审；默认全部人审，自动通过必须在这里显式配置）';
comment on column public.t_ai_review_rule.rule_id is '规则ID';
comment on column public.t_ai_review_rule.campaign_id is '所属战役（存战役表的 campaign_id）';
comment on column public.t_ai_review_rule.scope_type is '适用范围类型：内容类别 / 指定 NPC（取字典 AI_REVIEW_SCOPE）';
comment on column public.t_ai_review_rule.scope_value is '范围取值：范围类型=内容类别时存 AI_ACTION_TYPE 的码值；=指定 NPC 时存 character_id';
comment on column public.t_ai_review_rule.auto_approve is '是否自动通过（= 关闭该范围的人审）：0 需人审 / 1 自动通过（自动通过也写审计）';
comment on column public.t_ai_review_rule.note is '备注（主持人自由填写，例如关闭审核的理由）';
comment on column public.t_ai_review_rule.created_at is '创建时间';
comment on column public.t_ai_review_rule.updated_at is '最后修改时间';
comment on column public.t_ai_review_rule.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_ai_review_rule.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_ai_review_rule.reserve_3 is '备用字段3（用途待定）';

alter table public.t_ai_review_rule add constraint if not exists pk_t_ai_review_rule primary key (rule_id);

create index if not exists idx_t_ai_review_rule_01 on public.t_ai_review_rule (campaign_id);

create unique index if not exists uq_t_ai_review_rule on public.t_ai_review_rule (campaign_id, scope_type, scope_value);

-- ======== t-attr-value.json ========
create table if not exists public.t_attr_value (
    attr_value_id varchar(32) not null,
    owner_type varchar(64),
    owner_id varchar(32),
    attr_code varchar(64),
    num_value numeric(18,2),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_attr_value 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_attr_value add column if not exists attr_value_id varchar(32) not null;
alter table public.t_attr_value add column if not exists owner_type varchar(64);
alter table public.t_attr_value add column if not exists owner_id varchar(32);
alter table public.t_attr_value add column if not exists attr_code varchar(64);
alter table public.t_attr_value add column if not exists num_value numeric(18,2);
alter table public.t_attr_value add column if not exists status varchar(64);
alter table public.t_attr_value add column if not exists created_at timestamp;
alter table public.t_attr_value add column if not exists updated_at timestamp;
alter table public.t_attr_value add column if not exists reserve_1 varchar(200);
alter table public.t_attr_value add column if not exists reserve_2 varchar(200);
alter table public.t_attr_value add column if not exists reserve_3 varchar(200);


comment on table public.t_attr_value is '属性值（地图与格子的属性 × 数值；规则定稿后加属性只加字典码值，不用迁移表）';
comment on column public.t_attr_value.attr_value_id is '记录ID';
comment on column public.t_attr_value.owner_type is '主体类型：地图 / 地图格子 / 建筑格子 / 落位格子（取字典 ATTR_OWNER_TYPE）';
comment on column public.t_attr_value.owner_id is '主体ID（按 owner_type 指向 T_MAP / T_MAP_CELL / T_BUILDING_CELL / T_MAP_BUILDING_CELL 的主键）';
comment on column public.t_attr_value.attr_code is '属性（取字典 MAP_ATTR，如命中修正 / 伤害修正）';
comment on column public.t_attr_value.num_value is '属性数值（可为负）';
comment on column public.t_attr_value.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）';
comment on column public.t_attr_value.created_at is '创建时间';
comment on column public.t_attr_value.updated_at is '最后修改时间';
comment on column public.t_attr_value.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_attr_value.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_attr_value.reserve_3 is '备用字段3（用途待定）';

alter table public.t_attr_value add constraint if not exists pk_t_attr_value primary key (attr_value_id);

create unique index if not exists uq_t_attr_value on public.t_attr_value (owner_type, owner_id, attr_code);

-- ======== t-bookshelf-scenario.json ========
create table if not exists public.t_bookshelf_scenario (
    bookshelf_scenario_id varchar(32) not null,
    bookshelf_id varchar(32),
    scenario_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_bookshelf_scenario 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_bookshelf_scenario add column if not exists bookshelf_scenario_id varchar(32) not null;
alter table public.t_bookshelf_scenario add column if not exists bookshelf_id varchar(32);
alter table public.t_bookshelf_scenario add column if not exists scenario_id varchar(32);
alter table public.t_bookshelf_scenario add column if not exists status varchar(64);
alter table public.t_bookshelf_scenario add column if not exists created_at timestamp;
alter table public.t_bookshelf_scenario add column if not exists updated_at timestamp;
alter table public.t_bookshelf_scenario add column if not exists reserve_1 varchar(200);
alter table public.t_bookshelf_scenario add column if not exists reserve_2 varchar(200);
alter table public.t_bookshelf_scenario add column if not exists reserve_3 varchar(200);


comment on table public.t_bookshelf_scenario is '书架上的剧本（书架与剧本的多对多关系）';
comment on column public.t_bookshelf_scenario.bookshelf_scenario_id is '记录ID';
comment on column public.t_bookshelf_scenario.bookshelf_id is '所属书架（存书架的 bookshelf_id）';
comment on column public.t_bookshelf_scenario.scenario_id is '剧本（存剧本的 scenario_id）';
comment on column public.t_bookshelf_scenario.status is '状态：上架 / 下架（取字典 SHELF_SCENARIO_STATUS）';
comment on column public.t_bookshelf_scenario.created_at is '上架时间';
comment on column public.t_bookshelf_scenario.updated_at is '最后修改时间';
comment on column public.t_bookshelf_scenario.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_bookshelf_scenario.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_bookshelf_scenario.reserve_3 is '备用字段3（用途待定）';

alter table public.t_bookshelf_scenario add constraint if not exists pk_t_bookshelf_scenario primary key (bookshelf_scenario_id);

create index if not exists idx_t_bookshelf_scenario_01 on public.t_bookshelf_scenario (scenario_id);

create unique index if not exists uq_t_bookshelf_scenario on public.t_bookshelf_scenario (bookshelf_id, scenario_id);

-- ======== t-bookshelf.json ========
create table if not exists public.t_bookshelf (
    bookshelf_id varchar(32) not null,
    shop_id varchar(32),
    bookshelf_name varchar(200),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_bookshelf 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_bookshelf add column if not exists bookshelf_id varchar(32) not null;
alter table public.t_bookshelf add column if not exists shop_id varchar(32);
alter table public.t_bookshelf add column if not exists bookshelf_name varchar(200);
alter table public.t_bookshelf add column if not exists status varchar(64);
alter table public.t_bookshelf add column if not exists created_at timestamp;
alter table public.t_bookshelf add column if not exists updated_at timestamp;
alter table public.t_bookshelf add column if not exists reserve_1 varchar(200);
alter table public.t_bookshelf add column if not exists reserve_2 varchar(200);
alter table public.t_bookshelf add column if not exists reserve_3 varchar(200);


comment on table public.t_bookshelf is '书架（一个店家可以有多个书架）';
comment on column public.t_bookshelf.bookshelf_id is '书架ID';
comment on column public.t_bookshelf.shop_id is '所属店家（存用户表的 user_id，该用户 user_type = SHOP）';
comment on column public.t_bookshelf.bookshelf_name is '书架名，如「本店恐怖本专区」';
comment on column public.t_bookshelf.status is '状态：启用 / 停用（取字典 BOOKSHELF_STATUS）';
comment on column public.t_bookshelf.created_at is '创建时间';
comment on column public.t_bookshelf.updated_at is '最后修改时间';
comment on column public.t_bookshelf.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_bookshelf.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_bookshelf.reserve_3 is '备用字段3（用途待定）';

alter table public.t_bookshelf add constraint if not exists pk_t_bookshelf primary key (bookshelf_id);

create index if not exists idx_t_bookshelf_01 on public.t_bookshelf (shop_id);

-- ======== t-buff-effect.json ========
create table if not exists public.t_buff_effect (
    buff_effect_id varchar(32) not null,
    buff_id varchar(32),
    effect_target varchar(64),
    attr_code varchar(64),
    effect_value int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_buff_effect 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_buff_effect add column if not exists buff_effect_id varchar(32) not null;
alter table public.t_buff_effect add column if not exists buff_id varchar(32);
alter table public.t_buff_effect add column if not exists effect_target varchar(64);
alter table public.t_buff_effect add column if not exists attr_code varchar(64);
alter table public.t_buff_effect add column if not exists effect_value int;
alter table public.t_buff_effect add column if not exists created_at timestamp;
alter table public.t_buff_effect add column if not exists updated_at timestamp;
alter table public.t_buff_effect add column if not exists reserve_1 varchar(200);
alter table public.t_buff_effect add column if not exists reserve_2 varchar(200);
alter table public.t_buff_effect add column if not exists reserve_3 varchar(200);


comment on table public.t_buff_effect is '增减益效果行（一行一种效果；一个增减益可同时改多项；属性能量类即时结算，属性类并入有效属性）';
comment on column public.t_buff_effect.buff_effect_id is '效果行ID';
comment on column public.t_buff_effect.buff_id is '所属增减益（存增减益的 buff_id）';
comment on column public.t_buff_effect.effect_target is '作用目标：生命值 / 精神值 / 体力点 / 心灵点 / 职业点 / 五项属性（取字典 BUFF_EFFECT_TARGET）';
comment on column public.t_buff_effect.attr_code is '属性码（取字典 CHAR_ATTR；只有 effect_target = ATTR 时有值，其余目标必须为空）';
comment on column public.t_buff_effect.effect_value is '效果数值（可为负；不得为 0；|值| ≤ 999；负值即为减益方向，与 buff_category 无关）';
comment on column public.t_buff_effect.created_at is '创建时间';
comment on column public.t_buff_effect.updated_at is '最后修改时间';
comment on column public.t_buff_effect.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_buff_effect.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_buff_effect.reserve_3 is '备用字段3（用途待定）';

alter table public.t_buff_effect add constraint if not exists pk_t_buff_effect primary key (buff_effect_id);

create unique index if not exists uq_t_buff_effect on public.t_buff_effect (buff_id, effect_target, attr_code);

-- ======== t-buff.json ========
create table if not exists public.t_buff (
    buff_id varchar(32) not null,
    creator_id varchar(32),
    buff_name varchar(200),
    buff_desc varchar(2000),
    buff_category varchar(64),
    duration_rounds int,
    effect_desc varchar(2000),
    affect_building int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_buff 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_buff add column if not exists buff_id varchar(32) not null;
alter table public.t_buff add column if not exists creator_id varchar(32);
alter table public.t_buff add column if not exists buff_name varchar(200);
alter table public.t_buff add column if not exists buff_desc varchar(2000);
alter table public.t_buff add column if not exists buff_category varchar(64);
alter table public.t_buff add column if not exists duration_rounds int;
alter table public.t_buff add column if not exists effect_desc varchar(2000);
alter table public.t_buff add column if not exists affect_building int;
alter table public.t_buff add column if not exists status varchar(64);
alter table public.t_buff add column if not exists created_at timestamp;
alter table public.t_buff add column if not exists updated_at timestamp;
alter table public.t_buff add column if not exists reserve_1 varchar(200);
alter table public.t_buff add column if not exists reserve_2 varchar(200);
alter table public.t_buff add column if not exists reserve_3 varchar(200);


comment on table public.t_buff is '增减益定义（增益 / 减益两类；效果行见 T_BUFF_EFFECT；可施加到角色，也可挂靠在地图格上；D93）';
comment on column public.t_buff.buff_id is '增减益ID';
comment on column public.t_buff.creator_id is '创建人（存用户表的 user_id；为空 = 管理员创建、或本列之前的历史增减益，只有管理员能维护；店家只能维护自己创建的增减益）';
comment on column public.t_buff.buff_name is '增减益名称';
comment on column public.t_buff.buff_desc is '增减益描述';
comment on column public.t_buff.buff_category is '类别：增益 / 减益（取字典 BUFF_CATEGORY；纯展示分类，不参与效果计算）';
comment on column public.t_buff.duration_rounds is '默认持续回合（1~99；施加到角色或挂靠到地图格时可覆盖，缺省取本值）';
comment on column public.t_buff.effect_desc is '效果说明（规则相关，先用文本描述）';
comment on column public.t_buff.affect_building is '能否对固定物建筑生效：0 不能 / 1 能（空按 0 读；固定物建筑是角色卡的一种类别，见契约 §132）';
comment on column public.t_buff.status is '状态：启用 / 停用（取字典 ENABLE_STATUS；停用后不能新施加、不能新挂靠，已存在的行照原回合数走完）';
comment on column public.t_buff.created_at is '创建时间';
comment on column public.t_buff.updated_at is '最后修改时间';
comment on column public.t_buff.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_buff.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_buff.reserve_3 is '备用字段3（用途待定）';

alter table public.t_buff add constraint if not exists pk_t_buff primary key (buff_id);

create index if not exists idx_t_buff_01 on public.t_buff (creator_id);

create index if not exists idx_t_buff_02 on public.t_buff (buff_category);

-- ======== t-building-cell.json ========
create table if not exists public.t_building_cell (
    building_cell_id varchar(32) not null,
    building_id varchar(32),
    row_no int,
    col_no int,
    cell_type varchar(64),
    passable int,
    move_cost int,
    effect_desc varchar(2000),
    is_entrance int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_building_cell 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_building_cell add column if not exists building_cell_id varchar(32) not null;
alter table public.t_building_cell add column if not exists building_id varchar(32);
alter table public.t_building_cell add column if not exists row_no int;
alter table public.t_building_cell add column if not exists col_no int;
alter table public.t_building_cell add column if not exists cell_type varchar(64);
alter table public.t_building_cell add column if not exists passable int;
alter table public.t_building_cell add column if not exists move_cost int;
alter table public.t_building_cell add column if not exists effect_desc varchar(2000);
alter table public.t_building_cell add column if not exists is_entrance int;
alter table public.t_building_cell add column if not exists status varchar(64);
alter table public.t_building_cell add column if not exists created_at timestamp;
alter table public.t_building_cell add column if not exists updated_at timestamp;
alter table public.t_building_cell add column if not exists reserve_1 varchar(200);
alter table public.t_building_cell add column if not exists reserve_2 varchar(200);
alter table public.t_building_cell add column if not exists reserve_3 varchar(200);


comment on table public.t_building_cell is '建筑格子（建筑的形状定义：相对建筑左上角的坐标；落位时逐格复制到地图上）';
comment on column public.t_building_cell.building_cell_id is '格子ID';
comment on column public.t_building_cell.building_id is '所属建筑（存建筑的 building_id）';
comment on column public.t_building_cell.row_no is '局部行号（相对建筑左上角，从 0 起）';
comment on column public.t_building_cell.col_no is '局部列号（相对建筑左上角，从 0 起）';
comment on column public.t_building_cell.cell_type is '格子类型（取字典 MAP_CELL_TYPE）';
comment on column public.t_building_cell.passable is '是否可以到达：0 不可到达 / 1 可通行';
comment on column public.t_building_cell.move_cost is '进入这一格消耗的体力点（不可到达的格子该值无意义）';
comment on column public.t_building_cell.effect_desc is '这一格的属性对战斗的影响（规则相关，先用文本描述）';
comment on column public.t_building_cell.is_entrance is '是否出入口：0 不是 / 1 是（建筑至少要有一个格子是出入口）';
comment on column public.t_building_cell.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）';
comment on column public.t_building_cell.created_at is '创建时间';
comment on column public.t_building_cell.updated_at is '最后修改时间';
comment on column public.t_building_cell.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_building_cell.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_building_cell.reserve_3 is '备用字段3（用途待定）';

alter table public.t_building_cell add constraint if not exists pk_t_building_cell primary key (building_cell_id);

create unique index if not exists uq_t_building_cell_coord on public.t_building_cell (building_id, row_no, col_no);

-- ======== t-building-share.json ========
create table if not exists public.t_building_share (
    share_id varchar(32) not null,
    building_id varchar(32),
    from_user_id varchar(32),
    to_user_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_building_share 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_building_share add column if not exists share_id varchar(32) not null;
alter table public.t_building_share add column if not exists building_id varchar(32);
alter table public.t_building_share add column if not exists from_user_id varchar(32);
alter table public.t_building_share add column if not exists to_user_id varchar(32);
alter table public.t_building_share add column if not exists status varchar(64);
alter table public.t_building_share add column if not exists created_at timestamp;
alter table public.t_building_share add column if not exists updated_at timestamp;
alter table public.t_building_share add column if not exists reserve_1 varchar(200);
alter table public.t_building_share add column if not exists reserve_2 varchar(200);
alter table public.t_building_share add column if not exists reserve_3 varchar(200);


comment on table public.t_building_share is '建筑授权（建筑所有者允许别的店家复制自己的建筑）';
comment on column public.t_building_share.share_id is '授权记录ID';
comment on column public.t_building_share.building_id is '被授权的建筑（存建筑的 building_id）';
comment on column public.t_building_share.from_user_id is '授权者（存用户表的 user_id，必须是建筑所有者）';
comment on column public.t_building_share.to_user_id is '被授权者（存用户表的 user_id；拿到后可复制一份归自己）';
comment on column public.t_building_share.status is '状态：有效 / 已撤回（取字典 SHARE_STATUS）';
comment on column public.t_building_share.created_at is '创建时间';
comment on column public.t_building_share.updated_at is '最后修改时间';
comment on column public.t_building_share.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_building_share.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_building_share.reserve_3 is '备用字段3（用途待定）';

alter table public.t_building_share add constraint if not exists pk_t_building_share primary key (share_id);

create index if not exists idx_t_building_share_01 on public.t_building_share (to_user_id);

create unique index if not exists uq_t_building_share on public.t_building_share (building_id, to_user_id);

-- ======== t-building.json ========
create table if not exists public.t_building (
    building_id varchar(32) not null,
    owner_id varchar(32),
    building_name varchar(200),
    building_desc varchar(2000),
    destructible int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_building 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_building add column if not exists building_id varchar(32) not null;
alter table public.t_building add column if not exists owner_id varchar(32);
alter table public.t_building add column if not exists building_name varchar(200);
alter table public.t_building add column if not exists building_desc varchar(2000);
alter table public.t_building add column if not exists destructible int;
alter table public.t_building add column if not exists status varchar(64);
alter table public.t_building add column if not exists created_at timestamp;
alter table public.t_building add column if not exists updated_at timestamp;
alter table public.t_building add column if not exists reserve_1 varchar(200);
alter table public.t_building add column if not exists reserve_2 varchar(200);
alter table public.t_building add column if not exists reserve_3 varchar(200);


comment on table public.t_building is '建筑（店家创建的可复用建筑；由若干格子构成，可跨地图复用）';
comment on column public.t_building.building_id is '建筑ID';
comment on column public.t_building.owner_id is '所有者（存用户表的 user_id，该用户 user_type = SHOP 或 ADMIN）';
comment on column public.t_building.building_name is '建筑名';
comment on column public.t_building.building_desc is '建筑说明';
comment on column public.t_building.destructible is '是否可被摧毁：0 不可摧毁 / 1 可摧毁';
comment on column public.t_building.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）';
comment on column public.t_building.created_at is '创建时间';
comment on column public.t_building.updated_at is '最后修改时间';
comment on column public.t_building.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_building.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_building.reserve_3 is '备用字段3（用途待定）';

alter table public.t_building add constraint if not exists pk_t_building primary key (building_id);

create index if not exists idx_t_building_01 on public.t_building (owner_id);

-- ======== t-campaign-action.json ========
create table if not exists public.t_campaign_action (
    action_id varchar(32) not null,
    campaign_id varchar(32),
    round_no int,
    action_type varchar(64),
    actor_campaign_character_id varchar(32),
    target_campaign_character_id varchar(32),
    from_row_no int,
    from_col_no int,
    to_row_no int,
    to_col_no int,
    stamina_cost int,
    skill_id varchar(32),
    item_id varchar(32),
    hit_value int,
    hit_roll int,
    is_hit int,
    damage_value int,
    health_before int,
    health_after int,
    say_text varchar(500),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_action 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_action add column if not exists action_id varchar(32) not null;
alter table public.t_campaign_action add column if not exists campaign_id varchar(32);
alter table public.t_campaign_action add column if not exists round_no int;
alter table public.t_campaign_action add column if not exists action_type varchar(64);
alter table public.t_campaign_action add column if not exists actor_campaign_character_id varchar(32);
alter table public.t_campaign_action add column if not exists target_campaign_character_id varchar(32);
alter table public.t_campaign_action add column if not exists from_row_no int;
alter table public.t_campaign_action add column if not exists from_col_no int;
alter table public.t_campaign_action add column if not exists to_row_no int;
alter table public.t_campaign_action add column if not exists to_col_no int;
alter table public.t_campaign_action add column if not exists stamina_cost int;
alter table public.t_campaign_action add column if not exists skill_id varchar(32);
alter table public.t_campaign_action add column if not exists item_id varchar(32);
alter table public.t_campaign_action add column if not exists hit_value int;
alter table public.t_campaign_action add column if not exists hit_roll int;
alter table public.t_campaign_action add column if not exists is_hit int;
alter table public.t_campaign_action add column if not exists damage_value int;
alter table public.t_campaign_action add column if not exists health_before int;
alter table public.t_campaign_action add column if not exists health_after int;
alter table public.t_campaign_action add column if not exists say_text varchar(500);
alter table public.t_campaign_action add column if not exists created_at timestamp;
alter table public.t_campaign_action add column if not exists updated_at timestamp;
alter table public.t_campaign_action add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_action add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_action add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_action is '战役行动记录（战役层回合里每一次行动的结果：移动 / 命中检定 / 伤害与骰值 / 对话，供重放与审计）';
comment on column public.t_campaign_action.action_id is '行动记录ID';
comment on column public.t_campaign_action.campaign_id is '所属战役（存战役的 campaign_id；回合的归属，必填）';
comment on column public.t_campaign_action.round_no is '第几回合（从 1 起，与行动发生时战役的回合号一致；契约 §57.3 起回合号是战役层的）';
comment on column public.t_campaign_action.action_type is '行动类型：移动 / 技能伤害 / 武器伤害 / 使用物品 / 施放技能 / 对话 / 结束回合（取字典 CAMPAIGN_ACTION_TYPE）';
comment on column public.t_campaign_action.actor_campaign_character_id is '行动者（存战役角色卡的 campaign_character_id；不再存参战者 ID——无战斗时也可能有行动）';
comment on column public.t_campaign_action.target_campaign_character_id is '目标（存战役角色卡的 campaign_character_id；移动与无目标行动留空）';
comment on column public.t_campaign_action.from_row_no is '移动起点行号（非移动行动留空）';
comment on column public.t_campaign_action.from_col_no is '移动起点列号（非移动行动留空）';
comment on column public.t_campaign_action.to_row_no is '移动终点行号（非移动行动留空）';
comment on column public.t_campaign_action.to_col_no is '移动终点列号（非移动行动留空）';
comment on column public.t_campaign_action.stamina_cost is '本次移动消耗的体力点（= 最短路径上逐格 move_cost 之和；非移动行动留空；契约 §59）';
comment on column public.t_campaign_action.skill_id is '使用的技能（存技能表的 skill_id；技能伤害 / 施放技能行动填写，其余留空）';
comment on column public.t_campaign_action.item_id is '使用的物品（存物品表的 item_id；使用物品行动、以及武器伤害行动所选武器填写，其余留空）';
comment on column public.t_campaign_action.hit_value is '命中值（10 + 敏捷修正 + 力量修正 + 魅力修正 − 目标敏捷修正，再加格子加成；非攻击行动留空）';
comment on column public.t_campaign_action.hit_roll is '命中骰值（用战役层 T_CAMPAIGN.random_seed 掷出并写入，重放时逐值对齐；非攻击行动留空）';
comment on column public.t_campaign_action.is_hit is '是否命中：0 未命中 / 1 命中（非攻击行动留空）';
comment on column public.t_campaign_action.damage_value is '伤害值（技能伤害 = 技能基础伤害 + 各修正 − 目标各减免；武器伤害 = 武器 weapon_damage + 各修正 − 目标各减免；未命中或非攻击行动留空）';
comment on column public.t_campaign_action.health_before is '目标受击前的生命值（非攻击行动留空）';
comment on column public.t_campaign_action.health_after is '目标受击后的生命值（归零即把该角色在本战役置为「不可战斗」；非攻击行动留空）';
comment on column public.t_campaign_action.say_text is '对话内容（仅「对话」行动填写；trim 后 1~100 字，其余行动留空；每角色每战役回合最多一条对话，批次 147）';
comment on column public.t_campaign_action.created_at is '行动发生时间';
comment on column public.t_campaign_action.updated_at is '最后修改时间';
comment on column public.t_campaign_action.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_action.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_action.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_action add constraint if not exists pk_t_campaign_action primary key (action_id);

create index if not exists idx_t_campaign_action_01 on public.t_campaign_action (campaign_id, round_no);

create index if not exists idx_t_campaign_action_02 on public.t_campaign_action (actor_campaign_character_id);

-- ======== t-campaign-buff.json ========
create table if not exists public.t_campaign_buff (
    campaign_buff_id varchar(32) not null,
    campaign_id varchar(32),
    target_type varchar(64),
    target_id varchar(32),
    buff_id varchar(32),
    remaining_rounds int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_buff 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_buff add column if not exists campaign_buff_id varchar(32) not null;
alter table public.t_campaign_buff add column if not exists campaign_id varchar(32);
alter table public.t_campaign_buff add column if not exists target_type varchar(64);
alter table public.t_campaign_buff add column if not exists target_id varchar(32);
alter table public.t_campaign_buff add column if not exists buff_id varchar(32);
alter table public.t_campaign_buff add column if not exists remaining_rounds int;
alter table public.t_campaign_buff add column if not exists created_at timestamp;
alter table public.t_campaign_buff add column if not exists updated_at timestamp;
alter table public.t_campaign_buff add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_buff add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_buff add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_buff is '战役增减益实例（按战役隔离：地图格挂靠物化出来的副本与施加到角色身上的增减益都落这里；战役回合推进时剩余回合 −1，为 0 即删除行）';
comment on column public.t_campaign_buff.campaign_buff_id is '战役增减益行ID';
comment on column public.t_campaign_buff.campaign_id is '所属战役（存战役的 campaign_id；增减益实例按战役隔离）';
comment on column public.t_campaign_buff.target_type is '挂靠目标类型：地图格 / 角色（取字典 CAMPAIGN_BUFF_TARGET）';
comment on column public.t_campaign_buff.target_id is '目标ID（按 target_type 指向 T_MAP_CELL.map_cell_id 或 T_CAMPAIGN_CHARACTER.campaign_character_id）';
comment on column public.t_campaign_buff.buff_id is '增减益定义（存增减益定义的 buff_id）';
comment on column public.t_campaign_buff.remaining_rounds is '剩余回合（每个战役回合 −1；为 0 即删除本行；-1 = 无限回合，永不递减、永不删除（被动技能作用于自身的增减益）；挂到角色时重复施加 = 刷新本列而不是新增行）';
comment on column public.t_campaign_buff.created_at is '创建时间';
comment on column public.t_campaign_buff.updated_at is '最后修改时间';
comment on column public.t_campaign_buff.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_buff.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_buff.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_buff add constraint if not exists pk_t_campaign_buff primary key (campaign_buff_id);

create unique index if not exists uq_t_campaign_buff on public.t_campaign_buff (campaign_id, target_type, target_id, buff_id);

create index if not exists idx_t_campaign_buff_02 on public.t_campaign_buff (campaign_id);

create index if not exists idx_t_campaign_buff_03 on public.t_campaign_buff (target_type, target_id);

-- ======== t-campaign-building-snapshot.json ========
create table if not exists public.t_campaign_building_snapshot (
    campaign_building_snapshot_id varchar(32) not null,
    campaign_id varchar(32),
    map_snapshot_id varchar(32),
    source_map_building_id varchar(32),
    building_id varchar(32),
    building_name varchar(200),
    building_desc varchar(2000),
    destructible int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_building_snapshot 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_building_snapshot add column if not exists campaign_building_snapshot_id varchar(32) not null;
alter table public.t_campaign_building_snapshot add column if not exists campaign_id varchar(32);
alter table public.t_campaign_building_snapshot add column if not exists map_snapshot_id varchar(32);
alter table public.t_campaign_building_snapshot add column if not exists source_map_building_id varchar(32);
alter table public.t_campaign_building_snapshot add column if not exists building_id varchar(32);
alter table public.t_campaign_building_snapshot add column if not exists building_name varchar(200);
alter table public.t_campaign_building_snapshot add column if not exists building_desc varchar(2000);
alter table public.t_campaign_building_snapshot add column if not exists destructible int;
alter table public.t_campaign_building_snapshot add column if not exists status varchar(64);
alter table public.t_campaign_building_snapshot add column if not exists created_at timestamp;
alter table public.t_campaign_building_snapshot add column if not exists updated_at timestamp;
alter table public.t_campaign_building_snapshot add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_building_snapshot add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_building_snapshot add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_building_snapshot is '战役建筑镜像（建战役时随地图镜像复制该图生效落位对应的建筑定义；之后实际建筑怎么删改都不影响本战役，形状与落位见地图格快照，契约 §149）';
comment on column public.t_campaign_building_snapshot.campaign_building_snapshot_id is '战役建筑快照ID';
comment on column public.t_campaign_building_snapshot.campaign_id is '所属战役（存战役的 campaign_id；镜像行按战役隔离）';
comment on column public.t_campaign_building_snapshot.map_snapshot_id is '所属地图快照（存地图快照的 map_snapshot_id）';
comment on column public.t_campaign_building_snapshot.source_map_building_id is '来源落位（存落位的 map_building_id；只作溯源，运行时读本表不回查实际落位）';
comment on column public.t_campaign_building_snapshot.building_id is '来源建筑（存建筑的 building_id；只作溯源）';
comment on column public.t_campaign_building_snapshot.building_name is '镜像时的建筑名';
comment on column public.t_campaign_building_snapshot.building_desc is '镜像时的建筑说明';
comment on column public.t_campaign_building_snapshot.destructible is '镜像时是否可被摧毁：0 不可摧毁 / 1 可摧毁';
comment on column public.t_campaign_building_snapshot.status is '镜像行状态：启用 / 停用（取字典 ENABLE_STATUS；停用 = 本战役不再使用这栋镜像建筑，行保留不物理删除）';
comment on column public.t_campaign_building_snapshot.created_at is '镜像时间';
comment on column public.t_campaign_building_snapshot.updated_at is '最后修改时间';
comment on column public.t_campaign_building_snapshot.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_building_snapshot.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_building_snapshot.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_building_snapshot add constraint if not exists pk_t_campaign_building_snapshot primary key (campaign_building_snapshot_id);

create unique index if not exists uq_t_campaign_building_snapshot on public.t_campaign_building_snapshot (campaign_id, source_map_building_id);

create index if not exists idx_t_campaign_building_snapshot_02 on public.t_campaign_building_snapshot (map_snapshot_id);

create index if not exists idx_t_campaign_building_snapshot_03 on public.t_campaign_building_snapshot (building_id);

-- ======== t-campaign-character-event.json ========
create table if not exists public.t_campaign_character_event (
    campaign_event_id varchar(32) not null,
    campaign_id varchar(32),
    round_no int,
    action_id varchar(32),
    action_type varchar(64),
    character_role varchar(64),
    campaign_character_id varchar(32),
    counterpart_campaign_character_id varchar(32),
    health_before int,
    health_after int,
    effect_text varchar(500),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_character_event 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_character_event add column if not exists campaign_event_id varchar(32) not null;
alter table public.t_campaign_character_event add column if not exists campaign_id varchar(32);
alter table public.t_campaign_character_event add column if not exists round_no int;
alter table public.t_campaign_character_event add column if not exists action_id varchar(32);
alter table public.t_campaign_character_event add column if not exists action_type varchar(64);
alter table public.t_campaign_character_event add column if not exists character_role varchar(64);
alter table public.t_campaign_character_event add column if not exists campaign_character_id varchar(32);
alter table public.t_campaign_character_event add column if not exists counterpart_campaign_character_id varchar(32);
alter table public.t_campaign_character_event add column if not exists health_before int;
alter table public.t_campaign_character_event add column if not exists health_after int;
alter table public.t_campaign_character_event add column if not exists effect_text varchar(500);
alter table public.t_campaign_character_event add column if not exists created_at timestamp;
alter table public.t_campaign_character_event add column if not exists updated_at timestamp;
alter table public.t_campaign_character_event add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_character_event add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_character_event add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_character_event is '战役角色事件（角色 × 一次行动 × 角色在其中的身份：发起者或被波及者；记录角色在第几回合做了什么、被什么波及、生命值怎么变，供按角色回溯）';
comment on column public.t_campaign_character_event.campaign_event_id is '角色事件ID';
comment on column public.t_campaign_character_event.campaign_id is '所属战役（存战役的 campaign_id；事件按战役隔离）';
comment on column public.t_campaign_character_event.round_no is '第几回合（与行动发生时战役的回合号一致）';
comment on column public.t_campaign_character_event.action_id is '对应的行动记录（存 T_CAMPAIGN_ACTION 的 action_id）';
comment on column public.t_campaign_character_event.action_type is '行动类型（冗余自行动记录，取字典 CAMPAIGN_ACTION_TYPE）';
comment on column public.t_campaign_character_event.character_role is '角色在本次行动中的身份：发起者 / 被波及者（取字典 CAMPAIGN_EVENT_ROLE）';
comment on column public.t_campaign_character_event.campaign_character_id is '事件归属的角色（存战役角色卡的 campaign_character_id）';
comment on column public.t_campaign_character_event.counterpart_campaign_character_id is '对端角色（发起者事件填被作用的目标；被波及事件填行动者；没有对端时留空）';
comment on column public.t_campaign_character_event.health_before is '该角色在本次行动前的生命值（被波及事件填；发起者事件留空）';
comment on column public.t_campaign_character_event.health_after is '该角色在本次行动后的生命值（被波及事件填；发起者事件留空）';
comment on column public.t_campaign_character_event.effect_text is '影响说明（规则相关，先用文本描述：如 受到 5 点伤害（生命 12 → 7））';
comment on column public.t_campaign_character_event.created_at is '创建时间';
comment on column public.t_campaign_character_event.updated_at is '最后修改时间';
comment on column public.t_campaign_character_event.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_character_event.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_character_event.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_character_event add constraint if not exists pk_t_campaign_character_event primary key (campaign_event_id);

create unique index if not exists uq_t_campaign_character_event on public.t_campaign_character_event (action_id, character_role, campaign_character_id);

create index if not exists idx_t_campaign_character_event_02 on public.t_campaign_character_event (campaign_id, campaign_character_id);

create index if not exists idx_t_campaign_character_event_03 on public.t_campaign_character_event (campaign_id, round_no);

-- ======== t-campaign-character-item-snapshot.json ========
create table if not exists public.t_campaign_character_item_snapshot (
    campaign_character_item_snapshot_id varchar(32) not null,
    campaign_character_id varchar(32),
    source_character_item_id varchar(32),
    item_id varchar(32),
    equip_slot varchar(64),
    quantity int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_character_item_snapshot 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_character_item_snapshot add column if not exists campaign_character_item_snapshot_id varchar(32) not null;
alter table public.t_campaign_character_item_snapshot add column if not exists campaign_character_id varchar(32);
alter table public.t_campaign_character_item_snapshot add column if not exists source_character_item_id varchar(32);
alter table public.t_campaign_character_item_snapshot add column if not exists item_id varchar(32);
alter table public.t_campaign_character_item_snapshot add column if not exists equip_slot varchar(64);
alter table public.t_campaign_character_item_snapshot add column if not exists quantity int;
alter table public.t_campaign_character_item_snapshot add column if not exists status varchar(64);
alter table public.t_campaign_character_item_snapshot add column if not exists created_at timestamp;
alter table public.t_campaign_character_item_snapshot add column if not exists updated_at timestamp;
alter table public.t_campaign_character_item_snapshot add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_character_item_snapshot add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_character_item_snapshot add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_character_item_snapshot is '战役角色物品副本（D161：拉卡时镜像 NPC 的 T_CHARACTER_ITEM 持有中行；战役内使用 / 技能消耗写副本，实际卡不动）';
comment on column public.t_campaign_character_item_snapshot.campaign_character_item_snapshot_id is '战役角色物品副本行ID';
comment on column public.t_campaign_character_item_snapshot.campaign_character_id is '所属战役角色卡（存战役角色卡的 campaign_character_id）';
comment on column public.t_campaign_character_item_snapshot.source_character_item_id is '来源持有行（存 T_CHARACTER_ITEM.character_item_id；镜像幂等与回溯用）';
comment on column public.t_campaign_character_item_snapshot.item_id is '物品定义（存 T_ITEM.item_id）';
comment on column public.t_campaign_character_item_snapshot.equip_slot is '装备位置（取字典 EQUIP_SLOT；散放在背包里留空）';
comment on column public.t_campaign_character_item_snapshot.quantity is '数量（可堆叠物品用）';
comment on column public.t_campaign_character_item_snapshot.status is '状态（取字典 HOLD_STATUS：持有中 / 已移除）';
comment on column public.t_campaign_character_item_snapshot.created_at is '创建时间';
comment on column public.t_campaign_character_item_snapshot.updated_at is '最后修改时间';
comment on column public.t_campaign_character_item_snapshot.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_character_item_snapshot.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_character_item_snapshot.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_character_item_snapshot add constraint if not exists pk_t_campaign_character_item_snapshot primary key (campaign_character_item_snapshot_id);

create unique index if not exists uq_t_campaign_character_item_snapshot on public.t_campaign_character_item_snapshot (campaign_character_id, source_character_item_id);

create index if not exists idx_t_campaign_character_item_snapshot_02 on public.t_campaign_character_item_snapshot (item_id);

-- ======== t-campaign-character-skill-snapshot.json ========
create table if not exists public.t_campaign_character_skill_snapshot (
    campaign_character_skill_snapshot_id varchar(32) not null,
    campaign_character_id varchar(32),
    source_character_skill_id varchar(32),
    skill_id varchar(32),
    source_type varchar(64),
    source_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_character_skill_snapshot 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_character_skill_snapshot add column if not exists campaign_character_skill_snapshot_id varchar(32) not null;
alter table public.t_campaign_character_skill_snapshot add column if not exists campaign_character_id varchar(32);
alter table public.t_campaign_character_skill_snapshot add column if not exists source_character_skill_id varchar(32);
alter table public.t_campaign_character_skill_snapshot add column if not exists skill_id varchar(32);
alter table public.t_campaign_character_skill_snapshot add column if not exists source_type varchar(64);
alter table public.t_campaign_character_skill_snapshot add column if not exists source_id varchar(32);
alter table public.t_campaign_character_skill_snapshot add column if not exists status varchar(64);
alter table public.t_campaign_character_skill_snapshot add column if not exists created_at timestamp;
alter table public.t_campaign_character_skill_snapshot add column if not exists updated_at timestamp;
alter table public.t_campaign_character_skill_snapshot add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_character_skill_snapshot add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_character_skill_snapshot add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_character_skill_snapshot is '战役角色技能副本（D161：拉卡时镜像 NPC 的 T_CHARACTER_SKILL 生效行；镜像后实际卡变化不进战役，战役内技能只读、不可调整）';
comment on column public.t_campaign_character_skill_snapshot.campaign_character_skill_snapshot_id is '战役角色技能副本行ID';
comment on column public.t_campaign_character_skill_snapshot.campaign_character_id is '所属战役角色卡（存战役角色卡的 campaign_character_id）';
comment on column public.t_campaign_character_skill_snapshot.source_character_skill_id is '来源持有行（存 T_CHARACTER_SKILL.character_skill_id；镜像幂等与回溯用）';
comment on column public.t_campaign_character_skill_snapshot.skill_id is '技能定义（存 T_SKILL.skill_id）';
comment on column public.t_campaign_character_skill_snapshot.source_type is '来源类型（取字典 ABILITY_SOURCE：职业自带 / 手动授予）';
comment on column public.t_campaign_character_skill_snapshot.source_id is '来源主键（职业 / 授予记录 ID；手动授予为空）';
comment on column public.t_campaign_character_skill_snapshot.status is '状态（取字典 SKILL_HOLD_STATUS：已装配 / 已解除）';
comment on column public.t_campaign_character_skill_snapshot.created_at is '创建时间';
comment on column public.t_campaign_character_skill_snapshot.updated_at is '最后修改时间';
comment on column public.t_campaign_character_skill_snapshot.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_character_skill_snapshot.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_character_skill_snapshot.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_character_skill_snapshot add constraint if not exists pk_t_campaign_character_skill_snapshot primary key (campaign_character_skill_snapshot_id);

create unique index if not exists uq_t_campaign_character_skill_snapshot on public.t_campaign_character_skill_snapshot (campaign_character_id, source_character_skill_id);

create index if not exists idx_t_campaign_character_skill_snapshot_02 on public.t_campaign_character_skill_snapshot (skill_id);

-- ======== t-campaign-character-snapshot.json ========
create table if not exists public.t_campaign_character_snapshot (
    snapshot_id varchar(32) not null,
    campaign_id varchar(32),
    campaign_character_id varchar(32),
    source_character_id varchar(32),
    character_name varchar(200),
    race_id varchar(32),
    gender varchar(64),
    level int,
    exp int,
    profession_id varchar(32),
    profession_level int,
    profession_exp int,
    health int,
    max_health int,
    spirit int,
    max_spirit int,
    mind int,
    profession_point int,
    stamina int,
    max_stamina int,
    action_point int,
    strength int,
    constitution int,
    spirit_attr int,
    agility int,
    charm int,
    attr_point int,
    background varchar(2000),
    portrait_url varchar(500),
    portrait_low_url varchar(500),
    portrait_dead_url varchar(500),
    vision_range int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_character_snapshot 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_character_snapshot add column if not exists snapshot_id varchar(32) not null;
alter table public.t_campaign_character_snapshot add column if not exists campaign_id varchar(32);
alter table public.t_campaign_character_snapshot add column if not exists campaign_character_id varchar(32);
alter table public.t_campaign_character_snapshot add column if not exists source_character_id varchar(32);
alter table public.t_campaign_character_snapshot add column if not exists character_name varchar(200);
alter table public.t_campaign_character_snapshot add column if not exists race_id varchar(32);
alter table public.t_campaign_character_snapshot add column if not exists gender varchar(64);
alter table public.t_campaign_character_snapshot add column if not exists level int;
alter table public.t_campaign_character_snapshot add column if not exists exp int;
alter table public.t_campaign_character_snapshot add column if not exists profession_id varchar(32);
alter table public.t_campaign_character_snapshot add column if not exists profession_level int;
alter table public.t_campaign_character_snapshot add column if not exists profession_exp int;
alter table public.t_campaign_character_snapshot add column if not exists health int;
alter table public.t_campaign_character_snapshot add column if not exists max_health int;
alter table public.t_campaign_character_snapshot add column if not exists spirit int;
alter table public.t_campaign_character_snapshot add column if not exists max_spirit int;
alter table public.t_campaign_character_snapshot add column if not exists mind int;
alter table public.t_campaign_character_snapshot add column if not exists profession_point int;
alter table public.t_campaign_character_snapshot add column if not exists stamina int;
alter table public.t_campaign_character_snapshot add column if not exists max_stamina int;
alter table public.t_campaign_character_snapshot add column if not exists action_point int;
alter table public.t_campaign_character_snapshot add column if not exists strength int;
alter table public.t_campaign_character_snapshot add column if not exists constitution int;
alter table public.t_campaign_character_snapshot add column if not exists spirit_attr int;
alter table public.t_campaign_character_snapshot add column if not exists agility int;
alter table public.t_campaign_character_snapshot add column if not exists charm int;
alter table public.t_campaign_character_snapshot add column if not exists attr_point int;
alter table public.t_campaign_character_snapshot add column if not exists background varchar(2000);
alter table public.t_campaign_character_snapshot add column if not exists portrait_url varchar(500);
alter table public.t_campaign_character_snapshot add column if not exists portrait_low_url varchar(500);
alter table public.t_campaign_character_snapshot add column if not exists portrait_dead_url varchar(500);
alter table public.t_campaign_character_snapshot add column if not exists vision_range int;
alter table public.t_campaign_character_snapshot add column if not exists status varchar(64);
alter table public.t_campaign_character_snapshot add column if not exists created_at timestamp;
alter table public.t_campaign_character_snapshot add column if not exists updated_at timestamp;
alter table public.t_campaign_character_snapshot add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_character_snapshot add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_character_snapshot add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_character_snapshot is '战役 NPC 卡镜像（拉卡进战役时从实际 NPC 卡复制一份数值；之后战斗只写副本、实际卡只写实际，两边互不影响，D95）';
comment on column public.t_campaign_character_snapshot.snapshot_id is '快照行ID';
comment on column public.t_campaign_character_snapshot.campaign_id is '所属战役（存战役的 campaign_id；镜像行按战役隔离）';
comment on column public.t_campaign_character_snapshot.campaign_character_id is '战役角色（存战役角色卡的 campaign_character_id；本战役内唯一，一个战役角色最多一份镜像）';
comment on column public.t_campaign_character_snapshot.source_character_id is '来源角色卡（存角色卡的 character_id；只作溯源，运行时读本表不回查实际卡）';
comment on column public.t_campaign_character_snapshot.character_name is '镜像时的角色名（姓名）';
comment on column public.t_campaign_character_snapshot.race_id is '镜像时的种族（存种族表的 race_id）';
comment on column public.t_campaign_character_snapshot.gender is '镜像时的性别（取字典 GENDER）';
comment on column public.t_campaign_character_snapshot.level is '镜像时的等级';
comment on column public.t_campaign_character_snapshot.exp is '镜像时的现有经验值';
comment on column public.t_campaign_character_snapshot.profession_id is '镜像时的职业（存职业表的 profession_id）';
comment on column public.t_campaign_character_snapshot.profession_level is '镜像时的职业等级';
comment on column public.t_campaign_character_snapshot.profession_exp is '镜像时的职业现有经验值';
comment on column public.t_campaign_character_snapshot.health is '镜像时的当前生命值（上限见 max_health；副本侧战斗从这里扣）';
comment on column public.t_campaign_character_snapshot.max_health is '镜像时的生命值上限';
comment on column public.t_campaign_character_snapshot.spirit is '镜像时的当前精神值（与「精神属性 spirit_attr」是两回事；上限见 max_spirit）';
comment on column public.t_campaign_character_snapshot.max_spirit is '镜像时的精神值上限';
comment on column public.t_campaign_character_snapshot.mind is '镜像时的心灵点';
comment on column public.t_campaign_character_snapshot.profession_point is '镜像时的职业点';
comment on column public.t_campaign_character_snapshot.stamina is '镜像时的当前体力点（上限见 max_stamina）';
comment on column public.t_campaign_character_snapshot.max_stamina is '镜像时的体力点上限';
comment on column public.t_campaign_character_snapshot.action_point is '镜像 / 战役内当前行动点（上限同公式，推导不建列；每战役回合推进时回满；空按上限读）';
comment on column public.t_campaign_character_snapshot.strength is '镜像时的力量属性';
comment on column public.t_campaign_character_snapshot.constitution is '镜像时的体质属性';
comment on column public.t_campaign_character_snapshot.spirit_attr is '精神属性（副本；与当前精神值 spirit_point 是两回事）';
comment on column public.t_campaign_character_snapshot.agility is '镜像时的敏捷属性';
comment on column public.t_campaign_character_snapshot.charm is '镜像时的魅力属性';
comment on column public.t_campaign_character_snapshot.attr_point is '镜像 / 战役内升级获得的未分配属性点（空按 0 读）';
comment on column public.t_campaign_character_snapshot.background is '镜像时的角色介绍';
comment on column public.t_campaign_character_snapshot.portrait_url is '镜像时的立绘图片地址';
comment on column public.t_campaign_character_snapshot.portrait_low_url is '镜像时的残血立绘图片地址（生命值低于上限 20% 时使用；空 = 用默认残血立绘）';
comment on column public.t_campaign_character_snapshot.portrait_dead_url is '镜像时的死亡立绘图片地址（生命值归零时使用；空 = 用默认死亡立绘）';
comment on column public.t_campaign_character_snapshot.vision_range is '镜像时的视野距离（战役桌面中能获得最远多少邻格的视野；空按 5，NPC 与固定物建筑在战役内读本列，D167）';
comment on column public.t_campaign_character_snapshot.status is '镜像行状态：启用 / 停用（取字典 ENABLE_STATUS；停用 = 本战役不再使用这份镜像，行保留不物理删除）';
comment on column public.t_campaign_character_snapshot.created_at is '镜像时间';
comment on column public.t_campaign_character_snapshot.updated_at is '最后修改时间';
comment on column public.t_campaign_character_snapshot.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_character_snapshot.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_character_snapshot.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_character_snapshot add constraint if not exists pk_t_campaign_character_snapshot primary key (snapshot_id);

create unique index if not exists uq_t_campaign_character_snapshot on public.t_campaign_character_snapshot (campaign_id, source_character_id);

create unique index if not exists idx_t_campaign_character_snapshot_02 on public.t_campaign_character_snapshot (campaign_character_id);

-- ======== t-campaign-character-state-snapshot.json ========
create table if not exists public.t_campaign_character_state_snapshot (
    campaign_character_state_snapshot_id varchar(32) not null,
    campaign_character_id varchar(32),
    source_state_id varchar(32),
    attr_code varchar(64),
    modifier_value int,
    source_type varchar(64),
    source_id varchar(32),
    remaining_rounds int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_character_state_snapshot 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_character_state_snapshot add column if not exists campaign_character_state_snapshot_id varchar(32) not null;
alter table public.t_campaign_character_state_snapshot add column if not exists campaign_character_id varchar(32);
alter table public.t_campaign_character_state_snapshot add column if not exists source_state_id varchar(32);
alter table public.t_campaign_character_state_snapshot add column if not exists attr_code varchar(64);
alter table public.t_campaign_character_state_snapshot add column if not exists modifier_value int;
alter table public.t_campaign_character_state_snapshot add column if not exists source_type varchar(64);
alter table public.t_campaign_character_state_snapshot add column if not exists source_id varchar(32);
alter table public.t_campaign_character_state_snapshot add column if not exists remaining_rounds int;
alter table public.t_campaign_character_state_snapshot add column if not exists status varchar(64);
alter table public.t_campaign_character_state_snapshot add column if not exists created_at timestamp;
alter table public.t_campaign_character_state_snapshot add column if not exists updated_at timestamp;
alter table public.t_campaign_character_state_snapshot add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_character_state_snapshot add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_character_state_snapshot add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_character_state_snapshot is '战役角色状态副本（D161：拉卡时镜像 NPC 的 T_CHARACTER_STATE 生效行；战役内创建 / 回合递减 / 到期写副本，实际卡不动）';
comment on column public.t_campaign_character_state_snapshot.campaign_character_state_snapshot_id is '战役角色状态副本行ID';
comment on column public.t_campaign_character_state_snapshot.campaign_character_id is '所属战役角色卡（存战役角色卡的 campaign_character_id）';
comment on column public.t_campaign_character_state_snapshot.source_state_id is '来源状态行（存 T_CHARACTER_STATE.state_id；镜像幂等与回溯用）';
comment on column public.t_campaign_character_state_snapshot.attr_code is '修正的属性（取字典 CHAR_ATTR）';
comment on column public.t_campaign_character_state_snapshot.modifier_value is '属性修正值（可为负；不受属性上限约束）';
comment on column public.t_campaign_character_state_snapshot.source_type is '来源类别（取字典 BATTLE_BUFF_SOURCE：技能 / 物品）';
comment on column public.t_campaign_character_state_snapshot.source_id is '来源主键（技能存 skill_id、物品存 item_id）';
comment on column public.t_campaign_character_state_snapshot.remaining_rounds is '剩余回合（每个战役回合 −1；为 0 即失效，行保留）';
comment on column public.t_campaign_character_state_snapshot.status is '状态（取字典 CHARACTER_STATE_STATUS：生效中 / 已失效）';
comment on column public.t_campaign_character_state_snapshot.created_at is '创建时间';
comment on column public.t_campaign_character_state_snapshot.updated_at is '最后修改时间';
comment on column public.t_campaign_character_state_snapshot.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_character_state_snapshot.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_character_state_snapshot.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_character_state_snapshot add constraint if not exists pk_t_campaign_character_state_snapshot primary key (campaign_character_state_snapshot_id);

create unique index if not exists uq_t_campaign_character_state_snapshot on public.t_campaign_character_state_snapshot (campaign_character_id, source_state_id);

create index if not exists idx_t_campaign_character_state_snapshot_02 on public.t_campaign_character_state_snapshot (campaign_character_id);

-- ======== t-campaign-character-talent-snapshot.json ========
create table if not exists public.t_campaign_character_talent_snapshot (
    campaign_character_talent_snapshot_id varchar(32) not null,
    campaign_character_id varchar(32),
    source_character_talent_id varchar(32),
    talent_id varchar(32),
    source_type varchar(64),
    source_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_character_talent_snapshot 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_character_talent_snapshot add column if not exists campaign_character_talent_snapshot_id varchar(32) not null;
alter table public.t_campaign_character_talent_snapshot add column if not exists campaign_character_id varchar(32);
alter table public.t_campaign_character_talent_snapshot add column if not exists source_character_talent_id varchar(32);
alter table public.t_campaign_character_talent_snapshot add column if not exists talent_id varchar(32);
alter table public.t_campaign_character_talent_snapshot add column if not exists source_type varchar(64);
alter table public.t_campaign_character_talent_snapshot add column if not exists source_id varchar(32);
alter table public.t_campaign_character_talent_snapshot add column if not exists status varchar(64);
alter table public.t_campaign_character_talent_snapshot add column if not exists created_at timestamp;
alter table public.t_campaign_character_talent_snapshot add column if not exists updated_at timestamp;
alter table public.t_campaign_character_talent_snapshot add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_character_talent_snapshot add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_character_talent_snapshot add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_character_talent_snapshot is '战役角色天赋副本（D161：拉卡时镜像 NPC 的 T_CHARACTER_TALENT 生效行；镜像后实际卡变化不进战役，战役内天赋只读、不可调整）';
comment on column public.t_campaign_character_talent_snapshot.campaign_character_talent_snapshot_id is '战役角色天赋副本行ID';
comment on column public.t_campaign_character_talent_snapshot.campaign_character_id is '所属战役角色卡（存战役角色卡的 campaign_character_id）';
comment on column public.t_campaign_character_talent_snapshot.source_character_talent_id is '来源持有行（存 T_CHARACTER_TALENT.character_talent_id；镜像幂等与回溯用）';
comment on column public.t_campaign_character_talent_snapshot.talent_id is '天赋定义（存 T_TALENT.talent_id）';
comment on column public.t_campaign_character_talent_snapshot.source_type is '来源类型（取字典 ABILITY_SOURCE：种族自带 / 职业自带 / 手动授予）';
comment on column public.t_campaign_character_talent_snapshot.source_id is '来源主键（种族 / 职业 / 授予记录 ID；手动授予为空）';
comment on column public.t_campaign_character_talent_snapshot.status is '状态（取字典 TALENT_HOLD_STATUS：生效中 / 已失效）';
comment on column public.t_campaign_character_talent_snapshot.created_at is '创建时间';
comment on column public.t_campaign_character_talent_snapshot.updated_at is '最后修改时间';
comment on column public.t_campaign_character_talent_snapshot.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_character_talent_snapshot.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_character_talent_snapshot.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_character_talent_snapshot add constraint if not exists pk_t_campaign_character_talent_snapshot primary key (campaign_character_talent_snapshot_id);

create unique index if not exists uq_t_campaign_character_talent_snapshot on public.t_campaign_character_talent_snapshot (campaign_character_id, source_character_talent_id);

create index if not exists idx_t_campaign_character_talent_snapshot_02 on public.t_campaign_character_talent_snapshot (talent_id);

-- ======== t-campaign-character.json ========
create table if not exists public.t_campaign_character (
    campaign_character_id varchar(32) not null,
    campaign_id varchar(32),
    character_id varchar(32),
    status varchar(64),
    combat_status varchar(64),
    turn_order int,
    vision_shared_to_players int,
    turn_designated int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_character 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_character add column if not exists campaign_character_id varchar(32) not null;
alter table public.t_campaign_character add column if not exists campaign_id varchar(32);
alter table public.t_campaign_character add column if not exists character_id varchar(32);
alter table public.t_campaign_character add column if not exists status varchar(64);
alter table public.t_campaign_character add column if not exists combat_status varchar(64);
alter table public.t_campaign_character add column if not exists turn_order int;
alter table public.t_campaign_character add column if not exists vision_shared_to_players int;
alter table public.t_campaign_character add column if not exists turn_designated int;
alter table public.t_campaign_character add column if not exists created_at timestamp;
alter table public.t_campaign_character add column if not exists updated_at timestamp;
alter table public.t_campaign_character add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_character add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_character add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_character is '战役角色卡（某个战役里出现的角色；玩家的卡与 NPC 共用这张表）';
comment on column public.t_campaign_character.campaign_character_id is '记录ID';
comment on column public.t_campaign_character.campaign_id is '所属战役（存战役的 campaign_id）';
comment on column public.t_campaign_character.character_id is '角色卡（存角色卡的 character_id；玩家角色与 NPC 都是角色卡）';
comment on column public.t_campaign_character.status is '状态：在用 / 已停用（取字典 CAMPAIGN_CHARACTER_STATUS）';
comment on column public.t_campaign_character.combat_status is '战斗状态：可战斗 / 不可战斗（取字典 CAMPAIGN_COMBAT_STATUS）。生命值归零 → 不可战斗，可由物品 / 技能恢复；刻意不引入阵亡 / 退役';
comment on column public.t_campaign_character.turn_order is '战役层行动顺序（1 最小、先行动；按先手规则算定后固定不变；为空 = 先手尚未结算。契约 §57.2 起回合只在战役层，开始战役时按先手规则写入）';
comment on column public.t_campaign_character.vision_shared_to_players is '视野是否共享给玩家（0 = 不共享，1 = 共享；只对 NPC 与固定物建筑有意义，玩家卡恒 0；缺省 0，D167）';
comment on column public.t_campaign_character.turn_designated is '主持人指定参与行动排序（0 = 未指定，1 = 指定；只对 NPC 有意义，玩家卡恒 0；缺省 0。用户 2026-12-19）';
comment on column public.t_campaign_character.created_at is '加入本战役的时间';
comment on column public.t_campaign_character.updated_at is '最后修改时间';
comment on column public.t_campaign_character.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_character.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_character.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_character add constraint if not exists pk_t_campaign_character primary key (campaign_character_id);

create unique index if not exists uq_t_campaign_character on public.t_campaign_character (campaign_id, character_id);

create index if not exists idx_t_campaign_character_02 on public.t_campaign_character (character_id);

-- ======== t-campaign-dialogue-heard.json ========
create table if not exists public.t_campaign_dialogue_heard (
    dialogue_heard_id varchar(32) not null,
    campaign_id varchar(32),
    dialogue_id varchar(32),
    round_no int,
    hearer_campaign_character_id varchar(32),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_dialogue_heard 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_dialogue_heard add column if not exists dialogue_heard_id varchar(32) not null;
alter table public.t_campaign_dialogue_heard add column if not exists campaign_id varchar(32);
alter table public.t_campaign_dialogue_heard add column if not exists dialogue_id varchar(32);
alter table public.t_campaign_dialogue_heard add column if not exists round_no int;
alter table public.t_campaign_dialogue_heard add column if not exists hearer_campaign_character_id varchar(32);
alter table public.t_campaign_dialogue_heard add column if not exists created_at timestamp;
alter table public.t_campaign_dialogue_heard add column if not exists updated_at timestamp;
alter table public.t_campaign_dialogue_heard add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_dialogue_heard add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_dialogue_heard add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_dialogue_heard is '对话收听明细（一句话 × 一个听者一行：8 邻格且受建筑听觉规则约束；用于「角色听到了哪些话」的按角色查询）';
comment on column public.t_campaign_dialogue_heard.dialogue_heard_id is '收听明细ID';
comment on column public.t_campaign_dialogue_heard.campaign_id is '所属战役（存战役的 campaign_id；收听明细按战役隔离）';
comment on column public.t_campaign_dialogue_heard.dialogue_id is '哪一句（存对话记录的 dialogue_id）';
comment on column public.t_campaign_dialogue_heard.round_no is '第几回合（冗余自对话记录，便于按回合快速筛选）';
comment on column public.t_campaign_dialogue_heard.hearer_campaign_character_id is '听到这句的角色（存战役角色卡的 campaign_character_id；不含说话者本人）';
comment on column public.t_campaign_dialogue_heard.created_at is '创建时间';
comment on column public.t_campaign_dialogue_heard.updated_at is '最后修改时间';
comment on column public.t_campaign_dialogue_heard.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_dialogue_heard.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_dialogue_heard.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_dialogue_heard add constraint if not exists pk_t_campaign_dialogue_heard primary key (dialogue_heard_id);

create unique index if not exists uq_t_campaign_dialogue_heard on public.t_campaign_dialogue_heard (dialogue_id, hearer_campaign_character_id);

create index if not exists idx_t_campaign_dialogue_heard_02 on public.t_campaign_dialogue_heard (campaign_id, hearer_campaign_character_id);

-- ======== t-campaign-dialogue.json ========
create table if not exists public.t_campaign_dialogue (
    dialogue_id varchar(32) not null,
    campaign_id varchar(32),
    round_no int,
    action_id varchar(32),
    speaker_campaign_character_id varchar(32),
    listener_campaign_character_id varchar(32),
    say_text varchar(500),
    heard_count int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_dialogue 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_dialogue add column if not exists dialogue_id varchar(32) not null;
alter table public.t_campaign_dialogue add column if not exists campaign_id varchar(32);
alter table public.t_campaign_dialogue add column if not exists round_no int;
alter table public.t_campaign_dialogue add column if not exists action_id varchar(32);
alter table public.t_campaign_dialogue add column if not exists speaker_campaign_character_id varchar(32);
alter table public.t_campaign_dialogue add column if not exists listener_campaign_character_id varchar(32);
alter table public.t_campaign_dialogue add column if not exists say_text varchar(500);
alter table public.t_campaign_dialogue add column if not exists heard_count int;
alter table public.t_campaign_dialogue add column if not exists created_at timestamp;
alter table public.t_campaign_dialogue add column if not exists updated_at timestamp;
alter table public.t_campaign_dialogue add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_dialogue add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_dialogue add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_dialogue is '战役对话记录（一句「对话」行动一行：谁在第几回合对谁说了什么、有多少人听到；不指定对话对象即自言自语；AI 托管的对话同样落这里）';
comment on column public.t_campaign_dialogue.dialogue_id is '对话记录ID';
comment on column public.t_campaign_dialogue.campaign_id is '所属战役（存战役的 campaign_id；对话按战役隔离）';
comment on column public.t_campaign_dialogue.round_no is '第几回合（与行动发生时战役的回合号一致；契约 §57.3 起回合号是战役层的）';
comment on column public.t_campaign_dialogue.action_id is '对应的行动记录（存 T_CAMPAIGN_ACTION 的 action_id；对话与行动流水一对一）';
comment on column public.t_campaign_dialogue.speaker_campaign_character_id is '说话者（存战役角色卡的 campaign_character_id）';
comment on column public.t_campaign_dialogue.listener_campaign_character_id is '对话对象（存战役角色卡的 campaign_character_id；为空 = 自言自语）';
comment on column public.t_campaign_dialogue.say_text is '对话内容（trim 后 1~100 字）';
comment on column public.t_campaign_dialogue.heard_count is '听到这句的角色数（= 收听明细表里本句的行数）';
comment on column public.t_campaign_dialogue.created_at is '创建时间';
comment on column public.t_campaign_dialogue.updated_at is '最后修改时间';
comment on column public.t_campaign_dialogue.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_dialogue.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_dialogue.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_dialogue add constraint if not exists pk_t_campaign_dialogue primary key (dialogue_id);

create index if not exists idx_t_campaign_dialogue_01 on public.t_campaign_dialogue (campaign_id, round_no);

create index if not exists idx_t_campaign_dialogue_02 on public.t_campaign_dialogue (action_id);

create index if not exists idx_t_campaign_dialogue_03 on public.t_campaign_dialogue (speaker_campaign_character_id);

-- ======== t-campaign-map-cell-snapshot.json ========
create table if not exists public.t_campaign_map_cell_snapshot (
    cell_snapshot_id varchar(32) not null,
    map_snapshot_id varchar(32),
    source_map_cell_id varchar(32),
    row_no int,
    col_no int,
    cell_type varchar(64),
    passable int,
    move_cost int,
    effect_desc varchar(2000),
    is_entrance int,
    map_building_id varchar(32),
    source_map_building_cell_id varchar(32),
    ruin_flag int,
    created_at timestamp,
    updated_at timestamp
);

-- 存量库修复：表 t_campaign_map_cell_snapshot 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_map_cell_snapshot add column if not exists cell_snapshot_id varchar(32) not null;
alter table public.t_campaign_map_cell_snapshot add column if not exists map_snapshot_id varchar(32);
alter table public.t_campaign_map_cell_snapshot add column if not exists source_map_cell_id varchar(32);
alter table public.t_campaign_map_cell_snapshot add column if not exists row_no int;
alter table public.t_campaign_map_cell_snapshot add column if not exists col_no int;
alter table public.t_campaign_map_cell_snapshot add column if not exists cell_type varchar(64);
alter table public.t_campaign_map_cell_snapshot add column if not exists passable int;
alter table public.t_campaign_map_cell_snapshot add column if not exists move_cost int;
alter table public.t_campaign_map_cell_snapshot add column if not exists effect_desc varchar(2000);
alter table public.t_campaign_map_cell_snapshot add column if not exists is_entrance int;
alter table public.t_campaign_map_cell_snapshot add column if not exists map_building_id varchar(32);
alter table public.t_campaign_map_cell_snapshot add column if not exists source_map_building_cell_id varchar(32);
alter table public.t_campaign_map_cell_snapshot add column if not exists ruin_flag int;
alter table public.t_campaign_map_cell_snapshot add column if not exists created_at timestamp;
alter table public.t_campaign_map_cell_snapshot add column if not exists updated_at timestamp;


comment on table public.t_campaign_map_cell_snapshot is '战役地图格子镜像（拉卡建战役时逐格复制实际地图的地形；之后格子怎么改都不影响本战役，与实际格子彻底脱钩，D95）';
comment on column public.t_campaign_map_cell_snapshot.cell_snapshot_id is '格子快照ID';
comment on column public.t_campaign_map_cell_snapshot.map_snapshot_id is '所属地图快照（存地图快照的 map_snapshot_id）';
comment on column public.t_campaign_map_cell_snapshot.source_map_cell_id is '来源格子（存地图格子的 map_cell_id；只作溯源，运行时读本表不回查实际格子）';
comment on column public.t_campaign_map_cell_snapshot.row_no is '镜像时的行号（从 0 起）';
comment on column public.t_campaign_map_cell_snapshot.col_no is '镜像时的列号（从 0 起）';
comment on column public.t_campaign_map_cell_snapshot.cell_type is '镜像时的格子类型（取字典 MAP_CELL_TYPE）';
comment on column public.t_campaign_map_cell_snapshot.passable is '镜像时是否可以到达：0 不可到达 / 1 可通行';
comment on column public.t_campaign_map_cell_snapshot.move_cost is '镜像时进入这一格消耗的体力点（不可到达的格子该值无意义）';
comment on column public.t_campaign_map_cell_snapshot.effect_desc is '镜像时这一格的属性对战斗的影响（规则相关，先用文本描述）';
comment on column public.t_campaign_map_cell_snapshot.is_entrance is '镜像时是否出入口：0 不是 / 1 是（从落位物化格复制）';
comment on column public.t_campaign_map_cell_snapshot.map_building_id is '来源落位（存落位的 map_building_id；为空 = 本格不是落位物化出来的建筑格）';
comment on column public.t_campaign_map_cell_snapshot.source_map_building_cell_id is '来源落位格（存落位物化格的 map_building_cell_id；为空 = 本格不是落位物化出来的建筑格。只作溯源，运行时用它在 T_ATTR_VALUE 里按 owner_type = MAP_BUILDING_CELL 读格子加成）';
comment on column public.t_campaign_map_cell_snapshot.ruin_flag is '镜像时是否废墟：0 不是 / 1 是（cell_type = RUINS 即 1；废墟格的通行性看 passable 列，F1）';
comment on column public.t_campaign_map_cell_snapshot.created_at is '镜像时间';
comment on column public.t_campaign_map_cell_snapshot.updated_at is '最后修改时间';

alter table public.t_campaign_map_cell_snapshot add constraint if not exists pk_t_campaign_map_cell_snapshot primary key (cell_snapshot_id);

create unique index if not exists uq_t_campaign_map_cell_snapshot on public.t_campaign_map_cell_snapshot (map_snapshot_id, source_map_cell_id);

-- ======== t-campaign-map-snapshot.json ========
create table if not exists public.t_campaign_map_snapshot (
    map_snapshot_id varchar(32) not null,
    campaign_id varchar(32),
    source_map_id varchar(32),
    chapter_id varchar(32),
    map_name varchar(200),
    row_count int,
    col_count int,
    map_type varchar(64),
    effect_desc varchar(2000),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_map_snapshot 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_map_snapshot add column if not exists map_snapshot_id varchar(32) not null;
alter table public.t_campaign_map_snapshot add column if not exists campaign_id varchar(32);
alter table public.t_campaign_map_snapshot add column if not exists source_map_id varchar(32);
alter table public.t_campaign_map_snapshot add column if not exists chapter_id varchar(32);
alter table public.t_campaign_map_snapshot add column if not exists map_name varchar(200);
alter table public.t_campaign_map_snapshot add column if not exists row_count int;
alter table public.t_campaign_map_snapshot add column if not exists col_count int;
alter table public.t_campaign_map_snapshot add column if not exists map_type varchar(64);
alter table public.t_campaign_map_snapshot add column if not exists effect_desc varchar(2000);
alter table public.t_campaign_map_snapshot add column if not exists status varchar(64);
alter table public.t_campaign_map_snapshot add column if not exists created_at timestamp;
alter table public.t_campaign_map_snapshot add column if not exists updated_at timestamp;
alter table public.t_campaign_map_snapshot add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_map_snapshot add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_map_snapshot add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_map_snapshot is '战役地图镜像（战役实际用到的地图在拉卡建战役时逐张复制；之后地图怎么改都不影响本战役，格子镜像见 T_CAMPAIGN_MAP_CELL_SNAPSHOT，D95）';
comment on column public.t_campaign_map_snapshot.map_snapshot_id is '地图快照ID';
comment on column public.t_campaign_map_snapshot.campaign_id is '所属战役（存战役的 campaign_id；镜像行按战役隔离）';
comment on column public.t_campaign_map_snapshot.source_map_id is '来源地图（存地图的 map_id；只作溯源，运行时读本表不回查实际地图）';
comment on column public.t_campaign_map_snapshot.chapter_id is '所属章节（存来源章节的 chapter_id；沿用实际地图「一个章节一张地图」的口径）';
comment on column public.t_campaign_map_snapshot.map_name is '镜像时的地图名';
comment on column public.t_campaign_map_snapshot.row_count is '镜像时的行数 n';
comment on column public.t_campaign_map_snapshot.col_count is '镜像时的列数 m';
comment on column public.t_campaign_map_snapshot.map_type is '镜像时的地图类型（取字典 MAP_TYPE）';
comment on column public.t_campaign_map_snapshot.effect_desc is '镜像时的地图属性对战斗的影响（规则相关，先用文本描述）';
comment on column public.t_campaign_map_snapshot.status is '镜像行状态：启用 / 停用（取字典 ENABLE_STATUS；停用 = 本战役不再使用这张镜像地图，行保留不物理删除）';
comment on column public.t_campaign_map_snapshot.created_at is '镜像时间';
comment on column public.t_campaign_map_snapshot.updated_at is '最后修改时间';
comment on column public.t_campaign_map_snapshot.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_map_snapshot.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_map_snapshot.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_map_snapshot add constraint if not exists pk_t_campaign_map_snapshot primary key (map_snapshot_id);

create unique index if not exists uq_t_campaign_map_snapshot on public.t_campaign_map_snapshot (campaign_id, chapter_id);

create index if not exists idx_t_campaign_map_snapshot_02 on public.t_campaign_map_snapshot (source_map_id);

-- ======== t-campaign-member.json ========
create table if not exists public.t_campaign_member (
    member_id varchar(32) not null,
    campaign_id varchar(32),
    user_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_member 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_member add column if not exists member_id varchar(32) not null;
alter table public.t_campaign_member add column if not exists campaign_id varchar(32);
alter table public.t_campaign_member add column if not exists user_id varchar(32);
alter table public.t_campaign_member add column if not exists status varchar(64);
alter table public.t_campaign_member add column if not exists created_at timestamp;
alter table public.t_campaign_member add column if not exists updated_at timestamp;
alter table public.t_campaign_member add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_member add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_member add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_member is '战役成员（只记玩家；主持人即店家，见 T_CAMPAIGN.shop_id）';
comment on column public.t_campaign_member.member_id is '成员记录ID';
comment on column public.t_campaign_member.campaign_id is '所属战役（存战役的 campaign_id）';
comment on column public.t_campaign_member.user_id is '玩家（存用户表的 user_id）';
comment on column public.t_campaign_member.status is '状态：在团 / 已退团（取字典 CAMPAIGN_MEMBER_STATUS）';
comment on column public.t_campaign_member.created_at is '加入时间';
comment on column public.t_campaign_member.updated_at is '最后修改时间';
comment on column public.t_campaign_member.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_member.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_member.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_member add constraint if not exists pk_t_campaign_member primary key (member_id);

create index if not exists idx_t_campaign_member_01 on public.t_campaign_member (user_id);

create unique index if not exists uq_t_campaign_member on public.t_campaign_member (campaign_id, user_id);

-- ======== t-campaign-scenario-snapshot.json ========
create table if not exists public.t_campaign_scenario_snapshot (
    snapshot_id varchar(32) not null,
    campaign_id varchar(32),
    scenario_id varchar(32),
    scenario_name varchar(200),
    chapter_id varchar(32),
    chapter_no int,
    chapter_name varchar(200),
    chapter_content varchar(20000),
    current_chapter_no int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_scenario_snapshot 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_scenario_snapshot add column if not exists snapshot_id varchar(32) not null;
alter table public.t_campaign_scenario_snapshot add column if not exists campaign_id varchar(32);
alter table public.t_campaign_scenario_snapshot add column if not exists scenario_id varchar(32);
alter table public.t_campaign_scenario_snapshot add column if not exists scenario_name varchar(200);
alter table public.t_campaign_scenario_snapshot add column if not exists chapter_id varchar(32);
alter table public.t_campaign_scenario_snapshot add column if not exists chapter_no int;
alter table public.t_campaign_scenario_snapshot add column if not exists chapter_name varchar(200);
alter table public.t_campaign_scenario_snapshot add column if not exists chapter_content varchar(20000);
alter table public.t_campaign_scenario_snapshot add column if not exists current_chapter_no int;
alter table public.t_campaign_scenario_snapshot add column if not exists status varchar(64);
alter table public.t_campaign_scenario_snapshot add column if not exists created_at timestamp;
alter table public.t_campaign_scenario_snapshot add column if not exists updated_at timestamp;
alter table public.t_campaign_scenario_snapshot add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_scenario_snapshot add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_scenario_snapshot add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_scenario_snapshot is '战役剧本镜像（拉卡建战役时从实际剧本与章节整批复制；之后两边各自变化互不影响，D95）';
comment on column public.t_campaign_scenario_snapshot.snapshot_id is '快照行ID';
comment on column public.t_campaign_scenario_snapshot.campaign_id is '所属战役（存战役的 campaign_id；镜像行按战役隔离）';
comment on column public.t_campaign_scenario_snapshot.scenario_id is '来源剧本（存剧本的 scenario_id；只作溯源，运行时读本表不回查实际剧本）';
comment on column public.t_campaign_scenario_snapshot.scenario_name is '镜像时的剧本名';
comment on column public.t_campaign_scenario_snapshot.chapter_id is '来源章节（存章节的 chapter_id；为空 = 本行是剧本级镜像行，只镜像剧本不镜像章节）';
comment on column public.t_campaign_scenario_snapshot.chapter_no is '镜像时的章节序号（剧本级行为空）';
comment on column public.t_campaign_scenario_snapshot.chapter_name is '镜像时的章节名（剧本级行为空）';
comment on column public.t_campaign_scenario_snapshot.chapter_content is '镜像时的章节内容（剧本级行为空）';
comment on column public.t_campaign_scenario_snapshot.current_chapter_no is '镜像时战役的最新进度章节序号（从战役的 current_chapter_no 复制，之后战役推进只改战役表，不回写镜像）';
comment on column public.t_campaign_scenario_snapshot.status is '镜像行状态：启用 / 停用（取字典 ENABLE_STATUS；停用 = 该章节在本战役内不再可进入，行保留不物理删除）';
comment on column public.t_campaign_scenario_snapshot.created_at is '镜像时间';
comment on column public.t_campaign_scenario_snapshot.updated_at is '最后修改时间';
comment on column public.t_campaign_scenario_snapshot.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_scenario_snapshot.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_scenario_snapshot.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_scenario_snapshot add constraint if not exists pk_t_campaign_scenario_snapshot primary key (snapshot_id);

create unique index if not exists uq_t_campaign_scenario_snapshot on public.t_campaign_scenario_snapshot (campaign_id, chapter_id);

create index if not exists idx_t_campaign_scenario_snapshot_02 on public.t_campaign_scenario_snapshot (scenario_id);

-- ======== t-campaign-skill-cooldown.json ========
create table if not exists public.t_campaign_skill_cooldown (
    campaign_skill_cooldown_id varchar(32) not null,
    campaign_id varchar(32),
    campaign_character_id varchar(32),
    skill_id varchar(32),
    ready_round_no int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_skill_cooldown 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_skill_cooldown add column if not exists campaign_skill_cooldown_id varchar(32) not null;
alter table public.t_campaign_skill_cooldown add column if not exists campaign_id varchar(32);
alter table public.t_campaign_skill_cooldown add column if not exists campaign_character_id varchar(32);
alter table public.t_campaign_skill_cooldown add column if not exists skill_id varchar(32);
alter table public.t_campaign_skill_cooldown add column if not exists ready_round_no int;
alter table public.t_campaign_skill_cooldown add column if not exists created_at timestamp;
alter table public.t_campaign_skill_cooldown add column if not exists updated_at timestamp;
alter table public.t_campaign_skill_cooldown add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_skill_cooldown add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_skill_cooldown add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_skill_cooldown is '战役技能冷却（按战役角色卡 × 技能一行：技能施放后记录最早可再次施放的战役回合号；走到该回合即恢复，冷却时长 = 技能定义的 cooldown_rounds；同一技能在不同角色卡上各算各的）';
comment on column public.t_campaign_skill_cooldown.campaign_skill_cooldown_id is '战役技能冷却行ID';
comment on column public.t_campaign_skill_cooldown.campaign_id is '所属战役（存战役的 campaign_id；冷却按战役隔离）';
comment on column public.t_campaign_skill_cooldown.campaign_character_id is '冷却归属的战役角色卡（存战役角色卡的 campaign_character_id；冷却按角色各自计算）';
comment on column public.t_campaign_skill_cooldown.skill_id is '技能定义（存技能定义的 skill_id；与角色卡一起唯一确定一条冷却）';
comment on column public.t_campaign_skill_cooldown.ready_round_no is '最早可再次施放的战役回合号（含；= 施放时战役回合号 + 技能冷却时长；当前回合号 ≥ 本列即可再次施放）';
comment on column public.t_campaign_skill_cooldown.created_at is '创建时间';
comment on column public.t_campaign_skill_cooldown.updated_at is '最后修改时间';
comment on column public.t_campaign_skill_cooldown.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_skill_cooldown.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_skill_cooldown.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_skill_cooldown add constraint if not exists pk_t_campaign_skill_cooldown primary key (campaign_skill_cooldown_id);

create unique index if not exists uq_t_campaign_skill_cooldown on public.t_campaign_skill_cooldown (campaign_character_id, skill_id);

create index if not exists idx_t_campaign_skill_cooldown_02 on public.t_campaign_skill_cooldown (campaign_id);

create index if not exists idx_t_campaign_skill_cooldown_03 on public.t_campaign_skill_cooldown (skill_id);

-- ======== t-campaign-vision-explored.json ========
create table if not exists public.t_campaign_vision_explored (
    explored_id varchar(32) not null,
    campaign_id varchar(32),
    map_id varchar(32),
    row_no int,
    col_no int,
    explored_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign_vision_explored 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign_vision_explored add column if not exists explored_id varchar(32) not null;
alter table public.t_campaign_vision_explored add column if not exists campaign_id varchar(32);
alter table public.t_campaign_vision_explored add column if not exists map_id varchar(32);
alter table public.t_campaign_vision_explored add column if not exists row_no int;
alter table public.t_campaign_vision_explored add column if not exists col_no int;
alter table public.t_campaign_vision_explored add column if not exists explored_at timestamp;
alter table public.t_campaign_vision_explored add column if not exists reserve_1 varchar(200);
alter table public.t_campaign_vision_explored add column if not exists reserve_2 varchar(200);
alter table public.t_campaign_vision_explored add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign_vision_explored is '战役探索记忆（按战役 × 地图 × 格一行：玩家视野扫到过的格子；已探索 = 本表 ∪ 本次可见，全战役共享、不按玩家分，D167）';
comment on column public.t_campaign_vision_explored.explored_id is '探索记忆行ID';
comment on column public.t_campaign_vision_explored.campaign_id is '所属战役（存战役的 campaign_id；记忆按战役隔离）';
comment on column public.t_campaign_vision_explored.map_id is '所属地图（存地图的 map_id；同一战役的不同章节地图各记各的）';
comment on column public.t_campaign_vision_explored.row_no is '行号（0 起，与地图格坐标同口径）';
comment on column public.t_campaign_vision_explored.col_no is '列号（0 起，与地图格坐标同口径）';
comment on column public.t_campaign_vision_explored.explored_at is '首次探索时间';
comment on column public.t_campaign_vision_explored.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign_vision_explored.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign_vision_explored.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign_vision_explored add constraint if not exists pk_t_campaign_vision_explored primary key (explored_id);

create unique index if not exists uq_t_campaign_vision_explored on public.t_campaign_vision_explored (campaign_id, map_id, row_no, col_no);

create index if not exists idx_t_campaign_vision_explored_02 on public.t_campaign_vision_explored (campaign_id);

create index if not exists idx_t_campaign_vision_explored_03 on public.t_campaign_vision_explored (map_id);

-- ======== t-campaign.json ========
create table if not exists public.t_campaign (
    campaign_id varchar(32) not null,
    campaign_name varchar(200),
    shop_id varchar(32),
    scenario_id varchar(32),
    status varchar(64),
    start_date date,
    end_date date,
    player_limit int,
    summary varchar(1000),
    current_chapter_no int,
    round_no int,
    random_seed int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_campaign 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_campaign add column if not exists campaign_id varchar(32) not null;
alter table public.t_campaign add column if not exists campaign_name varchar(200);
alter table public.t_campaign add column if not exists shop_id varchar(32);
alter table public.t_campaign add column if not exists scenario_id varchar(32);
alter table public.t_campaign add column if not exists status varchar(64);
alter table public.t_campaign add column if not exists start_date date;
alter table public.t_campaign add column if not exists end_date date;
alter table public.t_campaign add column if not exists player_limit int;
alter table public.t_campaign add column if not exists summary varchar(1000);
alter table public.t_campaign add column if not exists current_chapter_no int;
alter table public.t_campaign add column if not exists round_no int;
alter table public.t_campaign add column if not exists random_seed int;
alter table public.t_campaign add column if not exists created_at timestamp;
alter table public.t_campaign add column if not exists updated_at timestamp;
alter table public.t_campaign add column if not exists reserve_1 varchar(200);
alter table public.t_campaign add column if not exists reserve_2 varchar(200);
alter table public.t_campaign add column if not exists reserve_3 varchar(200);


comment on table public.t_campaign is '战役（必须挂在店家名下，一个店家可持有多个）';
comment on column public.t_campaign.campaign_id is '战役ID';
comment on column public.t_campaign.campaign_name is '战役名';
comment on column public.t_campaign.shop_id is '所属店家（存用户表的 user_id，该用户 user_type = SHOP）';
comment on column public.t_campaign.scenario_id is '使用的剧本（存剧本的 scenario_id）';
comment on column public.t_campaign.status is '状态：筹备中 / 进行中 / 暂停中 / 已完结 / 已取消（取字典 CAMPAIGN_STATUS）';
comment on column public.t_campaign.start_date is '开团日期';
comment on column public.t_campaign.end_date is '结团日期（未结团留空）';
comment on column public.t_campaign.player_limit is '计划人数上限';
comment on column public.t_campaign.summary is '战役简介';
comment on column public.t_campaign.current_chapter_no is '本战役最新进度章节序号（1 起）';
comment on column public.t_campaign.round_no is '当前回合序号（从 1 起；契约 §57 起回合是战役层机制，无论有没有进行中的战斗都照样轮流、照样结束回合——这是回合号的唯一真源）';
comment on column public.t_campaign.random_seed is '战役层掷骰种子（建战役时生成；攻击 / 技能命中的骰值一律用它，重复同种子得同串骰值）';
comment on column public.t_campaign.created_at is '创建时间';
comment on column public.t_campaign.updated_at is '最后修改时间';
comment on column public.t_campaign.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign add constraint if not exists pk_t_campaign primary key (campaign_id);

create index if not exists idx_t_campaign_01 on public.t_campaign (shop_id);

create index if not exists idx_t_campaign_02 on public.t_campaign (scenario_id);

-- ======== t-cell-type-stamina.json ========
create table if not exists public.t_cell_type_stamina (
    cell_type_stamina_id varchar(32) not null,
    cell_type varchar(64),
    stamina_cost int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_cell_type_stamina 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_cell_type_stamina add column if not exists cell_type_stamina_id varchar(32) not null;
alter table public.t_cell_type_stamina add column if not exists cell_type varchar(64);
alter table public.t_cell_type_stamina add column if not exists stamina_cost int;
alter table public.t_cell_type_stamina add column if not exists created_at timestamp;
alter table public.t_cell_type_stamina add column if not exists updated_at timestamp;
alter table public.t_cell_type_stamina add column if not exists reserve_1 varchar(200);
alter table public.t_cell_type_stamina add column if not exists reserve_2 varchar(200);
alter table public.t_cell_type_stamina add column if not exists reserve_3 varchar(200);


comment on table public.t_cell_type_stamina is '地图格类型 → 体力消耗的基础数据（键 = 字典 MAP_CELL_TYPE 的码值；管理员维护；新建地图的格子默认按它写 move_cost；契约 §59）';
comment on column public.t_cell_type_stamina.cell_type_stamina_id is '记录ID';
comment on column public.t_cell_type_stamina.cell_type is '地图格类型（取字典 MAP_CELL_TYPE 的码值：GRASS / SOIL / STONE / WOOD / SWAMP / WATER / RUINS / OBSTACLE）';
comment on column public.t_cell_type_stamina.stamina_cost is '进入该类型格子的默认体力消耗（0~99；新建地图写格子时用它填 move_cost）';
comment on column public.t_cell_type_stamina.created_at is '创建时间';
comment on column public.t_cell_type_stamina.updated_at is '最后修改时间';
comment on column public.t_cell_type_stamina.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_cell_type_stamina.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_cell_type_stamina.reserve_3 is '备用字段3（用途待定）';

alter table public.t_cell_type_stamina add constraint if not exists pk_t_cell_type_stamina primary key (cell_type_stamina_id);

create unique index if not exists uq_t_cell_type_stamina on public.t_cell_type_stamina (cell_type);

-- ======== t-chapter.json ========
create table if not exists public.t_chapter (
    chapter_id varchar(32) not null,
    scenario_id varchar(32),
    chapter_no int,
    chapter_name varchar(200),
    chapter_content varchar(20000),
    creator_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_chapter 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_chapter add column if not exists chapter_id varchar(32) not null;
alter table public.t_chapter add column if not exists scenario_id varchar(32);
alter table public.t_chapter add column if not exists chapter_no int;
alter table public.t_chapter add column if not exists chapter_name varchar(200);
alter table public.t_chapter add column if not exists chapter_content varchar(20000);
alter table public.t_chapter add column if not exists creator_id varchar(32);
alter table public.t_chapter add column if not exists status varchar(64);
alter table public.t_chapter add column if not exists created_at timestamp;
alter table public.t_chapter add column if not exists updated_at timestamp;
alter table public.t_chapter add column if not exists reserve_1 varchar(200);
alter table public.t_chapter add column if not exists reserve_2 varchar(200);
alter table public.t_chapter add column if not exists reserve_3 varchar(200);


comment on table public.t_chapter is '章节（属于某个剧本）';
comment on column public.t_chapter.chapter_id is '章节ID';
comment on column public.t_chapter.scenario_id is '所属剧本（存剧本的 scenario_id）';
comment on column public.t_chapter.chapter_no is '章节序号';
comment on column public.t_chapter.chapter_name is '章节名';
comment on column public.t_chapter.chapter_content is '章节内容';
comment on column public.t_chapter.creator_id is '创建人（存用户表里的 user_id）';
comment on column public.t_chapter.status is '状态：草稿 / 已发布（取字典 CHAPTER_STATUS）';
comment on column public.t_chapter.created_at is '创建时间';
comment on column public.t_chapter.updated_at is '最后修改时间';
comment on column public.t_chapter.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_chapter.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_chapter.reserve_3 is '备用字段3（用途待定）';

alter table public.t_chapter add constraint if not exists pk_t_chapter primary key (chapter_id);

create unique index if not exists uq_t_chapter_scenario_no on public.t_chapter (scenario_id, chapter_no);

-- ======== t-character-item.json ========
create table if not exists public.t_character_item (
    character_item_id varchar(32) not null,
    character_id varchar(32),
    item_id varchar(32),
    equip_slot varchar(64),
    quantity int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_character_item 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_character_item add column if not exists character_item_id varchar(32) not null;
alter table public.t_character_item add column if not exists character_id varchar(32);
alter table public.t_character_item add column if not exists item_id varchar(32);
alter table public.t_character_item add column if not exists equip_slot varchar(64);
alter table public.t_character_item add column if not exists quantity int;
alter table public.t_character_item add column if not exists status varchar(64);
alter table public.t_character_item add column if not exists created_at timestamp;
alter table public.t_character_item add column if not exists updated_at timestamp;
alter table public.t_character_item add column if not exists reserve_1 varchar(200);
alter table public.t_character_item add column if not exists reserve_2 varchar(200);
alter table public.t_character_item add column if not exists reserve_3 varchar(200);


comment on table public.t_character_item is '角色持有的物品（装备在哪个位置，或散放在背包里）';
comment on column public.t_character_item.character_item_id is '记录ID';
comment on column public.t_character_item.character_id is '角色（存角色卡的 character_id）';
comment on column public.t_character_item.item_id is '物品（存物品表的 item_id）';
comment on column public.t_character_item.equip_slot is '装备位置：背包 / 左手武器 / 右手武器 / 头部防具 / 上身防具 / 下身防具；散放在背包里的物品留空（取字典 EQUIP_SLOT）';
comment on column public.t_character_item.quantity is '数量（可堆叠物品用）';
comment on column public.t_character_item.status is '状态：持有中 / 已移除（取字典 HOLD_STATUS）';
comment on column public.t_character_item.created_at is '创建时间';
comment on column public.t_character_item.updated_at is '最后修改时间';
comment on column public.t_character_item.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_character_item.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_character_item.reserve_3 is '备用字段3（用途待定）';

alter table public.t_character_item add constraint if not exists pk_t_character_item primary key (character_item_id);

create unique index if not exists uq_t_character_item_slot on public.t_character_item (character_id, equip_slot);

create index if not exists idx_t_character_item_02 on public.t_character_item (item_id);

-- ======== t-character-position.json ========
create table if not exists public.t_character_position (
    position_id varchar(32) not null,
    character_id varchar(32),
    map_id varchar(32),
    row_no int,
    col_no int,
    map_building_id varchar(32),
    status varchar(64),
    entered_at timestamp,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_character_position 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_character_position add column if not exists position_id varchar(32) not null;
alter table public.t_character_position add column if not exists character_id varchar(32);
alter table public.t_character_position add column if not exists map_id varchar(32);
alter table public.t_character_position add column if not exists row_no int;
alter table public.t_character_position add column if not exists col_no int;
alter table public.t_character_position add column if not exists map_building_id varchar(32);
alter table public.t_character_position add column if not exists status varchar(64);
alter table public.t_character_position add column if not exists entered_at timestamp;
alter table public.t_character_position add column if not exists created_at timestamp;
alter table public.t_character_position add column if not exists updated_at timestamp;
alter table public.t_character_position add column if not exists reserve_1 varchar(200);
alter table public.t_character_position add column if not exists reserve_2 varchar(200);
alter table public.t_character_position add column if not exists reserve_3 varchar(200);


comment on table public.t_character_position is '角色在地图上的当前位置（含是否在某栋建筑内）——「进出建筑 / 建筑内外行动」规则的落点';
comment on column public.t_character_position.position_id is '位置ID';
comment on column public.t_character_position.character_id is '角色ID（存 T_CHARACTER.character_id）';
comment on column public.t_character_position.map_id is '所在地图ID（存 T_MAP.map_id）';
comment on column public.t_character_position.row_no is '当前所在行号（地图上的绝对行号）';
comment on column public.t_character_position.col_no is '当前所在列号（地图上的绝对列号）';
comment on column public.t_character_position.map_building_id is '所在建筑落位ID（为空=不在任何建筑内；非空=在建筑内，值必须是该地图上一栋生效（完好）的落位）';
comment on column public.t_character_position.status is '状态：在图上 / 已离场（取字典 POSITION_STATUS）。已离场用来表达「这个角色曾经在这张图上，现在不在」——不物理删除行（约定 2）';
comment on column public.t_character_position.entered_at is '进入当前建筑的时间（不在建筑内时为空）';
comment on column public.t_character_position.created_at is '创建时间';
comment on column public.t_character_position.updated_at is '最后修改时间';
comment on column public.t_character_position.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_character_position.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_character_position.reserve_3 is '备用字段3（用途待定）';

alter table public.t_character_position add constraint if not exists pk_t_character_position primary key (position_id);

create unique index if not exists uq_t_character_position_char_map on public.t_character_position (character_id, map_id);

create index if not exists idx_t_character_position_02 on public.t_character_position (map_id);

-- ======== t-character-share.json ========
create table if not exists public.t_character_share (
    share_id varchar(32) not null,
    character_id varchar(32),
    from_user_id varchar(32),
    to_user_id varchar(32),
    status varchar(64),
    used_at timestamp,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_character_share 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_character_share add column if not exists share_id varchar(32) not null;
alter table public.t_character_share add column if not exists character_id varchar(32);
alter table public.t_character_share add column if not exists from_user_id varchar(32);
alter table public.t_character_share add column if not exists to_user_id varchar(32);
alter table public.t_character_share add column if not exists status varchar(64);
alter table public.t_character_share add column if not exists used_at timestamp;
alter table public.t_character_share add column if not exists created_at timestamp;
alter table public.t_character_share add column if not exists updated_at timestamp;
alter table public.t_character_share add column if not exists reserve_1 varchar(200);
alter table public.t_character_share add column if not exists reserve_2 varchar(200);
alter table public.t_character_share add column if not exists reserve_3 varchar(200);


comment on table public.t_character_share is 'NPC 复制授权（卡主一次性授权同组店家复制自己的 NPC；被使用后置「已使用」，可再次授权）';
comment on column public.t_character_share.share_id is '授权记录ID';
comment on column public.t_character_share.character_id is '被授权复制的 NPC 卡（存角色卡的 character_id；玩家角色卡不可复制）';
comment on column public.t_character_share.from_user_id is '授权者（存用户表的 user_id，通常就是卡主；读取时要求等于当前卡主）';
comment on column public.t_character_share.to_user_id is '被授权者（存用户表的 user_id；必须是同组店家）';
comment on column public.t_character_share.status is '状态：有效 / 已使用 / 已撤回（取字典 CHARACTER_SHARE_STATUS）';
comment on column public.t_character_share.used_at is '被使用时间（复制成功那一刻；未使用为空）';
comment on column public.t_character_share.created_at is '创建时间';
comment on column public.t_character_share.updated_at is '最后修改时间';
comment on column public.t_character_share.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_character_share.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_character_share.reserve_3 is '备用字段3（用途待定）';

alter table public.t_character_share add constraint if not exists pk_t_character_share primary key (share_id);

create index if not exists idx_t_character_share_01 on public.t_character_share (to_user_id);

create unique index if not exists uq_t_character_share on public.t_character_share (character_id, to_user_id);

-- ======== t-character-skill.json ========
create table if not exists public.t_character_skill (
    character_skill_id varchar(32) not null,
    character_id varchar(32),
    skill_id varchar(32),
    source_type varchar(64),
    source_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_character_skill 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_character_skill add column if not exists character_skill_id varchar(32) not null;
alter table public.t_character_skill add column if not exists character_id varchar(32);
alter table public.t_character_skill add column if not exists skill_id varchar(32);
alter table public.t_character_skill add column if not exists source_type varchar(64);
alter table public.t_character_skill add column if not exists source_id varchar(32);
alter table public.t_character_skill add column if not exists status varchar(64);
alter table public.t_character_skill add column if not exists created_at timestamp;
alter table public.t_character_skill add column if not exists updated_at timestamp;
alter table public.t_character_skill add column if not exists reserve_1 varchar(200);
alter table public.t_character_skill add column if not exists reserve_2 varchar(200);
alter table public.t_character_skill add column if not exists reserve_3 varchar(200);


comment on table public.t_character_skill is '角色拥有的技能（技能不唯一、且可拆装）';
comment on column public.t_character_skill.character_skill_id is '记录ID';
comment on column public.t_character_skill.character_id is '角色（存角色卡的 character_id）';
comment on column public.t_character_skill.skill_id is '技能（存技能表的 skill_id）';
comment on column public.t_character_skill.source_type is '来源类型：RACE 种族自带 / PROFESSION 职业自带 / MANUAL 手动授予（取字典 ABILITY_SOURCE）；刷新同步据此判断「来源是否还在」';
comment on column public.t_character_skill.source_id is '来源 ID（种族自带存 race_id、职业自带存 profession_id；MANUAL 留空）';
comment on column public.t_character_skill.status is '状态：已装配 / 已拆下（取字典 SKILL_HOLD_STATUS）——技能可拆装';
comment on column public.t_character_skill.created_at is '创建时间';
comment on column public.t_character_skill.updated_at is '最后修改时间';
comment on column public.t_character_skill.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_character_skill.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_character_skill.reserve_3 is '备用字段3（用途待定）';

alter table public.t_character_skill add constraint if not exists pk_t_character_skill primary key (character_skill_id);

create unique index if not exists uq_t_character_skill on public.t_character_skill (character_id, skill_id);

create index if not exists idx_t_character_skill_02 on public.t_character_skill (skill_id);

-- ======== t-character-state.json ========
create table if not exists public.t_character_state (
    state_id varchar(32) not null,
    character_id varchar(32),
    attr_code varchar(64),
    modifier_value int,
    source_type varchar(64),
    source_id varchar(32),
    remaining_rounds int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_character_state 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_character_state add column if not exists state_id varchar(32) not null;
alter table public.t_character_state add column if not exists character_id varchar(32);
alter table public.t_character_state add column if not exists attr_code varchar(64);
alter table public.t_character_state add column if not exists modifier_value int;
alter table public.t_character_state add column if not exists source_type varchar(64);
alter table public.t_character_state add column if not exists source_id varchar(32);
alter table public.t_character_state add column if not exists remaining_rounds int;
alter table public.t_character_state add column if not exists status varchar(64);
alter table public.t_character_state add column if not exists created_at timestamp;
alter table public.t_character_state add column if not exists updated_at timestamp;
alter table public.t_character_state add column if not exists reserve_1 varchar(200);
alter table public.t_character_state add column if not exists reserve_2 varchar(200);
alter table public.t_character_state add column if not exists reserve_3 varchar(200);


comment on table public.t_character_state is '角色状态（跨战斗的持续效果：属性修正 + 剩余回合；剩余回合按战役回合递减，不区分战斗 / 非战斗）';
comment on column public.t_character_state.state_id is '状态ID';
comment on column public.t_character_state.character_id is '角色卡（存角色卡的 character_id；状态挂在角色卡上、跨战役生效）';
comment on column public.t_character_state.attr_code is '修正的属性（取字典 CHAR_ATTR：力量 / 体质 / 精神 / 敏捷 / 魅力）';
comment on column public.t_character_state.modifier_value is '属性修正值（可为负；并入有效属性时不受属性上限约束）';
comment on column public.t_character_state.source_type is '来源类别：技能 / 物品（取字典 BATTLE_BUFF_SOURCE）';
comment on column public.t_character_state.source_id is '来源主键（技能存 skill_id、物品存 item_id）';
comment on column public.t_character_state.remaining_rounds is '剩余回合（每个战役回合 −1；为 0 即失效，行保留不物理删除）';
comment on column public.t_character_state.status is '状态：生效中 / 已失效（取字典 CHARACTER_STATE_STATUS）';
comment on column public.t_character_state.created_at is '创建时间';
comment on column public.t_character_state.updated_at is '最后修改时间';
comment on column public.t_character_state.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_character_state.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_character_state.reserve_3 is '备用字段3（用途待定）';

alter table public.t_character_state add constraint if not exists pk_t_character_state primary key (state_id);

create index if not exists idx_t_character_state_01 on public.t_character_state (character_id);

-- ======== t-character-talent.json ========
create table if not exists public.t_character_talent (
    character_talent_id varchar(32) not null,
    character_id varchar(32),
    talent_id varchar(32),
    source_type varchar(64),
    source_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_character_talent 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_character_talent add column if not exists character_talent_id varchar(32) not null;
alter table public.t_character_talent add column if not exists character_id varchar(32);
alter table public.t_character_talent add column if not exists talent_id varchar(32);
alter table public.t_character_talent add column if not exists source_type varchar(64);
alter table public.t_character_talent add column if not exists source_id varchar(32);
alter table public.t_character_talent add column if not exists status varchar(64);
alter table public.t_character_talent add column if not exists created_at timestamp;
alter table public.t_character_talent add column if not exists updated_at timestamp;
alter table public.t_character_talent add column if not exists reserve_1 varchar(200);
alter table public.t_character_talent add column if not exists reserve_2 varchar(200);
alter table public.t_character_talent add column if not exists reserve_3 varchar(200);


comment on table public.t_character_talent is '角色拥有的天赋（天赋不唯一、且不可拆装）';
comment on column public.t_character_talent.character_talent_id is '记录ID';
comment on column public.t_character_talent.character_id is '角色（存角色卡的 character_id）';
comment on column public.t_character_talent.talent_id is '天赋（存天赋表的 talent_id）';
comment on column public.t_character_talent.source_type is '来源类型：RACE 种族自带 / PROFESSION 职业自带 / MANUAL 手动授予（取字典 ABILITY_SOURCE）；刷新同步据此判断「来源是否还在」';
comment on column public.t_character_talent.source_id is '来源 ID（种族自带存 race_id、职业自带存 profession_id；MANUAL 留空）';
comment on column public.t_character_talent.status is '状态：生效 / 失效（取字典 TALENT_HOLD_STATUS）——天赋不可拆装，故没有「已拆下」';
comment on column public.t_character_talent.created_at is '创建时间';
comment on column public.t_character_talent.updated_at is '最后修改时间';
comment on column public.t_character_talent.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_character_talent.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_character_talent.reserve_3 is '备用字段3（用途待定）';

alter table public.t_character_talent add constraint if not exists pk_t_character_talent primary key (character_talent_id);

create unique index if not exists uq_t_character_talent on public.t_character_talent (character_id, talent_id);

create index if not exists idx_t_character_talent_02 on public.t_character_talent (talent_id);

-- ======== t-character.json ========
create table if not exists public.t_character (
    character_id varchar(32) not null,
    user_id varchar(32),
    character_kind varchar(64),
    source_character_id varchar(32),
    character_name varchar(200),
    race_id varchar(32),
    gender varchar(64),
    level int,
    exp int,
    profession_id varchar(32),
    profession_level int,
    profession_exp int,
    health_point int,
    max_health_point int,
    spirit_point int,
    max_spirit_point int,
    mind_point int,
    profession_point int,
    stamina_point int,
    max_stamina_point int,
    action_point int,
    strength int,
    constitution int,
    spirit int,
    agility int,
    charm int,
    attr_point int,
    background varchar(2000),
    portrait_url varchar(500),
    portrait_low_url varchar(500),
    portrait_dead_url varchar(500),
    vision_range int,
    persona_id varchar(128),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_character 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_character add column if not exists character_id varchar(32) not null;
alter table public.t_character add column if not exists user_id varchar(32);
alter table public.t_character add column if not exists character_kind varchar(64);
alter table public.t_character add column if not exists source_character_id varchar(32);
alter table public.t_character add column if not exists character_name varchar(200);
alter table public.t_character add column if not exists race_id varchar(32);
alter table public.t_character add column if not exists gender varchar(64);
alter table public.t_character add column if not exists level int;
alter table public.t_character add column if not exists exp int;
alter table public.t_character add column if not exists profession_id varchar(32);
alter table public.t_character add column if not exists profession_level int;
alter table public.t_character add column if not exists profession_exp int;
alter table public.t_character add column if not exists health_point int;
alter table public.t_character add column if not exists max_health_point int;
alter table public.t_character add column if not exists spirit_point int;
alter table public.t_character add column if not exists max_spirit_point int;
alter table public.t_character add column if not exists mind_point int;
alter table public.t_character add column if not exists profession_point int;
alter table public.t_character add column if not exists stamina_point int;
alter table public.t_character add column if not exists max_stamina_point int;
alter table public.t_character add column if not exists action_point int;
alter table public.t_character add column if not exists strength int;
alter table public.t_character add column if not exists constitution int;
alter table public.t_character add column if not exists spirit int;
alter table public.t_character add column if not exists agility int;
alter table public.t_character add column if not exists charm int;
alter table public.t_character add column if not exists attr_point int;
alter table public.t_character add column if not exists background varchar(2000);
alter table public.t_character add column if not exists portrait_url varchar(500);
alter table public.t_character add column if not exists portrait_low_url varchar(500);
alter table public.t_character add column if not exists portrait_dead_url varchar(500);
alter table public.t_character add column if not exists vision_range int;
alter table public.t_character add column if not exists persona_id varchar(128);
alter table public.t_character add column if not exists status varchar(64);
alter table public.t_character add column if not exists created_at timestamp;
alter table public.t_character add column if not exists updated_at timestamp;
alter table public.t_character add column if not exists reserve_1 varchar(200);
alter table public.t_character add column if not exists reserve_2 varchar(200);
alter table public.t_character add column if not exists reserve_3 varchar(200);


comment on table public.t_character is '角色卡（玩家角色与 NPC 共用一张表；卡片是卡主的全局资产，可跨战役复用）';
comment on column public.t_character.character_id is '角色卡ID';
comment on column public.t_character.user_id is '卡主（存用户表的 user_id；玩家角色的卡主是玩家，NPC 的卡主是创建它的店家）';
comment on column public.t_character.character_kind is '角色类别：玩家角色 / NPC（取字典 CHARACTER_KIND）';
comment on column public.t_character.source_character_id is '来源模板卡（固定物建筑实例用：从哪张模板卡复制而来；模板本身为空）';
comment on column public.t_character.character_name is '角色名（姓名）';
comment on column public.t_character.race_id is '种族（存种族表的 race_id）';
comment on column public.t_character.gender is '性别（取字典 GENDER）';
comment on column public.t_character.level is '等级';
comment on column public.t_character.exp is '现有经验值';
comment on column public.t_character.profession_id is '职业（存职业表的 profession_id）';
comment on column public.t_character.profession_level is '职业等级';
comment on column public.t_character.profession_exp is '职业现有经验值';
comment on column public.t_character.health_point is '当前生命值（上限见 max_health_point）';
comment on column public.t_character.max_health_point is '生命值上限';
comment on column public.t_character.spirit_point is '当前精神值（与「精神属性 spirit」是两回事；上限见 max_spirit_point）';
comment on column public.t_character.max_spirit_point is '精神值上限';
comment on column public.t_character.mind_point is '心灵点';
comment on column public.t_character.profession_point is '职业点';
comment on column public.t_character.stamina_point is '当前体力点（上限见 max_stamina_point）';
comment on column public.t_character.max_stamina_point is '体力点上限';
comment on column public.t_character.action_point is '当前行动点（上限 = 等级÷10 + 职业等级÷10 + 1，推导值不建列；每战役回合推进时回满；空按上限读）';
comment on column public.t_character.strength is '力量属性';
comment on column public.t_character.constitution is '体质属性';
comment on column public.t_character.spirit is '精神属性（与「精神值 spirit_point」是两回事）';
comment on column public.t_character.agility is '敏捷属性';
comment on column public.t_character.charm is '魅力属性';
comment on column public.t_character.attr_point is '未分配属性点（角色等级每升 1 级 +5；加点时扣减。空按 0 读）';
comment on column public.t_character.background is '角色介绍';
comment on column public.t_character.portrait_url is '立绘图片地址';
comment on column public.t_character.portrait_low_url is '残血立绘图片地址（生命值低于上限 20% 时使用；空 = 用默认残血立绘）';
comment on column public.t_character.portrait_dead_url is '死亡立绘图片地址（生命值归零时使用；空 = 用默认死亡立绘）';
comment on column public.t_character.vision_range is '视野距离（战役桌面中能获得最远多少邻格的视野；缺省 5，空按 5；角色详情只读展示、不可修改，D167）';
comment on column public.t_character.persona_id is 'AI 中心侧的人格 ID（只有 NPC 会绑定；为空 = 这张卡不托管，见待办 D28）';
comment on column public.t_character.status is '状态：草稿 / 启用 / 停用（取字典 CHARACTER_STATUS）';
comment on column public.t_character.created_at is '创建时间';
comment on column public.t_character.updated_at is '最后修改时间';
comment on column public.t_character.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_character.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_character.reserve_3 is '备用字段3（用途待定）';

alter table public.t_character add constraint if not exists pk_t_character primary key (character_id);

create index if not exists idx_t_character_01 on public.t_character (user_id);

-- ======== t-dict-item.json ========
create table if not exists public.t_dict_item (
    dict_id varchar(32) not null,
    dict_type varchar(64),
    item_code varchar(64),
    item_label varchar(200),
    item_short varchar(64),
    sort_no int,
    status int,
    color_value varchar(32),
    num_value numeric(18,2),
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200),
    parent_code varchar(64),
    remark varchar(500),
    created_at timestamp,
    updated_at timestamp
);

-- 存量库修复：表 t_dict_item 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_dict_item add column if not exists dict_id varchar(32) not null;
alter table public.t_dict_item add column if not exists dict_type varchar(64);
alter table public.t_dict_item add column if not exists item_code varchar(64);
alter table public.t_dict_item add column if not exists item_label varchar(200);
alter table public.t_dict_item add column if not exists item_short varchar(64);
alter table public.t_dict_item add column if not exists sort_no int;
alter table public.t_dict_item add column if not exists status int;
alter table public.t_dict_item add column if not exists color_value varchar(32);
alter table public.t_dict_item add column if not exists num_value numeric(18,2);
alter table public.t_dict_item add column if not exists reserve_1 varchar(200);
alter table public.t_dict_item add column if not exists reserve_2 varchar(200);
alter table public.t_dict_item add column if not exists reserve_3 varchar(200);
alter table public.t_dict_item add column if not exists parent_code varchar(64);
alter table public.t_dict_item add column if not exists remark varchar(500);
alter table public.t_dict_item add column if not exists created_at timestamp;
alter table public.t_dict_item add column if not exists updated_at timestamp;


comment on table public.t_dict_item is '数据字典项（码值与中文含义对照）';
comment on column public.t_dict_item.dict_id is '字典项ID';
comment on column public.t_dict_item.dict_type is '字典类型编码，如 CAMPAIGN_STATUS';
comment on column public.t_dict_item.item_code is '代码，如 IN_PROGRESS';
comment on column public.t_dict_item.item_label is '中文含义';
comment on column public.t_dict_item.item_short is '简称';
comment on column public.t_dict_item.sort_no is '同类型内排序号，升序';
comment on column public.t_dict_item.status is '0 停用 / 1 启用';
comment on column public.t_dict_item.color_value is '显示颜色，约定存 #RRGGBB';
comment on column public.t_dict_item.num_value is '参与计算的数值';
comment on column public.t_dict_item.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_dict_item.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_dict_item.reserve_3 is '备用字段3（用途待定）';
comment on column public.t_dict_item.parent_code is '上级代码，非树形字典留空';
comment on column public.t_dict_item.remark is '备注';
comment on column public.t_dict_item.created_at is '创建时间';
comment on column public.t_dict_item.updated_at is '更新时间';

alter table public.t_dict_item add constraint if not exists pk_t_dict_item primary key (dict_id);

create unique index if not exists uq_t_dict_item_type_code on public.t_dict_item (dict_type, item_code);

-- ======== t-item-buff.json ========
create table if not exists public.t_item_buff (
    item_buff_id varchar(32) not null,
    item_id varchar(32),
    buff_id varchar(32),
    duration_rounds int,
    target_type varchar(64),
    timing_type varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_item_buff 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_item_buff add column if not exists item_buff_id varchar(32) not null;
alter table public.t_item_buff add column if not exists item_id varchar(32);
alter table public.t_item_buff add column if not exists buff_id varchar(32);
alter table public.t_item_buff add column if not exists duration_rounds int;
alter table public.t_item_buff add column if not exists target_type varchar(64);
alter table public.t_item_buff add column if not exists timing_type varchar(64);
alter table public.t_item_buff add column if not exists created_at timestamp;
alter table public.t_item_buff add column if not exists updated_at timestamp;
alter table public.t_item_buff add column if not exists reserve_1 varchar(200);
alter table public.t_item_buff add column if not exists reserve_2 varchar(200);
alter table public.t_item_buff add column if not exists reserve_3 varchar(200);


comment on table public.t_item_buff is '物品增减益行（一个物品零个及以上行；一行 = 一个增减益 + 作用回合数 + 作用对象 + 作用时点；战役内使用 / 回合开始时由增减益管理器挂到角色或地图格上）';
comment on column public.t_item_buff.item_buff_id is '物品增减益行ID';
comment on column public.t_item_buff.item_id is '所属物品（存物品的 item_id；一个物品零个及以上增减益行）';
comment on column public.t_item_buff.buff_id is '增减益定义（存增减益定义的 buff_id）';
comment on column public.t_item_buff.duration_rounds is '作用回合数（正整数；空 / NULL 按 1 读；物品没有无限回合）';
comment on column public.t_item_buff.target_type is '作用对象：自身 / 被使用对象（取字典 ITEM_BUFF_TARGET；自身挂到使用者，被使用对象挂到目标；业务规则 §35 R5 / R6）';
comment on column public.t_item_buff.timing_type is '作用时点：持有 / 使用（取字典 ITEM_BUFF_TIMING；作用对象 = 被使用对象时固定为使用；持有 = 回合开始挂载，使用 = 使用物品时挂载）';
comment on column public.t_item_buff.created_at is '创建时间';
comment on column public.t_item_buff.updated_at is '最后修改时间';
comment on column public.t_item_buff.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_item_buff.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_item_buff.reserve_3 is '备用字段3（用途待定）';

alter table public.t_item_buff add constraint if not exists pk_t_item_buff primary key (item_buff_id);

create unique index if not exists uq_t_item_buff on public.t_item_buff (item_id, buff_id, target_type, timing_type);

create index if not exists idx_t_item_buff_02 on public.t_item_buff (item_id);

-- ======== t-item-price.json ========
create table if not exists public.t_item_price (
    price_id varchar(32) not null,
    shop_id varchar(32),
    item_id varchar(32),
    currency_item_id varchar(32),
    price int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_item_price 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_item_price add column if not exists price_id varchar(32) not null;
alter table public.t_item_price add column if not exists shop_id varchar(32);
alter table public.t_item_price add column if not exists item_id varchar(32);
alter table public.t_item_price add column if not exists currency_item_id varchar(32);
alter table public.t_item_price add column if not exists price int;
alter table public.t_item_price add column if not exists created_at timestamp;
alter table public.t_item_price add column if not exists updated_at timestamp;
alter table public.t_item_price add column if not exists reserve_1 varchar(200);
alter table public.t_item_price add column if not exists reserve_2 varchar(200);
alter table public.t_item_price add column if not exists reserve_3 varchar(200);


comment on table public.t_item_price is '物品价格表（物品 × 货币物品 → 单价；店家只能维护自己的价；D41）';
comment on column public.t_item_price.price_id is '价格行ID';
comment on column public.t_item_price.shop_id is '店家（存用户表的 user_id，必须是 SHOP 账号）';
comment on column public.t_item_price.item_id is '物品ID（T_ITEM）';
comment on column public.t_item_price.currency_item_id is '货币物品ID（T_ITEM，is_currency = 1）';
comment on column public.t_item_price.price is '单价（正整数，单位 = 该货币物品的数量）';
comment on column public.t_item_price.created_at is '创建时间';
comment on column public.t_item_price.updated_at is '最后修改时间';
comment on column public.t_item_price.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_item_price.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_item_price.reserve_3 is '备用字段3（用途待定）';

alter table public.t_item_price add constraint if not exists pk_t_item_price primary key (price_id);

create unique index if not exists uq_t_item_price_01 on public.t_item_price (shop_id, item_id, currency_item_id);

create index if not exists idx_t_item_price_02 on public.t_item_price (item_id, currency_item_id);

-- ======== t-item.json ========
create table if not exists public.t_item (
    item_id varchar(32) not null,
    creator_id varchar(32),
    item_name varchar(200),
    item_type varchar(64),
    armor_part varchar(64),
    volume int,
    capacity int,
    item_desc varchar(2000),
    effect_desc varchar(2000),
    heal_amount int,
    weapon_damage int,
    hand_hold_mode varchar(64),
    stackable int,
    is_currency int,
    first_strike int,
    revive_effect int,
    attack_range int,
    use_range int,
    effect_range int,
    icon_url varchar(500),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_item 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_item add column if not exists item_id varchar(32) not null;
alter table public.t_item add column if not exists creator_id varchar(32);
alter table public.t_item add column if not exists item_name varchar(200);
alter table public.t_item add column if not exists item_type varchar(64);
alter table public.t_item add column if not exists armor_part varchar(64);
alter table public.t_item add column if not exists volume int;
alter table public.t_item add column if not exists capacity int;
alter table public.t_item add column if not exists item_desc varchar(2000);
alter table public.t_item add column if not exists effect_desc varchar(2000);
alter table public.t_item add column if not exists heal_amount int;
alter table public.t_item add column if not exists weapon_damage int;
alter table public.t_item add column if not exists hand_hold_mode varchar(64);
alter table public.t_item add column if not exists stackable int;
alter table public.t_item add column if not exists is_currency int;
alter table public.t_item add column if not exists first_strike int;
alter table public.t_item add column if not exists revive_effect int;
alter table public.t_item add column if not exists attack_range int;
alter table public.t_item add column if not exists use_range int;
alter table public.t_item add column if not exists effect_range int;
alter table public.t_item add column if not exists icon_url varchar(500);
alter table public.t_item add column if not exists status varchar(64);
alter table public.t_item add column if not exists created_at timestamp;
alter table public.t_item add column if not exists updated_at timestamp;
alter table public.t_item add column if not exists reserve_1 varchar(200);
alter table public.t_item add column if not exists reserve_2 varchar(200);
alter table public.t_item add column if not exists reserve_3 varchar(200);


comment on table public.t_item is '物品（武器 / 防具 / 背包 / 消耗品 / 材料都是物品）';
comment on column public.t_item.item_id is '物品ID';
comment on column public.t_item.creator_id is '创建人（存用户表的 user_id；为空 = 本批之前创建的历史物品，只有管理员能维护；店家只能维护自己创建的物品）';
comment on column public.t_item.item_name is '物品名';
comment on column public.t_item.item_type is '物品类型：武器 / 防具 / 背包 / 消耗品 / 材料 / 货币 / 其他（取字典 ITEM_TYPE）';
comment on column public.t_item.armor_part is '防具部位：头部 / 上身 / 下身（仅防具填写，其余留空；取字典 ARMOR_PART）';
comment on column public.t_item.volume is '本物品每件占用的体积';
comment on column public.t_item.capacity is '可容纳的体积上限（仅背包类物品填写，其余留空）';
comment on column public.t_item.item_desc is '物品描述';
comment on column public.t_item.effect_desc is '效果说明（规则相关，先用文本描述）';
comment on column public.t_item.heal_amount is '使用消耗品时恢复的生命值（0 或空 = 不治疗；1~999；仅消耗品可 > 0）';
comment on column public.t_item.weapon_damage is '武器提供的伤害修正值（0 或空 = 无加成；0~999；仅武器可 > 0；契约 §44）';
comment on column public.t_item.hand_hold_mode is '手持方式：单手 / 双手（仅武器填写，其余留空；取字典 HAND_HOLD_MODE；双手武器占两个手部槽；契约 §49）';
comment on column public.t_item.stackable is '是否可以堆叠：0 不可 / 1 可';
comment on column public.t_item.is_currency is '是否货币：0 不是 / 1 是（是货币时必须体积 0、可堆叠、类型为 CURRENCY；D41）';
comment on column public.t_item.first_strike is '必然先手：0 不声明 / 1 必然先手（角色已装备该物品时先手排序排前；契约 §52）';
comment on column public.t_item.revive_effect is '是否拥有复活效果：1 有 / 0 无（只有拥有复活效果的技能与物品能给生命值归 0 的角色增加生命值；业务规则 §32）';
comment on column public.t_item.attack_range is '武器攻击距离（格；仅武器填写，其余留空；空 = 1；1~99；空手攻击距离 = 1；契约 §59）';
comment on column public.t_item.use_range is '物品使用距离（格；空 = 1；0~99；0 = 只可以作用于自身；对自身使用恒合法（距离 0）；契约 §59 / §77）';
comment on column public.t_item.effect_range is '作用距离（格；0~99；空 = 0；作用范围 = 以释放点为中心的切比雪夫距离 ≤ 作用距离的地图格；业务规则 §33）';
comment on column public.t_item.icon_url is '物品图标图片地址（可空；为空表示用默认物品图标，读取时由服务端按物品类型补默认图地址）';
comment on column public.t_item.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）';
comment on column public.t_item.created_at is '创建时间';
comment on column public.t_item.updated_at is '最后修改时间';
comment on column public.t_item.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_item.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_item.reserve_3 is '备用字段3（用途待定）';

alter table public.t_item add constraint if not exists pk_t_item primary key (item_id);

create index if not exists idx_t_item_01 on public.t_item (creator_id);

-- ======== t-map-building-cell.json ========
create table if not exists public.t_map_building_cell (
    map_building_cell_id varchar(32) not null,
    map_building_id varchar(32),
    row_no int,
    col_no int,
    cell_type varchar(64),
    passable int,
    move_cost int,
    effect_desc varchar(2000),
    is_entrance int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_map_building_cell 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_map_building_cell add column if not exists map_building_cell_id varchar(32) not null;
alter table public.t_map_building_cell add column if not exists map_building_id varchar(32);
alter table public.t_map_building_cell add column if not exists row_no int;
alter table public.t_map_building_cell add column if not exists col_no int;
alter table public.t_map_building_cell add column if not exists cell_type varchar(64);
alter table public.t_map_building_cell add column if not exists passable int;
alter table public.t_map_building_cell add column if not exists move_cost int;
alter table public.t_map_building_cell add column if not exists effect_desc varchar(2000);
alter table public.t_map_building_cell add column if not exists is_entrance int;
alter table public.t_map_building_cell add column if not exists status varchar(64);
alter table public.t_map_building_cell add column if not exists created_at timestamp;
alter table public.t_map_building_cell add column if not exists updated_at timestamp;
alter table public.t_map_building_cell add column if not exists reserve_1 varchar(200);
alter table public.t_map_building_cell add column if not exists reserve_2 varchar(200);
alter table public.t_map_building_cell add column if not exists reserve_3 varchar(200);


comment on table public.t_map_building_cell is '落位格子（建筑落位时逐格物化出来的格子；摆放那一刻从建筑复制，之后与建筑定义脱钩）';
comment on column public.t_map_building_cell.map_building_cell_id is '格子ID';
comment on column public.t_map_building_cell.map_building_id is '所属落位（存落位的 map_building_id）';
comment on column public.t_map_building_cell.row_no is '行号（地图上的绝对行号）';
comment on column public.t_map_building_cell.col_no is '列号（地图上的绝对列号）';
comment on column public.t_map_building_cell.cell_type is '格子类型（取字典 MAP_CELL_TYPE）';
comment on column public.t_map_building_cell.passable is '是否可以到达：0 不可到达 / 1 可通行';
comment on column public.t_map_building_cell.move_cost is '进入这一格消耗的体力点（不可到达的格子该值无意义）';
comment on column public.t_map_building_cell.effect_desc is '这一格的属性对战斗的影响（规则相关，先用文本描述）';
comment on column public.t_map_building_cell.is_entrance is '是否出入口：0 不是 / 1 是（物化时从建筑格子复制）';
comment on column public.t_map_building_cell.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）';
comment on column public.t_map_building_cell.created_at is '创建时间';
comment on column public.t_map_building_cell.updated_at is '最后修改时间';
comment on column public.t_map_building_cell.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_map_building_cell.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_map_building_cell.reserve_3 is '备用字段3（用途待定）';

alter table public.t_map_building_cell add constraint if not exists pk_t_map_building_cell primary key (map_building_cell_id);

create unique index if not exists uq_t_map_building_cell_coord on public.t_map_building_cell (map_building_id, row_no, col_no);

-- ======== t-map-building.json ========
create table if not exists public.t_map_building (
    map_building_id varchar(32) not null,
    map_id varchar(32),
    building_id varchar(32),
    origin_row int,
    origin_col int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_map_building 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_map_building add column if not exists map_building_id varchar(32) not null;
alter table public.t_map_building add column if not exists map_id varchar(32);
alter table public.t_map_building add column if not exists building_id varchar(32);
alter table public.t_map_building add column if not exists origin_row int;
alter table public.t_map_building add column if not exists origin_col int;
alter table public.t_map_building add column if not exists status varchar(64);
alter table public.t_map_building add column if not exists created_at timestamp;
alter table public.t_map_building add column if not exists updated_at timestamp;
alter table public.t_map_building add column if not exists reserve_1 varchar(200);
alter table public.t_map_building add column if not exists reserve_2 varchar(200);
alter table public.t_map_building add column if not exists reserve_3 varchar(200);


comment on table public.t_map_building is '建筑落位（某个建筑摆到某张地图上的一次摆放；格子由落位时物化，整栋一起被摧毁）';
comment on column public.t_map_building.map_building_id is '落位ID';
comment on column public.t_map_building.map_id is '所在地图（存地图的 map_id）';
comment on column public.t_map_building.building_id is '建筑（存建筑的 building_id）';
comment on column public.t_map_building.origin_row is '落位左上角所在行号';
comment on column public.t_map_building.origin_col is '落位左上角所在列号';
comment on column public.t_map_building.status is '状态：完好 / 已摧毁 / 已撤下（取字典 MAP_BUILDING_STATUS）';
comment on column public.t_map_building.created_at is '创建时间';
comment on column public.t_map_building.updated_at is '最后修改时间';
comment on column public.t_map_building.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_map_building.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_map_building.reserve_3 is '备用字段3（用途待定）';

alter table public.t_map_building add constraint if not exists pk_t_map_building primary key (map_building_id);

create index if not exists idx_t_map_building_01 on public.t_map_building (map_id);

create index if not exists idx_t_map_building_02 on public.t_map_building (building_id);

-- ======== t-map-cell-buff.json ========
create table if not exists public.t_map_cell_buff (
    map_cell_buff_id varchar(32) not null,
    map_cell_id varchar(32),
    map_id varchar(32),
    buff_id varchar(32),
    duration_rounds int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_map_cell_buff 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_map_cell_buff add column if not exists map_cell_buff_id varchar(32) not null;
alter table public.t_map_cell_buff add column if not exists map_cell_id varchar(32);
alter table public.t_map_cell_buff add column if not exists map_id varchar(32);
alter table public.t_map_cell_buff add column if not exists buff_id varchar(32);
alter table public.t_map_cell_buff add column if not exists duration_rounds int;
alter table public.t_map_cell_buff add column if not exists created_at timestamp;
alter table public.t_map_cell_buff add column if not exists updated_at timestamp;
alter table public.t_map_cell_buff add column if not exists reserve_1 varchar(200);
alter table public.t_map_cell_buff add column if not exists reserve_2 varchar(200);
alter table public.t_map_cell_buff add column if not exists reserve_3 varchar(200);


comment on table public.t_map_cell_buff is '地图格增减益挂靠（地图编辑期维护的模板行：一格可挂多条，同一条在同一格只能挂一份；战役建立时按章节物化成战役副本）';
comment on column public.t_map_cell_buff.map_cell_buff_id is '地图格增减益行ID';
comment on column public.t_map_cell_buff.map_cell_id is '地图格子（存地图格子的 map_cell_id）';
comment on column public.t_map_cell_buff.map_id is '所属地图（存地图的 map_id；冗余列，供按图列出与按章节物化使用）';
comment on column public.t_map_cell_buff.buff_id is '增减益定义（存增减益定义的 buff_id）';
comment on column public.t_map_cell_buff.duration_rounds is '挂在格上的持续回合（1~99，覆盖增减益定义的默认值）';
comment on column public.t_map_cell_buff.created_at is '创建时间';
comment on column public.t_map_cell_buff.updated_at is '最后修改时间';
comment on column public.t_map_cell_buff.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_map_cell_buff.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_map_cell_buff.reserve_3 is '备用字段3（用途待定）';

alter table public.t_map_cell_buff add constraint if not exists pk_t_map_cell_buff primary key (map_cell_buff_id);

create unique index if not exists uq_t_map_cell_buff on public.t_map_cell_buff (map_cell_id, buff_id);

create index if not exists idx_t_map_cell_buff_02 on public.t_map_cell_buff (map_id);

-- ======== t-map-cell.json ========
create table if not exists public.t_map_cell (
    map_cell_id varchar(32) not null,
    map_id varchar(32),
    row_no int,
    col_no int,
    cell_type varchar(64),
    passable int,
    move_cost int,
    effect_desc varchar(2000),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_map_cell 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_map_cell add column if not exists map_cell_id varchar(32) not null;
alter table public.t_map_cell add column if not exists map_id varchar(32);
alter table public.t_map_cell add column if not exists row_no int;
alter table public.t_map_cell add column if not exists col_no int;
alter table public.t_map_cell add column if not exists cell_type varchar(64);
alter table public.t_map_cell add column if not exists passable int;
alter table public.t_map_cell add column if not exists move_cost int;
alter table public.t_map_cell add column if not exists effect_desc varchar(2000);
alter table public.t_map_cell add column if not exists status varchar(64);
alter table public.t_map_cell add column if not exists created_at timestamp;
alter table public.t_map_cell add column if not exists updated_at timestamp;
alter table public.t_map_cell add column if not exists reserve_1 varchar(200);
alter table public.t_map_cell add column if not exists reserve_2 varchar(200);
alter table public.t_map_cell add column if not exists reserve_3 varchar(200);


comment on table public.t_map_cell is '地图格子（地图自身的每一格；一行一格，指落位建筑之前的地形）';
comment on column public.t_map_cell.map_cell_id is '格子ID';
comment on column public.t_map_cell.map_id is '所属地图（存地图的 map_id）';
comment on column public.t_map_cell.row_no is '行号（从 0 起）';
comment on column public.t_map_cell.col_no is '列号（从 0 起）';
comment on column public.t_map_cell.cell_type is '格子类型（取字典 MAP_CELL_TYPE）';
comment on column public.t_map_cell.passable is '是否可以到达：0 不可到达 / 1 可通行';
comment on column public.t_map_cell.move_cost is '进入这一格消耗的体力点（不可到达的格子该值无意义）';
comment on column public.t_map_cell.effect_desc is '这一格的属性对战斗的影响（规则相关，先用文本描述）';
comment on column public.t_map_cell.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）';
comment on column public.t_map_cell.created_at is '创建时间';
comment on column public.t_map_cell.updated_at is '最后修改时间';
comment on column public.t_map_cell.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_map_cell.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_map_cell.reserve_3 is '备用字段3（用途待定）';

alter table public.t_map_cell add constraint if not exists pk_t_map_cell primary key (map_cell_id);

create unique index if not exists uq_t_map_cell_coord on public.t_map_cell (map_id, row_no, col_no);

-- ======== t-map.json ========
create table if not exists public.t_map (
    map_id varchar(32) not null,
    chapter_id varchar(32),
    map_name varchar(200),
    row_count int,
    col_count int,
    map_type varchar(64),
    effect_desc varchar(2000),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_map 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_map add column if not exists map_id varchar(32) not null;
alter table public.t_map add column if not exists chapter_id varchar(32);
alter table public.t_map add column if not exists map_name varchar(200);
alter table public.t_map add column if not exists row_count int;
alter table public.t_map add column if not exists col_count int;
alter table public.t_map add column if not exists map_type varchar(64);
alter table public.t_map add column if not exists effect_desc varchar(2000);
alter table public.t_map add column if not exists status varchar(64);
alter table public.t_map add column if not exists created_at timestamp;
alter table public.t_map add column if not exists updated_at timestamp;
alter table public.t_map add column if not exists reserve_1 varchar(200);
alter table public.t_map add column if not exists reserve_2 varchar(200);
alter table public.t_map add column if not exists reserve_3 varchar(200);


comment on table public.t_map is '地图（章节的地图；n 行 × m 列的格子网格，一个章节一张地图）';
comment on column public.t_map.map_id is '地图ID';
comment on column public.t_map.chapter_id is '所属章节（存章节的 chapter_id；一个章节一张地图）';
comment on column public.t_map.map_name is '地图名';
comment on column public.t_map.row_count is '行数 n';
comment on column public.t_map.col_count is '列数 m';
comment on column public.t_map.map_type is '地图类型（取字典 MAP_TYPE）';
comment on column public.t_map.effect_desc is '地图属性对战斗的影响（规则相关，先用文本描述）';
comment on column public.t_map.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）';
comment on column public.t_map.created_at is '创建时间';
comment on column public.t_map.updated_at is '最后修改时间';
comment on column public.t_map.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_map.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_map.reserve_3 is '备用字段3（用途待定）';

alter table public.t_map add constraint if not exists pk_t_map primary key (map_id);

create unique index if not exists uq_t_map_chapter on public.t_map (chapter_id);

-- ======== t-oauth-authorization.json ========
create table if not exists public.t_oauth_authorization (
    authorization_pk varchar(32) not null,
    client_pk varchar(32),
    user_id varchar(32),
    scopes varchar(200),
    status varchar(64),
    granted_at timestamp,
    revoked_at timestamp,
    last_used_at timestamp,
    created_at timestamp,
    updated_at timestamp
);

-- 存量库修复：表 t_oauth_authorization 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_oauth_authorization add column if not exists authorization_pk varchar(32) not null;
alter table public.t_oauth_authorization add column if not exists client_pk varchar(32);
alter table public.t_oauth_authorization add column if not exists user_id varchar(32);
alter table public.t_oauth_authorization add column if not exists scopes varchar(200);
alter table public.t_oauth_authorization add column if not exists status varchar(64);
alter table public.t_oauth_authorization add column if not exists granted_at timestamp;
alter table public.t_oauth_authorization add column if not exists revoked_at timestamp;
alter table public.t_oauth_authorization add column if not exists last_used_at timestamp;
alter table public.t_oauth_authorization add column if not exists created_at timestamp;
alter table public.t_oauth_authorization add column if not exists updated_at timestamp;


comment on table public.t_oauth_authorization is 'OAuth 授权记录（一条 = 某用户同意某客户端访问的一次授权。解除授权 = 置 REVOKED 并级联吊销其令牌，不物理删除——保留谁在何时授予/解除的审计轨迹）';
comment on column public.t_oauth_authorization.authorization_pk is '授权主键（程序生成）';
comment on column public.t_oauth_authorization.client_pk is '客户端（存 T_OAUTH_CLIENT.client_pk，不是 client_id——内部主键不暴露给第三方）';
comment on column public.t_oauth_authorization.user_id is '授权人（存 T_USER.user_id）：这条授权代表「他同意了这个客户端以他的身份做事」';
comment on column public.t_oauth_authorization.scopes is '用户实际同意的权限范围（空格分隔）。可能与客户端申请的不完全一致——同意页上用户可勾选，这个字段存的是**最终同意**的那一份';
comment on column public.t_oauth_authorization.status is '状态：生效中 / 已解除（取字典 OAUTH_AUTHORIZATION_STATUS）。解除后该授权下的全部令牌立即失效，且不能再刷新';
comment on column public.t_oauth_authorization.granted_at is '授权时间（用户点「同意」的时刻）';
comment on column public.t_oauth_authorization.revoked_at is '解除时间（用户或管理员点「解除授权」的时刻）；未解除为 NULL';
comment on column public.t_oauth_authorization.last_used_at is '最后使用时间（该授权下的令牌最近一次成功调用工具的时刻）。用于「我的授权」页显示「最近使用」，也用于识别长期不用的授权';
comment on column public.t_oauth_authorization.created_at is '记录创建时间';
comment on column public.t_oauth_authorization.updated_at is '最后修改时间';

alter table public.t_oauth_authorization add constraint if not exists pk_t_oauth_authorization primary key (authorization_pk);

create index if not exists idx_t_oauth_auth_user_client on public.t_oauth_authorization (user_id, client_pk);

create index if not exists idx_t_oauth_auth_user_id on public.t_oauth_authorization (user_id);

create index if not exists idx_t_oauth_auth_client_pk on public.t_oauth_authorization (client_pk);

create index if not exists idx_t_oauth_auth_status on public.t_oauth_authorization (status);

-- ======== t-oauth-client.json ========
create table if not exists public.t_oauth_client (
    client_pk varchar(32) not null,
    client_id varchar(128),
    client_name varchar(200),
    client_secret_hash varchar(100),
    redirect_uris varchar(2000),
    grant_types varchar(200),
    scopes varchar(200),
    status varchar(64),
    registered_by varchar(64),
    created_at timestamp,
    updated_at timestamp
);

-- 存量库修复：表 t_oauth_client 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_oauth_client add column if not exists client_pk varchar(32) not null;
alter table public.t_oauth_client add column if not exists client_id varchar(128);
alter table public.t_oauth_client add column if not exists client_name varchar(200);
alter table public.t_oauth_client add column if not exists client_secret_hash varchar(100);
alter table public.t_oauth_client add column if not exists redirect_uris varchar(2000);
alter table public.t_oauth_client add column if not exists grant_types varchar(200);
alter table public.t_oauth_client add column if not exists scopes varchar(200);
alter table public.t_oauth_client add column if not exists status varchar(64);
alter table public.t_oauth_client add column if not exists registered_by varchar(64);
alter table public.t_oauth_client add column if not exists created_at timestamp;
alter table public.t_oauth_client add column if not exists updated_at timestamp;


comment on table public.t_oauth_client is 'OAuth 客户端（第三方 MCP 客户端注册到本系统的登记表；动态注册与手工登记都落这里。解除授权 = 置 DISABLED 并吊销其全部令牌，不物理删除）';
comment on column public.t_oauth_client.client_pk is '客户端主键（程序生成的内部 ID，与 OAuth 的 client_id 分开：本系统不把内部主键直接暴露给第三方）';
comment on column public.t_oauth_client.client_id is 'OAuth 客户端标识（第三方可见；动态注册时由服务端生成，全局唯一）';
comment on column public.t_oauth_client.client_name is '客户端显示名（用户在「我的授权」页看到的名字，来自注册请求的 client_name；为空时显示 client_id）';
comment on column public.t_oauth_client.client_secret_hash is '客户端密钥的加密串。**公开客户端（PKCE）为 NULL**——MCP 客户端按 OAuth 2.1 用 PKCE，本来就不该有密钥；只有「管理员手工登记的机密客户端」才有值。绝不存明文';
comment on column public.t_oauth_client.redirect_uris is '登记过的回调地址清单（JSON 数组文本，如 ["http://127.0.0.1:33333/callback"]）。授权时**必须精确匹配**其中之一，否则拒绝——这是防重定向攻击的唯一落点';
comment on column public.t_oauth_client.grant_types is '允许的授权类型（JSON 数组文本，如 ["authorization_code","refresh_token"]）；本系统只支持这两种';
comment on column public.t_oauth_client.scopes is '该客户端可申请的权限范围（空格分隔，如 "mcp"）；本系统目前只有 mcp 一个范围';
comment on column public.t_oauth_client.status is '状态：启用 / 禁用（取字典 OAUTH_CLIENT_STATUS）。禁用后：不能再发起授权、不能再换令牌，且该客户端名下全部未过期令牌立即失效（解除授权的落点）';
comment on column public.t_oauth_client.registered_by is '登记来源：动态注册 / 管理员手工（取字典 OAUTH_CLIENT_SOURCE）。动态注册=第三方自己调 /oauth2/register 得到；管理员手工=在管理页建。两者在解除授权时动作一样，只是排查来源时用得上';
comment on column public.t_oauth_client.created_at is '注册时间';
comment on column public.t_oauth_client.updated_at is '最后修改时间';

alter table public.t_oauth_client add constraint if not exists pk_t_oauth_client primary key (client_pk);

create unique index if not exists uq_t_oauth_client_client_id on public.t_oauth_client (client_id);

create index if not exists idx_t_oauth_client_status on public.t_oauth_client (status);

-- ======== t-oauth-consent-log.json ========
create table if not exists public.t_oauth_consent_log (
    consent_log_pk varchar(32) not null,
    action_type varchar(64),
    authorization_pk varchar(32),
    client_pk varchar(32),
    client_name varchar(200),
    operator_id varchar(32),
    operator_role varchar(64),
    revoked_token_count int,
    client_ip varchar(64),
    user_agent varchar(500),
    created_at timestamp
);

-- 存量库修复：表 t_oauth_consent_log 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_oauth_consent_log add column if not exists consent_log_pk varchar(32) not null;
alter table public.t_oauth_consent_log add column if not exists action_type varchar(64);
alter table public.t_oauth_consent_log add column if not exists authorization_pk varchar(32);
alter table public.t_oauth_consent_log add column if not exists client_pk varchar(32);
alter table public.t_oauth_consent_log add column if not exists client_name varchar(200);
alter table public.t_oauth_consent_log add column if not exists operator_id varchar(32);
alter table public.t_oauth_consent_log add column if not exists operator_role varchar(64);
alter table public.t_oauth_consent_log add column if not exists revoked_token_count int;
alter table public.t_oauth_consent_log add column if not exists client_ip varchar(64);
alter table public.t_oauth_consent_log add column if not exists user_agent varchar(500);
alter table public.t_oauth_consent_log add column if not exists created_at timestamp;


comment on table public.t_oauth_consent_log is 'OAuth 同意与解除留痕（谁在何时对哪个客户端点了「同意」或「解除授权」，含来源 IP 与管理员代操作。**只增不改不删**——解除授权是安全事件，必须能回答「什么时候、谁、从哪个地址」）';
comment on column public.t_oauth_consent_log.consent_log_pk is '留痕主键（程序生成）';
comment on column public.t_oauth_consent_log.action_type is '动作：同意授权 / 用户解除 / 管理员强制解除 / 客户端被管理员禁用（取字典 OAUTH_CONSENT_ACTION）';
comment on column public.t_oauth_consent_log.authorization_pk is '关联的授权（存 T_OAUTH_AUTHORIZATION.authorization_pk；同意时就是新建的那一条）';
comment on column public.t_oauth_consent_log.client_pk is '关联的客户端（冗余存一份：即使授权行被清理，也能按客户端追溯它被解除过几次）';
comment on column public.t_oauth_consent_log.client_name is '动作发生时的客户端显示名（快照）。客户端后来改名不该让历史留痕对不上当时看到的名字';
comment on column public.t_oauth_consent_log.operator_id is '操作人（存 T_USER.user_id）：用户自己解除时是本人；管理员强制解除时是管理员';
comment on column public.t_oauth_consent_log.operator_role is '操作人当时的角色（用户本人 / 管理员，取字典 USER_TYPE 的子集）。与 operator_id 冗余存，是为了回答「这次是本人还是管理员动的」';
comment on column public.t_oauth_consent_log.revoked_token_count is '本次动作连带吊销的令牌数（同意时为 0）。让审计能看出一次「解除授权」实际打掉了多少枚在用的令牌';
comment on column public.t_oauth_consent_log.client_ip is '来源 IP（取自请求；反代场景下取 X-Forwarded-For 首个地址）。安全事件留痕没有来源地址等于少一半信息';
comment on column public.t_oauth_consent_log.user_agent is '来源 User-Agent（浏览器或客户端自报串，超长截断）。用于区分「同一个人的浏览器」与「某个第三方客户端」';
comment on column public.t_oauth_consent_log.created_at is '动作时间';

alter table public.t_oauth_consent_log add constraint if not exists pk_t_oauth_consent_log primary key (consent_log_pk);

create index if not exists idx_t_oauth_consent_auth on public.t_oauth_consent_log (authorization_pk);

create index if not exists idx_t_oauth_consent_client_pk on public.t_oauth_consent_log (client_pk);

create index if not exists idx_t_oauth_consent_operator on public.t_oauth_consent_log (operator_id);

create index if not exists idx_t_oauth_consent_created_at on public.t_oauth_consent_log (created_at);

-- ======== t-oauth-token.json ========
create table if not exists public.t_oauth_token (
    token_pk varchar(32) not null,
    token_hash varchar(64),
    token_type varchar(64),
    authorization_pk varchar(32),
    user_id varchar(32),
    client_pk varchar(32),
    scopes varchar(200),
    status varchar(64),
    expires_at timestamp,
    issued_at timestamp,
    revoked_at timestamp,
    created_at timestamp
);

-- 存量库修复：表 t_oauth_token 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_oauth_token add column if not exists token_pk varchar(32) not null;
alter table public.t_oauth_token add column if not exists token_hash varchar(64);
alter table public.t_oauth_token add column if not exists token_type varchar(64);
alter table public.t_oauth_token add column if not exists authorization_pk varchar(32);
alter table public.t_oauth_token add column if not exists user_id varchar(32);
alter table public.t_oauth_token add column if not exists client_pk varchar(32);
alter table public.t_oauth_token add column if not exists scopes varchar(200);
alter table public.t_oauth_token add column if not exists status varchar(64);
alter table public.t_oauth_token add column if not exists expires_at timestamp;
alter table public.t_oauth_token add column if not exists issued_at timestamp;
alter table public.t_oauth_token add column if not exists revoked_at timestamp;
alter table public.t_oauth_token add column if not exists created_at timestamp;


comment on table public.t_oauth_token is 'OAuth 令牌登记（每一枚签发的 access / refresh 令牌一行。**存的是令牌的哈希摘要，不是令牌原文**——库被读走也无法拿去冒用。解除授权时按 authorization_pk 级联置 DISABLED）';
comment on column public.t_oauth_token.token_pk is '令牌主键（程序生成）';
comment on column public.t_oauth_token.token_hash is '令牌的 SHA-256 摘要（十六进制，64 字符）。**绝不存令牌原文**：校验时把来者令牌算一遍摘要再按本列查。用哈希而不是明文，是因为令牌就是密码——库泄露不该等于账号被接管';
comment on column public.t_oauth_token.token_type is '令牌类型：访问令牌 / 刷新令牌（取字典 OAUTH_TOKEN_TYPE）';
comment on column public.t_oauth_token.authorization_pk is '所属授权（存 T_OAUTH_AUTHORIZATION.authorization_pk）。解除授权时按这一列级联吊销：一条授权下的所有令牌一起失效';
comment on column public.t_oauth_token.user_id is '令牌代表的用户（冗余存一份，校验时免一次连表；必须与所属授权的 user_id 一致）';
comment on column public.t_oauth_token.client_pk is '令牌所属客户端（冗余存一份，客户端被禁用时按这一列批量吊销）';
comment on column public.t_oauth_token.scopes is '令牌的权限范围（空格分隔），签发时从授权复制——令牌不应获得超过其授权范围的权限';
comment on column public.t_oauth_token.status is '状态：有效 / 已失效（取字典 OAUTH_TOKEN_STATUS）。失效原因（到期 / 解除授权 / 客户端禁用 / 刷新轮换）不在这里区分，统一置「已失效」并删不删行都不影响判定';
comment on column public.t_oauth_token.expires_at is '到期时间。访问令牌默认 15 分钟、刷新令牌默认 30 天（见 app.oauth.* 配置）。到期判定以本列为准，不依赖 JWT 里的 exp';
comment on column public.t_oauth_token.issued_at is '签发时间';
comment on column public.t_oauth_token.revoked_at is '失效时间（被吊销 / 轮换 / 解除授权的时刻）；自然到期为 NULL';
comment on column public.t_oauth_token.created_at is '记录创建时间';

alter table public.t_oauth_token add constraint if not exists pk_t_oauth_token primary key (token_pk);

create unique index if not exists uq_t_oauth_token_hash on public.t_oauth_token (token_hash);

create index if not exists idx_t_oauth_token_auth on public.t_oauth_token (authorization_pk);

create index if not exists idx_t_oauth_token_user_id on public.t_oauth_token (user_id);

create index if not exists idx_t_oauth_token_client_pk on public.t_oauth_token (client_pk);

create index if not exists idx_t_oauth_token_status on public.t_oauth_token (status);

-- ======== t-operation-log.json ========
create table if not exists public.t_operation_log (
    log_id varchar(32) not null,
    operator_id varchar(32),
    action_type varchar(64),
    target_type varchar(64),
    target_id varchar(32),
    detail varchar(2000),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_operation_log 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_operation_log add column if not exists log_id varchar(32) not null;
alter table public.t_operation_log add column if not exists operator_id varchar(32);
alter table public.t_operation_log add column if not exists action_type varchar(64);
alter table public.t_operation_log add column if not exists target_type varchar(64);
alter table public.t_operation_log add column if not exists target_id varchar(32);
alter table public.t_operation_log add column if not exists detail varchar(2000);
alter table public.t_operation_log add column if not exists created_at timestamp;
alter table public.t_operation_log add column if not exists updated_at timestamp;
alter table public.t_operation_log add column if not exists reserve_1 varchar(200);
alter table public.t_operation_log add column if not exists reserve_2 varchar(200);
alter table public.t_operation_log add column if not exists reserve_3 varchar(200);


comment on table public.t_operation_log is '操作日志（关键写操作的留痕；本批只写不读，D34 仓库容量调整复用）';
comment on column public.t_operation_log.log_id is '日志ID';
comment on column public.t_operation_log.operator_id is '操作人（user_id）';
comment on column public.t_operation_log.action_type is '动作类别（取字典 OPERATION_ACTION）';
comment on column public.t_operation_log.target_type is '目标类型（如 MAP_BUILDING / WAREHOUSE / USER）';
comment on column public.t_operation_log.target_id is '目标主键（按 target_type 解释）';
comment on column public.t_operation_log.detail is '附加说明（JSON 文本：本批写 mapId / mapName / buildingName 等）';
comment on column public.t_operation_log.created_at is '创建时间（= 操作发生时间）';
comment on column public.t_operation_log.updated_at is '最后修改时间';
comment on column public.t_operation_log.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_operation_log.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_operation_log.reserve_3 is '备用字段3（用途待定）';

alter table public.t_operation_log add constraint if not exists pk_t_operation_log primary key (log_id);

create index if not exists idx_t_operation_log_01 on public.t_operation_log (target_type, target_id);

create index if not exists idx_t_operation_log_02 on public.t_operation_log (operator_id, created_at);

-- ======== t-profession-ability.json ========
create table if not exists public.t_profession_ability (
    profession_ability_id varchar(32) not null,
    profession_id varchar(32),
    ability_type varchar(64),
    ability_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_profession_ability 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_profession_ability add column if not exists profession_ability_id varchar(32) not null;
alter table public.t_profession_ability add column if not exists profession_id varchar(32);
alter table public.t_profession_ability add column if not exists ability_type varchar(64);
alter table public.t_profession_ability add column if not exists ability_id varchar(32);
alter table public.t_profession_ability add column if not exists status varchar(64);
alter table public.t_profession_ability add column if not exists created_at timestamp;
alter table public.t_profession_ability add column if not exists updated_at timestamp;
alter table public.t_profession_ability add column if not exists reserve_1 varchar(200);
alter table public.t_profession_ability add column if not exists reserve_2 varchar(200);
alter table public.t_profession_ability add column if not exists reserve_3 varchar(200);


comment on table public.t_profession_ability is '职业自带能力清单（天赋 / 技能；停用行表示「不再作为自带来源」，不物理删除）';
comment on column public.t_profession_ability.profession_ability_id is '记录ID';
comment on column public.t_profession_ability.profession_id is '职业（存职业的 profession_id）';
comment on column public.t_profession_ability.ability_type is '能力类型：TALENT 天赋 / SKILL 技能（取字典 ABILITY_TYPE）';
comment on column public.t_profession_ability.ability_id is '定义ID（按 ability_type 指向 T_TALENT.talent_id 或 T_SKILL.skill_id）';
comment on column public.t_profession_ability.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）；停用 = 不再作为自带来源';
comment on column public.t_profession_ability.created_at is '创建时间';
comment on column public.t_profession_ability.updated_at is '最后修改时间';
comment on column public.t_profession_ability.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_profession_ability.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_profession_ability.reserve_3 is '备用字段3（用途待定）';

alter table public.t_profession_ability add constraint if not exists pk_t_profession_ability primary key (profession_ability_id);

create unique index if not exists uq_t_profession_ability on public.t_profession_ability (profession_id, ability_type, ability_id);

create index if not exists idx_t_profession_ability_02 on public.t_profession_ability (ability_type, ability_id);

-- ======== t-profession-level-exp.json ========
create table if not exists public.t_profession_level_exp (
    profession_level_exp_id varchar(32) not null,
    profession_id varchar(32),
    profession_level int,
    required_exp int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_profession_level_exp 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_profession_level_exp add column if not exists profession_level_exp_id varchar(32) not null;
alter table public.t_profession_level_exp add column if not exists profession_id varchar(32);
alter table public.t_profession_level_exp add column if not exists profession_level int;
alter table public.t_profession_level_exp add column if not exists required_exp int;
alter table public.t_profession_level_exp add column if not exists status varchar(64);
alter table public.t_profession_level_exp add column if not exists created_at timestamp;
alter table public.t_profession_level_exp add column if not exists updated_at timestamp;
alter table public.t_profession_level_exp add column if not exists reserve_1 varchar(200);
alter table public.t_profession_level_exp add column if not exists reserve_2 varchar(200);
alter table public.t_profession_level_exp add column if not exists reserve_3 varchar(200);


comment on table public.t_profession_level_exp is '职业等级经验曲线（每个职业一条曲线，一行一个等级；由管理员维护）';
comment on column public.t_profession_level_exp.profession_level_exp_id is '记录ID';
comment on column public.t_profession_level_exp.profession_id is '职业（存职业表的 profession_id）';
comment on column public.t_profession_level_exp.profession_level is '职业等级';
comment on column public.t_profession_level_exp.required_exp is '从该职业等级升到下一级所需的经验值';
comment on column public.t_profession_level_exp.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）';
comment on column public.t_profession_level_exp.created_at is '创建时间';
comment on column public.t_profession_level_exp.updated_at is '最后修改时间';
comment on column public.t_profession_level_exp.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_profession_level_exp.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_profession_level_exp.reserve_3 is '备用字段3（用途待定）';

alter table public.t_profession_level_exp add constraint if not exists pk_t_profession_level_exp primary key (profession_level_exp_id);

create unique index if not exists uq_t_profession_level_exp on public.t_profession_level_exp (profession_id, profession_level);

-- ======== t-profession.json ========
create table if not exists public.t_profession (
    profession_id varchar(32) not null,
    profession_name varchar(200),
    profession_desc varchar(2000),
    skill_slot_limit int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_profession 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_profession add column if not exists profession_id varchar(32) not null;
alter table public.t_profession add column if not exists profession_name varchar(200);
alter table public.t_profession add column if not exists profession_desc varchar(2000);
alter table public.t_profession add column if not exists skill_slot_limit int;
alter table public.t_profession add column if not exists status varchar(64);
alter table public.t_profession add column if not exists created_at timestamp;
alter table public.t_profession add column if not exists updated_at timestamp;
alter table public.t_profession add column if not exists reserve_1 varchar(200);
alter table public.t_profession add column if not exists reserve_2 varchar(200);
alter table public.t_profession add column if not exists reserve_3 varchar(200);


comment on table public.t_profession is '职业（角色卡可选，带独立的职业等级与职业经验）';
comment on column public.t_profession.profession_id is '职业ID';
comment on column public.t_profession.profession_name is '职业名';
comment on column public.t_profession.profession_desc is '职业说明';
comment on column public.t_profession.skill_slot_limit is '同时装配技能的数量上限（0~99；0 = 不能装配技能；为空按 3 读）';
comment on column public.t_profession.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）';
comment on column public.t_profession.created_at is '创建时间';
comment on column public.t_profession.updated_at is '最后修改时间';
comment on column public.t_profession.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_profession.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_profession.reserve_3 is '备用字段3（用途待定）';

alter table public.t_profession add constraint if not exists pk_t_profession primary key (profession_id);

-- ======== t-race-ability.json ========
create table if not exists public.t_race_ability (
    race_ability_id varchar(32) not null,
    race_id varchar(32),
    ability_type varchar(64),
    ability_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_race_ability 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_race_ability add column if not exists race_ability_id varchar(32) not null;
alter table public.t_race_ability add column if not exists race_id varchar(32);
alter table public.t_race_ability add column if not exists ability_type varchar(64);
alter table public.t_race_ability add column if not exists ability_id varchar(32);
alter table public.t_race_ability add column if not exists status varchar(64);
alter table public.t_race_ability add column if not exists created_at timestamp;
alter table public.t_race_ability add column if not exists updated_at timestamp;
alter table public.t_race_ability add column if not exists reserve_1 varchar(200);
alter table public.t_race_ability add column if not exists reserve_2 varchar(200);
alter table public.t_race_ability add column if not exists reserve_3 varchar(200);


comment on table public.t_race_ability is '种族自带能力清单（天赋 / 技能；停用行表示「不再作为自带来源」，不物理删除）';
comment on column public.t_race_ability.race_ability_id is '记录ID';
comment on column public.t_race_ability.race_id is '种族（存种族的 race_id）';
comment on column public.t_race_ability.ability_type is '能力类型：TALENT 天赋 / SKILL 技能（取字典 ABILITY_TYPE）';
comment on column public.t_race_ability.ability_id is '定义ID（按 ability_type 指向 T_TALENT.talent_id 或 T_SKILL.skill_id）';
comment on column public.t_race_ability.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）；停用 = 不再作为自带来源';
comment on column public.t_race_ability.created_at is '创建时间';
comment on column public.t_race_ability.updated_at is '最后修改时间';
comment on column public.t_race_ability.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_race_ability.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_race_ability.reserve_3 is '备用字段3（用途待定）';

alter table public.t_race_ability add constraint if not exists pk_t_race_ability primary key (race_ability_id);

create unique index if not exists uq_t_race_ability on public.t_race_ability (race_id, ability_type, ability_id);

create index if not exists idx_t_race_ability_02 on public.t_race_ability (ability_type, ability_id);

-- ======== t-race-attr.json ========
create table if not exists public.t_race_attr (
    race_id varchar(32) not null,
    strength int,
    constitution int,
    spirit int,
    agility int,
    charm int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_race_attr 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_race_attr add column if not exists race_id varchar(32) not null;
alter table public.t_race_attr add column if not exists strength int;
alter table public.t_race_attr add column if not exists constitution int;
alter table public.t_race_attr add column if not exists spirit int;
alter table public.t_race_attr add column if not exists agility int;
alter table public.t_race_attr add column if not exists charm int;
alter table public.t_race_attr add column if not exists created_at timestamp;
alter table public.t_race_attr add column if not exists updated_at timestamp;
alter table public.t_race_attr add column if not exists reserve_1 varchar(200);
alter table public.t_race_attr add column if not exists reserve_2 varchar(200);
alter table public.t_race_attr add column if not exists reserve_3 varchar(200);


comment on table public.t_race_attr is '种族数值（五项属性的种族初始值；每种族一行，行或列为空按 0 读；由管理员维护）';
comment on column public.t_race_attr.race_id is '种族（存种族表的 race_id；一种族一行）';
comment on column public.t_race_attr.strength is '力量种族值（为空按 0 读）';
comment on column public.t_race_attr.constitution is '体质种族值（为空按 0 读）';
comment on column public.t_race_attr.spirit is '精神种族值（为空按 0 读）';
comment on column public.t_race_attr.agility is '敏捷种族值（为空按 0 读）';
comment on column public.t_race_attr.charm is '魅力种族值（为空按 0 读）';
comment on column public.t_race_attr.created_at is '创建时间';
comment on column public.t_race_attr.updated_at is '最后修改时间';
comment on column public.t_race_attr.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_race_attr.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_race_attr.reserve_3 is '备用字段3（用途待定）';

alter table public.t_race_attr add constraint if not exists pk_t_race_attr primary key (race_id);

-- ======== t-race.json ========
create table if not exists public.t_race (
    race_id varchar(32) not null,
    race_name varchar(200),
    race_desc varchar(2000),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_race 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_race add column if not exists race_id varchar(32) not null;
alter table public.t_race add column if not exists race_name varchar(200);
alter table public.t_race add column if not exists race_desc varchar(2000);
alter table public.t_race add column if not exists status varchar(64);
alter table public.t_race add column if not exists created_at timestamp;
alter table public.t_race add column if not exists updated_at timestamp;
alter table public.t_race add column if not exists reserve_1 varchar(200);
alter table public.t_race add column if not exists reserve_2 varchar(200);
alter table public.t_race add column if not exists reserve_3 varchar(200);


comment on table public.t_race is '种族（角色卡可选的种族定义）';
comment on column public.t_race.race_id is '种族ID';
comment on column public.t_race.race_name is '种族名';
comment on column public.t_race.race_desc is '种族说明';
comment on column public.t_race.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）';
comment on column public.t_race.created_at is '创建时间';
comment on column public.t_race.updated_at is '最后修改时间';
comment on column public.t_race.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_race.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_race.reserve_3 is '备用字段3（用途待定）';

alter table public.t_race add constraint if not exists pk_t_race primary key (race_id);

-- ======== t-rule-book.json ========
create table if not exists public.t_rule_book (
    rule_book_id varchar(32) not null,
    book_name varchar(200),
    book_desc varchar(1000),
    edition varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_rule_book 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_rule_book add column if not exists rule_book_id varchar(32) not null;
alter table public.t_rule_book add column if not exists book_name varchar(200);
alter table public.t_rule_book add column if not exists book_desc varchar(1000);
alter table public.t_rule_book add column if not exists edition varchar(64);
alter table public.t_rule_book add column if not exists created_at timestamp;
alter table public.t_rule_book add column if not exists updated_at timestamp;
alter table public.t_rule_book add column if not exists reserve_1 varchar(200);
alter table public.t_rule_book add column if not exists reserve_2 varchar(200);
alter table public.t_rule_book add column if not exists reserve_3 varchar(200);


comment on table public.t_rule_book is '规则书（系统内置的规则手册书籍，启动时由内置正文幂等入库）';
comment on column public.t_rule_book.rule_book_id is '规则书ID';
comment on column public.t_rule_book.book_name is '书名';
comment on column public.t_rule_book.book_desc is '书籍简介（封面页展示）';
comment on column public.t_rule_book.edition is '版本标识（如「2026-12-18 现行版」）';
comment on column public.t_rule_book.created_at is '创建时间';
comment on column public.t_rule_book.updated_at is '最后修改时间';
comment on column public.t_rule_book.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_rule_book.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_rule_book.reserve_3 is '备用字段3（用途待定）';

alter table public.t_rule_book add constraint if not exists pk_t_rule_book primary key (rule_book_id);

-- ======== t-rule-chapter.json ========
create table if not exists public.t_rule_chapter (
    rule_chapter_id varchar(32) not null,
    rule_book_id varchar(32),
    parent_id varchar(32),
    chapter_no varchar(32),
    chapter_title varchar(200),
    chapter_content varchar(20000),
    sort_no int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_rule_chapter 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_rule_chapter add column if not exists rule_chapter_id varchar(32) not null;
alter table public.t_rule_chapter add column if not exists rule_book_id varchar(32);
alter table public.t_rule_chapter add column if not exists parent_id varchar(32);
alter table public.t_rule_chapter add column if not exists chapter_no varchar(32);
alter table public.t_rule_chapter add column if not exists chapter_title varchar(200);
alter table public.t_rule_chapter add column if not exists chapter_content varchar(20000);
alter table public.t_rule_chapter add column if not exists sort_no int;
alter table public.t_rule_chapter add column if not exists created_at timestamp;
alter table public.t_rule_chapter add column if not exists updated_at timestamp;
alter table public.t_rule_chapter add column if not exists reserve_1 varchar(200);
alter table public.t_rule_chapter add column if not exists reserve_2 varchar(200);
alter table public.t_rule_chapter add column if not exists reserve_3 varchar(200);


comment on table public.t_rule_chapter is '规则书章节（卷级目录节点 + 可阅读的章节点，两级树）';
comment on column public.t_rule_chapter.rule_chapter_id is '规则章节ID';
comment on column public.t_rule_chapter.rule_book_id is '所属规则书（存规则书的 rule_book_id）';
comment on column public.t_rule_chapter.parent_id is '上级章节ID（为空 = 卷级目录节点；非空 = 该卷下可阅读的章，存所属卷的 rule_chapter_id）';
comment on column public.t_rule_chapter.chapter_no is '章节编号文案（如「第一卷」「第一章」）';
comment on column public.t_rule_chapter.chapter_title is '章节标题';
comment on column public.t_rule_chapter.chapter_content is '章节正文（Markdown 子集；卷级目录节点为空）';
comment on column public.t_rule_chapter.sort_no is '排序号（同级内从小到大）';
comment on column public.t_rule_chapter.created_at is '创建时间';
comment on column public.t_rule_chapter.updated_at is '最后修改时间';
comment on column public.t_rule_chapter.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_rule_chapter.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_rule_chapter.reserve_3 is '备用字段3（用途待定）';

alter table public.t_rule_chapter add constraint if not exists pk_t_rule_chapter primary key (rule_chapter_id);

create index if not exists idx_rule_chapter_tree on public.t_rule_chapter (rule_book_id, parent_id, sort_no);

-- ======== t-scenario-forbidden.json ========
create table if not exists public.t_scenario_forbidden (
    scenario_forbidden_id varchar(32) not null,
    scenario_id varchar(32),
    forbidden_type varchar(64),
    target_id varchar(32),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_scenario_forbidden 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_scenario_forbidden add column if not exists scenario_forbidden_id varchar(32) not null;
alter table public.t_scenario_forbidden add column if not exists scenario_id varchar(32);
alter table public.t_scenario_forbidden add column if not exists forbidden_type varchar(64);
alter table public.t_scenario_forbidden add column if not exists target_id varchar(32);
alter table public.t_scenario_forbidden add column if not exists created_at timestamp;
alter table public.t_scenario_forbidden add column if not exists updated_at timestamp;
alter table public.t_scenario_forbidden add column if not exists reserve_1 varchar(200);
alter table public.t_scenario_forbidden add column if not exists reserve_2 varchar(200);
alter table public.t_scenario_forbidden add column if not exists reserve_3 varchar(200);


comment on table public.t_scenario_forbidden is '剧本的禁用清单（不可使用的技能 / 不可使用的天赋 / 不可携带的物品；拉角色进战役时按它拦截；D92）';
comment on column public.t_scenario_forbidden.scenario_forbidden_id is '禁用清单行ID';
comment on column public.t_scenario_forbidden.scenario_id is '剧本ID（T_SCENARIO）';
comment on column public.t_scenario_forbidden.forbidden_type is '禁用类型：技能 / 天赋 / 物品（取字典 FORBIDDEN_TYPE；物品含装备、消耗品、材料、货币等全部物品类型）';
comment on column public.t_scenario_forbidden.target_id is '被禁用的定义ID（按 forbidden_type 指向 T_SKILL.skill_id / T_TALENT.talent_id / T_ITEM.item_id）';
comment on column public.t_scenario_forbidden.created_at is '创建时间';
comment on column public.t_scenario_forbidden.updated_at is '最后修改时间';
comment on column public.t_scenario_forbidden.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_scenario_forbidden.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_scenario_forbidden.reserve_3 is '备用字段3（用途待定）';

alter table public.t_scenario_forbidden add constraint if not exists pk_t_scenario_forbidden primary key (scenario_forbidden_id);

create unique index if not exists uq_t_scenario_forbidden on public.t_scenario_forbidden (scenario_id, forbidden_type, target_id);

create index if not exists idx_t_scenario_forbidden_02 on public.t_scenario_forbidden (scenario_id, forbidden_type);

-- ======== t-scenario-share.json ========
create table if not exists public.t_scenario_share (
    share_id varchar(32) not null,
    scenario_id varchar(32),
    from_user_id varchar(32),
    to_user_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_scenario_share 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_scenario_share add column if not exists share_id varchar(32) not null;
alter table public.t_scenario_share add column if not exists scenario_id varchar(32);
alter table public.t_scenario_share add column if not exists from_user_id varchar(32);
alter table public.t_scenario_share add column if not exists to_user_id varchar(32);
alter table public.t_scenario_share add column if not exists status varchar(64);
alter table public.t_scenario_share add column if not exists created_at timestamp;
alter table public.t_scenario_share add column if not exists updated_at timestamp;
alter table public.t_scenario_share add column if not exists reserve_1 varchar(200);
alter table public.t_scenario_share add column if not exists reserve_2 varchar(200);
alter table public.t_scenario_share add column if not exists reserve_3 varchar(200);


comment on table public.t_scenario_share is '剧本分享（作者把剧本授权给别的店家上架）';
comment on column public.t_scenario_share.share_id is '分享记录ID';
comment on column public.t_scenario_share.scenario_id is '被分享的剧本（存剧本的 scenario_id）';
comment on column public.t_scenario_share.from_user_id is '分享者（存用户表的 user_id，通常就是剧本作者）';
comment on column public.t_scenario_share.to_user_id is '接收者（存用户表的 user_id；拿到后可上架到自己书架）';
comment on column public.t_scenario_share.status is '状态：有效 / 已撤回（取字典 SHARE_STATUS）';
comment on column public.t_scenario_share.created_at is '创建时间';
comment on column public.t_scenario_share.updated_at is '最后修改时间';
comment on column public.t_scenario_share.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_scenario_share.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_scenario_share.reserve_3 is '备用字段3（用途待定）';

alter table public.t_scenario_share add constraint if not exists pk_t_scenario_share primary key (share_id);

create index if not exists idx_t_scenario_share_01 on public.t_scenario_share (to_user_id);

create unique index if not exists uq_t_scenario_share on public.t_scenario_share (scenario_id, to_user_id);

-- ======== t-scenario-worldview-snapshot.json ========
create table if not exists public.t_scenario_worldview_snapshot (
    snapshot_id varchar(32) not null,
    scenario_id varchar(32),
    worldview_id varchar(32),
    worldview_title varchar(200),
    worldview_content varchar(20000),
    creator_id varchar(32),
    worldview_updated_at timestamp,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_scenario_worldview_snapshot 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_scenario_worldview_snapshot add column if not exists snapshot_id varchar(32) not null;
alter table public.t_scenario_worldview_snapshot add column if not exists scenario_id varchar(32);
alter table public.t_scenario_worldview_snapshot add column if not exists worldview_id varchar(32);
alter table public.t_scenario_worldview_snapshot add column if not exists worldview_title varchar(200);
alter table public.t_scenario_worldview_snapshot add column if not exists worldview_content varchar(20000);
alter table public.t_scenario_worldview_snapshot add column if not exists creator_id varchar(32);
alter table public.t_scenario_worldview_snapshot add column if not exists worldview_updated_at timestamp;
alter table public.t_scenario_worldview_snapshot add column if not exists created_at timestamp;
alter table public.t_scenario_worldview_snapshot add column if not exists updated_at timestamp;
alter table public.t_scenario_worldview_snapshot add column if not exists reserve_1 varchar(200);
alter table public.t_scenario_worldview_snapshot add column if not exists reserve_2 varchar(200);
alter table public.t_scenario_worldview_snapshot add column if not exists reserve_3 varchar(200);


comment on table public.t_scenario_worldview_snapshot is '剧本世界观快照（剧本首次发布时抄一份；之后世界观怎么改都不影响已发布剧本，剧本回退草稿也不解冻）';
comment on column public.t_scenario_worldview_snapshot.snapshot_id is '快照ID';
comment on column public.t_scenario_worldview_snapshot.scenario_id is '所属剧本（存剧本的 scenario_id；一个剧本最多一份快照，唯一）';
comment on column public.t_scenario_worldview_snapshot.worldview_id is '快照来源世界观（存世界观的 worldview_id）';
comment on column public.t_scenario_worldview_snapshot.worldview_title is '快照时的标题';
comment on column public.t_scenario_worldview_snapshot.worldview_content is '快照时的正文（纯文本，允许 Markdown）';
comment on column public.t_scenario_worldview_snapshot.creator_id is '快照时的世界观创建者（存 user_id）';
comment on column public.t_scenario_worldview_snapshot.worldview_updated_at is '快照时的版本时间（= 快照那一刻世界观的 updated_at）';
comment on column public.t_scenario_worldview_snapshot.created_at is '创建时间（= 剧本发布时刻）';
comment on column public.t_scenario_worldview_snapshot.updated_at is '最后修改时间';
comment on column public.t_scenario_worldview_snapshot.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_scenario_worldview_snapshot.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_scenario_worldview_snapshot.reserve_3 is '备用字段3（用途待定）';

alter table public.t_scenario_worldview_snapshot add constraint if not exists pk_t_scenario_worldview_snapshot primary key (snapshot_id);

create unique index if not exists uq_t_scenario_worldview_snapshot on public.t_scenario_worldview_snapshot (scenario_id);

create index if not exists idx_t_scenario_worldview_snapshot_02 on public.t_scenario_worldview_snapshot (worldview_id);

-- ======== t-scenario.json ========
create table if not exists public.t_scenario (
    scenario_id varchar(32) not null,
    scenario_name varchar(200),
    scenario_summary varchar(1000),
    cover_url varchar(500),
    worldview_id varchar(32),
    creator_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_scenario 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_scenario add column if not exists scenario_id varchar(32) not null;
alter table public.t_scenario add column if not exists scenario_name varchar(200);
alter table public.t_scenario add column if not exists scenario_summary varchar(1000);
alter table public.t_scenario add column if not exists cover_url varchar(500);
alter table public.t_scenario add column if not exists worldview_id varchar(32);
alter table public.t_scenario add column if not exists creator_id varchar(32);
alter table public.t_scenario add column if not exists status varchar(64);
alter table public.t_scenario add column if not exists created_at timestamp;
alter table public.t_scenario add column if not exists updated_at timestamp;
alter table public.t_scenario add column if not exists reserve_1 varchar(200);
alter table public.t_scenario add column if not exists reserve_2 varchar(200);
alter table public.t_scenario add column if not exists reserve_3 varchar(200);


comment on table public.t_scenario is '剧本（多个章节构成一个剧本）';
comment on column public.t_scenario.scenario_id is '剧本ID';
comment on column public.t_scenario.scenario_name is '剧本名';
comment on column public.t_scenario.scenario_summary is '剧本简介';
comment on column public.t_scenario.cover_url is '剧本封面图片地址（可空；为空表示用默认封面，读取时由服务端补默认图地址）';
comment on column public.t_scenario.worldview_id is '挂载的世界观（可空；存世界观的 worldview_id。首次发布时锁死，回退草稿也不解冻）';
comment on column public.t_scenario.creator_id is '创建人（存用户表里的 user_id）';
comment on column public.t_scenario.status is '状态：草稿 / 已发布 / 已归档（取字典 SCENARIO_STATUS）';
comment on column public.t_scenario.created_at is '创建时间';
comment on column public.t_scenario.updated_at is '最后修改时间';
comment on column public.t_scenario.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_scenario.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_scenario.reserve_3 is '备用字段3（用途待定）';

alter table public.t_scenario add constraint if not exists pk_t_scenario primary key (scenario_id);

create index if not exists idx_t_scenario_01 on public.t_scenario (creator_id);

-- ======== t-schema-version.json ========
create table if not exists public.t_schema_version (
    version varchar(32) not null,
    description varchar(500),
    script_name varchar(255),
    checksum varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_schema_version 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_schema_version add column if not exists version varchar(32) not null;
alter table public.t_schema_version add column if not exists description varchar(500);
alter table public.t_schema_version add column if not exists script_name varchar(255);
alter table public.t_schema_version add column if not exists checksum varchar(64);
alter table public.t_schema_version add column if not exists created_at timestamp;
alter table public.t_schema_version add column if not exists updated_at timestamp;
alter table public.t_schema_version add column if not exists reserve_1 varchar(200);
alter table public.t_schema_version add column if not exists reserve_2 varchar(200);
alter table public.t_schema_version add column if not exists reserve_3 varchar(200);


comment on table public.t_schema_version is '数据库结构迁移历史（自建轻量迁移器的版本台账；只增不改，每个已应用的迁移一行）';
comment on column public.t_schema_version.version is '迁移版本号（V1、V2…；按版本数字升序执行）';
comment on column public.t_schema_version.description is '迁移说明（取自脚本文件名）';
comment on column public.t_schema_version.script_name is '迁移脚本文件名（db/migration 下的 V{n}__{name}.sql）';
comment on column public.t_schema_version.checksum is '脚本内容 SHA-256 校验和（防止已执行的迁移脚本被改写）';
comment on column public.t_schema_version.created_at is '应用时间（首次登记时间）';
comment on column public.t_schema_version.updated_at is '最后修改时间（历史行只增不改，与 created_at 同值）';
comment on column public.t_schema_version.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_schema_version.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_schema_version.reserve_3 is '备用字段3（用途待定）';

alter table public.t_schema_version add constraint if not exists pk_t_schema_version primary key (version);

-- ======== t-session-attendance.json ========
create table if not exists public.t_session_attendance (
    attendance_id varchar(32) not null,
    session_id varchar(32),
    user_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_session_attendance 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_session_attendance add column if not exists attendance_id varchar(32) not null;
alter table public.t_session_attendance add column if not exists session_id varchar(32);
alter table public.t_session_attendance add column if not exists user_id varchar(32);
alter table public.t_session_attendance add column if not exists status varchar(64);
alter table public.t_session_attendance add column if not exists created_at timestamp;
alter table public.t_session_attendance add column if not exists updated_at timestamp;
alter table public.t_session_attendance add column if not exists reserve_1 varchar(200);
alter table public.t_session_attendance add column if not exists reserve_2 varchar(200);
alter table public.t_session_attendance add column if not exists reserve_3 varchar(200);


comment on table public.t_session_attendance is '出勤（场次 × 玩家）';
comment on column public.t_session_attendance.attendance_id is '出勤记录ID';
comment on column public.t_session_attendance.session_id is '所属场次（存场次的 session_id）';
comment on column public.t_session_attendance.user_id is '玩家（存用户表的 user_id）';
comment on column public.t_session_attendance.status is '出勤状态：到场 / 迟到 / 缺席 / 请假（取字典 ATTENDANCE_STATUS）';
comment on column public.t_session_attendance.created_at is '创建时间';
comment on column public.t_session_attendance.updated_at is '最后修改时间';
comment on column public.t_session_attendance.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_session_attendance.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_session_attendance.reserve_3 is '备用字段3（用途待定）';

alter table public.t_session_attendance add constraint if not exists pk_t_session_attendance primary key (attendance_id);

create index if not exists idx_t_session_attendance_01 on public.t_session_attendance (user_id);

create unique index if not exists uq_t_session_attendance on public.t_session_attendance (session_id, user_id);

-- ======== t-session.json ========
create table if not exists public.t_session (
    session_id varchar(32) not null,
    campaign_id varchar(32),
    session_no int,
    progress_chapter_id varchar(32),
    planned_start_at timestamp,
    planned_end_at timestamp,
    actual_start_at timestamp,
    actual_end_at timestamp,
    status varchar(64),
    summary varchar(2000),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_session 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_session add column if not exists session_id varchar(32) not null;
alter table public.t_session add column if not exists campaign_id varchar(32);
alter table public.t_session add column if not exists session_no int;
alter table public.t_session add column if not exists progress_chapter_id varchar(32);
alter table public.t_session add column if not exists planned_start_at timestamp;
alter table public.t_session add column if not exists planned_end_at timestamp;
alter table public.t_session add column if not exists actual_start_at timestamp;
alter table public.t_session add column if not exists actual_end_at timestamp;
alter table public.t_session add column if not exists status varchar(64);
alter table public.t_session add column if not exists summary varchar(2000);
alter table public.t_session add column if not exists created_at timestamp;
alter table public.t_session add column if not exists updated_at timestamp;
alter table public.t_session add column if not exists reserve_1 varchar(200);
alter table public.t_session add column if not exists reserve_2 varchar(200);
alter table public.t_session add column if not exists reserve_3 varchar(200);


comment on table public.t_session is '场次（一次实际开团）';
comment on column public.t_session.session_id is '场次ID';
comment on column public.t_session.campaign_id is '所属战役（存战役的 campaign_id）';
comment on column public.t_session.session_no is '本战役的第几场';
comment on column public.t_session.progress_chapter_id is '本场结束时跑到哪一章（存章节的 chapter_id；未推进留空）——进度的唯一真源';
comment on column public.t_session.planned_start_at is '计划开始时间';
comment on column public.t_session.planned_end_at is '计划结束时间';
comment on column public.t_session.actual_start_at is '实际开始时间（未开团留空）';
comment on column public.t_session.actual_end_at is '实际结束时间（未结束留空）';
comment on column public.t_session.status is '状态：计划中 / 已结束 / 已取消（取字典 SESSION_STATUS）';
comment on column public.t_session.summary is '本场纪要：这一场发生了什么';
comment on column public.t_session.created_at is '创建时间';
comment on column public.t_session.updated_at is '最后修改时间';
comment on column public.t_session.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_session.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_session.reserve_3 is '备用字段3（用途待定）';

alter table public.t_session add constraint if not exists pk_t_session primary key (session_id);

create unique index if not exists uq_t_session_campaign_no on public.t_session (campaign_id, session_no);

create index if not exists idx_t_session_02 on public.t_session (planned_start_at);

-- ======== t-shop-group.json ========
create table if not exists public.t_shop_group (
    group_id varchar(32) not null,
    group_name varchar(200),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_shop_group 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_shop_group add column if not exists group_id varchar(32) not null;
alter table public.t_shop_group add column if not exists group_name varchar(200);
alter table public.t_shop_group add column if not exists status varchar(64);
alter table public.t_shop_group add column if not exists created_at timestamp;
alter table public.t_shop_group add column if not exists updated_at timestamp;
alter table public.t_shop_group add column if not exists reserve_1 varchar(200);
alter table public.t_shop_group add column if not exists reserve_2 varchar(200);
alter table public.t_shop_group add column if not exists reserve_3 varchar(200);


comment on table public.t_shop_group is '店家分组（管理员维护；注册与建店家必须选组；组名唯一，停用组也占名）';
comment on column public.t_shop_group.group_id is '分组ID';
comment on column public.t_shop_group.group_name is '分组名（唯一；停用组也占名）';
comment on column public.t_shop_group.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）';
comment on column public.t_shop_group.created_at is '创建时间';
comment on column public.t_shop_group.updated_at is '最后修改时间';
comment on column public.t_shop_group.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_shop_group.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_shop_group.reserve_3 is '备用字段3（用途待定）';

alter table public.t_shop_group add constraint if not exists pk_t_shop_group primary key (group_id);

create unique index if not exists uq_t_shop_group_group_name on public.t_shop_group (group_name);

-- ======== t-skill-buff.json ========
create table if not exists public.t_skill_buff (
    skill_buff_id varchar(32) not null,
    skill_id varchar(32),
    buff_id varchar(32),
    duration_rounds int,
    target_type varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_skill_buff 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_skill_buff add column if not exists skill_buff_id varchar(32) not null;
alter table public.t_skill_buff add column if not exists skill_id varchar(32);
alter table public.t_skill_buff add column if not exists buff_id varchar(32);
alter table public.t_skill_buff add column if not exists duration_rounds int;
alter table public.t_skill_buff add column if not exists target_type varchar(64);
alter table public.t_skill_buff add column if not exists created_at timestamp;
alter table public.t_skill_buff add column if not exists updated_at timestamp;
alter table public.t_skill_buff add column if not exists reserve_1 varchar(200);
alter table public.t_skill_buff add column if not exists reserve_2 varchar(200);
alter table public.t_skill_buff add column if not exists reserve_3 varchar(200);


comment on table public.t_skill_buff is '技能增减益行（一个技能零个及以上行；一行 = 一个增减益 + 作用回合数 + 作用对象；战役内施放 / 回合开始时由增减益管理器挂到角色身上）';
comment on column public.t_skill_buff.skill_buff_id is '技能增减益行ID';
comment on column public.t_skill_buff.skill_id is '所属技能（存技能的 skill_id；一个技能零个及以上增减益行）';
comment on column public.t_skill_buff.buff_id is '增减益定义（存增减益定义的 buff_id）';
comment on column public.t_skill_buff.duration_rounds is '作用回合数（正整数；空 / NULL 按 1 读；-1 = 无限回合，只有「作用对象 = 自身且技能类型 = 被动」允许）';
comment on column public.t_skill_buff.target_type is '作用对象：自身 / 被施放对象（取字典 SKILL_BUFF_TARGET；自身挂到施放者，被施放对象挂到目标；业务规则 §35 R5 / R6）';
comment on column public.t_skill_buff.created_at is '创建时间';
comment on column public.t_skill_buff.updated_at is '最后修改时间';
comment on column public.t_skill_buff.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_skill_buff.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_skill_buff.reserve_3 is '备用字段3（用途待定）';

alter table public.t_skill_buff add constraint if not exists pk_t_skill_buff primary key (skill_buff_id);

create unique index if not exists uq_t_skill_buff on public.t_skill_buff (skill_id, buff_id, target_type);

create index if not exists idx_t_skill_buff_02 on public.t_skill_buff (skill_id);

-- ======== t-skill-cost.json ========
create table if not exists public.t_skill_cost (
    skill_cost_id varchar(32) not null,
    skill_id varchar(32),
    cost_type varchar(64),
    cost_amount int,
    amount_mode varchar(16),
    item_id varchar(32),
    item_type varchar(64),
    sort_no int,
    created_at timestamp,
    updated_at timestamp
);

-- 存量库修复：表 t_skill_cost 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_skill_cost add column if not exists skill_cost_id varchar(32) not null;
alter table public.t_skill_cost add column if not exists skill_id varchar(32);
alter table public.t_skill_cost add column if not exists cost_type varchar(64);
alter table public.t_skill_cost add column if not exists cost_amount int;
alter table public.t_skill_cost add column if not exists amount_mode varchar(16);
alter table public.t_skill_cost add column if not exists item_id varchar(32);
alter table public.t_skill_cost add column if not exists item_type varchar(64);
alter table public.t_skill_cost add column if not exists sort_no int;
alter table public.t_skill_cost add column if not exists created_at timestamp;
alter table public.t_skill_cost add column if not exists updated_at timestamp;


comment on table public.t_skill_cost is '技能消耗明细（一个技能可以挂多条消耗：生命值 / 精神值 / 职业点 / 心灵点 / 物品；施放时逐条扣减；契约 §39.6）';
comment on column public.t_skill_cost.skill_cost_id is '技能消耗行ID';
comment on column public.t_skill_cost.skill_id is '技能ID（指向 T_SKILL.skill_id）';
comment on column public.t_skill_cost.cost_type is '消耗类型（取字典 SKILL_COST_TYPE：生命值 / 精神值 / 职业点 / 心灵点 / 物品）';
comment on column public.t_skill_cost.cost_amount is '每次施放消耗的数量：amount_mode = FIXED 时 1~999；= PERCENT 时是百分比 1~100';
comment on column public.t_skill_cost.amount_mode is '数量口径（取字典 SKILL_COST_MODE：FIXED 固定数量 / PERCENT 按上限比例；只有生命值 / 精神值允许 PERCENT，为空按 FIXED 读）';
comment on column public.t_skill_cost.item_id is '按具体物品消耗时填的物品ID（指向 T_ITEM.item_id；cost_type = ITEM 且按具体物品时必填，其余为空）';
comment on column public.t_skill_cost.item_type is '按物品类型消耗时填的类型（取字典 ITEM_TYPE；cost_type = ITEM 且按类型时必填，其余为空；与 item_id 二选一）';
comment on column public.t_skill_cost.sort_no is '排序号（保存时按提交顺序重排 0 起；列表与详情按它升序展示）';
comment on column public.t_skill_cost.created_at is '创建时间';
comment on column public.t_skill_cost.updated_at is '最后修改时间';

alter table public.t_skill_cost add constraint if not exists pk_t_skill_cost primary key (skill_cost_id);

create index if not exists idx_t_skill_cost_01 on public.t_skill_cost (skill_id);

-- ======== t-skill-price.json ========
create table if not exists public.t_skill_price (
    skill_price_id varchar(32) not null,
    shop_id varchar(32),
    skill_id varchar(32),
    currency_item_id varchar(32),
    price int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_skill_price 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_skill_price add column if not exists skill_price_id varchar(32) not null;
alter table public.t_skill_price add column if not exists shop_id varchar(32);
alter table public.t_skill_price add column if not exists skill_id varchar(32);
alter table public.t_skill_price add column if not exists currency_item_id varchar(32);
alter table public.t_skill_price add column if not exists price int;
alter table public.t_skill_price add column if not exists status varchar(64);
alter table public.t_skill_price add column if not exists created_at timestamp;
alter table public.t_skill_price add column if not exists updated_at timestamp;
alter table public.t_skill_price add column if not exists reserve_1 varchar(200);
alter table public.t_skill_price add column if not exists reserve_2 varchar(200);
alter table public.t_skill_price add column if not exists reserve_3 varchar(200);


comment on table public.t_skill_price is '技能价格表（技能 × 货币物品 → 单价；店家只能维护自己名下技能与自己的价；商城取本组最低价；D91）';
comment on column public.t_skill_price.skill_price_id is '价格行ID';
comment on column public.t_skill_price.shop_id is '店家（存用户表的 user_id，必须是 SHOP 账号；管理员定价时为管理员账号 = 平台直售、对所有组可见）';
comment on column public.t_skill_price.skill_id is '技能ID（T_SKILL）';
comment on column public.t_skill_price.currency_item_id is '货币物品ID（T_ITEM，is_currency = 1）';
comment on column public.t_skill_price.price is '单价（正整数，单位 = 该货币物品的数量）';
comment on column public.t_skill_price.status is '状态：启用 / 停用（取字典 ENABLE_STATUS；停用 = 下架，行保留不物理删除）';
comment on column public.t_skill_price.created_at is '创建时间';
comment on column public.t_skill_price.updated_at is '最后修改时间';
comment on column public.t_skill_price.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_skill_price.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_skill_price.reserve_3 is '备用字段3（用途待定）';

alter table public.t_skill_price add constraint if not exists pk_t_skill_price primary key (skill_price_id);

create unique index if not exists uq_t_skill_price_01 on public.t_skill_price (shop_id, skill_id, currency_item_id);

create index if not exists idx_t_skill_price_02 on public.t_skill_price (skill_id, currency_item_id);

-- ======== t-skill.json ========
create table if not exists public.t_skill (
    skill_id varchar(32) not null,
    creator_id varchar(32),
    skill_name varchar(200),
    skill_desc varchar(2000),
    skill_type varchar(64),
    damage_value int,
    effect_desc varchar(2000),
    cost_desc varchar(500),
    buff_duration_rounds int,
    cooldown_rounds int,
    first_strike int,
    revive_effect int,
    use_range int,
    effect_range int,
    range_type varchar(64),
    icon_url varchar(500),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_skill 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_skill add column if not exists skill_id varchar(32) not null;
alter table public.t_skill add column if not exists creator_id varchar(32);
alter table public.t_skill add column if not exists skill_name varchar(200);
alter table public.t_skill add column if not exists skill_desc varchar(2000);
alter table public.t_skill add column if not exists skill_type varchar(64);
alter table public.t_skill add column if not exists damage_value int;
alter table public.t_skill add column if not exists effect_desc varchar(2000);
alter table public.t_skill add column if not exists cost_desc varchar(500);
alter table public.t_skill add column if not exists buff_duration_rounds int;
alter table public.t_skill add column if not exists cooldown_rounds int;
alter table public.t_skill add column if not exists first_strike int;
alter table public.t_skill add column if not exists revive_effect int;
alter table public.t_skill add column if not exists use_range int;
alter table public.t_skill add column if not exists effect_range int;
alter table public.t_skill add column if not exists range_type varchar(64);
alter table public.t_skill add column if not exists icon_url varchar(500);
alter table public.t_skill add column if not exists status varchar(64);
alter table public.t_skill add column if not exists created_at timestamp;
alter table public.t_skill add column if not exists updated_at timestamp;
alter table public.t_skill add column if not exists reserve_1 varchar(200);
alter table public.t_skill add column if not exists reserve_2 varchar(200);
alter table public.t_skill add column if not exists reserve_3 varchar(200);


comment on table public.t_skill is '技能（角色身上的技能定义；技能可拆装）';
comment on column public.t_skill.skill_id is '技能ID';
comment on column public.t_skill.creator_id is '创建人（存用户表的 user_id；为空 = 管理员创建、或本列之前的历史技能，只有管理员能维护；店家只能维护自己创建的技能）';
comment on column public.t_skill.skill_name is '技能名';
comment on column public.t_skill.skill_desc is '技能描述';
comment on column public.t_skill.skill_type is '技能类型码值（取字典 SKILL_TYPE：主动 / 被动；技能不再有等级）';
comment on column public.t_skill.damage_value is '技能基础伤害（0~999；0 = 无基础伤害；只在「技能伤害」行动里作为基础伤害加入公式，施放增益不产伤害）';
comment on column public.t_skill.effect_desc is '效果说明（规则相关，先用文本描述）';
comment on column public.t_skill.cost_desc is '消耗说明（自由文本备注；数值消耗见 T_SKILL_COST，不参与自动扣除）';
comment on column public.t_skill.buff_duration_rounds is '施放后增益的持续回合数（0 或空 = 不产生增益；1~99；战斗内施放时生效，回合开始时递减）';
comment on column public.t_skill.cooldown_rounds is '冷却时长（回合；0 = 不冷却、可以连续施放；1 = 下一个战役回合才能再次施放；按角色各自计算——同一技能在不同角色之间互不影响）';
comment on column public.t_skill.first_strike is '必然先手：0 不声明 / 1 必然先手（角色已装配该技能时先手排序排前；主动 / 被动都算；契约 §52）';
comment on column public.t_skill.revive_effect is '是否拥有复活效果：1 有 / 0 无（只有拥有复活效果的技能与物品能给生命值归 0 的角色增加生命值；业务规则 §32）';
comment on column public.t_skill.use_range is '技能释放距离（格；空 = 1；0~99；0 = 只可以作用于自身；对自身施放恒合法（距离 0）；契约 §59 / §77）';
comment on column public.t_skill.effect_range is '作用距离（格；0~99；空 = 0；作用范围 = 以释放点为中心的切比雪夫距离 ≤ 作用距离的地图格；业务规则 §33）';
comment on column public.t_skill.range_type is '技能范围类型码值（取字典 SKILL_RANGE_TYPE：单体 / 范围；单体技能的作用距离只能为 0，且只能选角色作为施放目标；范围技能可选地图格或角色作为施放点，伤害由作用范围内目标分摊向上取整；空 = 按作用距离推断：0 视为单体、>0 视为范围）';
comment on column public.t_skill.icon_url is '技能图标图片地址（可空；为空表示用默认技能图标，读取时由服务端补默认图地址）';
comment on column public.t_skill.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）';
comment on column public.t_skill.created_at is '创建时间';
comment on column public.t_skill.updated_at is '最后修改时间';
comment on column public.t_skill.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_skill.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_skill.reserve_3 is '备用字段3（用途待定）';

alter table public.t_skill add constraint if not exists pk_t_skill primary key (skill_id);

create index if not exists idx_t_skill_01 on public.t_skill (creator_id);

create index if not exists idx_t_skill_02 on public.t_skill (skill_type);

-- ======== t-talent-price.json ========
create table if not exists public.t_talent_price (
    talent_price_id varchar(32) not null,
    shop_id varchar(32),
    talent_id varchar(32),
    currency_item_id varchar(32),
    price int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_talent_price 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_talent_price add column if not exists talent_price_id varchar(32) not null;
alter table public.t_talent_price add column if not exists shop_id varchar(32);
alter table public.t_talent_price add column if not exists talent_id varchar(32);
alter table public.t_talent_price add column if not exists currency_item_id varchar(32);
alter table public.t_talent_price add column if not exists price int;
alter table public.t_talent_price add column if not exists status varchar(64);
alter table public.t_talent_price add column if not exists created_at timestamp;
alter table public.t_talent_price add column if not exists updated_at timestamp;
alter table public.t_talent_price add column if not exists reserve_1 varchar(200);
alter table public.t_talent_price add column if not exists reserve_2 varchar(200);
alter table public.t_talent_price add column if not exists reserve_3 varchar(200);


comment on table public.t_talent_price is '天赋价格表（天赋 × 货币物品 → 单价；店家只能维护自己名下天赋与自己的价；商城取本组最低价；D91）';
comment on column public.t_talent_price.talent_price_id is '价格行ID';
comment on column public.t_talent_price.shop_id is '店家（存用户表的 user_id，必须是 SHOP 账号；管理员定价时为管理员账号 = 平台直售、对所有组可见）';
comment on column public.t_talent_price.talent_id is '天赋ID（T_TALENT）';
comment on column public.t_talent_price.currency_item_id is '货币物品ID（T_ITEM，is_currency = 1）';
comment on column public.t_talent_price.price is '单价（正整数，单位 = 该货币物品的数量）';
comment on column public.t_talent_price.status is '状态：启用 / 停用（取字典 ENABLE_STATUS；停用 = 下架，行保留不物理删除）';
comment on column public.t_talent_price.created_at is '创建时间';
comment on column public.t_talent_price.updated_at is '最后修改时间';
comment on column public.t_talent_price.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_talent_price.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_talent_price.reserve_3 is '备用字段3（用途待定）';

alter table public.t_talent_price add constraint if not exists pk_t_talent_price primary key (talent_price_id);

create unique index if not exists uq_t_talent_price_01 on public.t_talent_price (shop_id, talent_id, currency_item_id);

create index if not exists idx_t_talent_price_02 on public.t_talent_price (talent_id, currency_item_id);

-- ======== t-talent.json ========
create table if not exists public.t_talent (
    talent_id varchar(32) not null,
    creator_id varchar(32),
    talent_name varchar(200),
    talent_desc varchar(2000),
    effect_desc varchar(2000),
    first_strike int,
    icon_url varchar(500),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_talent 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_talent add column if not exists talent_id varchar(32) not null;
alter table public.t_talent add column if not exists creator_id varchar(32);
alter table public.t_talent add column if not exists talent_name varchar(200);
alter table public.t_talent add column if not exists talent_desc varchar(2000);
alter table public.t_talent add column if not exists effect_desc varchar(2000);
alter table public.t_talent add column if not exists first_strike int;
alter table public.t_talent add column if not exists icon_url varchar(500);
alter table public.t_talent add column if not exists status varchar(64);
alter table public.t_talent add column if not exists created_at timestamp;
alter table public.t_talent add column if not exists updated_at timestamp;
alter table public.t_talent add column if not exists reserve_1 varchar(200);
alter table public.t_talent add column if not exists reserve_2 varchar(200);
alter table public.t_talent add column if not exists reserve_3 varchar(200);


comment on table public.t_talent is '天赋（角色身上的天赋定义；天赋不可拆装）';
comment on column public.t_talent.talent_id is '天赋ID';
comment on column public.t_talent.creator_id is '创建人（存用户表的 user_id；为空 = 管理员创建、或本列之前的历史天赋，只有管理员能维护；店家只能维护自己创建的天赋）';
comment on column public.t_talent.talent_name is '天赋名';
comment on column public.t_talent.talent_desc is '天赋描述';
comment on column public.t_talent.effect_desc is '效果说明（规则相关，先用文本描述）';
comment on column public.t_talent.first_strike is '必然先手：0 不声明 / 1 必然先手（角色持有且生效时先手排序排前；契约 §52）';
comment on column public.t_talent.icon_url is '天赋图标图片地址（可空；为空表示用默认天赋图标，读取时由服务端补默认图地址）';
comment on column public.t_talent.status is '状态：启用 / 停用（取字典 ENABLE_STATUS）';
comment on column public.t_talent.created_at is '创建时间';
comment on column public.t_talent.updated_at is '最后修改时间';
comment on column public.t_talent.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_talent.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_talent.reserve_3 is '备用字段3（用途待定）';

alter table public.t_talent add constraint if not exists pk_t_talent primary key (talent_id);

create index if not exists idx_t_talent_01 on public.t_talent (creator_id);

-- ======== t-trade-detail.json ========
create table if not exists public.t_trade_detail (
    trade_detail_id varchar(32) not null,
    trade_id varchar(32),
    direction varchar(64),
    item_id varchar(32),
    ability_type varchar(64),
    ability_id varchar(32),
    quantity int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_trade_detail 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_trade_detail add column if not exists trade_detail_id varchar(32) not null;
alter table public.t_trade_detail add column if not exists trade_id varchar(32);
alter table public.t_trade_detail add column if not exists direction varchar(64);
alter table public.t_trade_detail add column if not exists item_id varchar(32);
alter table public.t_trade_detail add column if not exists ability_type varchar(64);
alter table public.t_trade_detail add column if not exists ability_id varchar(32);
alter table public.t_trade_detail add column if not exists quantity int;
alter table public.t_trade_detail add column if not exists created_at timestamp;
alter table public.t_trade_detail add column if not exists updated_at timestamp;
alter table public.t_trade_detail add column if not exists reserve_1 varchar(200);
alter table public.t_trade_detail add column if not exists reserve_2 varchar(200);
alter table public.t_trade_detail add column if not exists reserve_3 varchar(200);


comment on table public.t_trade_detail is '交易明细（方向相对发起人：给出 / 收到；记录物品与数量，D41）';
comment on column public.t_trade_detail.trade_detail_id is '明细ID';
comment on column public.t_trade_detail.trade_id is '交易ID（T_TRADE）';
comment on column public.t_trade_detail.direction is '方向（相对发起人）：收到 / 给出（取字典 TRADE_DIRECTION）';
comment on column public.t_trade_detail.item_id is '物品ID（T_ITEM；可以是货币物品；技能 / 天赋买卖时为空）';
comment on column public.t_trade_detail.ability_type is '能力类型：技能 / 天赋（取字典 ABILITY_TYPE；物品交易时为空；D91）';
comment on column public.t_trade_detail.ability_id is '能力定义ID（按 ability_type 指向 T_SKILL.skill_id 或 T_TALENT.talent_id；物品交易时为空；D91）';
comment on column public.t_trade_detail.quantity is '数量（正整数）';
comment on column public.t_trade_detail.created_at is '创建时间';
comment on column public.t_trade_detail.updated_at is '最后修改时间';
comment on column public.t_trade_detail.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_trade_detail.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_trade_detail.reserve_3 is '备用字段3（用途待定）';

alter table public.t_trade_detail add constraint if not exists pk_t_trade_detail primary key (trade_detail_id);

create index if not exists idx_t_trade_detail_01 on public.t_trade_detail (trade_id);

-- ======== t-trade.json ========
create table if not exists public.t_trade (
    trade_id varchar(32) not null,
    trade_type varchar(64),
    initiator_user_id varchar(32),
    counterparty_user_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_trade 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_trade add column if not exists trade_id varchar(32) not null;
alter table public.t_trade add column if not exists trade_type varchar(64);
alter table public.t_trade add column if not exists initiator_user_id varchar(32);
alter table public.t_trade add column if not exists counterparty_user_id varchar(32);
alter table public.t_trade add column if not exists status varchar(64);
alter table public.t_trade add column if not exists created_at timestamp;
alter table public.t_trade add column if not exists updated_at timestamp;
alter table public.t_trade add column if not exists reserve_1 varchar(200);
alter table public.t_trade add column if not exists reserve_2 varchar(200);
alter table public.t_trade add column if not exists reserve_3 varchar(200);


comment on table public.t_trade is '交易主记录（购买 / 出售 / 玩家间交易共用；购买出售即时完成，玩家间先待确认；只增不改，不退款不撤销；D41）';
comment on column public.t_trade.trade_id is '交易ID（玩家间交易也用它承载待确认记录）';
comment on column public.t_trade.trade_type is '交易类型：购买 / 出售 / 玩家间交易（取字典 TRADE_TYPE）';
comment on column public.t_trade.initiator_user_id is '发起人（购买 / 出售 = 玩家；玩家间 = 发起方）';
comment on column public.t_trade.counterparty_user_id is '对方（玩家间交易 = 对方玩家；购买 / 出售 = 空 = 系统方）';
comment on column public.t_trade.status is '状态：待确认 / 已完成 / 已拒绝（取字典 TRADE_STATUS；购买出售直接已完成）';
comment on column public.t_trade.created_at is '创建时间（发起时间）';
comment on column public.t_trade.updated_at is '最后修改时间（确认 / 拒绝时间）';
comment on column public.t_trade.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_trade.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_trade.reserve_3 is '备用字段3（用途待定）';

alter table public.t_trade add constraint if not exists pk_t_trade primary key (trade_id);

create index if not exists idx_t_trade_01 on public.t_trade (initiator_user_id, created_at);

create index if not exists idx_t_trade_02 on public.t_trade (counterparty_user_id, status);

-- ======== t-user.json ========
create table if not exists public.t_user (
    user_id varchar(32) not null,
    user_type varchar(64),
    login_name varchar(64),
    password_hash varchar(100),
    nickname varchar(100),
    phone varchar(32),
    avatar_url varchar(500),
    gender varchar(64),
    birthday date,
    intro varchar(1000),
    status varchar(64),
    token_version int,
    last_login_at timestamp,
    created_at timestamp,
    updated_at timestamp,
    group_id varchar(32),
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_user 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_user add column if not exists user_id varchar(32) not null;
alter table public.t_user add column if not exists user_type varchar(64);
alter table public.t_user add column if not exists login_name varchar(64);
alter table public.t_user add column if not exists password_hash varchar(100);
alter table public.t_user add column if not exists nickname varchar(100);
alter table public.t_user add column if not exists phone varchar(32);
alter table public.t_user add column if not exists avatar_url varchar(500);
alter table public.t_user add column if not exists gender varchar(64);
alter table public.t_user add column if not exists birthday date;
alter table public.t_user add column if not exists intro varchar(1000);
alter table public.t_user add column if not exists status varchar(64);
alter table public.t_user add column if not exists token_version int;
alter table public.t_user add column if not exists last_login_at timestamp;
alter table public.t_user add column if not exists created_at timestamp;
alter table public.t_user add column if not exists updated_at timestamp;
alter table public.t_user add column if not exists group_id varchar(32);
alter table public.t_user add column if not exists reserve_1 varchar(200);
alter table public.t_user add column if not exists reserve_2 varchar(200);
alter table public.t_user add column if not exists reserve_3 varchar(200);


comment on table public.t_user is '用户（玩家 / 店家 / 管理员统一身份）';
comment on column public.t_user.user_id is '用户ID';
comment on column public.t_user.user_type is '用户类型：玩家 / 店家 / 管理员（取字典 USER_TYPE）';
comment on column public.t_user.login_name is '登录账号';
comment on column public.t_user.password_hash is '密码（加密后的串，绝不存明文）';
comment on column public.t_user.nickname is '昵称，界面上显示的名字';
comment on column public.t_user.phone is '手机号（可重复，一个号可绑定多个账号）';
comment on column public.t_user.avatar_url is '头像图片地址';
comment on column public.t_user.gender is '性别（取字典 GENDER）';
comment on column public.t_user.birthday is '生日';
comment on column public.t_user.intro is '个人简介';
comment on column public.t_user.status is '状态：正常 / 禁用 / 注销（取字典 USER_STATUS）';
comment on column public.t_user.token_version is '令牌版本号：每次「禁用 / 改密 / 强制下线」就 +1。校验令牌时与库里的值比对，不一致即拒绝（401）——无状态令牌本来无法吊销，靠这一列才能让管理员「禁用」立即生效';
comment on column public.t_user.last_login_at is '最后一次登录时间';
comment on column public.t_user.created_at is '注册时间';
comment on column public.t_user.updated_at is '资料最后修改时间';
comment on column public.t_user.group_id is '所属店家分组（存分组表的 group_id；可空，管理员恒为 NULL）';
comment on column public.t_user.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_user.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_user.reserve_3 is '备用字段3（用途待定）';

alter table public.t_user add constraint if not exists pk_t_user primary key (user_id);

create index if not exists idx_t_user_01 on public.t_user (phone);

create index if not exists idx_t_user_group_id on public.t_user (group_id);

create unique index if not exists uq_t_user_login_name on public.t_user (login_name);

-- ======== t-warehouse-item.json ========
create table if not exists public.t_warehouse_item (
    warehouse_item_id varchar(32) not null,
    warehouse_id varchar(32),
    item_id varchar(32),
    quantity int,
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_warehouse_item 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_warehouse_item add column if not exists warehouse_item_id varchar(32) not null;
alter table public.t_warehouse_item add column if not exists warehouse_id varchar(32);
alter table public.t_warehouse_item add column if not exists item_id varchar(32);
alter table public.t_warehouse_item add column if not exists quantity int;
alter table public.t_warehouse_item add column if not exists status varchar(64);
alter table public.t_warehouse_item add column if not exists created_at timestamp;
alter table public.t_warehouse_item add column if not exists updated_at timestamp;
alter table public.t_warehouse_item add column if not exists reserve_1 varchar(200);
alter table public.t_warehouse_item add column if not exists reserve_2 varchar(200);
alter table public.t_warehouse_item add column if not exists reserve_3 varchar(200);


comment on table public.t_warehouse_item is '仓库物品（可堆叠物品同一仓库只保留一行；已移除的行置 REMOVED，不物理删除；D34）';
comment on column public.t_warehouse_item.warehouse_item_id is '仓库物品ID';
comment on column public.t_warehouse_item.warehouse_id is '仓库ID';
comment on column public.t_warehouse_item.item_id is '物品ID';
comment on column public.t_warehouse_item.quantity is '数量（可堆叠累加；不可堆叠恒 1）';
comment on column public.t_warehouse_item.status is '状态：持有中 / 已移除（取字典 HOLD_STATUS）';
comment on column public.t_warehouse_item.created_at is '创建时间';
comment on column public.t_warehouse_item.updated_at is '最后修改时间';
comment on column public.t_warehouse_item.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_warehouse_item.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_warehouse_item.reserve_3 is '备用字段3（用途待定）';

alter table public.t_warehouse_item add constraint if not exists pk_t_warehouse_item primary key (warehouse_item_id);

create index if not exists idx_t_warehouse_item_01 on public.t_warehouse_item (warehouse_id);

create index if not exists idx_t_warehouse_item_02 on public.t_warehouse_item (item_id);

-- ======== t-warehouse.json ========
create table if not exists public.t_warehouse (
    warehouse_id varchar(32) not null,
    user_id varchar(32),
    capacity int,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_warehouse 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_warehouse add column if not exists warehouse_id varchar(32) not null;
alter table public.t_warehouse add column if not exists user_id varchar(32);
alter table public.t_warehouse add column if not exists capacity int;
alter table public.t_warehouse add column if not exists created_at timestamp;
alter table public.t_warehouse add column if not exists updated_at timestamp;
alter table public.t_warehouse add column if not exists reserve_1 varchar(200);
alter table public.t_warehouse add column if not exists reserve_2 varchar(200);
alter table public.t_warehouse add column if not exists reserve_3 varchar(200);


comment on table public.t_warehouse is '玩家仓库（每玩家一个；容量默认 100，店家/管理员可调 0~999；D34）';
comment on column public.t_warehouse.warehouse_id is '仓库ID';
comment on column public.t_warehouse.user_id is '玩家（存用户表的 user_id；每玩家一行）';
comment on column public.t_warehouse.capacity is '仓库容量（体积上限；0~999，默认 100）';
comment on column public.t_warehouse.created_at is '创建时间';
comment on column public.t_warehouse.updated_at is '最后修改时间';
comment on column public.t_warehouse.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_warehouse.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_warehouse.reserve_3 is '备用字段3（用途待定）';

alter table public.t_warehouse add constraint if not exists pk_t_warehouse primary key (warehouse_id);

create unique index if not exists uq_t_warehouse_user_id on public.t_warehouse (user_id);

-- ======== t-worldview-share.json ========
create table if not exists public.t_worldview_share (
    share_id varchar(32) not null,
    worldview_id varchar(32),
    from_user_id varchar(32),
    to_user_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_worldview_share 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_worldview_share add column if not exists share_id varchar(32) not null;
alter table public.t_worldview_share add column if not exists worldview_id varchar(32);
alter table public.t_worldview_share add column if not exists from_user_id varchar(32);
alter table public.t_worldview_share add column if not exists to_user_id varchar(32);
alter table public.t_worldview_share add column if not exists status varchar(64);
alter table public.t_worldview_share add column if not exists created_at timestamp;
alter table public.t_worldview_share add column if not exists updated_at timestamp;
alter table public.t_worldview_share add column if not exists reserve_1 varchar(200);
alter table public.t_worldview_share add column if not exists reserve_2 varchar(200);
alter table public.t_worldview_share add column if not exists reserve_3 varchar(200);


comment on table public.t_worldview_share is '世界观授权（创建者把世界观授权给同组店家，让对方在自己剧本里挂载）';
comment on column public.t_worldview_share.share_id is '授权记录ID';
comment on column public.t_worldview_share.worldview_id is '被授权世界观（存世界观的 worldview_id）';
comment on column public.t_worldview_share.from_user_id is '授权者（存用户表的 user_id，通常就是创建者；读取时要求等于当前创建者）';
comment on column public.t_worldview_share.to_user_id is '被授权者（存用户表的 user_id；必须是同组店家）';
comment on column public.t_worldview_share.status is '状态：有效 / 已撤回（取字典 SHARE_STATUS）';
comment on column public.t_worldview_share.created_at is '创建时间';
comment on column public.t_worldview_share.updated_at is '最后修改时间';
comment on column public.t_worldview_share.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_worldview_share.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_worldview_share.reserve_3 is '备用字段3（用途待定）';

alter table public.t_worldview_share add constraint if not exists pk_t_worldview_share primary key (share_id);

create index if not exists idx_t_worldview_share_01 on public.t_worldview_share (to_user_id);

create unique index if not exists uq_t_worldview_share on public.t_worldview_share (worldview_id, to_user_id);

-- ======== t-worldview.json ========
create table if not exists public.t_worldview (
    worldview_id varchar(32) not null,
    worldview_title varchar(200),
    worldview_content varchar(20000),
    cover_url varchar(500),
    creator_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

-- 存量库修复：表 t_worldview 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。
alter table public.t_worldview add column if not exists worldview_id varchar(32) not null;
alter table public.t_worldview add column if not exists worldview_title varchar(200);
alter table public.t_worldview add column if not exists worldview_content varchar(20000);
alter table public.t_worldview add column if not exists cover_url varchar(500);
alter table public.t_worldview add column if not exists creator_id varchar(32);
alter table public.t_worldview add column if not exists status varchar(64);
alter table public.t_worldview add column if not exists created_at timestamp;
alter table public.t_worldview add column if not exists updated_at timestamp;
alter table public.t_worldview add column if not exists reserve_1 varchar(200);
alter table public.t_worldview add column if not exists reserve_2 varchar(200);
alter table public.t_worldview add column if not exists reserve_3 varchar(200);


comment on table public.t_worldview is '世界观（店家自建、可被多个剧本挂载；剧本发布时存快照，本表内容之后仍可编辑）';
comment on column public.t_worldview.worldview_id is '世界观ID';
comment on column public.t_worldview.worldview_title is '世界观标题';
comment on column public.t_worldview.worldview_content is '世界观正文（纯文本，允许 Markdown；上限 20000 字符）';
comment on column public.t_worldview.cover_url is '世界观封面图片地址（可空；为空表示用默认封面，读取时由服务端补默认图地址）';
comment on column public.t_worldview.creator_id is '创建者（存用户表里的 user_id；转让后改这一列）';
comment on column public.t_worldview.status is '状态：启用 / 停用（取字典 WORLDVIEW_STATUS；停用后已挂剧本继续可用、不能新挂）';
comment on column public.t_worldview.created_at is '创建时间';
comment on column public.t_worldview.updated_at is '最后修改时间（同时是快照里的「版本时间」）';
comment on column public.t_worldview.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_worldview.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_worldview.reserve_3 is '备用字段3（用途待定）';

alter table public.t_worldview add constraint if not exists pk_t_worldview primary key (worldview_id);

create index if not exists idx_t_worldview_01 on public.t_worldview (creator_id);

-- ======== manual/constraints.sql（人工维护，ctdutil 表达不了的约束）========
-- ctdutil 表达不了的约束，人工维护。**本项目禁止使用外键**（全局口径，见 README 约定 7）。
-- 本文件由 tools/schema/generate.mjs 追加到生成的 schema.sql 末尾；
-- 运行时仍然只执行一个 schema.sql，不感知这个拆分。
--
-- 铁律：这里每一条都必须是**幂等**的（create ... if not exists / drop ... if exists），
-- 因为 Spring Boot 每次启动都会执行 schema.sql。

-- ── 现状：本文件是空的 ────────────────────────────────────────────────
-- 原先这里有 4 条唯一约束，存在的理由是「ctdutil 表达不了唯一索引」。
-- ctdutil v2.2.0 起支持索引的 unique:true，这 4 条已迁回它们各自的设计源：
--
--   uq_t_dict_item_type_code   →  designs/t-dict-item.json
--   uq_t_user_login_name       →  designs/t-user.json
--   uq_t_chapter_scenario_no   →  designs/t-chapter.json
--   uq_t_bookshelf_scenario    →  designs/t-bookshelf-scenario.json
--
-- 于是约束与表回到了同一份设计源里，本文件留空。
--
-- 但它**保留下来当逃生口**：将来若出现 ctdutil 确实表达不了的约束
-- （例如 CHECK 约束），写回这里，不要去改生成器，更不要手工改 schema.sql。

-- ── 契约 §64.2：T_CAMPAIGN.current_chapter_no 的非空 + 默认 1 ───────────────
-- 契约要求这一列是 `INT NOT NULL DEFAULT 1`，但 ctdutil 只产出「主键 not null」，
-- 既表达不了 `default`、也表达不了非主键列的 `not null`（全库 55 个 not null 全是主键、
-- 0 个 default，可复核）。所以按 README 的约定走这个逃生口，而不是改生成器。
--
-- 为什么 DEFAULT 1 是必须的（不是锦上添花）：本仓大量测试夹具与演示数据用
-- `insert into public.t_campaign (...)` 直接落行、不带这一列；没有默认值它们会因非空约束全部报错。
-- 应用层仍然显式写 1（`CampaignService.create`），默认值只是兜住"没写这一列"的老写法。
--
-- 两条都天然幂等：重复执行只是把同一个默认值 / 非空约束再设一遍。
alter table public.t_campaign alter column current_chapter_no set default 1;
alter table public.t_campaign alter column current_chapter_no set not null;

-- ======== seeds/*.json（字典初始码值，不存在才插入）========
-- 语义是初始化，不是同步：库里已有这条就一个字都不动。
-- 所以改了种子值，已有库不会自动更新 —— 要先手工删掉那一行，或删库重建。

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_USER_TYPE_PLAYER', 'USER_TYPE', 'PLAYER', '玩家', '玩家', 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'USER_TYPE' and item_code = 'PLAYER');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_USER_TYPE_SHOP', 'USER_TYPE', 'SHOP', '店家', '店家', 2, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'USER_TYPE' and item_code = 'SHOP');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_USER_TYPE_ADMIN', 'USER_TYPE', 'ADMIN', '管理员', '管理', 99, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'USER_TYPE' and item_code = 'ADMIN');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_USER_STATUS_ACTIVE', 'USER_STATUS', 'ACTIVE', '正常', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'USER_STATUS' and item_code = 'ACTIVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_USER_STATUS_DISABLED', 'USER_STATUS', 'DISABLED', '禁用', null, 2, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'USER_STATUS' and item_code = 'DISABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_USER_STATUS_CLOSED', 'USER_STATUS', 'CLOSED', '注销', null, 3, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'USER_STATUS' and item_code = 'CLOSED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_GENDER_M', 'GENDER', 'M', '男', null, 1, 1, null, null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'GENDER' and item_code = 'M');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_GENDER_F', 'GENDER', 'F', '女', null, 2, 1, null, null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'GENDER' and item_code = 'F');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_GENDER_U', 'GENDER', 'U', '未指定', null, 3, 1, null, null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'GENDER' and item_code = 'U');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SCENARIO_STATUS_DRAFT', 'SCENARIO_STATUS', 'DRAFT', '草稿', null, 1, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SCENARIO_STATUS' and item_code = 'DRAFT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SCENARIO_STATUS_PUBLISHED', 'SCENARIO_STATUS', 'PUBLISHED', '已发布', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SCENARIO_STATUS' and item_code = 'PUBLISHED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SCENARIO_STATUS_ARCHIVED', 'SCENARIO_STATUS', 'ARCHIVED', '已归档', null, 3, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SCENARIO_STATUS' and item_code = 'ARCHIVED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CHAPTER_STATUS_DRAFT', 'CHAPTER_STATUS', 'DRAFT', '草稿', null, 1, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHAPTER_STATUS' and item_code = 'DRAFT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CHAPTER_STATUS_PUBLISHED', 'CHAPTER_STATUS', 'PUBLISHED', '已发布', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHAPTER_STATUS' and item_code = 'PUBLISHED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_BOOKSHELF_STATUS_ENABLED', 'BOOKSHELF_STATUS', 'ENABLED', '启用', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BOOKSHELF_STATUS' and item_code = 'ENABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_BOOKSHELF_STATUS_DISABLED', 'BOOKSHELF_STATUS', 'DISABLED', '停用', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BOOKSHELF_STATUS' and item_code = 'DISABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_245c62b0ebd8a39816bf11c8304', 'SHELF_SCENARIO_STATUS', 'SHELVED', '上架', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SHELF_SCENARIO_STATUS' and item_code = 'SHELVED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_e1a57aeaa11032df808756fa3eb', 'SHELF_SCENARIO_STATUS', 'UNSHELVED', '下架', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SHELF_SCENARIO_STATUS' and item_code = 'UNSHELVED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CAMPAIGN_STATUS_PREPARING', 'CAMPAIGN_STATUS', 'PREPARING', '筹备中', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_STATUS' and item_code = 'PREPARING');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CAMPAIGN_STATUS_ONGOING', 'CAMPAIGN_STATUS', 'ONGOING', '进行中', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_STATUS' and item_code = 'ONGOING');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CAMPAIGN_STATUS_PAUSED', 'CAMPAIGN_STATUS', 'PAUSED', '暂停中', null, 3, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_STATUS' and item_code = 'PAUSED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CAMPAIGN_STATUS_COMPLETED', 'CAMPAIGN_STATUS', 'COMPLETED', '已完结', null, 4, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_STATUS' and item_code = 'COMPLETED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CAMPAIGN_STATUS_CANCELLED', 'CAMPAIGN_STATUS', 'CANCELLED', '已取消', null, 5, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_STATUS' and item_code = 'CANCELLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_04a7fb73bbc06c4c3f511501fef', 'CAMPAIGN_MEMBER_STATUS', 'ACTIVE', '在团', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_MEMBER_STATUS' and item_code = 'ACTIVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CAMPAIGN_MEMBER_STATUS_LEFT', 'CAMPAIGN_MEMBER_STATUS', 'LEFT', '已退团', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_MEMBER_STATUS' and item_code = 'LEFT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SESSION_STATUS_PLANNED', 'SESSION_STATUS', 'PLANNED', '计划中', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SESSION_STATUS' and item_code = 'PLANNED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SESSION_STATUS_FINISHED', 'SESSION_STATUS', 'FINISHED', '已结束', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SESSION_STATUS' and item_code = 'FINISHED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SESSION_STATUS_CANCELLED', 'SESSION_STATUS', 'CANCELLED', '已取消', null, 3, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SESSION_STATUS' and item_code = 'CANCELLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ATTENDANCE_STATUS_PRESENT', 'ATTENDANCE_STATUS', 'PRESENT', '到场', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ATTENDANCE_STATUS' and item_code = 'PRESENT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ATTENDANCE_STATUS_LATE', 'ATTENDANCE_STATUS', 'LATE', '迟到', null, 2, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ATTENDANCE_STATUS' and item_code = 'LATE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ATTENDANCE_STATUS_ABSENT', 'ATTENDANCE_STATUS', 'ABSENT', '缺席', null, 3, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ATTENDANCE_STATUS' and item_code = 'ABSENT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ATTENDANCE_STATUS_LEAVE', 'ATTENDANCE_STATUS', 'LEAVE', '请假', null, 4, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ATTENDANCE_STATUS' and item_code = 'LEAVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SHARE_STATUS_ACTIVE', 'SHARE_STATUS', 'ACTIVE', '有效', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SHARE_STATUS' and item_code = 'ACTIVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SHARE_STATUS_REVOKED', 'SHARE_STATUS', 'REVOKED', '已撤回', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SHARE_STATUS' and item_code = 'REVOKED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_WORLDVIEW_STATUS_ENABLED', 'WORLDVIEW_STATUS', 'ENABLED', '启用', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'WORLDVIEW_STATUS' and item_code = 'ENABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_WORLDVIEW_STATUS_DISABLED', 'WORLDVIEW_STATUS', 'DISABLED', '停用', null, 2, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'WORLDVIEW_STATUS' and item_code = 'DISABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_00525f24cebef24be31b68d82a0', 'CHARACTER_SHARE_STATUS', 'ACTIVE', '有效', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHARACTER_SHARE_STATUS' and item_code = 'ACTIVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CHARACTER_SHARE_STATUS_USED', 'CHARACTER_SHARE_STATUS', 'USED', '已使用', null, 2, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHARACTER_SHARE_STATUS' and item_code = 'USED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_80f1e551e57d56e1411f1fb1b22', 'CHARACTER_SHARE_STATUS', 'REVOKED', '已撤回', null, 3, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHARACTER_SHARE_STATUS' and item_code = 'REVOKED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CHARACTER_STATUS_DRAFT', 'CHARACTER_STATUS', 'DRAFT', '草稿', null, 1, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHARACTER_STATUS' and item_code = 'DRAFT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CHARACTER_STATUS_ACTIVE', 'CHARACTER_STATUS', 'ACTIVE', '启用', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHARACTER_STATUS' and item_code = 'ACTIVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CHARACTER_STATUS_DISABLED', 'CHARACTER_STATUS', 'DISABLED', '停用', null, 3, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHARACTER_STATUS' and item_code = 'DISABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CHARACTER_KIND_PLAYER', 'CHARACTER_KIND', 'PLAYER', '玩家角色', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHARACTER_KIND' and item_code = 'PLAYER');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CHARACTER_KIND_NPC', 'CHARACTER_KIND', 'NPC', 'NPC', null, 2, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHARACTER_KIND' and item_code = 'NPC');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_1350c47340541a9315298253dc9', 'CHARACTER_KIND', 'FIXED_BUILDING', '固定物建筑', null, 3, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHARACTER_KIND' and item_code = 'FIXED_BUILDING');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ITEM_TYPE_WEAPON', 'ITEM_TYPE', 'WEAPON', '武器', null, 1, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ITEM_TYPE' and item_code = 'WEAPON');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ITEM_TYPE_ARMOR', 'ITEM_TYPE', 'ARMOR', '防具', null, 2, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ITEM_TYPE' and item_code = 'ARMOR');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ITEM_TYPE_BACKPACK', 'ITEM_TYPE', 'BACKPACK', '背包', null, 3, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ITEM_TYPE' and item_code = 'BACKPACK');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ITEM_TYPE_CONSUMABLE', 'ITEM_TYPE', 'CONSUMABLE', '消耗品', null, 4, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ITEM_TYPE' and item_code = 'CONSUMABLE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ITEM_TYPE_MATERIAL', 'ITEM_TYPE', 'MATERIAL', '材料', null, 5, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ITEM_TYPE' and item_code = 'MATERIAL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ITEM_TYPE_CURRENCY', 'ITEM_TYPE', 'CURRENCY', '货币', null, 6, 1, '#B88230', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ITEM_TYPE' and item_code = 'CURRENCY');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ITEM_TYPE_OTHER', 'ITEM_TYPE', 'OTHER', '其他', null, 99, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ITEM_TYPE' and item_code = 'OTHER');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ARMOR_PART_HEAD', 'ARMOR_PART', 'HEAD', '头部', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ARMOR_PART' and item_code = 'HEAD');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ARMOR_PART_BODY', 'ARMOR_PART', 'BODY', '上身', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ARMOR_PART' and item_code = 'BODY');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ARMOR_PART_LEG', 'ARMOR_PART', 'LEG', '下身', null, 3, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ARMOR_PART' and item_code = 'LEG');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_EQUIP_SLOT_BACKPACK', 'EQUIP_SLOT', 'BACKPACK', '背包', null, 1, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'EQUIP_SLOT' and item_code = 'BACKPACK');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_EQUIP_SLOT_LEFT_HAND', 'EQUIP_SLOT', 'LEFT_HAND', '左手武器', null, 2, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'EQUIP_SLOT' and item_code = 'LEFT_HAND');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_EQUIP_SLOT_RIGHT_HAND', 'EQUIP_SLOT', 'RIGHT_HAND', '右手武器', null, 3, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'EQUIP_SLOT' and item_code = 'RIGHT_HAND');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_EQUIP_SLOT_HEAD', 'EQUIP_SLOT', 'HEAD', '头部防具', null, 4, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'EQUIP_SLOT' and item_code = 'HEAD');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_EQUIP_SLOT_BODY', 'EQUIP_SLOT', 'BODY', '上身防具', null, 5, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'EQUIP_SLOT' and item_code = 'BODY');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_EQUIP_SLOT_LEG', 'EQUIP_SLOT', 'LEG', '下身防具', null, 6, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'EQUIP_SLOT' and item_code = 'LEG');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ENABLE_STATUS_ENABLED', 'ENABLE_STATUS', 'ENABLED', '启用', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ENABLE_STATUS' and item_code = 'ENABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ENABLE_STATUS_DISABLED', 'ENABLE_STATUS', 'DISABLED', '停用', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ENABLE_STATUS' and item_code = 'DISABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_BUILDING_STATUS_ENABLED', 'BUILDING_STATUS', 'ENABLED', '启用', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BUILDING_STATUS' and item_code = 'ENABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_BUILDING_STATUS_DISABLED', 'BUILDING_STATUS', 'DISABLED', '停用', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BUILDING_STATUS' and item_code = 'DISABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_BUILDING_STATUS_DELETED', 'BUILDING_STATUS', 'DELETED', '已删除', null, 3, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BUILDING_STATUS' and item_code = 'DELETED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_POSITION_STATUS_ON_MAP', 'POSITION_STATUS', 'ON_MAP', '在图上', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'POSITION_STATUS' and item_code = 'ON_MAP');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_POSITION_STATUS_OFF_MAP', 'POSITION_STATUS', 'OFF_MAP', '已离场', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'POSITION_STATUS' and item_code = 'OFF_MAP');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_HOLD_STATUS_HELD', 'HOLD_STATUS', 'HELD', '持有中', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'HOLD_STATUS' and item_code = 'HELD');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_HOLD_STATUS_REMOVED', 'HOLD_STATUS', 'REMOVED', '已移除', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'HOLD_STATUS' and item_code = 'REMOVED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_c8e47ef8204f2e47e9f177b3472', 'TALENT_HOLD_STATUS', 'EFFECTIVE', '生效', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TALENT_HOLD_STATUS' and item_code = 'EFFECTIVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_TALENT_HOLD_STATUS_INVALID', 'TALENT_HOLD_STATUS', 'INVALID', '失效', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TALENT_HOLD_STATUS' and item_code = 'INVALID');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_HOLD_STATUS_EQUIPPED', 'SKILL_HOLD_STATUS', 'EQUIPPED', '已装配', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_HOLD_STATUS' and item_code = 'EQUIPPED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_d8512ae147929554533f5dbba07', 'SKILL_HOLD_STATUS', 'UNEQUIPPED', '已拆下', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_HOLD_STATUS' and item_code = 'UNEQUIPPED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_690a57eae68c0fd0ca79b561c36', 'CAMPAIGN_CHARACTER_STATUS', 'ACTIVE', '在用', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_CHARACTER_STATUS' and item_code = 'ACTIVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_a8255ce3aac97b70329eefd2de7', 'CAMPAIGN_CHARACTER_STATUS', 'INACTIVE', '已停用', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_CHARACTER_STATUS' and item_code = 'INACTIVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_TYPE_INDOOR', 'MAP_TYPE', 'INDOOR', '室内', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_TYPE' and item_code = 'INDOOR');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_TYPE_OUTDOOR', 'MAP_TYPE', 'OUTDOOR', '室外', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_TYPE' and item_code = 'OUTDOOR');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_TYPE_UNDERGROUND', 'MAP_TYPE', 'UNDERGROUND', '地下', null, 3, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_TYPE' and item_code = 'UNDERGROUND');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_TYPE_OTHER', 'MAP_TYPE', 'OTHER', '其他', null, 99, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_TYPE' and item_code = 'OTHER');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_CELL_TYPE_GRASS', 'MAP_CELL_TYPE', 'GRASS', '草地', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_CELL_TYPE' and item_code = 'GRASS');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_CELL_TYPE_SOIL', 'MAP_CELL_TYPE', 'SOIL', '泥土地', null, 2, 1, '#A97B4F', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_CELL_TYPE' and item_code = 'SOIL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_CELL_TYPE_STONE', 'MAP_CELL_TYPE', 'STONE', '石头地', null, 3, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_CELL_TYPE' and item_code = 'STONE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_CELL_TYPE_WOOD', 'MAP_CELL_TYPE', 'WOOD', '木板地', null, 4, 1, '#C89B6A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_CELL_TYPE' and item_code = 'WOOD');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_CELL_TYPE_SWAMP', 'MAP_CELL_TYPE', 'SWAMP', '沼泽', null, 5, 1, '#5B7A52', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_CELL_TYPE' and item_code = 'SWAMP');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_CELL_TYPE_WATER', 'MAP_CELL_TYPE', 'WATER', '水域', null, 6, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_CELL_TYPE' and item_code = 'WATER');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_CELL_TYPE_RUINS', 'MAP_CELL_TYPE', 'RUINS', '废墟', null, 7, 1, '#7A6A58', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_CELL_TYPE' and item_code = 'RUINS');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_CELL_TYPE_OBSTACLE', 'MAP_CELL_TYPE', 'OBSTACLE', '障碍物', null, 8, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_CELL_TYPE' and item_code = 'OBSTACLE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_CELL_TYPE_SNOW', 'MAP_CELL_TYPE', 'SNOW', '雪地', null, 9, 1, '#DCEEF8', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_CELL_TYPE' and item_code = 'SNOW');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_BUILDING_STATUS_INTACT', 'MAP_BUILDING_STATUS', 'INTACT', '完好', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_BUILDING_STATUS' and item_code = 'INTACT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_2bfa22dff97634db60c82cf1092', 'MAP_BUILDING_STATUS', 'DESTROYED', '已摧毁', null, 2, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_BUILDING_STATUS' and item_code = 'DESTROYED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_BUILDING_STATUS_REMOVED', 'MAP_BUILDING_STATUS', 'REMOVED', '已撤下', null, 3, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_BUILDING_STATUS' and item_code = 'REMOVED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ATTR_OWNER_TYPE_MAP', 'ATTR_OWNER_TYPE', 'MAP', '地图', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ATTR_OWNER_TYPE' and item_code = 'MAP');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ATTR_OWNER_TYPE_MAP_CELL', 'ATTR_OWNER_TYPE', 'MAP_CELL', '地图格子', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ATTR_OWNER_TYPE' and item_code = 'MAP_CELL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_07449451d5282505c2fc11d9c27', 'ATTR_OWNER_TYPE', 'BUILDING_CELL', '建筑格子', null, 3, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ATTR_OWNER_TYPE' and item_code = 'BUILDING_CELL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_0bf96cf696a3797e3d68f272dc4', 'ATTR_OWNER_TYPE', 'MAP_BUILDING_CELL', '落位格子', null, 4, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ATTR_OWNER_TYPE' and item_code = 'MAP_BUILDING_CELL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ATTR_OWNER_TYPE_CHARACTER', 'ATTR_OWNER_TYPE', 'CHARACTER', '角色', null, 5, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ATTR_OWNER_TYPE' and item_code = 'CHARACTER');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ATTR_OWNER_TYPE_ITEM', 'ATTR_OWNER_TYPE', 'ITEM', '物品', null, 6, 1, '#B88230', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ATTR_OWNER_TYPE' and item_code = 'ITEM');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ATTR_OWNER_TYPE_TALENT', 'ATTR_OWNER_TYPE', 'TALENT', '天赋', null, 7, 1, '#8E44AD', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ATTR_OWNER_TYPE' and item_code = 'TALENT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ATTR_OWNER_TYPE_SKILL', 'ATTR_OWNER_TYPE', 'SKILL', '技能', null, 8, 1, '#16A085', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ATTR_OWNER_TYPE' and item_code = 'SKILL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CHAR_ATTR_STRENGTH', 'CHAR_ATTR', 'STRENGTH', '力量', null, 1, 1, null, null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHAR_ATTR' and item_code = 'STRENGTH');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CHAR_ATTR_CONSTITUTION', 'CHAR_ATTR', 'CONSTITUTION', '体质', null, 2, 1, null, null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHAR_ATTR' and item_code = 'CONSTITUTION');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CHAR_ATTR_SPIRIT', 'CHAR_ATTR', 'SPIRIT', '精神', null, 3, 1, null, null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHAR_ATTR' and item_code = 'SPIRIT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CHAR_ATTR_AGILITY', 'CHAR_ATTR', 'AGILITY', '敏捷', null, 4, 1, null, null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHAR_ATTR' and item_code = 'AGILITY');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CHAR_ATTR_CHARM', 'CHAR_ATTR', 'CHARM', '魅力', null, 5, 1, null, null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHAR_ATTR' and item_code = 'CHARM');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_ATTR_HIT', 'MAP_ATTR', 'HIT', '命中修正', null, 1, 1, null, null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_ATTR' and item_code = 'HIT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_ATTR_DAMAGE', 'MAP_ATTR', 'DAMAGE', '伤害修正', null, 2, 1, null, null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_ATTR' and item_code = 'DAMAGE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_ATTR_DEFENSE', 'MAP_ATTR', 'DEFENSE', '防御修正', null, 3, 1, null, null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_ATTR' and item_code = 'DEFENSE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_ATTR_DODGE', 'MAP_ATTR', 'DODGE', '躲避修正', null, 4, 1, null, null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_ATTR' and item_code = 'DODGE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_MAP_ATTR_DAMAGE_REDUCTION', 'MAP_ATTR', 'DAMAGE_REDUCTION', '减伤', null, 5, 1, null, null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'MAP_ATTR' and item_code = 'DAMAGE_REDUCTION');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_569ce8e8e7f5c3c3a45155ff235', 'CAMPAIGN_COMBAT_STATUS', 'FIGHTABLE', '可战斗', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_COMBAT_STATUS' and item_code = 'FIGHTABLE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_edbbd8cecccbedfa303af28d8b7', 'CAMPAIGN_COMBAT_STATUS', 'UNFIGHTABLE', '不可战斗', null, 2, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_COMBAT_STATUS' and item_code = 'UNFIGHTABLE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CAMPAIGN_ACTION_TYPE_MOVE', 'CAMPAIGN_ACTION_TYPE', 'MOVE', '移动', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_ACTION_TYPE' and item_code = 'MOVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_04aff460b588c93467350287fc0', 'CAMPAIGN_ACTION_TYPE', 'SKILL_DAMAGE', '技能伤害', null, 2, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_ACTION_TYPE' and item_code = 'SKILL_DAMAGE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_48361f9d02d244f54d93639d9fd', 'CAMPAIGN_ACTION_TYPE', 'WEAPON_DAMAGE', '武器伤害', null, 3, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_ACTION_TYPE' and item_code = 'WEAPON_DAMAGE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_fea2fda284848c8db218242d984', 'CAMPAIGN_ACTION_TYPE', 'ITEM_USE', '使用物品', null, 4, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_ACTION_TYPE' and item_code = 'ITEM_USE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_349c6e075873c381e17e8d4b0c4', 'CAMPAIGN_ACTION_TYPE', 'SKILL_CAST', '施放技能', null, 5, 1, '#16A085', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_ACTION_TYPE' and item_code = 'SKILL_CAST');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CAMPAIGN_ACTION_TYPE_SAY', 'CAMPAIGN_ACTION_TYPE', 'SAY', '对话', null, 6, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_ACTION_TYPE' and item_code = 'SAY');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_1d9c2d953d5ea1c413a71b7f474', 'CAMPAIGN_ACTION_TYPE', 'END_TURN', '结束回合', null, 7, 1, '#606266', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_ACTION_TYPE' and item_code = 'END_TURN');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_35d41148b2ec0e05b091d686075', 'CAMPAIGN_ACTION_TYPE', 'GIVE_ITEM', '赠予物品', null, 8, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_ACTION_TYPE' and item_code = 'GIVE_ITEM');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_33e1395b96ce9128c5ae43ae147', 'CAMPAIGN_ACTION_TYPE', 'EXPLORE', '探索地图', null, 9, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_ACTION_TYPE' and item_code = 'EXPLORE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_57ae1b93f1bc87d76a821d2cb3d', 'OPERATION_ACTION', 'MAP_BUILDING_RESTORE', '整栋复原', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OPERATION_ACTION' and item_code = 'MAP_BUILDING_RESTORE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_931349217ae2593c056a506ad35', 'OPERATION_ACTION', 'WAREHOUSE_CAPACITY_ADJUST', '仓库容量调整', null, 2, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OPERATION_ACTION' and item_code = 'WAREHOUSE_CAPACITY_ADJUST');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_e54e04e88ada91c04337c5ec214', 'OPERATION_ACTION', 'CHAR_EXP_ADJUST', '角色经验调整', null, 4, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OPERATION_ACTION' and item_code = 'CHAR_EXP_ADJUST');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_8b387f39ddd54b445c15cb72e10', 'OPERATION_ACTION', 'BATTLE_COMBAT_RESTORE', '恢复可战斗', null, 5, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OPERATION_ACTION' and item_code = 'BATTLE_COMBAT_RESTORE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_OPERATION_ACTION_ITEM_USE', 'OPERATION_ACTION', 'ITEM_USE', '物品使用（战斗外）', null, 6, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OPERATION_ACTION' and item_code = 'ITEM_USE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_OPERATION_ACTION_SKILL_CAST', 'OPERATION_ACTION', 'SKILL_CAST', '技能施放（战斗外）', null, 7, 1, '#16A085', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OPERATION_ACTION' and item_code = 'SKILL_CAST');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_48906ed8b190be7124aff2764cb', 'OPERATION_ACTION', 'AI_DECISION_REVIEW', 'AI 决策处置', null, 8, 1, '#8E44AD', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OPERATION_ACTION' and item_code = 'AI_DECISION_REVIEW');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_cdcbb0ec11f83928dd33547f3ca', 'OPERATION_ACTION', 'CHAR_LEVEL_UP', '角色升级', null, 9, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OPERATION_ACTION' and item_code = 'CHAR_LEVEL_UP');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_e045887a86ff60cb3cc20ccf4bd', 'OPERATION_ACTION', 'CHAR_ATTR_ALLOCATE', '属性点加点', null, 10, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OPERATION_ACTION' and item_code = 'CHAR_ATTR_ALLOCATE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_4760bd8f468e33653a24835bff6', 'OPERATION_ACTION', 'CHAR_VISION_SHARE', '视野共享开关', null, 11, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OPERATION_ACTION' and item_code = 'CHAR_VISION_SHARE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_TRADE_TYPE_BUY', 'TRADE_TYPE', 'BUY', '购买', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TRADE_TYPE' and item_code = 'BUY');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_TRADE_TYPE_SELL', 'TRADE_TYPE', 'SELL', '出售', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TRADE_TYPE' and item_code = 'SELL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_TRADE_TYPE_P2P', 'TRADE_TYPE', 'P2P', '玩家间交易', null, 3, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TRADE_TYPE' and item_code = 'P2P');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_TRADE_TYPE_SKILL_BUY', 'TRADE_TYPE', 'SKILL_BUY', '购买技能', null, 4, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TRADE_TYPE' and item_code = 'SKILL_BUY');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_TRADE_TYPE_TALENT_BUY', 'TRADE_TYPE', 'TALENT_BUY', '购买天赋', null, 5, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TRADE_TYPE' and item_code = 'TALENT_BUY');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_3703f5ab98244507de624deea15', 'ABILITY_GRANT_STATUS', 'PENDING', '待授予', null, 1, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ABILITY_GRANT_STATUS' and item_code = 'PENDING');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_8982083d6aeba2ae7e7dbac81f8', 'ABILITY_GRANT_STATUS', 'GRANTED', '已授予', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ABILITY_GRANT_STATUS' and item_code = 'GRANTED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_TRADE_STATUS_PENDING', 'TRADE_STATUS', 'PENDING', '待确认', null, 1, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TRADE_STATUS' and item_code = 'PENDING');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_TRADE_STATUS_COMPLETED', 'TRADE_STATUS', 'COMPLETED', '已完成', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TRADE_STATUS' and item_code = 'COMPLETED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_TRADE_STATUS_REJECTED', 'TRADE_STATUS', 'REJECTED', '已拒绝', null, 3, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TRADE_STATUS' and item_code = 'REJECTED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_TRADE_DIRECTION_IN', 'TRADE_DIRECTION', 'IN', '收到', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TRADE_DIRECTION' and item_code = 'IN');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_TRADE_DIRECTION_OUT', 'TRADE_DIRECTION', 'OUT', '给出', null, 2, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TRADE_DIRECTION' and item_code = 'OUT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_TALENT_TYPE_GENERAL', 'TALENT_TYPE', 'GENERAL', '通用', null, 1, 1, '#409EFF', 5, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TALENT_TYPE' and item_code = 'GENERAL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_TALENT_TYPE_COMBAT', 'TALENT_TYPE', 'COMBAT', '战斗', null, 2, 1, '#F56C6C', 3, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'TALENT_TYPE' and item_code = 'COMBAT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_TYPE_ACTIVE', 'SKILL_TYPE', 'ACTIVE', '主动', null, 1, 1, '#E6A23C', 5, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_TYPE' and item_code = 'ACTIVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_TYPE_PASSIVE', 'SKILL_TYPE', 'PASSIVE', '被动', null, 2, 1, '#67C23A', 3, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_TYPE' and item_code = 'PASSIVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_RANGE_TYPE_SINGLE', 'SKILL_RANGE_TYPE', 'SINGLE', '单体', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_RANGE_TYPE' and item_code = 'SINGLE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_RANGE_TYPE_AREA', 'SKILL_RANGE_TYPE', 'AREA', '范围', null, 2, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_RANGE_TYPE' and item_code = 'AREA');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_POINT_TYPE_PROFESSION', 'POINT_TYPE', 'PROFESSION', '职业点', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'POINT_TYPE' and item_code = 'PROFESSION');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_POINT_TYPE_MIND', 'POINT_TYPE', 'MIND', '心灵点', null, 2, 1, '#8E44AD', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'POINT_TYPE' and item_code = 'MIND');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_COST_TYPE_HEALTH', 'SKILL_COST_TYPE', 'HEALTH', '生命值', null, 1, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_COST_TYPE' and item_code = 'HEALTH');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_COST_TYPE_SPIRIT', 'SKILL_COST_TYPE', 'SPIRIT', '精神值', null, 2, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_COST_TYPE' and item_code = 'SPIRIT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_COST_TYPE_PROFESSION', 'SKILL_COST_TYPE', 'PROFESSION', '职业点', null, 3, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_COST_TYPE' and item_code = 'PROFESSION');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_COST_TYPE_MIND', 'SKILL_COST_TYPE', 'MIND', '心灵点', null, 4, 1, '#8E44AD', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_COST_TYPE' and item_code = 'MIND');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_COST_TYPE_ITEM', 'SKILL_COST_TYPE', 'ITEM', '物品', null, 5, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_COST_TYPE' and item_code = 'ITEM');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_COST_TYPE_STAMINA', 'SKILL_COST_TYPE', 'STAMINA', '体力点', null, 6, 1, '#FF9F43', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_COST_TYPE' and item_code = 'STAMINA');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_COST_MODE_FIXED', 'SKILL_COST_MODE', 'FIXED', '固定数量', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_COST_MODE' and item_code = 'FIXED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_COST_MODE_PERCENT', 'SKILL_COST_MODE', 'PERCENT', '按上限比例', null, 2, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_COST_MODE' and item_code = 'PERCENT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ABILITY_TYPE_TALENT', 'ABILITY_TYPE', 'TALENT', '天赋', null, 1, 1, '#8E44AD', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ABILITY_TYPE' and item_code = 'TALENT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ABILITY_TYPE_SKILL', 'ABILITY_TYPE', 'SKILL', '技能', null, 2, 1, '#16A085', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ABILITY_TYPE' and item_code = 'SKILL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ABILITY_SOURCE_RACE', 'ABILITY_SOURCE', 'RACE', '种族自带', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ABILITY_SOURCE' and item_code = 'RACE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ABILITY_SOURCE_PROFESSION', 'ABILITY_SOURCE', 'PROFESSION', '职业自带', null, 2, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ABILITY_SOURCE' and item_code = 'PROFESSION');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ABILITY_SOURCE_MANUAL', 'ABILITY_SOURCE', 'MANUAL', '手动授予', null, 3, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ABILITY_SOURCE' and item_code = 'MANUAL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_BATTLE_BUFF_SOURCE_SKILL', 'BATTLE_BUFF_SOURCE', 'SKILL', '技能', null, 1, 1, '#16A085', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BATTLE_BUFF_SOURCE' and item_code = 'SKILL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_BATTLE_BUFF_SOURCE_ITEM', 'BATTLE_BUFF_SOURCE', 'ITEM', '物品', null, 2, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BATTLE_BUFF_SOURCE' and item_code = 'ITEM');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_131d0399a02cb0084790b5de19c', 'CHARACTER_STATE_STATUS', 'ACTIVE', '生效中', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHARACTER_STATE_STATUS' and item_code = 'ACTIVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_4f17a0976fd1aaab89cf3dbebfe', 'CHARACTER_STATE_STATUS', 'EXPIRED', '已失效', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CHARACTER_STATE_STATUS' and item_code = 'EXPIRED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_fd38424abed2b75eee877e36e5f', 'AI_DECISION_STATUS', 'PENDING_REVIEW', '待审', null, 1, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_DECISION_STATUS' and item_code = 'PENDING_REVIEW');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_AI_DECISION_STATUS_APPROVED', 'AI_DECISION_STATUS', 'APPROVED', '已通过', null, 2, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_DECISION_STATUS' and item_code = 'APPROVED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_AI_DECISION_STATUS_REJECTED', 'AI_DECISION_STATUS', 'REJECTED', '已打回', null, 3, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_DECISION_STATUS' and item_code = 'REJECTED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_8baf618b59b2a11f8a2e669a147', 'AI_DECISION_STATUS', 'OVERRIDDEN', '已代打', null, 4, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_DECISION_STATUS' and item_code = 'OVERRIDDEN');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_AI_DECISION_STATUS_EXECUTED', 'AI_DECISION_STATUS', 'EXECUTED', '已执行', null, 5, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_DECISION_STATUS' and item_code = 'EXECUTED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_13707bd3fa417d12372339ae59e', 'AI_DECISION_STATUS', 'SUSPENDED', '超时暂停', null, 6, 1, '#C45656', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_DECISION_STATUS' and item_code = 'SUSPENDED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_f6aae3c161aa10dc9f40c2f44fd', 'AI_DECISION_STATUS', 'ROLLED_BACK', '已回滚', null, 7, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_DECISION_STATUS' and item_code = 'ROLLED_BACK');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_AI_DECISION_STATUS_FAILED', 'AI_DECISION_STATUS', 'FAILED', '回执失败', null, 8, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_DECISION_STATUS' and item_code = 'FAILED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_AI_ACTION_TYPE_SAY', 'AI_ACTION_TYPE', 'SAY', '台词', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_ACTION_TYPE' and item_code = 'SAY');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_AI_ACTION_TYPE_NARRATE', 'AI_ACTION_TYPE', 'NARRATE', '叙述', null, 2, 1, '#16A085', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_ACTION_TYPE' and item_code = 'NARRATE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_AI_ACTION_TYPE_MOVE', 'AI_ACTION_TYPE', 'MOVE', '移动', null, 3, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_ACTION_TYPE' and item_code = 'MOVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_AI_ACTION_TYPE_ATTACK', 'AI_ACTION_TYPE', 'ATTACK', '攻击', null, 4, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_ACTION_TYPE' and item_code = 'ATTACK');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_AI_ACTION_TYPE_USE_ITEM', 'AI_ACTION_TYPE', 'USE_ITEM', '使用物品', null, 5, 1, '#8E44AD', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_ACTION_TYPE' and item_code = 'USE_ITEM');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_AI_ACTION_TYPE_END_TURN', 'AI_ACTION_TYPE', 'END_TURN', '结束行动', null, 6, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_ACTION_TYPE' and item_code = 'END_TURN');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_AI_REVIEW_SCOPE_ACTION_TYPE', 'AI_REVIEW_SCOPE', 'ACTION_TYPE', '内容类别', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_REVIEW_SCOPE' and item_code = 'ACTION_TYPE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_AI_REVIEW_SCOPE_CHARACTER', 'AI_REVIEW_SCOPE', 'CHARACTER', '指定 NPC', null, 2, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_REVIEW_SCOPE' and item_code = 'CHARACTER');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_HAND_HOLD_MODE_ONE_HAND', 'HAND_HOLD_MODE', 'ONE_HAND', '单手', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'HAND_HOLD_MODE' and item_code = 'ONE_HAND');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_HAND_HOLD_MODE_TWO_HAND', 'HAND_HOLD_MODE', 'TWO_HAND', '双手', null, 2, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'HAND_HOLD_MODE' and item_code = 'TWO_HAND');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_AI_NARRATIVE_STATUS_VISIBLE', 'AI_NARRATIVE_STATUS', 'VISIBLE', '可见', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_NARRATIVE_STATUS' and item_code = 'VISIBLE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_e184d7d65be2e86818438aba045', 'AI_NARRATIVE_STATUS', 'ROLLED_BACK', '已撤回', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'AI_NARRATIVE_STATUS' and item_code = 'ROLLED_BACK');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_FORBIDDEN_TYPE_SKILL', 'FORBIDDEN_TYPE', 'SKILL', '技能', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'FORBIDDEN_TYPE' and item_code = 'SKILL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_FORBIDDEN_TYPE_TALENT', 'FORBIDDEN_TYPE', 'TALENT', '天赋', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'FORBIDDEN_TYPE' and item_code = 'TALENT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_FORBIDDEN_TYPE_ITEM', 'FORBIDDEN_TYPE', 'ITEM', '物品', null, 3, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'FORBIDDEN_TYPE' and item_code = 'ITEM');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_BUFF_CATEGORY_BUFF', 'BUFF_CATEGORY', 'BUFF', '增益', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BUFF_CATEGORY' and item_code = 'BUFF');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_BUFF_CATEGORY_DEBUFF', 'BUFF_CATEGORY', 'DEBUFF', '减益', null, 2, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BUFF_CATEGORY' and item_code = 'DEBUFF');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_b4a27ba1b6ee69c4b49de1c00e4', 'BUFF_EFFECT_TARGET', 'HEALTH_POINT', '生命值', null, 1, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BUFF_EFFECT_TARGET' and item_code = 'HEALTH_POINT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_560304833107dadd854a65612ba', 'BUFF_EFFECT_TARGET', 'SPIRIT_POINT', '精神值', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BUFF_EFFECT_TARGET' and item_code = 'SPIRIT_POINT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_69478830dafe76c2d6a942a5685', 'BUFF_EFFECT_TARGET', 'STAMINA_POINT', '体力点', null, 3, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BUFF_EFFECT_TARGET' and item_code = 'STAMINA_POINT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_10ae827750749b17f7a644f3d95', 'BUFF_EFFECT_TARGET', 'MIND_POINT', '心灵点', null, 4, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BUFF_EFFECT_TARGET' and item_code = 'MIND_POINT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_f72e44eea5a6713303067549789', 'BUFF_EFFECT_TARGET', 'PROFESSION_POINT', '职业点', null, 5, 1, '#C2783C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BUFF_EFFECT_TARGET' and item_code = 'PROFESSION_POINT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_BUFF_EFFECT_TARGET_ATTR', 'BUFF_EFFECT_TARGET', 'ATTR', '五项属性', null, 6, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'BUFF_EFFECT_TARGET' and item_code = 'ATTR');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_f55cab0c7302854cc719951780e', 'CAMPAIGN_BUFF_TARGET', 'MAP_CELL', '地图格', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_BUFF_TARGET' and item_code = 'MAP_CELL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_6ea8732b73d7927799353ad349d', 'CAMPAIGN_BUFF_TARGET', 'CHARACTER', '角色', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_BUFF_TARGET' and item_code = 'CHARACTER');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_SKILL_BUFF_TARGET_SELF', 'SKILL_BUFF_TARGET', 'SELF', '自身', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_BUFF_TARGET' and item_code = 'SELF');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_df99a33043a776dac0c8c20a0bd', 'SKILL_BUFF_TARGET', 'CAST_TARGET', '被施放对象', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'SKILL_BUFF_TARGET' and item_code = 'CAST_TARGET');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ITEM_BUFF_TARGET_SELF', 'ITEM_BUFF_TARGET', 'SELF', '自身', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ITEM_BUFF_TARGET' and item_code = 'SELF');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ITEM_BUFF_TARGET_USE_TARGET', 'ITEM_BUFF_TARGET', 'USE_TARGET', '被使用对象', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ITEM_BUFF_TARGET' and item_code = 'USE_TARGET');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ITEM_BUFF_TIMING_HOLD', 'ITEM_BUFF_TIMING', 'HOLD', '持有', null, 1, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ITEM_BUFF_TIMING' and item_code = 'HOLD');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_ITEM_BUFF_TIMING_USE', 'ITEM_BUFF_TIMING', 'USE', '使用', null, 2, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'ITEM_BUFF_TIMING' and item_code = 'USE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_OAUTH_CLIENT_STATUS_ENABLED', 'OAUTH_CLIENT_STATUS', 'ENABLED', '启用', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_CLIENT_STATUS' and item_code = 'ENABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_a237001b38781471b26b6ce56cd', 'OAUTH_CLIENT_STATUS', 'DISABLED', '禁用', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_CLIENT_STATUS' and item_code = 'DISABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_OAUTH_CLIENT_SOURCE_DYNAMIC', 'OAUTH_CLIENT_SOURCE', 'DYNAMIC', '动态注册', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_CLIENT_SOURCE' and item_code = 'DYNAMIC');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_OAUTH_CLIENT_SOURCE_MANUAL', 'OAUTH_CLIENT_SOURCE', 'MANUAL', '管理员手工登记', null, 2, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_CLIENT_SOURCE' and item_code = 'MANUAL');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_a320054d4029af701807e5d6cba', 'OAUTH_AUTHORIZATION_STATUS', 'ACTIVE', '生效中', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_AUTHORIZATION_STATUS' and item_code = 'ACTIVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_7e967ab361d45e39f4031206349', 'OAUTH_AUTHORIZATION_STATUS', 'REVOKED', '已解除', null, 2, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_AUTHORIZATION_STATUS' and item_code = 'REVOKED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_OAUTH_TOKEN_TYPE_ACCESS', 'OAUTH_TOKEN_TYPE', 'ACCESS', '访问令牌', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_TOKEN_TYPE' and item_code = 'ACCESS');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_OAUTH_TOKEN_TYPE_REFRESH', 'OAUTH_TOKEN_TYPE', 'REFRESH', '刷新令牌', null, 2, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_TOKEN_TYPE' and item_code = 'REFRESH');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_OAUTH_TOKEN_STATUS_ACTIVE', 'OAUTH_TOKEN_STATUS', 'ACTIVE', '有效', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_TOKEN_STATUS' and item_code = 'ACTIVE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_OAUTH_TOKEN_STATUS_REVOKED', 'OAUTH_TOKEN_STATUS', 'REVOKED', '已失效', null, 2, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_TOKEN_STATUS' and item_code = 'REVOKED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_OAUTH_CONSENT_ACTION_GRANT', 'OAUTH_CONSENT_ACTION', 'GRANT', '同意授权', null, 1, 1, '#67C23A', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_CONSENT_ACTION' and item_code = 'GRANT');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_212939cbad2ea13af84919ba128', 'OAUTH_CONSENT_ACTION', 'USER_REVOKE', '用户解除授权', null, 2, 1, '#E6A23C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_CONSENT_ACTION' and item_code = 'USER_REVOKE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_70f15aeea9c7f5b68f1911e9697', 'OAUTH_CONSENT_ACTION', 'ADMIN_REVOKE', '管理员强制解除', null, 3, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_CONSENT_ACTION' and item_code = 'ADMIN_REVOKE');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_c4658a0d830be34630f013eda57', 'OAUTH_CONSENT_ACTION', 'CLIENT_DISABLED', '客户端被禁用', null, 4, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'OAUTH_CONSENT_ACTION' and item_code = 'CLIENT_DISABLED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CAMPAIGN_EVENT_ROLE_ACTOR', 'CAMPAIGN_EVENT_ROLE', 'ACTOR', '发起', null, 1, 1, '#409EFF', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_EVENT_ROLE' and item_code = 'ACTOR');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_8c5f18a2fdfb039c4e9a5db8331', 'CAMPAIGN_EVENT_ROLE', 'AFFECTED', '被波及', null, 2, 1, '#F56C6C', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_EVENT_ROLE' and item_code = 'AFFECTED');

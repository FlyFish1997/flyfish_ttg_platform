-- 本文件由 tools/schema/generate.mjs 生成 —— 请勿手工编辑。
-- 表结构来源：tools/schema/designs/*.json（经 ctdutil 生成）
-- 约束来源：tools/schema/manual/constraints.sql（人工维护）
-- 数据来源：tools/schema/seeds/*.json（字典初始码值）
-- 目标库：H2（文件模式） | 生成器：ctdutil 2.2.0
-- 已改写为幂等形态（if not exists），可被 Spring Boot 在每次启动时安全重复执行。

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
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

comment on table public.t_campaign is '战役（必须挂在店家名下，一个店家可持有多个）';
comment on column public.t_campaign.campaign_id is '战役ID';
comment on column public.t_campaign.campaign_name is '战役名';
comment on column public.t_campaign.shop_id is '所属店家（存用户表的 user_id，该用户 user_type = SHOP）';
comment on column public.t_campaign.scenario_id is '使用的剧本（存剧本的 scenario_id）';
comment on column public.t_campaign.status is '状态：筹备中 / 进行中 / 已完结 / 已取消（取字典 CAMPAIGN_STATUS）';
comment on column public.t_campaign.start_date is '开团日期';
comment on column public.t_campaign.end_date is '结团日期（未结团留空）';
comment on column public.t_campaign.player_limit is '计划人数上限';
comment on column public.t_campaign.summary is '战役简介';
comment on column public.t_campaign.created_at is '创建时间';
comment on column public.t_campaign.updated_at is '最后修改时间';
comment on column public.t_campaign.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_campaign.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_campaign.reserve_3 is '备用字段3（用途待定）';

alter table public.t_campaign add constraint if not exists pk_t_campaign primary key (campaign_id);

create index if not exists idx_t_campaign_01 on public.t_campaign (shop_id);

create index if not exists idx_t_campaign_02 on public.t_campaign (scenario_id);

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

-- ======== t-scenario.json ========
create table if not exists public.t_scenario (
    scenario_id varchar(32) not null,
    scenario_name varchar(200),
    scenario_summary varchar(1000),
    creator_id varchar(32),
    status varchar(64),
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

comment on table public.t_scenario is '剧本（多个章节构成一个剧本）';
comment on column public.t_scenario.scenario_id is '剧本ID';
comment on column public.t_scenario.scenario_name is '剧本名';
comment on column public.t_scenario.scenario_summary is '剧本简介';
comment on column public.t_scenario.creator_id is '创建人（存用户表里的 user_id）';
comment on column public.t_scenario.status is '状态：草稿 / 已发布 / 已归档（取字典 SCENARIO_STATUS）';
comment on column public.t_scenario.created_at is '创建时间';
comment on column public.t_scenario.updated_at is '最后修改时间';
comment on column public.t_scenario.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_scenario.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_scenario.reserve_3 is '备用字段3（用途待定）';

alter table public.t_scenario add constraint if not exists pk_t_scenario primary key (scenario_id);

create index if not exists idx_t_scenario_01 on public.t_scenario (creator_id);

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
    last_login_at timestamp,
    created_at timestamp,
    updated_at timestamp,
    reserve_1 varchar(200),
    reserve_2 varchar(200),
    reserve_3 varchar(200)
);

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
comment on column public.t_user.last_login_at is '最后一次登录时间';
comment on column public.t_user.created_at is '注册时间';
comment on column public.t_user.updated_at is '资料最后修改时间';
comment on column public.t_user.reserve_1 is '备用字段1（用途待定）';
comment on column public.t_user.reserve_2 is '备用字段2（用途待定）';
comment on column public.t_user.reserve_3 is '备用字段3（用途待定）';

alter table public.t_user add constraint if not exists pk_t_user primary key (user_id);

create index if not exists idx_t_user_01 on public.t_user (phone);

create unique index if not exists uq_t_user_login_name on public.t_user (login_name);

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
select 'SEED_CAMPAIGN_STATUS_COMPLETED', 'CAMPAIGN_STATUS', 'COMPLETED', '已完结', null, 3, 1, '#909399', null, current_timestamp, current_timestamp
where not exists (select 1 from public.t_dict_item where dict_type = 'CAMPAIGN_STATUS' and item_code = 'COMPLETED');

insert into public.t_dict_item
    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status, color_value, num_value, created_at, updated_at)
select 'SEED_CAMPAIGN_STATUS_CANCELLED', 'CAMPAIGN_STATUS', 'CANCELLED', '已取消', null, 4, 1, '#F56C6C', null, current_timestamp, current_timestamp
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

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

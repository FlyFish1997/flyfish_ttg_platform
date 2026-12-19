-- V4__persona_drop_system_prompt.sql（2026-12-19 用户口径：人格不再需要系统提示词字段，只保留 description 作为人格介绍）
-- 由 migration-draft.mjs 对比 HEAD schema.sql 生成草稿后人工审核：删除列无法自动生成，改为显式 drop column if exists（幂等）。
-- V3 已提交冻结，不在 V3 上修改；变化追加为 V4。H2 删除列后会压缩 ordinal_position，V1..V4 与 schema.sql 逐列一致。

comment on column public.t_persona.description is '人格介绍（可空，≤ 4000 字；作为人格介绍内容同步给 AI 中心与后续模型）';

alter table public.t_persona drop column if exists system_prompt;

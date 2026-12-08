-- 知识图谱实体 id 由「前缀 + 业务主键」拼成（wiki:<36 位 pageId> = 41 字符，
-- term:<术语 slug> 同样可能超过 36），而 V36 建表时把 id 与关系两端的实体 id 定义成
-- VARCHAR(36)，导致任何 wiki 页面保存时的图谱重建都因「value too long」整体回滚。
-- 这里把三列宽度对齐 JPA 实体定义（VARCHAR(512)），并重建外键。
ALTER TABLE kg_relations DROP CONSTRAINT IF EXISTS fk_kg_relations_source;
ALTER TABLE kg_relations DROP CONSTRAINT IF EXISTS fk_kg_relations_target;

ALTER TABLE kg_entities ALTER COLUMN id TYPE VARCHAR(512);
ALTER TABLE kg_relations ALTER COLUMN source_entity_id TYPE VARCHAR(512);
ALTER TABLE kg_relations ALTER COLUMN target_entity_id TYPE VARCHAR(512);

ALTER TABLE kg_relations
    ADD CONSTRAINT fk_kg_relations_source
        FOREIGN KEY (source_entity_id) REFERENCES kg_entities (id) ON DELETE CASCADE;
ALTER TABLE kg_relations
    ADD CONSTRAINT fk_kg_relations_target
        FOREIGN KEY (target_entity_id) REFERENCES kg_entities (id) ON DELETE CASCADE;

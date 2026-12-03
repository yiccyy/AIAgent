-- 会话标题来源用于区分默认、自动兜底、模型生成和用户手工标题。
ALTER TABLE conversation
    ADD COLUMN title_source VARCHAR(20) NOT NULL DEFAULT 'USER'
    COMMENT '标题来源：DEFAULT、FALLBACK、MODEL、USER'
    AFTER title;

-- 历史非默认标题视为用户已认可，禁止后续异步生成覆盖。
-- 只有空白新会话继续允许自动命名。
UPDATE conversation
SET title_source = 'DEFAULT'
WHERE title = '新对话' AND next_sequence = 1;

ALTER TABLE conversation
    MODIFY COLUMN title_source VARCHAR(20) NOT NULL DEFAULT 'DEFAULT'
    COMMENT '标题来源：DEFAULT、FALLBACK、MODEL、USER';

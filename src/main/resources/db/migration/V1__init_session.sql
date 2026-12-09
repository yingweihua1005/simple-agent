-- =============================================================================
-- V1：会话表
--
-- 背景：会话列表与「服务端签发 sessionId」需要一个持久化的权威数据源。
--
-- 存储选型（真实做法，不是 demo 妥协）：
--   会话是业务实体——要归属校验、要审计、要长期留存，因此落 MySQL。
--   Redis 只适合缓存与临时态：30 天 TTL 到期即消失、重启可能丢数据、无事务约束，
--   不能作为会话数据的权威来源。
--
-- 设计约定：
--   1. 主键 BIGINT AUTO_INCREMENT（全局唯一，不依赖进程内计数器）。
--   2. session_id 是对外暴露的会话标识，由服务端签发（UUID），唯一键硬约束防重复。
--      客户端传上来的 session_id 必须先过存在性校验，未签发过的一律拒绝。
--   3. 列表查询按 created_at 倒序，建索引避免全表排序。
--   4. 不存对话内容（零记忆），只有会话元数据。
-- =============================================================================

CREATE TABLE chat_session (
    id         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    session_id VARCHAR(64)  NOT NULL                COMMENT '对外会话标识，服务端签发（UUID）',
    title      VARCHAR(256) NOT NULL DEFAULT '新会话' COMMENT '会话标题，取首句提问前若干字',
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    -- 唯一键兼做幂等与归属校验的硬约束：同一个 session_id 不可能存在两行
    UNIQUE KEY uk_session_id (session_id),
    -- 列表按创建时间倒序，建索引避免全表排序
    KEY idx_created_at (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '会话';

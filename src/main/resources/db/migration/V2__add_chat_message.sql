-- =============================================================================
-- V2：会话消息表 + 会话乐观锁版本号
--
-- 背景：S1 是「零记忆」——每次提问只把当前这一句交给模型，模型答不出上一句。
--       现在要让同一个 sessionId 的多次提问能接上话，办法是把历史消息落库，
--       每次调用模型前读出来、连同本轮提问一起发过去。
--
-- 【为什么只能新增 V2，不能改 V1】
--   Flyway 对已应用过的迁移脚本做校验和比对，覆盖整个文件——连注释都不能改，
--   改了启动就会失败（Migration checksum mismatch）。表结构变更一律新增版本号。
--
-- 存储选型（与 chat_session 一致）：
--   消息是业务数据——要能回显、要审计、多实例下任意 Pod 都要读得到，因此落 MySQL。
--   放 JVM 内存的话，Pod A 写的消息切到 Pod B 就看不到，表现为「刚说的话换台机器就忘了」。
-- =============================================================================

-- -----------------------------------------------------------------------------
-- 1) 会话表加乐观锁版本号
--
-- 用途：同一会话的两个请求并发提交时，靠它保证「只有一个成功」。
--   读历史时记下 version，提交时 UPDATE ... WHERE version = 读到的值，
--   影响 0 行就说明期间有别的请求提交过 → 拒绝本次提交（HTTP 409）。
--
-- 为什么不用「读的时候加锁」：模型调用要几秒到几十秒，锁跨越模型调用会长时间占用数据库连接。
--   所以读不加锁，只在提交那一刻用版本号做一次原子比较（CAS）。
-- -----------------------------------------------------------------------------
ALTER TABLE chat_session
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0
        COMMENT '乐观锁版本号：每成功写入一轮对话 +1';

-- -----------------------------------------------------------------------------
-- 2) 消息表
-- -----------------------------------------------------------------------------
CREATE TABLE chat_message (
    id         BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键，同时决定会话内顺序',
    session_id VARCHAR(64) NOT NULL                COMMENT '所属会话',
    role       VARCHAR(16) NOT NULL                COMMENT 'USER / ASSISTANT，与 SDK 的 MsgRole 同名',
    content    TEXT        NOT NULL                COMMENT '消息文本',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '写入时间（以库时间为准）',
    PRIMARY KEY (id),
    -- 读历史固定是 WHERE session_id = ? ORDER BY id ASC，这个复合索引直接覆盖
    KEY idx_session_id (session_id, id),
    -- 删除会话时自动清掉它的消息，不留孤儿行（SessionService.delete 因此不用改）
    CONSTRAINT fk_message_session FOREIGN KEY (session_id)
        REFERENCES chat_session (session_id) ON DELETE CASCADE,
    -- role 只允许两种角色：防止脏数据混进历史，被当成用户提问发给模型
    CONSTRAINT chk_message_role CHECK (role IN ('USER', 'ASSISTANT'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '会话消息';

-- -----------------------------------------------------------------------------
-- 设计说明（逐条对应上面的 DDL）
--
-- 1. 主键 BIGINT AUTO_INCREMENT：
--    MySQL 自增在多实例下天然全局唯一，不依赖进程内计数器。
--    同一事务内先插 USER 后插 ASSISTANT，id 递增即保证「一问在前、一答在后」。
--
-- 2. 顺序用 id 而不是 created_at：
--    DATETIME(3) 精度到毫秒，同一毫秒内的两条消息无法定序；
--    自增 id 严格单调，读历史永远不会乱序。
--
-- 3. role 用 VARCHAR + CHECK，不用 ENUM：
--    取值与 SDK 的 MsgRole 枚举名一致，组装消息时零转换成本；
--    ENUM 改取值要 DDL，是长期痛点。
--
-- 4. created_at 用数据库时间：
--    多 Pod 的系统时钟可能有偏差，以库时间为准（与 chat_session 的约定一致）。
--
-- 5. 不存 token 用量字段：
--    本阶段只在日志里打印，观察「历史越长、inputTokens 越大」这个现象即可；
--    现在建字段属于过早设计。
-- -----------------------------------------------------------------------------

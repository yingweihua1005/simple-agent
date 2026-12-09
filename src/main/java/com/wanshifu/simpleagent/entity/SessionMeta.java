package com.wanshifu.simpleagent.entity;

import java.time.LocalDateTime;

/**
 * 会话元数据，对应数据库表 {@code chat_session}。
 *
 * <p><b>为什么不存对话内容</b>：会话表只放元数据（标识、标题、时间）。
 * 对话消息在 {@code chat_message} 表里，由 {@link ChatMessage} 承载——
 * 两者按 sessionId 关联，职责分开：列表页只读元数据，点开会话才读消息。
 *
 * <p><b>为什么不用 ORM 实体注解</b>：本工程用 JdbcTemplate + 手写 SQL，
 * 表结构与 SQL 都能一眼看懂，不需要引入 MyBatis-Plus 这类额外框架。
 *
 * @author simple-agent
 */
public class SessionMeta {

    /** 对外会话标识，由服务端签发（UUID）。客户端提问时带上它。 */
    private String sessionId;

    /** 会话标题，取首句提问的前若干字。 */
    private String title;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    /**
     * 无参构造器。
     */
    public SessionMeta() {
    }

    /**
     * 全参构造器。
     *
     * @param sessionId 会话标识
     * @param title     会话标题
     * @param createdAt 创建时间
     */
    public SessionMeta(String sessionId, String title, LocalDateTime createdAt) {
        this.sessionId = sessionId;
        this.title = title;
        this.createdAt = createdAt;
    }

    /**
     * 获取会话标识。
     *
     * @return 会话标识
     */
    public String getSessionId() {
        return sessionId;
    }

    /**
     * 设置会话标识。
     *
     * @param sessionId 会话标识
     */
    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    /**
     * 获取会话标题。
     *
     * @return 会话标题
     */
    public String getTitle() {
        return title;
    }

    /**
     * 设置会话标题。
     *
     * @param title 会话标题
     */
    public void setTitle(String title) {
        this.title = title;
    }

    /**
     * 获取创建时间。
     *
     * @return 创建时间
     */
    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    /**
     * 设置创建时间。
     *
     * @param createdAt 创建时间
     */
    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}

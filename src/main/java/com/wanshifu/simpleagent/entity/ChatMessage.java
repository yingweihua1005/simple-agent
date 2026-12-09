package com.wanshifu.simpleagent.entity;

import java.time.LocalDateTime;

/**
 * 一条会话消息，对应数据库表 {@code chat_message}。
 *
 * <p><b>这是「短期记忆」的载体</b>：同一个 sessionId 下的消息按 id 升序读出来，
 * 就是这个会话到目前为止的完整对话历史。
 *
 * <p><b>与 SDK 的 {@code Msg} 的区别</b>（容易混，务必分清）：
 * <ul>
 *   <li>本类是<b>业务实体</b>，一行数据库记录，只有四个字段。</li>
 *   <li>SDK 的 {@code Msg} 是<b>内存对象</b>，里面是 {@code ContentBlock} 列表，
 *       还带 usage、timestamp 等运行时信息。组装模型输入时，由本类转成 {@code Msg}。</li>
 * </ul>
 *
 * <p><b>为什么不用 ORM 实体注解</b>：与 {@link SessionMeta} 一致，本工程用
 * JdbcTemplate + 手写 SQL，表结构与 SQL 一眼看懂。
 *
 * @author simple-agent
 */
public class ChatMessage {

    /** 所属会话标识（服务端签发的 UUID）。 */
    private String sessionId;

    /** 角色：{@code USER} 或 {@code ASSISTANT}，与 SDK 的 {@code MsgRole} 同名。 */
    private String role;

    /** 消息文本。 */
    private String content;

    /** 写入时间（数据库时间）。 */
    private LocalDateTime createdAt;

    /**
     * 无参构造器。
     */
    public ChatMessage() {
    }

    /**
     * 全参构造器。
     *
     * @param sessionId 所属会话标识
     * @param role      角色（USER / ASSISTANT）
     * @param content   消息文本
     * @param createdAt 写入时间
     */
    public ChatMessage(String sessionId, String role, String content, LocalDateTime createdAt) {
        this.sessionId = sessionId;
        this.role = role;
        this.content = content;
        this.createdAt = createdAt;
    }

    /**
     * 获取所属会话标识。
     *
     * @return 会话标识
     */
    public String getSessionId() {
        return sessionId;
    }

    /**
     * 设置所属会话标识。
     *
     * @param sessionId 会话标识
     */
    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    /**
     * 获取角色。
     *
     * @return USER 或 ASSISTANT
     */
    public String getRole() {
        return role;
    }

    /**
     * 设置角色。
     *
     * @param role 角色
     */
    public void setRole(String role) {
        this.role = role;
    }

    /**
     * 获取消息文本。
     *
     * @return 消息文本
     */
    public String getContent() {
        return content;
    }

    /**
     * 设置消息文本。
     *
     * @param content 消息文本
     */
    public void setContent(String content) {
        this.content = content;
    }

    /**
     * 获取写入时间。
     *
     * @return 写入时间
     */
    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    /**
     * 设置写入时间。
     *
     * @param createdAt 写入时间
     */
    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}

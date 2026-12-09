package com.wanshifu.simpleagent.repository;

import com.wanshifu.simpleagent.entity.ChatMessage;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * 会话消息表数据访问层（{@code chat_message}）。
 *
 * <p>只做 SQL 读写，不含业务判断——「这一轮能不能写」由 Service 层用版本号决定。
 *
 * <p><b>写入顺序即消息顺序</b>：本类不做任何排序逻辑，顺序完全由主键 id 决定。
 * 同一事务内先插 USER 再插 ASSISTANT，自增 id 保证「一问在前、一答在后」。
 *
 * @author simple-agent
 */
@Repository
public class ChatMessageRepository {

    /** 用户消息角色字面量，与 SDK 的 {@code MsgRole.USER} 同名。 */
    public static final String ROLE_USER = "USER";

    /** 助手消息角色字面量，与 SDK 的 {@code MsgRole.ASSISTANT} 同名。 */
    public static final String ROLE_ASSISTANT = "ASSISTANT";

    /** JDBC 模板，执行 SQL。 */
    private final JdbcTemplate jdbcTemplate;

    /**
     * 结果集映射：把一行 chat_message 记录转成 ChatMessage。
     * 列顺序与下方 SELECT 语句严格对应，改 SQL 时必须同步改这里。
     */
    private static final RowMapper<ChatMessage> ROW_MAPPER = (rs, rowNum) -> new ChatMessage(
            rs.getString("session_id"),
            rs.getString("role"),
            rs.getString("content"),
            toLocalDateTime(rs.getTimestamp("created_at")));

    /**
     * 构造器注入。
     *
     * @param jdbcTemplate JDBC 模板
     */
    public ChatMessageRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 按会话读取全部消息，按 id 升序（即对话发生的先后顺序）。
     *
     * <p><b>为什么按 id 排序而不是 created_at</b>：created_at 精度是毫秒，
     * 同一毫秒内写入的两条消息无法定序；自增 id 严格单调，顺序永不歧义。
     *
     * <p><b>本方法不做存在性校验</b>：会话不存在时返回空列表。
     * 「这个 sessionId 是不是我签发过的」属于业务校验，由 Service 层负责。
     *
     * @param sessionId 会话标识
     * @return 消息列表，按对话顺序排列；会话不存在或没有消息时为空列表
     */
    public List<ChatMessage> findBySessionId(String sessionId) {
        return jdbcTemplate.query(
                "SELECT session_id, role, content, created_at FROM chat_message "
                        + "WHERE session_id = ? ORDER BY id ASC",
                ROW_MAPPER, sessionId);
    }

    /**
     * 插入一条消息。
     *
     * <p>created_at 交给数据库默认值 CURRENT_TIMESTAMP(3)，不在 Java 侧生成——
     * 多实例部署时各 Pod 的系统时钟可能存在偏差，以数据库时间为准更可靠。
     *
     * <p><b>注意</b>：本方法必须在 {@code appendRound} 的事务里调用，
     * 单独调用会导致「有问无答」或「有答无问」的残缺历史。
     *
     * @param sessionId 所属会话标识
     * @param role      角色（{@link #ROLE_USER} / {@link #ROLE_ASSISTANT}）
     * @param content   消息文本
     */
    public void insert(String sessionId, String role, String content) {
        jdbcTemplate.update(
                "INSERT INTO chat_message (session_id, role, content) VALUES (?, ?, ?)",
                sessionId, role, content);
    }

    /**
     * 把 JDBC Timestamp 安全转成 LocalDateTime。
     *
     * @param timestamp JDBC 时间戳，可能为 null
     * @return 本地日期时间；入参为 null 时返回 null
     */
    private static LocalDateTime toLocalDateTime(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}

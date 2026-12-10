package com.wanshifu.simpleagent.repository;

import com.wanshifu.simpleagent.entity.SessionMeta;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * 会话表数据访问层（{@code chat_session}）。
 *
 * <p>只做 SQL 读写，不含业务判断——「会话是否存在」这类校验由 Service 层决定怎么用。
 *
 * @author simple-agent
 */
@Repository
public class SessionRepository {

    /** 标题默认值的字面量，与建表脚本的 DEFAULT 保持一致。 */
    public static final String DEFAULT_TITLE = "新会话";

    /** JDBC 模板，执行 SQL。 */
    private final JdbcTemplate jdbcTemplate;

    /**
     * 结果集映射：把一行 chat_session 记录转成 SessionMeta。
     * 列顺序与下方所有 SELECT 语句严格对应，改 SQL 时必须同步改这里。
     */
    private static final RowMapper<SessionMeta> ROW_MAPPER = (rs, rowNum) -> new SessionMeta(
            rs.getString("session_id"),
            rs.getString("title"),
            toLocalDateTime(rs.getTimestamp("created_at")));

    /**
     * 构造器注入。
     *
     * @param jdbcTemplate JDBC 模板
     */
    public SessionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 插入一条会话记录。
     *
     * <p>created_at 交给数据库默认值 CURRENT_TIMESTAMP，不在 Java 侧生成——
     * 多实例部署时各 Pod 的系统时钟可能存在偏差，以数据库时间为准更可靠。
     *
     * @param sessionId 服务端签发的会话标识
     * @param title     会话标题
     */
    public void insert(String sessionId, String title) {
        jdbcTemplate.update(
                "INSERT INTO chat_session (session_id, title) VALUES (?, ?)",
                sessionId, title);
    }

    /**
     * 按创建时间倒序列出所有会话。
     *
     * @return 会话元数据列表，最新的在前
     */
    public List<SessionMeta> findAllOrderByCreatedAtDesc() {
        return jdbcTemplate.query(
                "SELECT session_id, title, created_at FROM chat_session "
                        + "ORDER BY created_at DESC, id DESC",
                ROW_MAPPER);
    }

    /**
     * 按会话标识查询单条记录。
     *
     * @param sessionId 会话标识
     * @return 会话元数据；不存在时为空
     */
    public Optional<SessionMeta> findBySessionId(String sessionId) {
        List<SessionMeta> list = jdbcTemplate.query(
                "SELECT session_id, title, created_at FROM chat_session WHERE session_id = ?",
                ROW_MAPPER, sessionId);
        return list.stream().findFirst();
    }

    /**
     * 判断会话是否存在。
     *
     * <p>用 {@code SELECT 1 ... LIMIT 1} 而不是 {@code COUNT(1)}：校验只需要知道有没有，
     * 找到第一行就能停；{@code COUNT(1)} 会把符合条件的行全部数一遍。
     * {@code session_id} 上有唯一键，最多只有 1 行，两者结果一致，但语义更准确。
     *
     * @param sessionId 会话标识
     * @return true 表示存在
     */
    public boolean existsBySessionId(String sessionId) {
        List<Integer> rows = jdbcTemplate.query(
                "SELECT 1 FROM chat_session WHERE session_id = ? LIMIT 1",
                (rs, rowNum) -> rs.getInt(1),
                sessionId);
        return !rows.isEmpty();
    }

    /**
     * 更新会话标题。
     *
     * @param sessionId 会话标识
     * @param title     新标题
     */
    public void updateTitle(String sessionId, String title) {
        jdbcTemplate.update(
                "UPDATE chat_session SET title = ? WHERE session_id = ?",
                title, sessionId);
    }

    /**
     * 删除会话。
     *
     * @param sessionId 会话标识
     */
    public void deleteBySessionId(String sessionId) {
        jdbcTemplate.update("DELETE FROM chat_session WHERE session_id = ?", sessionId);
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

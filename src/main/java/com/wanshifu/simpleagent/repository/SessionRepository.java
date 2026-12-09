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
     * 读取会话当前的乐观锁版本号。
     *
     * <p>提问链路用它<b>同时完成两件事</b>：归属校验（查不到就是伪造或已删除的 sessionId）
     * 与取版本号（提交时要用它做 CAS）。比先 {@code exists} 再单独查版本号少一次查询。
     *
     * @param sessionId 会话标识
     * @return 版本号；会话不存在时为空
     */
    public Optional<Long> findVersionBySessionId(String sessionId) {
        List<Long> rows = jdbcTemplate.query(
                "SELECT version FROM chat_session WHERE session_id = ?",
                (rs, rowNum) -> rs.getLong("version"),
                sessionId);
        return rows.stream().findFirst();
    }

    /**
     * 原子地比对并递增版本号（CAS）。
     *
     * <p>SQL 里的 {@code WHERE version = ?} 是关键：数据库在执行这条 UPDATE 时会
     * 对该行加行锁，<b>比较与递增是原子的</b>。两个并发请求读到同一个版本号时，
     * 只有先到的那条 UPDATE 会影响 1 行，后到的影响 0 行——不会两个都成功。
     *
     * <p>调用方根据返回值决定：1 行 = 拿到提交权；0 行 = 期间有别的请求提交过，本次必须放弃。
     *
     * @param sessionId       会话标识
     * @param expectedVersion 读历史时记下的版本号
     * @return 影响行数：1 表示版本号匹配且已 +1；0 表示版本号已变化（并发冲突）或会话已被删除
     */
    public int casBumpVersion(String sessionId, long expectedVersion) {
        return jdbcTemplate.update(
                "UPDATE chat_session SET version = version + 1 "
                        + "WHERE session_id = ? AND version = ?",
                sessionId, expectedVersion);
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

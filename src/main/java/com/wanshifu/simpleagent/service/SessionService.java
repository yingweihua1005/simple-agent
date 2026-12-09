package com.wanshifu.simpleagent.service;

import com.wanshifu.simpleagent.entity.SessionMeta;
import com.wanshifu.simpleagent.repository.SessionRepository;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会话管理服务。
 *
 * <p><b>sessionId 为什么必须由服务端签发</b>（最重要的设计判断）：
 * <ul>
 *   <li>客户端传上来的任何标识都<b>不可信</b>——它可以伪造任意 id、也可以拿别人的 id 来提问。
 *       只有服务端签发，才能保证全局唯一、才能校验「这个 id 是不是我发出去的」。</li>
 *   <li>服务端签发并落库后，提问时先校验「这个 sessionId 是不是我签发过的」，
 *       校验不过直接拒绝。这一条是真实系统的必备防线，不是可选项。</li>
 *   <li>真实做法：新建会话时服务端生成 id 并落库，返回给前端；前端后续提问带上它。
 *       <b>不是</b>前端自己随机生成一个字符串塞给服务端——那样服务端无法校验真伪。</li>
 * </ul>
 *
 * <p><b>为什么落 MySQL 而不是 Redis 或 JVM 内存</b>：
 * <ul>
 *   <li>会话是<b>业务实体</b>：要归属校验、要审计、要长期留存——必须落 DB。
 *       Redis 只适合缓存与临时态：TTL 到期即消失、重启可能丢数据、无事务约束。</li>
 *   <li>JVM 内存更不行：多实例部署时 Pod A 创建的会话切到 Pod B 就查不到，
 *       表现为「刚建的会话刷新一下就消失了」。</li>
 * </ul>
 *
 * @author simple-agent
 */
@Service
public class SessionService {

    private static final Logger log = LoggerFactory.getLogger(SessionService.class);

    /** 标题最大长度：超出截断并加省略号。 */
    private static final int TITLE_MAX_LENGTH = 30;

    /** 会话数据访问层。 */
    private final SessionRepository sessionRepository;

    /**
     * 构造器注入。
     *
     * @param sessionRepository 会话数据访问层
     */
    public SessionService(SessionRepository sessionRepository) {
        this.sessionRepository = sessionRepository;
    }

    /**
     * 新建会话：服务端签发 sessionId 并落库。
     *
     * <p>UUID v4 保证全局唯一，不依赖进程内计数器（多实例下进程内计数器会撞号）。
     * 数据库唯一键 {@code uk_session_id} 是最后一道防线——即使 UUID 碰撞也会被拒绝。
     *
     * @return 新建的会话元数据（含服务端签发的 sessionId）
     */
    @Transactional
    public SessionMeta create() {
        String sessionId = UUID.randomUUID().toString();
        sessionRepository.insert(sessionId, SessionRepository.DEFAULT_TITLE);

        log.info("新建会话：sessionId={}", sessionId);
        // 回查一次以拿到数据库生成的 created_at，保证返回给前端的数据与库里一致
        return sessionRepository.findBySessionId(sessionId)
                .orElseThrow(() -> new IllegalStateException("会话创建后回查失败：sessionId=" + sessionId));
    }

    /**
     * 按创建时间倒序列出所有会话。
     *
     * @return 会话元数据列表，最新的在前
     */
    public List<SessionMeta> list() {
        return sessionRepository.findAllOrderByCreatedAtDesc();
    }

    /**
     * 查询单个会话。
     *
     * @param sessionId 会话标识
     * @return 会话元数据；不存在时为空
     */
    public Optional<SessionMeta> findById(String sessionId) {
        return sessionRepository.findBySessionId(sessionId);
    }

    /**
     * 校验会话是否为服务端签发且仍然有效。
     *
     * <p>提问前必须调这个方法：客户端传上来的 sessionId 可能是伪造的、也可能是别人的，
     * 不校验就接受等于把「用任意 id 提问」的入口敞开。
     *
     * @param sessionId 会话标识
     * @return true 表示该会话是本服务签发且仍然存在
     */
    public boolean exists(String sessionId) {
        return sessionRepository.existsBySessionId(sessionId);
    }

    /**
     * 读取会话当前的乐观锁版本号，同时完成归属校验。
     *
     * <p><b>提问链路的第一个调用</b>：客户端传上来的 sessionId 可能是伪造的、也可能是别人的，
     * 必须先校验。查不到就直接拒绝——不能让伪造标识读到别人的历史消息，更不能让它消耗模型额度。
     *
     * <p>把「校验存在」和「取版本号」合成一次查询：版本号在提交时要用，
     * 分成两次查询既多一次往返，又可能在两次查询之间发生并发提交。
     *
     * @param sessionId 会话标识
     * @return 当前版本号
     * @throws NoSuchElementException 会话不存在（伪造或已被删除）
     */
    public long currentVersion(String sessionId) {
        return sessionRepository.findVersionBySessionId(sessionId)
                .orElseThrow(() -> {
                    log.warn("拒绝提问：sessionId 不存在（伪造或已删除） sessionId={}", sessionId);
                    return new NoSuchElementException("会话不存在：" + sessionId);
                });
    }

    /**
     * 原子地比对并递增版本号，拿到「本轮提交权」。
     *
     * <p>由 {@code ChatMessageService#appendRound} 在写消息之前调用：
     * 版本号对得上才允许写，对不上说明读历史之后有别的请求先提交了，本轮必须整体放弃。
     *
     * @param sessionId       会话标识
     * @param expectedVersion 读历史时记下的版本号
     * @return true 表示版本号匹配且已 +1；false 表示并发冲突或会话已被删除
     */
    public boolean casBumpVersion(String sessionId, long expectedVersion) {
        return sessionRepository.casBumpVersion(sessionId, expectedVersion) > 0;
    }

    /**
     * 用首句提问更新会话标题。
     *
     * <p>只在标题还是默认的「新会话」时更新，保证标题稳定为第一句话，
     * 后续提问不会反复改写列表里显示的名字。
     *
     * <p><b>现在由 {@code ChatMessageService#appendRound} 在写消息的同一事务里调用</b>：
     * 标题与消息必须一起成功或一起失败，否则会出现「标题改了但消息没写进去」。
     * 本方法保留 {@code @Transactional}，但 Spring 默认传播级别是 REQUIRED——
     * 外层已有事务时<b>直接加入</b>，不会另起事务。
     *
     * @param sessionId 会话标识
     * @param message   首句提问内容
     */
    @Transactional
    public void updateTitleIfDefault(String sessionId, String message) {
        sessionRepository.findBySessionId(sessionId).ifPresent(meta -> {
            // 已有标题说明首句已设置过，不再改写——标题要稳定
            if (!SessionRepository.DEFAULT_TITLE.equals(meta.getTitle())) {
                return;
            }
            String title = truncate(message, TITLE_MAX_LENGTH);
            sessionRepository.updateTitle(sessionId, title);
            log.info("会话标题已更新：sessionId={} title={}", sessionId, title);
        });
    }

    /**
     * 按字符数截断标题，超出部分用省略号表示。
     *
     * <p><b>为什么不用 {@code String.substring}</b>：Java 的 {@code String} 按 UTF-16 码元存储，
     * 一个 emoji（如 😀）占 2 个 char。直接 {@code substring(0, n)} 很可能停在 emoji 的
     * 中间，留下半个代理对——写进数据库是乱码，前端显示也是问号。
     * 所以这里截断后要检查末尾，若停在高位代理上就再退一格。
     *
     * @param text      原始文本
     * @param maxLength 最大字符数（按 char 计）
     * @return 截断后的文本；未超长时原样返回
     */
    private static String truncate(String text, int maxLength) {
        if (text.length() <= maxLength) {
            return text;
        }
        int end = maxLength;
        // 若截断点落在 emoji 的高位代理上，说明会把一个 emoji 劈成两半，退一格保证完整
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "…";
    }

    /**
     * 删除会话。
     *
     * <p><b>删除前先校验存在性</b>：不校验的话 {@code DELETE FROM ... WHERE session_id = ?}
     * 影响 0 行也不报错，接口照样返回 204——调用方以为删掉了，实际什么都没发生，
     * 「删了个不存在的 id」和「删成功了」完全无法区分。
     *
     * @param sessionId 会话标识
     * @throws NoSuchElementException 会话不存在（伪造或已被删除）
     */
    @Transactional
    public void delete(String sessionId) {
        // 先确认存在，不存在就抛出去让 ApiExceptionHandler 转成 404
        if (!sessionRepository.existsBySessionId(sessionId)) {
            log.warn("拒绝删除：sessionId 不存在（伪造或已删除） sessionId={}", sessionId);
            throw new NoSuchElementException("会话不存在：" + sessionId);
        }
        sessionRepository.deleteBySessionId(sessionId);
        log.info("删除会话：sessionId={}", sessionId);
    }
}

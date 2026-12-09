package com.wanshifu.simpleagent.service;

import com.wanshifu.simpleagent.entity.ChatMessage;
import com.wanshifu.simpleagent.exception.SessionConflictException;
import com.wanshifu.simpleagent.repository.ChatMessageRepository;
import java.util.List;
import java.util.NoSuchElementException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会话消息服务：短期记忆的读写入口。
 *
 * <p><b>短期记忆是什么</b>：同一个 sessionId 下已经聊过的消息，落在 MySQL 的
 * {@code chat_message} 表里。每次提问前读出来、连同本轮提问一起发给模型——
 * 模型本身无状态，<b>「记忆」是我们自己攒起来、每次重新发给它的</b>。
 *
 * <p><b>本类只做两件事</b>：
 * <ul>
 *   <li>{@link #loadHistory}：读历史（读，不加锁）</li>
 *   <li>{@link #appendRound}：把本轮一问一答原子地写进去（写，靠版本号 CAS 防并发）</li>
 * </ul>
 *
 * @author simple-agent
 */
@Service
public class ChatMessageService {

    private static final Logger log = LoggerFactory.getLogger(ChatMessageService.class);

    /** 消息表数据访问层。 */
    private final ChatMessageRepository chatMessageRepository;

    /** 会话服务：提供版本号 CAS 与标题更新。 */
    private final SessionService sessionService;

    /**
     * 构造器注入。
     *
     * @param chatMessageRepository 消息表数据访问层
     * @param sessionService        会话服务
     */
    public ChatMessageService(ChatMessageRepository chatMessageRepository, SessionService sessionService) {
        this.chatMessageRepository = chatMessageRepository;
        this.sessionService = sessionService;
    }

    /**
     * 读取一个会话的全部历史消息（按对话顺序）。
     *
     * <p><b>不做存在性校验</b>：调用方（{@code ChatService}）已经用
     * {@code SessionService#currentVersion} 校验过归属，这里再查一次是浪费。
     * 会话不存在时返回空列表。
     *
     * @param sessionId 会话标识，调用方需保证它存在
     * @return 消息列表，按 id 升序；没有消息时为空列表
     */
    public List<ChatMessage> loadHistory(String sessionId) {
        return chatMessageRepository.findBySessionId(sessionId);
    }

    /**
     * 读取历史消息，带归属校验——供 HTTP 入口直接使用。
     *
     * <p>为什么单独提供一个带校验的版本：HTTP 入口拿到的 sessionId 来自客户端，
     * 不可信。伪造的 id 必须返回 404，而不是「200 + 空列表」——
     * 后者会让调用方分不清「这个会话真的没有消息」和「这个会话根本不存在」。
     *
     * @param sessionId 会话标识
     * @return 消息列表，按 id 升序
     * @throws NoSuchElementException 会话不存在（伪造或已被删除）
     */
    public List<ChatMessage> loadHistoryOfExistingSession(String sessionId) {
        // 归属校验：会话必须存在才允许读它的历史
        if (!sessionService.exists(sessionId)) {
            log.warn("拒绝读取历史：sessionId 不存在（伪造或已删除） sessionId={}", sessionId);
            throw new NoSuchElementException("会话不存在：" + sessionId);
        }
        return chatMessageRepository.findBySessionId(sessionId);
    }

    /**
     * 把本轮「一问一答」原子地写入历史。
     *
     * <p><b>调用时机</b>：模型已经成功返回回答之后，由 {@code ChatService} 调用。
     * 模型调用失败时不会走到这里——<b>失败的提问不留痕</b>，历史保持干净。
     *
     * <p><b>为什么整个方法是一个事务</b>：这里写了三样东西——版本号、两条消息、会话标题。
     * 它们必须一起成功或一起失败：
     * <ul>
     *   <li>只写版本号不写消息 → 历史少了一轮，而版本号已经前进，后续提交的冲突检测失真</li>
     *   <li>只写消息不写版本号 → 并发的另一个请求也能提交，对话分叉</li>
     *   <li>写了消息和版本号、标题没写 → 首句标题丢失</li>
     * </ul>
     *
     * <p><b>为什么事务里没有模型调用</b>：模型一次调用要几秒到几十秒，
     * 把事务开在模型调用上会长时间占用数据库连接，连接池很快被打满。
     * 所以「读历史 → 调模型」在事务外，只把最后这次提交包进一个毫秒级短事务。
     *
     * <p><b>并发语义</b>：读历史时不加锁，提交时用版本号 CAS。
     * 同一会话两个请求并发时，只有先提交的那个成功，另一个抛
     * {@link SessionConflictException}（HTTP 409），本轮一条消息都不写——
     * 它是基于过期历史算出来的，写进去会造成对话分叉。
     *
     * @param sessionId       会话标识
     * @param expectedVersion 读历史时记下的版本号
     * @param userMessage     本轮用户提问
     * @param assistantReply  本轮模型回答
     * @throws SessionConflictException 期间有别的请求先提交了（并发冲突）
     * @throws NoSuchElementException   会话在提交前已被删除
     */
    @Transactional
    public void appendRound(String sessionId, long expectedVersion, String userMessage, String assistantReply) {
        // 第一步：CAS 抢提交权。这一步同时把「写版本号」和「检测并发」合成一条原子 SQL，
        // 失败则整个事务回滚，消息一条都不会写
        if (!sessionService.casBumpVersion(sessionId, expectedVersion)) {
            // 影响 0 行有两种可能：版本号变了（并发冲突），或会话被删了。
            // 再查一次存在性把两者分开——返回 404 还是 409，调用方的处理方式完全不同
            if (!sessionService.exists(sessionId)) {
                log.warn("提交失败：会话已被删除 sessionId={}", sessionId);
                throw new NoSuchElementException("会话不存在：" + sessionId);
            }
            log.warn("提交失败：会话并发冲突 sessionId={} expectedVersion={}", sessionId, expectedVersion);
            throw new SessionConflictException(sessionId);
        }

        // 第二步：写两条消息。必须先 USER 后 ASSISTANT——
        // 自增 id 决定顺序，写反了读出来就是「先回答后提问」
        chatMessageRepository.insert(sessionId, ChatMessageRepository.ROLE_USER, userMessage);
        chatMessageRepository.insert(sessionId, ChatMessageRepository.ROLE_ASSISTANT, assistantReply);

        // 第三步：首句提问成为会话标题。放在同一事务里，保证标题与消息同生共死
        sessionService.updateTitleIfDefault(sessionId, userMessage);

        log.info("已写入一轮对话：sessionId={} version={} → {}", sessionId, expectedVersion, expectedVersion + 1);
    }
}

package com.wanshifu.simpleagent.service;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import java.util.NoSuchElementException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 问答服务。
 *
 * <p><b>唯一需要理解的方法是 {@link #chat(String, String)}</b>，核心就三步：
 * 校验会话 → 用单例 Agent 发起一次 call → 用完释放该会话的对话记录。
 *
 * <p><b>Agent 为什么是单例</b>：官方文档明确「ReActAgent 在调用之间是无状态的——
 * 同一个 agent 实例可以同时服务多个用户和会话」。实例内部按 (userId, sessionId)
 * 把对话记录存在 {@code ConcurrentHashMap}（stateCache）里，每次 call 用
 * {@code RuntimeContext} 里的 sessionId 定位自己那份，互不干扰；同一会话的并发调用
 * SDK 自动串行化，不同会话并行。常驻 Web 服务的标准形态：启动时建一个、全程复用。
 *
 * <p><b>零记忆怎么做到的</b>：不配 stateStore 只是「不落盘」，进程内存里那份对话上下文
 * 还在（单例 Agent 的 stateCache 跨请求存活）。所以每次回答完（无论成败）调
 * {@code clearContext} 清空该会话的模型可见上下文——下一次同一 sessionId 的 call
 * 从空白上下文开始，模型自然答不出上一句。
 *
 * @author simple-agent
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    /** 全局唯一的 Agent 实例（Spring 单例 Bean，见 AgentConfig#agent）。 */
    private final ReActAgent agent;

    /** 会话服务：校验 sessionId 是否为服务端签发。 */
    private final SessionService sessionService;

    /**
     * 构造器注入。
     *
     * @param agent          AgentConfig 装配的全局唯一智能体实例
     * @param sessionService 会话服务
     */
    public ChatService(ReActAgent agent, SessionService sessionService) {
        this.agent = agent;
        this.sessionService = sessionService;
    }

    /**
     * 发起一次问答。
     *
     * <p><b>sessionId 由服务端签发</b>：前端新建会话时调 {@code POST /api/sessions} 拿到它，
     * 同一会话窗口的多次提问<b>带上同一个值</b>。客户端传上来的标识不可信，
     * 因此这里先做存在性校验——伪造的、已删除的 sessionId 一律拒绝。
     *
     * <p><b>RuntimeContext 为什么传 sessionId</b>：单例 Agent 靠它区分「本次调用
     * 用哪份对话记录」。不传时 SDK 回退到 builder 的 defaultSessionId（默认是
     * agent 的 name），所有请求会挤进同一份记录。【不会传给大模型】——实测 SDK 的
     * model 包从不读取 sessionId，模型请求体里没有它。
     *
     * <p><b>关键认知</b>：AgentScope 的 {@code call()} 返回 Reactor 的 {@code Mono}，
     * 调用是异步的——方法立即返回，实际模型请求在订阅后才发生。这里用 {@code .block()}
     * 变回同步，代码更好懂；代价是当前线程被占用。
     *
 * <p><b>异常语义</b>：模型调用失败（超时、密钥错误、端点不可达）时 {@code block()}
 * 抛异常，由 {@code ApiExceptionHandler} 转成 500 响应。finally 保证无论成败
 * 都清空该会话的对话上下文。
     *
     * @param message   用户提问
     * @param sessionId 会话标识，必须是服务端签发过的；同一会话窗口的多次请求应传同一个值
     * @return 模型生成的回答文本
     * @throws NoSuchElementException sessionId 不存在（伪造或已被删除）
     */
    public String chat(String message, String sessionId) {
        // 归属校验：sessionId 必须是本服务签发且仍存在的，否则一律拒绝。
        // 这一步必须在调用模型之前——不能让伪造标识消耗模型额度。
        if (!sessionService.exists(sessionId)) {
            log.warn("拒绝提问：sessionId 不存在（伪造或已删除） sessionId={}", sessionId);
            throw new NoSuchElementException("会话不存在：" + sessionId);
        }

        log.info("收到提问：sessionId={} length={}", sessionId, message.length());

        // 告诉 SDK 本次调用属于哪个会话（选哪份对话记录）。sessionId 不会发给大模型（见方法注释）
        RuntimeContext context = RuntimeContext.builder().sessionId(sessionId).build();

        try {
            // 一次 call 就是一次完整的 Agent 推理。现在没有工具，模型一轮即答完
            Msg replyMsg = agent.call(message, context).block();

            // 防御性判空：block() 拿到 null 说明 SDK 没给出任何消息（端点异常等）
            if (replyMsg == null) {
                log.warn("模型返回空响应：sessionId={} 可能端点异常", sessionId);
                throw new IllegalStateException("模型未返回有效响应");
            }

            // Msg 里装的是结构化内容块（文本 / 工具调用 / 图片等），getTextContent() 取出纯文本
            String reply = replyMsg.getTextContent();

            // 内容为空同样按失败处理：返回 {"reply":null} 会让前端显示空白气泡，
            // 调用方看不出是「模型没说话」还是「前端渲染坏了」
            if (reply == null || reply.isBlank()) {
                log.warn("模型返回空内容：sessionId={} 可能输出 token 预算过小", sessionId);
                throw new IllegalStateException("模型未返回有效内容");
            }

            // 首句提问用作会话标题，让左侧列表能看出这个会话聊了什么
            sessionService.updateTitleIfDefault(sessionId, message);

            log.info("生成回答：sessionId={} length={}", sessionId, reply.length());
            return reply;
        } finally {
            // 零记忆的关键一步：清空该会话在 Agent 内部累积的对话上下文，
            // 让下一次同 sessionId 的调用从空白上下文开始。
            //
            // 为什么必须清：Agent 是单例复用（AgentConfig#agent），stateCache 是实例字段
            // （ReActAgent.java:286）。没配 stateStore 时 activateSlotForContext 用
            // computeIfAbsent 复用同 sessionId 的 AgentState，而 doCallInner→addToContext
            // 会把每次输入 addAll 进上下文——不清就会累积，模型答得出上一句。
            // 实测去掉本行后，问「我叫小明」再问「我叫什么」会答出「小明」。
            //
            // 为什么用 clearContext 而不是 clearStateCache：后者只释放进程内缓存，
            // Javadoc 明确「不删除 stateStore 里的状态，后续 call 会从 store 重新加载」——
            // 一旦将来配了 stateStore，它会静默失效。clearContext 则会重新加载持久化状态、
            // 清空上下文、再立即持久化，两种情况都正确。
            //
            // 为什么放 finally 而不是成功路径末尾：call 中途失败（超时/密钥错误）时
            // SDK 的 saveStateAfterCallFailure 只做持久化、不回滚已写入的上下文，
            // 不清掉会残留在进程里，泄漏给下一次同会话的调用。
            agent.clearContext(null, sessionId);
        }
    }
}

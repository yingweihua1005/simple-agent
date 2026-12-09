package com.wanshifu.simpleagent.service;

import com.wanshifu.simpleagent.entity.ChatMessage;
import com.wanshifu.simpleagent.repository.ChatMessageRepository;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.AssistantMessage;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.ChatUsage;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 问答服务。
 *
 * <p><b>唯一需要理解的方法是 {@link #chat(String, String)}</b>，链路就五步：
 * 校验并取版本号 → 读历史 → 组装输入 → 调模型 → 提交本轮。
 *
 * <p><b>这个工程最重要的认知</b>：模型本身是<b>无状态</b>的，它不记得上一次你问过什么。
 * 所谓「记忆」，就是<b>我们自己把历史攒起来、每次重新发给它</b>——
 * 记忆不在模型里，也不在框架里，在 {@code chat_message} 表里。
 *
 * <p><b>Agent 为什么是单例</b>：官方文档明确「ReActAgent 在调用之间是无状态的——
 * 同一个 agent 实例可以同时服务多个用户和会话」。实例内部按 (userId, sessionId)
 * 把对话记录存在 {@code ConcurrentHashMap}（stateCache）里，每次 call 用
 * {@code RuntimeContext} 里的 sessionId 定位自己那份，互不干扰；同一会话的并发调用
 * SDK 自动串行化，不同会话并行。常驻 Web 服务的标准形态：启动时建一个、全程复用。
 *
 * @author simple-agent
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    /** 全局唯一的 Agent 实例（Spring 单例 Bean，见 AgentConfig#agent）。 */
    private final ReActAgent agent;

    /** 会话服务：归属校验 + 乐观锁版本号。 */
    private final SessionService sessionService;

    /** 消息服务：读历史 + 提交本轮对话。 */
    private final ChatMessageService chatMessageService;

    /**
     * 构造器注入。
     *
     * @param agent              AgentConfig 装配的全局唯一智能体实例
     * @param sessionService     会话服务
     * @param chatMessageService 消息服务
     */
    public ChatService(ReActAgent agent,
                       SessionService sessionService,
                       ChatMessageService chatMessageService) {
        this.agent = agent;
        this.sessionService = sessionService;
        this.chatMessageService = chatMessageService;
    }

    /**
     * 发起一次问答，带上该会话的历史。
     *
     * <p><b>sessionId 由服务端签发</b>：前端新建会话时调 {@code POST /api/sessions} 拿到它，
     * 同一会话窗口的多次提问<b>带上同一个值</b>。客户端传上来的标识不可信，
     * 因此第一步就做存在性校验——伪造的、已删除的 sessionId 一律拒绝。
     *
     * <p><b>五步链路</b>：
     * <ol>
     *   <li>{@code currentVersion}：归属校验 + 取版本号（一次查询）</li>
     *   <li>{@code loadHistory}：读该会话的全部历史消息</li>
     *   <li>组装 {@code List<Msg>}：历史 + 本轮提问</li>
     *   <li>{@code agent.call(msgs, context)}：调模型（<b>事务外</b>）</li>
     *   <li>{@code appendRound}：CAS + 写入一问一答（短事务）</li>
     * </ol>
     *
     * <p><b>RuntimeContext 为什么传 sessionId</b>：单例 Agent 靠它区分「本次调用
     * 用哪份对话记录」。不传时 SDK 回退到 builder 的 defaultSessionId（默认是
     * agent 的 name），所有请求会挤进同一份记录。【不会传给大模型】——实测 SDK 的
     * model 包从不读取 sessionId，模型请求体里没有它。
     *
     * <p><b>为什么每次调完都要 clearStateCache</b>（本方法最容易踩的坑）：
     * 单例 Agent 会把本次传入的消息<b>累加</b>进它自己的 stateCache。
     * 而我们下一次又会把数据库里的<b>全量历史</b>重新传一遍——
     * 不清掉的话，同一段对话会在上下文里出现两次，token 白白翻倍，模型也会被重复内容干扰。
     * 所以清缓存的职责从「实现零记忆」变成了<b>「防止历史重复」</b>：
     * 历史只有一个权威来源，就是数据库。
     *
     * <p><b>异常语义</b>：
     * <ul>
     *   <li>sessionId 不存在 → {@link NoSuchElementException} → 404</li>
     *   <li>模型调用失败（超时、密钥错误、端点不可达）或返回空 → 抛异常 → 500，
     *       <b>本轮消息一条都不落库</b>（失败不留痕）</li>
     *   <li>同一会话并发提交 → {@code SessionConflictException} → 409</li>
     * </ul>
     *
     * @param message   用户提问
     * @param sessionId 会话标识，必须是服务端签发过的；同一会话窗口的多次请求应传同一个值
     * @return 模型生成的回答文本
     * @throws NoSuchElementException sessionId 不存在（伪造或已被删除）
     */
    public String chat(String message, String sessionId) {
        // 第 1 步：归属校验 + 取版本号。查不到直接拒绝——
        // 不能让伪造标识读到别人的历史，更不能让它消耗模型额度。
        // 版本号留到第 5 步提交时用：它证明「我读到的历史在我提交前没人改过」
        long version = sessionService.currentVersion(sessionId);

        // 第 2 步：读历史。不加锁——模型调用很慢，读的时候锁住会长时间占着数据库连接
        List<ChatMessage> history = chatMessageService.loadHistory(sessionId);

        log.info("收到提问：sessionId={} length={} 历史消息数={} version={}",
                sessionId, message.length(), history.size(), version);

        // 第 3 步：组装模型输入 = 历史 + 本轮提问。
        // 系统提示词由 agent 的 sysPrompt 提供，这里【不要】再塞 SYSTEM 消息，否则会重复
        List<Msg> input = new ArrayList<>(history.size() + 1);
        for (ChatMessage record : history) {
            // 按角色还原成 SDK 的消息对象。role 取值与 MsgRole 同名，判断很直接
            input.add(ChatMessageRepository.ROLE_USER.equals(record.getRole())
                    ? new UserMessage(record.getContent())
                    : new AssistantMessage(record.getContent()));
        }
        // 本轮提问放最后一条——它必须排在所有历史之后，模型才知道「现在要回答什么」
        input.add(new UserMessage(message));

        // 告诉 SDK 本次调用属于哪个会话（选哪份对话记录）。sessionId 不会发给大模型（见方法注释）
        RuntimeContext context = RuntimeContext.builder().sessionId(sessionId).build();

        String reply;
        try {
            // 第 4 步：调模型。注意这里【不在事务里】——一次调用几秒到几十秒，
            // 把事务开在模型调用上会长时间占用数据库连接，连接池很快被打满
            Msg replyMsg = agent.call(input, context).block();

            // 防御性判空：block() 拿到 null 说明 SDK 没给出任何消息（端点异常等）
            if (replyMsg == null) {
                log.warn("模型返回空响应：sessionId={} 可能端点异常", sessionId);
                throw new IllegalStateException("模型未返回有效响应");
            }

            // Msg 里装的是结构化内容块（文本 / 工具调用 / 图片等），getTextContent() 取出纯文本
            reply = replyMsg.getTextContent();

            // 内容为空同样按失败处理：返回 {"reply":null} 会让前端显示空白气泡，
            // 调用方看不出是「模型没说话」还是「前端渲染坏了」
            if (reply == null || reply.isBlank()) {
                log.warn("模型返回空内容：sessionId={} 可能输出 token 预算过小", sessionId);
                throw new IllegalStateException("模型未返回有效内容");
            }

            // 打印 token 用量：历史越长 inputTokens 越大——这是「为什么需要上下文压缩」的直观证据
            ChatUsage usage = replyMsg.getChatUsage();
            if (usage != null) {
                log.info("token 用量：sessionId={} input={} output={} total={} 历史消息数={}",
                        sessionId, usage.getInputTokens(), usage.getOutputTokens(),
                        usage.getTotalTokens(), history.size());
            }
        } finally {
            // 释放该会话在 Agent 内部的对话记录槽位。
            // 放 finally 而不是成功路径末尾：call 中途失败（超时/密钥错误）时消息可能已写进记录，
            // 不清掉会残留在进程里，干扰下一次同会话的调用。
            // 【关键】历史以数据库为唯一权威来源，Agent 内部这份只是本轮的临时副本，必须清掉
            agent.clearStateCache(null, sessionId);
        }

        // 第 5 步：提交本轮。模型成功后才写库，失败则一条都不写（失败不留痕）。
        // 内部是一个短事务：CAS 抢提交权 → 写一问一答 → 更新首句标题。
        // 若期间有别的请求先提交过，这里抛 SessionConflictException（409），本轮整体放弃
        chatMessageService.appendRound(sessionId, version, message, reply);

        log.info("生成回答：sessionId={} length={}", sessionId, reply.length());
        return reply;
    }
}

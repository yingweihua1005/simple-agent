package com.wanshifu.simpleagent.config;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.transport.ProxyConfig;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Agent 装配类。
 *
 * <p><b>这是唯一需要精读的类</b>。整个 Agent 部分的全部复杂度就是这里两个 Bean：
 * 一个模型（{@link #chatModel}）+ 一个智能体（{@link #agent}，单例复用）。
 *
 * <p><b>为什么用 ReActAgent 而不是 HarnessAgent</b>（最重要的选型判断）：
 * <ul>
 *   <li>{@code HarnessAgent} 是面向完整应用场景的高层封装，它在 {@code build()} 内部会
 *       强制注入一堆默认能力：本地文件态 {@code JsonFileAgentStateStore}（落盘到
 *       {@code ~/.agentscope/state/}）、默认 toolkit、compaction 配置、workspace 目录。
 *       这意味着「会话状态被悄悄存到磁盘」，与「零记忆」的目标直接冲突。</li>
 *   <li>{@code ReActAgent} 在 {@code stateStore == null} 时状态<b>完全不落盘</b>
 *       （源码 {@code ReActAgent#saveStateToSession} 直接返回 {@code Mono.empty()}），
 *       每次 {@code call()} 都是全新上下文——这正是我们要的「无记忆」。</li>
 *   <li>结论：本工程用 {@code ReActAgent}。选型跟着「要什么能力」走，
 *       不是跟着「哪个封装更高级」走。</li>
 * </ul>
 *
 * @author simple-agent
 */
@Configuration
@EnableConfigurationProperties(ModelProperties.class)
public class AgentConfig {

    private static final Logger log = LoggerFactory.getLogger(AgentConfig.class);

    /**
     * 系统提示词：决定 Agent 的身份与回答风格。
     *
     * <p>刻意写得很短。同学可以改这一行观察行为变化——
     * 这是理解「提示词如何塑造 Agent 行为」最直接的实验。
     */
    private static final String SYSTEM_PROMPT = "你是一个简洁的助手，回答控制在三句话以内。";

    /** 模型端点配置（地址 / 密钥 / 超时 / 代理），来自 application.yml。 */
    private final ModelProperties properties;

    /**
     * 构造器注入配置。
     *
     * @param properties 模型端点配置
     */
    public AgentConfig(ModelProperties properties) {
        this.properties = properties;
    }

    /**
     * 启动前校验关键配置，缺失即启动失败（fail-fast）。
     *
     * <p><b>为什么必须 fail-fast</b>：如果缺密钥却让进程正常启动，问题会推迟到
     * 第一次用户请求时才暴露成 500，且日志里看不出根因。启动就失败能让同学
     * 立刻看到「缺哪个环境变量」，这比运行时模糊报错友好得多。
     *
     * <p>注意：这里<b>不</b>打印密钥本身，只打印变量名。
     */
    @PostConstruct
    public void validate() {
        // 逐项校验并给出「缺哪个环境变量」这种可操作的错误信息，而不是等运行时 NPE
        if (isBlank(properties.getApiKey())) {
            throw new IllegalStateException(
                    "缺少模型密钥：请设置环境变量 AGENT_MODEL_API_KEY 后重启");
        }
        if (isBlank(properties.getBaseUrl())) {
            throw new IllegalStateException(
                    "缺少模型地址：请设置环境变量 AGENT_MODEL_BASE_URL 后重启");
        }
        if (isBlank(properties.getModelId())) {
            throw new IllegalStateException(
                    "缺少模型标识：请设置环境变量 AGENT_MODEL_ID 后重启");
        }
        log.info("模型配置校验通过：modelId={} baseUrl={} proxy={}",
                properties.getModelId(),
                properties.getBaseUrl(),
                isBlank(properties.getProxyHost()) ? "无（直连）" : properties.getProxyHost() + ":" + properties.getProxyPort());
    }

    /**
     * 构建 OpenAI 兼容模型。
     *
     * <p><b>关键点</b>：AgentScope 的模型是一个普通对象，Agent 只依赖 {@link Model} 接口，
     * 换模型供应商只需换这一个 Bean 的实现，Agent 装配代码一行不用改。
     *
     * @return 模型实例
     */
    @Bean
    public Model chatModel() {
        OpenAIChatModel.Builder builder = OpenAIChatModel.builder()
                .modelName(properties.getModelId())
                .apiKey(properties.getApiKey())
                // 去掉末尾斜杠，避免拼出 //chat/completions 这种非法路径
                .baseUrl(properties.getBaseUrl().replaceAll("/+$", ""))
                // 用非流式：一次拿到完整回答，最容易理解
                .stream(false)
                .generateOptions(GenerateOptions.builder()
                        // 必须用 maxCompletionTokens（映射为 OpenAI 的 max_completion_tokens）。
                        // 用 maxTokens 会发出 max_tokens 参数，reasoning 型模型直接返回
                        // 400 "Unsupported parameter"，表现为「模型不回答」——这个坑很难查。
                        .maxCompletionTokens(properties.getMaxCompletionTokens())
                        // reasoning 模型在 chat/completions 上默认带 reasoning_effort，
                        // 组合 function tools 会被 API 400 拒绝。现在没有工具，但显式置 none：
                        // 实测 DeepSeek 下 none 是合法值，真正关闭思考（响应无 reasoning_content、
                        // 不耗 reasoning token），是省 token 的档位。
                        .reasoningEffort(isBlank(properties.getReasoningEffort())
                                ? null : properties.getReasoningEffort())
                        // 超时与重试交给 SDK 原生管线，而不是自己写 sleep 重试
                        .executionConfig(ExecutionConfig.builder()
                                .timeout(Duration.ofMillis(properties.getTimeoutMs()))
                                // maxAttempts 含首次尝试，所以是「重试 N 次 = N+1 次尝试」
                                .maxAttempts(properties.getMaxRetries() + 1)
                                .initialBackoff(Duration.ofSeconds(1))
                                .maxBackoff(Duration.ofSeconds(8))
                                // SDK 内置谓词：429 / 5xx / 超时 / IO 可重试，其余 4xx 不重试
                                .retryOn(ExecutionConfig.RETRYABLE_ERRORS)
                                .build())
                        .build());

        // 仅当配置了代理主机时才挂代理。留空即直连，不用改代码
        if (!isBlank(properties.getProxyHost()) && properties.getProxyPort() != null) {
            builder.proxy(ProxyConfig.http(properties.getProxyHost(), properties.getProxyPort()));
        }
        return builder.build();
    }

    /**
     * 构建全局唯一的智能体实例（单例 Bean，应用启动时创建一次、全程复用）。
     *
     * <p><b>为什么单例是成熟写法</b>：官方文档明确「ReActAgent 在调用之间是无状态的——
     * 同一个 agent 实例可以同时服务多个用户和会话」。对话记录存在实例内部的
     * {@code ConcurrentHashMap}（stateCache）里，按 (userId, sessionId) 分槽位，
     * 每次 call 由 {@code RuntimeContext} 决定用哪份；同一会话的并发调用自动串行化，
     * 不同会话并行。常驻 Web 服务就该这样建一个、全程复用——不需要每请求 build 新实例。
     *
     * <p><b>请仔细看这里只配置了什么</b>：name、sysPrompt、model、maxIters。四个参数，没有了。
     * 没配的东西都是「现在不需要的能力」：
     * <ul>
     *   <li>没配 {@code stateStore} → 会话状态<b>不落盘</b>。</li>
     *   <li>没配 {@code toolkit} → 空工具箱，模型无法调用任何工具，只能靠自身参数回答</li>
     *   <li>没配 {@code hook / middleware} → 没有输入守卫、没有长期记忆召回、没有压缩</li>
     *   <li>没配 {@code fallbackModel} → 主模型失败就是失败，直接报错给调用方</li>
     * </ul>
     *
     * <p><b>零记忆的配套动作在 ChatService</b>：每次回答完调
     * {@code clearContext(null, sessionId)} 清空该会话的模型可见上下文。不配 stateStore
     * 只是不落盘，进程内那份上下文还在——清掉它才算真正零记忆。
     *
     * <p><b>maxIters 的含义</b>：ReAct 循环的最大迭代次数。现在没有工具，模型一轮就答完，
     * 用不到这个上限；但它必须存在——没有上限的话，一旦模型行为异常（反复要求调工具），
     * 循环会一直跑直到打爆 token 额度。
     *
     * @param chatModel 上面的模型 Bean
     * @return 全局唯一的智能体实例
     */
    @Bean
    public ReActAgent agent(Model chatModel) {
        ReActAgent agent = ReActAgent.builder()
                .name("simple-agent")
                .sysPrompt(SYSTEM_PROMPT)
                .model(chatModel)
                // 保守值：限制 ReAct 循环上限，防止模型异常时无限循环打爆 token
                .maxIters(10)
                .build();
        log.info("Agent 装配完成：name=simple-agent stateStore=无 toolkit=空 maxIters=10（单例复用）");
        return agent;
    }

    /**
     * 判断字符串是否为空白。
     *
     * @param value 待判断的字符串
     * @return true 表示 null 或只含空白字符
     */
    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

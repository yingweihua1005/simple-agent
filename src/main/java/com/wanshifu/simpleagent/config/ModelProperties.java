package com.wanshifu.simpleagent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 模型端点配置（绑定 application.yml 的 {@code simple-agent.model.*}）。
 *
 * <p><b>为什么单独一个配置类</b>：模型端点地址、密钥、超时都属于「环境相关」的事实，
 * 不能硬编码在代码里——换环境只改配置或环境变量，不改代码、不重新编译。
 *
 * <p><b>密钥安全约定</b>：{@code apiKey} 来自环境变量 {@code AGENT_MODEL_API_KEY}，
 * 配置文件里只留占位符、不写默认值。本类故意<b>不</b>加 Lombok 的 {@code @ToString}，
 * 也不实现 {@code toString()}，避免日志打印对象时把密钥带出去。
 *
 * @author simple-agent
 */
@ConfigurationProperties(prefix = "simple-agent.model")
public class ModelProperties {

    /** 模型服务基地址，形如 {@code https://api.deepseek.com}，末尾斜杠会被去掉。 */
    private String baseUrl;

    /** 模型标识，例如 {@code deepseek-flash}。必须是 API 可调用的 id，不是产品展示名。 */
    private String modelId;

    /** API 密钥。必须由环境变量提供，缺失时启动即失败（fail-fast）。 */
    private String apiKey;

    /** HTTP 代理主机；留空表示直连。 */
    private String proxyHost;

    /** HTTP 代理端口；仅当 proxyHost 非空时生效。 */
    private Integer proxyPort;

    /** 单次模型调用超时（毫秒）。必须有界，避免线程被无限期占用。 */
    private long timeoutMs = 45000;

    /** 重试次数（不含首次）。仅对 429 / 5xx / 网络错误重试，4xx 不重试。 */
    private int maxRetries = 2;

    /** 单次回答的输出 token 上限。必须显式设置且不能无界，否则可能打爆额度。 */
    private int maxCompletionTokens = 2048;

    /** reasoning 模型的推理强度；留空表示不发送该参数。 */
    private String reasoningEffort;

    /**
     * 获取模型服务基地址。
     *
     * @return 基地址，例如 {@code https://api.deepseek.com}
     */
    public String getBaseUrl() {
        return baseUrl;
    }

    /**
     * 设置模型服务基地址。
     *
     * @param baseUrl 基地址
     */
    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    /**
     * 获取模型标识。
     *
     * @return 模型名
     */
    public String getModelId() {
        return modelId;
    }

    /**
     * 设置模型标识。
     *
     * @param modelId 模型名
     */
    public void setModelId(String modelId) {
        this.modelId = modelId;
    }

    /**
     * 获取 API 密钥。
     *
     * @return 密钥字符串
     */
    public String getApiKey() {
        return apiKey;
    }

    /**
     * 设置 API 密钥。
     *
     * @param apiKey 密钥字符串
     */
    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    /**
     * 获取代理主机。
     *
     * @return 代理主机；未配置时为 null
     */
    public String getProxyHost() {
        return proxyHost;
    }

    /**
     * 设置代理主机。
     *
     * @param proxyHost 代理主机；留空表示直连
     */
    public void setProxyHost(String proxyHost) {
        this.proxyHost = proxyHost;
    }

    /**
     * 获取代理端口。
     *
     * @return 代理端口；未配置时为 null
     */
    public Integer getProxyPort() {
        return proxyPort;
    }

    /**
     * 设置代理端口。
     *
     * @param proxyPort 代理端口
     */
    public void setProxyPort(Integer proxyPort) {
        this.proxyPort = proxyPort;
    }

    /**
     * 获取单次调用超时。
     *
     * @return 超时毫秒数
     */
    public long getTimeoutMs() {
        return timeoutMs;
    }

    /**
     * 设置单次调用超时。
     *
     * @param timeoutMs 超时毫秒数
     */
    public void setTimeoutMs(long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    /**
     * 获取重试次数。
     *
     * @return 重试次数（不含首次尝试）
     */
    public int getMaxRetries() {
        return maxRetries;
    }

    /**
     * 设置重试次数。
     *
     * @param maxRetries 重试次数（不含首次尝试）
     */
    public void setMaxRetries(int maxRetries) {
        this.maxRetries = maxRetries;
    }

    /**
     * 获取输出 token 上限。
     *
     * @return 最大生成 token 数
     */
    public int getMaxCompletionTokens() {
        return maxCompletionTokens;
    }

    /**
     * 设置输出 token 上限。
     *
     * @param maxCompletionTokens 最大生成 token 数
     */
    public void setMaxCompletionTokens(int maxCompletionTokens) {
        this.maxCompletionTokens = maxCompletionTokens;
    }

    /**
     * 获取 reasoning 强度。
     *
     * @return 推理强度；未配置时为 null
     */
    public String getReasoningEffort() {
        return reasoningEffort;
    }

    /**
     * 设置 reasoning 强度。
     *
     * @param reasoningEffort 推理强度；留空表示不发送该参数
     */
    public void setReasoningEffort(String reasoningEffort) {
        this.reasoningEffort = reasoningEffort;
    }
}

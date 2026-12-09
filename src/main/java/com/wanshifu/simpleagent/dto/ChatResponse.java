package com.wanshifu.simpleagent.dto;

/**
 * 问答响应体：只包一层模型回答文本。
 *
 * <p>为什么单独建一个类而不是直接返回 {@code String}：接口返回结构一旦定下来，
 * 前端就按字段名解析。直接返回裸字符串的话，JSON 是 {@code "你好"} 这种没有字段名的结构，
 * 想加任何东西都得改前端。
 *
 * @author simple-agent
 */
public class ChatResponse {

    /** 模型生成的回答文本。 */
    private final String reply;

    /**
     * 构造响应体。
     *
     * @param reply 模型生成的回答文本
     */
    public ChatResponse(String reply) {
        this.reply = reply;
    }

    /**
     * 获取回答文本。
     *
     * @return 回答文本
     */
    public String getReply() {
        return reply;
    }
}

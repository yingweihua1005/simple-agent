package com.wanshifu.simpleagent.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 问答请求体。
 *
 * <p><b>sessionId 由服务端签发</b>：前端先调 {@code POST /api/sessions} 拿到服务端签发的
 * sessionId，同一会话窗口的多次提问<b>带上同一个值</b>。
 *
 * <p><b>为什么不让前端自己生成</b>：客户端传上来的任何标识都不可信——它可以伪造任意 id，
 * 也可以拿别人的 id 来提问。只有服务端签发并落库，才能在提问时校验「这个 id 是不是我签发过的」。
 * 详见 {@code ChatService#chat} 的归属校验。
 *
 * @author simple-agent
 */
public class ChatRequest {

    /** 会话标识，必填。同一个会话窗口的多次请求传同一个值。 */
    @NotBlank(message = "sessionId 不能为空")
    @Size(max = 64, message = "sessionId 长度不能超过 64 字符")
    private String sessionId;

    /** 用户提问内容。必填，且限长，防止超长输入打爆模型额度。 */
    @NotBlank(message = "message 不能为空")
    @Size(max = 4000, message = "message 长度不能超过 4000 字符")
    private String message;

    /**
     * 获取会话标识。
     *
     * @return 会话标识
     */
    public String getSessionId() {
        return sessionId;
    }

    /**
     * 设置会话标识。
     *
     * @param sessionId 会话标识
     */
    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    /**
     * 获取用户提问内容。
     *
     * @return 提问文本
     */
    public String getMessage() {
        return message;
    }

    /**
     * 设置用户提问内容。
     *
     * @param message 提问文本
     */
    public void setMessage(String message) {
        this.message = message;
    }
}

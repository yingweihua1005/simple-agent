package com.wanshifu.simpleagent.controller;

import com.wanshifu.simpleagent.dto.ChatRequest;
import com.wanshifu.simpleagent.dto.ChatResponse;
import com.wanshifu.simpleagent.service.ChatService;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 问答入口 · 只暴露一个端点。
 *
 * <p><b>为什么这么薄</b>：Controller 只做「HTTP 协议 ↔ Java 方法」的转换，
 * 不写任何业务逻辑。业务在 {@link ChatService}。这是分层的基本纪律——
 * 业务逻辑放 Controller 会让后续加能力时无处可放。
 *
 * @author simple-agent
 */
@RestController
@RequestMapping("/api")
public class ChatController {

    /** 问答服务。 */
    private final ChatService chatService;

    /**
     * 构造器注入服务。
     *
     * @param chatService 问答服务
     */
    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    /**
     * 发起一次问答。
     *
     * <p>也可以直接打开 {@code http://localhost:6080/} 用内置的测试页面提问。
     *
     * <p>curl 示例（sessionId 必须先调 {@code POST /api/sessions} 拿到，不能自己编）：
     * <pre>{@code
     * SID=$(curl -s -X POST http://localhost:6080/api/sessions | python3 -c "import sys,json;print(json.load(sys.stdin)['sessionId'])")
     * curl -X POST http://localhost:6080/api/chat \
     *   -H 'Content-Type: application/json' \
     *   -d "{\"sessionId\":\"$SID\",\"message\":\"你好，请用一句话介绍自己\"}"
     * }</pre>
     *
     * @param request 问答请求体（sessionId 与 message 均必填）
     * @return 问答响应体，含模型回答文本
     */
    @PostMapping(value = "/chat", produces = MediaType.APPLICATION_JSON_VALUE)
    public ChatResponse chat(@Valid @RequestBody ChatRequest request) {
        // 直接透传给 Service，不在此处加工——保持链路一眼可读
        return new ChatResponse(chatService.chat(request.getMessage(), request.getSessionId()));
    }
}

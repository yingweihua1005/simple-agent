package com.wanshifu.simpleagent.controller;

import com.wanshifu.simpleagent.entity.ChatMessage;
import com.wanshifu.simpleagent.entity.SessionMeta;
import com.wanshifu.simpleagent.service.ChatMessageService;
import com.wanshifu.simpleagent.service.SessionService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话管理入口。
 *
 * <p>会话生命周期由服务端掌控：
 * <ul>
 *   <li>{@code POST /api/sessions} 新建会话，<b>服务端签发 sessionId</b> 并返回</li>
 *   <li>{@code GET /api/sessions} 列出所有会话（按创建时间倒序）</li>
 *   <li>{@code GET /api/sessions/{id}/messages} 读取该会话的历史消息（供前端回显）</li>
 *   <li>{@code DELETE /api/sessions/{id}} 删除会话（消息随外键级联删除）</li>
 * </ul>
 *
 * @author simple-agent
 */
@RestController
@RequestMapping("/api/sessions")
public class SessionController {

    /** 会话管理服务。 */
    private final SessionService sessionService;

    /** 消息服务：读历史消息。 */
    private final ChatMessageService chatMessageService;

    /**
     * 构造器注入。
     *
     * @param sessionService     会话管理服务
     * @param chatMessageService 消息服务
     */
    public SessionController(SessionService sessionService, ChatMessageService chatMessageService) {
        this.sessionService = sessionService;
        this.chatMessageService = chatMessageService;
    }

    /**
     * 新建会话。
     *
     * <p>sessionId 由服务端生成后返回，前端只负责保存并在后续提问时带上。
     *
     * @return 新建的会话元数据
     */
    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public SessionMeta create() {
        return sessionService.create();
    }

    /**
     * 列出所有会话。
     *
     * @return 会话元数据列表，最新的在前
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public List<SessionMeta> list() {
        return sessionService.list();
    }

    /**
     * 读取一个会话的历史消息（供前端回显）。
     *
     * <p>前端切换会话或刷新页面时调用：对话内容以服务端为准，前端不自己存一份。
     * 这样「历史真的落库了」这件事看得见——刷新页面，之前的对话还在。
     *
     * <p>归属校验在 Service 里做：伪造或已删除的 sessionId 返回 404，
     * 而不是「200 + 空列表」——后者会让调用方分不清「没有消息」和「会话不存在」。
     *
     * @param sessionId 会话标识
     * @return 消息列表，按对话顺序排列
     */
    @GetMapping(value = "/{sessionId}/messages", produces = MediaType.APPLICATION_JSON_VALUE)
    public List<ChatMessage> messages(@PathVariable String sessionId) {
        return chatMessageService.loadHistoryOfExistingSession(sessionId);
    }

    /**
     * 删除会话。
     *
     * @param sessionId 会话标识
     */
    @DeleteMapping("/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String sessionId) {
        sessionService.delete(sessionId);
    }
}

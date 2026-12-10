package com.wanshifu.simpleagent.controller;

import com.wanshifu.simpleagent.entity.SessionMeta;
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
 *   <li>{@code DELETE /api/sessions/{id}} 删除会话</li>
 * </ul>
 *
 * @author simple-agent
 */
@RestController
@RequestMapping("/api/sessions")
public class SessionController {

    /** 会话管理服务。 */
    private final SessionService sessionService;

    /**
     * 构造器注入。
     *
     * @param sessionService 会话管理服务
     */
    public SessionController(SessionService sessionService) {
        this.sessionService = sessionService;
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

package com.wanshifu.simpleagent.exception;

/**
 * 会话并发冲突异常：同一个 sessionId 有另一个请求在本轮期间先提交了。
 *
 * <p><b>什么时候抛</b>：提交一轮对话时用乐观锁比对版本号——
 * {@code UPDATE chat_session SET version = version + 1 WHERE session_id = ? AND version = ?}
 * 影响 0 行，说明「我读历史之后、提交之前」有别的请求先写进去了。
 * 这时本轮回答<b>不能落库</b>：它基于过期的历史，写进去会造成对话分叉。
 *
 * <p><b>为什么不让它继承 {@code NoSuchElementException}</b>：那是 404（资源不存在），
 * 本异常是 409（资源存在但状态冲突），语义完全不同，HTTP 状态码也不同。
 *
 * <p>由 {@code ApiExceptionHandler} 翻译成 HTTP 409。
 *
 * @author simple-agent
 */
public class SessionConflictException extends RuntimeException {

    /**
     * 构造冲突异常。
     *
     * @param sessionId 发生冲突的会话标识
     */
    public SessionConflictException(String sessionId) {
        super("会话正被另一次提问修改，请稍后重试：" + sessionId);
    }
}

package com.wanshifu.simpleagent.controller;

import com.wanshifu.simpleagent.exception.SessionConflictException;
import java.util.NoSuchElementException;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常处理：把业务异常翻译成正确的 HTTP 状态码。
 *
 * <p><b>为什么需要它</b>：不加的话，任何异常都会被 Spring 默认处理成 500。
 * 「会话不存在」是客户端传错了标识，应该返回 404；「message 为空」是请求本身不合法，
 * 应该返回 400——都返回 500 会让前端无法区分「我传错了」和「服务端挂了」。
 *
 * <p><b>handler 的匹配顺序</b>：Spring 优先选类型最精确的那个，所以下面几个方法各管一段，
 * 不会互相抢。{@code handleInternal} 兜住剩下的全部。
 *
 * @author simple-agent
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    /**
     * 处理请求体校验失败，返回 400。
     *
     * <p>触发场景：{@code ChatRequest} 上的 {@code @NotBlank} / {@code @Size} 没通过
     * （message 为空、sessionId 超长等）。这是客户端请求不合法，<b>不是服务端故障</b>。
     *
     * <p><b>为什么必须单独处理</b>：不加这个方法，{@code MethodArgumentNotValidException}
     * 会落到下面的 {@code handleInternal}，把「你 message 传空了」报成 500
     * 「服务内部错误」——调用方完全看不出自己传错了什么。
     *
     * <p>响应里带上具体哪个字段错了，便于调用方定位。
     *
     * @param e 校验异常
     * @return 400 响应，message 说明哪些字段不合法
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorBody> handleValidation(MethodArgumentNotValidException e) {
        // 把每个字段的错误拼成一句人话，例如「message 不能为空; sessionId 长度不能超过 64 字符」
        String detail = e.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .collect(Collectors.joining("; "));
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorBody(HttpStatus.BAD_REQUEST.value(), detail));
    }

    /**
     * 处理「资源不存在」类异常，返回 404。
     *
     * @param e 异常
     * @return 404 响应，body 为可读的错误说明
     */
    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<ErrorBody> handleNotFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorBody(HttpStatus.NOT_FOUND.value(), e.getMessage()));
    }

    /**
     * 处理会话并发冲突，返回 409。
     *
     * <p>触发场景：同一个 sessionId 的两个请求并发提交，只有先到的那个写成功，
     * 后到的因为版本号对不上而整轮放弃。它不是「服务端故障」，也不是「客户端传错」，
     * 而是<b>资源状态冲突</b>——调用方应当稍后重试。
     *
     * <p><b>为什么不能落到兜底的 500</b>：500 会被前端当成「服务挂了」，
     * 而 409 明确告诉调用方「是你这次提交跟别人撞了，重发即可」。
     *
     * @param e 并发冲突异常
     * @return 409 响应
     */
    @ExceptionHandler(SessionConflictException.class)
    public ResponseEntity<ErrorBody> handleConflict(SessionConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorBody(HttpStatus.CONFLICT.value(), e.getMessage()));
    }

    /**
     * 处理服务端内部错误，返回 500。
     *
     * <p>注意：日志里记完整堆栈便于排查，但<b>响应里只给一句「服务内部错误」</b>，
     * 不回传堆栈——避免把内部实现细节泄露给调用方。
     *
     * @param e 异常
     * @return 500 响应
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorBody> handleInternal(Exception e) {
        log.error("服务端异常：type={} message={}", e.getClass().getSimpleName(), e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ErrorBody(HttpStatus.INTERNAL_SERVER_ERROR.value(), "服务内部错误"));
    }

    /**
     * 错误响应体。
     *
     * @param status  HTTP 状态码
     * @param message 可展示给用户的错误说明
     */
    public record ErrorBody(int status, String message) {
    }
}

package com.wanshifu.simpleagent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 教学工程启动类。
 *
 * <p>本工程的目标不是做一个能用的系统，而是让没有 Agent 开发基础的同学
 * 用最小的装配量跑通「一次模型问答」，建立对 AgentScope 的第一个正确认知：
 * <b>Agent = 模型 + 系统提示词 + 一次 call() 调用</b>。
 *
 * <p>现在这个工程有什么、没有什么：
 * <ul>
 *   <li>无记忆：不保存任何会话状态，每次请求都是全新对话</li>
 *   <li>无工具：模型只能靠自身参数回答，不能查任何外部数据</li>
 *   <li>无流式：等模型完整生成后一次性返回</li>
 *   <li>单进程运行：会话状态放在进程内存里</li>
 * </ul>
 *
 * @author simple-agent
 */
@SpringBootApplication
public class SimpleAgentApplication {

    /**
     * 进程入口。
     *
     * @param args 命令行参数（透传给 Spring Boot，例如 --server.port=6080）
     */
    public static void main(String[] args) {
        SpringApplication.run(SimpleAgentApplication.class, args);
    }
}

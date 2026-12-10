# simple-agent · 裸问答（无记忆）

Agent 开发教学工程。**核心目标：跑通一次模型问答，并且彻底看懂它。**

配套一个会话管理（新建 / 列表 / 删除），让「不同会话」这件事看得见、摸得着。

> **关于这个分支（`zero-memory-demo`）**
>
> 这是给团队体验「没有记忆的默认 Agent」的版本：同一个会话里连问两句，
> 模型答不出上一句——这就是 Agent 的默认状态。代码是 S1 基线，不含任何记忆逻辑。
>
> 数据库里仍有一张 `chat_message` 表和 `chat_session.version` 列（来自 `V2__add_chat_message.sql`），
> 但**本分支的代码完全不读写它们**——表是空的、留着只为兼容已有的数据库，
> 不影响零记忆行为。团队直接连现有库即可运行，无需新建数据库。

---

| 文件 | 职责 | 建议读法 |
|---|---|---|
| `AgentConfig.java` | 装配一个模型 + 一个智能体 | **精读**。整个 Agent 部分只有两个 Bean |
| `ChatService.java` | 校验会话 → 单例 Agent 发起 call → 释放该会话记录 | **精读**。核心链路不到 20 行有效代码 |
| `SessionService.java` | 会话签发 / 列表 / 标题 / 删除 | 精读。理解 sessionId 为什么服务端签发 |
| `SessionRepository.java` | 会话表 SQL 读写 | 扫一眼，SQL 一眼看懂 |
| `ApiExceptionHandler.java` | 业务异常 → 正确 HTTP 状态码 | 扫一眼 |
| `ChatController.java` / `SessionController.java` | HTTP 入口 | 扫一眼，Controller 只是协议转换 |
| `db/migration/V1__init_session.sql` | 会话表结构 | 理解表设计时看 |
| `static/index.html` | 测试页面 | 直接用，不用读 |

**一句话总结 Agent 部分：Agent = 模型 + 系统提示词 + 一次 `call()`。**

## 二、现在没有什么

| 没有的能力 | 表现 |
|---|---|
| 会话记忆 | 同一个会话里连问两句，模型答不出上一句 |
| 工具调用 | 模型只能靠自身参数回答，不能查任何外部数据 |
| 上下文压缩 | 没有历史可压 |
| 流式输出 | 等模型完整生成后一次性返回 |
| 多实例语义 | 单进程运行，会话状态放在进程内存里 |

## 三、三个关键设计判断（务必理解）

### 3.1 sessionId 必须由服务端签发

- 客户端传上来的任何标识都**不可信**：它可以伪造任意 id、也可以拿别人的 id 来提问。
- 只有服务端签发并落库，才能在提问时校验「这个 id 是不是我签发过的」。
  伪造的、已删除的 sessionId 一律返回 404 拒绝。

真实系统里标识都由服务端签发，这不是可选项。

### 3.2 会话数据落 MySQL，不是 Redis、不是 JVM 内存

| 存储 | 结论 | 原因 |
|---|---|---|
| **MySQL** | ✅ 权威数据源 | 会话是业务实体：要归属校验、要审计、要长期留存。有事务、有唯一约束 |
| Redis | ❌ 只能当缓存 | TTL 到期即消失、重启可能丢数据、无事务约束 |
| JVM 内存 | ❌ 绝对不行 | 多实例下 Pod A 建的会话切到 Pod B 就查不到 |

表设计上 `session_id` 建唯一键——它是幂等与归属校验的硬约束，同一个 id 不可能存在两行。

### 3.3 「不传历史」不等于「无记忆」（最大的坑）

1. 我们在 `ChatService.chat()` 里只把当前这一句交给 Agent，不传历史——这只是第一步。
2. **但 AgentScope 的 `ReActAgent` 内部会按 sessionId 存一份对话记录** `stateCache`
   （一个 `ConcurrentHashMap`，键是 sessionId）。
   每次 `call()` 都会找到 sessionId 对应的那份记录，把本轮对话**累加**进去。
   不配 stateStore 只是「不落盘」，**不等于「不记忆」**——记录还在 JVM 内存里。
3. 更隐蔽的是：`sessionId` 不传时，SDK 会用 `defaultSessionId`，它的默认值就是 **agent 的 name**。
   所以同一个 agent 实例上的所有调用默认共用同一份记录。

> **`RuntimeContext` 不会把 sessionId 传给大模型**。实测 SDK 的 `model` 包从不读取 sessionId，
> 模型请求体里只有 model / messages / token 上限等参数。它只是 Java 进程内部
> 「这次调用用哪份对话记录」的钥匙。

**所以 `ChatService` 在每次回答完成后（finally 里），调用 SDK 官方的 `agent.clearContext(null, sessionId)`
显式清空该会话的对话上下文**，让下一次同 sessionId 的调用从空白状态开始。

> **为什么用 `clearContext` 而不是 `clearStateCache`**：两者都能清，但语义不同。
> `clearStateCache` 的 Javadoc 写明它「只释放进程内缓存，**不删除 stateStore 里的状态**，
> 后续 call 会从 store 重新加载」——现在没配 stateStore 所以有效，一旦将来配上就会**静默失效**。
> `clearContext` 清的是「模型可见的对话上下文」，会重新加载持久化状态、清空、再立即持久化，
> 配不配 stateStore 都正确；同时保留 session 身份、权限配置、工具状态。

#### 为什么 Agent 是单例，而不是每次请求 build 一个

官方文档明确：**「ReActAgent 在调用之间是无状态的——同一个 agent 实例可以同时服务多个
用户和会话」**。对话记录存在实例内部的 `ConcurrentHashMap` 里，按 (userId, sessionId) 分槽位，
每次 `call()` 由 `RuntimeContext` 决定用哪份；同一会话的并发调用 SDK 自动串行化，不同会话并行。
常驻 Web 服务的标准形态就是**应用启动时建一个实例、全程复用**（`AgentConfig#agent` 单例 Bean）。
「每请求 build 新实例」是官方给短命/临时场景的另一种生命周期，不是 Web 服务的常规写法。

> **动手实验**：把 `ChatService` finally 里的 `clearContext` 那行注释掉，重启后在**同一个会话**里
> 先问「我叫小明，请记住」再问「我叫什么名字」，你会看到模型答得出「小明」——说明上下文确实被 SDK
> 存在了进程里，平时只是被我们清掉了。

## 四、怎么跑

### 4.1 准备环境
mvn -o -s tools/maven-settings.xml spring-boot:run
```

启动成功会看到 Flyway 建表、模型校验、Agent 装配三行日志。
**缺模型密钥 / 地址 / 标识时进程直接启动失败**（fail-fast），而不是等到第一次请求才报 500。
这三项在 `application.yml` 里都没有默认值——留着供应商默认值的话，漏设环境变量会
静默连到错误的供应商，然后返回 400，报错与「变量没设」毫无关联，极难排查。

### 4.3 用测试页面提问（推荐）

浏览器打开 **http://localhost:6080/** ：

- 左侧「新建会话」→ 服务端签发 sessionId 并出现在列表里
- 列表每项显示标题 + sessionId 前缀，**能直观看出不同会话用不同 id**
- 点「×」删除会话；切换会话时对话区跟着换
- 首句提问自动成为会话标题

**关键观察**：在同一个会话里连续问「我叫小明」→「我叫什么」，模型答不出来。

### 4.4 用 curl 验收（逐条真跑）

curl -X POST http://localhost:6080/api/sessions
# 期望：{"sessionId":"a10131fe-…","title":"新会话","createdAt":"2026-12-09T20:36:27"}

# ② 会话列表
curl http://localhost:6080/api/sessions

# ③ 把下面 SID 换成 ① 返回的 sessionId，验证零记忆
SID='<①返回的sessionId>'
curl -X POST http://localhost:6080/api/chat \
  -H 'Content-Type: application/json' \
curl -X POST http://localhost:6080/api/chat \
  -H 'Content-Type: application/json' \
  -d "{\"sessionId\":\"$SID\",\"message\":\"我叫什么名字？\"}"
# 期望：模型答不出「小明」

# ④ 归属校验：伪造 sessionId 必须被拒
curl -i -X POST http://localhost:6080/api/chat \
  -H 'Content-Type: application/json' \
  -d '{"sessionId":"forged-id-12345","message":"你好"}'
# 期望：HTTP 404 {"status":404,"message":"会话不存在：forged-id-12345"}

# ⑤ 标题已更新为首句
curl http://localhost:6080/api/sessions
# 期望：该会话 title 变成「我叫小明，请记住」

# ⑥ 删除会话
curl -o /dev/null -w "%{http_code}\n" -X DELETE "http://localhost:6080/api/sessions/$SID"
# 期望：204；之后再用该 id 提问返回 404

# ⑦ 参数校验
curl -i -X POST http://localhost:6080/api/chat \
# 期望：HTTP 400
```

## 五、建议动手做的三个实验

光看懂不够，改坏它才叫掌握：

1. **改系统提示词**：把 `AgentConfig.SYSTEM_PROMPT` 改成「你只能用英文回答」，重启验证行为变化。
   → 理解提示词如何塑造 Agent 行为。
2. **注释掉 clearContext**：按 §3.3 的说明注释掉 finally 里那行，重启后在同一个会话里连问两句，
   验证模型开始记住上一句。→ 亲眼看到 SDK 进程内的对话上下文在起作用。
3. **把归属校验去掉**：把 `ChatService` 开头那段 `sessionService.exists(...)` 判断注释掉，
   验证伪造的 sessionId 也能提问。→ 理解为什么服务端签发 + 校验缺一不可。

---

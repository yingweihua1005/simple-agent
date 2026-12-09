# simple-agent · 短期记忆（历史落库）

Agent 开发教学工程。**核心目标：跑通一次带记忆的模型问答，并且彻底看懂它。**

配套一个会话管理（新建 / 列表 / 历史回显 / 删除），让「不同会话」「历史存在哪」这些事看得见、摸得着。

---

## 一、这个工程做了什么

| 文件 | 职责 | 建议读法 |
|---|---|---|
| `AgentConfig.java` | 装配一个模型 + 一个智能体 | **精读**。整个 Agent 部分只有两个 Bean |
| `ChatService.java` | 取版本号 → 读历史 → 组装 → 调 Agent → 提交本轮 | **精读**。五步链路，核心就在这一个方法 |
| `ChatMessageService.java` | 读历史 + 提交一轮对话（事务 + 乐观锁） | **精读**。并发正确性全在这里 |
| `SessionService.java` | 会话签发 / 列表 / 标题 / 删除 / 版本号 CAS | 精读。理解 sessionId 为什么服务端签发 |
| `SessionRepository.java` / `ChatMessageRepository.java` | 会话表、消息表 SQL 读写 | 扫一眼，SQL 一眼看懂 |
| `ApiExceptionHandler.java` | 业务异常 → 正确 HTTP 状态码（400 / 404 / 409 / 500） | 扫一眼 |
| `ChatController.java` / `SessionController.java` | HTTP 入口 | 扫一眼，Controller 只是协议转换 |
| `db/migration/V1__init_session.sql` | 会话表结构 | 理解表设计时看 |
| `db/migration/V2__add_chat_message.sql` | 消息表 + 会话版本号列 | **精读**。每一行 DDL 都有理由 |
| `static/index.html` | 测试页面 | 直接用，不用读 |

**一句话总结 Agent 部分：Agent = 模型 + 系统提示词 + 一次 `call()`；记忆 = 我们自己攒的历史 + 每次重发。**

## 二、现在没有什么

| 没有的能力 | 表现 |
|---|---|
| 上下文压缩 | 历史完整重发，会话越长 inputTokens 越大；涨到超出模型上下文窗口就会失败 |
| 工具调用 | 模型只能靠自身参数回答，不能查任何外部数据 |
| 流式输出 | 等模型完整生成后一次性返回 |
| 跨会话记忆 | 换一个会话，模型就不认识你了（每个会话的历史互相独立） |
| 请求级幂等 | 同一句话发两次就是两轮对话 |

## 三、关键设计判断（务必理解）

### 3.1 sessionId 必须由服务端签发

前端新建会话时调 `POST /api/sessions`，**服务端生成 sessionId 并落库**后返回。前端只负责保存、
后续提问带上它。**不是**前端自己随机生成一个字符串塞给服务端——原因：

- 客户端传上来的任何标识都**不可信**：它可以伪造任意 id、也可以拿别人的 id 来提问。
- 只有服务端签发并落库，才能在提问时校验「这个 id 是不是我签发过的」。
  伪造的、已删除的 sessionId 一律返回 404 拒绝。
- **有记忆之后这条更重要**：历史是按 sessionId 读的，不校验就等于把别人的对话历史敞开。

真实系统里标识都由服务端签发，这不是可选项。

### 3.2 会话与消息都落 MySQL，不是 Redis、不是 JVM 内存

| 存储 | 结论 | 原因 |
|---|---|---|
| **MySQL** | ✅ 权威数据源 | 会话与消息是业务实体：要归属校验、要审计、要长期留存。有事务、有唯一约束 |
| Redis | ❌ 只能当缓存 | TTL 到期即消失、重启可能丢数据、无事务约束 |
| JVM 内存 | ❌ 绝对不行 | 多实例下 Pod A 说的话切到 Pod B 就看不到 |

表设计上 `chat_session.session_id` 建唯一键——它是幂等与归属校验的硬约束。
`chat_message.session_id` 建外键 `ON DELETE CASCADE`：删除会话时消息自动清掉，不留孤儿行。

### 3.3 记忆 = 每次把整段历史重发给模型（最重要）

**模型本身是无状态的**，它不记得上一次你问过什么。所谓「记忆」，就是：

```
读出该会话的全部历史消息  →  加上本轮提问  →  一起交给模型  →  把这一问一答写回历史
```

记忆不在模型里，也不在框架里，**在 `chat_message` 表里**。

看 `ChatService.chat()` 的五步：

1. `sessionService.currentVersion(sessionId)`：归属校验 + 取版本号（一次查询）
2. `chatMessageService.loadHistory(sessionId)`：读该会话全部历史
3. 组装 `List<Msg>`：历史逐条还原成 `UserMessage` / `AssistantMessage`，本轮提问放最后一条
4. `agent.call(msgs, context)`：调模型
5. `chatMessageService.appendRound(...)`：把这一问一答写回历史

**系统提示词不要重复塞进 messages**：它已经由 `agent` 的 `sysPrompt` 提供，
再塞一条 SYSTEM 消息等于让模型看到两份同样的设定。

**token 会随轮次线性增长**——日志里每次都打印用量，一眼可见：

```
token 用量：input=22 output=7  total=29  历史消息数=0
token 用量：input=40 output=2  total=42  历史消息数=2
```

这就是「为什么必须有上下文压缩」的直观证据。

### 3.4 单例 Agent + `clearStateCache`：防止历史重复

官方文档明确：**「ReActAgent 在调用之间是无状态的——同一个 agent 实例可以同时服务多个
用户和会话」**。对话记录存在实例内部的 `ConcurrentHashMap`（`stateCache`）里，按 (userId, sessionId) 分槽位，
每次 `call()` 由 `RuntimeContext` 决定用哪份；同一会话的并发调用 SDK 自动串行化，不同会话并行。
常驻 Web 服务的标准形态就是**应用启动时建一个实例、全程复用**（`AgentConfig#agent` 单例 Bean）。

**但这带来一个必须处理的坑**：单例 Agent 会把本次传入的消息**累加**进它自己的 `stateCache`。
而我们下一次又会把数据库里的**全量历史**重新传一遍——
不清掉的话，同一段对话会在上下文里出现两次，token 白白翻倍，模型也会被重复内容干扰。

所以 `ChatService` 在 `finally` 里调 `agent.clearStateCache(null, sessionId)`，
它的职责从「实现零记忆」变成了**「防止历史重复」**：

> **历史只有一个权威来源，就是数据库。** Agent 内部那份只是本轮的临时副本，用完必须清掉。

放 `finally` 而不是成功路径末尾：`call()` 中途失败（超时 / 密钥错误）时消息可能已写进记录，
不清掉会残留在进程里，干扰下一次同会话的调用。

> **`RuntimeContext` 不会把 sessionId 传给大模型**。实测 SDK 的 `model` 包从不读取 sessionId，
> 模型请求体里只有 model / messages / token 上限等参数。它只是 Java 进程内部
> 「这次调用用哪份对话记录」的钥匙。

### 3.5 并发：乐观锁版本号

同一会话的两个请求可能并发（用户手快连点；或多实例把同一会话打到两个 Pod）。

**做法**：读历史时记下 `chat_session.version`，提交时用一条原子 SQL 比对并递增：

```sql
UPDATE chat_session SET version = version + 1 WHERE session_id = ? AND version = ?
```

影响 0 行 = 期间有别的请求先提交了 → 抛 `SessionConflictException` → **HTTP 409**，本轮一条消息都不写。

| 保证 | 靠什么 |
|---|---|
| 不丢消息、不分叉 | 只有版本号匹配的那次提交能写 |
| 不乱序 | 冲突方整事务回滚；同一事务内先写 USER 再写 ASSISTANT，自增 id 定序 |
| 跨实例可见 | 历史与版本号都在 MySQL，无任何进程内状态 |

**事务边界（关键）**：模型调用**必须在事务外**——一次调用几秒到几十秒，
把事务开在模型调用上会长时间占用数据库连接，连接池很快被打满。
事务只包住「CAS + 两条 INSERT + 标题更新」，是毫秒级短事务。

**已知代价**：被 409 拒绝的那个请求**已经白调了一次模型**。
更省的方案是「调用前先占位」（租约列 + 超时清理），但要新增状态、处理进程崩溃后的悬挂占用。
本工程选择正确性优先，接受这个浪费。

**失败不留痕**：模型调用失败时，一条消息都不写库——历史里只会出现「有问有答」的完整轮次。

## 四、怎么跑

### 4.1 准备环境

**① 建库**（表由 Flyway 启动时自动创建，库本身要先建好）：

```bash
mysql -h 127.0.0.1 -u root -proot -e \
  "CREATE DATABASE IF NOT EXISTS simple_agent DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
```

**② 配置环境变量**：

```bash
cp .env.example .env      # 然后编辑 .env 填入真实密钥
```

`.env` 含密钥、已被 `.gitignore` 排除，禁止入库；`.env.example` 是可入库的模板。

> **注意**：`.env` 里每个值都用单引号包起来。JDBC URL 含 `&` 符号，不加引号会被 shell
> 当成后台执行符，`source` 时直接报 parse error。

**③ 当前模型配置**（OpenAI 兼容协议，换供应商只改这三个变量，代码一行不动）：

| 变量 | 值 |
|---|---|
| `AGENT_MODEL_BASE_URL` | `https://api.deepseek.com` |
| `AGENT_MODEL_ID` | `deepseek-flash` |
| `AGENT_MODEL_API_KEY` | 你的密钥 |

**两个实测踩出来的坑**：

1. **model id ≠ 展示名**。`GET https://api.deepseek.com/models` 返回的 `data[].name`
   是「DeepSeek-V4.1-Flash」，但可调用的 id 是 **`deepseek-flash`**。传
   `deepseek-v4.1-flash` 会被 400 拒绝：
   `The supported API model names are deepseek-flash, deepseek-v4-pro`。
   拿不准模型 id 时，先调一次 `/models` 看 `data[].id`，别照着文档里的产品名填。
2. **代理留空即可**。DeepSeek 端点境内直连实测 0.2s 可达，不需要走 `127.0.0.1:7890`；
   换回需要代理的供应商时再填 `AGENT_MODEL_PROXY_HOST` / `_PORT`。

### 4.2 启动

```bash
export JAVA_HOME=/Users/yingweihua/Library/Java/JavaVirtualMachines/azul-21.0.9/Contents/Home

# 加载 .env 到当前 shell
set -a && source .env && set +a

# 全局 settings 指向不可达的公司 nexus 时，带上项目内的兜底 settings
mvn -o -s tools/maven-settings.xml spring-boot:run
```

启动成功会看到 Flyway 迁移、模型校验、Agent 装配三行日志。
**缺模型密钥 / 地址 / 标识时进程直接启动失败**（fail-fast），而不是等到第一次请求才报 500。
这三项在 `application.yml` 里都没有默认值——留着供应商默认值的话，漏设环境变量会
静默连到错误的供应商，然后返回 400，报错与「变量没设」毫无关联，极难排查。

> **Flyway 铁律**：已应用过的迁移脚本**一个字节都不能改**（连注释也算，校验和覆盖整个文件），
> 改了启动就会失败。表结构变更一律新增 `V3__xxx.sql`。

### 4.3 用测试页面提问（推荐）

浏览器打开 **http://localhost:6080/** ：

- 左侧「新建会话」→ 服务端签发 sessionId 并出现在列表里
- 列表每项显示标题 + sessionId 前缀，**能直观看出不同会话用不同 id**
- 点「×」删除会话；切换会话时对话区从服务端重新拉历史
- 首句提问自动成为会话标题
- **刷新页面，之前的对话还在**——历史在数据库里，不在前端内存里

**关键观察**：在同一个会话里连续问「我叫小明」→「我叫什么」，模型**答得出来**；
换一个新会话再问「我叫什么」，模型答不出来。

### 4.4 用 curl 验收（逐条真跑）

```bash
# ① 新建会话：sessionId 由服务端签发
curl -X POST http://localhost:6080/api/sessions
# 期望：{"sessionId":"a10131fe-…","title":"新会话","createdAt":"2026-12-09T20:36:27"}

# ② 把下面 SID 换成 ① 返回的 sessionId，验证记忆生效
SID='<①返回的sessionId>'
curl -X POST http://localhost:6080/api/chat \
  -H 'Content-Type: application/json' \
  -d "{\"sessionId\":\"$SID\",\"message\":\"我叫小明，请记住\"}"
# 期望：{"reply":"好的，小明，我记住了。"}

curl -X POST http://localhost:6080/api/chat \
  -H 'Content-Type: application/json' \
  -d "{\"sessionId\":\"$SID\",\"message\":\"我叫什么名字？\"}"
# 期望：模型答得出「小明」

# ③ 历史回显：消息在服务端，前端不存一份
curl http://localhost:6080/api/sessions/$SID/messages
# 期望：4 条，role 严格 USER / ASSISTANT 交替

# ④ 会话隔离：换个会话问同一句
SID2=$(curl -s -X POST http://localhost:6080/api/sessions | python3 -c "import sys,json;print(json.load(sys.stdin)['sessionId'])")
curl -X POST http://localhost:6080/api/chat \
  -H 'Content-Type: application/json' \
  -d "{\"sessionId\":\"$SID2\",\"message\":\"我叫什么名字？\"}"
# 期望：模型答不出

# ⑤ 归属校验：伪造 sessionId 必须被拒（提问与读历史都要拒）
curl -i -X POST http://localhost:6080/api/chat \
  -H 'Content-Type: application/json' \
  -d '{"sessionId":"forged-id-12345","message":"你好"}'
# 期望：HTTP 404 {"status":404,"message":"会话不存在：forged-id-12345"}
curl -i http://localhost:6080/api/sessions/forged-id-12345/messages
# 期望：HTTP 404

# ⑥ 删除会话（消息由外键级联删除）
curl -o /dev/null -w "%{http_code}\n" -X DELETE "http://localhost:6080/api/sessions/$SID"
# 期望：204；之后再用该 id 提问返回 404，chat_message 里也没有它的行

# ⑦ 参数校验
curl -i -X POST http://localhost:6080/api/chat \
  -H 'Content-Type: application/json' -d '{"sessionId":"x","message":""}'
# 期望：HTTP 400
```

### 4.5 多实例验证（并发与跨实例）

单实例跑通不代表多实例正确。起两个实例共享同一个 MySQL：

```bash
mvn -o -s tools/maven-settings.xml spring-boot:run -Dspring-boot.run.arguments=--server.port=6081
mvn -o -s tools/maven-settings.xml spring-boot:run -Dspring-boot.run.arguments=--server.port=6082
```

**① 跨实例连贯**：在 6081 问「我叫小红」，在 6082 追问「我叫什么」→ 答得出「小红」。

**② 并发不脏**：两个实例同时对同一 sessionId 各发一次提问：

```bash
curl -s -o /dev/null -w "A %{http_code}\n" -X POST http://localhost:6081/api/chat \
  -H 'Content-Type: application/json' -d "{\"sessionId\":\"$SID\",\"message\":\"并发A\"}" &
curl -s -o /dev/null -w "B %{http_code}\n" -X POST http://localhost:6082/api/chat \
  -H 'Content-Type: application/json' -d "{\"sessionId\":\"$SID\",\"message\":\"并发B\"}" &
wait
# 期望：一个 200、一个 409
```

然后查表确认**没有分叉、没有乱序**：只有成功那一方的一问一答落库，
`role` 严格交替，`version` 等于轮数。

## 五、建议动手做的四个实验

光看懂不够，改坏它才叫掌握：

1. **改系统提示词**：把 `AgentConfig.SYSTEM_PROMPT` 改成「你只能用英文回答」，重启验证行为变化。
   → 理解提示词如何塑造 Agent 行为。
2. **注释掉 `clearStateCache`**：按 §3.4 注释掉 `finally` 里那行，重启后在同一个会话里连问三句，
   看日志里的 `inputTokens`——会看到历史被重复发送、token 明显偏大。
   → 亲眼看到 SDK 进程内的对话记录在起作用，以及为什么历史只能有一个权威来源。
3. **把乐观锁短路**：把 `ChatMessageService.appendRound` 里的 CAS 判断改成永远通过，
   再用 §4.5 的并发命令打一次 → 表里会出现同一轮历史上的两条回答（对话分叉）。
   → 理解为什么「读不加锁」必须配「提交时 CAS」。
4. **把归属校验去掉**：把 `ChatService` 开头取版本号那步短路掉，
   验证伪造的 sessionId 也能提问、也能读到历史。→ 理解服务端签发 + 校验缺一不可。

---

## 附：SDK 依赖

```xml
<dependency>
    <groupId>io.agentscope</groupId>
    <artifactId>agentscope-core</artifactId>
    <version>2.0.4</version>
</dependency>
<dependency>
    <groupId>io.agentscope</groupId>
    <artifactId>agentscope-extensions-model-openai</artifactId>
    <version>2.0.4</version>
</dependency>
```

只有这两个 AgentScope 依赖。

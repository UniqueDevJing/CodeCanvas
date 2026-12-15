<div align="center">

# CodeCanvas · 一句话生成应用平台（自检修复闭环）

**用一句自然语言描述需求，AI 自动完成需求澄清 → 任务规划 → 代码生成 → 质量校验 → 自检修复，结果在沙箱里实时预览，可对话迭代、随时回滚，并一键发布成公开链接给别人用。**

[![CI](https://github.com/UniqueDevJing/CodeCanvas/actions/workflows/ci.yml/badge.svg)](https://github.com/UniqueDevJing/CodeCanvas/actions/workflows/ci.yml)
[![Tests](https://img.shields.io/badge/tests-286%20backend%20%C2%B7%2027%20frontend%20%C2%B7%2028%20gateway-brightgreen)](#项目状态)
[![Java](https://img.shields.io/badge/Java-17%20%2F%2021-orange)](https://www.java.com)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.16-brightgreen)](https://spring.io/projects/spring-boot)
[![React](https://img.shields.io/badge/React-18.3-61DAFB)](https://react.dev)
[![Vite](https://img.shields.io/badge/Vite-5.4-646CFF)](https://vite.dev)
[![LangChain4j](https://img.shields.io/badge/LangChain4j-Agent%20Orchestration-4D6BFE)](https://langchain4j.dev)
[![License](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

<img src="docs/assets/pipeline.svg" alt="CodeCanvas 五阶段状态机与自检修复闭环：一句话需求经 CLARIFY、PLAN、GENERATE、VALIDATE，不通过进入 HEAL 循环，通过后交付预览与发布链接" width="1000">

*One-sentence app generator with a self-healing loop — describe it, watch it build, ship it as a public link.*

**在线演示（GitHub Pages）**：<https://uniquedevjing.github.io/CodeCanvas/> —— 前端静态演示，
界面常驻「演示模式」横幅，数据为浏览器本地 mock（未连接真实后端/模型，生成与发布均为本地模拟）。
完整能力（真实生成、自检修复、发布分享）需按下方「部署」自托管后端后访问 `http://<服务器地址>/canvas/`。

</div>

## 项目状态

| 维度 | 当前状态 | 证据 / 入口 |
|---|:---:|---|
| 后端测试（Java 17 编译 / JDK 21 运行） | **286 用例通过，1 个按环境跳过** | `cd backend && mvn test`（含 100 案例离线评测） |
| 前端测试 | **27 项通过** | `cd frontend && npm test`（vitest：reducer / SSE / useAgentStream） |
| 视觉能力网关测试 | **28 项通过** | `cd visual-gateway && pytest -q` |
| E2E（Playwright） | 生成 → 取消 → 回滚 → 发布 | CI `e2e` job（离线 MOCK 引擎全链路） |
| 离线评测基线 | 100 / 100 通过 | `CodeCanvasEvalHarnessTest`，报告落盘 `evals/reports/` |
| CI 门禁（6 个 job） | Backend · Visual gateway · Frontend · E2E · 依赖审计（CVSS≥7 失败）· jar 体积护栏（≤80MB） | [.github/workflows/ci.yml](.github/workflows/ci.yml) |
| 鉴权与归属 | 会话登录（`X-Session-Token`）+ 共享口令 fail-closed；项目与运行轨迹均按归属隔离 | `SessionAuthInterceptorTest` · `ProjectOwnershipIntegrationTest` · `TraceOwnershipIntegrationTest` |
| 沙箱 | iframe `sandbox="allow-scripts"`（opaque origin）；容器沙箱未实现 | 见[已知边界](#已知边界) |

## 架构速览

```mermaid
flowchart LR
    U["用户：一句话需求"] --> C["CLARIFY<br/>需求澄清"]
    C --> P["PLAN<br/>任务规划"]
    P --> G["GENERATE<br/>流式产出页面"]
    G --> V["VALIDATE<br/>静态校验 + 运行时校验"]
    V -->|不通过| H["HEAL<br/>定位并自愈修复"]
    H --> V
    V -->|通过| D["交付：预览 / 部署分享链接"]
    G -.可选.-> I["视觉能力网关<br/>生成配图（带预算与降级）"]
    I -.-> G
```

任务生命周期（状态机）：

```mermaid
stateDiagram-v2
    [*] --> RUNNING: 创建运行 / 落盘快照
    RUNNING --> COMPLETED: 校验通过并交付
    RUNNING --> FAILED: 异常 / 重试耗尽
    RUNNING --> CANCELLED: 用户取消（退还配额）
    RUNNING --> TERMINATED: 服务重启后遗留 RUNNING 改判
    COMPLETED --> [*]
    FAILED --> [*]
    CANCELLED --> [*]
    TERMINATED --> [*]
```

一次生成（含自检修复）的 SSE 时序：

```mermaid
sequenceDiagram
    autonumber
    participant W as 前端 (React)
    participant API as POST /api/chat/stream
    participant O as AgentOrchestrator
    participant L as LlmGateway (分级路由 + 预算)
    participant V as QualityGate (静态 / 运行时)
    participant T as RunTraceStore

    W->>API: message + projectId(+strategy=react?)
    API->>API: 鉴权 · 项目归属校验 · 配额
    API-->>W: event: session
    API->>O: 启动阶段编排
    O->>L: CLARIFY / PLAN / GENERATE（流式 delta）
    L-->>W: event: stage / delta / tool / tokens
    O->>V: VALIDATE（HTML 校验 + 无头浏览器真跑）
    alt 校验不通过且轮次未耗尽
        V-->>O: 问题列表
        O->>L: HEAL 定点修复
        L-->>W: event: heal
        O->>V: 复检（最多 3 轮，受预算约束）
    end
    O->>T: 录制轨迹事件（阶段 / 工具 / token / 延迟）
    O-->>W: event: result + done
```

### 3 分钟跑起来

```bash
# 后端（需要模型 Key；未配置会自动降级为离线模板并在界面上明示）
cd backend
mvn -B -DskipTests package
.\start-local.ps1                       # 或 java -jar target\codecanvas-backend.jar --codecanvas.llm.openai.api-key=...

# 前端
cd ../frontend
npm ci && $env:VITE_API_KEY="dev-local-key"; npm run dev   # http://127.0.0.1:5173
```

> **鉴权**：配置 `codecanvas.auth.users`（`用户名:密码`，多个用英文逗号分隔；**没有"每日次数"这一段**，
> 每日次数与成本上限由 `codecanvas.auth.user-daily-max` / `codecanvas.auth.user-cost-ceiling` 单独配置）
> 后走会话登录；未配置时回退共享口令（前端 `VITE_API_KEY`），共享口令不再是唯一保护，两者均 fail-closed。
>
> **项目归属**：每个项目属于创建它的登录用户，列表/读取/改名/回滚/发布/迭代都按当前登录用户过滤
> （越权 403，不存在 404）。共享口令模式没有身份，这些请求统一落在 `anonymous` 命名空间。

### 这个项目里真正花力气解决的问题

| 问题 | 做法 | 可验证的产出 |
|---|---|---|
| 生成结果"看起来成功其实是模板" | 离线兜底在流式里显式播报 | `LlmGateway.isOfflineFallback()` + 状态行提示 |
| 模型名在账号上不存在 | 启动时探测模型目录，三态（可用/不可用/未知） | `/api/config/models` |
| 并发生成丢版本 | 版本按 id 并集合并 + 同号不同内容全部保留 | 并发回归测试（8 线程不丢版本） |
| 磁盘写入失败静默 | `save()` 显式抛错 | 保存失败回归测试 |
| 用户关页面后还在烧 token | 阶段边界取消信号 | `isCancelled()` + 三个 catch 放行 |
| 前端协议悄悄漂移 | SSE 事件名/阶段枚举/工具 schema 快照测试 | `SseContractSnapshotTest` |

---

## 目录

- [项目状态](#项目状态)
- [架构速览](#架构速览)
- [为什么值得看](#为什么值得看)
- [核心能力一览](#核心能力一览)
- [发布与分享](#发布与分享)
- [一分钟跑起来](#一分钟跑起来)
- [部署](#部署)
- [模型怎么选的（实测 + 真实价目表）](#模型怎么选的实测--真实价目表)
- [五个阶段](#五个阶段)
- [核心设计](#核心设计)
- [技术选型与取舍](#技术选型与取舍)
- [接口](#接口)
- [目录结构](#目录结构)
- [测试](#测试)
- [虚拟线程：对照实验](#虚拟线程对照实验)
- [可观测性](#可观测性)
- [已知边界](#已知边界)
- [后续方向](#后续方向)

---

## 为什么值得看

这不是一个"调一下 API 把需求变成代码"的玩具。它解决的是生成式 AI 做应用最痛的一点：**模型生成的代码"看起来对"但经常跑不起来，用户拿到的是打不开的页面。**

CodeCanvas 用一套确定性校验 + 自检修复闭环把这个问题兜住，并且把上下文工程、模型分级路由、沙箱隔离这些"能省真金白银"的工程决策都做成了**可观测、可回测**的数据。

三个刻意的设计取向：

- **交付物必须能跑**：结果先过静态校验才有资格交付，不通过就定点修复
- **成本可解释**：每次调用都返回实际花费 vs 反事实基准，收益不说虚的
- **做出来的东西能被别人看到**：一键发布成无平台外壳的公开链接

> **为什么编译目标是 17、运行用 21**：`--release 17` 让同一个 jar 在 17 和 21 上都能跑，
> 而 Agent 线程池会在 21+ 自动切换成虚拟线程（反射探测，见 `CodeCanvasConfig`）。
> 少一道"必须升 JDK"的部署门槛，同时在 21 上拿到虚拟线程的收益 ——
> 有对照实验：`backend/tools/VirtualThreadBench.java`。

## 核心能力一览

| 能力 | 实现方式 | 量化 / 证据 |
|---|---|---|
| 一句话生成应用 | 需求澄清 → 任务规划 → 代码生成 → 质量校验 → 实时预览 | SSE 五阶段状态机，全链路真实执行 |
| 自检修复闭环 | 静态校验 + 运行时探针 + 离线引擎重试，未通过自动修复（最多 3 轮） | 校验器回归用例（`HtmlValidatorTest` 等）全绿；误报修复前后的对照见「自检修复闭环」一节。**注：文中提到的"12 个需求复跑 48/48、误报 0"是一次性手工实测，仓库里没有可复现它的脚本或报告，不应作为可核对的指标引用** |
| 执行级验证（真跑） | 无头浏览器加载页面、点主按钮、捕获运行时异常，结构化回注修复闭环（C1） | "能预览"升级为"跑得过验收"；无 Playwright 环境自动降级为仅静态校验 |
| 验收断言自动生成 | 从 PRD 推导 3 条可静态判定的断言，未通过并入修复闭环——**完成与否由断言说了算**（C4） | 断言有效率 / 完成判据覆盖率随质检报告逐条可见；解析失败返回空集不阻断 |
| 预算感知调度 | 每任务下发 成本/延迟/token 三元预算，规划期决定档位降级与修复封顶（C2） | 预算满足率 100%、超预算拒单可观测——TokenMeter 从事后计量升级为**准入控制** |
| 执行轨迹 + 时间旅行 | 每轮运行事件级落盘（阶段/工具/token/延迟/校验），前端时间轴动画回放、双运行 diff（C3） | 每次运行可完整重演：排查"哪一步出了问题"从翻日志变成拖进度条 |
| 真 ReAct 分支 | `strategy=react`：模型自主决定调用工具的顺序，maxSteps/预算/校验三重终止（C5） | 与固定流水线 A/B 对照（`docs/react-ab.md`）；产不出页面自动退回流水线兜底 |
| 上下文工程 | 结构化 PRD + 相关文件选择 + token 预算裁剪 | 注入量随轮次基本持平（实测曲线见「上下文工程」一节，**为手工实测、未纳入自动化测试**） |
| 模型分级路由 | 按复杂度映射旗舰 / 标准 / 轻量三档，决策带可读理由 | 选型修正后单次任务成本 **降低 75%**（显式基准，可复算） |
| 沙箱隔离 | **预览** iframe `sandbox="allow-scripts"` 不含 `allow-same-origin`（opaque origin） | 预览里的生成脚本拿不到平台 DOM/Cookie/存储。**发布页（`/a/{key}`）与平台同源，只有 CSP、没有源隔离**——CSP 由应用自身下发（见「发布与分享」），真正的隔离需要独立域名 |
| 多文件项目生成 | 规划优先：先出 ≤8 文件的 ProjectPlan，逐文件流式生成（入口最后），修改走 FileChangeSet 精确变更集，manifest 随版本落盘 | 支持 HTML 与 React 两种技术栈；规划/变更解析失败自动降级单文件流水线，不失败 |
| 受限构建沙箱 | 每任务独立临时目录（路径逃逸拒绝）+ 依赖白名单（拒绝 file:/git:/http 直链逃逸）+ 敏感环境变量剥离 + 超时强杀（异步读流不阻塞 waitFor） | 组件与测试齐备，但**没有生产调用方**——生成主链路目前不走受限构建 |
| 运行时验证门禁 | 浏览器实跑结论三态：VERIFIED / NOT_VERIFIED / SKIPPED，写入质检报告 | 未验证**不伪装成通过**——报告如实展示"运行时验证未执行"及原因 |
| 任务生命周期持久化 | 运行即落 RUNNING 快照，取消/失败显式终态；服务重启将遗留 RUNNING 改判 TERMINATED | 重启后**不留虚假成功**；取消退还用户配额 |
| 用户鉴权与额度 | 会话登录（X-Session-Token）优先 + 共享口令兼容，fail-closed；每用户每日次数 + 成本双上限；登录限速 | 共享口令不再是唯一保护；成本按毫元整数累计防浮点漂移 |
| 项目归属隔离 | 每个项目记录 `ownerId`，列表/读取/改名/回滚/发布/迭代统一走 `checkProjectAccess`；运行轨迹（`/api/traces*`）同样按归属过滤 | 用户 A 访问用户 B 的项目返回 403（`ProjectOwnershipIntegrationTest`）；轨迹越权 403（`TraceOwnershipIntegrationTest`）；存量项目启动时回填归属 |
| 前端自动化回归 | vitest3 + RTL：conversationReducer 13 项 / SSE 解析 6 项（含中文多字节切分）/ useAgentStream 3 项；Playwright E2E 骨架显式启用 | 22 项前端测试全绿；取消、回滚、发布、切项目均有回归 |
| 离线评测基线 | 100 个版本化生成/修改案例，0 模型调用一条命令复现 | 基线 100/100 通过；重构门禁通过率降幅 ≤2pp |
| 高并发模型调用 | 虚拟线程线程池（JDK 21 自动切换，反射探测） | 对照实验：同批任务虚拟线程快 **18.5 倍** |
| 请求级可观测 | `TracingFilter`：traceId + 延迟 + 状态 | 可按 `X-Trace-Id` 串联完整调用链 |

---

## 发布与分享

点顶栏「发布」，后端生成一个 16 位部署密钥（`SecureRandom` + 冲突重试；改造前是 8 位 `java.util.Random`，
序列可被预测），弹出形如 `http://<host>/canvas/a/wq69fdrp8x2km7n3a` 的链接——
**任何人打开这个链接看到的就是应用本身**，没有平台外壳、不需要登录。
这正是"做出来的东西能被别人看到"的那一步。

三个刻意的设计：

- **密钥幂等**：重复发布沿用第一次的密钥。密钥一变，之前发给面试官/朋友的链接就全废了
- **发布内容永远跟随当前版本**：改了需求再点发布，链接不变、内容更新，不需要重新分享
- **后端只返回密钥，不返回完整 URL**：后端并不知道自己被部署在哪个域名或子路径下，
  硬拼地址在换域名、加 HTTPS、改前缀时都会失效；由前端用当前访问地址推导出来才永远正确

### ⚠️ 发布页是同源的：CSP 只是纵深防御，不是隔离边界

`GET /a/{key}` 返回的是**模型生成的 HTML，并且与平台同源**。这意味着生成页里的脚本理论上能读到
平台同源下的东西（前端 bundle 里的 `VITE_API_KEY`、同源下的 localStorage 等）。
因此必须说清楚两件事：

1. **应用自身下发安全响应头**（`DeployController`，不依赖 nginx）：
   `Content-Security-Policy: default-src 'self'; script-src 'self' 'unsafe-inline' 'unsafe-eval' blob:;
   connect-src 'self'; form-action 'self'; object-src 'none'; frame-ancestors 'self'`，
   外加 `X-Content-Type-Options: nosniff` 与 `Referrer-Policy: no-referrer`。
   它挡得住"生成应用把平台当成免费令牌池循环刷生成接口"和"被嵌到第三方页面里"，
   **挡不住同源读取**——`connect-src 'self'` 恰恰允许它访问自身所在的源。
2. **真正的隔离必须换独立域名承载**：把发布页挂到与平台不共享 Cookie/存储的域名
   （例如 `*.app.example.com`，平台站点用另一个域），配合 `__Host-` 前缀且不写 `Domain` 的平台 Cookie，
   浏览器才会把生成页当作跨站内容。此时 CSP 退化为纵深防御的第二道闸。

> 改造前：应用自身**一个安全头都不下发**，README 声称的 CSP 只写在 `deploy/remote-setup.sh` 的 nginx
> location 里——没有 nginx（或换网关）时就是同源裸奔的 XSS。现在响应头由应用直接给出，nginx 那份仍然保留
> （两者同时存在时浏览器按交集执行）。

---

## 一分钟跑起来

**后端**（需要 JDK 17+，Maven 3.9+）

```bash
cd backend
./run.sh                 # 会加载 .env 里的模型配置
```

服务起在 `http://localhost:8080`。没有模型密钥也能跑——会自动使用内置的离线演示引擎，
整条链路（流式输出、静态校验、自检修复、版本快照）都会被真实执行一遍。

**接真实模型**

把密钥和模型写进 `backend/.env`（该文件已在 `.gitignore` 中，不会进仓库）：

```bash
CODECANVAS_PROVIDER=openai
CODECANVAS_OPENAI_BASE=https://dashscope.aliyuncs.com/compatible-mode/v1   # 阿里云百炼
CODECANVAS_OPENAI_KEY=sk-xxxxxx
CODECANVAS_MODEL_FLAGSHIP=qwen3-coder-next
CODECANVAS_MODEL_STANDARD=qwen3-coder-next   # coder-plus 已被移出档位映射，见「模型怎么选的」
CODECANVAS_MODEL_LIGHT=qwen3-coder-flash
```

换厂商只改两处：`BASE` 指向 DeepSeek / GLM / 硅基流动等任意 OpenAI 兼容端点；
把 `PROVIDER` 改成 `anthropic` 则切到 Anthropic 协议（此时填 `CODECANVAS_ANTHROPIC_*`）。

> ⚠️ `pricing` 里的单价是**占位估算值**，成本看板据此计算。
> 对外引用成本数字之前，请先照搬厂商价目表把它换成真实价格。

**前端**

```bash
cd frontend
npm install
npm run dev
```

打开 `http://localhost:5173`，输入「做一个记账小工具」试试。

---

## 部署

### GitHub Pages 静态演示

演示站：<https://uniquedevjing.github.io/CodeCanvas/>，由
[`.github/workflows/pages.yml`](.github/workflows/pages.yml) 在 `main` 的 `frontend/**` 变更时自动构建部署
（`CODECANVAS_BASE=/CodeCanvas/` + `VITE_DEMO_MODE=true`，产物经 `actions/deploy-pages` 发布）。

Pages 只能托管静态文件、跑不了 Spring Boot 后端，因此演示站走前端演示降级数据层
（`frontend/src/api/demo.ts`）：界面常驻「演示模式」横幅，项目/生成/用量/轨迹均为浏览器本地 mock，
发布只产生 `#demo/` 本地链接，不冒充真实后端结果。API 不可用（网络错误或静态托管 404/405/501）时
自托管前端也会自动降级并亮横幅；401/403/429 等后端明确拒绝不降级、原样报错。

首次开启：仓库 **Settings → Pages → Build and deployment → Source** 选择 **GitHub Actions**，
之后推送到 `main` 即自动部署（也可在 Actions 页手动运行 `GitHub Pages (demo)` workflow）。

### 自托管（完整功能）

线上地址由部署者自行决定（仓库里不再写死任何生产 IP，也不建议把实例地址公开写在文档里——
公开实例 + 无口令 = 任何人可调用生成接口烧模型额度）。

```bash
cd deploy
# 首次：构建 → 上传 → 服务器端安装，并装上公钥
SERVER_HOST=<服务器地址> SSH_USER=<登录用户> SSH_PASS='服务器密码' ./deploy.sh
# 之后：免密部署
SERVER_HOST=<服务器地址> SSH_USER=<登录用户> ./deploy.sh
ENABLE_AUTH=0 ./deploy.sh             # 关闭访问口令（默认开启；仅内网调试时使用）
RATE_LIMIT=off ./deploy.sh            # 关闭限流（默认开启）
```

部署脚本的三条硬性前置条件（改造前全部被绕过）：

1. **`SERVER_HOST` / `SSH_USER` 必须显式传入**：不再内置生产 IP，也不再默认 `root`。
   非 root 用户需要免密 sudo（脚本用 `sudo -n`，没有免密会立刻失败而不是卡在密码提示）。
2. **主机密钥必须在 `known_hosts` 里**：脚本移除了 `StrictHostKeyChecking=no` 与
   `UserKnownHostsFile=/dev/null`——关闭主机密钥校验等于把整条部署链路（含上传的 `.env` 模型密钥）
   交给中间人。缺密钥时脚本直接失败，先人工核对指纹再执行
   `ssh-keyscan -H <host> >> ~/.ssh/known_hosts`。
3. **访问口令默认开启**（`ENABLE_AUTH=1`）：口令经 **stdin** 传给远端脚本，不再拼进远端命令行
   （命令行会出现在远端 `ps` 与审计日志里）。口令文件 `.deploy-credentials` 权限 600。

| 文件 | 作用 |
|------|------|
| `deploy.sh` | 本地一键：构建前端 + 后端 fat jar → 上传 → 触发远程安装 |
| `remote-setup.sh` | 服务器端幂等安装：JDK 21（装不上退回 17）→ systemd 服务 → nginx location → 限流 → 访问口令（默认开启） |

**发布页的域名隔离（必须做）**：把 `/a/{key}` 挂到与平台**不共享 Cookie/存储的独立域名**
（例如 `*.app.example.com`，平台站点走另一个域），并给平台 Cookie 加 `__Host-` 前缀且不写 `Domain`。
应用自身下发的 CSP 只是纵深防御，**不能替代域名隔离**（原因见「发布与分享」）。

> 当前后端鉴权走 `X-Session-Token` / `X-API-Key` 请求头，**不使用 Cookie**，因此本次改动没有
> Cookie 配置可加固；一旦将来改用 Cookie 承载会话，必须按上面的 `__Host-` 约定配置。

**部署形态**：沿用服务器上已有的「一个 80 端口站点 + 多项目路径前缀」惯例，
CodeCanvas 挂在 `/canvas/` 下，与 `/mira/`、`/jobagent/` 平级。**不新建站点、不动端口、不碰其他项目。**

几个必须这么做的点：

- **后端只监听 `127.0.0.1:18080`**。公网不可直连，流量统一过 nginx——限流与鉴权都在这一层
- **`proxy_buffering off`**。不关的话生成过程的 SSE 增量会被 nginx 攒着一起发，前端看不到逐字输出
- **注入 nginx 配置前先备份**，且只往站点里加一行 `include`；全部自定义配置单独放在
  `/etc/nginx/codecanvas-locations.conf`，卸载就是删文件 + 删那行
- **内存给紧一点**：机器只有 1.7G 且无 swap，堆设为 `-Xmx448m` 并启用 `UseSerialGC`

**限流**：默认每个 IP **10 次/分钟、突发 6 次**，超出返回 429。
一次真实生成要 20~40 秒，正常使用碰不到这个上限——它的作用是挡爬虫和恶意刷模型额度。
`limit_req_zone` 只能写在 http 上下文，所以单独放在 `conf.d/codecanvas-ratelimit.conf`，
location 里只做引用。实测：连发 14 次，6 次通过（突发额度）、8 次被拒。

**访问口令默认开启**（`ENABLE_AUTH=1`）：线上地址一旦公开，没有口令就等于把生成接口开放给任何人，
模型额度会被刷光——改造前默认关闭，等于公开实例可被任意人调用。确需关闭（内网调试）用 `ENABLE_AUTH=0 ./deploy.sh`。
开启时有个必须注意的坑：
口令文件的属主**必须是 `root:www-data`**，只给 640 权限但属主是 root 时 nginx worker 读不到，
表现是「不带口令返回 401 正常、带上正确口令反而 500」（实际踩过一次）。

**前端子路径部署**：生产构建前缀由 `frontend/.env.production` 的 `CODECANVAS_BASE` 控制，
API 前缀由 Vite 的 `BASE_URL` 推导（见 `src/api/client.ts`），所以同一份代码既能跑在开发环境根路径，
也能部署到 `/canvas/` 而不需要改代码。

**回滚**：删除 `/etc/nginx/codecanvas-locations.conf`，从 `/etc/nginx/sites-available/crossborder`
移除 include 行，再 `systemctl disable --now codecanvas`。

---

## 模型怎么选的（实测 + 真实价目表）

选型不是看榜单，而是拿同一个"生成一个完整番茄钟页面"的请求实测出来的。
**实测之后又拉了一张厂商价目表，才发现按名字排档位是错的。**

| 模型 | 耗时（3 轮均值） | 单次生成量 | 单价（元/百万，≤32K 档） | 结论 |
|------|------|-----------|------|------|
| `qwen3-coder-next` | **13.3s** | **13899 字符** | **1 / 4** | **旗舰档**，更快、产出翻倍、**还最便宜** |
| `qwen3-coder-plus` | 14.3s | 6773 字符 | 4 / 16 | **已淘汰**：贵 4 倍、更慢、产出只有一半 |
| `qwen3-coder-flash` | 秒级 | 小 | 1 / 4 | 轻量档（为延迟，不为省钱） |
| `qwen3-max` | 18s | 62 KB 流 | — | 无思维链的通用模型，备选 |
| `qwen3.8-max` | **243s** | 788 KB 流 | — | 带思维链，reasoning 流把耗时放大 20 倍 |

### ⚠️ 一个被命名误导的错：定价与能力是倒挂的

最开始我按模型名字的直觉排档位：`next` 放旗舰、`plus` 放标准。
**直到把真实价目表拉出来核对，才发现 coder-plus 在三个维度上被 coder-next 全面压制**——
单价贵 4 倍（4/16 对 1/4）、实测更慢（14.3s 对 13.3s）、同样时间产出只有一半（6773 对 13899 字符）。

也就是说：**常规请求原本正走在整个池子里最差的那条路上。**
"plus" 听起来像标准选择，实际是这个系列里性价比最差的一个。

修正后标准档改由 `coder-next` 承担，`coder-plus` 移出档位映射。
这件事的教训不是"要核对价格"这么简单，而是——**档位名是路由标签，不是价格标签。
凡是"旗舰/标准/轻量"这种命名，都要拿真实单价验一遍，别按名字猜贵贱。**

**怎么测才有意义**：最早我用"短提示词 + `max_tokens=4000`"对比，得出"coder-plus 更快"——
那是错的：两个模型都提前撞到输出上限，比的其实是谁先生成完 4000 token，而不是谁能在同样时间里
产出更多可用代码。换成平台真实的完整提示词、放开输出长度后重测 3 轮，结论正好反过来：
**coder-next 用更少的时间产出了多一倍的代码**。教训是——**对比模型必须用真实提示词和真实输出长度，
否则测的是你自己的参数，不是模型的能力。**

**当时漏掉的一步**：只比了速度和产出，没比价格。补上价格之后，结论从"coder-next 更好"
升级成"coder-next 更好且更便宜"——**性能对比如果不带价格，就少了一半结论。**

**切换模型时的两个约束**：
1. 同一个模型出现在多个档位时，各档位单价必须一致（`pricing` 配置），否则同一笔调用会被算出两个成本
2. 带思维链的模型（`qwen3.8-max` 等）不能放在生成主链路上，`reasoning_content` 的流式输出
   会把耗时放大 20 倍

`qwen3.8-max` 是更强的通用模型，但在这个场景里是**错误选择**：它把大量 token 花在思维链上，
用户要等 4 分钟。一条实用结论是——**生成主链路上的模型要"够好且够快"，而不是"最强"**。

这也引出另一个设计：整体超时能兜住"生成内容很长"，但兜不住"模型卡死了"。
所以网关另外做了 **首字节超时**（默认 45 秒）：流式调用超过这个时间还没有任何内容返回，
就判定该候选不可用、立刻降级。没有这一层，一个卡住的主模型会让用户白等满整个超时
（这个坑是实测踩到的，当时一次生成耗了 5 分 3 秒，最后还降级到了离线引擎）。

---

## 五个阶段

```
需求澄清 → 任务规划 → 代码生成 → 质量校验 → 自检修复
```

每个阶段都是显式状态机里的一步，可在界面上看到进度，出问题能直接定位到阶段，
而不是面对一条看不见的回调链。

| 阶段 | 做什么 | 怎么算完成 |
|------|--------|-----------|
| 需求澄清 | 把一句话需求固化成结构化 PRD，多轮迭代时不再重复澄清；首次生成时从 PRD 推导 3 条验收断言（C4） | PRD 落库，后续每轮复用 |
| 任务规划 | 判断本轮任务类型、挑选相关文件、结合预算决定模型档位与修复轮次（C2） | 产出可解释的路由理由 |
| 代码生成 | 流式产出页面代码（默认流水线），或由模型自主驱动工具循环（`strategy=react`，C5） | 文件写入工作区 |
| 质量校验 | 静态检查 + 无头浏览器执行级验证（C1）+ 验收断言逐条核对（C4） | 问题清单为空（含断言全过） |
| 自检修复 | 把问题清单（静态 / 运行时 / 断言未满足）回注给模型定点修复，次数受预算封顶 | 校验与断言全过，或达到上限 |

---

## 核心设计

### 1. 自检修复闭环

**问题**：模型生成的代码"看起来对"但经常跑不起来，用户拿到的是打不开的页面。

**方案**：结果必须先过静态校验才有资格交付。校验器做的是确定性检查（不依赖模型）：
HTML 骨架完整性、标签闭合顺序、script 内括号配平（会先剔除字符串、模板字符串、注释与正则，
避免误判）、占位符残留。不通过就把具体问题当作错误信息回注，要求模型做最小必要修改。

**还有一条更真实的路径**：预览使用独立源的沙箱 iframe，浏览器会拒绝页面内访问 localStorage
并抛 `SecurityError`。平台在预览页最前面注入了错误探针，通过 `postMessage` 把运行时异常回传，
自动触发一次定点修复——「生成的页面报错了」从用户投诉变成了系统能力。

**误报比漏报更贵，这句话是踩出来的**：漏报只是少拦一次；误报却会让闭环去做无意义的重试——
花掉真实的模型费用，用户还要多等，最后还可能对着一份完全正常的代码说"没能修好"。
实测中连续撞到两次，都是**括号计数被 JS 语法特性带偏**：

| # | 触发构造 | 校验器报的 | 真实情况 |
|---|---|---|---|
| 1 | 正则里的引号：`replace(/^"|"$/g, '')` | 小括号差 2，花括号差 5，方括号差 3 | `node --check` 通过，代码合法 |
| 2 | 模板串里嵌套模板串：`` ${t.note ? `<span>${t.note}</span>` : ''} `` | 小括号差 1，花括号差 3 | `node --check` 通过，代码合法 |

两次的代价都是真实的：**连续 3 轮修复全部撞在上限**（单轮 193.5s / 214.2s，每次修复都是一笔
真实调用）。第 2 次实测到 `recovered=false`、质检只过 3/4，界面还告诉用户"还有问题没能自动修好"——
而那份代码是合法的。

**怎么确认是误报而不是代码真有问题**：把该版本的脚本块导出成 `.js`，
`node --check` 一跑就定性了——语法检查通过，说明是**判定依据**错了，不是代码错了。
这一步很关键：没有它只能凭感觉猜，有了它可以直接下结论、也敢动校验器。

**两处修法**：

1. **正则字面量识别**：往前找最近的有效字符，只有它是标识符 / 数字 / `)` `]` `}` 时
   才把 `/` 当除号，另外单独放行 `return /re/` 这类关键字场景
2. **模板字符串插值感知**：反引号不能按普通字符串处理。模板串里可以有 `${...}`，
   而插值内部**又能再嵌模板串**；按"找到下一个反引号就收工"的写法会停在内层模板的开引号上，
   后面的 `</div>` 就被当成了正则。改成对插值做花括号深度计数，内部遇到反引号 / 引号 /
   注释 / 正则都递归跳过

补 6 个回归用例（29 例全通过）：正则里的引号不误报、除号不被当成正则、嵌套模板串不误报、
多行模板串不误报、插值内对象字面量的花括号要算准，以及**两处都断言"修完之后真实的括号错误
仍要报出来"**——避免为修误报把检测能力一起削弱。

**修完之后的实测**：

- 同一个"简易记账本"需求，误报期间单轮 193.5s（3 次无效修复且判定不通过）→ 修复后 28.6s
- 12 个不同需求复跑：首轮静态校验通过率 **100%**（四项检查 48/48）
- 累计 15 次真实生成：**误报 0**；其中 1 次捕获到**真实缺陷**（缺少完整 `<html>` 结构），
  自检闭环自动修复成功

> ⚠️ 上面三条是一次性手工实测的记录，**仓库里没有能复现它们的脚本、原始报告或日志**
> （`evals/` 里的离线评测覆盖的是解析/规划/门禁判定，不是这组数字）。可核对的只有
> `HtmlValidatorTest` 等回归用例——引用时请区分"当时的观测"与"CI 能验证的行为"。

留下的是真实拦截，不是无意义的空转。

### 2. 上下文工程

**问题**：多轮迭代如果把历史对话和全部历史代码原样塞进提示词，成本随轮次线性上涨，
模型被无关内容干扰开始忘事，最后直接超出上下文窗口。

**方案**：
- 首轮把需求固化成结构化 PRD，之后每轮注入 PRD + 历史变更摘要，而不是原始对话流
- 按需求文本与文件内容的匹配度打分，只注入相关文件（单文件时退化为它自己，多文件时开始起作用）
- 给注入内容设 token 预算，超预算就截掉长文件的中段并明确标注，而不是让请求直接失败

**盈亏平衡点要说清楚**：结构化 PRD 是一笔约 200 token 的固定开销，前两轮还没有足够历史
可以摊薄它，此时注入量反而**高于**"全量历史"的估算值（界面上会如实显示成负数）。
从第三轮左右开始转为净收益，轮次越多收益越大。本项目刻意不对这个百分比做非负截断——
报一个好看的假数字，在面试官追问"第几轮开始省"的时候就崩了。

**实测曲线**（同一项目连续 8 轮迭代，`qwen3-coder-next`）：

> ⚠️ 下表是一次性手工实测留下的记录，`ContextAssembler` **没有对应的自动化测试**，
> 仓库里也没有能复现这组数字的脚本或原始日志。把它当成"当时的观测"，不要当成可核对的指标引用。

| 轮次 | 实际注入 | 全量注入估算 | 节省 |
|---|---|---|---|
| 1 | 197 | 18 | **-994%**（只有 PRD 开销，没有历史可摊） |
| 2 | 7,043 | 6,812 | -3% |
| 3 | 7,069 | 13,612 | **+48%（盈亏平衡点）** |
| 4 | 7,185 | 20,502 | +65% |
| 5 | 7,210 | 27,396 | +74% |
| 6 | 7,013 | 34,069 | +79% |
| 7 | 6,992 | 40,742 | +83% |
| 8 | 7,350 | 47,768 | **+85%** |

关键在于注入量**几乎是一条水平线**（约 7K 上下），而全量注入随轮次线性增长——
这正是上下文工程要的效果：成本不随对话轮数上涨。

### 3. 多轮迭代的意图判断（重建 vs 打补丁）

**问题**：用户在一个已有项目里又说了一句"做一个番茄钟"。如果按增量修改处理，
模型会在记账页面上加一个番茄钟模块，出来的东西谁都不满意。

**方案**：识别"重新描述整个应用"的语义（以「做一个 / 写一个 / 设计一个」开头，且项目已有内容），
判定为**重建**：重新抽取 PRD、按完整生成处理、覆盖当前文件，并明确告诉用户
「你在重新描述整个应用，本轮按重建处理，而不是在旧页面上打补丁」。
重建同样产生新版本快照，所以改错了还能退回去。

一条经验：**多轮 AI 应用里，"用户现在到底要什么"比"怎么改代码"更容易出错**。
不做这层判断，前面所有的上下文工程都白费。

### 4. 模型分级路由

**问题**：所有请求打同一个模型，要么贵（全用旗舰），要么差（全用轻量）。

**方案**：按任务类型、需求体量、关键词信号、是否首轮做复杂度打分，映射到旗舰 / 标准 / 轻量三档。
每次决策都带一份可读的理由（例如"涉及架构关键词 2 处(+2)，总分 7 → 标准档"），
配合 token 与成本计量，路由策略的收益是可观测、可回测的。

失败时按档位逐级降级（旗舰 → 标准 → 轻量），真实模型全部不可用时退回离线引擎。

**一个明确的边界**：流式输出一旦已有内容发给用户就不再重试——重试会让前端收到两份拼接的代码，
比直接报错更糟。

**怎么证明它真的省了钱**：只报"我做了分级路由"没有说服力，所以每次调用除了记实际花费，
还会按**显式声明的参照价**对同一批 token 再算一笔（反事实基准）。两条曲线相减，
就是"没做选型修正时会多花多少"。

```
实际 ¥0.015162  /  基准 ¥0.060648  /  75.0%
（基准 = 改造前挂在标准档的 qwen3-coder-plus）
```

这个数字有四条自我约束，都写在 `TokenMeter` 的注释里、也一起返回给调用方：

- **基准必须显式**：`baseline-note` 说明在跟谁比，不默认"最贵档"——
  见上一节，按档位名取基准会把这个项目的结论算反
- **把假设摊开**：`assumption` 字段随数字一起返回，界面上也显示
- **把原料摊开**：`pricing`（含基准单价）与各档位的 token 量一起返回，
  别人可以拿自己的价目表重算
- **不编数**：基准为 0（没有调用、或全走离线引擎）时返回 0，不做"看起来好看"的兜底

顺带说明这个对照回答的是什么问题：**它回答"假设质量不掉的前提下省了多少"，
不回答"换档会不会变差"**——同样的 token 走不同档位，产出本来就不一样。

`GET /api/usage` 直接可查：

```bash
curl -s http://114.215.186.113/canvas/api/usage
```

### 5. 沙箱隔离

**当前只有 iframe 隔离，容器沙箱没有实现。** 具体边界如下：

- **预览**：iframe 使用 `sandbox="allow-scripts allow-modals"` 且**不给** `allow-same-origin`，
  浏览器按 opaque origin 处理，生成的脚本拿不到平台页面的 DOM、Cookie 和本地存储。
- **发布页（`/a/{key}`）**：与平台**同源**，只有应用下发的 CSP + `nosniff` + `no-referrer`，
  没有源隔离——真正的隔离要靠独立域名（见「发布与分享」）。
- **容器沙箱未实现**：`DockerSandboxExecutor.available()` 恒为 `false`，`prepare()` 直接抛
  `UnsupportedOperationException`。它被保留在代码里只是为了让 `/api/config/sandbox` 能如实
  报告"探测结论 + 为什么没用上"，**不提供任何隔离能力**。
- **构建沙箱未接入主链路**：`sandbox/build/`（`BuildPolicy` / `DependencyPolicy` /
  `SandboxWorkspace` / `BuildSandboxService`）目前只有测试引用，**没有任何生产调用方**——
  也就是生成流程现在不会真的走受限构建。

也就是说：把不可信代码关进容器的这一层**还不存在**。在平台对外开放执行完全陌生代码之前，
这属于已知缺口而不是"已解决"。

### 6. 执行级验证与完成判据（C1 + C4）

**问题**：静态校验过了 ≠ 页面能跑；而"生成完成"由谁说了算？模型自己说"我写完了"不算数。

**执行级验证（C1）**：把生成的页面放进无头浏览器**真跑一遍**——加载、点主按钮、
观察是否抛运行时异常，失败信息结构化回注到自检修复闭环。没有 Playwright 环境时
自动降级为仅静态校验，不影响交付（如实标注跳过，不假装验证过）。

**验收断言（C4）**：从结构化 PRD 推导恰好 3 条**可静态判定**的验收断言
（如"页面提供 `<canvas>`""包含开始按钮"），在质量校验阶段逐条核对。
未通过的断言与静态问题走同一条「回注 → 修复 → 重验」闭环——

> **生成是否完成，由断言说了算，而不是由模型自评说了算。**（SWE-bench 思路）

断言解析刻意宽容：容忍围栏与解释文字、过滤脏条目、解析失败返回空集不阻断交付；
行为类断言（无法静态判定）如实标注"未纳入自动完成判据"，绝不假装通过。
核对结果随质检报告逐条展示，断言有效率与完成判据覆盖率直接可见。

### 7. 预算感知调度（C2）

**问题**：大家都在"统计 token"，但统计是事后的事——账单出来才知道超了。

**方案**：每任务可下发 `成本 / 延迟 / token` 三元预算，规划阶段就做**准入控制**：
路由想要的档位负担得起就保留（保质量），否则降级到第一个负担得起的档位；
预算吃紧自动收减自检修复轮次；连最便宜档都超则明确拒单并告知用户。

与分级路由的关系：路由回答"这个任务该用哪个模型"，预算回答"**这个任务花得起哪一档**"。
两者叠加，`TokenMeter` 从计量工具升级为调度约束。验收指标：预算满足率、超预算拒单数、
每任务成本分布（p50/p95）。

### 8. 执行轨迹与时间旅行（C3）

**问题**："Agent 可观测"人人都在说，能**回放对比**的极少。生成跑完之后，
"哪一步出了问题"只能翻日志猜。

**方案**：每次运行生成一个 runId，编排层的全部回调经一个装饰器录制落盘
（阶段推进 / 工具调用 / token / 延迟 / 校验结果，流式 delta 按文件聚合成单条汇总）。
编排逻辑零侵入——录制器只是 `AgentListener` 的另一个实现，现场行为完全不变。

前端新增「轨迹」标签页：运行列表 → 点选一条**按时间轴动画重演**（播放/暂停/拖进度条），
点选两条直接 **diff**（总耗时 / 成本 / 工具数 / 修复次数 / 分阶段耗时对齐）。
排查"哪一步出了问题"从翻日志变成拖进度条。

```bash
curl -s http://<host>/canvas/api/traces?limit=20      # 最近 20 次运行摘要
curl -s http://<host>/canvas/api/traces/{runId}       # 单次运行完整事件（回放数据源）
curl -s "http://<host>/canvas/api/traces/diff?from=r1&to=r2"
```

### 9. 真 ReAct 分支（C5）

**问题**：固定流水线里每一步做什么都是编排代码写死的——缺"模型自己决定调用什么工具"的证据，
简历上的 ReAct 站不住。

**方案**：请求带 `strategy=react` 时，同一套工具与校验设施改由模型自主驱动：
模型按 `Thought / Action / Action Input` 协议逐轮决策（先写文件 → 校验 → 修复 → finish），
循环本体是纯 Java（对模型的调用经函数注入，可脚本化单测）。

**三重终止条件**防失控：步数上限（`codecanvas.react.max-steps`，默认 10）、
预算耗尽（每步检查 C2 预算）、校验通过（finish 时质检全绿才收尾；
不过就把问题作为 Observation 回喂继续修）。产不出页面自动退回流水线兜底，交付不受影响。

**诚实边界**：用文本协议而非 function calling（网关同时支持 OpenAI/Anthropic 两种协议，
文本协议对两者零改动）；ReAct 轮内不逐 token 流式（中间轮次不是给用户看正文，
工具事件实时透出）。与流水线的 A/B 方法论与对比表见 [docs/react-ab.md](docs/react-ab.md)。

---

## 技术选型与取舍

| 选择 | 理由 | 没有它会怎样 |
|------|------|-------------|
| Spring Boot 3 + Java 17 | 基础底座 | — |
| LangChain4j | 统一 OpenAI 兼容与 Anthropic 两种协议，换厂商只改配置 | 每换一个厂商就要改一遍业务代码 |
| 自研状态机编排（约 200 行） | 五阶段流程清晰、可观测、可单测 | 用 LangGraph4j 之类会多一层不透明的框架 |
| Redisson / Redis | **未引入**：当前是单实例、无并发限额需求，加进来只是增加部署负担 | 无 |
| MySQL | **未引入**：仓储层已抽象（`ProjectRepository`），换实现即可 | 无 |
| 文件系统持久化 | 零依赖、随时可跑、数据结构可直接查看 | — |
| Agent 线程池 | 优先虚拟线程（JDK 21+，反射探测），JDK 17 自动退回有界线程池。**线上跑 21，虚拟线程已启用** | 阻塞 IO 占满 Web 请求线程 |

判断标准只有一条：**这个组件能不能对应一个真实用户可感知的问题**。对应不上就不加。

---

## 接口

### `POST /api/chat/stream`（SSE）

请求：

```json
{
  "projectId": "p_ab12cd",
  "message": "做一个记账小工具",
  "trigger": "USER",
  "errors": null,
  "strategy": "react"
}
```

`trigger` 为 `RUNTIME_ERROR` 时表示由前端捕获的运行时错误触发的自动修复，`errors` 携带错误详情。
`strategy` 可选：`react` 走模型自主 ReAct 循环（C5），缺省 `pipeline` 固定流水线。

事件流：

| 事件 | 载荷 | 说明 |
|------|------|------|
| `session` | `{projectId, created}` | 会话建立 |
| `stage` | `{stage, label, index, total, detail}` | 阶段推进 |
| `status` | `{text}` | 当前正在做什么 |
| `tool` | `{tool, args, result}` | 工具调用留痕 |
| `file` | `{path, action, bytes}` | 文件变更 |
| `delta` | `{path, text}` | 代码增量，前端累加 |
| `tokens` | 用量与路由信息 | 含上下文压缩比 |
| `heal` | `{attempt, reason, detail}` | 触发自检修复 |
| `result` | 完整结果 | 含 `previewHtml` 与工具轨迹 |
| `error` | `{message}` | 失败 |
| `done` | `{ok}` | 收尾 |

### 其他

以下项目接口都按**当前登录用户**过滤：项目不存在返回 404，存在但不属于当前用户返回 **403**。

- `GET /api/projects` — 项目列表（只含自己的项目）
- `GET /api/projects/{id}` — 项目详情（含文件、版本、预览 HTML）
- `GET /api/projects/{id}/versions` — 版本列表
- `POST /api/projects/{id}/versions/{versionId}/activate` — 版本回滚
- `POST /api/projects/{id}/rename` — 重命名
- `POST /api/projects/{id}/deploy` — 发布（幂等，返回部署密钥）
- `POST /api/chat/stream` — 在已有项目上迭代时同样先过归属校验（403 不进 SSE、不扣额度）
- `GET /api/gallery` / `GET /a/{key}` — **公开**（作品广场与发布页，刻意不鉴权）
- `GET /api/config` — 平台自述：模型模式、沙箱级别、线程模型、存储位置
- `GET /api/usage` — 成本台账：实际 / 反事实 / 差额 / 档位分布 / 所用单价 / 假设说明
- `GET /api/traces` / `GET /api/traces/{runId}` — 执行轨迹列表 / 单次运行完整事件（C3 时间旅行）
- `GET /api/traces/diff?from=&to=` — 两次运行的汇总指标与分阶段耗时 diff
- `GET /api/traces/stats` — 可回放运行数（验收指标）
- 以上 `/api/traces*` 端点同样按运行归属过滤：列表只含自己的运行，`get` / `diff` 访问他人运行返回 403，不存在返回 404（`TraceOwnershipIntegrationTest`）

---

## 目录结构

```
backend/src/main/java/com/codecanvas/
├── agent/              编排与阶段
│   ├── AgentOrchestrator.java    薄编排器（206 行）：阶段组织与组件接线
│   ├── GenerationFlow.java       流水线分支：单文件 / 多文件规划 / 修改变更集
│   ├── MultiFileGeneration.java  规划优先的多文件生成（≤8 文件，入口最后生成）
│   ├── DeliveryFlow.java         交付组装：manifest 落盘 + 预览内联 + 发布
│   ├── QualityGate.java          质检门禁：静态校验 + 运行时验证三态
│   ├── AcceptanceFlow.java       验收断言生成与求值
│   ├── ImageBindingFlow.java     配图绑定（预算与降级）
│   ├── InputGuardrails.java      输入护栏
│   ├── tool/                     工具注册表与文件读写、校验工具
│   ├── trace/                    执行轨迹：事件录制 + 存储 + diff + 生命周期状态
│   └── react/                    真 ReAct 循环：解析器 + 循环本体（纯 Java）
├── project/            项目、版本快照、仓储
│   └── model/          ProjectPlan · FileChangeSet · ProjectManifest 等多文件模型
├── sandbox/            沙箱
│   ├── IframeSandboxExecutor     预览 iframe 隔离（唯一已启用的后端）
│   ├── DockerSandboxExecutor     容器隔离（**未实现**：available() 恒 false，prepare() 抛异常）
│   └── build/                    受限构建（**无生产调用方**，仅测试引用）
├── security/           SessionAuthInterceptor（会话鉴权）· UserAuthService · ApiKeyInterceptor
├── acceptance/         验收断言：从 PRD 生成 3 条完成判据 + 静态求值器
├── llm/                模型层
│   ├── LlmProvider.java          提供方抽象
│   ├── LangChain4jProvider.java  真实模型接入（双协议）
│   ├── LlmGateway.java           分级路由 + 降级链 + 离线兜底
│   ├── ModelRouter.java          复杂度打分与决策理由
│   ├── TokenMeter.java           token 与成本计量
│   ├── BudgetPolicy.java         预算准入控制：档位降级 + 修复封顶 + 拒单
│   └── mock/                     离线演示引擎与页面模板
├── context/            上下文工程
│   ├── PromptLibrary.java        提示词集中管理
│   └── ContextAssembler.java     相关文件选择 + 预算裁剪
├── verification/       执行级验证：无头浏览器真跑 + 三态结论（VERIFIED/NOT_VERIFIED/SKIPPED）
├── web/                SSE 与 REST（含 /api/auth/* 鉴权、/api/traces 轨迹端点）
├── guardrail/ mcp/ observability/ common/ config/
└── CodeCanvasApplication.java
```

```
frontend/src/
├── components/         对话面板、预览面板、版本时间线、阶段进度
├── hooks/              SSE 流消费与对话状态机
├── __tests__/          vitest 回归：conversationReducer / chat.sse / useAgentStream
├── api/                接口封装
└── styles/             主题变量
```

---

## 测试

```bash
cd backend && mvn test          # 286 用例（含 100 案例离线评测），1 个按环境跳过
cd frontend && npm test         # vitest：22 项回归（reducer / SSE / useAgentStream）
cd frontend && npm run test:e2e # Playwright（需 CODECANVAS_E2E=1 显式启用）
```

后端用例覆盖的重点行为（精选）：

| 测试 | 钉住的行为 |
|------|-----------|
| `HtmlValidatorTest` | 能查出未闭合标签、脚本括号错配、围栏与占位残留；**不误报**字符串、注释、**正则字面量**与**嵌套模板字符串**里的括号 |
| `ModelRouterTest` | 首轮生成走旗舰、局部微调走轻量、常规增改走标准；降级链收敛不循环 |
| `AgentOrchestrationTest` | 生成坏代码时自检闭环自动修复并恢复；沙箱拒存储时自动降级；跨轮版本累积；重建意图识别 |
| `ProjectOwnershipIntegrationTest` | 用户 A 读不到/改不了用户 B 的项目（403）、列表只含自己的、越权生成被拒、发布页带 CSP/nosniff/no-referrer |
| `TraceOwnershipIntegrationTest` | 运行轨迹按归属隔离：Bob 读 Alice 的运行返回 403、列表中不出现他人运行、diff 越权 403、未知 runId 返回 404 |
| `FileSystemProjectRepositoryTest` | 原子写无 `.tmp` 残留、重启可恢复、**没有 ownerId 的历史 JSON 能读入并回填归属** |
| `LoginRateLimiterTest` | 登录失败超阈值被拒、成功清零、IP 维度挡用户名遍历 |
| `DependencyPolicyTest` | 依赖白名单：正常 semver 放行，`file:`/`git:`/http 直链/本地路径等逃逸向量全部拒绝 |
| `BuildSandboxServiceTest` | 超时硬杀子进程（异步读流不阻塞 waitFor）、路径逃逸拒绝、磁盘配额 |
| `RunTraceStoreTest` | 服务重启后遗留 RUNNING 任务改判 TERMINATED，不留虚假成功 |
| `SessionAuthInterceptorTest` | 会话优先、共享口令兼容、fail-closed、ThreadLocal 身份清理 |
| `CodeCanvasEvalHarnessTest` | 100 案例离线评测：规划/变更集/门禁三态判定，报告落盘 `evals/reports/` |

其中 `AgentOrchestrationTest` 用了一个"第一次生成故意返回坏代码"的提供方替身，
把自检闭环当成可断言的行为而不是靠人工观察。

---

## 虚拟线程：对照实验

`backend/tools/VirtualThreadBench.java` 是一个单文件可执行工具，不需要编译：

```bash
$JAVA_HOME/bin/java backend/tools/VirtualThreadBench.java 400 60   # 400 个任务，每个阻塞 60ms
```

它把变量隔离出来——两组执行**完全相同**的阻塞任务，唯一差别是调度它们的执行器。
用 `Thread.sleep` 而不是真调模型，是为了可复现且不花钱；
真实模型调用动辄等待数秒，虚拟线程的优势只会更明显。

实测（同一台机器，400 个任务 × 60ms 阻塞，有界池大小 16）：

| 执行器 | 墙钟 | 平台线程峰值 | 实际并发度 |
|--------|------|-------------|-----------|
| **虚拟线程（JDK 21）** | **84 ms** | 33 | **286 / 400** |
| 有界平台线程池（JDK 21） | 1554 ms | 16 | 15.4 / 400 |
| 有界平台线程池（JDK 17） | 1550 ms | 16 | 15.5 / 400 |

**同一批任务，虚拟线程快 18.5 倍**；承载 12 倍的并发度只用了 2 倍的平台线程。
有界池的并发上限就是池大小（16），超出的任务只能排队——这正是"阻塞 IO 场景"的典型瓶颈。

线上实际生效的线程模型可以直接查：`GET /api/config` 的 `executor` 字段会返回
`虚拟线程（Java 21.0.12）`，带上真实版本号，不用猜。

---

## 可观测性

生产环境「线上挂了怎么知道、是哪次请求、卡在哪个阶段」的最小可用底座：

- `TracingFilter`（Servlet 最高优先级过滤器）为每个 HTTP 请求分配 `traceId`，写入日志 MDC 与响应头 `X-Trace-Id`；
- 所有入口——含被 `ApiKeyInterceptor` 拒绝的无密钥请求——的 `method / path / status / ms` 都会被结构化记录；
- 可按 `traceId` 在日志中串联一次完整调用链，后续可无缝接入 Prometheus / Loki 做指标聚合与链路追踪；
- Agent 层面另有**执行轨迹**（C3）：每次生成的事件级落盘 + 前端回放与双运行 diff，
  覆盖"HTTP 入口 → 编排阶段 → 工具调用"的完整可观测视图。

---

## 已知边界

- 多文件项目模板目前只覆盖 **HTML 与 React（Vite）** 两种技术栈，暂不扩展 Vue 或后端生成
- **当前只有 iframe 隔离，容器沙箱未实现**（`DockerSandboxExecutor.available()` 恒 false、
  `prepare()` 抛异常）；`sandbox/build/` 受限构建组件**没有生产调用方**，只有测试引用
- **发布页与平台同源**，只靠 CSP 纵深防御；真正的隔离需要独立域名承载（见「发布与分享」）
- 运行时验证依赖无头浏览器环境，未安装时如实报告 SKIPPED 并给出原因（不伪装通过）；
  验证期间已拦截全部网络请求（只放行 `data:`/`blob:`/`about:`），生成页无法借验证器发 SSRF
- 数据存在本地 `codecanvas-data/`；用户身份与配额已在应用层落地（C7），但会话与
  任务存储仍是单机文件，多实例部署需要外置存储
- 存量（升级前）项目在启动时统一回填归属到 `anonymous`（共享口令命名空间），
  可用 `codecanvas.auth.legacy-owner` 指定归属账号；回填前创建的项目不会被划给任何登录用户
- 版本快照按全文存储，文件多时应改为增量 diff
- 版本卡片上的"自检修复 N 次"统计的是**静态校验**触发的重试次数；
  运行时错误触发的修复走的是另一条路径，目前没有单独计数（界面文案上容易混淆，待补）

---

## 后续方向

1. 容器级沙箱隔离（Docker `--network none`）落地，替换进程级方案的最后一层风险
2. 把路由决策与成本台账持久化（目前是进程内累计、重启归零），据此做路由参数的离线回测
3. ReAct 分支的 A/B 实测数据回填：`docs/react-ab.md` 已备好方法论与取数表，
   需在部署环境跑真实模型积累样本后填入对比结论

---

## License

[MIT](LICENSE)

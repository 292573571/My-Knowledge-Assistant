# 识海学习助手前端

Vue + Vite 实现的统一学习工作台，支持多层级工作空间、知识库文档管理、普通 RAG 问答、主题教学、CHECK/PRACTICE、LLM Wiki 知识页、知识图谱、SSE 断点续传、回答路由、来源引用、Markdown 渲染和服务端会话历史。

## 本地校验

```bash
yarn lint        # ESLint（flat config，只开 essential，先拦真错误）
yarn test        # Vitest（纯函数 + 组件契约，当前 55 例）
yarn build
```

CI 会依次跑 `lint → test → build`，任一失败即中断。

> 说明：`vitest.config.mjs` 里固定了 `pool: 'vmThreads'`。本机沙箱环境下
> forks/threads 池的 worker 起不来（tinypool 握手超时），vmThreads 可直接运行。
> 若在普通环境里觉得慢，可以临时改回默认池。

## 截图

当前仓库未提交截图文件。建议后续将页面截图放到：

```text
docs/screenshots/workbench.png
```

并在这里引用：

```md
![Personal AI Workbench](docs/screenshots/workbench.png)
```

## 功能

### 公开落地页与认证

- 未登录时展示公开落地页：核心能力、使用流程、开始使用入口和备案信息
- 登录支持「邮箱或管理员账号 + 密码」
- 邮箱注册 + 邮件验证码（含发送验证码、邮箱格式校验）
- 登录态失效由请求层统一处理（见文末「常见问题」）

### 工作空间

- 顶栏切换当前空间：个人空间、组织根空间及其下属团队、公共知识源（按组织树分组展示）
- 空间管理（WorkspaceManager）：
  - 创建团队空间；SUPER_ADMIN 可创建组织根空间，ADMIN 可创建公共知识源
  - 成员添加 / 移除、角色调整（VIEWER 查看者、EDITOR 编辑者）
  - 空间审计事件（仅空间 owner 可见）
- 切换空间后，问答、文档、Wiki、学习记录、维护范围均随之切换

### 首页（工作台概览）

- 概览指标：本空间文档数与切片数（含处理中文档）、检索链路状态、近 7 天问答量与带出处比例、当前对话模型
- 「继续学习」入口，直达最近一条学习记录
- 上手进度清单、常用入口、四步上手、概念说明与 FAQ
- 「重看交互引导」可重新触发 OnboardingTour

### AI 学习助手

- 五种模式：自动判断、直接回答、主题教学、复习模式、实践模式
- 主题教学下的「检查你的理解」与「实践任务」作答、提交评分与学习进度面板
- 教学模式与 RAG 问答共用时效判定：时效性问题自动联网并注入教学 prompt，无需手动开关；教学模式的纯追问（「还有吗」「然后呢」「这支股票」）会借用会话历史里最近一条时效问题作为搜索词，历史里借不到就保持不联网
- 会话列表：新建、切换、删除，历史持久化在 PostgreSQL
- 输入框左下角统一「+」按钮：点开圆角卡片菜单，「截图提问」上传截图、「模式」与「模型」展开子面板选择（模型可搜索）；选中项打勾，Enter 发送 / Shift+Enter 换行，支持停止生成
- 联网搜索由后端按问题自动判定（时效性/评价类问题自动联网，本地文档与代码问题仍读知识库），界面不再提供手动开关
- 截图问答：`Ctrl+V` 粘贴、拖拽或点「+ → 截图提问」上传 PNG/JPEG（最多 3 张、单张 10MB），后端 OCR 后随消息发送；识别失败会就地提示
- 字数实时统计；内容较长时提示「发送后会自动压缩（保留开头与结尾）」，避免用户误以为内容被静默丢弃
- 空态展示精选学习路径与「AI 灵感流」推荐问题
- SSE 流式输出、断点续传、EOF 异常检测、停止生成、组件卸载取消、重新生成
- `route` / `source_reset` / `source` 事件控制引用展示，联网搜索与模型兜底不显示本地 PDF 来源
- Sources 按文件分组、Tool Calls 逐步展示，均可点击展开
- Markdown 渲染、代码高亮、结构化错误提示与请求 ID
- 回答反馈：点赞 / 点踩（可填原因）
- 消息级沉淀：保存为知识笔记（原文照存）或「AI 整理为知识页」（提炼为结构化 Wiki 草稿）

### 学习记录

- 月历视图与学习统计（记录数、最近更新）
- 最近学习记录列表与详情阅读
- 每日笔记编辑、暂存
- 「保存为正式笔记」提升为正式知识资产

### 知识库

顶部为两个子视图：

- **文档库**：上传（Markdown、TXT、HTML、DOCX/DOC、XLSX/XLS、PPTX/PPT、CSV、JSON、XML、RTF、ODT、PDF、PNG、JPEG）、可见性切换、内容预览、源文件下载、删除、失败任务重试、任务批次查看
- **文档库 · 知识体检**：孤儿索引、缺失源文件、重复副本检测与清理（危险操作需二次确认）
- **文档库 · AI 沉淀**：单篇文档生成知识笔记草稿，确认后入库
- **知识笔记（LLM Wiki）**：新建 / 导入为草稿 / 编辑 / 删除、Markdown 编辑与 `[[链接]]`、搜索、预览
- **知识笔记 · 图谱**：知识图谱可视化（按需加载，节点可跳转页面）
- **知识笔记 · 批量沉淀**：把已有文档批量生成知识页，已沉淀的跳过、失败逐篇隔离、带进度
- **知识笔记 · 知识体检**：断链、孤立页、待核实、矛盾四类问题报告（只报告不改页面）

### 全局搜索

- 顶栏全局搜索，输入 ≥2 字符即检索
- 结果可直达具体文档或知识笔记（含跨视图 URL 状态恢复）

### 个人资料

- 头像上传与展示、昵称修改、手机号维护
- 修改密码、退出登录（二次确认）

### 管理后台

- **用户管理**（ADMIN / SUPER_ADMIN 可见）：用户列表、账号/名称搜索；SUPER_ADMIN 可调整角色，普通 ADMIN 只读
- **系统维护**（ADMIN / SUPER_ADMIN 可见）：
  - 维护工具：索引维护（增量同步、索引重建）、服务器资料导入（单文件或整目录）；「任务监控」「数据备份」目前标注为即将推出
  - 检索诊断：召回过程与分数查看
  - 模型管理（仅 SUPER_ADMIN）：全局模型池、默认模型、启用状态
  - 日志中心：运行日志 + 审计日志，支持清理
- **模型配置**（所有登录用户）：我的对话模型增删改，配置 Base URL、API Key、温度、Top P、最大输出 Token、超时与备用模型

### 悬浮 Agent

- 普通用户为「智能客服」，管理员为「系统管家」
- 系统管家可查询系统状态，写操作需用户确认后执行，并显示后台任务进度

### 通用体验

- HttpOnly Cookie 会话认证，浏览器 JavaScript 不接触 Token
- 统一鉴权失败处理：HTTP 401 清理登录态并回登录页，HTTP 403 只提示权限不足、不强制退出
- 响应式布局：移动端抽屉式主导航与会话列表
- Toast 提示、确认弹窗（ConfirmDialog，含焦点管理）、新手交互引导（OnboardingTour）

## 本地启动

安装依赖：

```bash
yarn install --frozen-lockfile
```

启动开发服务：

```bash
yarn dev
```

默认前端地址：

```text
http://localhost:5173
```

构建生产包：

```bash
yarn build
```

以上命令必须在 `frontend/` 目录执行。项目根目录没有 `package.json`，不能直接运行 `npm run build`；从仓库根目录执行时请用：

```bash
yarn --cwd frontend install --frozen-lockfile
npm --prefix frontend run build
```

预览生产包：

```bash
yarn preview
```

### 产物校验

`frontend/dist/` 已被 gitignore，构建产物不入库。上线后校验前端是否真的更新，**不能只看 HTTP 200**：nginx 的 SPA fallback 会对不存在的 `/assets/*` 返回 `index.html`（状态码仍是 200）。正确做法是比对内容哈希：

```bash
shasum -a 256 dist/index.html dist/assets/index-*.js
# 与线上
curl -s http://<host>/assets/index-xxx.js | shasum -a 256
```

两边的 `index.html` 与主 JS 哈希都一致，才算发版成功。

## 后端代理

Vite 开发服务器会把 `/api` 代理到后端：

```js
// vite.config.mjs
proxy: {
  '/api': {
    target: 'http://localhost:8080',
    changeOrigin: true
  }
}
```

请确保后端服务运行在：

```text
http://localhost:8080
```

## 接口说明

### 统一学习助手

前端实际使用的是流式接口（普通回答与主题教学共用）：

```http
POST /api/learning-assistant/sessions/{sessionId}/messages/stream
Accept: text/event-stream
```

断点续传时附加 `?streamId=...&resumeFrom=<lastEventId>`，并带 `Last-Event-ID` 请求头。

请求体：

```json
{
  "workspaceId": "personal-1",
  "message": "MCP 是什么？",
  "mode": "AUTO",
  "userLevel": "BEGINNER",
  "modelId": null,
  "clientRequestId": "request-001"
}
```

`mode` 取值为 `AUTO`、`CHAT`、`GUIDED`、`REVIEW`、`PRACTICE`。

流结束后，前端使用终止事件里的汇总结果渲染消息；后端也保留了非流式的 `POST .../messages`，但前端未调用。

### 非流式 RAG 问答

旧版 RAG 接口仍可用于兼容和调试：

```http
POST /api/rag/chat
```

请求：

```json
{
  "conversationId": "default",
  "workspaceId": "personal-1",
  "message": "MCP 和 Tool Calling 有什么区别？"
}
```

响应：

```json
{
  "answer": "...",
  "sources": [
    {
      "file": "mcp.md",
      "chunkIndex": 2,
      "snippet": "MCP 是一种协议...",
      "score": 0.86
    }
  ],
  "route": "LOCAL_KNOWLEDGE",
  "retrievalDebug": []
}
```

### SSE 流式聊天

> **注意**：`/api/workbench/chat*` 是 legacy 入口，本前端仓库**已不再调用**；
> 实际使用 `POST /api/learning-assistant/sessions/{id}/messages/stream`。
> 下面保留该接口说明仅供对接旧客户端时参考。

流式接口调用：

```http
POST /api/workbench/chat/stream
Content-Type: application/json

{"conversationId":"default","mode":"rag","message":"..."}
```

工作台 SSE 前端监听事件（事件是否出现取决于回答路径）：

```text
start
tool_call_start
tool_call_result
token
route
source_reset
source
done
error
```

`route` 的取值为 `LOCAL_KNOWLEDGE`、`WEB_FALLBACK`、`MODEL_FALLBACK` 或 `NO_KNOWLEDGE`。只有 `LOCAL_KNOWLEDGE` 回答会展示最终通过校验的本地知识库来源；其他路由会清空本地来源。`source_reset` 用于覆盖旧来源，防止当前回答无引用时继续显示上一条回答的来源。

统一学习助手的断点续传 SSE 还会发送 `session` 和 `stream_init` 事件，并通过 `streamId` 与 `Last-Event-ID` 支持断线重连。两条流式链路都遵循先输出正文、再发送最终路由和来源的规则。

`token` 事件示例：

```text
event: token
data: {"text":"MCP"}
```

`source` 事件示例：

```text
event: source
data: {"file":"mcp.md","chunkIndex":2,"snippet":"MCP 是一种协议...","score":0.86}
```

`tool_call_start` 事件示例：

```text
event: tool_call_start
data: {"toolName":"read_file","arguments":{"path":"mcp.md"}}
```

`tool_call_result` 事件示例：

```text
event: tool_call_result
data: {"toolName":"read_file","success":true,"durationMs":300,"resultPreview":"..."}
```

`done` 事件示例：

```text
event: done
data: {}
```

流式请求通过 `fetch` 读取 `text/event-stream`，身份由 HttpOnly Cookie 携带。Token 和完整问题不会出现在 URL 中。

## 工作空间与学习记录

学习记录页面的请求都绑定当前工作空间。以下接口必须通过查询参数提供 `workspaceId`，服务端会先校验访问权限，再只处理该空间的记录：

```text
GET    /api/learning-records?workspaceId=<workspaceId>
GET    /api/learning-records/teaching-progress?workspaceId=<workspaceId>
GET    /api/learning-records/{date}?workspaceId=<workspaceId>
PUT    /api/learning-records/{date}?workspaceId=<workspaceId>
DELETE /api/learning-records/{date}?workspaceId=<workspaceId>
POST   /api/learning-records/{date}/promote?workspaceId=<workspaceId>
```

提升正式笔记时，请求体可携带当前页面编辑后的内容：

```json
{
  "content": "整理后的学习记录内容"
}
```

`workspaceId` 不应从用户可编辑的 Markdown 内容中信任。客户端只提交当前工作空间标识，记录和正式笔记的 workspace 归属由服务端校验并写入。

## 前端状态持久化

会话和消息以 PostgreSQL 为唯一持久数据源；浏览器 `localStorage` 不保存 Token、聊天内容或知识库资料。

## 目录结构

```text
frontend/
├── index.html                Vite 入口页
├── public/
│   ├── favicon.ico
│   └── brand/                品牌图（顶栏与公开页 logo）
├── vite.config.mjs           /api 代理、构建配置
├── vitest.config.mjs         Vitest（固定 vmThreads 池）
├── eslint.config.mjs         ESLint flat config
├── package.json / yarn.lock
├── dist/                     构建产物（gitignore，不入库）
└── src/
    ├── api/                     18 个 API 模块：认证、工作空间、文档、RAG/学习助手、
    │                            学习记录、Wiki 页面、知识图谱、模型配置、用户/用量、
    │                            全局搜索、反馈、日志、系统状态、系统 Agent、
    │                            统一错误解析（apiError.js）
    │                            注：teachingAgentApi.js 为旧教学接口，当前无组件引用
    │                            （已由 learningAssistantApi 取代）
    ├── components/              页面与业务组件（29 个），主要分组：
    │                            - 对话：LearningAssistantPage / ChatInput / ChatMessage /
    │                              ConversationSidebar / SourcePanel / ToolCallPanel
    │                            - 知识：KnowledgeBase / DocumentPanel / DocumentContentDialog /
    │                              KnowledgeHealth / RetrievalDebug / GraphView / WikiPages
    │                            - 空间与账号：WorkspaceManager / AuthPage / UserProfile /
    │                              UserManagement / ModelConfig
    │                            - 学习与首页：LearningRecords / HomePage
    │                            - 其它：AgentChatPanel / SupportAgentPanel / FloatingAgentChat /
    │                              GlobalSearch / SystemMaintenance / ToastContainer /
    │                              ConfirmDialog / OnboardingTour / LoadingDots
    ├── composables/
    │   └── useDialogFocus.js    弹窗焦点管理
    ├── styles/
    │   └── main.css
    ├── utils/
    │   ├── markdown.js             Markdown 渲染与净化
    │   ├── sources.js              来源去重与展示格式化
    │   ├── clientErrorReporter.js  客户端错误上报
    │   └── uuid.js                 请求 ID 生成
    ├── App.vue                  全局壳层：登录态、工作空间、路由状态、鉴权失败跳转
    └── main.js
```

统一助手组件只在当前工作空间下加载会话。会话元数据、消息和教学待办由后端恢复，浏览器不把聊天内容写入 `localStorage`。旧版双轨聊天入口已经移除，不再作为前端入口。

## 常见问题

如果页面显示请求失败，请检查：

- 后端是否启动在 `localhost:8080`
- Vite dev server 是否正在运行
- 后端是否实现当前模式对应接口
- SSE 接口是否返回标准 `text/event-stream`

前端请求层已统一处理鉴权失败：HTTP 401 会清理登录态并返回登录页，HTTP 403 只提示权限不足，不会强制退出登录。拦截逻辑集中在 `src/api/apiError.js`（解析响应时派发 `AUTH_UNAUTHORIZED_EVENT`），`App.vue` 负责实际的状态清理与跳转；只有「已登录后会话失效」才弹登录页，页面首次加载时 `/api/auth/me` 的 401 仅视为未登录，不弹窗。

如果 `/api/learning-assistant/sessions/{sessionId}/messages/stream` 返回 404，说明前后端版本不一致；请确认后端已包含统一学习助手接口。

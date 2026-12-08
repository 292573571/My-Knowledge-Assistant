# 识海学习助手前端

Vue + Vite 实现的统一学习工作台，支持多层级工作空间、知识库文档管理、普通 RAG 问答、主题教学、CHECK/PRACTICE、LLM Wiki 知识页、知识图谱、SSE 断点续传、回答路由、来源引用、Markdown 渲染和服务端会话历史。

## 本地校验

```bash
yarn lint        # ESLint（flat config，只开 essential，先拦真错误）
yarn test        # Vitest（纯函数 + 组件契约，当前 43 例）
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

### 对话与教学

- 左侧会话列表、中间对话区和右侧学习进度面板
- 新建、切换、删除会话；会话历史保存到 PostgreSQL
- 普通回答和主题教学统一使用 `/api/learning-assistant` 接口
- SSE 事件输出、断点续传、EOF 异常检测、停止和组件卸载取消
- `route`、`source_reset` 和最终 `source` 事件控制引用展示，联网搜索和模型兜底不会显示本地 PDF 来源
- Sources 与 Tool Calls 逐步展示、点击展开
- Markdown 渲染、代码高亮、结构化错误提示和请求 ID
- 回答反馈（点赞/点踩）与浮动 Agent 对话入口

### 工作空间与知识库

- 个人 / 团队 / 组织多层级工作空间，支持切换、成员与权限管理
- 文档上传、解析状态跟踪、文档内容预览
- 检索诊断面板（RetrievalDebug），可查看召回过程与分数
- 全局搜索（GlobalSearch）
- 学习记录、教学进度与「提升为正式笔记」

### LLM Wiki 与图谱

- Wiki 页面列表、编辑与 `[[链接]]` 关系
- 问答一键沉淀为知识页草稿（`POST /api/wiki-pages/draft-from-chat`）
- 批量沉淀（`POST /api/wiki-pages/batch-ingest`）与任务进度轮询
- 知识体检（`POST /api/wiki-pages/lint`）：断链、孤立页、过时、矛盾
- 知识图谱可视化（GraphView）

### 管理后台

- 模型配置（超管管理 EMBEDDING 模型与池默认，用户管理自有 CHAT 模型）
- 用户管理、用量统计、系统维护

### 通用能力

- HttpOnly Cookie 会话认证，浏览器 JavaScript 不接触 Token
- 统一鉴权失败处理：HTTP 401 清理登录态并回登录页，HTTP 403 只提示权限不足、不强制退出
- Toast 提示、确认弹窗（ConfirmDialog，含焦点管理）与新手引导（OnboardingTour）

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

普通回答和主题教学统一调用：

```http
POST /api/learning-assistant/sessions/{sessionId}/messages
```

请求：

```json
{
  "workspaceId": "personal-1",
  "message": "MCP 是什么？",
  "mode": "AUTO",
  "userLevel": "BEGINNER",
  "clientRequestId": "request-001"
}
```

响应：

```json
{
  "answer": "...",
  "mode": "CHAT",
  "route": "LOCAL_KNOWLEDGE",
  "sources": []
}
```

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
src/
├── api/                     18 个 API 模块：认证、工作空间、文档、RAG/学习助手、
│                            学习记录、Wiki 页面、知识图谱、模型配置、用户/用量、
│                            全局搜索、反馈、系统 Agent 与统一错误解析（apiError.js）
├── components/              页面与业务组件（29 个），主要分组：
│                            - 对话：LearningAssistantPage / ChatInput / ChatMessage /
│                              ConversationSidebar / SourcePanel / ToolCallPanel
│                            - 知识：KnowledgeBase / DocumentPanel / DocumentContentDialog /
│                              KnowledgeHealth / RetrievalDebug / GraphView / WikiPages
│                            - 空间与账号：WorkspaceManager / AuthPage / UserProfile /
│                              UserManagement / ModelConfig
│                            - 学习：LearningRecords / HomePage / InfoPanel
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

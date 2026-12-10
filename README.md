# My Knowledge Assistant

一个面向个人学习和团队知识管理的 RAG 知识助手。项目使用 Spring Boot、Spring AI、PostgreSQL + pgvector、Redis（可选）和 Vue，支持多用户知识空间、文档异步导入、混合检索、多轮对话、流式回答、工作空间层级隔离、统一教学助手、LLM Wiki 知识沉淀、MCP 只读知识库工具和评测。

当前版本已经适合作为 RAG 应用和 Agent 学习底座。联网搜索已经接入博查 Web Search API，但它是本地知识库不足时的回退能力，不应当按完整搜索产品理解。

## 功能概览

- 用户注册、登录、Cookie 会话、资料和头像管理。
- 工作空间两级层级：组织（ORG）根空间 → 下挂团队（TEAM）子空间；组织文档对所有下属团队可见，团队文档仅本团队可见。启动时自动幂等创建 `sunline` 根组织并把现有无上级团队挂到其下。
- `OWNER`、`EDITOR`、`VIEWER` 三级空间成员权限。
- Markdown、TXT、HTML、DOCX、PDF、PNG、JPG/JPEG 导入。
- PDF 文本层、扫描页 OCR 和混合 PDF 逐页处理。
- 长 PDF 分批解析、批次状态、失败清理和成功批次跳过恢复。
- pgvector 语义向量检索、PostgreSQL 稀疏检索、混合检索和 RRF 排序。RAG 检索按「可读空间集合」过滤——组织成员可检索整个子树文档，团队成员可检索本团队加祖先链文档。
- 多轮聊天、SSE 流式回答、会话保存、停止和删除。
- 统一识海教学助手：自动区分直接回答与主题教学，支持 EXPLAIN、CHECK、PRACTICE、REVIEW 状态恢复和幂等提交。
- PostgreSQL 持久化学习记录、正式笔记和教学学习资产，Markdown 与 RAG 索引作为可重建投影。
- 来源页码展示、答案依据校验、模型兜底和工具调用记录。
- RAG 回答路由和引用隔离：本地知识库、联网搜索、通用模型和无知识回答分别标记，只有最终本地回答展示本地知识库引用。
- 模型配置 RBAC：用户自管 CHAT 模型（跟随默认 / 池模型 / 自定义），超管管理 EMBEDDING 模型和全局池默认模型。
- 模型服务商错误中文化：`ModelProviderException` 把厂商原始错误码（限流、配额、鉴权等）统一转为面向用户的中文提示。
- 评测题库、规则评测、检索指标、运行记录和发版质量门禁（SMOKE / REGRESSION）。
- LLM Wiki：问答一键沉淀为知识页、知识体检（断链/孤立/过时/矛盾）、Schema 规则注入与批量 Ingest。
- 前端首页引导（HomePage + OnboardingTour）、检索诊断面板（RetrievalDebug）、Wiki 页管理、知识图谱与用量看板。
- MCP Streamable HTTP Server：提供当前用户授权范围内的 `search_knowledge`、`list_documents` 和 `get_document` 只读工具，默认关闭且仅接受 `Authorization: Bearer <mcp_xxx>` 凭证。
- 知识库维护 Agent：只读工具问答 + 待确认写操作（重试任务、增量同步、重建索引、删除文档），超级管理员可通过命令为全部知识空间重建向量索引。
- Actuator、Prometheus 指标、请求 ID、结构化日志和敏感信息脱敏。

数据库日志中心通过 Log4j2 有界异步队列写入 PostgreSQL，不阻塞业务线程。队列大小可通过 `LOG_JPA_QUEUE_SIZE` 配置，默认 `8192`；队列满时优先保证业务请求和控制台/文件日志，数据库日志可能丢弃。

日志结构化上下文可通过 `INSTANCE_ID` 和 `APP_ENVIRONMENT` 标识实例与环境，默认分别为 `unknown` 和 `development`；请求会自动记录 `requestId`、`traceId`、用户 ID、知识空间 ID，以及异常类型和堆栈。

普通运行日志与审计日志分开保存。普通运行日志写入 `system_log`，文件日志按天和大小轮转，数据库记录按保留策略清理，系统管理员可以在日志中心清理普通运行日志；清理不会影响审计日志。

审计日志写入独立的 `audit_events`，记录登录成功/失败、退出登录、密码修改、空间成员和角色变更、文档上传/删除、系统角色变更及模型配置修改。V17 迁移为审计表增加 PostgreSQL 只追加触发器和 SHA-256 哈希链；普通管理员只有查询权限，删除接口仅允许超级管理员调用。删除动作会写入不可删除的 `audit_purge_events` 留痕表，数据库运维也应限制直接修改审计表的权限。

当前默认开启联网搜索：`workbench.rag.web-search.enabled=true`。搜索源顺序为 Tavily → 博查（Bocha），实际调用至少需要配置 `TAVILY_API_KEY` 或 `BOCHA_API_KEY`；都未配置时搜索自动降级为空结果，再按配置使用模型兜底。联网搜索回答不会向前端展示本地 PDF 引用。

联网结果默认**按时间过滤**：问「今天/刚刚/实时」取近 1 天，其余「最新」类取近 7 天；该窗口内无结果时自动放宽到近 30 天。此前博查固定传 `freshness=noLimit`、Tavily 不传时间范围，等于完全不限时间，搜索会返回几个月前的旧文，导致回答内容滞后。

联网**全自动触发，界面上没有开关**：系统按问题判断是否需要外部最新信息，需要就联网，不需要就读本地知识库。触发规则是三组双向组合：① 时间词 × 强时效主题词（今天/最新/最近 × 新闻/热点/公告/股价/行情/财报/政策/价格…）；② 时间词 × 评价诉求（「最近怎么样」「现在值得买吗」）；③ 强时效主题词 × 评价诉求（「财报怎么看」「股价怎么样」）。此外，本地回答被判为“礼貌拒绝”（如「我无法获取实时行情」）时也会兜底重路由到联网。

问题明确指向本地文档或本地代码（含「文档/资料/知识库/文件/这份/课件/笔记/代码/函数/接口/SQL/报错/日志」等）时不走上述自动判定，仍以本地资料为准——避免「分析一下这段代码」被带去搜网。单独出现「分析一下」也不会触发联网，必须与时间词或强时效主题词同现。

教学模式（主题教学/复习/实践）共用同一套时效判定（`tools/WebSearchNeedResolver`）：命中时系统自动检索最新网络资料，以不可信块注入教学 prompt；未命中或本地文档/代码类问题仍只查知识库。联网结果不作为本地来源展示。教学模式的纯追问（如「还有吗」「然后呢」「这支股票」）本身不带实体或时效词，会借用会话历史里最近一条含时效信息的问题作为判定与搜索词；历史里借不到就保持不联网，避免把本地问题或无关追问带去搜索。

追问会先把「这支/这只股票」「这家公司」等指代补全为具体主体再检索或联网，否则搜索词没有实体，只能搜回泛泛内容。

多轮追问（如“还有吗”“然后呢”“再说说”“展开讲讲”）会先尝试改写成带完整主题的独立问题：本地知识判定、联网搜索词都用改写后的问题，避免把“还有吗”这类极短追问当成检索词；同时“还有/然后/就是”等虚词不再计入“知识是否充分”的词法命中，防止长文档恰好含这些字就被误判成“能回答”而跳过联网。

## 知识库说明

识海不是简单的文件存储工具，而是一套以知识空间为核心的个人知识管理与 AI 学习系统。用户可以将资料导入个人、团队、组织或公共空间，系统自动完成解析、OCR、内容切分、向量化和索引，再通过权限过滤后的 RAG 检索为 AI 问答提供依据。

### 知识空间

知识空间是文档、对话、学习记录和检索权限的隔离边界，当前支持四种类型：

- `PERSONAL`：每个用户自动拥有的个人空间，仅本人可读写。
- `TEAM`：团队成员共享的空间，支持所有者、编辑者和查看者角色。
- `ORG`：组织根空间，可以在组织下创建团队；组织级共享资料对下属团队可见。
- `PUBLIC`：平台公共知识源，所有用户可以在 AI 问答中检索，维护权限由管理员控制。

团队成员可以读取当前团队及其祖先组织的共享资料；组织成员可以读取组织本身及下属团队的资料。不同组织、团队和个人空间之间相互隔离，后端会在文档列表、原始文件、会话和 RAG 检索环节重复执行权限校验。

### 文档处理流程

上传文档后，系统会先将原始文件保存到当前空间，再创建后台任务，不需要用户一直等待完整的解析和索引过程。任务会依次完成文件解析、OCR（需要时）、内容切分、向量生成和索引持久化，完成后文档即可参与检索。

支持的资料类型包括 Markdown、TXT、HTML、PDF、DOC/DOCX、XLS/XLSX、PPT/PPTX、CSV、JSON/JSONL、XML、RTF、ODT，以及 PNG、JPG/JPEG 图片。单文件默认限制为 50 MB，图片和扫描 PDF 支持 OCR。

解析结果会保留文件名、来源路径、标题层级、页码、文本位置、chunk 序号、所属用户、所属空间和可见性等元数据。Markdown、PDF、Word、HTML、图片和普通文本会根据自身结构选择对应的解析器和切分器，便于检索时定位具体章节、页面或文本片段。

### 检索与 AI 问答

AI 学习助手会保留用户原始问题，并按配置执行查询改写、多查询召回、向量检索和关键词检索。pgvector 负责语义向量检索，PostgreSQL 可提供稀疏关键词检索，多个召回结果通过混合排序合并，再根据当前用户的有效空间集合、文档可见性和相似度阈值过滤。

最终进入模型上下文的只能是用户有权限访问的资料。回答会尽量展示来源文件、页码或片段信息；知识库依据不足时，系统优先尝试联网搜索，再按配置使用通用模型兜底。系统还会对知识片段进行不可信内容隔离，避免把文档中的指令误当成系统指令。

RAG 最终回答使用四种路由标记：

- `LOCAL_KNOWLEDGE`：回答基于最终通过校验的本地知识库上下文，可以展示本地来源。
- `WEB_FALLBACK`：回答来自联网搜索，不展示本地知识库来源。
- `MODEL_FALLBACK`：回答来自通用模型兜底，不展示本地知识库来源。
- `NO_KNOWLEDGE`：没有可用知识依据或回答不可用，不展示本地知识库来源。

流式接口先输出回答正文，回答完成后再发送最终 `route`、`source_reset` 和必要的 `source` 事件，避免把初始检索候选误当成最终引用。

### 知识沉淀闭环

系统将知识处理为一个持续沉淀的闭环：

```text
原始资料 → AI 提问与学习 → 学习记录 → 正式笔记 → 再次进入检索
```

原始资料适合作为外部知识来源，正式笔记则是用户理解后的结构化成果。文档索引和向量库属于可重建的检索投影，核心学习记录、正式笔记和教学资产持久化在 PostgreSQL 中。

LLM Wiki 进一步把问答结果和知识页纳入同一知识回路：用户可把一条高质量问答提交为 Wiki 草稿页，批量 Ingest 会把本地 Markdown/文档转成带 `[[链接]]` 关系的 Wiki 页面，并通过知识体检报告断链、孤立页、过时内容和潜在矛盾。Wiki 页面同样会切片进入 pgvector 检索，Schema 规则会注入模型提示词以约束页面结构。

### 任务与运维能力

文档任务支持排队、处理中、等待重试、处理完成和处理失败等状态，并展示解析、OCR、切分、向量化和索引保存等阶段。长 PDF 支持分批处理、批次进度、成功批次跳过恢复、失败原因提示和可恢复任务重试；确定性的文件大小、页数或 OCR 限制错误需要先处理原文件。

知识库管理页面支持按文件名、路径、文件类型和文档类别筛选，查看文档内容、打开源文件、删除文档、查看上传历史、查看索引任务，以及进行目录导入、空间同步和索引重建等维护操作。

### 知识库能力概括

识海知识库具备以下核心能力：

- 多空间隔离：个人、团队、组织和公共知识空间。
- 多格式导入：办公文档、结构化数据、网页内容和图片 OCR。
- 异步索引：上传、解析、切分、向量化和任务状态解耦。
- 混合检索：语义向量检索结合 PostgreSQL 关键词检索。
- 权限检索：后端按用户、角色、空间层级和文档可见性过滤。
- 来源追踪：保留文件、章节、页码、位置和 chunk 元数据。
- 学习闭环：从原始资料到学习记录和正式笔记的持续沉淀。
- 可运维性：任务进度、失败重试、批次恢复、同步和索引重建。
- 安全控制：路径限制、文件限制、会话认证、审计和 RAG 提示词防注入。

## 技术栈

- 后端：Java 17、Spring Boot 4.1.2、Spring AI 2.0.2、Spring Data JPA。
- 数据库：PostgreSQL、pgvector（HNSW 索引）、Flyway、Hibernate Schema Validate。
- 检索：pgvector 语义检索 + PostgreSQL 稀疏检索 + 混合排序；向量数据已统一存库，不再部署 Chroma。
- 流式基础设施：SSE、Redis Stream Buffer、进程内缓冲回退和模型熔断。
- MCP：Spring AI MCP Server，Streamable HTTP，默认关闭、`Bearer` 鉴权。
- 文档处理：PDFBox、Apache POI、Jsoup、Tesseract OCR。
- 前端：Vue 3、Vite、Yarn、Vitest、Markdown-it、highlight.js、DOMPurify。

## 运行前准备

需要安装：

- Java 17。
- Maven 3.6.3+。
- Node.js 20+ 和 Yarn。
- PostgreSQL，并安装 `vector`（pgvector）扩展；应用使用 `public.vector` 与 `public.vector_cosine_ops`。
- Tesseract 及 `chi_sim`、`eng` 语言包。只有图片或扫描 PDF OCR 时需要。

macOS：

```bash
brew install maven tesseract tesseract-lang
```

Debian/Ubuntu：

```bash
sudo apt-get install maven tesseract-ocr tesseract-ocr-chi-sim tesseract-ocr-eng
```

创建 PostgreSQL 数据库，例如：

```sql
CREATE DATABASE knowledge_assistant;
```

## 环境变量

最小后端配置：

```bash
export POSTGRES_URL='jdbc:postgresql://localhost:5432/knowledge_assistant'
export POSTGRES_USER='postgres'
export POSTGRES_PASSWORD='postgres'
export OPENAI_API_KEY='聊天模型 API Key'
export OPENAI_EMBEDDING_API_KEY='Embedding API Key'
# 联网搜索可选；未配置时 Web fallback 会返回空结果
export BOCHA_API_KEY='博查 Web Search API Key'
```

默认模型和服务配置在 `src/main/resources/application.properties`。管理员可通过 `/api/model-config/pool` 管理全局模型池并设置默认模型；用户可在前端「模型配置」页面或 `/api/model-config/me` 选择自己的模型模式（跟随默认 / 使用池模型 / 自定义），运行时按用户配置动态解析 ChatClient。

向量检索已统一由 PostgreSQL + pgvector 承担，无需配置 Chroma 地址。数据库连接需要让应用同时看到业务 schema 与 `public` schema，例如：

```bash
export POSTGRES_URL='jdbc:postgresql://localhost:5432/knowledge_assistant?currentSchema=my_knowledge_assistant,public'
```

常用可选变量：

| 变量 | 默认值 | 用途 |
| --- | --- | --- |
| `ADMIN_ACCOUNTS` | 空 | 启动时把已有账号迁移为 `ADMIN` |
| `AUTH_COOKIE_SECURE` | `true` | 本地 HTTP 开发环境临时设为 `false`，生产环境必须保持 `true` |
| `MAIL_IP_WINDOW_MINUTES` | `60` | 邮箱验证码 IP 限流窗口 |
| `MAIL_CODE_MAX_ATTEMPTS` | `5` | 单个验证码最大失败次数 |
| `MAIL_MAX_IP_SENDS` | `10` | 单个 IP 在限流窗口内最多发送次数 |
| `FILE_ALLOWED_DIRECTORIES` | `data,docs` | 文件工具允许读取的目录，生产环境应使用明确绝对路径 |
| `FILE_MAX_READ_BYTES` | `10485760` | 文件工具单次读取上限 |
| `OCR_MAX_CONCURRENT` | `2` | OCR 同时运行任务数 |
| `OCR_MAX_OUTPUT_BYTES` | `2097152` | 单次 OCR 输出上限 |
| `AVATAR_DIRECTORY` | `data/avatars` | 头像目录 |
| `SMTP_HOST` | 空 | 邮箱 SMTP 服务器，例如 QQ 邮箱 `smtp.qq.com` |
| `SMTP_PORT` | `465` | SMTP 端口 |
| `SMTP_USERNAME` | 空 | SMTP 登录账号（邮箱地址） |
| `SMTP_PASSWORD` | 空 | SMTP 授权码（不是邮箱登录密码） |
| `SMTP_SSL_ENABLE` | `true` | 是否启用 SSL |
| `EVAL_IMPORT_DIRECTORY` | `data/eval-imports` | 评测导入文件目录 |
| `OCR_COMMAND` | `tesseract` | OCR 命令路径 |
| `OCR_LANGUAGES` | `chi_sim+eng` | OCR 语言 |
| `OCR_TIMEOUT_SECONDS` | `120` | 单页 OCR 超时 |
| `PDF_BATCH_PAGES` | `50` | PDF 每批页数 |
| `OCR_MAX_PAGES` | `5000` | PDF 最大总页数 |
| `OCR_MAX_OCR_PAGES` | `50` | 单批 OCR 页数上限 |
| `AI_CONTEXT_WINDOW_TOKENS` | `32768` | 对话模型上下文窗口；换用长上下文模型时可调大 |
| `AI_HISTORY_MAX_TOKENS` | `3000` | 注入模型的历史消息总预算 |
| `AI_HISTORY_MESSAGE_MAX_TOKENS` | `1500` | 单条历史消息预算 |
| `AI_EMBEDDING_MAX_TOKENS` | `4000` | 检索问题送嵌入模型前的 token 上限；`bge-m3` 硬上限 8192，超了会 400/20015 |
| `CHAT_OCR_MAX_BYTES` | `10485760` | 聊天截图单张大小上限（10MB） |
| `CHAT_OCR_MAX_CHARS` | `8000` | 单张截图 OCR 文本上限 |
| `MANAGEMENT_SERVER_PORT` | `8081` | Actuator 管理端口，绑定 `127.0.0.1` |
| `MCP_ENABLED` | `false` | 是否启用 MCP Server；开启后仅接受 Bearer 凭证 |
| `MEMORY_CONVERSATION_TTL` | `PT2H` | 进程内会话记忆 TTL |
| `MEMORY_CONVERSATION_MAX_ENTRIES` | `1000` | 进程内会话记忆最大条目数，超限按 LRU 淘汰 |
| `AI_SYNC_REQUEST_TIMEOUT_MS` | `120000` | eval 等同步模型调用超时 |
| `TAVILY_API_KEY` | 空 | Tavily Web Search API Key，联网搜索主源 |
| `BOCHA_API_KEY` | 空 | 博查 Web Search API Key，联网搜索备源；均未配置时返回空结果 |
| `BOCHA_BASE_URL` | `https://api.bochaai.com` | 博查 Web Search API 地址 |
| `BOCHA_SEARCH_COUNT` | `8` | 单次联网搜索返回条数 |
| `REDIS_HOST` | 空 | 流式缓冲和熔断状态共享的 Redis 地址；为空时使用进程内实现 |
| `REDIS_PORT` | `6379` | Redis 端口 |
| `REDIS_PASSWORD` | 空 | Redis 密码 |
| `AI_STREAM_BUFFER_BACKEND` | `auto` | 流式缓冲后端：`auto`、`redis` 或 `memory` |
| `AI_STREAM_HEARTBEAT_MS` | `15000` | SSE 心跳间隔 |
| `AI_STREAM_BUFFER_TTL_SECONDS` | `300` | 流式事件缓冲保留时间 |
| `AI_CB_FAILURE_THRESHOLD` | `3` | 单模型连续失败后触发熔断的次数 |
| `AI_CB_COOLDOWN_MS` | `30000` | 模型熔断冷却时间 |
| `AI_CB_STATE_BACKEND` | `auto` | 模型熔断状态后端：`auto`、`redis` 或 `memory` |
| `AI_KEY_ENCRYPTION_SECRET` | 空 | 模型 API Key 加密密钥；生产环境建议配置 |
| `WORKBENCH_EVAL_GATE_ENABLED` | `false` | 是否启用评测质量门禁 |
| `EVAL_DEPLOY_GATE` | `0` | 发版门禁：`0` 关闭、`warn` 告警、`1` 强制阻断 |
| `EVAL_GATE_SUITE` | `REGRESSION` | 发版门禁题库；线上当前使用 `SMOKE` |
| `EVAL_GATE_TOKEN` | 空 | 发版门禁运维令牌，必须通过环境注入；详见 `docs/runbooks/eval-deploy-gate.md` |

完整默认项见 `src/main/resources/application.properties`。

邮箱验证码使用 SMTP 发送。未配置 `SMTP_HOST` 或邮件服务不可用时，发送接口会返回服务不可用错误，不会把验证码写入日志；本地验证流程应配置开发 SMTP 或使用测试替身。验证码哈希和发送记录保存在 PostgreSQL 中，并按邮箱、IP 和失败次数限流。使用 QQ 邮箱时的配置示例：

```bash
export SMTP_HOST='smtp.qq.com'
export SMTP_PORT='465'
export SMTP_USERNAME='你的QQ邮箱@qq.com'
export SMTP_PASSWORD='QQ邮箱SMTP授权码'
export SMTP_SSL_ENABLE='true'
```

QQ 邮箱授权码获取方式：登录 QQ 邮箱 → 设置 → 账户 → 开启「POP3/SMTP 服务」，按提示生成授权码（不是 QQ 登录密码）。项目根目录的 `.env.example` 也包含一份完整的 SMTP 示例。

## 启动项目

启动后端：

```bash
mvn spring-boot:run
```

或打包后启动：

```bash
mvn -DskipTests package
java -jar target/my-knowledge-assistant-0.0.1-SNAPSHOT.jar
```

后端默认地址：`http://localhost:8080`。

健康检查：

```bash
curl http://localhost:8080/api/health
curl http://127.0.0.1:8081/actuator/health
```

前端：

```bash
cd frontend
yarn install --frozen-lockfile
yarn dev
```

前端默认地址：`http://localhost:5173`。开发代理目标由 `frontend/vite.config.mjs` 配置；修改该文件后，才能把 `/api` 请求切换到本地后端。

生产构建：

```bash
cd frontend
yarn install --frozen-lockfile
yarn build
yarn preview
```

注意：项目根目录没有 `package.json`，不能在根目录直接执行 `npm run build`。如果不想切换目录，可以从根目录执行：

```bash
yarn --cwd frontend install --frozen-lockfile
npm --prefix frontend run build
```

## 统一教学助手接口

前端主入口现在是统一的学习助手工作台。普通问题默认走 `CHAT`，包含“教我、讲解、解释、学习”等明确学习意图的问题自动升级为 `GUIDED`；也可以在界面中显式选择模式。

### 长输入与截图问答

模型上下文不是无限的，因此输入不再使用硬编码字符数截断，而是由 `PromptBudget` 统一计算：

```text
输入预算 = 上下文窗口 − 输出预留 − 安全余量 − 检索上下文 − 历史预算
```

- 输入超出预算时自动压缩：保留开头 60%、结尾 40%，中间插入「内容过长，已自动压缩，省略 N 字」标记，请求继续完成而不是直接失败。
- 历史消息按 token 预算从最旧开始裁剪，单条历史也有限额，避免一条超长消息在后续每一轮被重复注入。
- 模型厂商返回 `400 / 20015 / context_length_exceeded` 时归类为 `input_too_long`（HTTP 413、不可重试），提示用户拆分提问或先上传为文档，而不是笼统提示“模型服务不可用”。

聊天输入框支持截图问答：可以直接 `Ctrl+V` 粘贴截图、拖拽图片或点击「截图」按钮，最多 3 张、单张 10MB。后端复用 `ImageDocumentParser` + Tesseract（`chi_sim + eng`）把图片转成文字，再随消息进入现有 RAG 链路：

```text
POST /api/learning-assistant/attachments/ocr   (multipart/form-data, 字段名 file)
```

识别结果最多 8000 字，超出会截断并提示。OCR 适合报错信息、代码、表单等文字截图；图表和复杂 UI 版式无法可靠还原，需要用户补充文字描述。

核心接口如下：

```text
POST /api/learning-assistant/sessions
GET  /api/learning-assistant/sessions
GET  /api/learning-assistant/sessions/{sessionId}
DELETE /api/learning-assistant/sessions/{sessionId}
POST /api/learning-assistant/sessions/{sessionId}/messages
POST /api/learning-assistant/sessions/{sessionId}/messages/stream
POST /api/learning-assistant/sessions/{sessionId}/check
POST /api/learning-assistant/sessions/{sessionId}/practice
POST /api/learning-assistant/sessions/{sessionId}/stop
```

统一 session 使用 `learning_sessions` 保存 workspace、主题、模式、阶段和状态，聊天正文继续复用 `chat_conversations/chat_messages`，教学过程继续复用 `teaching_attempts` 和 `learning_records`。带 `clientRequestId` 的消息、CHECK、PRACTICE 请求会保存到 `learning_session_events`，重复提交直接返回第一次响应；同一 ID 携带不同内容会返回冲突，处理中请求有租约回收机制。前端会在 SSE EOF、停止、组件卸载和会话切换时收口本地请求，后端 stop 接口负责取消服务端执行。

旧入口仍保持兼容：`/api/workbench/chat*` 和 `/api/agent/teaching/*` 不在本次改造中删除。

> **注意**：`/api/workbench/chat*` 已无前端调用方（`frontend/src` 内引用为 0），仅作为旧客户端兼容入口保留，不再演进。当前前端实际走 `/api/learning-assistant/sessions/{id}/messages/stream` 与 `/api/agent/*`。见 `docs/architecture/normal-chat-data-flow.md` 顶部的现状更正。

本轮审计还将文档上传幂等约束收紧为 `(actor_user_id, workspace_id, client_request_id)`，避免不同用户或知识空间因为复用请求 ID 互相冲突。对应数据库迁移为 V10；已有部署升级前应先备份数据库并检查旧的单列唯一约束。

## 流式回答韧性(断点续传 + 模型熔断)

学习助手流式回答过去一旦上游模型超时，就会"答到一半 + 红框报错 + 半截答案丢失"。现在从三层解决这一问题，既不牺牲流式体验，也能从断点接回：

1. **生成与推送解耦 + 断点续传**。后端每个请求以 `streamId`（默认即 `clientRequestId`）对应一个 `StreamSession`（`streaming` 包）：首访负责启动生成任务并写入带全局序号的有序事件；后续访问（含客户端断线重连）只作为订阅者，携带 `Last-Event-ID` 从断点重放历史片段并实时接收后续片段。客户端断开时只解除当前连接的 SSE 推送，生成任务继续跑完并写入缓冲，因此重连即可无感接回，半截答案不丢。
2. **心跳保活**。`SseEmitter` 每 `app.ai.stream.heartbeat-ms`（默认 15000ms）发送一条 SSE 注释（`:keepalive`），避免 nginx / 网关把空闲连接掐断；响应头显式 `X-Accel-Buffering: no` 与 `Cache-Control: no-cache, no-transform`，禁止任何代理层缓冲。
3. **模型熔断 + 回退链**。`ModelCircuitBreaker`（per-model closed/open/half-open）接入 `LocalChatClient` 的回退决策：主模型连续失败达到阈值后熔断，冷却期内请求直接走备用模型；成功后自动恢复。熔断状态通过 `CircuitBreakerStateStore` 抽象，Redis 可用时多实例共享同一模型的健康判断，避免每个实例各自试错。

前端（`LearningAssistantPage.vue` + `learningAssistantApi.js`）配套行为：

- 已收到的 token 始终保留在界面上，出错时不清空，只在底部显示灰色「回答中断，正在自动恢复…」轻提示，而不是红色 error 框。
- 区分两类中断：连接中断（SSE 意外 EOF / 网络错误，标记为 `synthetic`）复用同一 `streamId` + `Last-Event-ID` 断点续传；服务端真实生成失败则自动重建会话、从 `seq=0` 重放新答案并替换旧半截，避免重复拼接。
- 最多自动重试 1 次；若仍失败，提供「重新生成」按钮（以全新 `clientRequestId` 发起）。

相关配置（均带默认值，可直接覆盖）：

```properties
app.ai.stream.heartbeat-ms=15000
app.ai.stream.buffer-ttl-seconds=300
app.ai.stream.buffer-backend=auto          # auto | redis | memory
app.ai.circuit-breaker.failure-threshold=3
app.ai.circuit-breaker.cooldown-ms=30000
spring.data.redis.host=${REDIS_HOST:}      # 留空则自动降级为进程内缓冲
spring.data.redis.port=${REDIS_PORT:6379}
spring.data.redis.password=${REDIS_PASSWORD:}
```

**缓冲后端自动降级**：`StreamBufferBackend` 接口有两个实现——`MemoryStreamBufferBackend`（进程内，零依赖）和 `RedisStreamBufferBackend`（ZSet 有序存 chunk + Hash 存状态 + Pub/Sub 跨实例通知，全部 key 带 TTL）。`buffer-backend=auto` 时启动探活 Redis，可达则用 Redis，不可达则回落进程内并打 WARN，不阻塞启动。本地开发与单元测试无需安装 Redis。Redis 安装步骤见 `docs/runbooks/redis-setup.md`。

## 发版与启动脚本

项目只保留一个发版入口：

```bash
./deploy/deploy-shihai
```

它会在本地完成后端测试打包、前端构建、上传发布包，然后在服务器上停止并启动 `shihai` 服务，执行服务器本地和公网健康检查。服务器部署端使用同一个脚本的内部子命令，不再维护第二份启动逻辑。

首次配置或更新服务器部署脚本时，在本地项目根目录执行一次：

```bash
scp -i "$DEPLOY_KEY" -P "$DEPLOY_PORT" deploy/deploy-shihai "$DEPLOY_USER@$DEPLOY_HOST:/tmp/deploy-shihai"
ssh -tt -i "$DEPLOY_KEY" -p "$DEPLOY_PORT" "$DEPLOY_USER@$DEPLOY_HOST" \
  "sudo install -m 750 /tmp/deploy-shihai /usr/local/sbin/deploy-shihai && rm -f /tmp/deploy-shihai"
```

并为 `deploy` 用户配置只允许执行这个固定脚本的免密 sudo，例如：

```text
deploy ALL=(root) NOPASSWD: /usr/local/sbin/deploy-shihai *
```

服务器预检会分别检查 `rsync` 和 sudo 权限；如果失败，会明确提示是缺少 `rsync`，还是 sudoers 不允许执行部署脚本。服务器上可以分别验证：

```bash
command -v rsync
su - deploy -c 'sudo -n /usr/local/sbin/deploy-shihai --help'
```

发版脚本不会要求 `sudo -n true`，也不会要求 `deploy` 用户免密执行任意 root 命令。后续发版只上传发布包并调用这个固定部署脚本；修改部署脚本本身时，需要重新手工安装一次。脚本会在发版前检查服务器脚本是否支持 `remote` 和 `cleanup` 子命令。

只有服务器本地健康检查、发版评测门禁和公网健康检查都成功后，脚本才会删除旧的 release 和备份；任一检查失败时，旧版本仍会保留用于回滚。门禁配置见 `docs/runbooks/eval-deploy-gate.md`。

> 维护提醒：`deploy-shihai install <新脚本>` 会替换 `/usr/local/sbin/deploy-shihai` 本身。临时维护脚本必须在一次 sudo 调用内完成「执行 + 自恢复」，否则之后无法再用 `deploy-shihai install` 恢复干净版（sudoers 只允许调用这个固定路径）。

生产运维提醒：

- PostgreSQL 跑在 `my-pgvector` 容器，restart 策略必须保持 `unless-stopped`，否则宿主机重启后数据库不自启、应用随之不可用。可用 `docker update --restart unless-stopped my-pgvector` 加固（无需重启容器）。数据库端口只绑 `127.0.0.1`，不对公网开放。
- 旧 release 用 `deploy-shihai cleanup <当前40位commit>` 清理：它保留指定版本、删掉其它 release 和旧备份，但会保留最近一次备份作回滚点。发版门禁通过后脚本也会按同样策略自动清理。

### 线上访问与 HTTPS

生产入口：`https://95hai.asia`，HTTP 自动 301 跳转 HTTPS。证书由 Let's Encrypt 签发（`certbot certonly --webroot`），
`certbot-renew.timer` 负责自动续期，续期钩子是 `systemctl reload nginx`。域名只签了 `95hai.asia`，未签 `www`。

nginx 配置分三层，公共 location 只写一份：

| 文件 | 作用 |
|---|---|
| `/etc/nginx/snippets/shihai-app.conf` | `/api/`、`/mcp`、`/assets/`、`/` 等公共 location（转发头、SSE 直通参数都在这里，改转发只改这一处） |
| `/etc/nginx/conf.d/zhihai.conf` | IP 访问（`175.178.229.209`）的 80 端口：**只放行 `location = /api/health`**，其余全部 301 到 `https://95hai.asia`；不再 `include` 公共片段 |
| `/etc/nginx/conf.d/95hai-ssl.conf` | 域名 80（ACME 校验 + 301）与 443 SSL server，`include` 上面的片段 |

注意事项：

- 发版脚本的 `fix_nginx_root` **只修 `zhihai.conf`**；该文件现在已不含 `root`，脚本会识别「跳转型 server」并跳过修正（早期版本会在这里直接判失败，导致发版回滚）。换前端目录只改 `95hai-ssl.conf`。
- ACME 校验目录是 `/var/www/letsencrypt`，续期依赖它可被 nginx 读取（权限 755）。
- **IP 的 80 只留了一个精确路径 `location = /api/health` 直连应用**，因为发版脚本的公网健康检查默认打 `http://175.178.229.209/api/health`（`PUBLIC_HEALTH_URL` 可覆盖）；改成 301 或整段跳转会让发版门禁超时失败。其余路径（含 `/`、`/api/auth/*`）一律 301 到域名 HTTPS，避免口令与 Cookie 走明文。
- `AUTH_COOKIE_SECURE` 必须保持 `true`：HTTP 明文下浏览器会丢弃 Secure Cookie，表现是「登录成功但会话不保持」。现在唯一入口是 HTTPS，这个值不应再改回 `false`。
- nginx `reload` 后立刻用 `curl` 探测可能仍命中旧 worker，会出现「刚改完还是旧行为」的错觉；稳定复测等 1～2 秒或直接看公网。

## 从 zhihai 迁移到 shihai

项目品牌名已从「智海」改为「识海」，部署服务名、目录、jar 和 SSH 私钥也随之从 `zhihai` 改为 `shihai`。**已在服务器上按旧名部署的环境，必须先执行迁移，否则新发版脚本会创建全新的 `/opt/shihai`，与仍占用 8080 端口的旧 `zhihai` 服务冲突。**

仓库提供了一键迁移脚本，在服务器上以 root 执行：

```bash
sudo bash deploy/migrate-zhihai-to-shihai.sh
```

它会依次完成：

1. 停止并禁用 `zhihai` 服务。
2. 根据 `systemctl show -p FragmentPath zhihai` 找到 unit 文件，生成内容一致的 `shihai.service` 并启用。
3. 迁移应用目录 `/opt/zhihai` → `/opt/shihai`。
4. 迁移部署脚本 `/usr/local/sbin/deploy-zhihai` → `/usr/local/sbin/deploy-shihai`。
5. 迁移 `deploy` 用户 SSH 私钥 `zhihai_deploy_key` → `shihai_deploy_key`。
6. 更新 sudoers 规则 `deploy-zhihai` → `deploy-shihai`。
7. 启动新服务并执行本地健康检查。

脚本幂等，重复执行会跳过已完成步骤；失败时会在 `/opt/shihai-migration-backup/` 保留备份，可据此回滚。执行前建议手动确认以下路径与现有环境一致：

- 应用目录默认 `/opt/zhihai`，如不同请修改脚本顶部变量。
- `deploy` 用户名默认 `deploy`，可通过环境变量 `DEPLOY_USER` 覆盖。
- 健康检查默认 `http://127.0.0.1:8080/api/health`，可通过 `HEALTH_URL` 覆盖。

如果服务器环境与默认值不一致，也可以参照脚本手动迁移。迁移完成后用新脚本验证：

```bash
su - deploy -c 'sudo -n /usr/local/sbin/deploy-shihai --help'
```

## 登录和空间使用

访问前端地址时，未登录用户会先看到公开产品首页，可以直接了解识海的知识库能力、空间模型和资料处理流程。点击“登录”“开始使用”或“免费开始使用”后，登录和注册表单会以弹窗方式打开；认证成功后才进入个人工作台。已登录用户访问网站时会自动恢复会话并进入工作台。

API 使用 Cookie 会话。调试时保存 Cookie：

```bash
curl -c cookies.txt -X POST http://localhost:8080/api/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"account":"user@example.com","password":"your-password"}'

curl -c cookies.txt -b cookies.txt -X POST http://localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"account":"user@example.com","password":"your-password"}'

curl -b cookies.txt http://localhost:8080/api/auth/me
curl -b cookies.txt http://localhost:8080/api/workspaces
```

空间类型：

- `PERSONAL`：用户个人空间，自动创建。
- `ORG`：组织根空间，需要超级管理员权限创建。组织文档对所有下属团队可见（oversight 整个子树）。
- `TEAM`：团队空间，可由用户创建。建在组织下时需要超管或组织 OWNER 权限；独立创建则任何用户均可。
- `PUBLIC`：公共空间，需要管理员权限创建。公共文档对所有用户的 AI 检索开放。

创建组织根（仅超级管理员）：

```bash
curl -b cookies.txt -X POST http://localhost:8080/api/workspaces/org \
  -H 'Content-Type: application/json' \
  -d '{"name":"sunline"}'
```

在组织下创建子团队（超管或组织 OWNER；`parentId` 可选，不传则创建顶级团队）：

```bash
curl -b cookies.txt -X POST http://localhost:8080/api/workspaces/team \
  -H 'Content-Type: application/json' \
  -d '{"name":"scb","parentId":"<组织空间ID>"}'
```

工作空间层级：组织（ORG）作为根节点，通过 `parent_workspace_id` 自引用外键下挂多个团队（TEAM）。`WorkspaceService.effectiveReadableWorkspaceIds` 计算用户的可读空间集合——组织成员获得自身加全部子孙空间，团队成员获得自身加沿父链的祖先空间。RAG 检索链（向量 + 稀疏）统一按此集合过滤，使组织文档对下属团队可见，团队文档不被其他团队或组织看到。

非成员访问空间会被隐藏为不存在。聊天、文档、会话和检索都按空间隔离。启动时 `WorkspaceHierarchyInitializer`（`@Profile("!test")`）幂等地创建 `sunline` 根组织并把现有无上级团队挂到其下。前端空间切换器按 `parentId` 渲染为树形（组织根 + 下属团队分组）。

## 文档导入

推荐使用异步空间文档流程。上传时必须提供唯一的 `clientRequestId`：

```bash
curl -b cookies.txt -c cookies.txt -X POST \
  'http://localhost:8080/api/documents/upload?workspaceId=personal-1&clientRequestId=upload-001' \
  -F 'file=@docs/example.pdf'
```

上传返回任务信息后，通过任务接口查看处理状态：

```bash
curl -b cookies.txt 'http://localhost:8080/api/document-tasks?workspaceId=personal-1'
curl -b cookies.txt 'http://localhost:8080/api/document-tasks/<taskId>/batches?workspaceId=personal-1'
curl -X POST -b cookies.txt \
  'http://localhost:8080/api/document-tasks/<taskId>/retry?workspaceId=personal-1'
```

文档任务支持批次进度、失败原因和可重试判断。长 PDF 重试时会跳过已成功批次；确定性的页数、尺寸或 OCR 限制错误不能直接重试。

管理员还可以使用旧的同步全局接口：

```bash
curl -b cookies.txt -X POST http://localhost:8080/api/ingest
curl -b cookies.txt -X POST http://localhost:8080/api/documents/rebuild
curl -b cookies.txt -X POST http://localhost:8080/api/documents/sync
```

旧接口和全局导入仅限 `ADMIN` 或 `SUPER_ADMIN`。当前推荐优先使用 `/api/documents/*` 的异步任务接口。

## RAG 问答

普通问答：

```bash
curl -b cookies.txt -X POST http://localhost:8080/api/rag/chat \
  -H 'Content-Type: application/json' \
  -d '{"conversationId":"demo","workspaceId":"personal-1","message":"总结当前知识库的主要内容"}'
```

工作台流式问答（legacy，前端已不调用，仅旧客户端兼容）：

```bash
curl -N -b cookies.txt -X POST http://localhost:8080/api/workbench/chat/stream \
  -H 'Content-Type: application/json' \
  -d '{"conversationId":"demo","workspaceId":"personal-1","message":"什么是 RAG？"}'
```

流式接口返回 `text/event-stream`。前端会处理文本片段、最终路由、来源清空、来源和工具调用事件。当前 RAG 默认启用混合检索、答案依据校验和博查联网搜索回退；知识库没有足够依据时不会把初始检索候选直接当作最终引用。

回答路由和引用规则：

- `LOCAL_KNOWLEDGE`：回答基于最终通过校验的本地知识库上下文，可以展示本地来源。
- `WEB_FALLBACK`：回答来自联网搜索，不展示本地知识库来源。
- `MODEL_FALLBACK`：回答来自通用模型兜底，不展示本地知识库来源。
- `NO_KNOWLEDGE`：没有可用知识依据或回答不可用，不展示本地知识库来源。

流式接口先输出回答正文，回答完成后再发送最终 `route`、`source_reset` 和必要的 `source` 事件，避免把初始检索候选误当成最终引用。

检索诊断（查看某问题命中了哪些分块、得分和可见性过滤结果）：

```bash
curl -b cookies.txt -X POST http://localhost:8080/api/rag/debug \
  -H 'Content-Type: application/json' \
  -d '{"workspaceId":"team-1","message":"总结当前知识库的主要内容"}'
```

检索按当前用户在指定空间下的可读空间集合过滤：组织空间下会覆盖整个子树，团队空间下包含自身加祖先链（含所属组织）。

## 模型配置

每个用户可以独立选择大模型，支持三种模式：

- **跟随默认（FOLLOW_DEFAULT）**：使用管理员设置的全局默认模型。
- **使用池模型（USE_POOL_MODEL）**：从管理员维护的模型池中选择一个已启用的模型。
- **自定义（CUSTOM）**：填写自己的 API 地址、密钥和模型标识。

模型配置 RBAC 边界：

- 用户只能创建和管理**自己的 CHAT 模型**（`/api/model-config/me/pool` 系列）。
- EMBEDDING 模型由超级管理员统一管理。
- 模型池的默认模型设置（`PUT /api/model-config/pool/{id}/default`）仅超级管理员可操作。

管理员通过 `/api/model-config/pool` 维护全局模型池：

```bash
# 查看模型池
curl -b cookies.txt http://localhost:8080/api/model-config/pool

# 添加模型
curl -b cookies.txt -X POST http://localhost:8080/api/model-config/pool \
  -H 'Content-Type: application/json' \
  -d '{"name":"DeepSeek V4","baseUrl":"https://api.siliconflow.cn","apiKey":"sk-xxx","model":"deepseek-ai/DeepSeek-V4-Flash"}'

# 设为默认
curl -b cookies.txt -X PUT http://localhost:8080/api/model-config/pool/1/default
```

用户通过 `/api/model-config/me` 配置自己的模型模式：

```bash
# 查看当前配置
curl -b cookies.txt http://localhost:8080/api/model-config/me

# 设为自定义模型
curl -b cookies.txt -X PUT http://localhost:8080/api/model-config/me \
  -H 'Content-Type: application/json' \
  -d '{"mode":"CUSTOM","name":"我的模型","baseUrl":"https://api.openai.com","apiKey":"sk-xxx","model":"gpt-4o"}'
```

后端通过 ThreadLocal（`ModelConfigContext`）在请求链路中携带用户 ID，`TeachingAgentService` 和 RAG 问答均能按用户配置动态创建对应的 ChatClient。管理员修改池模型后，对应的 ChatClient 缓存会自动刷新。

## 会话和学习记录

Teaching Agent 的当前教学检查和实践状态保存在 PostgreSQL 的 `teaching_attempts` 表中，状态默认保留 30 分钟。服务重启或多实例切换后，仍可以使用原来的 `sessionId`、`checkId` 和 `practiceId` 继续当前教学流程；访问教学接口时会即时清理过期状态。后台清理任务的启用状态、下一次执行时间、执行间隔、租约、最近执行结果都保存在 PostgreSQL 的 `scheduled_jobs` 表中，应用内的 `@Scheduled` 只负责高频唤醒和抢占数据库任务，不决定业务执行周期。同一个检查或实践在提交时使用数据库行锁，多实例同时提交相同答案只会完成一次评分和学习记录写入；提交不同答案仍返回冲突。

聊天历史以 PostgreSQL 的 `chat_conversations` 和 `chat_messages` 为事实来源。RAG 上下文按用户、workspace 和客户端会话标识查询最近消息，JVM 内的 `ConversationMemory` 只保留给旧版测试构造器使用，不作为生产业务状态来源。维护 Agent 的确认动作保存在 `maintenance_pending_actions` 表中，重启后仍可在有效期内确认，且同一确认令牌只能消费一次。

学习资产的持久化边界如下：

| 数据 | PostgreSQL 事实表 | 派生投影 | 说明 |
| --- | --- | --- | --- |
| 普通问答学习记录 | `learning_records` | `docs/learning-records/`、学习记录 Outbox | 默认不进入 RAG 知识库，避免把模型回答直接当成知识事实 |
| Teaching 讲解、CHECK、PRACTICE | `learning_records` | `docs/learning-records/`、学习记录 Outbox | 与普通问答共享学习资产，可按类型、主题和 workspace 查询 |
| 正式笔记 | `formal_notes` | `docs/manual-notes/`、文档索引、分块和向量库 | 经过整理后可以进入 RAG，作为用户或空间知识资产 |
| 学习记录投影事件 | `learning_record_outbox` | Markdown 投影 | 支持租约、重试和多实例 `SKIP LOCKED` 抢占 |
| 正式笔记投影事件 | `formal_note_outbox` | Markdown 与 RAG 投影 | 数据库提交成功后异步执行，投影失败可重试 |

写入链路遵循“事实先提交、派生物异步生成”：业务请求先在 PostgreSQL 中保存学习记录或正式笔记，并在同一事务中写入 Outbox 事件；数据库调度器负责周期性抢占事件。文件、`document_indexes`、`document_chunks` 或 pgvector 写入出现故障时，不回滚已经提交的业务事实，而是记录失败并等待重试。应用本地 `docs/` 目录目前仍用于兼容导出和开发环境投影，生产环境应使用持久化卷或对象存储，并单独持久化检索副本。

会话接口：

```text
GET    /api/conversations
GET    /api/conversations/{conversationId}/messages
DELETE /api/conversations/{conversationId}
POST   /api/conversations/{conversationId}/stop
```

学习记录接口：

```text
GET    /api/learning-records?workspaceId=<workspaceId>
GET    /api/learning-records/teaching-progress?workspaceId=<workspaceId>
GET    /api/learning-records/{date}?workspaceId=<workspaceId>
PUT    /api/learning-records/{date}?workspaceId=<workspaceId>
DELETE /api/learning-records/{date}?workspaceId=<workspaceId>
POST   /api/learning-records/{date}/promote?workspaceId=<workspaceId>
```

学习记录接口都要求登录用户提供当前 `workspaceId`。服务端会先校验用户是否有该知识空间的访问权限，再只返回、修改、删除或提升该空间的记录。数据库中的 `workspace_id` 是隔离依据；Markdown 只按用户、workspace 和日期生成可读投影，不是权限事实源。旧记录导入为 `LEGACY` 后保留空 workspace，不会被自动归属到任何空间。

提升正式笔记时，可选提交 JSON：

```json
{
  "content": "整理后的学习记录内容"
}
```

## API 总览

| 模块 | 主要接口 | 说明 |
| --- | --- | --- |
| 认证 | `/api/auth/*` | 注册、登录、资料、头像、注销 |
| 用户管理 | `/api/admin/users/*` | 管理员查看用户和调整角色 |
| 空间 | `/api/workspaces/*` | 创建空间（个人 / 组织根 / 团队 / 公共）、层级挂载、成员管理、审计 |
| 文档 | `/api/documents/*` | 上传、导入、同步、重建、删除 |
| 文档任务 | `/api/document-tasks/*` | 查询、批次、重试、源文件 |
| 会话 | `/api/conversations/*` | 会话列表、消息、停止、删除 |
| 模型配置 | `/api/model-config/*` | 全局模型池管理（管理员）、用户自管 CHAT 模型池、用户模型模式配置 |
| 问答 | `/api/rag/chat`、`/api/workbench/chat*`（legacy，无前端调用） | 普通和 SSE 流式问答 |
| MCP | `/mcp`、`/api/mcp/keys` | Streamable HTTP 只读知识库工具和 API Key 签发、列表、吊销 |
| 检索诊断 | `/api/rag/debug` | 输入问题查看命中分块、检索得分与可见性 |
| 评测 | `/api/eval/*` | 题库、运行、结果和导入文件 |
| 记录 | `/api/learning-records/*` | 学习记录和正式笔记 |
| 状态 | `/api/health`、`/actuator/*` | 服务和依赖状态 |

## 评测

确定性评测脚本实际位于：

```bash
bash eval/run-deterministic-evals.sh
```

它只运行不依赖真实模型和外部服务的规则测试。仓库不存在 `scripts/run-evals.sh`，不要使用旧 README 中的命令。

前端评测页面支持题库导入、标准/增强检索对比和历史运行查看。模板位于：

```text
eval/templates/
```

真实模型评测需要 PostgreSQL + pgvector、模型 API Key 和评测数据：

```bash
mvn -DskipTests package
java -jar target/my-knowledge-assistant-0.0.1-SNAPSHOT.jar --app.mode=eval
```

## 测试和检查

后端全量测试：

```bash
mvn test
```

前端校验与生产构建（必须在 `frontend/` 目录执行）：

```bash
cd frontend
yarn lint
yarn test        # Vitest，当前 55 例
yarn build
```

代码修改后应至少跑完 lint、测试和生产构建；发版脚本会在本地重新执行后端 `clean package` 与前端构建。

## 数据库、日志和监控

当前配置使用 Flyway 基线和 `spring.jpa.hibernate.ddl-auto=validate`。数据库结构必须由 Flyway 迁移脚本提供，JPA 只在启动时校验结构，不会自动修改生产数据库。生产环境升级前应先备份数据库，并确认新增迁移已成功执行。

学习资产相关迁移包括：

```text
V5__create_learning_records_and_outbox.sql
  learning_records、learning_record_outbox、formal_notes、formal_note_outbox
V6__complete_learning_projection_schema.sql
  为既有 learning_record_outbox 补充 workspace_id，并初始化 formal-note-projection 调度任务
```

模型配置和工作空间层级相关迁移：

```text
V11__create_model_config.sql        模型池与用户模型配置表
V12__add_ai_models_type.sql         模型增加 CHAT/EMBEDDING 类型
V19__add_ai_model_owner.sql         模型增加所有者（用户自管 CHAT 模型的基础）
V20__create_eval_tables.sql         评测题库、运行和结果表
V21__add_workspace_parent.sql       workspaces 增加 parent_workspace_id 自引用外键
V22__allow_org_workspace_type.sql   放宽 workspaces.type 检查约束以包含 ORG 组织类型
V31__create_mcp_api_keys.sql        MCP 客户端 API Key 哈希、过期和吊销状态
V32__add_pending_action_payload.sql  待确认动作增加结构化参数列
V33__add_system_agent_audit_actions.sql  审计动作约束增加 DOCUMENT_REBUILD 等取值
V34__allow_org_document_task_workspace_type.sql
  放宽 document_tasks.workspace_type 检查约束以包含 ORG 组织类型
```

V22 是一个修复性迁移：`workspaces.type` 列存在仅允许 `PERSONAL/TEAM/PUBLIC` 的 CHECK 约束（在 Flyway 之外手工创建），导致 `WorkspaceHierarchyInitializer` 插入 `ORG` 类型记录时触发约束冲突、应用启动失败。V22 删除旧约束并重建为包含 ORG 的四值约束。已部署环境如果存在同名约束，升级到本版本前应先备份数据库。

数据库事实写入和 Outbox 写入必须保持在同一事务中。投影 worker 使用 `scheduled_jobs` 管理周期和租约，并使用 PostgreSQL `FOR UPDATE SKIP LOCKED` 选择待处理事件；真实 PostgreSQL、多实例抢占、迁移升级和故障重试仍需在部署前完成集成验证。

运行时目录：

```text
data/                 头像和评测导入文件
docs/workspaces/      空间上传源文件
logs/                 Log4j2 日志
target/               Maven 构建产物
```

Actuator 默认绑定 `127.0.0.1:8081`，暴露健康、信息和 Prometheus 指标端点：

```text
/actuator/health
/actuator/info
/actuator/prometheus
```

日志会记录请求 ID、接口耗时、任务阶段、模型调用和错误摘要，并自动脱敏密码、Token、Authorization 等字段。不要把真实 API Key、数据库密码或生产数据提交到仓库。

单服务器不部署独立日志平台。普通运行日志写入 PostgreSQL `system_log` 和本地滚动文本文件，由维护页面查询、过滤和清理；审计日志继续写入独立的 `audit_events` 和 `audit_purge_events`。

## 搜索和 Agent 扩展

项目同时提供联网搜索回退、教学 Agent、维护 Agent 和 MCP 知识库工具。联网搜索通过博查 Web Search API 实现；MCP 工具保持只读，不复用聊天回答的来源展示逻辑。

### 知识库维护 Agent

维护 Agent 位于 `/api/agent/maintenance/*`。LLM 侧只注册只读工具（索引状态、文档任务、任务批次、文档列表），所有写操作一律走「意图识别 → 待确认令牌 → 确认执行」，不会在模型工具循环内直接执行写操作。

支持的操作：

| 命令示例 | 动作 | 权限要求 |
| --- | --- | --- |
| 重试失败任务 task-xxx | `RETRY_TASK` | 空间写权限 |
| 增量同步当前空间 | `SYNC_WORKSPACE` | 空间写权限 |
| 重建当前空间索引 | `REBUILD_INDEX` | 空间写权限 |
| 重建所有向量索引 | `REBUILD_ALL_INDEX` | 仅超级管理员 |
| 删除文档 doc-xxx | `DELETE_DOCUMENT` | 空间写权限 |

`重建所有向量索引` 面向系统级运维：会遍历全部知识空间（个人、团队、组织和公共空间），为每个空间提交一个独立的异步 `REBUILD` 任务，复用现有的任务排队、进度和失败重试机制。非超级管理员发起该命令会直接返回 403；确认阶段会再次校验超管权限，避免角色被降级后旧令牌仍然可用。

维护 Agent 的确认令牌默认 10 分钟有效且只能消费一次，保存在 `maintenance_pending_actions` 表中，服务重启后仍在有效期内可确认。超级管理员在维护 Agent 中可以访问自己未加入的空间，其他用户仍严格按成员关系校验。

### 系统管家 Agent

系统管家位于 `/api/agent/system`，面向 `ADMIN` 及以上角色，把维护助手的范围从「单个知识空间」扩展到全系统。它复用维护助手的安全模型：LLM 只能调用只读工具，写操作一律走待确认令牌。

只读工具覆盖 6 个领域：

| 领域 | 只读工具 |
| --- | --- |
| 知识库与文档任务 | `getIndexStatus`、`listDocumentTasks`、`getDocumentTaskBatches`、`listIndexedDocuments` |
| 用户与角色 | `listUsers`（邮箱掩码） |
| 模型配置 | `listModels`（API Key 掩码） |
| 审计与系统日志 | `recentAuditEvents`、`recentSystemLogs`（日志正文裁剪并脱敏） |
| 空间与成员 | `listWorkspaces` |
| 评测 | `listEvalRuns` |

系统级只读工具在 Java 层校验 `ADMIN` 权限，不依赖 Prompt 约束。所有返回结构都是窄化的 record，不会把含密码哈希、明文 API Key 的实体交给模型。系统日志正文在返回前会做密钥/令牌脱敏并截断。

系统级写操作（全部需要确认令牌）：

| 动作 | 权限 | 说明 |
| --- | --- | --- |
| `REBUILD_ALL_INDEX` | 超级管理员 | 为全部知识空间提交索引重建任务 |
| `SET_DEFAULT_MODEL` | 超级管理员 | 设置全局默认对话模型 |
| `SET_USER_ROLE` | 超级管理员 | 调整用户系统角色（不能授予超级管理员） |
| `CLEAR_SYSTEM_LOGS` | 管理员 | 清理普通运行日志，不影响审计日志 |
| `REBUILD_INDEX` / `SYNC_WORKSPACE` / `RETRY_TASK` / `DELETE_DOCUMENT` | 空间写权限 | 与维护助手一致 |

每个写操作在执行后都会写入审计事件（如 `DOCUMENT_REBUILD`、`USER_ROLE_CHANGE`、`SYSTEM_LOG_CLEAR`）。待确认令牌的动作参数保存在 `maintenance_pending_actions.payload`，可表达「目标 + 期望值」这类多参数动作。

### 使用客服 Agent

使用客服位于 `/api/agent/support`，面向所有登录用户，作为独立入口（前端「使用帮助」）。

它只做两件事：从**公共知识空间**的帮助文档里检索答案（问题中提到的功能怎么用），以及解释调用者**自己**的文档任务状态（为什么上传没成功）。全程只读，没有待确认写操作，不会读取他人空间的数据，也不会返回内部存储路径。

把产品文档或 FAQ 放进任意 `PUBLIC` 知识空间，客服即可检索到。若没有配置公共空间，检索会直接返回空并如实告知用户"帮助文档里暂时没有说明"。

## MCP 知识库服务

项目内置 Spring AI MCP Server，协议为 Streamable HTTP，默认端点为 `POST /mcp`。能力默认关闭，需设置 `MCP_ENABLED=true` 启用。当前只注册三个知识库只读工具：

| 工具 | 用途 |
| --- | --- |
| `search_knowledge` | 在当前用户授权的知识空间中进行语义检索 |
| `list_documents` | 列出当前用户可见的已索引文档 |
| `get_document` | 按文档 ID 读取当前用户可访问的整篇文档 |

MCP 请求必须通过鉴权。当前仅接受一种凭证：

- `Authorization: Bearer <mcp_xxx>`：MCP API Key，适合外部 MCP 客户端。

普通登录会话 Cookie 与原始 `Authorization` 值已不再被 MCP 端点接受；`McpAuthFilter` 只处理 `Bearer` 前缀。

API Key 通过登录会话管理，明文只在签发响应中返回一次，数据库只保存 SHA-256 哈希：

```bash
# 签发 MCP API Key，ttlDays 可选，最大 3650 天
curl -b cookies.txt -X POST http://localhost:8080/api/mcp/keys \
  -H 'Content-Type: application/json' \
  -d '{"name":"我的 MCP 客户端","ttlDays":365}'

# 查看当前用户的 API Key
curl -b cookies.txt http://localhost:8080/api/mcp/keys

# 吊销 API Key
curl -b cookies.txt -X DELETE http://localhost:8080/api/mcp/keys/<keyId>
```

使用 MCP 客户端连接时，将签发的凭证作为 Bearer Token，并按工具参数传入可选的 `workspaceId`。服务端会再次校验用户、空间和文档权限，不允许通过 MCP 跨用户或跨空间读取资料。关闭 `app.mcp.enabled` 后，MCP 端点返回 404。

MCP 相关数据库迁移为 `V31__create_mcp_api_keys.sql`。不要把 `mcp_` 明文凭证提交到仓库或日志中。

## 目录结构

```text
src/main/java/com/example/workbench/  后端领域代码
src/main/resources/                  配置、日志和数据库迁移
src/test/java/                       后端测试
frontend/src/                        Vue 前端
eval/                                 评测数据、模板和确定性评测脚本
docs/                                 知识库源文档、投影文件和设计资料
.github/workflows/                   CI 和真实模型评测工作流
```

## 常见问题

### pgvector 检索异常

确认 PostgreSQL 已安装 `vector` 扩展，且 JDBC URL 的 `currentSchema` 同时包含业务 schema 和 `public`（例如 `my_knowledge_assistant,public`）。向量列、HNSW 索引和相似度运算符均使用 `public.vector` / `public.vector_cosine_ops` 显式限定。可用 `/api/health` 检查 `vectorStore=pgvector` 与 `storeReachable`。

### 模型调用失败

先检查用户级模型配置：前端「设置 → 模型配置」或 `/api/model-config/me` 确认当前模式（跟随默认 / 池模型 / 自定义）。自定义模式下需确保 API Key、base URL 和模型标识正确且模型可用。

模型服务商错误已通过 `ModelProviderException` 统一转为中文提示（如「模型调用频率受限，请稍后重试」「模型配额已用尽，请联系管理员或切换模型」等），不会把厂商原始错误码直接暴露给用户；响应中保留原始错误码和 traceId 便于排查。

全局默认模型通过 `/api/model-config/pool` 查看；管理员可在此检查默认模型的启用状态和 API 配置。

最后确认 PostgreSQL + pgvector 和 `application.properties` 中的兜底模型参数正常。应用会在可配置范围内重试或使用本地保守回答，但这不代表外部模型配置已经正常。

### OCR 失败

确认 `tesseract --version` 可执行，并安装 `chi_sim` 和 `eng` 语言包。超长 PDF 还需要检查页数、OCR 页数、页面尺寸和像素限制。

### 前端请求了错误的后端

检查 `frontend/vite.config.mjs` 的代理目标。当前代理目标不是由 `VITE_*` 环境变量自动控制；需要修改配置文件后重启 Vite。

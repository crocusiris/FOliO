<div align="center">

<img src="docs/images/folio-logo.svg" width="80" height="80" alt="" />

<h1>FOliO</h1>

<p><strong>把长视频转化为可检索、可核验、可回放至原画面的结构化知识工作台</strong></p>

<p>
  <img src="https://img.shields.io/badge/Java-21-E76F00?style=flat-square" alt="Java 21" />
  <img src="https://img.shields.io/badge/Spring%20Boot-3.5.9-6DB33F?style=flat-square" alt="Spring Boot 3.5.9" />
  <img src="https://img.shields.io/badge/Vue-3-42B883?style=flat-square" alt="Vue 3" />
  <img src="https://img.shields.io/badge/RocketMQ-5.3.4-D77310?style=flat-square" alt="RocketMQ 5.3.4" />
  <img src="https://img.shields.io/badge/Qdrant-Vector-DC244C?style=flat-square" alt="Qdrant" />
  <img src="https://img.shields.io/badge/Spring%20AI-MCP-2D63B8?style=flat-square" alt="Spring AI MCP" />
  <a href="./LICENSE"><img src="https://img.shields.io/badge/License-MIT-32382A?style=flat-square" alt="MIT License" /></a>
</p>

</div>

**FOliO** 是一个面向课程、会议与技术分享等长视频场景的视频学习与证据溯源 Agent。上传本地视频或粘贴 B 站、YouTube 或抖音视频链接后，系统并行提取语音转写与关键帧画面文字，通过有证据约束的 `Planner → Executor → Critic` 闭环生成学习笔记、自测题与追问回答；每条结论附带精确到秒的 `[mm:ss]` 时间戳，点一下即可回跳原视频画面。

---

## 界面预览

### 剪辑时间线工作台

![FOliO 工作台，左侧是原片，右侧为引用片段、学习笔记和追问，下方为可缩放的时间线](docs/images/folio-workspace.png)

点击引用、笔记时间戳或检索结果，播放器会跳到对应画面。桌面端可以放大时间线、拖动播放头，也可以用上一处和下一处引用逐个核对。手机端把进度轨放在播放器下方，方便单手定位。

点击顶部的 **文字稿**，输入关键词即可搜索整段视频的语音。点击匹配的原句从该处播放，当前段落会高亮，画面上同步显示字幕。可以关闭字幕或暂停跟随，自由翻阅。右上角可导出完整的 TXT 文本、SRT 或 WebVTT 字幕，搜索条件不影响导出范围。

> 启动前端后，访问 [内置演示](http://localhost:5173/?demo) 即可试用，无需启动后端。演示使用静态课件、示例章节和模拟波形。实际视频按报告中的引用时间划分片段，新解析的音频可显示真实波形，缺少波形时仍可拖动进度轨。

### 视频库与导入

![FOliO 视频库，支持拖入文件、链接导入和搜索最近视频](docs/images/folio-home.png)

<details>
<summary>查看移动端和 Chrome 侧边栏</summary>

<p align="center">
  <img src="docs/images/folio-mobile.png" alt="FOliO 移动端演示工作台" width="340" />
  <img src="docs/images/folio-extension.png" alt="FOliO Chrome 扩展的提交界面，使用模拟的当前标签页和登录信息" width="340" />
</p>

Chrome 侧边栏截图使用模拟的标签页和登录信息。安装步骤见 [扩展说明](extension/README.md)。

</details>

---

## 核心能力

### 1. 可靠的大文件与异步任务链路
- **分片上传与断点续传**：前端按 5 MiB 分片上传，Redis 记录已完成分片与归属，MinIO 持久化合并后的视频与关键帧，支持中断续传与防重合并回执。
- **浏览器播放兼容性**　单文件、分片合并和链接导入都先用 ffprobe 检查媒体。兼容的 MP4 直接保留，其他文件优先重新封装，只将不兼容的轨道转为 H.264（yuv420p）和 AAC。新导入的视频以最终 MP4 为准，转码时只保留首条视频和首条可选音轨。
- **异步削峰与消费幂等**：RocketMQ 将耗时的视频解析剥离出 HTTP 请求线程（返回 `202 Accepted`）；Redisson 基于「视频内容指纹 + 分析目标 + 模式」加锁，防止并发重复执行与重复消耗模型额度。
- **限流与可恢复状态**：用户级与全局令牌桶限制 AI 请求速率；失败消息写入死信主题与 `failed_analysis_tasks` 表，支持管理员重放。

### 2. 声画双路时序多模态 `VideoContext`
- **双分支并行解析**：FFmpeg 切分音频并调用 ASR 转写，同时按场景变化和保底间隔抽帧。感知哈希相近时再检查缩略图像素变化，减少漏掉局部文字更新的情况，保留的帧交给 Tesseract 做中英文 OCR。
- **单路容错**：语音与画面分支独立运行，单路或部分分片失败时保留可用证据，并在工作台提示。点击「补充解析」或再次提交分析，会重试未完成的分支。补齐后更新分块、索引与本次报告，补跑时按分支保留成果，仍未完成的分支沿用原有证据。
- **统一时间轴证据**：按每句语音的起止时间对齐画面文字和关键帧。落在语音区间之外的画面单独成段，保留原片时间。
- **文字稿与字幕**　工作台优先复用已有语音，首次打开没有转写结果的视频会提交语音识别任务。单独转写会把时间段保存到现有的 `agent_checkpoints` 表，随视频一起删除。语音识别服务提供句级时间时使用原始时间，否则沿用 60 秒音频分片的时间范围。识别不完整时会提示缺漏，可手动重新转写。

### 3. 受控且可核验的 `AgentLoop`
- **自动意图路由**：支持自动路由（`AUTO`）及四种结构化模式——**通用（`GENERAL`）**、**学习（`LEARNING`）**、**审查（`REVIEW`）**、**创作（`CREATION`）**。
- **Planner → Executor → Critic 闭环**：Planner 拆解可执行任务（支持用户在界面修改计划后重跑），Executor 基于召回证据生成结构化结论，Critic 逐条核验时间戳与证据支撑，未通过时按缺口定向补充检索。
- **全片回顾**　对“总结整门课程”等目标，在 24,000 字符的证据预算内按 5 分钟窗口轮流选取原文，报告附带可回看的分段摘录。仅询问某段或某个问题时使用定向检索。窗口没有可用文字时不生成摘录。
- **预算护栏**：通过最大轮次、最大耗时、Token 与估算费用上限控制长视频推理成本。

### 4. 混合检索、流式追问与多端接入
- **Qdrant 语义 + 关键词混合检索**：每 5 分钟片段生成摘要、关键词与 Embedding；Qdrant 不可用时回退到本地向量与关键词匹配。
- **SSE 实时进度与流式追问**：任务阶段通过 SSE 推送；分析完成后支持基于视频证据的流式追问（`/analysis/follow-up/stream`），回答完成后核验每个引用起点和对应断言。除直接匹配或明显冲突外，候选交由模型批量复核，缺少原文依据或核验超时的引用按未通过处理。核验通过率按引用时间点统计，不能代表整篇回答的准确率。
- **报告与追问历史**　按视频、目标和分析模式区分记录。首次打开视频且没有本地草稿时默认恢复最新报告，也可以在「历史报告」中切换。列表最多显示最近 100 份报告，每份恢复最近 100 轮追问，模型使用最近 10 轮。
- **Chrome 侧边栏扩展**：在 B 站、YouTube 和抖音视频页抓取链接并提交分析，B 站和 YouTube 完整视频页支持点击时间戳跳转（详见 [extension/README.md](extension/README.md)）。
- **Spring AI MCP Server**：内置 Streamable HTTP MCP 服务端（`/mcp`），可将视频库直接接入 Cursor、Claude Desktop 等外部 Agent 客户端。

---

## 系统流程

[![FOliO 系统流程，分为视频导入与任务调度、声画并行解析、证据检索与核验、按时间戳回看与追问四个阶段](docs/images/folio-flow.svg)](docs/images/folio-flow.svg)

<details>
<summary>查看任务复用、检索和核验的分支逻辑</summary>

1. **导入与调度**　Vue 工作台取得视频 ID 后，提交分析目标和模式。如果同一视频、目标和模式已有结果且语音和画面解析均已完成，API 返回 `200`，工作台直接读取报告。新任务经 RocketMQ 入队后返回 `202`，消费者通过 Redisson 加锁防重。
2. **声画解析**　优先复用已保存的 `VideoContext`。首次解析时，语音转写和关键帧识别并行执行，按原片时间对齐。系统从已有的音频分片提取最多 2,048 个波形采样点。任一路失败时，另一路仍可提供证据。
3. **取证与核验**　主分析对时间跨度不超过 5 分钟的上下文直接选取片段。更长的内容先复用或建立分块，全片概览从各非空窗口轮流选材，局部问题用向量与关键词召回候选块，再对原始片段重排。Critic 发现证据缺口时定向补查，格式问题则交给 Executor 改写。重试受轮次和预算限制。
4. **回看与追问**　工作台通过 SSE 接收进度和结果。`GET /analysis/timeline` 按视频、目标和模式返回引用与波形。点击报告中的 `[mm:ss]` 跳回原片。流式追问单独检索证据，逐步返回回答，最后附上引用和证据支持率。

</details>

---

## 技术栈

| 层次 | 核心技术 | 职责 |
| :--- | :--- | :--- |
| Web 前端 | Vue 3、Vite（rolldown-vite）、SSE、Marked | 视频导入、时间线回放、引用定位、笔记与流式追问 |
| 浏览器扩展 | Chrome Extension Manifest V3（Side Panel） | B 站、YouTube 和抖音当前页一键提交分析 |
| 后端服务 | Java 21、Spring Boot 3.5.9、Undertow、MyBatis-Plus、Flyway | 鉴权、媒体管理、任务编排、SSE 推送与 REST API |
| 消息与缓存 | RocketMQ 5.3.4、Redis 7.4、Redisson | 异步任务削峰、热缓存、分布式锁与速率限制 |
| 存储与检索 | MySQL 8.0、MinIO、Qdrant | 业务主数据、Checkpoint 真源、视频对象与向量检索 |
| 媒体与 AI | FFmpeg、Tesseract、yt-dlp、LangChain4j、Spring AI MCP | 音视频抽取、OCR、LLM 推理、ASR、Embedding 与 MCP 工具暴露 |
| 可观测性 | Spring Boot Actuator、Micrometer Prometheus | 健康检查与 `/actuator/prometheus` 指标暴露（独立管理端口 `9091`） |

---

## 快速开始

### 方式一：本地开发运行（推荐开发调试）

#### 1. 环境要求

| 工具 | 最低版本 | 说明 |
| :--- | :--- | :--- |
| JDK | 21+ | 后端编译与运行 |
| Node.js | 22+ | Web 前端与扩展单测 |
| Docker | Compose v2 | 编排 MySQL、Redis、MinIO、Qdrant 与 RocketMQ |
| FFmpeg 和 ffprobe | 5.0+ | 需要 libx264 和 AAC 编码器，用于播放兼容处理、音频切分与关键帧抽取 |
| Tesseract | 5.x（含 `chi_sim`、`eng`） | 中英文关键帧 OCR |
| yt-dlp | 支持 `--js-runtimes` 的版本 | 仅导入在线视频链接时需要 |

#### 2. 配置环境变量

```bash
cp .env.example .env
```

编辑 `.env`，替换数据库、Redis、MinIO、Qdrant 的示例密码，并填入 `LLM_API_KEY`（按需修改 `LLM_BASE_URL` 与 `LLM_MODEL`）。

> **提示**：
> - 全新初始化数据库时，`DB_USERNAME` 与 `MYSQL_APP_USER` 必须一致，且 `DB_NAME` 需与 `DB_URL` 中的库名一致（默认库名、数据库应用账号与 `MINIO_ACCESS_KEY` 均为 `folio`）。
> - **模型与服务隔离**：
>   - **LLM**（`LLM_BASE_URL`、`LLM_API_KEY`、`LLM_MODEL`）：兼容任意 OpenAI 协议服务，默认 Moonshot `https://api.moonshot.cn/v1` + `kimi-k2.6`（对该型号普通与流式请求均启用 instant 非思考模式 `thinking={"type":"disabled"}` 与 `temperature=0.6`；其他模型按通用方式请求）。
>   - **ASR**（`ASR_URL`、`ASR_API_KEY`、`ASR_MODEL`）：默认本地 `http://127.0.0.1:17868/v1/audio/transcriptions`，模型为 `sensevoice`，默认无密钥（留空不发 `Authorization` 头）。
>   - **Embedding**（`EMBEDDING_BASE_URL`、`EMBEDDING_API_KEY`、`EMBEDDING_MODEL`）：默认本地 `http://127.0.0.1:17868/v1`，模型为 `bge-small-zh-v1.5`，默认无密钥（留空不发 `Authorization` 头）。
>   - 三个服务的密钥完全隔离，不会跨服务复用或回退。
> - 使用默认语音和向量配置时，在另一个终端运行 `bash scripts/local-media/start.sh`，保持进程运行。首次启动会下载模型，见[本机模型服务说明](scripts/local-media/README.md)。
> - 若在部分 Linux 环境下使用静态版 `ffmpeg` 访问 `http://localhost:9000` 出现 DNS 解析异常，可将 `MINIO_ENDPOINT` 设为 `http://127.0.0.1:9000`。

#### 3. 启动中间件基础设施

```bash
./scripts/dev-up.sh
```

脚本会校验本地命令版本与 Compose 配置，拉起全部中间件并自动初始化 RocketMQ 分析主题。

#### 4. 启动后端服务

```bash
set -a && source .env && set +a
cd server
./mvnw spring-boot:run
```

检查健康状态：

```bash
curl http://127.0.0.1:9090/health
# {"code":0,"message":"success","data":"UP"}
```

#### 5. 启动前端工作台

```bash
cd client
npm ci
npm run dev
```

浏览器访问 `http://localhost:5173`（或 `http://localhost:5173/?demo` 直接查看演示界面）。

---

### 方式二：Docker Compose 全栈运行

先按上述步骤准备好 `.env`，将 `.env` 中的 `ROCKETMQ_BROKER_CONF` 改为 `./rocketmq/broker.docker.conf`，再通过 `app` profile 启动整套服务（包含中间件、后端与 Nginx 前端）：

```bash
docker compose --env-file .env --profile app up -d --build
```

启动后访问 `http://127.0.0.1:8080`。

> 说明：MinIO 官方自 2025 年 10 月起停止公开发布社区版容器镜像；若默认 `MINIO_IMAGE` 拉取失败，请在 `.env` 中通过 `MINIO_IMAGE` 指定镜像仓库或本地自建镜像。

停止本地服务（保留持久化数据目录）：

```bash
docker compose --env-file .env down
```

### 旧版本升级

- 新库、应用账号和 MinIO 默认账号均为 `folio`。已有数据可继续使用原账号、桶和数据库，设置 `DB_NAME` 和 `DB_URL` 指向同一个库。初始化参数不会重命名现有库或用户。
- 如需更换库名，先停写并备份，在新建的 `folio` 库中恢复数据和 `flyway_schema_history`，授予应用账号对应权限。核对迁移版本、行数与对象读写后再切换，保留原库用于回滚。
- 浏览器首次打开旧视频时会迁移目标与模式草稿。Redis 任务事件频道已改为 `folio:task-events`，请同步升级所有实例。
- 后端启动时 Flyway 自动执行 V4，创建 `follow_up_turns`。历史报告读取已有分析检查点，新追问写入 MySQL，删除视频时一并删除。旧 Redis 追问缓存不会自动迁移。
- 旧版文字稿若能与已保存的分析语音逐段匹配，可直接使用时间码。只有纯文本时仍可搜索、复制和下载 TXT。需要字幕时，点击「重新转写」并确认，系统会再次调用语音识别服务，可能产生费用。重试失败会保留原稿。
- 播放兼容处理只适用于新导入。旧视频若无法在浏览器播放，可以重新上传原文件，原有分析记录仍关联旧视频。

## 导入视频链接

登录后，一次粘贴一个视频链接或含链接的分享文案。导入成功后，工作台打开已保存的 MP4，可以播放并提交分析目标。请选择有权下载和处理的内容。

| 来源 | 支持的输入 |
| :--- | :--- |
| B 站 | BV / av 号、桌面和移动视频页、`b23.tv` 短链。保留 `p=2` 等分 P 参数 |
| YouTube | `watch?v=`、`youtu.be`、Shorts、嵌入页和直播回放。不会批量导入播放列表 |
| 抖音 | `/video/`、`modal_id` 弹窗、`v.douyin.com` 短链和分享页 |
| 其他 | 公网 HTTP(S) 视频直链和 yt-dlp 能处理的单视频页。直链的签名参数需要保持有效 |

- **本地运行**时先检查 `yt-dlp --version`、`ffmpeg -version`、`ffprobe -version` 和 `node --version`。`YTDLP_PATH` 指向可执行文件，`FFMPEG_DIR` 可指定含 ffmpeg 和 ffprobe 的目录。YouTube 使用 Node.js 22+ 和 [yt-dlp EJS](https://github.com/yt-dlp/yt-dlp/wiki/EJS)，建议使用官方发行包。Docker 后端镜像已包含这些工具。
- **访问受限**时，可在 `.env` 设置 `YTDLP_COOKIES` 为服务端可读的 Netscape 格式文件路径。使用容器时须只读挂载文件并填写容器内路径。个人本地环境也可设置 `YTDLP_COOKIES_FROM_BROWSER`，文件优先。不要把个人浏览器会话开放给不受信任的用户。
- **处理限制**为单个视频 2 GiB，每个后端实例最多同时处理两个导入任务，链接导入、单文件上传和分片合并共用该上限。下载、探测和转码合计最多 30 分钟，含存储的请求超时为 35 分钟。暂不支持正在直播的内容，短链展开失败时可粘贴完整视频页。公网部署须为下载进程设置网络出口限制，阻止其通过后续重定向或域名解析访问内网。
- **接口**沿用 `POST /media/upload-url`，使用 Bearer 登录令牌和表单字段 `url`。成功返回 `200` 和 `data.id` 等媒体摘要字段。失败时查看响应的 `message`。参数错误为 `400`，超限为 `413`，无法取得有效视频为 `422`，繁忙或限流为 `429`，工具不可用为 `503`，超时为 `504`。

---

## MCP Server 接入（可选）

后端集成 Spring AI MCP Server（Streamable HTTP，端点 `/mcp`），默认关闭。开启前在 `.env` 中配置：

```env
MCP_ENABLED=true
MCP_API_KEY=<至少 24 位的随机密钥>
MCP_USER_ID=<绑定查询的视频库用户 ID>
```

暴露的 4 个工具：
- `list_videos`：列出视频库中的视频与状态
- `search_video_evidence`：按问题检索指定视频的语音与画面文字证据
- `get_video_notes`：获取最近一次 Agent 分析生成的 Markdown 笔记
- `ask_video`：基于视频证据回答问题并返回引用支持率

客户端连接时在请求头携带 `Authorization: Bearer <MCP_API_KEY>` 即可调用 `http://127.0.0.1:9090/mcp`。

---

## 运行测试

[长视频评测指南和实测记录](scripts/video-eval/README.md)介绍如何测量时间段覆盖率、缓存复用和状态及时间线接口的并发读取延迟。实际提交分析可能产生模型费用。

仓库在 GitHub Actions CI（[.github/workflows/ci.yml](.github/workflows/ci.yml)）中自动执行以下测试与校验：

```bash
# 从仓库根目录运行。未安装媒体工具时，可用 (cd server && ./mvnw test) 跳过媒体实测。
# 媒体实测需要 Bash、yt-dlp、ffmpeg、ffprobe。素材在本地生成，不访问视频平台。
(cd server && FOLIO_MEDIA_SMOKE=1 ./mvnw verify)

# 前端单元测试与生产构建
(cd client && npm ci && npm test && npm run build)

# Chrome 扩展单元测试
(cd extension && node --test)

# 评测脚本离线测试
python3 -B -m unittest discover -s scripts/video-eval -v

# 部署脚本与 Compose 配置校验
bash -n scripts/dev-up.sh
docker compose --env-file .env.example config --quiet
docker compose --env-file .env.example --profile app config --quiet
```

---

## 项目结构

```text
FOliO/
├── client/                  # Vue 3 + Vite Web 工作台（含 DESIGN.md 与 Dockerfile）
├── server/                  # Spring Boot 3.5 后端服务、Video Agent、Flyway 迁移与 MCP Server
├── extension/               # Chrome Manifest V3 侧边栏扩展
├── scripts/                 # 本地中间件启动与初始化脚本（dev-up.sh）
├── rocketmq/                # RocketMQ Broker 宿主机与容器配置
├── docs/                    # 设计文档与界面截图
├── docker-compose.yml       # 基础设施与全栈 Compose 编排
├── .env.example             # 环境变量模板
├── CONTRIBUTING.md          # 贡献指南
├── SECURITY.md              # 安全说明与漏洞反馈
└── LICENSE                  # MIT 开源协议
```

---

## 常见问题

| 现象 | 排查方式 |
| :--- | :--- |
| 后端启动无法连接 MySQL / Redis | 运行 `docker compose --env-file .env ps` 确认容器处于 `healthy`，并核对 `.env` 密码 |
| 静态版 `ffmpeg` 读取 MinIO 预签名链接失败 | 在 `.env` 设置 `MINIO_ENDPOINT=http://127.0.0.1:9000` 避开静态 glibc DNS 解析问题 |
| 链接导入提示「源站限制访问」 | 核对视频权限、yt-dlp 版本和服务端 Cookie，详见[导入视频链接](#导入视频链接) |
| AI 接口返回 401 或模型不可用 | 分别检查 LLM（`LLM_BASE_URL` / `LLM_API_KEY` / `LLM_MODEL`）、ASR（`ASR_URL` / `ASR_API_KEY` / `ASR_MODEL`）与 Embedding（`EMBEDDING_BASE_URL` / `EMBEDDING_API_KEY` / `EMBEDDING_MODEL`），修改后重启后端 |
| 前端请求报 `Invalid CORS request` | 确认前端访问来源已加入 `.env` 的 `CORS_ALLOWED_ORIGINS` |

---

## 参与贡献与安全反馈

- 欢迎提交 Issue 或 Pull Request，详情请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)。
- 如发现安全漏洞，请遵循 [SECURITY.md](SECURITY.md) 中的私密披露方式，勿在公开 Issue 中披露细节。

## License

本项目采用 [MIT License](LICENSE) 开源协议。

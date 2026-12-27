# FOliO Chrome 扩展

打开视频页，在 FOliO 侧栏里选择分析模式、填写目标，就能查看分析进度和带时间戳的笔记。点击支持回放的时间戳，浏览器会在当前标签页定位到原片。扩展使用现有的 Spring Boot 服务。

侧栏采用和网页工作台一致的炭黑底色与黄绿色时码。上方的胶片插图随扩展安装，标题取自识别到的视频页。手动换片后，只有能确认是同一视频、同一分 P 时才会保留原标题。详见[侧边栏设计与验收](../docs/extension-sidepanel-design.md)。

## 功能范围

- 登录（账号请在网页端 `http://localhost:5173` 注册）
- 一键抓取当前标签页的视频链接（B 站视频页、B 站短链 `b23.tv`、YouTube `watch`/`shorts`/`live`/`embed`、`youtu.be`、抖音视频页、弹窗和 `v.douyin.com` 短链）。手动输入还支持 B 站 BV / av 号和带一个视频链接的分享文案
- 分析目标 + 模式（`AUTO` 先调 `/analysis/route` 让 AI 识别意图，失败回退通用模式）
- SSE 实时阶段进度（解析语音与画面 → 检索证据 → 拆解任务 → 生成结果 → 核验），阶段以时间线呈现四态
- 结果结构化渲染：结论/证据/建议等章节按卡片排版，「结果提示」单独做成警示条
- 结果里的 `[00:30]` 时间戳可点击，跳转当前标签页到视频对应位置（支持 B 站完整视频页和 YouTube，包括 youtu.be）。b23.tv、抖音及其他无法识别视频身份的链接展示只读时间戳
- 401 自动回到登录态；SSE 断线指数退避重连最多 3 次

本地文件上传和追问请使用网页工作台。侧栏暂不支持 Markdown 表格和嵌套列表。

## 加载扩展

1. 使用 Chrome 114 或更高版本，打开 `chrome://extensions`，右上角开启「开发者模式」
2. 点「加载已解压的扩展程序」，选择本 `extension/` 目录
3. 确保后端已启动（`./scripts/dev-up.sh` 后 `server/` 里 `./mvnw spring-boot:run`，健康检查 `curl http://localhost:9090/health`）
4. 在 B 站、YouTube 或抖音视频页点工具栏里的 FOliO 图标，侧边栏会自动预填链接

## 配置

| 需求 | 改哪里 |
| :--- | :--- |
| 后端地址 | `lib/config.js` 的 `API_BASE`（默认 `http://127.0.0.1:9090`，改完在 `chrome://extensions` 点「重新加载」） |
| 新增站点识别 | `lib/urlParser.js` |

`host_permissions` 已放行 `http://127.0.0.1:9090/*`（浏览器侧跳过预检），但 Chrome 仍会在 `POST` 请求中携带 `Origin: chrome-extension://<扩展ID>`；请从 `chrome://extensions` 复制扩展 ID，将其追加到服务端 `.env` 的 `CORS_ALLOWED_ORIGINS`（例如 `http://localhost:5173,http://127.0.0.1:5173,chrome-extension://<扩展ID>`）并重启后端。后端换端口/域名时同步更新 manifest.json 的 `host_permissions`。

## 目录结构

```
extension/
├── manifest.json       # MV3：tabs/sidePanel/storage 权限，无 content script
├── background.js       # 仅注册「点图标打开侧边栏」
├── assets/             # 折页标志、工具栏图标和胶片插图
├── sidepanel.html/css  # 侧边栏 UI（登录 / 导入 / 进度 / 结果）
├── sidepanel.js        # 主逻辑（api 信封移植、提交链路、SSE 消费）
├── lib/
│   ├── config.js       # API_BASE 常量
│   ├── urlParser.js    # 站点识别、来源预览和时间戳定位
│   ├── sseParser.js    # SSE 增量分帧解析（纯函数）
│   ├── stageProgress.js # 后端 TaskStage 到五阶段时间线的映射
│   ├── markdown.js     # 安全 Markdown 解析（纯函数）
│   └── markdownView.js # 使用 DOM API 渲染结果
├── tests/              # node:test 单测
└── package.json        # {"type":"module"}，仅为让 node --test 跑 ESM
```

## 测试

```bash
cd extension
node --test
```

需要 Node 22+（与仓库前端要求一致）。

## 手动验收清单

- [ ] `node --test` 全绿
- [ ] 未登录打开侧边栏 → 显示登录表单；错误密码 → 提示后端 message
- [ ] 登录成功 → 自动预填当前视频页链接；在非视频页点「抓取」→ 提示手动粘贴
- [ ] 提交后看到五个阶段依次点亮，COMPLETED 后折叠进度并展示笔记，「返回分析设置」可再次提交
- [ ] 改为另一分 P 时旧标题消失，点击旧结果的时间戳不会改动新页面
- [ ] 在 b23.tv 或抖音链接下，结果显示只读时码和回放范围说明
- [ ] 同一视频 + 同一目标重复提交 → 不报错，直接接管已有进度（409 路径）
- [ ] 停掉后端再提交 → 提示「无法连接后端服务」；重新启动后恢复
- [ ] 登录态过期（后端清 token）→ 自动回到登录表单

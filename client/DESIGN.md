# FOliO 工作台设计规范

方向：Claude 书卷沙龙工作台（2026-12-14 重构，严格遵循 Anthropic / Claude 设计系统）。改风格先改这份文件，再改代码。

## 1. 视觉主题与氛围

FOliO是一款视频学习与证据溯源 AI 工作台，气质像一间温暖、安静、从容的纸面书房（Literary Salon）。整体画布建立在暖羊皮纸色 `#F5F4ED` 之上，摒弃冷峻科技蓝与医疗灰绿，用暖灰层次、书卷衬线标题与唯一陶土橙主色 `#C96442` 传递「可信、克制、每条结论皆可回原片核验」的陪伴感。

记忆点：
- 首页致敬 Claude.ai 的仪式感构图：陶土橙FOliO星芒印记 + 衬线大问候 + 一体式大圆角导入卡片。
- 工作台采用「暖灰侧栏 + 无框羊皮纸对话阅读流 + 右侧 Artifacts 式原视频与证据面板」；结论中的 `[mm:ss]` 陶土时间戳胶囊一键回跳原视频并触发画框脉冲锚定。

## 2. 色板与角色

全部中性色带暖黄褐底调，禁用冷蓝灰、纯黑 `#000000` 与 AI 紫蓝渐变。

| Token | 值 | 角色与用途 |
| --- | --- | --- |
| `--bg` | `#F5F4ED` | Parchment 主画布（羊皮纸底） |
| `--rail-bg` | `#EFECE3` | Warm Linen 左侧视频库底色 |
| `--surface` | `#FAF9F5` | Ivory 卡片、Artifacts 侧板 |
| `--surface-elevated` | `#FFFFFF` | Pure White 输入框、弹窗等最高对比浮层 |
| `--sand` | `#E8E6DC` | Warm Sand 次按钮、用户对话气泡、活跃态底 |
| `--sand-hover` | `#DFDDD2` | 暖沙交互悬停底 |
| `--line` | `#EAE7DD` | Border Cream 轻分隔线 |
| `--line-strong` | `#DCD9CE` | Border Warm 描边、输入框外环 |
| `--ring-warm` | `#CFCBC0` | Ring Warm 悬停描边环 |
| `--ink` | `#141413` | Anthropic Near Black 主正文与标题 |
| `--ink-2` | `#4D4C48` | Charcoal Warm 次级正文、按钮字 |
| `--ink-3` | `#5E5D59` | Olive Gray 说明文字、辅助信息 |
| `--ink-4` | `#87867F` | Stone Gray 占位符、元数据、弱提示 |
| `--brand` | `#C96442` | Terracotta Brand 唯一主色：主 CTA、星芒、时间戳高亮 |
| `--brand-hover` | `#B55535` | 主色悬停加深 |
| `--brand-coral` | `#D97757` | Coral Accent 浅暖珊瑚辅助强调 |
| `--brand-soft` | `#F7EAE3` | 陶土浅底：时间戳胶囊、选中提示 |
| `--brand-ink` | `#9A4225` | 陶土深字：确保浅底对比度 ≥ 5.5:1 |
| `--danger` / `--danger-soft` | `#B53333` / `#FBECEB` | Error Crimson 错误与危险操作 |
| `--warn` / `--warn-soft` | `#A05E14` / `#F9F0E1` | 警告、断线重连、Critic 提示 |
| `--info` / `--info-soft` | `#386890` / `#EAF1F6` | 进行中状态（克制暖青灰蓝） |
| `--ok` / `--ok-soft` | `#3F6E52` / `#E9F2EC` | 完成态与支持率通过标记 |

## 3. 排版规则

严格遵守中文排版规范（零全量中文 webfont）：
- **衬线展示体**（`--font-serif`）：`'Newsreader', "Songti SC", "STSong", "Noto Serif CJK SC", "Source Han Serif SC", Georgia, serif`，仅用于品牌名、首页问候语与分析报告主标题，字重固定 `500`（严禁 `700+`）。
- **无衬线功能体**（`--font-sans`）：`'DM Sans', -apple-system, BlinkMacSystemFont, "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", "Noto Sans SC", sans-serif`，用于全部界面按钮、导航、正文与表单。
- **等宽体**（`--font-mono`）：`'JetBrains Mono', ui-monospace, "SF Mono", Menlo, Consolas, monospace`，仅用于代码与时间戳；所有数字与百分比强制 `font-variant-numeric: tabular-nums`。
- 正文 `14px / 1.65`，报告阅读正文 `15.5px / 1.78`（最大行宽 `68ch`）；字重只用 `400 / 500 / 600`；**全站禁用 `font-style: italic`**。

## 4. 组件样式

- **主按钮**：陶土橙 `#C96442` 底 + 象牙白 `#FAF9F5` 字，圆角 `10px`，按下 `scale(0.97)`。
- **次按钮（Warm Sand）**：`#FAF9F5` 或 `#E8E6DC` 底 + `0 0 0 1px #DCD9CE` 暖环，悬停环变 `#CFCBC0`。
- **一体式 Composer**：`#FFFFFF` 表面，圆角 `20px`，耳语阴影 `0 0 0 1px #E2DFD5, 0 4px 24px rgb(20 20 19 / 5%)`，内部分为上方文本区与下方工具栏。
- **选中态规范**：严格禁止卡片或列表项左侧竖线装饰（`border-left` / `inset` 竖条），选中统一采用整块暖沙底色 + 文字字重/颜色变化。
- **时间戳证据胶囊**：`#F7EAE3` 暖底 + `#9A4225` 深陶土字 + 等宽数字 + 播放三角，悬停反色为实心陶土橙。

## 5. 布局原则

- 桌面三栏：`264px` 暖羊皮侧栏（可折叠）｜自适应居中阅读对话区（无外盒框，直接铺在 `#F5F4ED` 纸面上）｜`390px` Artifacts 风格右侧视频与证据工作板（`#FAF9F5`）。
- 首页（未打开视频）：`264px` 侧栏 + 居中 Claude 沙龙式欢迎区与一体式导入 Composer。
- 1280px 以下：左侧栏收进抽屉，顶部融合式暖羊皮导航栏。
- 860px 以下：单列，原视频置顶，对话居中，证据与追踪紧随其后。

## 6. 深度与阴影层级

- Level 0（平铺）：`#F5F4ED` 主画布与正文流，无阴影。
- Level 1（边界）：`1px solid #EAE7DD` / `#DCD9CE`（侧栏分隔、Artifacts 边线、hairline 分区）。
- Level 2（暖环）：`0 0 0 1px #DCD9CE`（按钮、预设卡片、证据条目）。
- Level 3（耳语抬升）：`0 0 0 1px #E2DFD5, 0 4px 24px rgb(20 20 19 / 5%)`（Composer 卡片）。
- Level 4（弹层）：`0 0 0 1px rgb(20 20 19 / 8%), 0 12px 36px rgb(20 20 19 / 12%)`（登录弹窗、Toast）。

## 7. Do's & Don'ts

- **Do**：用中文状态与明确下一步提示；危险删除二次确认；保留 1.7+ 阅读行高；保持中西文空格（盘古之白）。
- **Don't**：禁止冷蓝灰、禁止纯黑、禁止斜体、禁止左侧竖线选中装饰、禁止把对话硬关进重阴影白盒子、禁止滥用常规加载提示占版面。

## 8. 响应式行为

- 1280px 断点：侧栏转为抽屉并启用焦点/滚动锁。
- 860px 断点：三栏塌缩为单列，触控按钮高度 ≥ 40px，无横向滚动条。

## 9. Motion 哲学

- 缓动：`--ease-out: cubic-bezier(0.23, 1, 0.32, 1)`、`--ease-drawer: cubic-bezier(0.32, 0.72, 0, 1)`。
- 时长：按钮按压 `140ms`，弹层/抽屉 `220ms`，仅动画 `transform` 与 `opacity`，绝不用 `transition: all` 或 `ease-in`。
- 唯一签名交互：点击 `[mm:ss]` 时间戳后，视频容器触发一次柔和的陶土橙内环呼吸提示。
- 全站尊重 `prefers-reduced-motion` 与 `@media (hover: hover) and (pointer: fine)`。

# FOliO Web 工作台

FOliO 的 Vue 3 + Vite 前端，提供本地视频分片上传、链接导入、原片播放、可缩放时间线、引用片段、分析笔记与流式追问。界面视觉规范见 [DESIGN.md](DESIGN.md)。

```bash
npm ci
npm run dev
```

## 本地检查

```bash
npm test          # 运行前端单元测试
npm run build     # 构建生产产物
```

开发服务器默认通过 Vite 代理访问 `http://localhost:9090`。后端地址不同时，在项目根目录 `.env` 中设置 `VITE_DEV_PROXY_TARGET`。前后端分开部署时设置 `VITE_API_BASE_URL`。

## 试用时间线

打开 [内置演示](http://localhost:5173/?demo) 即可体验截图中的建筑摄影课程。演示使用静态课件和示例数据，无需连接后端。点击引用片段定位画面，切换到笔记可点击时间戳回看。时间线获得键盘焦点后，方向键每次移动 1 秒，按住 Shift 每次移动 10 秒，Home 和 End 分别跳到开头和结尾。

真实视频从 `GET /analysis/timeline?id=…&goal=…&mode=…` 获取毫秒级引用及归一化音量。旧报告可以从 Markdown 的「视频证据」段恢复引用。若无可用波形，播放器保留进度轨。

## 文字稿与字幕

打开演示，点击顶部「文字稿」，搜索「台阶」，选择 08:42 的原句。画面上可开关字幕，播放器的前后跳转按钮会按语音段落定位。手动滚动或翻页会暂停跟随，点击「跟随播放」可恢复。长稿每页显示 100 段，搜索覆盖全部段落。导出菜单提供完整的 TXT、SRT 和 WebVTT。

真实视频沿用 `GET /analysis/transcription-status` 的纯文本结果和原有 SSE 完成事件。工作台随后按需请求 `GET /analysis/transcript?id=…`，只使用与正文匹配的 `segments`（`startMs`、`endMs`、`text`）。`incomplete` 表示部分语音未识别。只读接口不会触发转写。没有时间码时保留纯文本，重新转写需确认。旧服务未提供时间码接口时仅显示文本。

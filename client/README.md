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

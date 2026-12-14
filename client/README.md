# FOliO Web 工作台

FOliO 的 Vue 3 + Vite 前端，提供本地视频分片上传、链接导入、Agent 分析工作台、原视频时间戳回放、语义证据定位与流式追问。界面视觉规范见 [DESIGN.md](DESIGN.md)。

```bash
npm ci
npm run dev
```

常用命令：

```bash
npm test          # 运行前端单元测试
npm run build     # 构建生产产物
```

开发服务器默认通过 Vite 代理访问 `http://localhost:9090`。后端地址不同时，在项目根目录 `.env` 中设置 `VITE_DEV_PROXY_TARGET`；前后端分开部署时设置 `VITE_API_BASE_URL`。无需后端时可直接打开 `http://localhost:5173/?demo` 预览演示工作台。

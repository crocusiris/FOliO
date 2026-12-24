# FOliO 本机模型服务

仅用于本机开发，监听 `127.0.0.1:17868`。语音固定使用中文识别，按 15 秒窗口分段转写。窗口边界可能切断词语，实际精度受音频质量和分段影响，未作生产级精度保证。

## 运行

需要 `uv`、Python 3.12、`curl` 和 `ffmpeg`。在本目录运行以下命令。

```sh
./start.sh
```

虚拟环境、模型及下载缓存保存在 `${XDG_CACHE_HOME:-$HOME/.cache}/folio/local-media`。模型已有且 SHA256 校验通过时跳过下载；首次下载中断后，重新运行可续传。所有模型均下载到缓存目录，不会加入工作副本。

健康检查和推理接口

- `GET /health`
- `POST /v1/audio/transcriptions`
- `POST /v1/embeddings`

## B 站公开链接下载

如果系统代理使下载超时，可将本机 `.env` 的 `YTDLP_PATH` 设为本目录 `yt-dlp-direct.sh` 的绝对路径。脚本调用 PATH 中的 yt-dlp，禁用下载代理，按 4 MiB 请求分块。默认配置仍可使用系统代理。部署在容器内的后端需要单独设置能从容器访问的 ASR 和向量服务地址。

安装可选依赖 aria2（Ubuntu 可用 `sudo apt install aria2`）后，脚本会让 yt-dlp 通过 aria2c 对支持 Range 的直链最多开启 4 路分段下载，最小分段 4 MiB。也支持在 `~/.local/share/folio/aria2` 下安装用户级二进制和动态库。找不到可用的 aria2c 时，沿用 yt-dlp 的原生下载方式。封装格式与音视频合并仍由 yt-dlp 和 FFmpeg 处理。

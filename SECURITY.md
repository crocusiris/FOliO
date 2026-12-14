# 安全策略（Security Policy）

## 报告安全漏洞

如果你在 **FOliO** 中发现了安全漏洞（例如鉴权绕过、越权访问、命令注入、SSRF、密钥泄露等），请**不要**直接在公开的 GitHub Issue 中披露复现细节。

请通过 GitHub 仓库的 **Security → Advisories → Report a vulnerability**（私密漏洞报告通道）提交，或在联系维护者时附带：

1. 漏洞影响的模块与版本（或 Commit SHA）
2. 清晰的复现步骤或最小 PoC
3. 潜在安全影响评估与修复建议（如有）

我们会在收到报告后尽快确认、评估并协调修复与披露节奏。

## 部署安全建议

在自托管或公网部署前，请务必核对以下安全配置：

- **密钥隔离**：不要使用 `.env.example` 中的示例密码，切勿将 `.env` 或 `yt-dlp` 的 Cookie 文件提交到版本库。
- **端口暴露边界**：MySQL、Redis、MinIO、Qdrant、RocketMQ 以及 Spring Boot Actuator 管理端口（默认 `9091`）默认仅绑定 `127.0.0.1`；公网部署请通过反向代理仅暴露必要入口，严禁将中间件与管理端口直接暴露到公网。
- **MCP Server 鉴权**：仅在需要时开启 `MCP_ENABLED=true`，并使用不少于 24 位的高熵随机 `MCP_API_KEY`。
- **CORS 白名单**：将 `CORS_ALLOWED_ORIGINS` 精确收敛为可信前端域名，避免使用通配符。

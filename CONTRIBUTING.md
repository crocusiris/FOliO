# 贡献指南

感谢你对 **FOliO** 的关注！欢迎通过 Issue 反馈问题、提出功能建议，或直接提交 Pull Request 参与建设。

## 开发环境准备

- JDK 21+
- Node.js 22+
- Docker Compose v2
- FFmpeg 5.0+、Tesseract（含 `chi_sim` 与 `eng` 语言包）

首次拉取仓库后：

```bash
cp .env.example .env
# 填写本地密码与 SILICONFLOW_API_KEY 后启动基础设施
./scripts/dev-up.sh
```

## 提交 PR 前的自检清单

在发起 Pull Request 前，请确保本地通过所有自动化测试与配置校验：

```bash
# 1. 后端单元测试
cd server && ./mvnw test

# 2. 前端单元测试与生产构建
cd client && npm test && npm run build

# 3. 浏览器扩展单元测试
cd extension && node --test

# 4. 脚本与 Docker Compose 校验
bash -n scripts/dev-up.sh
docker compose --env-file .env.example config --quiet
docker compose --env-file .env.example --profile app config --quiet
```

## 代码与设计约定

- **前端视觉变更**：UI 风格与设计变量以 [client/DESIGN.md](client/DESIGN.md) 为单一事实来源；改动整体视觉风格前请先更新规范文档。
- **数据库变更**：统一通过 `server/src/main/resources/db/migration/` 下的增量 Flyway SQL 脚本提交，避免直接修改已发布的迁移版本。
- **配置与密钥**：禁止提交 `.env`、个人 cookie 文件或任何真实 API Key；新增环境变量请同步更新 `.env.example` 与 `README.md`。
- **提交信息**：推荐使用清晰的 Conventional Commits 前缀（如 `feat:`、`fix:`、`refactor:`、`docs:`、`test:`、`chore:`）。

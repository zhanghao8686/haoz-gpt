# HaozGPT

HaozGPT 是一个开源、自托管的 AI Agent 应用开发平台，首版聚焦模型配置、知识库、可视化工作流、工具与技能、调试和发布闭环。

## 工程结构

```text
haozgpt-web/       Vue 3 前端
haozgpt-server/    Spring Boot 4 Maven 多模块后端
db/migration/      Flyway 迁移 SQL
docs/              可公开长期文档
scripts/           验证和运维脚本
```

## 本地验证

```bash
./scripts/verify-structure.sh
./scripts/verify-frontend.sh
./scripts/verify-backend.sh
```

平台基础工程门禁和前端工作台交互基线已经完成，下一步建立数据库迁移与后端公共运行基础。

# HaozGPT 开发规则

## 通用约束

- 使用简体中文编写必要的代码注释和项目文档。
- Java 采用 21，后端采用 Spring Boot 4 和 Maven 多模块单体。
- 前端采用 Vue 3、TypeScript 和 Vite。
- 所有显式声明的 Java 方法添加通俗的中文方法注释。
- 只为当前任务增加依赖、目录和抽象，不创建无调用方的占位实现。
- 数据库迁移只写入根 `db/migration/`，所有表和字段必须包含中文注释。

## 模块边界

- `haozgpt-boot` 只负责装配和启动，不承载业务规则。
- 业务模块只拆分为 `system`、`knowledge` 和 `agent`。
- 跨业务模块只调用对方 `api` 包，不访问其 Controller、Service、Mapper 和 Entity。
- `knowledge` 和 `agent` 只通过能力端口使用模型、对象存储和向量存储，不直接依赖供应商 SDK。
- `core` 不依赖 `config`，没有真实代码时不创建空包。

## 复用边界

- Haoz Nexus 仅作为通用实现参考和选择性迁移来源，不整体复制 SmartAdmin。
- 不迁移 OA、商品、组织权限、代码生成、MySQL SQL、Redis 会话和品牌资源。
- 迁移实质代码时保留原许可证要求的版权与许可声明，并按本项目模块边界重构和验证。

## 验证

- 结构检查：`./scripts/verify-structure.sh`
- 前端检查：`./scripts/verify-frontend.sh`
- 后端检查：`./scripts/verify-backend.sh`
- 未实际运行的检查不得记录为通过。

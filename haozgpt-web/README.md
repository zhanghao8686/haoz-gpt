# HaozGPT Web

HaozGPT 前端工作台，使用 Vue 3、TypeScript、Vite、Pinia 和 Vue Router 构建。

## 开发

```bash
npm ci
npm run dev
```

默认访问 `http://127.0.0.1:5173`。开发环境需要同时启动 HaozGPT 后端，接口统一使用 `/api` 路径。

## 验证

```bash
npm test
npm run typecheck
npm run build
```

端到端测试：

```bash
npm run test:e2e
```

完整项目启动、配置和验收说明请返回仓库根目录查看 [README.md](../README.md)。

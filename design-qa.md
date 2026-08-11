# HaozGPT 工作流设计 QA

- source visual truth: 已确认的方案 1“独立精密工作台”本地视觉稿
- implementation: `http://localhost:53760/`
- viewports: `1440 × 1024`、`1280 × 800`
- state: 默认选中大模型节点；另验证新增节点、知识检索配置、连线、面板收起、调试台展开和草稿保存

## Comparison Evidence

- `output/playwright/comparison-1440x1024.png`
- `output/playwright/comparison-1280x800.png`
- `output/playwright/interaction-1280x800.png`

全视图以相同视口并排比较参考稿和实现。无需额外局部裁剪：原始尺寸下节点文字、工具栏、右侧表单、图标、边框和调试台均可辨认；交互状态另由浏览器快照和交互截图确认。

## Findings

没有遗留的 P0、P1 或 P2 问题。

- 字体与排版：沿用参考稿的 Inter、苹方和微软雅黑回退，字号、字重、截断及层级一致，无文字溢出。
- 间距与布局：深色功能栏、节点库、画布和检查器四区关系稳定，两个目标视口均无页面滚动或元素重叠。
- 颜色与视觉变量：深绿、青绿强调色、浅灰画布和节点状态色与方案 1 一致。
- 图片与图标：界面不需要位图资产；可见图标统一使用 Lucide，没有手绘 SVG、占位图或失真资源。
- 文案与状态：发布和真实调试结果按 Task 3 边界保持不可用或空状态；节点数量按实际可用项显示。
- 交互与可访问性：节点新增、选中、配置、连线、标签、收起、展开和保存均可操作；搜索框有可访问名称，键盘焦点样式可见。

## Patches Made

- 使用项目轻量节点和连线类型消除 Vue Flow 深层泛型错误。
- 检查器图标跟随所选节点类型。
- 为节点搜索框补充可访问名称。
- 清除 favicon 404 控制台噪声。
- 将 Vitest 加入统一前端验证脚本。

## Final Result

final result: passed

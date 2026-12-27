# 科研助手前端

运行环境为 Node.js 20.19+ 或 22.12+。在本目录执行 `npm ci` 和 `npm run dev`，打开 http://127.0.0.1:24681。开发代理连接科研后端 http://127.0.0.1:8091。

登录使用科研后端初始化的教师或管理员账号。生产部署时将 `dist/` 作为静态文件，并把 `/api/research` 转发到科研后端。

## 验证

- `npm test` 验证列表契约、任务状态、按原文块对齐译文和草稿冲突提示。
- `npm run build` 生成生产包。
- `npx playwright install chromium` 安装浏览器后执行 `npm run test:e2e`。
- 已安装 Chrome 的 Windows 环境可设置 `PLAYWRIGHT_CHANNEL=chrome`。
- 浏览器测试使用隔离端口24740。`workspace.spec.js` 使用接口夹具验证UI交互。
- `live-workspace.spec.js` 在 `RESEARCH_LIVE_TEST=1` 时连接真实科研后端，使用 `RESEARCH_TEST_USER` 和 `RESEARCH_TEST_PASSWORD`。该测试会创建独立验收项目、上传合成PDF并生成科研CSV图，账号和模型配置由运行环境提供。

## 阅读与草稿

PDF原文使用带Bearer认证的请求读取，PDF.js提供原生页面和文本层。点击段落可定位原页，有真实坐标时显示高亮。选中文字执行局部翻译，按住Alt悬停文本约650ms执行悬停翻译。整篇译文按原文块标识对齐，支持Markdown导出。

科研草稿编辑后先保留在当前浏览器，随后自动同步服务端。服务端版本冲突会保留本地编辑并提示，重新打开同一草稿可恢复本地内容。退出登录后，下一账号不能通过界面读取上一账号的草稿，草稿缓存键包含用户、项目和成果ID。

科研任务每3秒查询一次可见项目的真实状态。失败和部分完成保留原始服务提示，重试与取消都调用后端接口。

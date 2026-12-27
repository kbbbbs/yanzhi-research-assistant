# 研知科研助手

第九届传智杯 · 10040 赛道 · 国赛个人作品 · V1.1 RC7

研知帮助研究者确认综述中的每一句判断有什么证据。作者需先选择论文版本，再提出问题。系统把复合问题拆成可单独核验的命题，返回原文、页码和判断，写作时重新检查当前证据范围。

**在线演示**　[打开研知](https://8.210.180.54/)　评审登录说明见国赛完整作品包。公开仓库不保存评审口令、服务商密钥和线上数据。

## 先看一个案例

在演示项目“局部注意力的实验依据 · Transformer 双版与后续研究”中，打开“引用与前沿”，切换已确认的三轮记录。新部署的空库需自行导入文献，预置记录仅在在线演示环境中可用。

| 选中的材料 | 观察结果 |
| --- | --- |
| [原论文 v1](https://arxiv.org/pdf/1706.03762v1) 与 [v7](https://arxiv.org/pdf/1706.03762v7) | 第 10 页提出后续研究计划。图像、音频、视频实验均缺少直接支持。 |
| 增加 [Image Transformer](https://proceedings.mlr.press/v80/parmar18a.html) | 图像方向出现支持。第 5 页给出方法，第 6 页表 4 报告结果。 |
| 从本轮范围移出后续论文 | 图像方向恢复为证据不足。旧稿仍可追溯，跨轮沿用失效证据的写入会被拦截。 |

以上判断只针对对应范围。受控补查、相反证据与读取超时使用隔离测试材料。三轮核验走固定流程，自动规划功能单独验证。

## 项目与分工

个人独立参赛，参赛者负责需求、工程实现、技术方案、实测和交付。开发过程使用 AI 辅助编码与测试，参赛者审阅结果。项目沿用原有教学平台的部分 PDF、模型适配和基础组件，科研应用具有独立入口、项目、账号和数据存储。仅保留编译所需的共享类。

| 目录 | 用途 |
| --- | --- |
| `research-frontend/` | Vue 3、Vite、Element Plus。论文阅读、问答比较、图谱、任务和写作界面 |
| `ai-learning-backend/src/main/java/com/cupk/research/` | JDK 21、Spring Boot，负责项目授权、文献解析、检索、任务执行、证据核验和导出 |
| `research-worker/` | Python 表格提取与科研绘图，按指定数据和模板生成结果 |
| `scripts/research/` | Windows 启动脚本和 Nginx 反向代理配置 |
| `scripts/competition/` | 选定验收工具。整套离线验收另需论文原件、浏览器与预置依赖，详见各脚本要求 |

## 启动方式一 · Docker Compose

需要可用的 Docker Engine 与 Compose V2。首次构建需能下载镜像、Maven、npm、Python 和系统依赖。源码归档解压后在含本 README 的目录运行以下命令。

```sh
cp research.env.example research.env.local
```

Windows 可用 `Copy-Item research.env.example research.env.local`。先在本机编辑副本，替换下表中的安全配置，按需填写模型角色，再启动。

```sh
docker compose --env-file research.env.local -f research.compose.yml config --quiet
docker compose --env-file research.env.local -f research.compose.yml up -d --build
docker compose --env-file research.env.local -f research.compose.yml ps
```

访问 <http://127.0.0.1:24680>。前端代理到科研后端。Compose 同时启动 MySQL、Neo4j 和 GROBID。首次建库或模型初始化需要等待，可用 `docker compose --env-file research.env.local -f research.compose.yml logs --tail 80 backend` 在本机检查启动情况。停止服务用同一组参数执行 `down`，保留数据卷。

## 启动方式二 · Windows 本机开发

使用 JDK 21、Maven 3.9、Node.js 24、Python 3.12。确保 `JAVA_HOME` 指向 JDK 21。通过 `java -version` 和 `mvn -v` 确认生效。在仓库根目录创建并配置上述私有环境文件。默认 H2 独立存储，不需要手工导入 SQL。下列命令使用 PowerShell。

```powershell
python -m venv .venv
$env:Path = "$PWD\.venv\Scripts;$env:Path"
python -m pip install -r research-worker/requirements.txt -r research-worker/table-requirements.txt
docker run -d --name research-grobid -p 127.0.0.1:8072:8070 --memory 4g grobid/grobid:0.9.1-crf
$env:GROBID_URL = 'http://127.0.0.1:8072'
powershell -NoProfile -File scripts/research/start.ps1 -Build -PrivateConfig research.env.local
```

第二个终端从仓库根目录启动前端。

```powershell
Set-Location research-frontend
npm ci
npm run dev
```

访问 <http://127.0.0.1:24681>，开发代理连接 <http://127.0.0.1:8091>。新库首次创建 `teacher` 和 `admin` 账号，密码取自本机首次初始化设置。修改环境变量不会重置已有账号。

## 配置与服务边界

| 环境变量 | 设置 |
| --- | --- |
| `RESEARCH_JWT_SECRET` | 自行生成独立高强度随机值，建议至少 64 个随机字符 |
| `RESEARCH_BOOTSTRAP_PASSWORD` | 首次创建账号的密码。不要使用模板占位值 |
| `RESEARCH_DB_PASSWORD`、`RESEARCH_NEO4J_PASSWORD` | Compose 数据库和图存储凭证，分别设置 |
| `AI_GENERATION_BASE_URL`、`AI_GENERATION_API_KEY`、`AI_GENERATION_MODEL` | 生成服务地址、对应凭证与模型名 |
| `AI_PLANNING_BASE_URL`、`AI_PLANNING_API_KEY`、`AI_PLANNING_MODEL` | 规划模型。使用独立服务时三项一起填写。复用生成服务时保持同组配置一致 |
| `AI_EMBEDDING_BASE_URL`、`AI_EMBEDDING_API_KEY` | 向量服务，模型为 `Qwen/Qwen3-VL-Embedding-8B` |
| `AI_OCR_BASE_URL`、`AI_OCR_API_KEY` | OCR 服务，模型为 `deepseek-ai/DeepSeek-OCR` |
| `GROBID_URL`、`RESEARCH_OCR_POLICY` | 文档解析地址与 OCR 策略。Compose 默认连接内部 GROBID |

各角色使用与对应地址匹配的凭证。模型及外部检索依赖服务商可用性、授权与额度。使用公开论文验证，避免向第三方传输未获授权的材料。仓库提供通用部署配置，公网环境的 TLS、限额网关及预置数据由服务器独立管理。

## 复查与测试

在仓库根目录执行。以下命令用于快速复核，完整历史验收范围及限制见参赛技术文档。

```powershell
Push-Location ai-learning-backend
mvn "-Dtest=ScientificClaimValidatorTest,ScientificAuthorScopeTest,ResearchDiscoveryTest,ScholarlyP0StructureTest" test
Pop-Location
Push-Location research-frontend
npm ci
npm test
npm run build
Pop-Location
```

当前交付检查使用缓存中的 Maven 与前端依赖。后端打包成功，上述 Java 测试 35 项通过，前端测试 214 项通过，生产构建成功。Compose 配置已静态校验。未把这次构建检查计作全量离线验收、全新网络环境安装或公网全链路验证。

## 版本与来源

[HISTORY.tsv](HISTORY.tsv) 将本项目自建立以来的 134 次提交逐一映射到科研源文件的公开历史，保留原始提交标识、时间与主题。出于信息保护，移除了作者联系信息、开发会话、环境数据、源文献和无关项目文件，提交哈希随之改变。仅有文档、记录或其他未入选路径变化的提交保留时间和主题。RC7 交付提交统一收录开发工作区的未提交修复，不把这些修复回填至较早日期。

参赛源文件按 RC7 清单逐项校验。清单中 417 个文件的 415 个保持原字节，另两处为本地 JDK 目录改从 `JAVA_HOME` 获取、测试夹具联络邮箱替换为保留域名。额外附加构建忽略规则及交付说明。项目中为测试构造的占位值和本机开发默认值不能用于公网。

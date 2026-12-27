# 研究模块断网验收入口

容器的唯一研究套件入口是 `python3 -I -B /runner/accept.py`。宿主负责提供本地镜像、指定网络命名空间、准备只读输入和新建结果目录。入口不会拉取镜像、安装依赖或运行 Maven，也没有关闭隔离检查、只挑部分测试的命令行选项。

## 使用本轮冻结的离线包

将源码包和离线环境包分别解压到本机短路径。使用 Windows、Python 3.12 和已启动的 Docker Desktop Linux 引擎。容器使用 2 个 CPU，内存限额为 4 GiB。镜像以 OCI 索引 ID 标识，本次使用 Docker Desktop 的 containerd 镜像存储。下面以 `E:\P0\源码` 和 `E:\P0env` 为例。

~~~powershell
python -B E:\P0env\replay.py --source E:\P0\源码
python -B E:\P0env\replay.py --source E:\P0\源码 --run all --out E:\P0test1
~~~

第一条校验两个镜像、输入文件、五份文献和交付源码的实际字节。第二条导入本地镜像，使用新目录依次执行整套和三项真实 HTTP 检查。单独执行可将 `all` 改为 `suite` 或 `http`。每次指定新目录。全栈结果看 `suite/verified.json`，HTTP 结果分别看三个场景各自的 `verified.json` 与 `results/http-proof.json`。直接使用交付源码可保留当次测试所用的行尾。

本次全栈镜像使用已展开的只读 Linux 运行目录 `/inputs/ui-runtime`。其 22,812 个文件与源码、依赖一同逐项核对。Docker Desktop 跨文件系统校验这些小文件需要数分钟。下文另列从本机 Maven 缓存与工具归档重新准备环境的操作。

## 恢复整套验收

在有本机 Docker Desktop Linux 引擎访问权限的 Windows 会话中，从仓库根目录执行。默认与仓库同级的 `work/research-args` 提供类路径，`work/docker-goal/papers` 提供五份原件。可用 `--work` 指定另一个验收目录，其父目录须有 `research-args`。目录不得位于源码或论文目录内。

~~~powershell
python -B scripts/competition/offline/resume.py --check
~~~

该命令只检查本机上下文、Linux 引擎和本机镜像 ID 列表，既不创建容器，也不拷贝依赖。若返回 `ENGINE_ACCESS_DENIED`，当前执行会话无法读取本机引擎。若返回 `IMAGE_NOT_CACHED`，缓存中没有可选镜像。出现 `SELECT_LOCAL_IMAGE` 后，使用经人工审查、符合下表的本地镜像完整 ID。启动器不会将第一个镜像视为可信镜像。

~~~powershell
python -B scripts/competition/offline/resume.py --check --image $localImageId
python -B scripts/competition/offline/resume.py --image $localImageId
~~~

带 ID 的检查会核对镜像系统与 ID、论文摘要、本地依赖清单、共享类与前端源码是否就绪。`PREFLIGHT_ONLY` 仅表示宿主预检成功。镜像里的编译器、运行依赖和浏览器需要在容器内验证。正式执行会创建新的 `accept-<随机标识>` 目录，再按下述全栈流程冻结源码。仅当本次 `run/verified.json` 存在、`full_stack` 为真且所有证据复核通过时，整套自动化检查方可计为通过。脚本不拉镜像，不启动 Desktop，不变更管道权限。

## 分步重建快照

宿主仅运行 Python。先准备已启动的本地 Linux 引擎、经审查的本地镜像、构建生成的共享 aiacademy 类、已有 Maven 依赖缓存、Windows 研究模块的类路径文件以及核对过的五份原件。类路径文件只提取引号内的 JAR 路径，不执行其中的其他参数。禁止用项目根目录或用户目录代替输入目录。下列命令在仓库根目录执行，变量指向对应的本机路径，输入与结果目录每次使用全新路径。引擎不可用时不得将应用或 JVM 改在宿主运行。

~~~powershell
python -B scripts/competition/offline/stage.py --source-only --with-ui --args $classpathFile --out $inputs --papers $papers
python -B scripts/competition/offline/launch.py --image $localImageId --with-ui --inputs $inputs --papers $papers --out $newRun
~~~

镜像 ID 必须是本地完整的 sha256 摘要。启动器不会启动 Desktop 或拉取镜像。它固定连接本机命名管道，先创建容器、检查实际配置和挂载，再启动。结束后仅移除自己创建的容器。容器内编译所用源码必须与仓库的研究模块主程序和测试源码逐文件相同。旧编译模式只用于回顾历史数据，当前启动器不会接受只含字节码的快照。

## 以归档提供 Linux 前端环境

本轮的五个工具包（browser、libs、modules、node、npm，扩展名均为 .tgz）按 `browser_suite.runtime_hashes()` 中的固定指纹核对。以已验证的 Debian 13 JDK 21 后端镜像为基底，使用 `Dockerfile.ui-runtime` 创建仅含运行路径的镜像。默认后端标签为 `research10040-p0-java:20261226`，本轮所用镜像 ID 为 `sha256:4263a85aaadf2b386ea68c1673c5591e7f0ec8000e791fa9be8685e30894cfc8`。

~~~powershell
docker build --network none --pull=false -f scripts/competition/offline/Dockerfile.ui-runtime -t research10040-p0-ui-archives:local scripts/competition/offline
python -B scripts/competition/offline/stage.py --source-only --with-ui --ui-runtime $archives --args $classpathFile --out $inputs --papers $papers
python -B scripts/competition/offline/launch.py --image $localImageId --with-ui --inputs $inputs --papers $papers --out $newRun
~~~

`$localImageId` 取上一步新建镜像的完整 ID。Java 检查完成后，验收程序在独立 tmpfs 目录解包。只接收普通文件、目录和指向归档内部可执行文件的 npm 链接。它校验每包的路径、重复项、条目数量与展开大小。

## 容器契约

| 配置 | 要求 |
| --- | --- |
| 网络与权限 | Linux，`--network none --user 10001:10001 --cap-drop ALL --security-opt no-new-privileges --read-only`。不得暴露 Docker 套接字、宿主网络或凭据。 |
| 镜像 | `java` 和 `javac` 均为 21，Python 3 可导入 matplotlib.pyplot 与 numpy。图表 worker 依赖见 `research-worker/requirements.txt`。 |
| 前端环境 | 建议 Node 22.12 以上受 Vite 支持的版本及 npm。Linux 依赖位于 `/opt/research-ui/node_modules`，同级 `package-lock.json` 须匹配源码。与 Playwright 版本匹配的 Chromium 及系统库已离线安装，浏览器目录为 `/ms-playwright`。Windows 的 node_modules 不能复用。 |
| 临时存储 | `/tmp` 为独立 3 GiB tmpfs。项目镜像若只有 JRE，不能用于本次源码编译。仅在两个分步命令中同时省略 `--with-ui` 才执行纯后端检查，此时不能认定全栈联调通过。 |
| `/runner` | 本目录只读。`suite.json` 固化 JAR 顺序、资源与测试下限。 |
| `/inputs` | 只读。包含扁平类路径 `classes/`、`lib/*.jar`、`research-worker/chart_worker.py`、`research-worker/pdf_tables.py`、`papers.sha256` 和 `SHA256SUMS`。 |
| `/papers` | 只读。固定 5 份 PDF。文件名清单见 `accept.py` 中的 `PAPERS`。 |
| `/tmp` | 可写、可执行的临时卷。独立工作树、Python 别名、图表缓存和启动器编译输出都使用此卷，需留足文件上传与解析空间。 |
| `/results` | 仅用于本次执行的新目录，UID 10001 可写。已有 `summary.json` 或 `tests.tsv` 时拒绝复用。 |

两个清单均按每行 64 位十六进制 SHA-256、两个空格和相对路径编写，路径分隔符为正斜线。`papers.sha256` 覆盖 `/papers` 全部文件。`SHA256SUMS` 覆盖 `/inputs` 下除其自身外的全部文件，包括 `papers.sha256`。外层必须核对输入快照来源并使用实际待验代码重建快照。清单本身无法证明来源，也无法检出生成快照之后的源码修改。

## 验收次序

1. 检查 Linux 进程身份、权限、挂载读写标记、内核接口清单与 IPv4/IPv6 路由。仅接受 `lo`，拒绝默认路由。Linux 为不可达地址保留的 IPv6 null route 不具备转发能力，只有匹配无下一跳、拒绝标记与最大度量的内核占位条目可以保留。无需外部探测。
2. 在启动任何 Java 进程前核对两个清单、5 份不同 PDF 的文件头、必要工作脚本和测试资源，检查 182 个 JAR 的名称与 ZIP CRC，核对研究测试类基线。
3. 建立临时工作树，使用独立环境检查 JDK 和图表包。以 JDK 21 联合编译启动器以及 sources/main 和 sources/test 中的研究模块源码。启用 -proc:none 与 -parameters，拒绝混用旧的研究模块字节码。
4. 再次检查隔离。显式选择 `com.cupk.research` 下所有后缀为 `Test`、`Tests`、`IT` 的顶层类，包括 `MixedMultipartIT` 与 `RealPaperAcceptanceIT`。为 Mockito 配置本地 javaagent。测试进程最长 1800 秒。启动器单独运行时只负责写事件，必须通过 `accept.py` 判定结果。
5. 51 个基线类至少包含 304 个方法，逐类核对下限。发现的新增类也必须有通过记录。当前用例以类名和方法名标识，未来引入参数化、重复或动态测试前须先扩展唯一标识和相应验证。
6. 宿主独立复核执行状态和 T06 回执。五次运行需具有不同的任务和范围 ID，A、C 的版本相同，B 与 D01 使用相同三份，F7 与 FT 补测排除早版。B 的方法页及实验页必须有可定位的证据。D13 先把 B 的终检句写入 B 稿，再把同一写入内容提交给 C 稿，要求返回 422、NOT_ADOPTABLE 与 OUT_OF_SCOPE，C 的原稿和书目不变，B 的历史仍可回看。任一环节失败均不能产生最终 verified.json。

7. 全栈模式运行至少 33 个前端单测、Vite 构建和 72 个模拟接口场景。仅在同一断网容器的回环地址上启动研究服务和 Vite，端口分别为 8091 和 24740，临时登录凭据不保存。至少 7 个真实服务场景必须全部通过，禁用重试。文件筛选按完整文件名匹配，避免模拟场景误选真实联调用例。
8. 同时核对两份 Markdown 稿件、图表截图、两组 D02 摘要与图注。正确表末点 2.99，错行表末点 2.90，二者都应标明需对原表人工核实。复核输入摘要、行数、首末差、禁止直接采用。D11 与 T08 在同一场景中先确认混合写入被整体拒绝，再丢弃首次成功响应，从页面重试并比较回执、修订、句数和书目。换内容复用键与过期票据须分别返回 KEY_CONFLICT 和 REV_CONFLICT。全部合格句被手改后不能发核验稿下载票据。只在 `writing-safety.json` 保存状态码、公开错误码、计数和布尔结果。

## 真实范围与越界复查

每次 A、B、C 从预览前到终检返回，单独记录研究存储层的按版本取文、锁行及整库读取，以及检索、模型替身的调用次数。实际读取版本集合须非空且恰为已选版本。整库读取、直接打开文件、未选读取和两类外部调用必须为零。另用本项目之外的账号读取该执行范围，须返回 404，响应体不得带范围或文献标识。这些观察只覆盖上述调用边界和时间段，不能代替内核网络检查或其他入口的权限测试。

D13 再用 C 的真实执行号、范围号及终检修订提交原 B 的选句，要求返回 422、NOT_ADOPTABLE 和 NOT_VERIFIED。两次拒绝后，C 的正文、书目与修订均须保持原样。在 t06.json 中分别核对 readAudit 与 D13。

9. P06 通过两页 PDF 的第二页原生文字层选段，再回到原件。记录实际框与文字的重叠，或实际显示的页码、原句和无坐标提示。纯文本对照必须回到原页且无叠框。额外中断真实 PDF 的文件请求，检查原件不可预览时仍可阅读解析段落；重解析后只允许请求原来冻结的修订，对比旧页码、原句和原块。保存三张截图、两份定位回执和真实下载的核验结果 Markdown。复核下载中的当次版本、原句、页码和未选文献排除条件。

## 判定与结果

- 必须同时满足本次容器退出码为 0、`summary.json` 的 `status` 为 `PASS`、`tests.tsv` 的最终总计和逐方法记录一致。结果目录不可复用。
- `tests.tsv` 以制表符分隔。`CASE` 记录类名、方法名、状态。`TOTAL` 依次记录发现、开始、通过、失败、跳过、中止、失败容器、跳过容器、中止容器的数量。此处容器指 JUnit 测试节点。`DIAG` 只保留异常类型和研究代码中的位置，不保留异常消息、原文或完整 Spring 日志。
- 缺依赖、非零进程退出、超时、中断、记录不完整、跳过、中止、失败、重复记录、漏测类、低于方法下限均不能通过。前置检查即失败时可能没有 TSV，进程被强制终止时可能没有摘要。
- 入口检查 5 份 PDF 的静态完整性。现有 `RealPaperAcceptanceIT` 实际处理两个 Attention 版本和 Image Transformer。通过全栈检查只证明列入的自动化场景。图片版、长书、远程 OCR、跨账号操作及其余人工检查仍须独立证据。

## 补充真实 HTTP 验收

用当前提交生成的源码快照依次运行以下三项。每次使用全新的输出目录。三项均在隔离容器内启动研究服务，以回环 HTTP 和独立 H2 文件库操作。使用的镜像还需提供 pypdfium2，用于独立核对长书页码。

~~~powershell
python -B scripts/competition/offline/launch_http.py intake --image $localImageId --inputs $inputs --papers $papers --out $newIntakeRun
python -B scripts/competition/offline/launch_http.py real-scope --image $localImageId --inputs $inputs --papers $papers --out $newScopeRun
python -B scripts/competition/offline/launch_http.py limits --image $localImageId --inputs $inputs --papers $papers --out $newLimitsRun
~~~

intake 检查双账号、并发同名、同名混传、FI 第 12 页原图、服务重启后的原件以及 FL 第 50、270、500、541 页。real-scope 将三份原论文逐份上传，按 A、B、C 三个范围执行，检查 B 的核验稿、C 的写入拒绝以及另一账号读取证据和下载票据时的实际响应。limits 发送实际 multipart 请求，覆盖 500 MB（500000000 字节，含分段头及边界）请求体及分块上传再加一个字节、200 MiB PDF、20 MiB 文本、50/51 份文件与 1000/1001 页，并检查问答、比较、关系图和综述的选择数量边界。每项以该次 verified.json 和 results/http-proof.json 为凭据。

## 主机无 JVM 回归

在仓库根目录运行 `python -I -B -m unittest discover -s scripts/competition/offline -v`。该命令仅使用 Python 标准库、合成临时文件和模拟的子进程结果，不会调用 Docker、Java 或网络。该回归不能代替上述容器内研究套件。

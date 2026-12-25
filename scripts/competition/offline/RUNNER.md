# 研究模块断网验收入口

容器的唯一研究套件入口是 `python3 -I -B /runner/accept.py`。宿主负责提供本地镜像、指定网络命名空间、准备只读输入和新建结果目录。入口不会拉取镜像、安装依赖或运行 Maven，也没有关闭隔离检查、只挑部分测试的命令行选项。

## 在验收机上重建快照

宿主仅运行 Python。先准备已启动的本地 Linux 引擎、经审查的本地镜像、构建生成的共享 aiacademy 类、已有 Maven 依赖缓存、Windows 研究模块的类路径文件以及核对过的五份原件。类路径文件只提取引号内的 JAR 路径，不执行其中的其他参数。禁止用项目根目录或用户目录代替输入目录。下列命令在仓库根目录执行，变量指向对应的本机路径，输入与结果目录每次使用全新路径。引擎不可用时不得将应用或 JVM 改在宿主运行。

~~~powershell
python -B scripts/competition/offline/stage.py --source-only --args $classpathFile --out $inputs --papers $papers
python -B scripts/competition/offline/launch.py --image $localImageId --inputs $inputs --papers $papers --out $newRun
~~~

镜像 ID 必须是本地完整的 sha256 摘要。启动器不会启动 Desktop 或拉取镜像。它固定连接本机命名管道，先创建容器、检查实际配置和挂载，再启动。结束后仅移除自己创建的容器。容器内编译所用源码必须与仓库的研究模块主程序和测试源码逐文件相同。旧编译模式只用于回顾历史数据，当前启动器不会接受只含字节码的快照。

## 容器契约

| 配置 | 要求 |
| --- | --- |
| 网络与权限 | Linux，`--network none --user 10001:10001 --cap-drop ALL --security-opt no-new-privileges --read-only`。不得暴露 Docker 套接字、宿主网络或凭据。 |
| 镜像 | `java` 和 `javac` 均为 21，Python 3 可导入 matplotlib.pyplot 与 numpy。图表 worker 依赖见 `research-worker/requirements.txt`。 |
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
5. 50 个基线类至少包含 297 个方法，逐类核对下限。发现的新增类也必须有通过记录。当前用例以类名和方法名标识，未来引入参数化、重复或动态测试前须先扩展唯一标识和相应验证。
6. 宿主独立复核执行状态和 T06 回执。五次运行需具有不同的任务和范围 ID，A、C 的版本相同，B 与 D01 使用相同三份，F7 与 FT 补测排除早版。B 的方法页及实验页必须有可定位的证据。任一环节失败均不能产生最终 verified.json。

## 判定与结果

- 必须同时满足本次容器退出码为 0、`summary.json` 的 `status` 为 `PASS`、`tests.tsv` 的最终总计和逐方法记录一致。结果目录不可复用。
- `tests.tsv` 以制表符分隔。`CASE` 记录类名、方法名、状态。`TOTAL` 依次记录发现、开始、通过、失败、跳过、中止、失败容器、跳过容器、中止容器的数量。此处容器指 JUnit 测试节点。`DIAG` 只保留异常类型和研究代码中的位置，不保留异常消息、原文或完整 Spring 日志。
- 缺依赖、非零进程退出、超时、中断、记录不完整、跳过、中止、失败、重复记录、漏测类、低于方法下限均不能通过。前置检查即失败时可能没有 TSV，进程被强制终止时可能没有摘要。
- 入口检查 5 份 PDF 的静态完整性。现有 `RealPaperAcceptanceIT` 实际处理两个 Attention 版本和 Image Transformer；仅凭本套件结果不能认定图片版、长书、真实远程 OCR、表格 worker 或浏览器联调已验收。

## 主机无 JVM 回归

在仓库根目录运行 `python -I -B -m unittest discover -s scripts/competition/offline -p test_accept.py -v`。该命令仅使用 Python 标准库、合成临时文件和模拟的子进程结果，不会调用 Docker、Java 或网络。该回归不能代替上述容器内研究套件。

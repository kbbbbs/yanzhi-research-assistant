<template>
  <div v-if="!user" class="login-page">
    <section class="login-intro">
      <div class="brand-mark">研</div>
      <span class="eyebrow">RESEARCH WORKSPACE</span>
      <h1>从一篇论文，<br />走向新的问题。</h1>
      <p>阅读原文，追溯证据，连接研究。</p>
      <div class="login-rule" />
      <span class="muted">文献 · 阅读 · 分析 · 写作</span>
    </section>
    <form class="login-card" @submit.prevent="login">
      <h2>登录科研工作区</h2>
      <p class="muted">教师与管理员账号</p>
      <label
        >用户名<el-input
          v-model="credentials.username"
          autocomplete="username"
          placeholder="请输入用户名" /></label
      ><label
        >密码<el-input
          v-model="credentials.password"
          type="password"
          show-password
          autocomplete="current-password"
          placeholder="请输入密码" /></label
      ><el-alert
        v-if="loginError"
        :title="loginError"
        type="error"
        :closable="false"
      /><el-button
        native-type="submit"
        type="primary"
        :disabled="!canLogin"
        :loading="busy"
        class="login-submit"
        >登录</el-button
      >
    </form>
  </div>
  <div v-else class="workspace">
    <aside class="sidebar">
      <a
        class="brand"
        href="#"
        title="科研工作台"
        @click.prevent="guardedTransition(goHome)"
        ><span class="brand-mark small">研</span>
        <div>研知<span>科研助手</span></div></a
      >
      <div v-if="projects.length" class="project-switcher">
        <span class="small-label">研究项目</span
        ><el-select
          :model-value="projectId"
          :disabled="switching"
          placeholder="选择项目"
          @change="changeProject"
          ><el-option
            v-for="(project, index) in projects"
            :key="project.id"
            :label="project.title || project.name"
            :value="project.id">
              <span>{{project.title || project.name}}</span>
              <small v-if="project.paperCount!=null" class="visit-mark">
                {{project.paperCount}} 篇{{ index===0 && project.lastVisitedAt?' · 最近使用':'' }}
              </small>
            </el-option></el-select
        ><button class="new-project" @click="projectDialog = true">
          ＋ 新建项目
        </button>
      </div>
      <nav v-if="projectId" class="main-nav" aria-label="科研功能">
        <button
          v-for="item in navigation"
          :key="item.id"
          :class="{ active: tab === item.id }"
          :aria-label="item.name"
          :title="item.name"
          @click="item.id !== tab && guardedTransition(() => (tab = item.id))"
        >
          <component :is="item.icon" /><span>{{ item.name }}</span
          ><span
            v-if="item.id === 'tasks' && activeTasks.length"
            class="nav-count"
            >{{ activeTasks.length }}</span
          >
        </button>
      </nav>
      <div class="sidebar-bottom">
        <span class="account-avatar">{{
          user.username?.slice(0, 1)?.toUpperCase()
        }}</span>
        <div>
          <strong>{{ user.username }}</strong><small>{{
            user.role === "admin" ? "管理员" : "教师"
          }}</small>
        </div>
        <button title="退出登录" @click="logout"><SwitchButton /></button>
      </div>
    </aside>
    <main class="main-panel">
      <header class="topbar">
        <div class="breadcrumb">
          {{ currentProject?.title || "科研工作区" }}<span>/</span
          >{{ currentNavigation.name }}
        </div>
        <div v-if="projectId" class="compact-project">
          <select aria-label="切换研究项目" :value="projectId" :disabled="switching" @change="changeProject($event.target.value);$event.target.value=projectId">
            <option v-for="p in projects" :key="p.id" :value="p.id">{{p.title||p.name}}</option>
          </select>
          <button type="button" aria-label="新建研究项目" @click="projectDialog=true">＋</button>
        </div>
        <div class="topbar-status">
          <span :class="['connection-dot', { offline: connectionError }]" />{{
            connectionError ? "连接中断" : "工作区已连接"
          }}<el-button size="small" text @click="refreshAll">刷新</el-button>
        </div>
      </header>
      <div v-if="globalError" class="page-error">
        <el-alert
          :title="globalError"
          type="error"
          show-icon
          :closable="true"
          @close="globalError = ''"
        />
        <el-button v-if="globalError === '该内容不可用'" text @click="goHome"
          >返回项目</el-button
        >
      </div>
      <section v-if="!projectId" class="empty-project">
        <FolderOpened />
        <h2>开始一个研究项目</h2>
        <p>为一个问题建立论文集合，阅读、比较并保存研究成果。</p>
        <el-button type="primary" @click="projectDialog = true"
          >新建项目</el-button>
        <el-button :loading="samplePending" :disabled="switching" @click="openSample">体验 Transformer 样例</el-button>
      </section>
      <template v-else>
        <section v-if="tab === 'workbench'" class="page-content">
          <div class="page-heading">
            <div>
              <span class="eyebrow">科研工作台</span>
              <h1 class="workspace-project-title">
                {{ currentProject?.title || currentProject?.name }}
              </h1>
              <p>从项目论文中选择本次研究范围，或继续查看已有任务和草稿。</p>
            </div>
          </div>
          <aside v-if="currentProject?.sample" class="sample-note" data-testid="sample-context">
            <strong>Transformer 评审样例</strong>
            <p>预置 {{samplePapers.length}} 份论文摘录和 {{sampleResults.length}} 份只读简报。下方任务均为本项目新运行的记录。</p>
            <div class="inline-actions">
              <el-button v-for="p in samplePapers" :key="p.id" size="small" @click="openPaper(p)">阅读摘录 · {{paperTitle(p)}}</el-button>
              <el-button v-for="item in sampleResults" :key="item.id" size="small" @click="openHistory('result/'+item.id)">回看预置简报</el-button>
            </div>
          </aside>
          <div class="library-summary">
            <div>
              <span>{{ papers.length }}</span>份文献
            </div>
            <div>
              <span>{{ activeTasks.length }}</span>项进行中
            </div>
            <div>
              <span>{{ writingArtifacts.length }}</span>份写作成果
            </div>
          </div>
          <div class="inline-actions">
            <el-button type="primary" @click="tab = 'library'"
              >进入论文库</el-button
            >
            <el-button @click="tab = 'tasks'">全部任务</el-button>
            <el-button @click="tab = 'writing'">继续写作</el-button>
            <el-button v-if="!currentProject?.sample" :loading="samplePending" @click="openSample">体验 Transformer 样例</el-button>
          </div>
          <RecentWork :key="projectId" :user-id="user.id" :project-id="projectId"
            :papers="papers" :tasks="tasks" :artifacts="artifacts" :drafts="savedDrafts"
            @resume="resumeItem" @history="openHistory" @read="openPaper" />
        </section>
        <section v-else-if="tab === 'library'" class="page-content">
          <div class="page-heading">
            <div>
              <span class="eyebrow">LITERATURE</span>
              <h1>论文库</h1>
              <p v-if="pickGoal">
                为「{{ goalTypes[pickGoal].name }}」选择 {{ pickGoal === "COMPARE" ? "2–30" : "1–100" }} 份版本。确认后更新工作台范围。
              </p>
              <p v-else>管理原文、解析内容与论文版本。</p>
            </div>
            <div class="inline-actions">
              <el-button @click="tab = 'discovery'">检索论文</el-button
              ><el-button
                type="primary"
                :loading="uploading"
                @click="uploadInput.click()"
                ><Upload />上传论文</el-button
              ><input
                ref="uploadInput"
                type="file"
                accept=".pdf,.txt,.md"
                multiple
                hidden
                @change="uploadPapers"
              />
            </div>
          </div>
          <div class="library-summary">
            <div>
              <span>{{ papers.length }}</span>篇文献
            </div>
            <div>
              <span>{{ readyPapers.length }}</span>篇可阅读
            </div>
            <div>
              <span>{{ activeTasks.length }}</span>项进行中任务
            </div>
          </div>
          <section v-if="manualImports.length || supplement" class="upload-report" aria-live="polite">
            <header>
              <strong>手动获取记录 · {{ manualImports.length }}</strong>
              <el-button link @click="tab = 'discovery'">返回检索与追踪</el-button>
            </header>
            <p v-if="supplement">可把就绪的原件加入待加清单。{{ supplement.graphId ? "返回图谱确认后才会重建。" : "核验范围需另行预览并确认。" }}</p>
            <details v-if="manualImports.length" :open="!!supplement">
              <summary>查看导入队列与保留的题录</summary>
              <ol>
                <li v-for="job in manualImports" :key="job.id">
                  <span>{{ job.input?.title }} · {{ importLabel(job) }}</span>
                  <span v-if="job.result?.bibliography">
                    {{ authorsText(job.result.bibliography) }} {{ job.input?.year }} {{ job.input?.doi }}
                  </span>
                  <el-button v-if="job.result?.acquisition === 'METADATA_ONLY' && job.result.reason !== 'ARCHIVED'"
                    size="small" link type="primary" @click="uploadInput.click()">补传合法原件</el-button>
                  <el-button v-if="importedPaper(job)?.duplicateCandidates?.length"
                    size="small" link @click="openDuplicate(importedPaper(job))">核对版本</el-button>
                </li>
              </ol>
            </details>
          </section>
          <section
            v-if="uploadRows.length"
            class="upload-report"
            aria-live="polite"
          >
            <header>
              <strong
                >接收 {{ uploadCount("ACCEPTED") }} · 重复
                {{ uploadCount("DUPLICATE") }} · 拒绝
                {{ uploadCount("REJECTED") }}</strong
              >
              <el-button
                v-if="retryableUploads.length"
                size="small"
                :disabled="uploading"
                @click="sendUploads(retryableUploads)"
                >重试失败文件</el-button
              >
              <el-button
                size="small"
                link
                :disabled="uploading"
                @click="uploadRows = []"
                >关闭回执</el-button
              >
            </header>
            <ol>
              <li v-for="row in uploadRows" :key="row.inputIndex">
                <span
                  >{{ row.file.name }} · {{ uploadLabels[row.status]
                  }}{{ row.cached ? " · 已复用解析" : "" }}</span
                >
                <span v-if="receiptPaper(row)">
                  · {{ formatStatus(receiptPaper(row).status) }}</span
                >
                <span
                  v-if="row.message || receiptPaper(row)?.error"
                  class="error-message"
                >
                  {{ row.message || receiptPaper(row).error }}</span
                >
                <el-button
                  v-if="receiptPaper(row)?.status === 'FAILED'"
                  :disabled="uploading"
                  link
                  type="primary"
                  @click="paperCommand('parse', receiptPaper(row))"
                  >重试解析</el-button
                >
              </li>
            </ol>
          </section>
          <div class="toolbar">
            <el-input
              v-model="paperFilter"
              clearable
              placeholder="搜索标题或文件名"
              class="search-filter"
              ><template #prefix><Search /></template></el-input
            ><el-select v-model="statusFilter" style="width: 160px"
              ><el-option label="全部状态" value="ALL" /><el-option
                label="可阅读"
                value="READABLE" /><el-option
                label="部分完成"
                value="PARTIAL" /><el-option
                label="仅元数据"
                value="METADATA_ONLY" /><el-option
                label="失败"
                value="FAILED" /></el-select
            ><span class="muted selection-count"
              >已选 {{ libraryIds.length }} 篇 · 隐藏
              {{ hiddenCount }} 篇</span
            >
            <el-button
              v-if="hiddenCount"
              link
              type="primary"
              @click="keepVisible"
              >仅保留可见项</el-button
            >
          </div>
          <details v-if="libraryIds.length" class="selection-list">
            <summary>查看已选</summary>
            <ol>
              <li v-for="id in libraryIds" :key="id">
                {{ versionLabel(papers.find((p) => p.id === id) || { id }) }}
                {{ visibleIds.has(id) ? "" : "（隐藏）" }}
                <el-button size="small" link @click="togglePaper(id)"
                  >移除</el-button
                >
              </li>
            </ol>
          </details>
          <div v-if="filteredPapers.length" class="paper-list">
            <article
              v-for="paper in filteredPapers"
              :key="paper.id"
              class="paper-row"
              :data-version-id="paper.id"
            >
              <el-checkbox
                :model-value="libraryIds.includes(paper.id)"
                :aria-label="`选择${paperTitle(paper)}`"
                @change="togglePaper(paper.id)"
              />
              <div class="paper-icon"><Document /></div>
              <div class="paper-main">
                <h3>
                  <button @click="openPaper(paper)">
                    {{ paperTitle(paper) }}
                  </button>
                </h3>
                <p>
                  {{ authorsText(paper) || paper.filename || "作者信息待解析" }}
                </p>
                <div class="paper-meta">
                  <span>{{
                    paper.metadata?.year || paper.year || "年份待核对"
                  }}</span><span
                    >{{
                      paper.pageCount || paper.pages?.length || "—"
                    }}
                    页</span
                  ><span v-if="paper.sourceVersion">{{
                    paper.sourceVersion
                  }}</span
                  ><span v-if="paper.documentVersion"
                    >原件版本 {{ paper.documentVersion }}</span
                  ><span
                    :class="['status-pill', String(paper.status).toLowerCase()]"
                    >{{ formatStatus(paper.status) }}</span
                  >
                </div>
                <div v-if="!paper.archived" class="duplicate-notice">
                  <template v-if="paper.duplicateCandidates?.length">
                    <Warning />检测到相似论文或其他版本
                  </template>
                  <span v-if="paper.preferred">当前首选版</span>
                  <el-button
                    v-if="
                      groups.get(paper.workId)?.length > 1 &&
                      groups.get(paper.workId)[0].id === paper.id
                    "
                    link
                    size="small"
                    @click="toggleGroup(paper.workId)"
                    >{{
                      expandedGroups.includes(paper.workId)
                        ? "收起版本"
                        : "展开版本（" + groups.get(paper.workId).length + "）"
                    }}</el-button
                  >
                  <el-button
                    size="small"
                    link
                    type="primary"
                    @click="openDuplicate(paper)"
                    >处理版本</el-button
                  >
                </div>
                <p v-if="paper.status==='PARTIAL'" class="page-issue">
                  部分可读 · {{pageIssueNumbers(paper).length ? "缺失页 "+pageIssueNumbers(paper).join("、") : "缺失页码未记录，请核对原件"}}
                </p>
                <p v-if="paper.error || paper.errorCode" class="error-message">
                  {{ paper.error || paper.errorCode }}
                </p>
                <details
                  v-if="pageIssueCount(paper) || paper.warnings?.length"
                  class="paper-warnings"
                >
                  <summary>
                    {{
                      pageIssueCount(paper)
                        ? `${pageIssueCount(paper)}页处理异常`
                        : "解析提示"
                    }}
                  </summary>
                  <p v-if="pageIssueNumbers(paper).length">
                    异常页 {{ pageIssueNumbers(paper).join("、") }}
                  </p>
                  <p
                    v-for="(warning, index) in paper.warnings || []"
                    :key="index"
                  >
                    {{ warning }}
                  </p>
                </details>
              </div>
              <div class="paper-actions">
                <el-button v-if="supplement && isPendingCandidate(paper)" size="small"
                  :disabled="pendingIds.includes(paper.id)" @click="queueSupplement(paper.id)">
                  {{ pendingIds.includes(paper.id) ? "待加" : "加入待加清单" }}
                </el-button>
                <el-button size="small" @click="openPaper(paper)"
                  >阅读</el-button
                ><el-dropdown
                  @command="(command) => paperCommand(command, paper)"
                  ><el-button size="small" text>更多<ArrowDown /></el-button
                  ><template #dropdown
                    ><el-dropdown-menu
                      ><el-dropdown-item command="parse"
                        >重新解析</el-dropdown-item
                      ><el-dropdown-item command="download"
                        >下载原件</el-dropdown-item
                      ><el-dropdown-item command="references"
                        >导入参考文献全文</el-dropdown-item
                      ><el-dropdown-item command="archive" divided
                        >归档此版本（无法恢复）</el-dropdown-item
                      ></el-dropdown-menu
                    ></template
                  ></el-dropdown
                >
              </div>
            </article>
          </div>
          <div v-else class="empty-state">
            <Document />
            <h3>
              {{
                paperFilter || statusFilter !== "ALL"
                  ? "没有匹配的论文"
                  : "把论文放在这里"
              }}
            </h3>
            <el-button v-if="paperFilter || statusFilter!=='ALL'" @click="paperFilter='';statusFilter='ALL'">清除筛选</el-button>
            <p v-else>上传PDF、扫描论文或文本资料，也可以从检索结果导入。</p>
            <el-button :disabled="uploading" @click="uploadInput.click()"
              >选择文件</el-button
            >
          </div>
          <div class="library-footer" :class="{ 'pick-footer': pickGoal }">
            <p v-if="pickGoal" aria-live="polite" :class="pickError ? 'page-issue' : 'muted'">
              {{ pickError || ('已选 ' + libraryIds.length + ' 份版本，含筛选外 ' + hiddenCount + ' 份。') }}
            </p>
            <p v-else class="muted">
              每批 1–50 份，整包最多 500 MB（含各项头部和分隔符）。PDF 最多 200 MiB、1000 页，TXT 和
              MD 最多 20 MiB。
            </p>
            <div v-if="pickGoal" class="inline-actions">
              <el-button @click="finishPicking(false)">取消选择</el-button>
              <el-button type="primary" :disabled="!!pickError" @click="finishPicking(true)">
                确认选择并返回
              </el-button>
            </div>
            <el-button
              v-else
              :disabled="!selectedPaperIds.length"
              @click="runDialog = true"
              >发起科研任务<ArrowRight
            /></el-button>
          </div>
        </section>

        <section v-else-if="tab === 'reader'" class="reader-page">
          <div class="reader-header">
            <div>
              <button class="back-link" @click="tab = 'library'">
                ← 论文库
              </button>
              <button v-if="versionReturn && versionReturn.paperId===selectedPaper?.id" class="back-link"
                  @click="backToComparison">返回版本比较</button>
                <button v-if="draftReturn && draftReturn.paper===selectedPaper?.id" class="back-link"
                data-testid="draft-reader-return" @click="backToDraft">返回草稿</button>
              <button v-if="readingQuestion && readingQuestion===selectedPaper?.id" class="back-link"
                @click="tab='ask'">返回问答与对比</button>
              <button v-if="exploreReturn" class="back-link" @click="backToExplore">
                {{ exploreReturn.kind==='graph'?'返回图谱':'返回设想' }}
              </button>
              <h2>
                {{ selectedPaper ? paperTitle(selectedPaper) : "论文阅读" }}
              </h2>
              <div class="reader-research" v-if="selectedPaper && !readOnlyEdition(selectedPaper, readingStructure) && ['READY','PARTIAL'].includes(selectedPaper.status)">
                <el-button size="small" @click="buildFromReader" :disabled="busy">以本文建图</el-button>
                <el-button size="small" @click="discoverIdeas([selectedPaper.id])" :disabled="ideaBusy">发现本文设想</el-button>
              </div>
            </div>
            <el-select
              v-model="readingPaperId"
              placeholder="选择论文"
              style="width: 280px"
              @change="changeReadingPaper"
              ><el-option
                v-for="paper in papers"
                :key="paper.id"
                :label="readerTitle(paper)"
                :value="paper.id"
            /></el-select>
          </div>
          <details
            v-if="excerpts.length"
            class="reader-excerpts selection-list"
          >
            <summary>我的摘录 · 本机 · 本项目 {{ excerpts.length }} 条</summary>
            <ol>
              <li v-for="(entry, index) in excerpts" :key="index">
                {{ readerTitle(papers.find(p => p.id === entry.anchor.versionId), entry.title) }} · 第 {{ entry.anchor.page || 1 }} 页 ·
                {{ entry.quote }}
                <el-button
                  size="small"
                  link
                  type="primary"
                  @click="returnPassage(entry)"
                  >查看原文</el-button
                >
                <el-button
                  size="small"
                  link
                  @click="saveExcerpts(excerpts.filter((_, i) => i !== index))"
                  >移除摘录</el-button
                >
              </li>
            </ol>
          </details>
          <DocumentReader
            v-if="selectedPaper?.fileRef"
            :key="JSON.stringify([user?.id, projectId, selectedPaper.id, readerEntry])"
            :account-id="user?.id"
            :library="papers"
            :resume="readerResume"
            :can-return="readerTrail.length > 0"
            @follow-reference="followReaderReference"
            @return-reference="returnReaderReference"
            :project-id="projectId"
            :paper="selectedPaper"
            :structure="readingStructure"
            :translation="readingTranslation"
            v-model:language="readingLanguage"
            :translation-task="readingTranslationTask"
            :anchor="readingAnchor"
            @translate="translatePaper"
            @review-updated="openReviewedPage"
            @passage="usePassage"
          />
          <div v-else class="empty-state">
            <Reading />
            <h3>选择一篇已上传原文的论文</h3>
            <p>只有元数据的文献需要先获取全文。</p>
          </div>
        </section>

        <QuestionWorkspace v-else-if="tab === 'ask'" :key="projectId"
          :project-id="projectId" :papers="papers" v-model:selected="selectedPaperIds"
          v-model:question="question" :task="questionTask" :busy="busy"
          :answer="answer" :reader-source="readerSource" :focus-key="questionFocus"
          :api="questionApi" :subscribe="subscribeAnswer"
          @ask="ask" @compare="compareSelection" @cancel="cancelQuestion"
          @locate="locateQuestion" @return-passage="returnPassage" @verify="verifyQuestion"
          @applied="afterQuestionWrite" @save-question="ElMessage.success('已保存问题和未解原因')"
          @error="fail"
        />

        <section v-else-if="tab === 'discovery'" class="page-content">
          <div class="page-heading">
            <div>
              <span class="eyebrow">DISCOVERY</span>
              <h1>检索与追踪</h1>
              <p>点击检索仅向所选来源发送一次查询，最多返回 20 条。手动获取不会增加自动补检预算。</p>
            </div>
            <el-button @click="subscriptionDialog = true"
              >新增追踪主题</el-button
            >
          </div>
          <section v-if="supplement" class="upload-report" aria-live="polite">
            <header>
              <strong>{{ supplement.graphId ? "图谱" : "核验" }}待加清单 · {{ pendingIds.length }} 篇</strong>
              <el-button @click="returnToScope(false)">{{ supplement.graphId ? "返回图谱" : "返回本次核验" }}</el-button>
              <el-button type="primary" :disabled="!pendingIds.length"
                @click="returnToScope(true)">{{ supplement.graphId ? "带回图谱核对" : "确认待加并返回核验" }}</el-button>
            </header>
            <p v-if="supplement.graphId">检索词来自缺失的书目。请核对标识和来源，检索及加入图谱均需单独确认。</p>
            <p v-else>获取就绪的版本只进入此清单。返回后预览并确认新范围才会新建关联执行，原执行不变。</p>
            <ol>
              <li v-for="id in pendingIds" :key="id">
                {{ scopePaperLabel(papers.find(p => p.id === id)) }}
                <el-button link @click="removePending(id)">移出待加清单</el-button>
              </li>
            </ol>
          </section>
          <button v-if="readerSearch && readerTrail.length" class="back-link" @click="returnReaderReference">返回引文</button>
          <form class="discovery-search" @submit.prevent="search">
            <el-input
              v-model="searchQuery"
              size="large"
              placeholder="输入论文标题、关键词或研究问题"
              clearable
              ><template #prefix><Search /></template></el-input
            ><el-select v-model="searchSource" style="width: 155px"
              ><el-option label="arXiv" value="arxiv" /><el-option
                label="OpenAlex"
                value="openalex" /><el-option
                label="Semantic Scholar"
                value="semantic_scholar" /></el-select
            ><el-button
              type="primary"
              native-type="submit"
              :loading="searching"
              :disabled="!searchQuery.trim() || searching"
              >检索</el-button
            >
          </form>
          <div class="inline-actions">
            <span v-if="hasSearched" class="muted">{{ sourceNames[submittedSearch.source] }} · {{ submittedSearch.query }}</span>
            <span v-else-if="recommendationMode" class="muted">
              {{ recommendationMode === 'HYBRID' ? '向量与关键词混合排序' : '关键词排序' }} {{ recommendationWarning }}
            </span>
            <span v-if="!hasSearched && recommendations.length" class="muted">
              按本项目文献相关性、年份和反馈排序，得分接近时优先附代码仓库的论文。
            </span>
            <template v-if="!hasSearched && recommendationError">
              <span class="error-message" role="alert">{{ recommendationError }}</span>
              <el-button link type="primary" @click="loadRecommendations(true)">重试推荐</el-button>
            </template>
            <el-button v-if="hasSearched && !searching" link type="primary" @click="showSearch(false)">关闭结果，返回推荐</el-button>
            <el-button v-if="!hasSearched && submittedSearch.query" link type="primary" @click="showSearch(true)">查看上次结果</el-button>
            <el-button v-if="manualImports.length" link @click="tab = 'library'">查看导入队列</el-button>
          </div>
          <el-alert
            v-for="(failure, index) in hasSearched ? searchErrors : []"
            :key="index"
            :title="
              typeof failure === 'string'
                ? failure
                : failure.message || failure.error || JSON.stringify(failure)
            "
            type="warning"
            :closable="false"
            class="search-error"
          />
          <div class="discovery-columns">
            <div>
              <div class="section-heading">
                <h2>{{ discoveryPhase === 'failed' ? sourceNames[submittedSearch.source] + ' 检索失败' : hasSearched ? "检索结果" : "推荐论文" }}</h2>
                <span class="muted">{{ discoveryPapers.length }} 篇</span>
              </div>
              <article
                v-for="(paper, index) in discoveryPapers"
                :key="paper.id || paper.arxivId || index"
                class="discovery-paper"
              >
                <span class="paper-meta"
                  >{{ paper.year || paper.published?.slice(0, 4) || "年份待核对" }} ·
                  {{ sourceNames[paper.source || submittedSearch.source] || "订阅" }}
                  {{ paper.arxivId || paper.doi || "" }}</span
                >
                <h3>{{ paper.title }}</h3>
                <p class="muted">{{ authorsText(paper) }}</p>
                <p class="paper-abstract">
                  {{ paper.abstractText || paper.abstract || paper.summary }}
                </p>
                <p v-if="recommendationReasons(paper).length" class="recommendation-reason">
                  {{ recommendationReasons(paper).join(" · ") }}
                </p>
                <p v-if="jobFor(paper)" aria-live="polite">{{ importLabel(jobFor(paper)) }}</p>
                <div class="inline-actions">
                  <span v-if="paper.libraryStatus === 'ARCHIVED'">该版本已归档，不能重新入库</span>
                  <template v-else-if="libraryVersion(paper)">
                    <span>已入库</span>
                    <el-button size="small" @click="openPaper(libraryVersion(paper))">阅读</el-button>
                    <el-button v-if="libraryVersion(paper).duplicateCandidates?.length"
                      size="small" @click="openDuplicate(libraryVersion(paper))">核对版本</el-button>
                    <el-button v-if="supplement && isPendingCandidate(libraryVersion(paper))"
                      size="small" :disabled="pendingIds.includes(libraryVersion(paper).id)"
                      @click="queueSupplement(libraryVersion(paper).id)">
                      {{ pendingIds.includes(libraryVersion(paper).id) ? "待加" : "加入待加清单" }}
                    </el-button>
                  </template>
                  <el-button
                    v-else size="small" :disabled="!!importing || importBusy(paper)"
                    :loading="importing === paperKey(paper) || importBusy(paper)"
                    @click="importPaper(paper)">
                    {{ discoveryLink(paper.pdfUrl) ? '获取全文并入库' : '仅有题录，按完整题名查找全文' }}
                  </el-button>
                  <el-button v-if="jobFor(paper)?.result?.acquisition === 'METADATA_ONLY'" size="small"
                    @click="tab = 'library'">去文献库补传合法原件</el-button>
                  <a v-if="discoveryLink(paper.pdfUrl)" :href="discoveryLink(paper.pdfUrl)"
                    target="_blank" rel="noopener noreferrer" class="text-link">开放全文 ↗</a>
                  <a
                    v-if="discoveryLink(paper.url)"
                    :href="discoveryLink(paper.url)"
                    target="_blank"
                    rel="noopener noreferrer"
                    class="text-link"
                    >原文 ↗</a
                  ><a
                    v-if="discoveryLink(paper.githubUrl)"
                    :href="discoveryLink(paper.githubUrl)"
                    target="_blank"
                    rel="noopener noreferrer"
                    class="text-link"
                    >代码仓库 ↗</a
                  ><span class="spacer" /><el-button
                    size="small"
                    text
                    :disabled="!!feedbackPending"
                    :aria-pressed="paper.feedback === 1"
                    @click="feedback(paper, 1)"
                    ><Star />感兴趣</el-button
                  ><el-button size="small" text :disabled="!!feedbackPending"
                    :aria-pressed="paper.feedback === -1" @click="feedback(paper, -1)"
                    >减少推荐</el-button
                  >
                </div>
              </article>
              <div v-if="!discoveryPapers.length" class="empty-state compact">
                <Search />
                <h3 v-if="discoveryPhase === 'loading'">正在检索…</h3>
                <h3 v-else-if="discoveryPhase === 'empty'">未命中论文，请调整关键词</h3>
                <h3 v-else-if="discoveryPhase === 'failed'">请重试或更换来源</h3>
                <h3 v-else-if="recommendationLoading">正在读取推荐…</h3>
                <h3 v-else-if="recommendationError">推荐暂时不可用</h3>
                <h3 v-else-if="subscriptions.length">暂无推荐论文，可以立即更新追踪主题</h3>
                <h3 v-else>尚未检索，输入题名或关键词开始</h3>
              </div>
            </div>
            <aside class="subscriptions-panel">
              <h3>追踪主题</h3>
              <p class="muted">arXiv · 距上次成功约 24 小时自动更新</p>
              <p v-if="subscriptionError" class="error-message" role="alert">{{ subscriptionError }}</p>
              <article
                v-for="subscription in subscriptions"
                :key="subscription.id"
              >
                <strong>{{ subscription.query }}</strong><small>{{
                  subscription.lastSuccessAt
                    ? `最近成功 ${formatTime(subscription.lastSuccessAt)}`
                    : "等待首次更新"
                }}</small
                ><el-button
                  size="small"
                  :loading="refreshingTopics.has(subscription.id)"
                  @click="refreshSubscription(subscription)"
                  >立即更新</el-button
                >
                <p v-if="subscription.error" class="error-message">
                  {{ Array.isArray(subscription.error) ? subscription.error.join("，") : subscription.error }}
                </p>
              </article>
              <p v-if="!subscriptions.length" class="muted">
                添加主题，系统将定期检查新论文。
              </p>
            </aside>
          </div>
        </section>

        <section
          v-else-if="tab === 'analysis'"
          class="page-content"
          :class="{
            'analysis-graph': selectedArtifact?.type?.toUpperCase() === 'GRAPH',
          }"
        >
          <div class="page-heading">
            <div>
              <span class="eyebrow">RESEARCH INSIGHTS</span>
              <h1>引用与前沿分析</h1>
              <p>从真实引用关系寻找核心论文与后续研究。</p>
            </div>
          </div>
          <div class="analysis-controls">
            <label class="field-label">选择文献集合</label
            ><el-select
              v-model="selectedPaperIds"
              multiple
              collapse-tags
              collapse-tags-tooltip
              style="width: 100%"
              placeholder="选择需要分析的论文"
              ><el-option
                v-for="paper in papers"
                :key="paper.id"
                :label="scopePaperLabel(paper)"
                :value="paper.id" /></el-select
            ><el-input
              v-model="topic"
              placeholder="综述主题或需要跟进的研究问题"
            />
            <div class="inline-actions">
              <el-button
                type="primary"
                :disabled="!selectedPaperIds.length"
                @click="analysis('graph')"
                >构建引用网络</el-button
              ><el-button data-testid="discover-selected" :disabled="!selectedPaperIds.length || ideaBusy"
                @click="discoverIdeas(selectedPaperIds)">发现设想</el-button
              ><el-button :disabled="ideaBusy" @click="loadDiscoveries">设想记录</el-button
              ><el-button
                :disabled="!selectedPaperIds.length"
                @click="analysis('review')"
                >生成文献综述</el-button
              >
            </div>
          </div>
          <div v-if="ideaHistory" class="idea-history">
            <strong>设想记录</strong>
            <button v-for="s in ideaHistory" :key="s.id" :disabled="ideaBusy" @click="loadDiscovery(s.id)">
              {{ formatTime(s.updatedAt) }} · {{ s.paperIds.length }} 份 · {{ s.groupCount }} 组 · 修订 {{ s.revision }}
            </button>
            <span v-if="!ideaHistory.length">本项目还没有发现记录。</span>
            <el-button link @click="ideaHistory=null">收起记录</el-button>
          </div>
          <CitationWorkspace v-if="activeGraph" :key="activeGraph.id" :data="activeGraph.data"
            :focus-id="graphFocus[activeGraph.id]" :papers="papers" :state="graphViews[activeGraph.id]"
            :pending-ids="graphPending"
            @state="saveGraphView" @open="inspectSource($event,'graph')" @discover="discoverIdeas($event)"
            @verify="verifyGraph" @lookup="findGraphReference" @expand="expandGraph" />
          <aside class="graph-leads" v-if="graphSelection">
            <b>原作及后续候选 · {{ graphSelection.paperIds.length }} 份</b>
            <p>只从原作提取问题。后续论文是否提供实证，以核验结果为准。</p>
            <el-button v-for="(link,i) in graphSelection.citations || []" :key="i" link
              @click="inspectSource(link,'graph')">查看引用位置 {{ i+1 }}</el-button>
          </aside>
          <IdeaReview v-if="ideaSet" :data="ideaSet" :key="ideaSet.id" :busy="ideaBusy" :view="ideaView"
            @view="ideaView=$event" @open="inspectSource($event,'ideas')" @edit="editIdea"
            @verify="verifyIdea" @history="openScope({id:$event})" />
          <div class="idea-notice" v-if="ideaNotice" role="status">{{ ideaNotice }}</div>
          <VerificationScope
            ref="scopeEditor"
            :user-id="user.id"
            v-if="projectId"
            :key="projectId + '-' + scopeSession"
            :project-id="projectId"
            :papers="papers"
            :selected-ids="selectedPaperIds"
            :tasks="tasks"
            :initial-run="scopeTaskId"
            :initial-draft="scopeDraftId"
            :initial-compose="scopeCompose"
            :initial-passage="readerSource"
            :parent-execution="ideaOrigin?.parent"
            :initial-items="
              ideaOrigin?.items || (supplement?.run && supplement.run === scopeTaskId ? supplement.items : null)
            "
            @plot="plotEvidence"
            @completed="linkDiscovery"
            :guard-transition="guardedTransition"
            :switching="switching"
            @history="openScope({ id: $event })"
            @supplement="findSupplement"
            @back="readDraftSource"
            @refresh="refresh"
          />
          <div class="artifact-browser" :class="{ 'graph-history':activeGraph }">
            <nav class="artifact-list">
              <button
                v-for="artifact in analysisArtifacts"
                :key="artifact.id"
                :class="{ active: selectedArtifact?.id === artifact.id }"
                @click="selectAnalysisArtifact(artifact)"
              >
                <span>{{ artifact.title || artifact.type }}</span><small>{{
                  formatTime(artifact.updatedAt)
                }}</small>
              </button>
              <p v-if="!analysisArtifacts.length" class="muted">
                分析结果将在这里保存。
              </p>
            </nav>
            <ArtifactView
              ref="artifactEditor"
              v-if="
                !activeGraph && selectedArtifact &&
                analysisArtifacts.some(
                  (item) => item.id === selectedArtifact.id,
                )
              "
              :key="selectedArtifact.id"
              :artifact="selectedArtifact"
              :project-id="projectId"
              :user-id="user.id"
              @source="openSource"
              @saved="artifactSaved"
            />
            <div v-else-if="!activeGraph" class="empty-state compact">
              <Connection />
              <h3>选择论文，开始分析</h3>
              <p>引用网络、综述与未来方向会保存为项目成果。</p>
            </div>
          </div>
        </section>

        <section v-else-if="tab === 'writing'" class="page-content">
          <div class="page-heading">
            <div>
              <span class="eyebrow">ACADEMIC WRITING</span>
              <h1>学术写作</h1>
              <p>围绕研究想法组织结构，使用已核实的文献。</p>
            </div>
          </div>
          <DraftShelf ref="shelfEditor" v-model="shelfId" :key="projectId" :project-id="projectId"
            :user-id="user.id" :tasks="tasks" :guard="guardedTransition" :switching="switching"
            @open-run="returnToDraftRun" @back="readDraftSource" />
          <template v-if="!shelfId">
          <div class="writing-prompt">
            <el-input
              v-model="idea"
              type="textarea"
              :rows="3"
              placeholder="描述研究问题、方法想法，以及你已经获得的真实结果。"
            /><el-select
              v-model="selectedPaperIds"
              multiple
              collapse-tags
              collapse-tags-tooltip
              style="width: 100%"
              placeholder="选择允许引用的论文"
              ><el-option
                v-for="paper in papers"
                :key="paper.id"
                :label="paperTitle(paper)"
                :value="paper.id"
            /></el-select>
            <div class="form-actions">
              <span class="muted">输出可编辑草稿，正文引文与参考文献对应。</span
              ><el-button
                type="primary"
                :disabled="!idea.trim()"
                @click="analysis('write')"
                >生成论文框架</el-button
              >
            </div>
          </div>
          <div class="artifact-browser">
            <nav class="artifact-list">
              <button
                v-for="artifact in writingArtifacts"
                :key="artifact.id"
                :class="{ active: selectedArtifact?.id === artifact.id }"
                @click="selectedArtifact = artifact"
              >
                <span>{{ artifact.title || artifact.type }}</span><small>{{
                  formatTime(artifact.updatedAt)
                }}</small>
              </button>
              <p v-if="!writingArtifacts.length" class="muted">暂无草稿</p>
            </nav>
            <ArtifactView
              ref="artifactEditor"
              v-if="
                selectedArtifact &&
                writingArtifacts.some((item) => item.id === selectedArtifact.id)
              "
              :key="selectedArtifact.id"
              :artifact="selectedArtifact"
              :project-id="projectId"
              :user-id="user.id"
              @source="openSource"
              @saved="artifactSaved"
            />
            <div v-else class="empty-state compact">
              <EditPen />
              <h3>让想法形成文章结构</h3>
              <p>生成后可以编辑，草稿自动保存并保留本地恢复副本。</p>
            </div>
          </div>
          </template>
        </section>

        <section v-else-if="tab === 'plots'" class="page-content">
          <div class="page-heading">
            <div>
              <span class="eyebrow">FIGURES</span>
              <h1>科研绘图</h1>
              <p>从原始数据生成图表、可复现脚本和图注。</p>
            </div>
          </div>
          <div class="plot-config chart-layout">
            <div>
              <h3>数据图表</h3>
              <div class="dataset-upload">
                <input
                  ref="csvInput"
                  type="file"
                  accept=".csv"
                  hidden
                  :disabled="chartSubmitting"
                  @change="uploadCsv"
                /><el-button :disabled="chartSubmitting" @click="csvInput.click()"
                  ><Upload />上传 CSV</el-button
                ><span class="muted" aria-live="polite">{{
                  csvPending
                    ? "正在上传 " + csvPending
                    : dataset?.filename || "选择含表头的CSV文件"
                }}</span>
              </div>
              <ChartOrigin v-model="chartOrigin" :papers="papers" @open="openSource" @preset="setOriginalUnits" />
            </div>
            <div class="plot-sample">
              <ChartDataPreview :data="rawCsv" :spec="currentChartSpec" :assessment="csvAssessment" />
              <ChartSeries v-if="csvAssessment.valid" :data="rawCsv" :spec="currentChartSpec" />
            </div>
            <div class="chart-controls">
              <h3>图表设置</h3>
              <div class="plot-fields">
                <label
                  >图表类型<el-select v-model="chartSpec.kind"
                    ><el-option label="表格" value="table" /><el-option
                      label="折线图"
                      value="line" /><el-option
                      label="柱状图"
                      value="bar" /><el-option
                      label="雷达图"
                      value="radar" /><el-option
                      label="三维雷达图"
                      value="radar3d" /></el-select></label
                ><label
                  >横轴／分组列<el-select
                    v-model="chartSpec.x"
                    placeholder="选择列"
                    ><el-option
                      v-for="column in csvColumns"
                      :key="column"
                      :label="column"
                      :value="column" /></el-select></label
                ><label
                  >指标列<el-select
                    v-model="chartY"
                    multiple
                    placeholder="选择数值列"
                    ><el-option
                      v-for="column in csvColumns"
                      :key="column"
                      :label="column"
                      :value="column" /></el-select></label
                ><label
                  >图表标题<el-input
                    v-model="chartSpec.title" :disabled="chartOrigin.enabled"
                    :placeholder="chartOrigin.enabled?'标题由原表自动生成':'输入标题'" /></label
                ><label
                  >横轴单位<el-input
                    v-model="chartSpec.xUnit"
                    placeholder="可选" /></label
                ><label
                  >纵轴单位<el-input
                    v-model="chartSpec.yUnit"
                    placeholder="可选"
                /></label>
              </div>
              <p class="rule-note">保留 CSV 行序。排序请先调整源文件。</p>
              <p v-if="chartSourceHint" role="status" class="rule-note">{{chartSourceHint}}</p>
              <el-button
                type="primary"
                :disabled="!canCreateChart"
                @click="createChart"
                >生成图表与图注</el-button
              >
            </div>
            <div class="architecture-form">
              <h3>方法架构图</h3>
              <p class="rule-note">独立生成 Mermaid 图，无需 CSV。{{architectureLength}} / 6000 字</p>
              <p v-if="architectureLength>6000" class="rule-note" role="alert">超出 6000 字，请缩短描述。</p>
              <el-input
                v-model="architectureIdea"
                type="textarea"
                :rows="5"
                placeholder="描述模块、数据流和模块之间的关系。"
              /><el-button
                :disabled="!architectureValid"
                @click="analysis('architecture')"
                >生成架构图</el-button
              >
            </div>
          </div>
          <div class="artifact-browser">
            <nav class="artifact-list">
              <button
                v-for="artifact in plotArtifacts"
                :key="artifact.id"
                :class="{ active: selectedArtifact?.id === artifact.id }"
                @click="viewSavedChart(artifact)"
              >
                <span>{{ artifact.title || artifact.type }}</span><small>{{
                  formatTime(artifact.updatedAt)
                }} · {{ artifact.id.slice(0,8) }}</small>
              </button>
              <p v-if="!plotArtifacts.length" class="muted">暂无图表</p>
            </nav>
            <div v-if="previewStale" class="stale-chart" role="status" data-testid="chart-stale">
              <h3>预览已过期</h3>
              <p>数据或设置已改变，请重新生成再下载。已保存的版本与稿件不会改动。</p>
              <el-button @click="viewSavedChart(selectedArtifact)">查看已保存版本</el-button>
            </div>
            <ArtifactView
              ref="artifactEditor"
              :papers="papers"
              @draft="viewChartDraft"
              v-else-if="
                selectedArtifact &&
                plotArtifacts.some((item) => item.id === selectedArtifact.id)
              "
              :key="selectedArtifact.id"
              :artifact="selectedArtifact"
              :project-id="projectId"
              :user-id="user.id"
              @source="openSource"
              @saved="artifactSaved"
            />
            <div v-else class="empty-state compact">
              <DataLine />
              <h3>查看实际数据生成的图表</h3>
              <p>图表、绘图参数和脚本将一起保存。</p>
            </div>
          </div>
        </section>

        <HistoryLibrary v-else-if="tab === 'history'" :key="projectId" :project-id="projectId"
          :user-id="user.id" :papers="papers" :artifacts="artifacts" :tasks="tasks"
          :drafts="savedDrafts" :initial="historyTarget" @create="startOutput"
          :excerpts="excerpts" @excerpt="entry => excerpts.includes(entry) && returnPassage(entry)"
          @current="openCurrent" @resume="resumeItem" @source="openSource" />
        <section v-else-if="tab === 'tasks'" class="page-content">
          <div class="page-heading">
            <div>
              <span class="eyebrow">TASKS & OUTPUTS</span>
              <h1>科研任务</h1>
              <p>查看处理进度，恢复未完成的步骤。</p>
            </div>
            <el-button type="primary" @click="runDialog = true"
              >发起连续任务</el-button
            >
          </div>
          <ServiceStatus />
          <div class="task-list">
            <article v-for="task in tasks" :key="task.id" class="task-card" :data-run="task.id">
              <div class="section-heading">
                <div>
                  <span class="eyebrow">{{ task.type }}</span>
                  <h3>
                    {{
                      task.input?.topic ||
                      task.input?.question ||
                      task.input?.filename ||
                      task.step ||
                      "科研任务"
                    }}
                  </h3>
                </div>
                <span
                  :class="['status-pill', String(task.status).toLowerCase()]"
                  >{{ formatStatus(task.status) }}</span
                >
              </div>
              <el-progress
                :percentage="Math.min(100, Number(task.progress || 0))"
                :status="
                  task.status === 'FAILED'
                    ? 'exception'
                    : task.status === 'SUCCEEDED'
                      ? 'success'
                      : undefined
                "
              />
              <p class="muted">
                {{ task.step || "等待执行" }} ·
                {{ formatTime(task.updatedAt || task.createdAt) }}
              </p>
              <p v-if="task.error && !managedRun(task)" class="error-message">
                {{
                  typeof task.error === "string"
                    ? task.error
                    : task.error.message || JSON.stringify(task.error)
                }}
              </p>
              <details v-if="blockedTranslationNotice(task)" class="error-message"
                :open="task.result.data.blockedSegments.length <= 3">
                <summary>{{ blockedTranslationNotice(task) }}</summary>
                <p v-for="(segment, i) in task.result.data.blockedSegments" :key="i">
                  第 {{ segment.page }} 页 · {{ segment.reason }}
                </p>
              </details>
              <div v-if="task.steps && !managedRun(task)" class="task-steps">
                <span v-for="(step, index) in task.steps" :key="index"
                  >{{ step.name || step.step }} ·
                  {{ formatStatus(step.status) }}</span
                >
              </div>
              <div class="inline-actions">
                <el-button v-if="managedRun(task)" size="small"
                  :aria-expanded="selectedRunId === task.id"
                  @click="selectedRunId = selectedRunId === task.id ? '' : task.id">
                  {{ selectedRunId === task.id ? '收起详情' : '执行详情' }}
                </el-button>
                <el-button
                  v-if="!managedRun(task) && !isTerminalTask(task)"
                  size="small"
                  @click="taskAction(task, 'cancel')"
                  >取消</el-button
                ><el-button
                  v-if="
                    !managedRun(task) && ['FAILED', 'PARTIAL', 'CANCELLED'].includes(task.status)
                    && !(task.type === 'translate' && task.status === 'PARTIAL'
                      && task.result?.fileRef && task.result?.data?.reviewRequired)
                  "
                  size="small"
                  @click="taskAction(task, 'retry')"
                  >重试未完成步骤</el-button
                ><el-button
                  v-if="task.type === 'verify_scope'"
                  size="small"
                  @click="openScope(task)"
                  >查看核验范围</el-button
                ><el-button
                  v-else-if="!managedRun(task) && task.status === 'WAITING_INPUT'"
                  size="small"
                  @click="resumeTask(task)"
                  >补充后继续</el-button
                ><el-button
                  v-if="task.result && !managedRun(task) && !blockedTranslationNotice(task)"
                  size="small"
                  @click="showResult(task)"
                  >查看结果</el-button
                >
                <details v-if="task.result && !managedRun(task)" class="task-result"
                  :open="task.type === 'reference_import'">
                  <summary>结果摘要</summary>
                  <pre>{{ taskResultSummary(task.result) }}</pre>
                  <el-button
                    size="small"
                    @click="
                      downloadText(
                        JSON.stringify(task.result, null, 2),
                        `task-${task.id}.json`,
                      )
                    "
                    >下载技术详情</el-button
                  >
                </details>
              </div>
              <RunDetails v-if="managedRun(task) && selectedRunId === task.id"
                :key="projectId + ':' + task.id" :project-id="projectId" :task="task" :request="request" :papers="papers"
                @refresh="refresh()" @replan="replanRun" @view="openScope" @started="openNewRun" />
            </article>
            <div v-if="!tasks.length" class="empty-state">
              <List />
              <h3>暂无任务</h3>
              <p>上传、分析和生成任务会在此保留进度与结果。</p>
            </div>
          </div>
        </section>
        <KeepAlive :key="projectId" :max="1">
          <PlanWorkbench v-if="tab === 'workbench'" :key="projectId + ':' + workbenchSession"
            class="workbench-panel" :project-id="projectId" :request="request" :papers="papers"
            :selected-ids="selectedPaperIds" :tasks="tasks" :parent-run-id="replan?.runId || ''"
            :initial-passage="workbenchPassage" :replan="replan"
            @selection="selectedPaperIds = $event" @library="pickPapers"
            @read="readFromWorkbench" @discover="tab = 'analysis'" @started="openNewRun"
            @fresh="replanRun(null)" />
        </KeepAlive>
      </template>
    </main>

    <ReferencePicker v-if="referenceChoice" :choice="referenceChoice"
      :submitting="referenceSubmitting" :supplement="!!supplement"
      @cancel="referenceChoice = null" @confirm="confirmReferences" />
    <el-dialog
      v-model="draftDialog"
      title="草稿尚未保存"
      width="440px"
      :close-on-click-modal="false"
      :show-close="false"
      :close-on-press-escape="false"
    >
      <p v-if="newCompositionDialog">
        新稿尚未创建。可暂存到当前标签页，或导出待核副本。暂存仅供本账号在本项目、同一核验范围内恢复。
      </p>
      <p v-else>保存失败。可重试、导出本地副本后继续，或取消并保留当前编辑。</p>
      <template #footer>
        <el-button @click="finishGuard('cancel')">取消</el-button>
        <el-button @click="finishGuard('copy')">导出副本并继续</el-button>
        <el-button
          v-if="newCompositionDialog"
          type="primary"
          @click="finishGuard('stash')"
          >保存在本机并继续</el-button
        >
        <el-button v-else type="primary" @click="finishGuard('retry')"
          >重试保存</el-button
        >
      </template>
    </el-dialog>
    <el-dialog v-model="projectDialog" title="新建研究项目" width="460px"
      ><label class="field-label">项目名称</label
      ><el-input
        v-model="newProjectTitle"
        placeholder="例如，视觉语言模型文献研究"
        @keyup.enter="createProject"
      />
      <p v-if="newProjectTitle && !projectTitle.valid" role="alert">
        项目名称去除首尾空白后应为 1–200 个字符。
      </p>
      <template #footer
        ><el-button @click="projectDialog = false">取消</el-button
        ><el-button
          type="primary"
          :disabled="!projectTitle.valid || switching"
          :loading="busy"
          @click="createProject"
          >创建项目</el-button
        ></template
      ></el-dialog
    >
    <el-dialog
      :model-value="Boolean(duplicatePaper)"
      title="论文版本处理"
      width="min(80vw, 890px)"
      @close="duplicatePaper = null"
    >
      <template v-if="duplicatePaper">
        <p>当前文献（新版本） · {{ versionLabel(duplicatePaper.paper) }}</p>
        <label class="field-label" for="version-candidate"
          >选择另一篇文献</label
        >
        <select
          id="version-candidate"
          v-model="duplicatePaper.candidateId"
          :disabled="busy || duplicatePaper.conflict"
          style="
            width: 100%;
            padding: 8px;
            border: 1px solid var(--border);
            border-radius: 6px;
          "
          @change="
            duplicatePaper.preferredVersionId = ''; duplicatePaper.comparisonRow = 0;
            duplicatePaper.error = '';
          "
        >
          <option value="" disabled>
            选择相似候选，或手动选择同项目的文献
          </option>
          <option
            v-for="other in duplicatePaper.others"
            :key="other.id"
            :value="other.id"
          >
            {{ duplicatePaper.matches.has(other.id) ? "相似候选" : "手动选择" }}
            · {{ versionLabel(other) }}
          </option>
        </select>
        <p v-if="!duplicatePaper.others.length" class="muted">
          项目内还没有其他可选文献。请先上传另一版。
        </p>
        <VersionComparison :project-id="projectId" :paper="duplicatePaper.paper"
          :others="duplicatePaper.others" :candidate-id="duplicatePaper.candidateId"
          v-model:active-row="duplicatePaper.comparisonRow" @open="openVersionSource"
          @original="paperCommand('download',$event)" />
        <article v-if="duplicateCandidate" class="duplicate-candidate">
          <strong
            >另一篇文献（现有版本） ·
            {{ versionLabel(duplicateCandidate) }}</strong
          >
          <p>
            {{
              duplicateMatch?.recommendation ||
              duplicateMatch?.reason ||
              duplicateMatch?.message ||
              "请核对两篇文献是否属于同一研究。"
            }}
          </p>
          <small>
            内容重合度
            {{
              versionScore(
                duplicateMatch?.contentOverlap ?? duplicateMatch?.similarity,
              )
            }}
            · 语义相似度 {{ versionScore(duplicateMatch?.semanticSimilarity) }}
          </small>
          <p v-if="duplicateMatch?.identityStatus">
            {{
              {
                SAME_IDENTIFIER: "标识相同",
                IDENTIFIER_CONFLICT: "标识冲突，需人工确认",
              }[duplicateMatch.identityStatus] || "请人工核对标识"
            }}
          </p>
          <div
            v-for="(side, i) in [
              duplicateMatch?.identifiers,
              duplicateMatch?.otherIdentifiers,
            ]"
            :key="i"
          >
            <strong>{{ i ? "现有版本" : "新版本" }}</strong>
            <span>
              · DOI {{ side?.doi || "未提供" }} · arXiv
              {{ side?.arxivId || "未提供" }}</span
            >
            <p>
              代表段 ·
              {{
                (i ? duplicateMatch?.otherExcerpt : duplicateMatch?.excerpt) ||
                "暂无原文段落"
              }}
            </p>
          </div>
          <label class="field-label" for="version-preferred"
            >保留两个版本时的首选文献</label
          >
          <select
            id="version-preferred"
            v-model="duplicatePaper.preferredVersionId"
            :disabled="busy || duplicatePaper.conflict"
            style="
              width: 100%;
              padding: 8px;
              border: 1px solid var(--border);
              border-radius: 6px;
            "
          >
            <option value="" disabled>请选择首选文献</option>
            <option
              v-for="item in [duplicatePaper.paper, duplicateCandidate]"
              :key="item.id"
              :value="item.id"
            >
              {{ versionLabel(item) }}
            </option>
          </select>
          <p v-if="!hasVersionRevisions" role="alert">
            缺少文献修订号，请刷新论文库后重新核对。
          </p>
        </article>
        <p class="muted">
          选择首选版不会删除历史原件。判定为独立文献会将当前文献单独分组。取消会保留待判状态。
        </p>
        <p v-if="duplicatePaper.error" role="alert" class="error-message">
          {{ duplicatePaper.error }}
        </p>
      </template>
      <template #footer>
        <div
          v-if="duplicatePaper"
          class="inline-actions"
          style="flex-wrap: wrap"
        >
          <el-button @click="duplicatePaper = null">取消</el-button>
          <el-button
            :disabled="!canResolveDuplicate"
            @click="resolveDuplicate('INDEPENDENT')"
            >判定为独立文献</el-button
          >
          <el-button
            :disabled="!canResolveDuplicate"
            @click="resolveDuplicate('PREFER_EXISTING')"
            >保留现有首选版本</el-button
          >
          <el-button
            :disabled="!canResolveDuplicate"
            @click="resolveDuplicate('PREFER_NEW')"
            >将新版本设为首选</el-button
          >
          <el-button
            type="primary"
            :disabled="
              !canResolveDuplicate || !duplicatePaper.preferredVersionId
            "
            @click="resolveDuplicate('KEEP_BOTH')"
            >保留两个版本</el-button
          >
        </div>
      </template>
    </el-dialog>
    <el-dialog v-model="subscriptionDialog" title="追踪研究主题" width="480px"
      ><label for="arxiv-topic" class="field-label">arXiv 关键词（1–300 个字符）</label
      ><el-input
        id="arxiv-topic"
        v-model="subscriptionQuery"
        :disabled="creatingTopic"
        placeholder="例如，retrieval augmented generation"
      />
      <p :class="topicInput.count > 300 ? 'error-message' : 'muted'" aria-live="polite">
        {{ topicInput.count }} / 300 · {{ topicInput.count > 300 ? '请缩短主题' : '可手动更新，首次成功后约每 24 小时自动检查。' }}
      </p>
      <template #footer
        ><el-button @click="subscriptionDialog = false">取消</el-button
        ><el-button
          type="primary"
          :loading="creatingTopic"
          :disabled="!topicInput.valid || creatingTopic"
          @click="createSubscription"
          >开始追踪</el-button
        ></template
      ></el-dialog
    >
    <el-dialog v-model="runDialog" title="发起连续科研任务" width="640px"
      ><label class="field-label">研究目标</label
      ><el-input
        v-model="runTopic"
        type="textarea"
        :rows="3"
        placeholder="说明希望理解的问题和需要的成果"
      /><label class="field-label">文献范围</label
      ><el-select
        v-model="selectedPaperIds"
        multiple
        style="width: 100%"
        placeholder="选择项目中的论文"
        ><el-option
          v-for="paper in papers"
          :key="paper.id"
          :label="paperTitle(paper)"
          :value="paper.id" /></el-select
      ><label class="field-label">执行步骤</label>
      <el-checkbox v-model="autoPlan">根据研究目标自动规划步骤</el-checkbox>
      <el-checkbox-group v-if="!autoPlan" v-model="runSteps"
        ><el-checkbox value="search">检索文献</el-checkbox
        ><el-checkbox value="parse">解析入库</el-checkbox
        ><el-checkbox value="compare">多篇比较</el-checkbox
        ><el-checkbox value="graph">引用网络</el-checkbox
        ><el-checkbox value="review">文献综述</el-checkbox
        ><el-checkbox value="write">写作草稿</el-checkbox></el-checkbox-group
      >
      <p class="muted">
        确认后按所选步骤连续执行并保存草稿。需要补充输入时，任务会显示待处理。
      </p>
      <template #footer
        ><el-button @click="runDialog = false">取消</el-button
        ><el-button
          type="primary"
          :disabled="!runTopic.trim() || (!autoPlan && !runSteps.length)"
          @click="startRun"
          >确认范围并执行</el-button
        ></template
      ></el-dialog
    >
  </div>
</template>

<script setup>
import {
  computed,
  defineAsyncComponent,
  shallowRef,
  nextTick,
  onBeforeUnmount,
  onMounted,
  reactive,
  ref,
  watch,
} from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import {
  Document,
  Reading,
  Search,
  Connection,
  EditPen,
  DataLine,
  List,
  Upload,
  ArrowDown,
  ArrowRight,
  FolderOpened,
  SwitchButton,
  Warning,
  Star,
} from "@element-plus/icons-vue";
import { renderMarkdown } from "./markdown.js";
import { blockedTranslationNotice, readOnlyEdition, readingTranslation as translationForReading } from "./readerState.js";
import { discoveryLink, discoveryState, pendingAdditions, sourceNames, importLabel } from "./manualDiscovery.js";
import { subscriptionTopic, recommendationInputs, recommendationReasons, createRecommendationLoader } from "./subscriptionTracking.js";
import {
  actionLimit,
  groupedPapers,
  paperGroups,
  uploadEntries,
  uploadLimit,
} from "./researchHandoff.js";
import ReferencePicker from "./ReferencePicker.vue";
import { referencePlan, referenceAdditions } from "./referenceImport.js";
import { readChartFile, assessChartCsv } from "./chartCsv.js";
import ChartSeries from "./ChartSeries.vue";
import ChartDataPreview from "./ChartDataPreview.vue";
import ChartOrigin from "./ChartOrigin.vue";
import { emptyOrigin, buildChartSource, chartKey, sourceFromEvidence } from "./chartFlow.js";
import DraftShelf from "./DraftShelf.vue";
import HistoryLibrary from "./HistoryLibrary.vue";
import ServiceStatus from "./ServiceStatus.vue";
import RecentWork from "./RecentWork.vue";
import VersionComparison from "./VersionComparison.vue";
import {creationTab,libraryRows,missingPages,nextStep,rankProjects} from "./workspaceHistory.js";
import VerificationScope from "./VerificationScope.vue";
import IdeaReview from "./IdeaReview.vue";
import { confirmedScope, groupDraft, graphVersions, reviewedAnchor } from "./ideaHandoff.js";
const CitationWorkspace = defineAsyncComponent(() => import("./CitationWorkspace.vue"));
import { followQuestion, readQuestionEvents } from "./questionSession.js";
const QuestionWorkspace = defineAsyncComponent(() => import("./qa/QuestionWorkspace.vue"));
import PlanWorkbench from "./PlanWorkbench.vue";
import { goalTypes } from "./planWorkbench.js";
import { useWorkbenchSelection } from "./workbenchSelection.js";
import RunDetails from "./RunDetails.vue";
const DocumentReader = defineAsyncComponent(
  () => import("./DocumentReader.vue"),
);
const ArtifactView = defineAsyncComponent(() => import("./ArtifactView.vue"));
import {
  request,
  setToken,
  getToken,
  streamRequest,
  download,
  downloadText,
  invalidateRequests,
} from "./api.js";
import {
  normalizeList,
  projectName,
  formatStatus,
  isTerminalTask,
  paperTitle,
  safeFigureSpec,
  translationLanguage,
} from "./state.js";

const navigation = [
  { id: "workbench", name: "科研工作台", icon: FolderOpened },
  { id: "library", name: "论文库", icon: Document },
  { id: "reader", name: "阅读与翻译", icon: Reading },
  { id: "ask", name: "问答与对比", icon: Connection },
  { id: "discovery", name: "检索与追踪", icon: Search },
  { id: "analysis", name: "引用与前沿", icon: Connection },
  { id: "writing", name: "学术写作", icon: EditPen },
  { id: "plots", name: "科研绘图", icon: DataLine },
  { id: "tasks", name: "科研任务", icon: List },
  { id: "history", name: "成果与历史", icon: FolderOpened },
];
const tab = ref("library"),
  user = ref(null),
  busy = ref(false),
  credentials = reactive({ username: "", password: "" }),
  loginError = ref(""),
  globalError = ref(""),
  connectionError = ref(false);
try {
  const stored = JSON.parse(sessionStorage.getItem("research-user"));
  if (getToken() && stored) user.value = stored;
} catch {}
const projects = ref([]),
  projectId = ref(""),
  papers = ref([]),
  tasks = ref([]),
  selectedRunId = ref(""),
  workbenchPassage = ref(null),
  workbenchReading = ref(""),
  workbenchSession = ref(0),
  replan = ref(null),
  scopeTaskId = ref(""),
  scopeDraftId = ref(""),
  scopeCompose = ref(false),
  artifacts = ref([]),
  subscriptions = ref([]),
  recommendations = ref([]);
const projectDialog = ref(false),
  newProjectTitle = ref(""),
  uploadInput = ref(null),
  uploading = ref(false),
  paperFilter = ref(""),
  statusFilter = ref("ALL"),
  selectedPaperIds = ref([]),
  duplicatePaper = ref(null);
const readingPaperId = ref(""),
  readingStructure = ref(null),
  readingAnchor = ref(null),
  readingLanguage = ref("zh"),
  question = ref(""),
  answer = ref(null),
  topic = ref(""),
  idea = ref(""),
  selectedArtifact = ref(null);
const searchQuery = ref(""),
  searchSource = ref("arxiv"),
  submittedSearch = ref({ source: "", query: "" }),
  recommendationMode = ref(""),
  recommendationWarning = ref(""),
  searching = ref(false),
  searchResults = ref([]),
  searchErrors = ref([]),
  hasSearched = ref(false),
  importing = ref(""),
  subscriptionDialog = ref(false),
  subscriptionQuery = ref("");
const dataset = ref(null),
  csvInput = ref(null),
  csvColumns = ref([]),
  chartSpec = reactive({
    kind: "line",
    x: "",
    title: "",
    xUnit: "",
    yUnit: "",
  }),
  chartY = ref([]),
  architectureIdea = ref("");
let csvEpoch = 0;
const csvPending = ref("");
const chartSubmitting = ref(false);
const rawCsv=shallowRef(null), chartOrigin=ref(emptyOrigin());
const currentChartSpec=computed(()=>({...chartSpec,y:[...chartY.value]}));
const csvAssessment=computed(()=>assessChartCsv(rawCsv.value,currentChartSpec.value));
const chartKeyNow=computed(()=>chartKey(dataset.value?.fileRef,currentChartSpec.value,chartOrigin.value.enabled?chartOrigin.value:null));
const lastChartKeys=reactive(new Map());
const previewStale=computed(()=>{
  const item=selectedArtifact.value;
  if(!item || !lastChartKeys.has(item.id))return false;
  return lastChartKeys.get(item.id)!==chartKeyNow.value;
});
const chartSourceHint=computed(()=>{
  if(!chartOrigin.value.enabled)return "";
  try{buildChartSource(chartOrigin.value,papers.value,currentChartSpec.value);return "";}
  catch(error){return error.message;}
});
const canCreateChart=computed(()=>!!dataset.value?.fileRef&&!csvPending.value&&!chartSubmitting.value&&csvAssessment.value.valid&&!chartSourceHint.value);
const architectureLength=computed(()=>Array.from(architectureIdea.value).length);
const architectureValid=computed(()=>!!architectureIdea.value.trim()&&architectureLength.value<=6000);
watch(()=>JSON.stringify([currentChartSpec.value,dataset.value?.fileRef,{...chartOrigin.value,confirmed:undefined}]),
  ()=>{chartOrigin.value.confirmed=false;},{flush:"sync"});
function setOriginalUnits(){
  chartSpec.xUnit="tokens";chartSpec.yUnit="bits/dim";
  if(csvColumns.value.includes("bsize")&&csvColumns.value.includes("NLL_bits_per_dim")){
    chartSpec.x="bsize";chartY.value=["NLL_bits_per_dim"];
  }
}
function plotEvidence(evidence){
  return guardedTransition(()=>{
    const source=sourceFromEvidence(evidence,papers.value);
    ++csvEpoch;dataset.value=null;csvColumns.value=[];rawCsv.value=null;csvPending.value="";
    chartY.value=[];chartSpec.x="";chartSpec.xUnit="";chartSpec.title="";chartSpec.kind="line";
    chartSpec.yUnit=evidence.anchor.cell.unit||"";
    chartOrigin.value=source;selectedArtifact.value=null;tab.value="plots";
  });
}
function viewChartDraft(id){
  return guardedTransition(()=>{shelfId.value=id;tab.value="writing";});
}
function viewSavedChart(item){
  selectedArtifact.value=item;
  lastChartKeys.delete(item.id);
}


const runDialog = ref(false),
  runTopic = ref(""),
  autoPlan = ref(false),
  runSteps = ref(["parse", "compare", "graph", "review"]),
  knownTasks = new Map(),
  resultActions = new Map();
let refreshTimer = null,
  refreshing = false,
  projectSequence = 0;
const currentProject = computed(() =>
  projects.value.find((item) => item.id === projectId.value),
);
const currentNavigation = computed(
  () =>
    navigation.find((item) => item.id === tab.value) || { name: "科研工作台" },
);
const readyPapers = computed(() =>
  papers.value.filter((item) => ["READY", "PARTIAL"].includes(item.status)),
);
const activeTasks = computed(() =>
  tasks.value.filter((item) => !isTerminalTask(item)),
);
const expandedGroups = ref([]);
const matchingPapers = computed(() => libraryRows(papers.value,paperFilter.value,statusFilter.value));
const groups = computed(() => paperGroups(matchingPapers.value));
const filteredPapers = computed(() =>
  groupedPapers(matchingPapers.value, expandedGroups.value),
);
const visibleIds = computed(
  () => new Set(filteredPapers.value.map((paper) => paper.id)),
);
const { libraryIds, pickGoal, pickError, pickPapers, finishPicking } =
  useWorkbenchSelection(tab, projectId, papers, selectedPaperIds);
const hiddenCount = computed(
  () => libraryIds.value.filter((id) => !visibleIds.value.has(id)).length,
);
function toggleGroup(workId) {
  expandedGroups.value = expandedGroups.value.includes(workId)
    ? expandedGroups.value.filter((id) => id !== workId)
    : [...expandedGroups.value, workId];
}
async function keepVisible() {
  const before = libraryIds.value;
  const hidden = new Set(
    before.filter((id) => !visibleIds.value.has(id)),
  );
  const sequence = projectSequence;
  try {
    await ElMessageBox.confirm(
      "从选择中移除 " + hidden.size + " 份隐藏文献？不会删除原件。",
      "仅保留可见项",
      { confirmButtonText: "确认移除", cancelButtonText: "取消" },
    );
    if (sequence === projectSequence && tab.value === "library" && before === libraryIds.value)
      libraryIds.value = before.filter(
        (id) => !hidden.has(id),
      );
  } catch {}
}
function acceptsCount(action) {
  const message = actionLimit(action, selectedPaperIds.value.length);
  if (message) ElMessage.warning(message);
  return !message;
}
const selectedPaper = computed(() =>
  papers.value.find((item) => item.id === readingPaperId.value),
);
const supplement = ref(null);
const readerSource = ref(null),
  excerptRevision = ref(0);
function readerTitle(paper, savedTitle) {
  if (!paper) return savedTitle;
  const title = savedTitle || paperTitle(paper);
  const version = paper.sourceVersion || (papers.value.some(
    (other) => other.id !== paper.id && paperTitle(other) === title,
  ) ? paper.filename : "");
  return version && version !== title ? version + " · " + title : title;
}
const excerptKey = computed(() =>
  JSON.stringify(["research-excerpts", user.value?.id, projectId.value]),
);
const excerpts = computed(() => {
  void excerptRevision.value;
  try {
    const items = JSON.parse(localStorage.getItem(excerptKey.value) || "[]");
    return Array.isArray(items)
      ? items.filter((e) => e?.quote && e.anchor?.versionId)
      : [];
  } catch {
    return [];
  }
});
function saveExcerpts(entries) {
  try {
    localStorage.setItem(excerptKey.value, JSON.stringify(entries));
    excerptRevision.value++;
    return true;
  } catch {
    ElMessage.error("无法保存至本机，请检查浏览器存储空间。");
    return false;
  }
}
function returnPassage({ anchor, quote, zoom }) {
  const paper = papers.value.find((p) => p.id === anchor.versionId);
  if (!paper) return ElMessage.error("此原文已不在当前项目中。");
  return guardedTransition(() =>
    openPaper(paper, {
      ...anchor,
      quote,
      zoom,
      paperId: paper.id,
      parseRevision: anchor.parseRev,
    }),
  );
}
function usePassage({ action, ...source }) {
  const id = source.anchor.versionId;
  const paper = selectedPaper.value;
  if (!paper || id !== paper.id) return;
  if (action === "save") {
    const key = JSON.stringify(source.anchor);
    const entries = excerpts.value.filter(
      (e) => JSON.stringify(e.anchor) !== key,
    );
    if (saveExcerpts([{ ...source, title: paperTitle(paper) }, ...entries]))
      ElMessage.success("已存至本机摘录。");
    return;
  }
  if (
    paper.parseRevision !== source.anchor.parseRev ||
    paper.archived ||
    !source.anchor.parseRev
  )
    return ElMessage.error(
      "当前解析修订与原句不一致，请重新打开当前版本选取原文。",
    );
  const ids = selectedPaperIds.value.includes(id)
    ? selectedPaperIds.value
    : [...selectedPaperIds.value, id];
  const issue = actionLimit(action, ids.length);
  if (issue) return ElMessage.warning(issue);
  selectedPaperIds.value = ids;
  clearIdeaOrigin();
  supplement.value = null;
  readerSource.value = source;
  scopeTaskId.value = "";
  scopeCompose.value = false;
  scopeDraftId.value = "";
  if (action === "verify" && workbenchReading.value === id) {
    workbenchPassage.value = source;
    workbenchReading.value = "";
    tab.value = "workbench";
  } else if (action === "verify") tab.value = "analysis";
  else {
    questionTask.value = null;
    answer.value = null;
    question.value = "请解释这段原文：" + source.quote;
    tab.value = "ask";
  }
}
let readingRequest = 0;
const readingTranslation = computed(() =>
  translationForReading(
    artifacts.value,
    readingPaperId.value,
    readingStructure.value?.requestedRevision || readingStructure.value?.parseRevision || selectedPaper.value?.parseRevision,
    readingLanguage.value,
    readingStructure.value?.blocks || [],
  ),
);
const readingTranslationTask = computed(
  () =>
    tasks.value
      .filter(
        (task) =>
          task.type?.toLowerCase() === "translate" &&
          task.input?.paperId === readingPaperId.value &&
          translationLanguage(task.input) === readingLanguage.value &&
          (["QUEUED", "RUNNING", "FAILED", "CANCELLED"].includes(task.status) ||
            (blockedTranslationNotice(task) &&
              task.input.parseRevision === readingStructure.value?.parseRevision)),
      )
      .sort((a, b) =>
        String(b.updatedAt || "").localeCompare(String(a.updatedAt || "")),
      )[0],
);
const analysisArtifacts = computed(() =>
  artifacts.value.filter((item) =>
    ["GRAPH", "REVIEW", "FUTURE", "FUTURE_WORK"].includes(
      String(item.type).toUpperCase(),
    ),
  ),
);
const writingArtifacts = computed(() =>
  artifacts.value.filter((item) =>
    ["WRITING", "WRITE", "TRANSLATION"].includes(
      String(item.type).toUpperCase(),
    ),
  ),
);
const plotArtifacts = computed(() =>
  artifacts.value.filter((item) =>
    ["CHART", "ARCHITECTURE"].includes(String(item.type).toUpperCase()),
  ),
);
const discoveryPapers = computed(() =>
  hasSearched.value ? searchResults.value : recommendations.value,
);
const topicInput = computed(() => subscriptionTopic(subscriptionQuery.value));
const creatingTopic = ref(false), refreshingTopics = ref(new Set()), feedbackPending = ref(false);
const discoveryReady = ref(false), subscriptionError = ref("");
let subscriptionChange = 0;
const recommendationLoading = ref(false), recommendationError = ref("");
const recommendationKey = computed(() => recommendationInputs(subscriptions.value, papers.value));
const recommendationLoader = createRecommendationLoader(
  () => {
    recommendationLoading.value = true;
    recommendationError.value = "";
    return request(`${projectPath()}/recommendations`);
  },
  data => {
    recommendationMode.value = data?.actualMode || "";
    recommendationWarning.value = data?.warning || "";
    recommendations.value = normalizeList(data, Array.isArray(data?.papers) ? "papers" : "recommendations");
    recommendationLoading.value = false;
  },
  () => {
    recommendationError.value = recommendations.value.length
      ? "推荐更新失败，仍显示上次结果" : "推荐读取失败";
    recommendationLoading.value = false;
  },
);
function loadRecommendations(force = false) {
  return recommendationLoader.update(recommendationKey.value, force);
}
watch([tab, discoveryReady, recommendationKey], () => {
  if (tab.value === "discovery" && discoveryReady.value) loadRecommendations();
});
const discoveryPhase = computed(() => discoveryState(
  hasSearched.value, searching.value, searchResults.value, searchErrors.value,
));
const discoveryScroll = { results: 0, recommendations: 0 };
const scrollKey = () => hasSearched.value ? "results" : "recommendations";
function restoreDiscoveryScroll() {
  const key = scrollKey(), sequence = projectSequence;
  nextTick(() => {
    if (sequence === projectSequence && tab.value === "discovery" && key === scrollKey())
      window.scrollTo(0, discoveryScroll[key]);
  });
}
watch(tab, (current, previous) => {
  if (previous === "discovery") discoveryScroll[scrollKey()] = window.scrollY;
  if (current === "discovery") restoreDiscoveryScroll();
// The pre-render watcher reads the departing view while nextTick waits for the
// incoming list. A synchronous watcher can scroll before Vue queues that render.
}, { flush: "pre" });
function showSearch(visible) {
  discoveryScroll[scrollKey()] = window.scrollY;
  hasSearched.value = visible;
  restoreDiscoveryScroll();
}
const manualImports = computed(() => tasks.value
  .filter(task => task.type === "import" && task.input?.title)
  .sort((a,b) => String(b.createdAt || "").localeCompare(String(a.createdAt || ""))),
);
function jobFor(paper) {
  return manualImports.value.find(({ input }) =>
    input.source === paper.source && input.title === paper.title &&
    (input.arxivId || input.doi || input.pdfUrl || "") ===
      (paper.arxivId || paper.doi || discoveryLink(paper.pdfUrl) || ""),
  );
}
function importedPaper(job) {
  if (!job?.result?.id) return null;
  return papers.value.find(item => item.id === job.result.id && !item.archived);
}
function libraryVersion(paper) {
  return importedPaper(jobFor(paper)) ||
    papers.value.find(item => item.id === paper.libraryPaperId && !item.archived);
}
function importBusy(paper) {
  const job = jobFor(paper);
  return job && ["QUEUED", "RUNNING"].includes(job.status);
}
function isPendingCandidate(paper) {
  return !paper.archived && !supplement.value.ids.includes(paper.id)
    && ["READY", "PARTIAL"].includes(paper.status);
}
const pendingIds = computed(() => {
  const draft = supplement.value;
  if (!draft) return [];
  const imported = manualImports.value
    .filter(job => draft.jobs.includes(job.id) && ["SUCCEEDED","PARTIAL"].includes(job.status))
    .map(job => job.result?.id);
  const references = referenceAdditions(tasks.value, draft.jobs);
  return pendingAdditions(draft.ids, [...draft.queued, ...imported, ...references], papers.value)
    .filter(id => !draft.removed.includes(id));
});
function queueSupplement(id) {
  const draft = supplement.value;
  if (!draft) return;
  draft.removed = draft.removed.filter(other => other !== id);
  if (!draft.queued.includes(id)) draft.queued.push(id);
}
function removePending(id) {
  supplement.value.removed.push(id);
}
function returnToScope(withAdditions) {
  const draft = supplement.value;
  if (draft?.graphId) {
    const graph = analysisArtifacts.value.find(a=>a.id===draft.graphId);
    if (!graph) return ElMessage.warning("原图谱暂时不可用，请刷新。");
    if (!withAdditions) supplement.value=null;
    tab.value="analysis";
    selectAnalysisArtifact(graph);
    return;
  }
  if (!draft || draft.run !== scopeTaskId.value) return;
  const ids = [...draft.ids, ...(withAdditions ? pendingIds.value : [])];
  if (ids.length > 100) return ElMessage.warning("核验最多选择 100 个版本，请先移出部分待加项。");
  if (ids.some(id => !papers.value.some(p => p.id === id && !p.archived)))
    return ElMessage.warning("原核验版本已变更或归档，请重新核对范围。");
  selectedPaperIds.value = ids;
  tab.value = "analysis";
}
const projectPath = () => `/projects/${projectId.value}`;
const graphViews = ref({}), graphFocus = ref({}), exploreReturn = ref(null);
const scopeSession = ref(0), ideaOrigin = ref(null), graphSelection = ref(null);
const ideaSet = ref(null), ideaHistory = ref(null), ideaView = ref({}), ideaBusy = ref(false), ideaNotice = ref("");
const activeGraph = computed(() => {
  const a = selectedArtifact.value;
  return a?.type?.toUpperCase() === "GRAPH" && a.data?.fileCount != null &&
    analysisArtifacts.value.some(item => item.id === a.id) ? a : null;
});
const graphPending = computed(() => supplement.value?.graphId === activeGraph.value?.id && supplement.value?.graphId
  ? pendingIds.value : []);
function saveGraphView(state) {
  if (activeGraph.value) graphViews.value[activeGraph.value.id] = state;
}
function selectAnalysisArtifact(item) {
  selectedArtifact.value = item;
  if (activeGraph.value) revealExplore("graph");
}
function revealExplore(kind) {
  nextTick(() => {
    if (tab.value !== "analysis") return;
    const selector = kind === "graph" ? '[data-testid="citation-workspace"]'
      : kind === "scope" ? ".scope" : '[data-testid="idea-review"]';
    document.querySelector(selector)?.scrollIntoView({block:"start"});
  });
}
function inspectSource(source, kind) {
  return guardedTransition(async () => {
    const paper = papers.value.find(p => p.id === source.versionId);
    if (!paper) throw new Error("此版本已不在论文库中，请从历史核验记录回查。");
    const anchor = source.blockId && source.quote ? reviewedAnchor(source) : {};
    exploreReturn.value = { kind, scroll:window.scrollY };
    await openPaper(paper, { ...anchor, paperId:paper.id, parseRevision:source.parseRev, quote:source.quote });
  });
}
function backToExplore() {
  const previous = exploreReturn.value;
  exploreReturn.value = null;
  tab.value = "analysis";
  nextTick(() => window.scrollTo(0, previous.scroll));
}
function buildFromReader() {
  return guardedTransition(async () => {
    const id = selectedPaper.value.id;
    const ids = confirmedScope([id],selectedPaperIds.value,papers.value);
    selectedPaperIds.value = ids;
    tab.value = "analysis";
    await analysis("graph",id);
  });
}
function findGraphReference(term) {
  const graph = activeGraph.value;
  if (!graph || !term) return;
  return guardedTransition(() => {
    supplement.value = { graphId:graph.id, ids:graphVersions(graph.data), jobs:[], queued:[], removed:[] };
    searchQuery.value = term;
    hasSearched.value = false;
    searchResults.value = [];
    searchErrors.value = [];
    discoveryScroll.recommendations = 0;
    tab.value = "discovery";
  });
}
function expandGraph(ids) {
  return guardedTransition(async () => {
    const original = graphVersions(activeGraph.value?.data);
    const additions = ids.filter(id => !original.includes(id));
    if (!additions.length || additions.some(id => !graphPending.value.includes(id)))
      throw new Error("请从待加清单中选择已就绪的版本。");
    selectedPaperIds.value = confirmedScope(original,additions,papers.value);
    const task = await analysis("graph");
    if (task?.id && task.status!=="FAILED") supplement.value = null;
  });
}
function clearIdeaOrigin() {
  if (ideaOrigin.value) scopeSession.value++;
  ideaOrigin.value = null;
}
function resetExploration() {
  clearIdeaOrigin();
  graphSelection.value = exploreReturn.value = ideaHistory.value = ideaSet.value = null;
  graphViews.value = {};
  graphFocus.value = {};
  ideaBusy.value = false;
  ideaNotice.value = "";
  ideaView.value = {};
}
async function withIdeas(callback) {
  if (ideaBusy.value) return;
  const epoch = projectSequence;
  ideaBusy.value = true;
  ideaNotice.value = "";
  try {
    const fetch = async (suffix="", body) => {
      const data = await request(projectPath()+"/ideas"+suffix,body ? {method:"POST",body} : {});
      if (epoch !== projectSequence) throw Object.assign(new Error(), {code:"STALE_CONTEXT"});
      return data;
    };
    await callback(fetch);
  } catch (error) {
    if (epoch===projectSequence && error.code!=="STALE_CONTEXT") {
      ideaNotice.value = error.message || "设想记录读取失败，请重试。";
      if (error.status===409) ideaNotice.value += " 请从设想记录重新打开。";
      ElMessage.error(ideaNotice.value);
    }
  } finally { if (epoch===projectSequence) ideaBusy.value = false; }
}
function showIdeas(data, selection) {
  ideaSet.value = data;
  ideaView.value = {};
  ideaHistory.value = null;
  graphSelection.value = selection || null;
  tab.value = "analysis";
  revealExplore("ideas");
}
function loadDiscoveries() {
  if (ideaHistory.value) { ideaHistory.value=null; return; }
  return withIdeas(async fetch => { ideaHistory.value = await fetch(); });
}
function loadDiscovery(id) {
  return withIdeas(async fetch => showIdeas(await fetch("/"+id)));
}
function discoverIdeas(ids, selection) {
  const chosen = [...ids];
  return guardedTransition(() => withIdeas(async fetch => {
    const paperIds = confirmedScope(chosen,[],papers.value);
    const data = await fetch("",{paperIds});
    showIdeas(data,selection);
  }));
}
function verifyGraph(selection) {
  const {primaryId,paperIds} = selection;
  if (!primaryId || !paperIds.includes(primaryId)) return;
  selectedPaperIds.value = [...paperIds];
  return discoverIdeas([primaryId], selection);
}
function editIdea(change) {
  return withIdeas(async fetch => {
    const previous = ideaSet.value;
    const before = previous.groups.find(g=>g.id===change.groupId);
    const data = await fetch("/"+previous.id+"/edit",{revision:previous.revision,...change});
    ideaSet.value = data;
    const g = data.groups.find(row=>row.id===change.groupId) ||
      data.groups.find(row=>row.members.some(m=>m.id===before.members[0].id));
    const filter = change.action==="RESTORE" || change.action==="CORRECT" || change.action==="SPLIT"
      ? (g?.category==="COVERED" ? "covered" : "pending") : ideaView.value.filter || "pending";
    ideaView.value={filter,id:g?.id};
    if (change.action==="LINK") {
      ideaNotice.value = g?.category==="COVERED" ? "全部必要判断均有支持，可在已有覆盖中回查。" : "已更新核验记录，未解条件保留在原组。";
    } else if (change.action==="EXCLUDE") ideaNotice.value = "已移出候选，可从已移出列表恢复。";
  });
}
function verifyIdea(group) {
  return guardedTransition(async () => {
    const origin = ideaSet.value;
    const ids = confirmedScope(graphSelection.value?.paperIds || origin.paperIds,[],papers.value);
    const item = groupDraft(group,papers.value,ids);
    const current = scopeEditor.value?.edited?.();
    if (current && !await ElMessageBox.confirm("将用已确认的设想替换当前正在编辑的命题，是否继续？","切换命题",
      {confirmButtonText:"切换命题",cancelButtonText:"保留编辑"}).then(()=>true,()=>false)) return;
    if (ideaSet.value!==origin) return;
    selectedPaperIds.value = ids;
    readerSource.value = null;
    supplement.value = null;
    scopeTaskId.value = scopeDraftId.value = "";
    scopeCompose.value = false;
    ideaOrigin.value = { id:origin.id, groupId:group.id, items:[item], parent:group.runId || group.parentRunId || "" };
    scopeSession.value++;
    ideaNotice.value = "已带入全部原句。请核对问题与条件，再预览核验范围。";
    revealExplore("scope");
  });
}
function linkDiscovery(run) {
  const origin = ideaOrigin.value;
  if (!origin || origin.id !== ideaSet.value?.id || !run.runId ||
      !["SUCCEEDED","PARTIAL"].includes(run.status)) return;
  const group = ideaSet.value.groups.find(g=>g.id===origin.groupId);
  if (!group || group.runId===run.runId || group.state!=="CONFIRMED") return;
  return editIdea({action:"LINK",groupId:group.id,runId:run.runId});
}
function markdown(value) {
  return renderMarkdown(value);
}
function authorsText(paper) {
  const authors = paper.authors || paper.metadata?.authors || [];
  return Array.isArray(authors)
    ? authors
        .map((item) =>
          typeof item === "string"
            ? item
            : item.name || `${item.firstName || ""} ${item.lastName || ""}`,
        )
        .join(", ")
    : String(authors);
}
const pageIssueNumbers = missingPages;
function pageIssueCount(paper) {
  return pageIssueNumbers(paper).length || Number(paper.failedPages || 0);
}
function paperKey(paper) {
  return String(
    paper.paperKey || paper.arxivId || paper.doi || paper.id || paper.url || paper.title,
  );
}
function formatTime(value) {
  if (!value) return "";
  const date = new Date(value);
  return Number.isNaN(date.getTime())
    ? String(value)
    : date.toLocaleString("zh-CN", {
        month: "2-digit",
        day: "2-digit",
        hour: "2-digit",
        minute: "2-digit",
      });
}
function fail(error) {
  if (error.code === "STALE_CONTEXT" || !user.value) return;
  globalError.value = error.message || String(error);
  if (error.status === 0) connectionError.value = true;
}
async function perform(action) {
  const sequence = projectSequence;
  busy.value = true;
  globalError.value = "";
  try {
    return await action();
  } catch (error) {
    fail(error);
  } finally {
    if (sequence === projectSequence) busy.value = false;
  }
}

const canLogin = computed(
  () => !!credentials.username.trim() && !!credentials.password,
);
const projectTitle = computed(() =>
  projectName(newProjectTitle.value, projects.value),
);
const shelfId = ref(""), shelfEditor = ref(null), draftReturn = ref(null);
function returnToDraftRun(draft) {
  return guardedTransition(()=>{
    openScope({id:draft.runId});
    scopeDraftId.value=draft.draftId;
    scopeSession.value++;
    revealExplore("scope");
  });
}
function readDraftSource(entry) {
  const {anchor,quote}=entry;
  const paper=papers.value.find(p=>p.id===anchor?.versionId);
  if(!paper)return ElMessage.error("原文已不在当前文献库，保留历史摘录。");
  const fromShelf=tab.value==="writing";
  const saved=fromShelf ? {draft:shelfEditor.value?.resumeDraft()} : scopeEditor.value?.resume();
  if(!saved?.draft)return returnPassage(entry);
  return guardedTransition(async()=>{
    await openPaper(paper,{...anchor,quote,paperId:paper.id,parseRevision:anchor.parseRev});
    draftReturn.value={...saved,paper:paper.id,fromShelf};
  });
}
function backToDraft(){
  const ref=draftReturn.value;
  if(!ref)return;
  draftReturn.value=null;
  if(ref.fromShelf){
    shelfId.value=ref.draft;
    tab.value="writing";
  }else{
    openScope({id:ref.run});
    scopeDraftId.value=ref.draft;
    scopeSession.value++;
    revealExplore("scope");
  }
}
const artifactEditor = ref(null);
const scopeEditor = ref(null);
const draftDialog = ref(false),
  newCompositionDialog = ref(false);
const switching = ref(false);
let decideDraft;
function goHome() {
  globalError.value = "";
  tab.value = "workbench";
}

function takeReturnTarget() {
  const saved = sessionStorage.getItem("research-resume");
  sessionStorage.removeItem("research-resume");
  try {
    const target = JSON.parse(saved);
    return target?.userId === user.value.id ? target : null;
  } catch {
    return null;
  }
}

// Internal links carry identifiers only. Resolve them exclusively through
// the signed-in user's allowed projects and the fetched project inventory.
function takeLink() {
  const url = new URL(location.href);
  const q = url.searchParams;
  const project = q.get("project") || q.get("projectId");
  if (!project) return null;
  const target = {
    project,
    tab: q.get("tab"),
    paper: q.get("paper"),
    run: q.get("run"),
    draft: q.get("draft"),
    artifact: q.get("artifact"),
  };
  for (const key of [
    "project",
    "projectId",
    "tab",
    "paper",
    "artifact",
    "run",
    "draft",
  ])
    q.delete(key);
  history.replaceState(history.state, "", url);
  return target;
}

function finishGuard(choice) {
  draftDialog.value = false;
  decideDraft?.(choice);
  decideDraft = null;
}
async function protectDraft() {
  return (
    (await protectEditor(scopeEditor)) && (await protectEditor(shelfEditor)) &&
    (await protectEditor(artifactEditor))
  );
}
async function protectEditor(target) {
  const editor = target.value;
  if (!editor) return true;
  while (user.value && editor === target.value) {
    newCompositionDialog.value = Boolean(editor.pendingComposition?.());
    if (!newCompositionDialog.value && (await editor.saveDraft()))
      return !!user.value && editor === target.value;
    if (!user.value || editor !== target.value) return false;
    const choice = await new Promise((resolve) => {
      decideDraft = resolve;
      draftDialog.value = true;
    });
    if (choice === "cancel") return false;
    if (choice === "stash") return Boolean(editor.persistComposition?.());
    if (choice === "copy") {
      editor.downloadDraft();
      return true;
    }
  }
  return false;
}
async function guardedTransition(action) {
  if (switching.value || !user.value) return;
  const current = projectSequence;
  switching.value = true;
  try {
    if ((await protectDraft()) && current === projectSequence && user.value)
      await action();
  } catch (failure) {
    fail(failure);
  } finally {
    switching.value = false;
  }
}

async function login() {
  if (!canLogin.value || busy.value) return;
  busy.value = true;
  loginError.value = "";
  try {
    const data = await request("/auth/login", {
      method: "POST",
      body: {
        username: credentials.username.trim(),
        password: credentials.password,
      },
    });
    if (!data.token || !data.user?.id) throw new Error("登录响应不完整");
    setToken(data.token);
    user.value = data.user;
    sessionStorage.setItem("research-user", JSON.stringify(data.user));
    await loadProjects();
  } catch (error) {
    if (user.value) fail(error);
    else if (!loginError.value) loginError.value = error.message;
  } finally {
    credentials.password = "";
    busy.value = false;
  }
}

function resetProject() {
  versionReturn.value=null;
  historyTarget.value="";
  savedDrafts.value=[];
  samplePending.value=false;
  ++draftsRequest;
  priorReading = null;
  resetReaderTrail();
  shelfId.value="";
  draftReturn.value=null;
  resetExploration();
  selectedRunId.value = "";
  workbenchPassage.value = null;
  workbenchReading.value = "";
  replan.value = null;
  workbenchSession.value = 0;
  scopeTaskId.value = "";
  scopeDraftId.value = "";
  scopeCompose.value = false;
  readerSource.value = null;
  supplement.value = null;
  invalidateRequests();
  ++projectSequence;
  referenceChoice.value = null;
  referenceSubmitting.value = false;
  ++readingRequest;
  refreshing = false;
  busy.value = false;
  uploading.value = false;
  searching.value = false;
  connectionError.value = false;
  tab.value = "library";
  submittedSearch.value = { source: "", query: "" };
  recommendationLoader.reset();
  discoveryReady.value = creatingTopic.value = feedbackPending.value = recommendationLoading.value = false;
  refreshingTopics.value.clear();
  subscriptionError.value = recommendationError.value = "";
  recommendationMode.value = recommendationWarning.value = "";
  discoveryScroll.results = discoveryScroll.recommendations = 0;
  for (const list of [
    papers,
    tasks,
    artifacts,
    subscriptions,
    recommendations,
    selectedPaperIds,
    uploadRows,
    expandedGroups,
    searchResults,
    searchErrors,
    csvColumns,
    chartY,
  ])
    list.value = [];
  for (const target of [
    readingStructure,
    readingAnchor,
    questionTask,
    answer,
    selectedArtifact,
    dataset,
    duplicatePaper,
  ])
    target.value = null;
  for (const field of [
    newProjectTitle,
    paperFilter,
    readingPaperId,
    questionFocus,
    readingQuestion,
    question,
    topic,
    idea,
    searchQuery,
    importing,
    subscriptionQuery,
    architectureIdea,
    runTopic,
    globalError,
  ])
    field.value = "";
  for (const flag of [
    projectDialog,
    subscriptionDialog,
    runDialog,
    hasSearched,
    autoPlan,
  ])
    flag.value = false;
  statusFilter.value = "ALL";
  readingLanguage.value = "zh";
  searchSource.value = "arxiv";
  runSteps.value = ["parse", "compare", "graph", "review"];
  ++csvEpoch;
  csvPending.value = "";
  chartSubmitting.value = false;
  rawCsv.value=null;chartOrigin.value=emptyOrigin();lastChartKeys.clear();
  Object.assign(chartSpec, {
    kind: "line",
    x: "",
    title: "",
    xUnit: "",
    yUnit: "",
  });
  knownTasks.clear();
  resultActions.clear();
  finishGuard("cancel");
  ElMessageBox.close();
  ElMessage.closeAll();
}

function endSession(expired) {
  const returnTarget =
    expired && user.value && projectId.value
      ? {
          userId: user.value.id,
          project: projectId.value,
          tab: tab.value,
          shelf: tab.value==="writing" ? shelfEditor.value?.resumeDraft() : "",
          artifact: ["analysis", "writing", "plots"].includes(tab.value)
            ? selectedArtifact.value?.id
            : null,
          paper: tab.value === "reader" ? readingPaperId.value : null,
          ...(tab.value === "analysis" ? scopeEditor.value?.resume() : {}),
        }
      : null;
  if (returnTarget)
    sessionStorage.setItem("research-resume", JSON.stringify(returnTarget));
  else sessionStorage.removeItem("research-resume");
  setToken("");
  resetProject();
  user.value = null;
  projectId.value = "";
  projects.value = [];
  credentials.password = "";
  if (!expired) credentials.username = "";
  sessionStorage.removeItem("research-user");
  sessionStorage.removeItem("research-project");
}
function logout() {
  return guardedTransition(() => endSession(false));
}

async function loadProjects() {
  const sequence = projectSequence;
  if (!user.value || sequence !== projectSequence) return;
  const data = await request("/projects");
  if (!user.value || sequence !== projectSequence) return;
  projects.value = rankProjects(normalizeList(data, "projects"));
  const resume = takeReturnTarget();
  const target = takeLink() || resume;
  const requested = target?.project || projects.value.find(p=>p.lastVisitedAt)?.id ||
    sessionStorage.getItem("research-project");
  const member = projects.value.find(
    (item) => String(item.id) === String(requested),
  );
  const id = member?.id || projects.value[0]?.id;
  if (id) await enterProject(id, member ? target : null, false, Boolean(resume && target === resume));
  if (
    target &&
    !member &&
    user.value &&
    projectSequence === sequence + (id ? 1 : 0)
  )
    globalError.value = "该内容不可用";
}

async function confirmProjectDuplicate() {
  try {
    await ElMessageBox.confirm(
      "已有同名项目。新项目会使用独立的资料和任务。",
      "确认新建同名项目",
      { confirmButtonText: "仍要创建", cancelButtonText: "取消" },
    );
    return true;
  } catch {
    return false;
  }
}

async function createProject() {
  const { title, valid, duplicate } = projectTitle.value;
  if (!valid || busy.value || switching.value) return;
  await guardedTransition(async () => {
    const current = () =>
      user.value && projectDialog.value && title === projectTitle.value.title;
    if (duplicate && !(await confirmProjectDuplicate())) return;
    if (!current()) return;
    const create = (confirmed) =>
      request("/projects", {
        method: "POST",
        body: confirmed ? { title, confirmDuplicate: true } : { title },
      });
    await perform(async () => {
      let project;
      try {
        project = await create(duplicate);
      } catch (error) {
        if (
          duplicate ||
          error.status !== 409 ||
          error.code !== "DUPLICATE_PROJECT"
        )
          throw error;
        if (!current() || !(await confirmProjectDuplicate()) || !current())
          return;
        project = await create(true);
      }
      projects.value.unshift(project);
      await enterProject(project.id);
    });
  });
}

const samplePending=ref(false), savedDrafts=ref([]), historyTarget=ref("");
const samplePapers=computed(()=>papers.value.filter(p=>currentProject.value?.samplePaperIds?.includes(p.id)));
const sampleResults=computed(()=>artifacts.value.filter(a=>currentProject.value?.sampleArtifactIds?.includes(a.id)));
let draftsRequest=0;
async function readSavedDrafts(){
  const ticket=++draftsRequest;
  if(!projectId.value||!["history","workbench"].includes(tab.value))return;
  try {
    const response=await request(projectPath()+"/drafts");
    if(ticket===draftsRequest)savedDrafts.value=normalizeList(response,"drafts");
  } catch(e) {
    if(ticket===draftsRequest)fail(e);
  }
}
watch([projectId,tab],readSavedDrafts);
function refreshAll(){refresh();readSavedDrafts();}
function openSample(){
  if(samplePending.value||switching.value)return;
  return guardedTransition(async()=>{
    const seq=projectSequence;
    samplePending.value=true;
    try {
      const sample=await request("/projects/sample",{method:"POST"});
      if(seq!==projectSequence||!user.value)return;
      if(!sample?.sample||!sample.id)throw new Error("样例暂不可用，请稍后重试。");
      projects.value=[sample,...projects.value.filter(p=>p.id!==sample.id)];
      await enterProject(sample.id);
    } finally {if(seq===projectSequence) samplePending.value=false;}
  });
}
function openHistory(key){
  historyTarget.value=key;
  tab.value="history";
}
function startOutput(next){
  selectedArtifact.value=null;
  if(next==="writing")shelfId.value="";
  tab.value=next;
}
function openCurrent(item){
  startOutput(creationTab(String(item.type).toLowerCase()));
  if(String(item.type).toLowerCase()==="chart")viewSavedChart(item);
  else selectedArtifact.value=item;
}
function resumeItem(item){
  return guardedTransition(async()=>{
    const {tab:destination}=nextStep(item);
    const input=item.input||{};
    if(destination==="analysis")return openScope(item);
    if(destination==="writing"){
      shelfId.value=item.draftId||item.result?.draftId;
      tab.value="writing";
      return;
    }
    if(destination==="reader"){
      const version=input.paperId||input.paperIds?.[0]||input.versions?.[0]?.versionId||item.result?.id;
      const paper=papers.value.find(p=>p.id===version);
      if(paper)return openPaper(paper,null,item.status==="WAITING_INPUT");
      readingPaperId.value="";readingStructure.value=null;
      tab.value="reader";
      globalError.value="请选择待定位的原文，原任务尚未重新提交。";
      return;
    }
    if(destination==="discovery"){
      searchQuery.value=input.title||input.query||input.topic||item.result?.bibliography?.title||"";
      showSearch(false);
      tab.value="discovery";
      return;
    }
    if(destination==="ask")return showResult(item);
    if(destination==="history" && artifacts.value.some(a=>a.id===item.result.id))
      return openHistory("result/"+item.result.id);
    selectedRunId.value=managedRun(item)?item.id:"";
    tab.value="tasks";
    await nextTick();
    document.querySelector('[data-run="'+CSS.escape(item.id)+'"]')?.scrollIntoView({block:"center"});
  });
}

function changeProject(id) {
  if (id === projectId.value || !projects.value.some((item) => item.id === id))
    return;
  return guardedTransition(() => enterProject(id));
}

async function enterProject(id, target = null, explicit = true, readOnlyRecovery = false) {
  resetProject();
  if (explicit) goHome();
  projectId.value = id;
  sessionStorage.setItem("research-project", id);
  const sequence = projectSequence;
  const current=projects.value.find(p=>p.id===id);
  if(!readOnlyRecovery && current && (current.lastVisitedAt || current.paperCount!=null)){
    try {
      const visited=await request(projectPath()+"/visit",{method:"POST"});
      if(sequence!==projectSequence||!user.value)return;
      if(visited?.id===id) projects.value=[{...current,...visited},...projects.value.filter(p=>p.id!==id)];
    } catch(e) {
      if(sequence!==projectSequence||!user.value)return;
      fail(e);
    }
  }
  if(current?.sample && !target)goHome();
  await refresh();
  if (!target || sequence !== projectSequence) return;
  if (target.shelf && target.tab==="writing") {
    shelfId.value=target.shelf;
    tab.value="writing";
    return;
  }
  if (target.run || target.draft) {
    const run = tasks.value.find(
      (t) => t.id === target.run && t.type === "verify_scope",
    );
    if (!run) {
      globalError.value = "该内容不可用";
      return;
    }
    openScope(run);
    scopeDraftId.value = target.draft || "";
    scopeCompose.value = target.compose === true;
    return;
  }
  if (target.artifact) {
    const match = [
      ["analysis", analysisArtifacts],
      ["writing", writingArtifacts],
      ["plots", plotArtifacts],
    ].find(([, list]) =>
      list.value.some((item) => item.id === target.artifact),
    );
    if (match) {
      tab.value = match[0];
      selectedArtifact.value = match[1].value.find(
        (item) => item.id === target.artifact,
      );
      return;
    }
  } else if (target.paper) {
    const paper = papers.value.find((item) => item.id === target.paper);
    if (paper) return openPaper(paper);
  } else if (
    target.tab === "workbench" ||
    navigation.some((item) => item.id === target.tab)
  ) {
    tab.value = target.tab;
    return;
  } else if (!target.tab) return goHome();
  globalError.value = "该内容不可用";
}
async function refresh() {
  if (!user.value || !projectId.value || refreshing) return;
  const selected = projectId.value,
    sequence = projectSequence,
    change = subscriptionChange,
    path = projectPath();
  refreshing = true;
  try {
    const results = await Promise.allSettled([
      request(`${path}/papers`),
      request(`${path}/tasks`),
      request(`${path}/artifacts`),
      request(`${path}/subscriptions`),
    ]);
    if (selected !== projectId.value || sequence !== projectSequence) return;
    const keys = ["papers", "tasks", "artifacts", "subscriptions"],
      targets = [papers, tasks, artifacts, subscriptions];
    results.forEach((result, index) => {
      if (keys[index] === "subscriptions") {
        // A manual refresh or creation may have committed since this poll began.
        if (change !== subscriptionChange) return;
        subscriptionError.value = result.status === "rejected" ? "追踪主题读取失败，稍后自动重试" : "";
      }
      if (result.status === "fulfilled") {
        targets[index].value = normalizeList(result.value, keys[index]);
      }
      else if (index < 3) fail(result.reason);
    });
    discoveryReady.value = true;
    connectionError.value = results
      .slice(0, 3)
      .some((result) => result.status === "rejected");
    for (const task of tasks.value) {
      if (task.id === questionTask.value?.id && (task.revision || 0) >= (questionTask.value?.revision || 0))
        questionTask.value = task;
      const previous = knownTasks.get(task.id);
      knownTasks.set(task.id, task.status);
      if (
        previous &&
        !["SUCCEEDED", "FAILED", "CANCELLED", "PARTIAL", "COMPLETED"].includes(
          previous,
        ) &&
        isTerminalTask(task)
      ) {
        if (task.status === "SUCCEEDED" || task.status === "COMPLETED") {
          ElMessage.success("科研任务已完成");
          applyResult(task);
        } else if (task.status === "FAILED")
          ElMessage.error(
            typeof task.error === "string"
              ? task.error
              : "科研任务失败，可在任务页重试。",
          );
      }
    }
  } catch (error) {
    fail(error);
  } finally {
    if (sequence === projectSequence) refreshing = false;
  }
}
async function submitTask(path, body, action) {
  return perform(async () => {
    const task = await request(`${projectPath()}${path}`, {
      method: "POST",
      body,
    });
    if (task.id) {
      knownTasks.set(task.id, task.status);
      tasks.value.unshift(task);
      if (action) resultActions.set(task.id, action);
    }
    if (isTerminalTask(task)) applyResult(task);
    ElMessage.success("任务已提交，可在科研任务中查看进度。");
    return task;
  });
}
function applyResult(task) {
  const result = task.result;
  if (!result) return;
  const action = resultActions.get(task.id);
  if (action === "answer" || result.answer || result.type === "comparison") {
    if (!questionTask.value || questionTask.value.id === task.id) {
      setQuestionTask(task);
      answer.value = result;
    }
  } else if (result.id && (result.type || result.content || result.data)) {
    const index = artifacts.value.findIndex((item) => item.id === result.id);
    if (index >= 0) artifacts.value[index] = result;
    else artifacts.value.unshift(result);
    selectedArtifact.value = result;
    const type = String(result.type).toUpperCase();
    if(type==="CHART" && action?.type==="chart")lastChartKeys.set(result.id,action.key);
    if (type==="GRAPH" && action?.focus) graphFocus.value[result.id]=action.focus;
    if (["GRAPH", "REVIEW", "FUTURE", "FUTURE_WORK"].includes(type))
      tab.value = "analysis";
    else if (["WRITING", "WRITE"].includes(type) && !shelfId.value) tab.value = "writing";
    else if (["CHART", "ARCHITECTURE"].includes(type)) tab.value = "plots";
    if (type==="GRAPH") revealExplore("graph");
  }
  resultActions.delete(task.id);
}
function findSupplement({ run, items, ids, edited, stillCurrent }) {
  return guardedTransition(async () => {
    const sequence = projectSequence;
    if (edited) {
      const replace = await ElMessageBox.confirm(
        "补文会用历史命题和文献清单替换当前编辑内容。取消可继续编辑当前命题。",
        "恢复历史命题",
        { confirmButtonText: "恢复并补文", cancelButtonText: "取消" },
      ).then(() => true, () => false);
      if (!replace) return;
    }
    if (sequence !== projectSequence || !user.value) return;
    if (!stillCurrent())
      return ElMessage.error("执行记录或文献已更新，请重新核对补文范围。");
    clearIdeaOrigin();
    supplement.value = {
      run, items: JSON.parse(JSON.stringify(items)),
      ids: [...ids], jobs: [], queued: [], removed: [],
    };
    scopeTaskId.value = run;
    scopeDraftId.value = "";
    scopeCompose.value = false;
    readerSource.value = null;
    selectedPaperIds.value = [...ids];
    tab.value = "discovery";
  });
}
const managedRun = (task) => ["verify_scope","agent_plan"].includes(task.type);
function readFromWorkbench(id) {
  const paper = papers.value.find(p => p.id === id);
  if (paper) openPaper(paper, null, true);
}
function openNewRun({ runId }) {
  selectedRunId.value = runId;
  tab.value = "tasks";
  refresh();
}
function replanRun(run) {
  replan.value = run;
  workbenchPassage.value = null;
  workbenchReading.value = "";
  workbenchSession.value++;
  tab.value = "workbench";
}
function openScope(task) {
  clearIdeaOrigin();
  supplement.value = null;
  selectedArtifact.value = null;
  readerSource.value = null;
  scopeDraftId.value = "";
  scopeCompose.value = false;
  scopeTaskId.value = task.id;
  tab.value = "analysis";
}
function showResult(task) {
  if (task.type === "reference_import") {
    tab.value = "library";
    return;
  }
  if (["ask","compare"].includes(task.type)) {
    question.value = task.input?.question || task.input?.topic || "";
    selectedPaperIds.value = [...(task.input?.paperIds || [])];
    questionFocus.value = "";
    setQuestionTask(task);
    tab.value = "ask";
    return;
  }
  applyResult(task);
  if (task.result?.type?.toLowerCase() === "translation") {
    const artifact = task.result;
    const paperId = artifact.paperId || task.input?.paperId;
    const paper = papers.value.find((item) => item.id === paperId);
    if (paper) {
      readingLanguage.value = translationLanguage(artifact) || "zh";
      openPaper(
        paper,
        artifact.evidence?.find((source) => source.paperId === paperId) || null,
      );
    }
  }
  if (task.result?.artifacts) {
    selectedArtifact.value = task.result.artifacts.at(-1);
    tab.value = "analysis";
  }
}
const uploadLabels = {
  PENDING: "上传中",
  REJECTED: "拒绝",
  ACCEPTED: "已接收",
  DUPLICATE: "已存在",
};
const uploadRows = ref([]);
const uploadCount = (status) =>
  uploadRows.value.filter((row) => row.status === status).length;
const retryableUploads = computed(() =>
  uploadRows.value.filter((row) => row.status === "REJECTED" && row.canRetry),
);
const receiptPaper = (row) => papers.value.find((p) => p.id === row.paperId);
function uploadPapers(event) {
  const files = Array.from(event.target.files || []);
  event.target.value = "";
  if (uploading.value || !files.length) return;
  const limit = uploadLimit(files);
  if (limit) {
    uploadRows.value = [];
    ElMessage.error(limit);
    return;
  }
  uploadRows.value = uploadEntries(files);
  return sendUploads(
    uploadRows.value.filter((row) => row.status === "PENDING"),
  );
}

// Retry indices belong to the new multipart request, not to its file names.
async function sendUploads(pending) {
  if (uploading.value || !pending.length) return;
  uploading.value = true;
  const sequence = projectSequence;
  try {
    const form = new FormData();
    for (const row of pending) {
      form.append("files", row.file);
      row.status = "PENDING";
      row.message = "";
    }
    const data = await request(`${projectPath()}/papers`, {
      method: "POST",
      body: form,
    });
    if (sequence !== projectSequence) return;
    pending.forEach((row, index) => {
      const receipt = data.receipts?.find((r) => r.inputIndex === index);
      const error = data.errors?.find((r) => r.inputIndex === index);
      if (
        receipt &&
        ["ACCEPTED", "DUPLICATE", "REJECTED"].includes(receipt.status)
      ) {
        row.status = receipt.status;
        row.paperId = receipt.paperId;
        row.message = receipt.message || error?.message;
        row.cached = receipt.cached;
      } else {
        row.status = "REJECTED";
        row.message = error?.message || "缺少文件回执，请刷新论文库核对。";
      }
    });
    for (const task of data.tasks || []) knownTasks.set(task.id, task.status);
  } catch (error) {
    for (const row of pending) {
      row.status = "REJECTED";
      row.message = error.message;
    }
  } finally {
    if (sequence === projectSequence) uploading.value = false;
  }
  if (sequence === projectSequence) await refresh();
}

function togglePaper(id) {
  libraryIds.value = libraryIds.value.includes(id)
    ? libraryIds.value.filter((item) => item !== id)
    : [...libraryIds.value, id];
}
async function openReviewedPage({paperId, page, parseRevision}) {
  const project = projectId.value, sequence = ++readingRequest;
  await perform(async () => {
    const path = projectPath() + "/papers";
    const [summary, structure] = await Promise.all([
      request(path),
      request(path + "/" + paperId + "/structure?parseRevision=" + parseRevision)
    ]);
    if (project !== projectId.value || sequence !== readingRequest ||
        tab.value !== "reader" || readingPaperId.value !== paperId) return;
    if (structure.id !== paperId || structure.parseRevision !== parseRevision)
      throw new Error("未返回指定修订，请重新核对文献。");
    // Publish the summary, pinned structure and page together, after the reader opts in.
    papers.value = normalizeList(summary, "papers");
    readingStructure.value = structure;
    resetReaderTrail();
    readingAnchor.value = {paperId, page, parseRevision, reviewPage:true};
  });
}
// Citation detours live only in this project session. Return frames keep the
// exact revision, even when the library refreshes while another paper is open.
const readerEntry = ref(0), readerTrail = ref([]), readerResume = ref(null), readerSearch = ref(false);
let priorReading = null;
watch(tab, (current, previous) => {
  if (previous !== "reader" || readerSearch.value) return;
  // The next sidebar visit resumes ordinary reading. External evidence is
  // pinned only while it is displayed, including any nested citation visits.
  if (priorReading) {
    ++readingRequest;
    readingPaperId.value = priorReading.id;
    readingStructure.value = priorReading.structure;
    readingLanguage.value = priorReading.language;
    readingAnchor.value = null;
    readingQuestion.value = "";
    priorReading = null;
    resetReaderTrail();
  } else if (!readingAnchor.value && !readerTrail.value.length) readerResume.value = null;
});
function resetReaderTrail() {
  readerEntry.value++;
  readerTrail.value = [];
  readerResume.value = null;
  readerSearch.value = false;
}
async function followReaderReference({paperId, query, state}) {
  const target = papers.value.find(p => p.id === paperId && !p.archived && p.fileRef);
  if (!target && !query) return ElMessage.warning("该版本已不在当前项目中。");
  readerTrail.value.push({
    paperId: readingPaperId.value, anchor: readingAnchor.value,
    language: readingLanguage.value, state, scroll: window.scrollY,
    draft: draftReturn.value, question: readingQuestion.value,
    explore: exploreReturn.value, workbench: workbenchReading.value,
  });
  if (query) {
    readerSearch.value = true;
    searchQuery.value = query;
    hasSearched.value = false;
    searchResults.value = [];
    searchErrors.value = [];
    tab.value = "discovery";
    return;
  }
  readerEntry.value++;
  readerResume.value = null;
  readingStructure.value = null;
  readingPaperId.value = target.id;
  readingAnchor.value = { paperId:target.id, citationVisit:true };
  draftReturn.value = exploreReturn.value = null;
  readingQuestion.value = workbenchReading.value = "";
  await selectReadingPaper();
}
async function returnReaderReference() {
  const frame = readerTrail.value.at(-1);
  if (!frame) return;
  if (!papers.value.some(p=>p.id===frame.paperId && p.fileRef))
    return ElMessage.warning("原版本已不在当前项目中。");
  readerTrail.value.pop();
  readerEntry.value++;
  readerSearch.value = false;
  readerResume.value = frame.state;
  readingPaperId.value = frame.paperId;
  readingAnchor.value = frame.anchor;
  readingLanguage.value = frame.language;
  readingStructure.value = null;
  draftReturn.value = frame.draft;
  readingQuestion.value = frame.question;
  exploreReturn.value = frame.explore;
  workbenchReading.value = frame.workbench;
  tab.value = "reader";
  await selectReadingPaper();
  if (readerResume.value === frame.state && tab.value === "reader")
    await nextTick(() => window.scrollTo(0,frame.scroll));
}
async function openPaper(paper, anchor = null, fromWorkbench = false) {
  if (!anchor) priorReading = null;
  else if (!priorReading && readingStructure.value && (!readingAnchor.value || readingAnchor.value.reviewPage))
    priorReading = {id:readingPaperId.value, structure:readingStructure.value, language:readingLanguage.value};
  resetReaderTrail();
  if (tab.value !== "analysis" || !anchor?.versionId && !anchor?.parseRevision) exploreReturn.value = null;
  workbenchReading.value = fromWorkbench ? paper.id : "";
  readingStructure.value = null;
  readingPaperId.value = paper.id;
  draftReturn.value=null;
  readingQuestion.value = "";
  readingAnchor.value = anchor;
  tab.value = "reader";
  await selectReadingPaper();
}
async function changeReadingPaper() {
  priorReading = null;
  resetReaderTrail();
  draftReturn.value=null;
  readingQuestion.value = "";
  readingAnchor.value = null;
  readingStructure.value = null;
  await selectReadingPaper();
}
async function selectReadingPaper() {
  const selected = readingPaperId.value;
  const sequence = ++readingRequest;
  const revision = Number(readerResume.value?.revision || readingAnchor.value?.parseRevision);
  const historical =
    (!readingAnchor.value?.paperId || readingAnchor.value.paperId === selected) &&
    Number.isInteger(revision) &&
    revision > 0;
  await perform(async () => {
    const structure = await request(
      `${projectPath()}/papers/${selected}/structure${historical ? `?parseRevision=${revision}` : ""}`,
    );
    if (sequence === readingRequest)
      readingStructure.value =
        historical && structure.parseRevision == null
          ? { ...structure, requestedRevision: revision }
          : structure;
  });
}
async function openSource(source) {
  const paper = papers.value.find(
    (item) =>
      item.id ===
      (source.paperId || source.documentId || source.source?.paperId),
  );
  if (!paper) {
    fail(new Error("该出处对应的论文不在当前项目中。"));
    return;
  }
  if (source.fromGraph) return guardedTransition(() => openPaper(paper));
  await openPaper(paper, source);
}
const referenceChoice = ref(null), referenceSubmitting = ref(false);
let referenceRequestId = 0;
async function previewReferences(paper) {
  const sequence = projectSequence, requestId = ++referenceRequestId;
  await perform(async () => {
    const rows = await request(`${projectPath()}/papers/${paper.id}/references`);
    if (sequence !== projectSequence || requestId !== referenceRequestId) return;
    referenceChoice.value = { ...referencePlan(paper.id, rows), title: paperTitle(paper) };
  });
}
async function confirmReferences(body) {
  const choice = referenceChoice.value, draft = supplement.value;
  if (!choice || !body || referenceSubmitting.value) return;
  referenceSubmitting.value = true;
  const task = await submitTask("/import-references", body);
  if (choice !== referenceChoice.value) return;
  referenceSubmitting.value = false;
  if (!task?.id) {
    choice.error = globalError.value || "提交未完成，请重新核对勾选项。";
    return;
  }
  if (draft && draft === supplement.value) draft.jobs.push(task.id);
  referenceChoice.value = null;
  tab.value = "tasks";
}
async function paperCommand(command, paper) {
  if (command === "parse") await submitTask(`/papers/${paper.id}/parse`, {});
  else if (command === "download")
    await perform(() =>
      download(
        `${projectPath()}/papers/${paper.id}/file`,
        paper.filename || `${paperTitle(paper)}.pdf`,
      ),
    );
  else if (command === "references") await previewReferences(paper);
  else if (command === "archive") {
    const sequence = projectSequence;
    const path = `${projectPath()}/papers/${paper.id}`;
    const impact = await perform(() => request(`${path}/archive-impact`));
    if (!impact || sequence !== projectSequence) return;
    const target = impact.versions?.find(item => item.id === paper.id);
    if (!target?.revision || !Number.isInteger(impact.historyCount))
      return ElMessage.error("无法确认归档影响，请刷新后重试。");
    const versions = impact.versions.map(item =>
      `《${paperTitle(item)}》· 原件版本 ${item.documentVersion || 1} · 解析修订 ${item.parseRevision || 1}${item.sourceVersion ? " · " + item.sourceVersion : ""}`,
    ).join("、");
    try {
      await ElMessageBox.confirm(
        `受影响版本为${versions}。历史引用 ${impact.historyCount} 项（执行 ${impact.executions} 项，成果 ${impact.artifacts} 项，草稿 ${impact.drafts || 0} 份）。归档后不再用于新任务和订阅推荐，已授权的历史记录仍保留原件。当前版本无法恢复。`,
        "确认归档此版本",
        {
          type: "warning",
          confirmButtonText: "确认归档，无法恢复",
          cancelButtonText: "取消",
        },
      );
      if (sequence !== projectSequence || !user.value) return;
      await perform(async () => {
        await request(`${path}?revision=${target.revision}`, {
          method: "DELETE",
        });
        if (sequence !== projectSequence) return;
        for (const item of searchResults.value)
          if (libraryVersion(item)?.id === paper.id) item.libraryStatus = "ARCHIVED";
        recommendations.value = recommendations.value.filter(item => libraryVersion(item)?.id !== paper.id);
        papers.value = papers.value.filter(item => item.id !== paper.id);
        selectedPaperIds.value = selectedPaperIds.value.filter(
          (id) => id !== paper.id,
        );
        await refresh();
      });
    } catch {}
  }
}
function scopePaperLabel(paper) {
  const title = paperTitle(paper);
  return paper.filename && !title.includes(paper.filename)
    ? title + " · " + paper.filename
    : title;
}
function versionLabel(paper) {
  return [paperTitle(paper), paper.sourceVersion, paper.metadata?.doi, paper.id]
    .filter(Boolean)
    .join(" · ");
}
function versionScore(value) {
  return Number.isFinite(value) ? value.toFixed(3) : "未计算";
}
const versionReturn=ref(null);
function openVersionSource(source) {
  const selection=duplicatePaper.value;
  if(!selection)return;
  versionReturn.value={selection,tab:tab.value,paperId:source.paperId};
  duplicatePaper.value=null;
  return openSource(source);
}
function backToComparison(){
  const previous=versionReturn.value;
  if(!previous)return;
  tab.value=previous.tab;
  duplicatePaper.value=previous.selection;
  versionReturn.value=null;
}
function openDuplicate(paper) {
  versionReturn.value=null;
  const matches = new Map(
    (paper.duplicateCandidates || []).map((item) => [
      item.paperId || item.id,
      item,
    ]),
  );
  // Keep the revisions the user actually saw, even if polling refreshes the list.
  const others = papers.value
    .filter((item) => item.id !== paper.id && !item.archived)
    .sort((a, b) => Number(matches.has(b.id)) - Number(matches.has(a.id)));
  duplicatePaper.value = {
    paper,
    others,
    matches,
    candidateId: "",
    preferredVersionId: "",
    conflict: false,
    error: "",
  };
}
const duplicateCandidate = computed(() => {
  const selection = duplicatePaper.value;
  return selection?.others.find((item) => item.id === selection.candidateId);
});
const duplicateMatch = computed(() =>
  duplicatePaper.value?.matches.get(duplicateCandidate.value?.id),
);
const hasVersionRevisions = computed(
  () =>
    duplicatePaper.value?.paper.revision != null &&
    duplicateCandidate.value?.revision != null,
);
const canResolveDuplicate = computed(
  () =>
    hasVersionRevisions.value && !busy.value && !duplicatePaper.value.conflict,
);

async function resolveDuplicate(decision) {
  if (!canResolveDuplicate.value) return;
  const selection = duplicatePaper.value;
  const { paper } = selection;
  const candidate = duplicateCandidate.value;
  const body = {
    candidateId: candidate.id,
    expectedRevision: paper.revision,
    expectedCandidateRevision: candidate.revision,
    decision,
  };
  if (decision === "KEEP_BOTH") {
    if (![paper.id, candidate.id].includes(selection.preferredVersionId))
      return;
    body.preferredVersionId = selection.preferredVersionId;
  } else if (decision !== "INDEPENDENT") {
    body.preferredVersionId =
      decision === "PREFER_NEW" ? paper.id : candidate.id;
  }
  await perform(async () => {
    try {
      await request(`${projectPath()}/papers/${paper.id}/duplicate`, {
        method: "POST",
        body,
      });
    } catch (error) {
      if (selection !== duplicatePaper.value) return;
      selection.conflict = error.status === 409;
      selection.error = selection.conflict
        ? "版本已有变化。请关闭弹窗并在刷新后重新核对。"
        : error.message;
      if (selection.conflict) await refresh();
      return;
    }
    if (selection === duplicatePaper.value) duplicatePaper.value = null;
    await refresh();
  });
}
async function translatePaper(targetLanguage) {
  if (readOnlyEdition(selectedPaper.value, readingStructure.value)) {
    fail(new Error("当前为只读原文。请从论文库打开最新版本后提交全文翻译。"));
    return;
  }
  if (selectedPaper.value)
    await submitTask(
      `/papers/${selectedPaper.value.id}/translate`,
      { targetLanguage },
      "translation",
    );
}
const questionTask = ref(null);
const questionFocus = ref("");
const readingQuestion = ref("");
const questionApi = (path, options) => request(projectPath() + path, options);

function subscribeAnswer(id, after, receive, signal) {
  return streamRequest(`${projectPath()}/tasks/${encodeURIComponent(id)}/answer-stream?after=${after}`,signal,
    (body,current) => readQuestionEvents(body,id,true,frame => { current(); return receive(frame); }), after);
}
function setQuestionTask(row) {
  if (!row?.id) return;
  if (questionTask.value?.id === row.id && (row.revision || 0) < (questionTask.value.revision || 0)) return;
  questionTask.value = row;
  knownTasks.set(row.id,row.status);
  const i = tasks.value.findIndex(t => t.id === row.id);
  if (i >= 0) tasks.value[i] = row;
  if (isTerminalTask(row)) {
    resultActions.delete(row.id);
    answer.value = ["SUCCEEDED","PARTIAL","COMPLETED"].includes(row.status) ? row.result : null;
  }
}
const liveQuestionId = computed(() => {
  const task = questionTask.value;
  return tab.value === "ask" && task && !isTerminalTask(task) ? task.id : "";
});
watch(liveQuestionId, (id, previous, cleanup) => {
  if (!id) return;
  const path = projectPath() + "/tasks/" + encodeURIComponent(id);
  const sequence = projectSequence;
  cleanup(followQuestion(id, {
    connect: (emit,signal) => streamRequest(path + "/events",signal,(body,current) =>
      readQuestionEvents(body,id,false,frame => { current(); return emit(frame); })),
    load: signal => request(path,{signal}),
    update: row => {
      if (sequence === projectSequence && liveQuestionId.value === id) setQuestionTask(row);
    },
  }));
});
function locateQuestion(source,key) {
  const anchor = source.anchor || source;
  const id = anchor.versionId || anchor.paperId || source.paperId;
  if (!id) return fail(new Error("无法确定原文版本，请重新选择来源。"));
  return guardedTransition(async () => {
    await openSource({...source,...anchor,paperId:id,parseRevision:anchor.parseRev || anchor.parseRevision});
    if (tab.value === "reader") {
      readingQuestion.value = id;
      questionFocus.value = key || "";
    }
  });
}
function verifyQuestion(source) {
  return guardedTransition(async () => {
    const a=source.anchor;
    const p=papers.value.find(item=>item.id===a?.versionId);
    if (!p || p.archived || Number(p.parseRevision)!==Number(a.parseRev) || !source.quote?.trim())
      throw new Error("原文版本已变化，请重新定位并选择出处。");
    const ids=questionTask.value?.input?.paperIds || selectedPaperIds.value;
    selectedPaperIds.value=[...new Set([p.id,...ids])];
    clearIdeaOrigin();
    supplement.value=null;
    scopeTaskId.value=scopeDraftId.value="";
    scopeCompose.value=false;
    // Only the approved source span is an origin. Generated text is never placed in the quote.
    readerSource.value={anchor:{versionId:a.versionId,parseRev:a.parseRev,blockId:a.blockId,page:a.page,start:a.start,end:a.end},quote:source.quote};
    scopeSession.value++;
    tab.value="analysis";
    revealExplore("scope");
  });
}
async function cancelQuestion(row) {
  const sequence = projectSequence;
  await perform(async () => {
    const result=await questionApi(`/tasks/${encodeURIComponent(row.id)}/cancel`,{method:"POST",body:{}});
    if (sequence === projectSequence && questionTask.value?.id === result.id) setQuestionTask(result);
  });
}
function afterQuestionWrite() {
  ElMessage.success("已写入草稿，可在学术写作中查看。");
  refresh();
}
async function runQuestion(path, body) {
  const sequence=projectSequence;
  const task=await submitTask(path,body,"answer");
  if(!task?.id || sequence!==projectSequence)return;
  questionFocus.value="";
  answer.value=null;
  setQuestionTask(task);
}
async function ask() {
  if (!acceptsCount("ask")) return;
  await runQuestion("/ask", {paperIds:[...selectedPaperIds.value],question:question.value.trim()});
}
async function compareSelection(topic) {
  if(!acceptsCount("compare"))return;
  await runQuestion("/compare",{paperIds:[...selectedPaperIds.value],topic});
}
async function analysis(type, focus) {
  if (["compare", "graph", "review"].includes(type) && !acceptsCount(type))
    return;
  return submitTask(
    `/analysis/${type}`,
    {
      paperIds: selectedPaperIds.value,
      topic: topic.value,
      idea: type === "architecture" ? architectureIdea.value : idea.value,
    },
    focus ? { type, focus } : type,
  );
}
async function search() {
  if (searching.value || !searchQuery.value.trim()) return;
  const sequence = projectSequence;
  if (!hasSearched.value) discoveryScroll.recommendations = window.scrollY;
  submittedSearch.value = { query: searchQuery.value.trim(), source: searchSource.value };
  discoveryScroll.results = 0;
  searching.value = true;
  searchResults.value = [];
  searchErrors.value = [];
  hasSearched.value = true;
  try {
    const data = await request(
      `${projectPath()}/search?q=${encodeURIComponent(searchQuery.value.trim())}&source=${encodeURIComponent(searchSource.value)}`,
    );
    if (sequence !== projectSequence) return;
    searchResults.value = normalizeList(data, "papers").slice(0, 20);
    searchErrors.value = normalizeList(data.errors, "errors");
  } catch (error) {
    if (sequence !== projectSequence) return;
    searchResults.value = [];
    searchErrors.value = [error.message];
  } finally {
    if (sequence === projectSequence) searching.value = false;
  }
}
async function importPaper(paper) {
  if (importing.value || importBusy(paper) || libraryVersion(paper) || paper.libraryStatus === "ARCHIVED") return;
  const sequence = projectSequence, draft = supplement.value;
  importing.value = paperKey(paper);
  const task = await submitTask("/import", {
    title: paper.title,
    source: paper.source,
    authors: paper.authors,
    year: paper.year,
    published: paper.published,
    abstract: paper.abstract || paper.abstractText,
    citationCount: paper.citationCount,
    pdfUrl: discoveryLink(paper.pdfUrl || paper.pdf_url),
    url: discoveryLink(paper.url),
    arxivId: paper.arxivId,
    doi: paper.doi,
  });
  if (sequence !== projectSequence) return;
  if (draft && draft === supplement.value && task?.id) draft.jobs.push(task.id);
  importing.value = "";
}
async function feedback(paper, value) {
  if (feedbackPending.value) return;
  const sequence = projectSequence;
  feedbackPending.value = true;
  try {
    await request(`${projectPath()}/feedback`, {
      method: "POST", body: { paperKey: paperKey(paper), value },
    });
    if (sequence !== projectSequence) return;
    paper.feedback = value;
    ElMessage.success(value === 1 ? "已记录本项目的兴趣" : "已减少本项目的此类推荐");
    await loadRecommendations(true);
  } catch (error) {
    if (sequence === projectSequence) fail(error);
  } finally {
    if (sequence === projectSequence) feedbackPending.value = false;
  }
}
function saveSubscription(item) {
  ++subscriptionChange;
  subscriptionError.value = "";
  const index = subscriptions.value.findIndex(s => s.id === item.id);
  if (index < 0) subscriptions.value.push(item);
  else subscriptions.value[index] = item;
}
async function createSubscription() {
  if (!topicInput.value.valid || creatingTopic.value) return;
  const sequence = projectSequence;
  creatingTopic.value = true;
  try {
    const item = await request(`${projectPath()}/subscriptions`, {
      method: "POST", body: { query: topicInput.value.query, enabled: true },
    });
    if (sequence !== projectSequence) return;
    saveSubscription(item);
    subscriptionDialog.value = false;
    subscriptionQuery.value = "";
  } catch (error) {
    if (sequence === projectSequence) fail(error);
  } finally {
    if (sequence === projectSequence) creatingTopic.value = false;
  }
}
async function refreshSubscription(subscription) {
  const { id } = subscription;
  if (refreshingTopics.value.has(id)) return;
  const sequence = projectSequence;
  refreshingTopics.value.add(id);
  try {
    const item = await request(`${projectPath()}/subscriptions/${encodeURIComponent(id)}/refresh`, {method:"POST"});
    if (sequence !== projectSequence) return;
    saveSubscription(item);
    if (!item.error) ElMessage.success("arXiv 追踪主题已更新");
  } catch (error) {
    if (sequence === projectSequence) fail(error);
  } finally {
    if (sequence === projectSequence) refreshingTopics.value.delete(id);
  }
}
function artifactSaved(saved) {
  const index = artifacts.value.findIndex((item) => item.id === saved.id);
  if (index >= 0) artifacts.value[index] = saved;
  if (selectedArtifact.value?.id === saved.id) selectedArtifact.value = saved;
}
async function uploadCsv(event) {
  const sequence = projectSequence;
  const file = event.target.files?.[0];
  event.target.value = "";
  if (!file || chartSubmitting.value) return;
  const generation = ++csvEpoch;
  const current = () => generation === csvEpoch && sequence === projectSequence;
  // 选定新文件后立即清除旧回执，防止上传中或失败时仍能提交上份数据。
  dataset.value = null;
  rawCsv.value = null;
  csvColumns.value = [];
  chartSpec.x = "";
  chartY.value = [];
  csvPending.value = file.name;
  globalError.value = "";
  try {
    const parsed=await readChartFile(file);
    if (!current()) return;
    const columns=parsed.headers;
    const form = new FormData();
    form.append("file", file);
    const receipt = await request(`${projectPath()}/datasets`, {
      method: "POST",
      body: form,
    });
    if (!current()) return;
    if (typeof receipt?.fileRef !== "string" || !receipt.fileRef.trim())
      throw new Error("CSV 上传回执缺少文件标识，请重新上传。");
    dataset.value = { ...receipt, filename: receipt.filename || file.name };
    rawCsv.value=parsed;
    csvColumns.value = columns;
    chartSpec.x = columns[0] || "";
    chartY.value = columns.length > 1 ? [columns[1]] : [];
    if(chartOrigin.value.enabled && chartOrigin.value.tableNumber==="4" && chartOrigin.value.dataset==="CIFAR-10"
      && columns.includes("bsize") && columns.includes("NLL_bits_per_dim"))setOriginalUnits();
  } catch (error) {
    if (current()) fail(error);
  } finally {
    if (current()) csvPending.value = "";
  }
}
async function createChart() {
  if (!canCreateChart.value) return;
  const sequence = projectSequence;
  chartSubmitting.value = true;
  try {
    await perform(async () => {
      const spec = safeFigureSpec({ ...chartSpec, y: chartY.value });
      const source=buildChartSource(chartOrigin.value,papers.value,spec);
      await submitTask("/charts", { csvFileRef: dataset.value.fileRef, spec, ...(source?{source}:{}) },
        {type:"chart",key:chartKeyNow.value});
    });
  } finally {
    if (sequence === projectSequence) chartSubmitting.value = false;
  }
}
async function startRun() {
  if (!autoPlan.value) {
    if (runSteps.value.includes("compare") && !acceptsCount("compare")) return;
    if (
      runSteps.value.some((step) => ["graph", "review"].includes(step)) &&
      !acceptsCount("run")
    )
      return;
  }
  const task = await submitTask("/runs", {
    paperIds: selectedPaperIds.value,
    topic: runTopic.value,
    steps: runSteps.value,
    autoPlan: autoPlan.value,
    confirmed: true,
  });
  if (task) {
    runDialog.value = false;
    tab.value = "tasks";
  }
}
async function taskAction(task, action) {
  await perform(async () => {
    const updated = await request(
      `${projectPath()}/tasks/${task.id}/${action}`,
      { method: "POST", body: {} },
    );
    knownTasks.set(updated.id, updated.status);
    await refresh();
  });
}
function taskResultSummary(result) {
  const lines = [];
  if (result.status) lines.push(`状态 ${formatStatus(result.status)}`);
  if (result.answer || result.content)
    lines.push(String(result.answer || result.content).slice(0, 1200));
  if (result.citations || result.evidence)
    lines.push(`来源 ${(result.citations || result.evidence).length}处`);
  if (result.artifacts) lines.push(`已保存成果 ${result.artifacts.length}项`);
  if (result.actualMode) lines.push(`检索方式 ${result.actualMode}`);
  if (result.title) lines.push(`标题 ${result.title}`);
  if (result.referenceAssessment) {
    for (const item of result.papers || [])
      lines.push(`${item.title || item.id} · ${importLabel({ result: item })}`);
    for (const item of result.missing || [])
      lines.push(`${item.reference.title || item.reference.raw} · ${item.reason}`);
  }
  return lines.join("\n") || "任务结果已保存，可查看对应成果或下载技术详情。";
}
async function resumeTask(task) {
  if (task.type === "reference_import") {
    const source = papers.value.find(item => item.id === task.input?.paperId);
    if (!source) return ElMessage.warning("原件已归档或不可用。");
    return previewReferences(source);
  }
  const paperIds = selectedPaperIds.value.length
    ? [...selectedPaperIds.value]
    : task.input?.paperIds || [];
  try {
    await ElMessageBox.confirm(
      paperIds.length
        ? `使用已确认的${paperIds.length}篇论文继续该任务，已有成果将保留。`
        : "使用原任务范围继续，已有成果将保留。",
      "补充后继续",
      { confirmButtonText: "确认继续", cancelButtonText: "取消" },
    );
    await perform(async () => {
      const updated = await request(
        `${projectPath()}/tasks/${task.id}/resume`,
        {
          method: "POST",
          body: { confirmed: true, input: { ...task.input, paperIds } },
        },
      );
      knownTasks.set(updated.id, updated.status);
      await refresh();
    });
  } catch {}
}
function unauthorized() {
  endSession(true);
  loginError.value = "登录已失效，请重新登录。";
}
onMounted(() => {
  window.addEventListener("research-unauthorized", unauthorized);
  if (user.value) loadProjects().catch(fail);
  refreshTimer = setInterval(() => {
    if (document.visibilityState !== "visible" || liveQuestionId.value) return;
    if (tab.value === "tasks" && tasks.value.some(t => t.id === selectedRunId.value && managedRun(t))) return;
    refresh();
  }, 3000);
});
onBeforeUnmount(() => {
  recommendationLoader.reset();
  clearInterval(refreshTimer);
  window.removeEventListener("research-unauthorized", unauthorized);
});
</script>
<style scoped>
.pick-footer {
  position: sticky;
  bottom: 0;
  z-index: 2;
  padding: 12px 0;
  background: #fff;
  border-top: 1px solid #cad9d3;
}
.pick-footer p { margin: 0; }
.pick-footer .inline-actions { flex-shrink: 0; flex-wrap: wrap; }
.compact-project{display:none}
@media(max-width:850px){
  .compact-project{display:flex;align-items:center;max-width:50%;min-width:0}
  .compact-project select,.compact-project button{border:1px solid #cad9d3;border-radius:6px;height:34px;min-width:0;background:#fff;color:#265c52}
  .compact-project button{flex:0 0 32px}
  .breadcrumb{min-width:0;overflow-wrap:anywhere;max-height:50px;overflow-y:auto}
  .topbar-status{display:none}
}
.visit-mark{margin-left:10px;font-size:12px;color:#58736c}
.sample-note{background:#edf6f3;border-left:3px solid #0c7563;color:#21564d;padding:14px 16px;margin:10px 0 18px;font-size:14px;line-height:1.6}
.sample-note p{margin:5px 0 10px}.sample-note .inline-actions{flex-wrap:wrap}
.page-issue{font-size:14px;color:#87521b;overflow-wrap:anywhere}
.subscriptions-panel strong,.recommendation-reason { overflow-wrap: anywhere; }
.subscriptions-panel small,.recommendation-reason { font-size: 13px; line-height: 1.6; color: #476753; }
.reader-research,.idea-history {display:flex;gap:8px;flex-wrap:wrap;align-items:center;margin-top:8px}
.idea-history,.graph-leads,.idea-notice {margin:12px 0;padding:13px 16px;border-radius:8px;background:#e8f5f0;color:#275c50;font-size:14px;line-height:1.6}
.idea-history button {cursor:pointer;border:1px solid #c6dad5;background:white;padding:7px;color:#24574f;border-radius:6px}
.artifact-browser.graph-history {min-height:0;display:block;margin-top:12px}
.graph-history .artifact-list {display:flex;flex-wrap:wrap;max-height:120px;overflow:auto;gap:6px}
.graph-history .artifact-list button {width:auto}
.analysis-graph > .idea-notice,.analysis-graph > .scope {order:1}
.workbench-panel {
  width: min(calc(100% - clamp(32px, 7vw, 76px)), 1504px);
  margin: -12px auto 40px;
}
.upload-report,
.selection-list {
  background: #f0f6fa;
  border-radius: 10px;
  padding: 12px 16px;
  line-height: 1.7;
  font-size: 14px;
}
.upload-report header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}
.upload-report ol,
.selection-list ol {
  max-height: 12rem;
  overflow: auto;
  overflow-wrap: anywhere;
  margin: 8px 0 0;
  padding-left: 22px;
}
.selection-list summary {
  cursor: pointer;
}
</style>

<style scoped>
.chart-layout{display:grid;grid-template-columns:minmax(174px,1fr) minmax(260px,1.9fr) minmax(195px,1fr);align-items:start;gap:24px}
.chart-layout>*{min-width:0}
.chart-layout .dataset-upload{margin:14px 0;overflow-wrap:anywhere}
.chart-layout .plot-fields{grid-template-columns:repeat(2,minmax(0,1fr));gap:12px;margin:14px 0}
.chart-layout .plot-fields label{min-width:0;color:#405b50;font-size:13px}
.chart-layout .plot-fields label:nth-child(-n+4){grid-column:1/-1}
.chart-layout .architecture-form{grid-column:1/-1;border:0;border-top:1px solid var(--border);padding:18px 0 0}
.chart-layout .architecture-form :deep(textarea){margin-bottom:12px}
.chart-layout .rule-note,.stale-chart p{color:#50675f;line-height:1.65;font-size:13px;margin:10px 0}
.stale-chart{padding:22px;border-left:3px solid #b77b2f;background:#fff9ef}
@media(max-width:1160px){.chart-layout{grid-template-columns:minmax(185px,1fr) minmax(270px,2fr)}.chart-controls{grid-column:1/-1}.chart-layout .plot-fields{grid-template-columns:repeat(3,minmax(0,1fr))}.chart-layout .plot-fields label:nth-child(-n+4){grid-column:auto}}
@media(max-width:760px){.chart-layout{grid-template-columns:minmax(0,1fr);gap:18px;padding:15px}.chart-layout .plot-fields{grid-template-columns:repeat(2,minmax(0,1fr))}}
</style>

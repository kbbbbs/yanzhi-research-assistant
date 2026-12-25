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
      <div class="project-switcher">
        <span class="small-label">研究项目</span
        ><el-select
          :model-value="projectId"
          :disabled="switching"
          placeholder="选择项目"
          @change="changeProject"
          ><el-option
            v-for="project in projects"
            :key="project.id"
            :label="project.title || project.name"
            :value="project.id" /></el-select
        ><button class="new-project" @click="projectDialog = true">
          ＋ 新建项目
        </button>
      </div>
      <nav class="main-nav" aria-label="科研功能">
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
        <div class="topbar-status">
          <span :class="['connection-dot', { offline: connectionError }]" />{{
            connectionError ? "连接中断" : "工作区已连接"
          }}<el-button size="small" text @click="refresh">刷新</el-button>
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
          >新建项目</el-button
        >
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
            <el-button @click="tab = 'tasks'">查看任务</el-button>
            <el-button @click="tab = 'writing'">继续写作</el-button>
          </div>
        </section>
        <section v-else-if="tab === 'library'" class="page-content">
          <div class="page-heading">
            <div>
              <span class="eyebrow">LITERATURE</span>
              <h1>论文库</h1>
              <p>管理原文、解析内容与论文版本。</p>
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
                value="READY" /><el-option
                label="部分完成"
                value="PARTIAL" /><el-option
                label="仅元数据"
                value="METADATA_ONLY" /><el-option
                label="失败"
                value="FAILED" /></el-select
            ><span class="muted selection-count"
              >已选 {{ selectedPaperIds.length }} 篇 · 隐藏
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
          <details v-if="selectedPaperIds.length" class="selection-list">
            <summary>查看已选</summary>
            <ol>
              <li v-for="id in selectedPaperIds" :key="id">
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
            >
              <el-checkbox
                :model-value="selectedPaperIds.includes(paper.id)"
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
                      ><el-dropdown-item command="delete" divided
                        >删除论文</el-dropdown-item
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
            <p>上传PDF、扫描论文或文本资料，也可以从检索结果导入。</p>
            <el-button :disabled="uploading" @click="uploadInput.click()"
              >选择文件</el-button
            >
          </div>
          <div class="library-footer">
            <p class="muted">
              每批 1–50 份，总计最多 500 MiB。PDF 最多 200 MiB、1000 页，TXT 和
              MD 最多 20 MiB。
            </p>
            <el-button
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
              <h2>
                {{ selectedPaper ? paperTitle(selectedPaper) : "论文阅读" }}
              </h2>
            </div>
            <el-select
              v-model="readingPaperId"
              placeholder="选择论文"
              style="width: 280px"
              @change="changeReadingPaper"
              ><el-option
                v-for="paper in papers"
                :key="paper.id"
                :label="paperTitle(paper)"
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
                {{ entry.title }} · 第 {{ entry.anchor.page || 1 }} 页 ·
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
            :key="`${projectId}-${selectedPaper.id}`"
            :project-id="projectId"
            :paper="selectedPaper"
            :structure="readingStructure"
            :translation="readingTranslation"
            v-model:language="readingLanguage"
            :translation-task="readingTranslationTask"
            :anchor="readingAnchor"
            @translate="translatePaper"
            @passage="usePassage"
          />
          <div v-else class="empty-state">
            <Reading />
            <h3>选择一篇已上传原文的论文</h3>
            <p>只有元数据的文献需要先获取全文。</p>
          </div>
        </section>

        <section v-else-if="tab === 'ask'" class="page-content question-page">
          <el-button
            v-if="readerSource"
            link
            @click="returnPassage(readerSource)"
            >回到选段</el-button
          >
          <div class="page-heading">
            <div>
              <span class="eyebrow">EVIDENCE & COMPARISON</span>
              <h1>问答与对比</h1>
              <p>选择论文范围，每个结论都能回到原文。</p>
            </div>
          </div>
          <div class="question-card">
            <label class="field-label">文献范围</label
            ><el-select
              v-model="selectedPaperIds"
              multiple
              collapse-tags
              collapse-tags-tooltip
              placeholder="选择一篇或多篇论文"
              style="width: 100%"
              ><el-option
                v-for="paper in papers"
                :key="paper.id"
                :label="paperTitle(paper)"
                :value="paper.id" /></el-select
            ><label class="field-label">研究问题</label
            ><el-input
              v-model="question"
              type="textarea"
              :rows="4"
              placeholder="例如，对比所选论文的模型结构、训练设置和实验结果。"
            />
            <div class="form-actions">
              <span class="muted">引用缺失或资料不足时，将明确提示。</span
              ><el-button
                type="primary"
                :disabled="!question.trim() || !selectedPaperIds.length"
                :loading="busy"
                @click="ask"
                >基于所选论文提问</el-button
              >
            </div>
          </div>
          <div v-if="answer" class="answer-card">
            <div class="section-heading">
              <h2>回答</h2>
              <span class="status-pill">{{ answer.status || "已返回" }}</span>
            </div>
            <div
              class="markdown-content"
              v-html="markdown(answer.answer || answer.content || '')"
            />
            <div v-if="answer.comparison?.length" class="table-scroll">
              <table class="data-table">
                <thead>
                  <tr>
                    <th>论文</th>
                    <th>检索状态</th>
                    <th>证据</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="(row, index) in answer.comparison" :key="index">
                    <td>{{ row.title || row.paperId }}</td>
                    <td>
                      {{
                        row.status === "EVIDENCE_FOUND"
                          ? "有相关片段"
                          : row.status === "NO_EVIDENCE"
                            ? "资料不足"
                            : row.status
                      }}
                    </td>
                    <td>
                      <span>{{ row.evidence?.length || 0 }}处来源</span>
                      <details v-if="row.evidence?.length">
                        <summary>查看原文摘录</summary>
                        <button
                          v-for="(source, sourceIndex) in row.evidence.slice(
                            0,
                            4,
                          )"
                          :key="sourceIndex"
                          class="comparison-source"
                          @click="openSource(source)"
                        >
                          第{{ source.page || source.pageNo || "?" }}页 ·
                          {{
                            String(
                              source.quote ||
                                source.text ||
                                source.content ||
                                "",
                            ).slice(0, 400)
                          }}
                        </button>
                      </details>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <p v-if="answer.actualMode" class="muted">
              检索方式 {{ answer.actualMode }}
            </p>
            <div class="source-grid">
              <button
                v-for="(citation, index) in answer.citations ||
                answer.evidence ||
                []"
                :key="index"
                class="source-card"
                @click="openSource(citation)"
              >
                <span
                  >[{{ index + 1 }}]
                  {{
                    citation.title || citation.paperTitle || citation.paperId
                  }}</span
                ><small
                  >第 {{ citation.page || citation.pageNo || "?" }} 页</small
                >
                <p>
                  {{
                    citation.quote ||
                    citation.excerpt ||
                    citation.text ||
                    citation.content
                  }}
                </p>
              </button>
            </div>
          </div>
        </section>

        <section v-else-if="tab === 'discovery'" class="page-content">
          <div class="page-heading">
            <div>
              <div v-if="supplement">
                <el-button type="primary" @click="tab = 'analysis'"
                  >返回本次核验</el-button
                >
                <p>
                  仅在提交检索或导入时执行操作。导入后请返回原范围并手动选择补充版本。
                </p>
              </div>
              <span class="eyebrow">DISCOVERY</span>
              <h1>检索与追踪</h1>
              <p>查找相关论文，持续跟进研究进展。</p>
            </div>
            <el-button @click="subscriptionDialog = true"
              >新增追踪主题</el-button
            >
          </div>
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
                value="semantic" /></el-select
            ><el-button
              type="primary"
              native-type="submit"
              :loading="searching"
              :disabled="!searchQuery.trim()"
              >检索</el-button
            >
          </form>
          <el-alert
            v-for="(failure, index) in searchErrors"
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
                <h2>{{ hasSearched ? "检索结果" : "推荐论文" }}</h2>
                <span class="muted">{{ discoveryPapers.length }} 篇</span>
              </div>
              <article
                v-for="(paper, index) in discoveryPapers"
                :key="paper.id || paper.arxivId || index"
                class="discovery-paper"
              >
                <span class="paper-meta"
                  >{{ paper.year || "" }} ·
                  {{ paper.source || searchSource }}</span
                >
                <h3>{{ paper.title }}</h3>
                <p class="muted">{{ authorsText(paper) }}</p>
                <p class="paper-abstract">
                  {{ paper.abstractText || paper.abstract || paper.summary }}
                </p>
                <p
                  v-if="paper.reason || paper.recommendationReason"
                  class="recommendation-reason"
                >
                  {{ paper.reason || paper.recommendationReason }}
                </p>
                <div class="inline-actions">
                  <el-button
                    size="small"
                    :loading="importing === paperKey(paper)"
                    @click="importPaper(paper)"
                    >获取全文并入库</el-button
                  ><a
                    v-if="safeExternal(paper.url)"
                    :href="safeExternal(paper.url)"
                    target="_blank"
                    rel="noopener noreferrer"
                    class="text-link"
                    >原文 ↗</a
                  ><a
                    v-if="safeExternal(paper.githubUrl)"
                    :href="safeExternal(paper.githubUrl)"
                    target="_blank"
                    rel="noopener noreferrer"
                    class="text-link"
                    >代码仓库 ↗</a
                  ><span class="spacer" /><el-button
                    size="small"
                    text
                    @click="feedback(paper, 1)"
                    ><Star />感兴趣</el-button
                  ><el-button size="small" text @click="feedback(paper, -1)"
                    >减少推荐</el-button
                  >
                </div>
              </article>
              <div v-if="!discoveryPapers.length" class="empty-state compact">
                <Search />
                <h3>{{ hasSearched ? "未返回论文" : "发现新的研究线索" }}</h3>
                <p>
                  {{
                    hasSearched
                      ? "可以调整关键词，或查看上方服务提示。"
                      : "检索后可以获取开放全文，推荐随项目文献和反馈更新。"
                  }}
                </p>
              </div>
            </div>
            <aside class="subscriptions-panel">
              <h3>追踪主题</h3>
              <article
                v-for="subscription in subscriptions"
                :key="subscription.id"
              >
                <strong>{{ subscription.query }}</strong><small>{{
                  subscription.lastSuccessAt
                    ? `最近更新 ${formatTime(subscription.lastSuccessAt)}`
                    : "等待首次更新"
                }}</small
                ><el-button
                  size="small"
                  @click="refreshSubscription(subscription)"
                  >立即更新</el-button
                >
                <p v-if="subscription.error" class="error-message">
                  {{ subscription.error }}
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
                :label="paperTitle(paper)"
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
              ><el-button
                :disabled="!selectedPaperIds.length"
                @click="analysis('review')"
                >生成文献综述</el-button
              >
            </div>
          </div>
          <VerificationScope
            ref="scopeEditor"
            :user-id="user.id"
            v-if="projectId"
            :key="projectId"
            :project-id="projectId"
            :papers="papers"
            :selected-ids="selectedPaperIds"
            :tasks="tasks"
            :initial-run="scopeTaskId"
            :initial-draft="scopeDraftId"
            :initial-compose="scopeCompose"
            :initial-passage="readerSource"
            :initial-items="
              supplement?.run === scopeTaskId ? supplement.items : null
            "
            :guard-transition="guardedTransition"
            :switching="switching"
            @history="openScope({ id: $event })"
            @supplement="findSupplement"
            @back="returnPassage"
            @refresh="refresh"
          />
          <div class="artifact-browser">
            <nav class="artifact-list">
              <button
                v-for="artifact in analysisArtifacts"
                :key="artifact.id"
                :class="{ active: selectedArtifact?.id === artifact.id }"
                @click="selectedArtifact = artifact"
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
                selectedArtifact &&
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
            <div v-else class="empty-state compact">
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
        </section>

        <section v-else-if="tab === 'plots'" class="page-content">
          <div class="page-heading">
            <div>
              <span class="eyebrow">VISUAL COPILOT</span>
              <h1>科研绘图</h1>
              <p>从原始数据生成图表、可复现脚本和图注。</p>
            </div>
          </div>
          <div class="plot-config">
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
                    v-model="chartSpec.title"
                    placeholder="输入标题" /></label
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
              <el-button
                type="primary"
                :disabled="!canCreateChart"
                @click="createChart"
                >生成图表与图注</el-button
              >
            </div>
            <div class="architecture-form">
              <h3>方法架构图</h3>
              <el-input
                v-model="architectureIdea"
                type="textarea"
                :rows="5"
                placeholder="描述模块、数据流和模块之间的关系。"
              /><el-button
                :disabled="!architectureIdea.trim()"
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
                @click="selectedArtifact = artifact"
              >
                <span>{{ artifact.title || artifact.type }}</span><small>{{
                  formatTime(artifact.updatedAt)
                }}</small>
              </button>
              <p v-if="!plotArtifacts.length" class="muted">暂无图表</p>
            </nav>
            <ArtifactView
              ref="artifactEditor"
              v-if="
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
          <section class="model-status-panel">
            <div class="section-heading">
              <h2>模型配置状态</h2>
              <el-button size="small" text @click="loadModels"
                >更新状态</el-button
              >
            </div>
            <div class="model-status-grid">
              <article
                v-for="model in modelStates"
                :key="model.role"
                class="model-status-card"
              >
                <strong>{{ model.label }}</strong><small>{{
                  model.model || "未指定模型"
                }}</small
                ><span
                  :class="[
                    'status-pill',
                    { partial: model.status !== 'CONFIGURED_UNVERIFIED' },
                  ]"
                  >{{ modelStatusLabel(model.status) }}</span
                >
              </article>
            </div>
            <p v-if="modelError" class="error-message">{{ modelError }}</p>
          </section>
          <div class="task-list">
            <article v-for="task in tasks" :key="task.id" class="task-card">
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
              <p v-if="task.error" class="error-message">
                {{
                  typeof task.error === "string"
                    ? task.error
                    : task.error.message || JSON.stringify(task.error)
                }}
              </p>
              <div v-if="task.steps" class="task-steps">
                <span v-for="(step, index) in task.steps" :key="index"
                  >{{ step.name || step.step }} ·
                  {{ formatStatus(step.status) }}</span
                >
              </div>
              <div class="inline-actions">
                <el-button
                  v-if="!isTerminalTask(task)"
                  size="small"
                  @click="taskAction(task, 'cancel')"
                  >取消</el-button
                ><el-button
                  v-if="
                    ['FAILED', 'PARTIAL', 'CANCELLED'].includes(task.status)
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
                  v-else-if="task.status === 'WAITING_INPUT'"
                  size="small"
                  @click="resumeTask(task)"
                  >补充后继续</el-button
                ><el-button
                  v-if="task.result && task.type !== 'verify_scope'"
                  size="small"
                  @click="showResult(task)"
                  >查看结果</el-button
                >
                <details v-if="task.result" class="task-result">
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
            </article>
            <div v-if="!tasks.length" class="empty-state">
              <List />
              <h3>暂无任务</h3>
              <p>上传、分析和生成任务会在此保留进度与结果。</p>
            </div>
          </div>
        </section>
      </template>
    </main>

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
            duplicatePaper.preferredVersionId = '';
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
      ><label class="field-label">arXiv关键词</label
      ><el-input
        v-model="subscriptionQuery"
        placeholder="例如，retrieval augmented generation"
      />
      <p class="muted">每天检查更新，推荐依据项目文献和兴趣反馈排序。</p>
      <template #footer
        ><el-button @click="subscriptionDialog = false">取消</el-button
        ><el-button
          type="primary"
          :disabled="!subscriptionQuery.trim()"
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
  onBeforeUnmount,
  onMounted,
  reactive,
  ref,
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
import {
  actionLimit,
  groupedPapers,
  paperGroups,
  uploadEntries,
  uploadLimit,
} from "./researchHandoff.js";
import VerificationScope from "./VerificationScope.vue";
const DocumentReader = defineAsyncComponent(
  () => import("./DocumentReader.vue"),
);
const ArtifactView = defineAsyncComponent(() => import("./ArtifactView.vue"));
import {
  request,
  setToken,
  getToken,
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
  translationForReading,
  translationLanguage,
} from "./state.js";

const navigation = [
  { id: "library", name: "论文库", icon: Document },
  { id: "reader", name: "阅读与翻译", icon: Reading },
  { id: "ask", name: "问答与对比", icon: Connection },
  { id: "discovery", name: "检索与追踪", icon: Search },
  { id: "analysis", name: "引用与前沿", icon: Connection },
  { id: "writing", name: "学术写作", icon: EditPen },
  { id: "plots", name: "科研绘图", icon: DataLine },
  { id: "tasks", name: "科研任务", icon: List },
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
const modelConfiguration = ref({}),
  modelError = ref("");
const modelStates = computed(() =>
  [
    { role: "generation", label: "回答生成" },
    { role: "planning", label: "任务规划" },
    { role: "embedding", label: "语义检索" },
    { role: "ocr", label: "OCR识别" },
  ].map((item) => ({
    ...item,
    ...(modelConfiguration.value[item.role] || { status: "UNKNOWN" }),
  })),
);
function modelStatusLabel(status) {
  return (
    {
      CONFIGURED_UNVERIFIED: "已配置，待验证",
      MODEL_NOT_CONFIGURED: "未配置",
      MODEL_DISABLED: "已停用",
      MODEL_ENDPOINT_INVALID: "服务地址无效",
      MODEL_BLOCKED: "模型不符合配置策略",
      UNKNOWN: "状态待更新",
    }[status] || status
  );
}
async function loadModels() {
  try {
    modelConfiguration.value = await request("/models");
    modelError.value = "";
  } catch (failure) {
    modelError.value = failure.message;
  }
}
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
const canCreateChart = computed(
  () =>
    !csvPending.value &&
    !chartSubmitting.value &&
    !!dataset.value?.fileRef &&
    (chartSpec.kind === "table" || (!!chartSpec.x && chartY.value.length > 0)),
);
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
const matchingPapers = computed(() =>
  papers.value.filter(
    (item) =>
      (statusFilter.value === "ALL" || item.status === statusFilter.value) &&
      [paperTitle(item), item.filename].some((label) =>
        label?.toLowerCase().includes(paperFilter.value.trim().toLowerCase()),
      ),
  ),
);
const groups = computed(() => paperGroups(matchingPapers.value));
const filteredPapers = computed(() =>
  groupedPapers(matchingPapers.value, expandedGroups.value),
);
const visibleIds = computed(
  () => new Set(filteredPapers.value.map((paper) => paper.id)),
);
const hiddenCount = computed(
  () => selectedPaperIds.value.filter((id) => !visibleIds.value.has(id)).length,
);
function toggleGroup(workId) {
  expandedGroups.value = expandedGroups.value.includes(workId)
    ? expandedGroups.value.filter((id) => id !== workId)
    : [...expandedGroups.value, workId];
}
async function keepVisible() {
  const hidden = new Set(
    selectedPaperIds.value.filter((id) => !visibleIds.value.has(id)),
  );
  const sequence = projectSequence;
  try {
    await ElMessageBox.confirm(
      "从选择中移除 " + hidden.size + " 份隐藏文献？不会删除原件。",
      "仅保留可见项",
      { confirmButtonText: "确认移除", cancelButtonText: "取消" },
    );
    if (sequence === projectSequence)
      selectedPaperIds.value = selectedPaperIds.value.filter(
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
  supplement.value = null;
  readerSource.value = source;
  scopeTaskId.value = "";
  scopeCompose.value = false;
  scopeDraftId.value = "";
  if (action === "verify") tab.value = "analysis";
  else {
    question.value = "请解释这段原文：" + source.quote;
    tab.value = "ask";
  }
}
let readingRequest = 0;
const readingTranslation = computed(() =>
  translationForReading(
    artifacts.value,
    readingPaperId.value,
    readingStructure.value?.parseRevision || selectedPaper.value?.parseRevision,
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
          ["QUEUED", "RUNNING", "FAILED", "CANCELLED"].includes(task.status),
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
const projectPath = () => `/projects/${projectId.value}`;
function markdown(value) {
  return renderMarkdown(value);
}
function safeExternal(url) {
  try {
    const parsed = new URL(url);
    return parsed.protocol === "https:" || parsed.protocol === "http:"
      ? parsed.href
      : "";
  } catch {
    return "";
  }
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
function pageIssueNumbers(paper) {
  if (Array.isArray(paper.failedPages)) return paper.failedPages;
  return (paper.pages || [])
    .filter((item) => item.status === "FAILED" || item.error)
    .map((item) => item.page);
}
function pageIssueCount(paper) {
  return Array.isArray(paper.failedPages)
    ? paper.failedPages.length
    : Number(paper.failedPages || pageIssueNumbers(paper).length);
}
function paperKey(paper) {
  return String(
    paper.arxivId || paper.doi || paper.id || paper.url || paper.title,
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
    (await protectEditor(scopeEditor)) && (await protectEditor(artifactEditor))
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
  scopeTaskId.value = "";
  scopeDraftId.value = "";
  scopeCompose.value = false;
  readerSource.value = null;
  supplement.value = null;
  invalidateRequests();
  ++projectSequence;
  ++readingRequest;
  refreshing = false;
  busy.value = false;
  uploading.value = false;
  searching.value = false;
  connectionError.value = false;
  tab.value = "library";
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
  modelConfiguration.value = {};
  modelError.value = "";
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
  await loadModels();
  if (!user.value || sequence !== projectSequence) return;
  const data = await request("/projects");
  projects.value = normalizeList(data, "projects");
  const resume = takeReturnTarget();
  const target = takeLink() || resume;
  const requested =
    target?.project || sessionStorage.getItem("research-project");
  const member = projects.value.find(
    (item) => String(item.id) === String(requested),
  );
  const id = member?.id || projects.value[0]?.id;
  if (id) await enterProject(id, member ? target : null, false);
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

function changeProject(id) {
  if (id === projectId.value || !projects.value.some((item) => item.id === id))
    return;
  return guardedTransition(() => enterProject(id));
}

async function enterProject(id, target = null, explicit = true) {
  resetProject();
  if (explicit) goHome();
  projectId.value = id;
  sessionStorage.setItem("research-project", id);
  const sequence = projectSequence;
  await refresh();
  if (!target || sequence !== projectSequence) return;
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
    path = projectPath();
  refreshing = true;
  try {
    const results = await Promise.allSettled([
      request(`${path}/papers`),
      request(`${path}/tasks`),
      request(`${path}/artifacts`),
      request(`${path}/subscriptions`),
      request(`${path}/recommendations`),
    ]);
    if (selected !== projectId.value || sequence !== projectSequence) return;
    const keys = [
        "papers",
        "tasks",
        "artifacts",
        "subscriptions",
        "recommendations",
      ],
      targets = [papers, tasks, artifacts, subscriptions, recommendations];
    results.forEach((result, index) => {
      if (result.status === "fulfilled")
        targets[index].value = normalizeList(result.value, keys[index]);
      else if (index < 3) fail(result.reason);
    });
    connectionError.value = results
      .slice(0, 3)
      .some((result) => result.status === "rejected");
    for (const task of tasks.value) {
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
  if (action === "answer" || result.answer) {
    answer.value = result;
    tab.value = "ask";
  } else if (result.id && (result.type || result.content || result.data)) {
    const index = artifacts.value.findIndex((item) => item.id === result.id);
    if (index >= 0) artifacts.value[index] = result;
    else artifacts.value.unshift(result);
    selectedArtifact.value = result;
    const type = String(result.type).toUpperCase();
    if (["GRAPH", "REVIEW", "FUTURE", "FUTURE_WORK"].includes(type))
      tab.value = "analysis";
    else if (["WRITING", "WRITE"].includes(type)) tab.value = "writing";
    else if (["CHART", "ARCHITECTURE"].includes(type)) tab.value = "plots";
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
    supplement.value = { run, items: JSON.parse(JSON.stringify(items)) };
    scopeTaskId.value = run;
    scopeDraftId.value = "";
    scopeCompose.value = false;
    readerSource.value = null;
    selectedPaperIds.value = [...ids];
    tab.value = "discovery";
  });
}
function openScope(task) {
  supplement.value = null;
  selectedArtifact.value = null;
  readerSource.value = null;
  scopeDraftId.value = "";
  scopeCompose.value = false;
  scopeTaskId.value = task.id;
  tab.value = "analysis";
}
function showResult(task) {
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
  selectedPaperIds.value = selectedPaperIds.value.includes(id)
    ? selectedPaperIds.value.filter((item) => item !== id)
    : [...selectedPaperIds.value, id];
}
async function openPaper(paper, anchor = null) {
  readingStructure.value = null;
  readingPaperId.value = paper.id;
  readingAnchor.value = anchor;
  tab.value = "reader";
  await selectReadingPaper();
}
async function changeReadingPaper() {
  readingAnchor.value = null;
  readingStructure.value = null;
  await selectReadingPaper();
}
async function selectReadingPaper() {
  const selected = readingPaperId.value;
  const sequence = ++readingRequest;
  const revision = Number(readingAnchor.value?.parseRevision);
  const historical =
    readingAnchor.value &&
    (!readingAnchor.value.paperId ||
      readingAnchor.value.paperId === selected) &&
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
async function paperCommand(command, paper) {
  if (command === "parse") await submitTask(`/papers/${paper.id}/parse`, {});
  else if (command === "download")
    await perform(() =>
      download(
        `${projectPath()}/papers/${paper.id}/file`,
        paper.filename || `${paperTitle(paper)}.pdf`,
      ),
    );
  else if (command === "references") {
    try {
      await ElMessageBox.confirm(
        `从“${paperTitle(paper)}”的参考文献中匹配并获取最多5篇可访问全文，随后自动解析入库。`,
        "导入参考文献全文",
        { confirmButtonText: "确认导入", cancelButtonText: "取消" },
      );
      const task = await submitTask("/import-references", {
        paperId: paper.id,
        maxPapers: 5,
        confirmed: true,
      });
      if (task) tab.value = "tasks";
    } catch {}
  } else if (command === "delete") {
    try {
      await ElMessageBox.confirm(
        `删除“${paperTitle(paper)}”及其项目关联？`,
        "删除论文",
        {
          type: "warning",
          confirmButtonText: "删除",
          cancelButtonText: "取消",
        },
      );
      await perform(async () => {
        await request(`${projectPath()}/papers/${paper.id}`, {
          method: "DELETE",
        });
        selectedPaperIds.value = selectedPaperIds.value.filter(
          (id) => id !== paper.id,
        );
        await refresh();
      });
    } catch {}
  }
}
function versionLabel(paper) {
  return [paperTitle(paper), paper.sourceVersion, paper.metadata?.doi, paper.id]
    .filter(Boolean)
    .join(" · ");
}
function versionScore(value) {
  return Number.isFinite(value) ? value.toFixed(3) : "未计算";
}
function openDuplicate(paper) {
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
  const readRevision = Number(
    readingStructure.value?.parseRevision || selectedPaper.value?.parseRevision,
  );
  const currentRevision = Number(selectedPaper.value?.parseRevision);
  if (readRevision && currentRevision && readRevision !== currentRevision) {
    fail(new Error("当前为历史原文。请从论文库打开最新版本后提交全文翻译。"));
    return;
  }
  if (selectedPaper.value)
    await submitTask(
      `/papers/${selectedPaper.value.id}/translate`,
      { targetLanguage },
      "translation",
    );
}
async function ask() {
  if (!acceptsCount("ask")) return;
  await submitTask(
    "/ask",
    { paperIds: selectedPaperIds.value, question: question.value.trim() },
    "answer",
  );
}
async function analysis(type) {
  if (["compare", "graph", "review"].includes(type) && !acceptsCount(type))
    return;
  await submitTask(
    `/analysis/${type}`,
    {
      paperIds: selectedPaperIds.value,
      topic: topic.value,
      idea: type === "architecture" ? architectureIdea.value : idea.value,
    },
    type,
  );
}
async function search() {
  const sequence = projectSequence;
  searching.value = true;
  searchErrors.value = [];
  hasSearched.value = true;
  try {
    const data = await request(
      `${projectPath()}/search?q=${encodeURIComponent(searchQuery.value.trim())}&source=${encodeURIComponent(searchSource.value)}`,
    );
    searchResults.value = normalizeList(data, "papers");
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
  importing.value = paperKey(paper);
  await submitTask("/import", {
    title: paper.title,
    pdfUrl: paper.pdfUrl || paper.pdf_url,
    url: paper.url,
    arxivId: paper.arxivId,
    doi: paper.doi,
  });
  importing.value = "";
}
async function feedback(paper, value) {
  await perform(async () => {
    await request(`${projectPath()}/feedback`, {
      method: "POST",
      body: { paperKey: paperKey(paper), value },
    });
    ElMessage.success(value === 1 ? "已记录兴趣" : "已减少此类推荐");
    await refresh();
  });
}
async function createSubscription() {
  await perform(async () => {
    await request(`${projectPath()}/subscriptions`, {
      method: "POST",
      body: { query: subscriptionQuery.value.trim(), enabled: true },
    });
    subscriptionDialog.value = false;
    subscriptionQuery.value = "";
    await refresh();
  });
}
async function refreshSubscription(subscription) {
  await submitTask(`/subscriptions/${subscription.id}/refresh`, {});
}
function artifactSaved(saved) {
  const index = artifacts.value.findIndex((item) => item.id === saved.id);
  if (index >= 0) artifacts.value[index] = saved;
  if (selectedArtifact.value?.id === saved.id) selectedArtifact.value = saved;
}
function parseCsvHeader(text) {
  let quoted = false,
    value = "",
    row = [];
  for (let index = 0; index < text.length; index++) {
    const char = text[index];
    if (char === '"') {
      if (quoted && text[index + 1] === '"') {
        value += '"';
        index++;
      } else quoted = !quoted;
    } else if (char === "," && !quoted) {
      row.push(value.trim());
      value = "";
    } else if ((char === "\n" || char === "\r") && !quoted) break;
    else value += char;
  }
  row.push(value.trim());
  return row.map((item, index) => item || `Column ${index + 1}`);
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
  csvColumns.value = [];
  chartSpec.x = "";
  chartY.value = [];
  csvPending.value = file.name;
  globalError.value = "";
  try {
    if (file.size > 20 * 1024 * 1024) throw new Error("CSV文件最多20 MiB");
    const text = await file.slice(0, 100000).text();
    if (!current()) return;
    const columns = parseCsvHeader(text.replace(/^\uFEFF/, ""));
    if (new Set(columns).size !== columns.length)
      throw new Error("CSV包含重复列名，请先区分列名。");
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
    csvColumns.value = columns;
    chartSpec.x = columns[0] || "";
    chartY.value = columns.length > 1 ? [columns[1]] : [];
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
      await submitTask(
        "/charts",
        { csvFileRef: dataset.value.fileRef, spec },
        "chart",
      );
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
  return lines.join("\n") || "任务结果已保存，可查看对应成果或下载技术详情。";
}
async function resumeTask(task) {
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
    if (document.visibilityState === "visible") refresh();
  }, 3000);
});
onBeforeUnmount(() => {
  clearInterval(refreshTimer);
  window.removeEventListener("research-unauthorized", unauthorized);
});
</script>
<style scoped>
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

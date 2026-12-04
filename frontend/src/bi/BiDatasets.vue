<script setup>
import { computed, inject, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import RefreshIcon from '../RefreshIcon.vue'
import { biDatasetApi } from './bi-dataset-api.js'
import BiDatasetEditor from './BiDatasetEditor.vue'
import BiFieldManager from './BiFieldManager.vue'
import BiJoinCanvas from './BiJoinCanvas.vue'

const can = inject('canPermission', () => false)

const treeRef = ref(null)
const treeRows = ref([])
const treeSearch = ref('')
const treeLoading = ref(false)
const currentNodeKey = ref(null)
const selectedFolderId = ref(null)

const sources = ref([])
const selectedDataset = ref(null)
const detailLoading = ref(false)
const syncingFields = ref(false)
const pageError = ref('')

const activeTab = ref('preview')
const previewLoading = ref(false)
const previewError = ref('')
const previewResult = ref(null)
const previewLimit = ref(100)
const previewParamValues = ref({})
const previewSearch = ref('')
const previewQuery = ref('')
const previewPage = ref(1)
const previewPageSize = ref(20)

const editing = ref(false)
const editingDatasetId = ref(null)
const editingParentId = ref(null)

const folderMenu = ref(null)

const treeData = computed(() => {
  const byParent = new Map()
  for (const row of treeRows.value || []) {
    const pid = row.parentId ?? null
    if (!byParent.has(pid)) byParent.set(pid, [])
    byParent.get(pid).push(row)
  }
  const build = parentId => {
    const list = byParent.get(parentId) || []
    return list
      .slice()
      .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0) || a.id - b.id)
      .map(item => ({
        ...item,
        children: item.nodeType === 'FOLDER' ? build(item.id) : [],
      }))
  }
  return build(null)
})

function firstDatasetNode(nodes) {
  for (const node of nodes) {
    if (node.nodeType === 'DATASET' && node.datasetId) return node
    const child = firstDatasetNode(node.children || [])
    if (child) return child
  }
  return null
}

const folderOptions = computed(() => {
  const byParent = new Map()
  for (const row of treeRows.value || []) {
    if (row.nodeType !== 'FOLDER') continue
    const pid = row.parentId ?? null
    if (!byParent.has(pid)) byParent.set(pid, [])
    byParent.get(pid).push(row)
  }
  const result = []
  const walk = (parentId, depth) => {
    const list = (byParent.get(parentId) || [])
      .slice()
      .sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0) || a.id - b.id)
    for (const item of list) {
      result.push({
        id: item.id,
        label: `${'　'.repeat(depth)}${item.name}`,
      })
      walk(item.id, depth + 1)
    }
  }
  walk(null, 0)
  return result
})

const filteredPreviewRows = computed(() => {
  const rows = previewResult.value?.rows || []
  const needle = previewQuery.value.trim().toLowerCase()
  if (!needle) return rows
  return rows.filter(row =>
    Object.values(row || {}).some(val =>
      val != null && String(val).toLowerCase().includes(needle)
    )
  )
})

const pagedPreviewRows = computed(() => {
  const start = (previewPage.value - 1) * previewPageSize.value
  return filteredPreviewRows.value.slice(start, start + previewPageSize.value)
})

watch([() => filteredPreviewRows.value.length, previewPageSize], () => {
  const maxPage = Math.max(1, Math.ceil(filteredPreviewRows.value.length / previewPageSize.value))
  if (previewPage.value > maxPage) previewPage.value = maxPage
})

watch([treeSearch, treeRows, treeRef], async () => {
  await nextTick()
  treeRef.value?.filter(treeSearch.value.trim())
})

function filterTreeNode(value, data) {
  if (!value) return true
  return String(data?.name || '').toLowerCase().includes(value.toLowerCase())
}

function formatTime(value) {
  return value ? String(value).replace('T', ' ').slice(0, 19) : '—'
}

function formatCell(val) {
  if (val === null || val === undefined) return 'NULL'
  if (typeof val === 'object') return JSON.stringify(val)
  return String(val)
}

function applyPreviewQuery() {
  previewQuery.value = previewSearch.value.trim()
  previewPage.value = 1
}

function initParamDefaults(detail) {
  const values = {}
  for (const p of detail?.sqlParams || []) {
    if (p?.name) values[p.name] = p.defaultValue ?? ''
  }
  previewParamValues.value = values
}

async function loadSources() {
  if (!can('bi.dataset.read')) return
  try {
    const rows = await biDatasetApi.sources()
    sources.value = Array.isArray(rows) ? rows : []
  } catch {
    /* Non-fatal for tree browsing; editor handles source errors directly. */
  }
}

async function loadTree() {
  if (!can('bi.dataset.read')) return
  treeLoading.value = true
  pageError.value = ''
  try {
    const rows = await biDatasetApi.tree()
    treeRows.value = Array.isArray(rows) ? rows : []
    const selectedNode = treeRows.value.find(row =>
      row.nodeType === 'DATASET' && row.datasetId === selectedDataset.value?.id
    )
    if (!selectedNode) {
      const firstDataset = firstDatasetNode(treeData.value)
      if (firstDataset) {
        currentNodeKey.value = firstDataset.id
        selectedFolderId.value = firstDataset.parentId ?? null
        void selectDatasetById(firstDataset.datasetId)
      } else {
        currentNodeKey.value = null
        void selectDatasetById(null)
      }
    }
  } catch (err) {
    pageError.value = err?.message || '读取数据集目录树失败'
  } finally {
    treeLoading.value = false
  }
}

let detailSeq = 0
let previewSeq = 0

async function selectDatasetById(datasetId, { autoPreview = true } = {}) {
  const seq = ++detailSeq
  previewSeq += 1
  previewLoading.value = false
  if (!datasetId) {
    detailLoading.value = false
    selectedDataset.value = null
    return
  }
  detailLoading.value = true
  pageError.value = ''
  previewError.value = ''
  previewResult.value = null
  previewSearch.value = ''
  previewQuery.value = ''
  previewPage.value = 1
  try {
    const detail = await biDatasetApi.get(datasetId)
    if (seq !== detailSeq) return
    selectedDataset.value = detail
    currentNodeKey.value = detail?.groupId ?? null
    selectedFolderId.value = detail?.parentId ?? null
    initParamDefaults(detail)
    await nextTick()
    if (seq !== detailSeq) return
    if (currentNodeKey.value != null) {
      treeRef.value?.setCurrentKey(currentNodeKey.value)
    }
    if (autoPreview && can('bi.dataset.preview')) {
      void runPreview()
    }
  } catch (err) {
    if (seq !== detailSeq) return
    pageError.value = err?.message || '读取数据集详情失败'
  } finally {
    if (seq === detailSeq) {
      detailLoading.value = false
    }
  }
}

async function runPreview() {
  const ds = selectedDataset.value
  if (!ds || !can('bi.dataset.preview')) return
  const seq = ++previewSeq
  previewError.value = ''
  previewLoading.value = true
  try {
    const res = await biDatasetApi.preview({
      union: ds.union,
      sqlParams: ds.sqlParams || [],
      fields: ds.fields || [],
      paramValues: previewParamValues.value,
      limit: previewLimit.value,
    })
    if (seq !== previewSeq) return
    previewResult.value = res || { columns: [], rows: [], totalElapsedMs: 0, executedMode: ds.mode }
    previewPage.value = 1
  } catch (err) {
    if (seq !== previewSeq) return
    previewError.value = err?.message || '预览数据集失败'
  } finally {
    if (seq === previewSeq) {
      previewLoading.value = false
    }
  }
}

function handleTreeNodeClick(node) {
  closeFolderMenu()
  currentNodeKey.value = node.id
  if (node.nodeType === 'FOLDER') {
    selectedFolderId.value = node.id
    return
  }
  if (node.nodeType === 'DATASET' && node.datasetId) {
    selectedFolderId.value = node.parentId ?? null
    void selectDatasetById(node.datasetId)
  }
}

function closeFolderMenu() {
  folderMenu.value = null
}

function openFolderMenu(event, node) {
  event.preventDefault()
  event.stopPropagation()
  if (node.nodeType !== 'FOLDER') return
  const allowed = can('bi.dataset.create') || can('bi.dataset.update') || can('bi.dataset.delete')
  if (!allowed) return
  currentNodeKey.value = node.id
  selectedFolderId.value = node.id

  const menuWidth = 136
  const menuHeight = 148
  const fromPointer = event.type === 'contextmenu' && (event.clientX || event.clientY)
  const rect = event.currentTarget?.getBoundingClientRect?.()
  const requestedX = fromPointer ? event.clientX : Math.max(8, (rect?.right ?? 200) - menuWidth)
  const requestedY = fromPointer ? event.clientY : (rect?.bottom ?? 40) + 4
  folderMenu.value = {
    x: Math.max(8, Math.min(requestedX, window.innerWidth - menuWidth - 8)),
    y: Math.max(8, Math.min(requestedY, window.innerHeight - menuHeight - 8)),
    node,
  }
}

function runFolderMenuAction(action) {
  const node = folderMenu.value?.node
  closeFolderMenu()
  if (!node) return
  if (action === 'create-child') {
    void createFolder(node.id)
  } else if (action === 'create-dataset') {
    openCreateDataset(node.id)
  } else if (action === 'rename') {
    void renameFolder(node)
  } else if (action === 'delete') {
    void deleteFolder(node)
  }
}

async function createFolder(parentId = null) {
  pageError.value = ''
  try {
    const { value } = await ElMessageBox.prompt('请输入目录名称', parentId ? '新增子目录' : '新增目录', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      inputPattern: /\S+/,
      inputErrorMessage: '目录名称不能为空',
    })
    await biDatasetApi.createFolder({ parentId, name: value.trim() })
    ElMessage.success('目录已创建')
    await loadTree()
  } catch (err) {
    if (err !== 'cancel' && err !== 'close' && err?.message !== 'cancel') {
      pageError.value = err?.message || '创建目录失败'
    }
  }
}

async function renameFolder(node) {
  pageError.value = ''
  try {
    const { value } = await ElMessageBox.prompt('请输入新的目录名称', '重命名目录', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      inputValue: node.name,
      inputPattern: /\S+/,
      inputErrorMessage: '目录名称不能为空',
    })
    await biDatasetApi.updateFolder(node.id, {
      parentId: node.parentId ?? null,
      name: value.trim(),
    })
    ElMessage.success('目录已重命名')
    await loadTree()
  } catch (err) {
    if (err !== 'cancel' && err !== 'close' && err?.message !== 'cancel') {
      pageError.value = err?.message || '重命名目录失败'
    }
  }
}

async function deleteFolder(node) {
  pageError.value = ''
  try {
    await ElMessageBox.confirm(
      `确定删除目录「${node.name}」？仅空目录可删除，若包含子目录或数据集请先移除。`,
      `删除目录「${node.name}」`,
      {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      }
    )
  } catch {
    return
  }

  try {
    await biDatasetApi.deleteFolder(node.id)
    if (selectedFolderId.value === node.id) selectedFolderId.value = null
    if (currentNodeKey.value === node.id) currentNodeKey.value = null
    ElMessage.success(`已删除目录「${node.name}」`)
    await loadTree()
  } catch (err) {
    pageError.value = err?.message || '删除目录失败'
  }
}

function openCreateDataset(parentId = selectedFolderId.value) {
  editingDatasetId.value = null
  editingParentId.value = parentId ?? null
  editing.value = true
}

function openEditDataset() {
  if (!selectedDataset.value) return
  editingDatasetId.value = selectedDataset.value.id
  editingParentId.value = selectedDataset.value.parentId ?? null
  editing.value = true
}

async function handleSyncFields() {
  const ds = selectedDataset.value
  if (!ds || syncingFields.value) return
  syncingFields.value = true
  pageError.value = ''
  try {
    const res = await biDatasetApi.syncFields(ds.id)
    const added = res?.added ?? 0
    ElMessage.success(added > 0 ? `已同步新增 ${added} 个字段` : '字段已是最新，无新增列')
    await selectDatasetById(ds.id, { autoPreview: false })
  } catch (err) {
    pageError.value = err?.message || '同步字段失败'
  } finally {
    syncingFields.value = false
  }
}

async function handleDeleteDataset() {
  const ds = selectedDataset.value
  if (!ds) return
  try {
    await ElMessageBox.confirm(
      `确定删除数据集「${ds.name}」？删除后字段配置与关联关系将一并清除且无法恢复。`,
      `删除数据集「${ds.name}」`,
      {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      }
    )
  } catch {
    return
  }

  pageError.value = ''
  try {
    await biDatasetApi.remove(ds.id)
    ElMessage.success(`已删除数据集「${ds.name}」`)
    selectedDataset.value = null
    previewResult.value = null
    currentNodeKey.value = null
    await loadTree()
  } catch (err) {
    pageError.value = err?.message || '删除数据集失败'
  }
}

function onEditorBack() {
  editing.value = false
  editingDatasetId.value = null
}

async function onEditorSaved({ id }) {
  editing.value = false
  editingDatasetId.value = null
  await loadTree()
  if (id) {
    await selectDatasetById(id)
  }
}

function handleOutsidePointerdown(event) {
  if (event.target instanceof Element && event.target.closest('.bi-folder-menu, .folder-menu-trigger')) {
    return
  }
  closeFolderMenu()
}

function handleEscapeKey(event) {
  if (event.key === 'Escape') closeFolderMenu()
}

onMounted(async () => {
  await Promise.all([loadTree(), loadSources()])
  window.addEventListener('pointerdown', handleOutsidePointerdown)
  window.addEventListener('keydown', handleEscapeKey)
  window.addEventListener('resize', closeFolderMenu)
  window.addEventListener('scroll', closeFolderMenu, true)
})

onBeforeUnmount(() => {
  window.removeEventListener('pointerdown', handleOutsidePointerdown)
  window.removeEventListener('keydown', handleEscapeKey)
  window.removeEventListener('resize', closeFolderMenu)
  window.removeEventListener('scroll', closeFolderMenu, true)
})
</script>

<template>
  <section class="bi-datasets-page">
    <BiDatasetEditor
      v-if="editing"
      :dataset-id="editingDatasetId"
      :parent-id="editingParentId"
      :folders="folderOptions"
      @back="onEditorBack"
      @saved="onEditorSaved"
    />

    <template v-else>
      <el-alert
        v-if="pageError"
        :title="pageError"
        type="error"
        show-icon
        closable
        class="page-alert"
        @close="pageError = ''"
      />

      <div class="bi-datasets-layout">
        <aside class="bi-tree-panel catalog-panel" v-loading="treeLoading">
          <div class="catalog-header">
            <div>
              <div class="catalog-title">数据集目录</div>
              <div class="catalog-subtitle">按目录浏览数据集</div>
            </div>
            <div class="tree-header-actions">
              <el-button
                v-if="can('bi.dataset.create')"
                size="small"
                @click="createFolder(null)"
              >
                + 目录
              </el-button>
            </div>
          </div>

          <div class="catalog-search">
            <el-input
              v-model="treeSearch"
              placeholder="搜索目录或数据集"
              aria-label="搜索目录或数据集"
              clearable
            >
              <template #prefix>
                <svg class="catalog-search-icon" viewBox="0 0 16 16" aria-hidden="true">
                  <circle cx="7" cy="7" r="4.5" />
                  <path d="m10.5 10.5 3 3" />
                </svg>
              </template>
            </el-input>
          </div>

          <div class="tree-scroll">
            <el-tree
              ref="treeRef"
              :data="treeData"
              node-key="id"
              :current-node-key="currentNodeKey"
              :props="{ label: 'name', children: 'children' }"
              :filter-node-method="filterTreeNode"
              highlight-current
              default-expand-all
              empty-text="暂无数据集目录"
              @node-click="handleTreeNodeClick"
              @node-contextmenu="openFolderMenu"
            >
              <template #default="{ data }">
                <span class="tree-node-row">
                  <svg
                    v-if="data.nodeType === 'FOLDER'"
                    class="node-icon is-folder"
                    viewBox="0 0 16 14"
                    aria-hidden="true"
                  >
                    <path d="M1 2.5c0-.8.7-1.5 1.5-1.5h3l1.6 1.7h6.4c.8 0 1.5.7 1.5 1.5v7.1c0 .9-.7 1.6-1.6 1.6H2.6c-.9 0-1.6-.7-1.6-1.6Z" />
                  </svg>
                  <svg
                    v-else
                    class="node-icon is-dataset"
                    viewBox="0 0 16 16"
                    aria-hidden="true"
                  >
                    <rect x="2" y="2" width="12" height="12" rx="2" />
                    <path d="M2 6h12M6 6v8" />
                  </svg>

                  <span class="tree-node-label" :title="data.name">{{ data.name }}</span>

                  <el-tag
                    v-if="data.nodeType === 'DATASET'"
                    size="small"
                    :type="data.mode === 'FEDERATED' ? 'warning' : 'info'"
                    effect="plain"
                    class="tree-mode-tag"
                  >
                    {{ data.mode === 'FEDERATED' ? '联邦' : '单源' }}
                  </el-tag>

                  <button
                    v-if="data.nodeType === 'FOLDER' && (can('bi.dataset.create') || can('bi.dataset.update') || can('bi.dataset.delete'))"
                    type="button"
                    class="folder-menu-trigger"
                    :aria-label="`${data.name}目录操作`"
                    @pointerdown.stop
                    @click.stop="openFolderMenu($event, data)"
                  >
                    ⋯
                  </button>
                </span>
              </template>
            </el-tree>
          </div>
        </aside>

        <main class="bi-main-panel" v-loading="detailLoading">
          <div v-if="!selectedDataset" class="empty-panel">
            <div class="toolbar list-query-toolbar">
              <div class="list-query-controls">
                <span class="empty-heading">BI 数据集工作台</span>
              </div>
              <div class="list-query-actions">
                <el-button
                  v-if="can('bi.dataset.create')"
                  type="primary"
                  @click="openCreateDataset()"
                >
                  新增
                </el-button>
                <el-button
                  class="refresh-button"
                  title="刷新"
                  aria-label="刷新"
                  @click="loadTree"
                >
                  <RefreshIcon />
                </el-button>
              </div>
            </div>

            <div class="empty-state">
              <div class="empty-title">暂无选中的数据集</div>
              <p class="empty-desc">
                请从左侧目录树选择一个数据集查看预览与字段，或点击右上角「新增」创建数据集。
              </p>
            </div>
          </div>

          <template v-else>
            <div class="dataset-summary-card">
              <div class="summary-main">
                <div class="summary-title-row">
                  <h2 class="dataset-title">{{ selectedDataset.name }}</h2>
                  <el-tag
                    :type="selectedDataset.mode === 'FEDERATED' ? 'warning' : 'success'"
                    effect="light"
                  >
                    {{ selectedDataset.mode === 'FEDERATED' ? '跨源联邦' : '单源直连' }}
                  </el-tag>
                  <span class="summary-time">更新于 {{ formatTime(selectedDataset.updatedAt) }}</span>
                </div>
                <p v-if="selectedDataset.description" class="dataset-desc">
                  {{ selectedDataset.description }}
                </p>
              </div>

              <div class="summary-actions">
                <el-button
                  v-if="can('bi.dataset.create')"
                  type="primary"
                  @click="openCreateDataset()"
                >
                  新增
                </el-button>
                <el-button
                  v-if="can('bi.dataset.update')"
                  :loading="syncingFields"
                  @click="handleSyncFields"
                >
                  同步字段
                </el-button>
                <el-button
                  v-if="can('bi.dataset.update')"
                  type="primary"
                  plain
                  @click="openEditDataset"
                >
                  编辑
                </el-button>
                <el-button
                  v-if="can('bi.dataset.delete')"
                  type="danger"
                  plain
                  @click="handleDeleteDataset"
                >
                  删除
                </el-button>
              </div>
            </div>

            <div class="detail-tabs-card">
              <el-tabs v-model="activeTab" class="detail-tabs">
                <el-tab-pane label="数据预览" name="preview">
                  <div class="preview-tab-body">
                    <div v-if="selectedDataset.sqlParams?.length" class="param-inputs-bar">
                      <span class="param-bar-title">SQL 参数：</span>
                      <div
                        v-for="p in selectedDataset.sqlParams"
                        :key="p.name"
                        class="param-input-item"
                      >
                        <label>{{ p.name }}</label>
                        <el-input
                          v-model="previewParamValues[p.name]"
                          size="small"
                          :placeholder="p.description || p.defaultValue || '输入参数值'"
                        />
                      </div>
                    </div>

                    <div class="toolbar list-query-toolbar">
                      <div class="list-query-controls">
                        <el-input
                          v-model="previewSearch"
                          placeholder="搜索预览结果"
                          clearable
                          @keyup.enter="applyPreviewQuery"
                          @clear="applyPreviewQuery"
                        />
                        <el-button type="primary" @click="applyPreviewQuery">查询</el-button>
                      </div>
                      <div class="list-query-actions">
                        <span v-if="previewResult" class="preview-meta">
                          {{ previewResult.executedMode === 'FEDERATED' ? '跨源联邦' : '单源直连' }} · {{ previewResult.totalElapsedMs }} ms
                        </span>
                        <el-select v-model="previewLimit" style="width: 110px">
                          <el-option :value="100" label="100 条" />
                          <el-option :value="200" label="200 条" />
                          <el-option :value="500" label="500 条" />
                          <el-option :value="1000" label="1000 条" />
                        </el-select>
                        <el-button
                          v-if="can('bi.dataset.preview')"
                          type="primary"
                          :loading="previewLoading"
                          @click="runPreview"
                        >
                          刷新
                        </el-button>
                      </div>
                    </div>

                    <el-alert
                      v-if="previewError"
                      :title="previewError"
                      type="error"
                      show-icon
                      closable
                      class="preview-alert"
                      @close="previewError = ''"
                    />

                    <div class="table-fill" v-loading="previewLoading">
                      <el-table
                        v-if="previewResult && previewResult.columns?.length"
                        :data="pagedPreviewRows"
                        height="100%"
                        border
                        empty-text="查询无数据"
                      >
                        <el-table-column
                          v-for="(col, idx) in previewResult.columns"
                          :key="`${col.displayName}_${idx}`"
                          :label="col.displayName"
                          min-width="140"
                          show-overflow-tooltip
                        >
                          <template #default="{ row }">
                            {{ formatCell(row[col.displayName]) }}
                          </template>
                        </el-table-column>
                      </el-table>
                      <div v-else class="preview-placeholder">
                        {{ can('bi.dataset.preview') ? '点击右上角「刷新」加载数据预览' : '当前账号无数据预览权限' }}
                      </div>
                    </div>

                    <div class="panel-footer-pagination">
                      <el-pagination
                        v-model:current-page="previewPage"
                        v-model:page-size="previewPageSize"
                        :total="filteredPreviewRows.length"
                        :page-sizes="[20, 50, 100]"
                        layout="total, sizes, prev, pager, next"
                      />
                    </div>
                  </div>
                </el-tab-pane>

                <el-tab-pane label="字段列表" name="fields">
                  <div class="tab-scroll-body">
                    <BiFieldManager :fields="selectedDataset.fields" :readonly="true" />
                  </div>
                </el-tab-pane>

                <el-tab-pane label="关联结构" name="lineage">
                  <div class="tab-scroll-body">
                    <BiJoinCanvas
                      :union="selectedDataset.union"
                      :fields="selectedDataset.fields"
                      :sources="sources"
                      :readonly="true"
                    />
                  </div>
                </el-tab-pane>
              </el-tabs>
            </div>
          </template>
        </main>
      </div>

      <Teleport to="body">
        <div
          v-if="folderMenu"
          class="bi-folder-menu"
          role="menu"
          aria-label="数据集目录操作"
          :style="{ left: `${folderMenu.x}px`, top: `${folderMenu.y}px` }"
          @pointerdown.stop
        >
          <button
            v-if="can('bi.dataset.create')"
            type="button"
            role="menuitem"
            class="bi-folder-menu-item"
            @click="runFolderMenuAction('create-dataset')"
          >
            新增数据集
          </button>
          <button
            v-if="can('bi.dataset.create')"
            type="button"
            role="menuitem"
            class="bi-folder-menu-item"
            @click="runFolderMenuAction('create-child')"
          >
            新增子目录
          </button>
          <button
            v-if="can('bi.dataset.update')"
            type="button"
            role="menuitem"
            class="bi-folder-menu-item"
            @click="runFolderMenuAction('rename')"
          >
            重命名
          </button>
          <button
            v-if="can('bi.dataset.delete')"
            type="button"
            role="menuitem"
            class="bi-folder-menu-item is-danger"
            @click="runFolderMenuAction('delete')"
          >
            删除
          </button>
        </div>
      </Teleport>
    </template>
  </section>
</template>

<style scoped>
.bi-datasets-page {
  height: 100%;
  display: flex;
  flex-direction: column;
  min-height: 0;
  gap: 10px;
}

.page-alert {
  flex: 0 0 auto;
}

.bi-datasets-layout {
  display: flex;
  gap: 14px;
  flex: 1;
  min-height: 0;
}

.bi-tree-panel {
  flex: 0 0 260px;
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.tree-header-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.tree-scroll {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 10px 8px;
}

.tree-node-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 1;
  min-width: 0;
  padding-right: 4px;
}

.node-icon {
  width: 15px;
  height: 15px;
  flex: none;
}

.node-icon.is-folder {
  color: #c3c9d1;
  fill: currentColor;
}

.tree-scroll :deep(.el-tree-node.is-current > .el-tree-node__content) .node-icon.is-folder {
  color: #4282c1;
}

.node-icon.is-dataset {
  fill: none;
  stroke: #4c86c6;
  stroke-width: 1.4;
}

.tree-node-label {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tree-mode-tag {
  flex-shrink: 0;
}

.folder-menu-trigger {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  flex: none;
  margin-left: auto;
  padding: 0;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: #61758e;
  font-size: 18px;
  line-height: 1;
  opacity: 0;
  cursor: pointer;
}

.tree-scroll :deep(.el-tree-node__content:hover) .folder-menu-trigger,
.tree-scroll :deep(.el-tree-node__content:focus-within) .folder-menu-trigger {
  opacity: 1;
}

.folder-menu-trigger:hover {
  background: #eaf1fa;
  color: #2e6eae;
}

.bi-main-panel {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.empty-panel {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: 14px;
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 5px;
}

.empty-heading {
  font-size: 15px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.empty-state {
  flex: 1;
  min-height: 200px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  padding: 24px;
  border: 1px dashed var(--el-border-color);
  border-radius: 5px;
  background: #fafcff;
}

.empty-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin-bottom: 8px;
}

.empty-desc {
  margin: 0;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.dataset-summary-card {
  flex: 0 0 auto;
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
  padding: 12px 16px;
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 5px;
}

.summary-main {
  flex: 1;
  min-width: 0;
}

.summary-title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.dataset-title {
  margin: 0;
  font-size: 17px;
  font-weight: 650;
  color: var(--el-text-color-primary);
}

.summary-time {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.dataset-desc {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.summary-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  flex-shrink: 0;
}

.detail-tabs-card {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: 8px 14px 12px;
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 5px;
}

.detail-tabs {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.bi-datasets-page :deep(.el-tabs__content) {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.bi-datasets-page .detail-tabs :deep(.el-tabs__content > .el-tab-pane) {
  height: 100%;
  min-height: 0;
  padding: 0;
  border: 0;
  border-radius: 0;
  box-shadow: none;
  background: transparent;
  display: flex;
  flex-direction: column;
}

.tab-scroll-body {
  flex: 1;
  min-height: 0;
  overflow: auto;
}

.preview-tab-body {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.param-inputs-bar {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  padding: 8px 10px;
  background: #f8fafd;
  border: 1px solid #e4ecf5;
  border-radius: 4px;
}

.param-bar-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--el-text-color-secondary);
}

.param-input-item {
  display: flex;
  align-items: center;
  gap: 6px;
}

.param-input-item label {
  font-size: 12px;
  color: var(--el-text-color-regular);
}

.param-input-item .el-input {
  width: 150px;
}

.preview-meta {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.preview-alert {
  flex: 0 0 auto;
}

.table-fill {
  flex: 1;
  min-height: 0;
}

.preview-placeholder {
  height: 100%;
  min-height: 160px;
  display: grid;
  place-items: center;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  border: 1px dashed var(--el-border-color);
  border-radius: 4px;
  background: #fafcff;
}

.panel-footer-pagination {
  flex: 0 0 auto;
  display: flex;
  justify-content: flex-end;
  padding-top: 8px;
  border-top: 1px solid var(--el-border-color-lighter);
}

.bi-main-panel .preview-tab-body .panel-footer-pagination :deep(.el-pagination) {
  margin: 0;
}

.bi-folder-menu {
  position: fixed;
  z-index: 3000;
  width: 136px;
  padding: 5px;
  background: #fff;
  border: 1px solid #dce4ed;
  border-radius: 6px;
  box-shadow: 0 8px 22px rgba(29, 48, 76, 0.17);
}

.bi-folder-menu-item {
  display: flex;
  align-items: center;
  width: 100%;
  height: 32px;
  padding: 0 10px;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: #43566e;
  text-align: left;
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.bi-folder-menu-item:hover {
  background: #f0f5fb;
  color: #2b69ae;
}

.bi-folder-menu-item.is-danger {
  color: #c75454;
}

.bi-folder-menu-item.is-danger:hover {
  background: #fff2f0;
  color: #b64d4d;
}

@media (hover: none) {
  .folder-menu-trigger {
    opacity: 1;
  }
}

@media (max-width: 700px) {
  .bi-datasets-page {
    height: auto;
  }

  .bi-datasets-layout {
    flex-direction: column;
  }

  .bi-tree-panel {
    flex: 0 0 auto;
    max-height: 240px;
  }

  .table-fill {
    min-height: 240px;
  }

  .panel-footer-pagination {
    justify-content: flex-start;
    overflow-x: auto;
  }
}
</style>

<script setup>
import { computed, inject, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import DirectoryTree from '../DirectoryTree.vue'
import RefreshIcon from '../RefreshIcon.vue'
import MoreActionsDropdown from '../components/MoreActionsDropdown.vue'
import { useNarrowViewport } from '../composables/useNarrowViewport.js'
import '../directory-panel.css'
import { askdataKnowledgeApi } from './askdata-api.js'

const canPermission = inject('canPermission', () => false)
const isNarrow = useNarrowViewport(1440)

const ITEM_TYPE_TABS = [
  { name: 'TERM', label: '业务术语与口径' },
  { name: 'SQL_EXAMPLE', label: '标准问答 SQL' },
  { name: 'RULE', label: '业务规则与约束' },
  { name: 'DOCUMENT', label: '参考文档切片' },
]

const SCOPE_TYPE_OPTIONS = [
  { value: 'GLOBAL', label: '全局通用', shortLabel: '全局' },
  { value: 'BI_DATASET', label: '数据集', shortLabel: '数据集' },
  { value: 'DATA_SOURCE', label: '数据源', shortLabel: '数据源' },
]

const INDEX_STATUS_OPTIONS = [
  { value: 'READY', label: '已就绪', tagType: 'success' },
  { value: 'INDEXING', label: '索引中', tagType: 'warning' },
  { value: 'PENDING', label: '待索引', tagType: 'info' },
  { value: 'FAILED', label: '索引失败', tagType: 'danger' },
]

const SOURCE_TYPE_MAP = {
  MANUAL: '手动录入',
  DOC_IMPORT: '文档导入',
  LOG_PROMOTED: '日志沉淀',
}

const ITEM_TYPE_MAP = Object.fromEntries(ITEM_TYPE_TABS.map(item => [item.name, item]))
const SCOPE_TYPE_MAP = Object.fromEntries(SCOPE_TYPE_OPTIONS.map(item => [item.value, item]))
const INDEX_STATUS_MAP = Object.fromEntries(INDEX_STATUS_OPTIONS.map(item => [item.value, item]))

const dirs = ref([])
const selectedDirId = ref(0)
const treeRevision = ref(0)

const activeType = ref('TERM')
const loading = ref(false)
const error = ref('')
const items = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)
const selectedRows = ref([])

const filterKeyword = ref('')
const filterIndexStatus = ref('')
const filterScopeType = ref('')
const appliedFilters = ref({
  keyword: '',
  indexStatus: '',
  scopeType: '',
})

const targetsCatalog = ref({ datasets: [], dataSources: [] })
const targetsLoaded = ref(false)

const batchDeleting = ref(false)
const reindexingAll = ref(false)
const reindexingRowId = ref(null)
const togglingRowId = ref(null)

// Add/Edit Dialog state
const dialogVisible = ref(false)
const editingId = ref(null)
const editingOriginalScope = ref({ scopeType: '', scopeId: null, scopeName: '' })
const saving = ref(false)
const synonymInput = ref('')
const sqlTesting = ref(false)
const sqlTestResult = ref(null)
const form = ref(createEmptyForm('TERM'))

// 窄屏折叠：把低频操作收进「更多操作」，仅保留导入文档、新增与刷新
const knowledgeMoreActions = computed(() => {
  const items = [{ key: 'retrieval', label: '召回测试' }]
  if (canPermission('askdata.knowledge.update')) items.push({ key: 'reindex', label: '重建向量索引', disabled: reindexingAll.value })
  if (canPermission('askdata.knowledge.delete')) items.push({ key: 'batchDelete', label: `批量删除${selectedRows.value.length ? ` (${selectedRows.value.length})` : ''}`, disabled: !selectedRows.value.length || batchDeleting.value })
  return items
})
function runKnowledgeMoreAction(key) {
  if (key === 'retrieval') openRetrievalDrawer()
  else if (key === 'reindex') void handleReindexAll()
  else if (key === 'batchDelete') void handleBatchDelete()
}

// Import Document Dialog state
const importVisible = ref(false)
const importing = ref(false)
const importUploadRef = ref(null)
const importFile = ref(null)
const importForm = ref(createEmptyImportForm())

// Retrieval Debug Drawer state
const drawerVisible = ref(false)
const retrievalLoading = ref(false)
const retrievalError = ref('')
const retrievalResult = ref(null)
const retrievalForm = ref({
  query: '',
  scopeType: 'GLOBAL',
  scopeId: null,
  topN: 6,
})

const dirOptions = computed(() => {
  const walk = (parentId, depth) =>
    dirs.value
      .filter(d => d.parentId === parentId)
      .slice()
      .sort((a, b) => a.sortOrder - b.sortOrder || a.id - b.id)
      .flatMap(d => [
        { id: d.id, label: `${'　'.repeat(depth)}${d.name}` },
        ...walk(d.id, depth + 1),
      ])
  return walk(null, 0)
})

const datasetScopeOptions = computed(() => {
  const flatNodes = targetsCatalog.value.datasets || []
  const byId = new Map()
  for (const node of flatNodes) {
    byId.set(node.id, node)
  }
  const options = []
  const seen = new Set()
  for (const node of flatNodes) {
    if (node.nodeType !== 'DATASET' || node.datasetId == null || seen.has(node.datasetId)) {
      continue
    }
    seen.add(node.datasetId)
    const pathParts = [node.name]
    const visited = new Set([node.id])
    let curParentId = node.parentId
    while (curParentId != null && !visited.has(curParentId)) {
      visited.add(curParentId)
      const parent = byId.get(curParentId)
      if (!parent) break
      if (parent.name) pathParts.unshift(parent.name)
      curParentId = parent.parentId
    }
    options.push({
      id: node.datasetId,
      name: node.name,
      label: pathParts.join(' / '),
    })
  }
  return options
})

const dataSourceScopeOptions = computed(() => {
  const seen = new Set()
  const options = []
  for (const src of targetsCatalog.value.dataSources || []) {
    if (seen.has(src.id)) continue
    seen.add(src.id)
    options.push({
      id: src.id,
      name: src.name,
      label: src.database ? `${src.name} (${src.database})` : src.name,
    })
  }
  return options
})

function resolveScopeOptions(scopeType, fallbackScope = null) {
  let base = []
  if (scopeType === 'BI_DATASET') {
    base = datasetScopeOptions.value
  } else if (scopeType === 'DATA_SOURCE') {
    base = dataSourceScopeOptions.value
  } else {
    return []
  }
  if (
    fallbackScope &&
    fallbackScope.scopeType === scopeType &&
    fallbackScope.scopeId != null &&
    !base.some(opt => opt.id === fallbackScope.scopeId)
  ) {
    return [
      {
        id: fallbackScope.scopeId,
        name: fallbackScope.scopeName || `#${fallbackScope.scopeId}`,
        label: fallbackScope.scopeName || `#${fallbackScope.scopeId}`,
      },
      ...base,
    ]
  }
  return base
}

const formScopeOptions = computed(() =>
  resolveScopeOptions(form.value.scopeType, editingId.value ? editingOriginalScope.value : null),
)
const importScopeOptions = computed(() => resolveScopeOptions(importForm.value.scopeType))
const retrievalScopeOptions = computed(() => resolveScopeOptions(retrievalForm.value.scopeType))

const dialogTitle = computed(() => {
  const typeLabel = ITEM_TYPE_MAP[form.value.itemType]?.label || '知识条目'
  return `${editingId.value ? '编辑' : '新增'}${typeLabel}`
})

const emptyTableText = computed(() => {
  const label = ITEM_TYPE_MAP[activeType.value]?.label || '知识条目'
  return `暂无${label}`
})

function createEmptyForm(itemType = 'TERM') {
  return {
    dirId: selectedDirId.value || null,
    itemType,
    title: '',
    content: '',
    synonyms: [],
    sqlText: '',
    scopeType: 'GLOBAL',
    scopeId: null,
    scopeName: '全局通用',
    chunkSize: 500,
    chunkOverlap: 80,
    sourceType: 'MANUAL',
    enabled: true,
  }
}

function createEmptyImportForm() {
  return {
    dirId: selectedDirId.value || null,
    title: '',
    scopeType: 'GLOBAL',
    scopeId: null,
    scopeName: '全局通用',
    chunkSize: 500,
    chunkOverlap: 80,
  }
}

function scopeTypeMeta(scopeType) {
  return SCOPE_TYPE_MAP[scopeType] || { label: scopeType || '全局通用', shortLabel: scopeType || '全局' }
}

function indexStatusMeta(status) {
  return INDEX_STATUS_MAP[status] || { label: status || '未知', tagType: 'info' }
}

function sourceTypeLabel(sourceType) {
  return SOURCE_TYPE_MAP[sourceType] || sourceType || '手动录入'
}

function itemTypeShortLabel(itemType) {
  if (itemType === 'TERM') return '术语'
  if (itemType === 'SQL_EXAMPLE') return 'SQL 样例'
  if (itemType === 'RULE') return '业务规则'
  if (itemType === 'DOCUMENT') return '参考文档'
  return itemType || '知识'
}

function formatScore(value, digits = 4) {
  if (value === null || value === undefined || Number.isNaN(Number(value))) {
    return '—'
  }
  return Number(value).toFixed(digits)
}

function buildSavePayload(source, overrides = {}) {
  const scopeType = source.scopeType || 'GLOBAL'
  return {
    dirId: source.dirId ?? null,
    itemType: source.itemType,
    title: source.title,
    content: source.content,
    synonyms: Array.isArray(source.synonyms) ? source.synonyms : [],
    sqlText: source.sqlText || null,
    scopeType,
    scopeId: scopeType === 'GLOBAL' ? null : (source.scopeId ?? null),
    scopeName: scopeType === 'GLOBAL' ? '全局通用' : (source.scopeName || ''),
    chunkSize: source.chunkSize || 500,
    chunkOverlap: source.chunkOverlap ?? 80,
    sourceType: source.sourceType || 'MANUAL',
    enabled: source.enabled !== false,
    ...overrides,
  }
}

function applyScopeTypeChange(targetForm, nextType, optionsList, fallbackScope = null) {
  if (nextType === 'GLOBAL') {
    targetForm.scopeId = null
    targetForm.scopeName = '全局通用'
    return
  }
  if (fallbackScope && fallbackScope.scopeType === nextType && fallbackScope.scopeId != null) {
    targetForm.scopeId = fallbackScope.scopeId
    targetForm.scopeName = fallbackScope.scopeName || ''
    return
  }
  const first = optionsList[0]
  targetForm.scopeId = first ? first.id : null
  targetForm.scopeName = first ? first.name : ''
}

function applyScopeIdChange(targetForm, nextId, optionsList) {
  const matched = optionsList.find(opt => opt.id === nextId)
  targetForm.scopeName = matched ? matched.name : ''
}

async function ensureTargetsLoaded() {
  if (targetsLoaded.value) return
  try {
    const res = await askdataKnowledgeApi.targets()
    targetsCatalog.value = {
      datasets: Array.isArray(res?.datasets) ? res.datasets : [],
      dataSources: Array.isArray(res?.dataSources) ? res.dataSources : [],
    }
    targetsLoaded.value = true
  } catch {
    // Keep empty target lists if target catalog request fails.
  }
}

async function loadDirs() {
  try {
    const list = await askdataKnowledgeApi.listDirs()
    dirs.value = Array.isArray(list) ? list : []
    if (selectedDirId.value && !dirs.value.some(d => d.id === selectedDirId.value)) {
      selectedDirId.value = 0
    }
  } catch (e) {
    error.value = e.message || '加载知识目录失败'
  }
}

let loadSequence = 0

async function loadKnowledge() {
  const seq = ++loadSequence
  loading.value = true
  error.value = ''
  try {
    const params = {
      itemType: activeType.value,
      keyword: appliedFilters.value.keyword,
      indexStatus: appliedFilters.value.indexStatus,
      scopeType: appliedFilters.value.scopeType,
      page: page.value,
      size: pageSize.value,
    }
    if (selectedDirId.value) {
      params.dirId = selectedDirId.value
    }
    const res = await askdataKnowledgeApi.list(params)
    if (seq !== loadSequence) return
    const rows = Array.isArray(res?.items) ? res.items : []
    const totalCount = Number(res?.total || 0)
    if (page.value > 1 && rows.length === 0 && totalCount > 0) {
      page.value = Math.ceil(totalCount / pageSize.value)
      return loadKnowledge()
    }
    items.value = rows
    total.value = totalCount
  } catch (e) {
    if (seq === loadSequence) {
      error.value = e.message || '加载知识库列表失败'
    }
  } finally {
    if (seq === loadSequence) {
      loading.value = false
    }
  }
}

async function refreshAll() {
  await Promise.all([loadDirs(), loadKnowledge()])
}

function selectDirectory(id) {
  selectedDirId.value = id
  page.value = 1
  void loadKnowledge()
}

async function handleDirectoryAction(command, node) {
  if (command === 'add') {
    await addDirectory(node)
  } else if (command === 'rename') {
    await renameDirectory(node)
  } else if (command === 'delete') {
    await deleteDirectory(node)
  }
}

async function addDirectory(node) {
  try {
    const { value } = await ElMessageBox.prompt(
      '请输入目录名称',
      node.id ? '新增子目录' : '新增目录',
      {
        inputPattern: /\S/,
        inputErrorMessage: '请输入目录名称',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      },
    )
    await askdataKnowledgeApi.createDir({
      name: value.trim(),
      parentId: node.id || null,
    })
    await loadDirs()
    ElMessage.success('目录已新增')
  } catch (e) {
    if (e instanceof Error) {
      ElMessage.error(e.message || '新增目录失败')
    }
  }
}

async function renameDirectory(node) {
  try {
    const { value } = await ElMessageBox.prompt('请输入目录名称', '重命名目录', {
      inputValue: node.name,
      inputPattern: /\S/,
      inputErrorMessage: '请输入目录名称',
      confirmButtonText: '确定',
      cancelButtonText: '取消',
    })
    await askdataKnowledgeApi.renameDir(node.id, { name: value.trim() })
    await loadDirs()
    ElMessage.success('目录已重命名')
  } catch (e) {
    if (e instanceof Error) {
      ElMessage.error(e.message || '重命名目录失败')
    }
  }
}

async function deleteDirectory(node) {
  try {
    await ElMessageBox.confirm(
      `确定删除知识目录「${node.name}」吗？仅空目录可被删除。`,
      '删除知识目录',
      {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      },
    )
    await askdataKnowledgeApi.deleteDir(node.id)
    if (selectedDirId.value === node.id) {
      selectedDirId.value = 0
    }
    await refreshAll()
    ElMessage.success('目录已删除')
  } catch (e) {
    if (e instanceof Error) {
      ElMessage.error(e.message || '删除目录失败')
    }
  }
}

async function handleDirectorySort(sortedItems) {
  try {
    await askdataKnowledgeApi.sortDirs(sortedItems)
    await loadDirs()
    ElMessage.success('目录排序已更新')
  } catch (e) {
    await loadDirs()
    ElMessage.error(e.message || '更新目录排序失败')
  } finally {
    treeRevision.value++
  }
}

function handleTabChange() {
  selectedRows.value = []
  page.value = 1
  void loadKnowledge()
}

function handleQuery() {
  appliedFilters.value = {
    keyword: filterKeyword.value.trim(),
    indexStatus: filterIndexStatus.value || '',
    scopeType: filterScopeType.value || '',
  }
  page.value = 1
  void loadKnowledge()
}

function handlePageSizeChange() {
  page.value = 1
  void loadKnowledge()
}

function splitSynonyms(rawText) {
  if (!rawText) return []
  return rawText
    .split(/[,，、;\n]+/)
    .map(s => s.trim())
    .filter(Boolean)
}

function commitSynonymInput() {
  const additions = splitSynonyms(synonymInput.value)
  if (!additions.length) {
    synonymInput.value = ''
    return
  }
  const merged = new Set(form.value.synonyms || [])
  for (const term of additions) {
    merged.add(term)
  }
  form.value.synonyms = Array.from(merged)
  synonymInput.value = ''
}

function removeSynonymTag(tag) {
  form.value.synonyms = (form.value.synonyms || []).filter(item => item !== tag)
}

function openCreateDialog() {
  editingId.value = null
  editingOriginalScope.value = { scopeType: '', scopeId: null, scopeName: '' }
  form.value = createEmptyForm(activeType.value)
  synonymInput.value = ''
  sqlTestResult.value = null
  dialogVisible.value = true
  void ensureTargetsLoaded()
}

function openEditDialog(row) {
  editingId.value = row.id
  editingOriginalScope.value = {
    scopeType: row.scopeType || 'GLOBAL',
    scopeId: row.scopeId ?? null,
    scopeName: row.scopeName || '',
  }
  form.value = {
    dirId: row.dirId ?? null,
    itemType: row.itemType || activeType.value,
    title: row.title || '',
    content: row.content || '',
    synonyms: Array.isArray(row.synonyms) ? [...row.synonyms] : [],
    sqlText: row.sqlText || '',
    scopeType: row.scopeType || 'GLOBAL',
    scopeId: row.scopeType === 'GLOBAL' ? null : (row.scopeId ?? null),
    scopeName: row.scopeName || '',
    chunkSize: row.chunkSize || 500,
    chunkOverlap: row.chunkOverlap ?? 80,
    sourceType: row.sourceType || 'MANUAL',
    enabled: row.enabled !== false,
  }
  synonymInput.value = ''
  sqlTestResult.value = null
  dialogVisible.value = true
  void ensureTargetsLoaded()
}

function handleFormScopeTypeChange(nextType) {
  sqlTestResult.value = null
  const fallback = editingId.value ? editingOriginalScope.value : null
  applyScopeTypeChange(
    form.value,
    nextType,
    resolveScopeOptions(nextType, fallback),
    fallback,
  )
}

function handleFormScopeIdChange(nextId) {
  sqlTestResult.value = null
  applyScopeIdChange(form.value, nextId, formScopeOptions.value)
}

function handleChunkSizeChange(nextSize) {
  const maxOverlap = Math.floor((nextSize || 500) / 2)
  if ((form.value.chunkOverlap ?? 0) > maxOverlap) {
    form.value.chunkOverlap = maxOverlap
  }
}

async function handleTestSql() {
  const sqlText = (form.value.sqlText || '').trim()
  if (!sqlText) {
    ElMessage.warning('请先填写需要验证的 SQL 语句')
    return
  }
  if (sqlTesting.value) return
  sqlTesting.value = true
  sqlTestResult.value = null
  try {
    sqlTestResult.value = await askdataKnowledgeApi.testSql({
      sqlText,
      scopeType: form.value.scopeType,
      scopeId: form.value.scopeType === 'GLOBAL' ? null : form.value.scopeId,
    })
  } catch (e) {
    sqlTestResult.value = {
      valid: false,
      message: e.message || 'SQL 验证失败',
      columns: [],
      rows: [],
    }
  } finally {
    sqlTesting.value = false
  }
}

async function handleSave() {
  if (saving.value) return
  if (form.value.itemType === 'TERM' || form.value.itemType === 'SQL_EXAMPLE') {
    commitSynonymInput()
  }
  const title = (form.value.title || '').trim()
  const content = (form.value.content || '').trim()
  const sqlText = (form.value.sqlText || '').trim()

  if (!title) {
    ElMessage.warning('请填写标题名称')
    return
  }
  if (form.value.itemType === 'SQL_EXAMPLE' && !sqlText) {
    ElMessage.warning('请填写标准 SQL 语句')
    return
  }
  if (!content) {
    ElMessage.warning(form.value.itemType === 'SQL_EXAMPLE' ? '请填写口径备注或业务说明' : '请填写知识内容')
    return
  }
  if (form.value.scopeType !== 'GLOBAL' && !form.value.scopeId) {
    ElMessage.warning('请选择作用域关联的数据集或数据源，或切换为全局通用')
    return
  }

  saving.value = true
  try {
    const payload = buildSavePayload(form.value, {
      title,
      content,
      sqlText: sqlText || null,
    })
    if (editingId.value) {
      await askdataKnowledgeApi.update(editingId.value, payload)
      ElMessage.success('知识条目已更新并触发重索引')
    } else {
      await askdataKnowledgeApi.create(payload)
      ElMessage.success('知识条目已新增并触发索引')
    }
    dialogVisible.value = false
    await loadKnowledge()
  } catch (e) {
    ElMessage.error(e.message || '保存知识条目失败')
  } finally {
    saving.value = false
  }
}

async function handleToggleEnabled(row, nextEnabled) {
  if (togglingRowId.value === row.id) return
  if (!nextEnabled) {
    try {
      await ElMessageBox.confirm(
        `停用后「${row.title}」将不再参与智能问数检索与召回，确定停用吗？`,
        '停用知识条目',
        {
          type: 'warning',
          confirmButtonText: '确定',
          cancelButtonText: '取消',
        },
      )
    } catch {
      return
    }
  }
  togglingRowId.value = row.id
  try {
    await askdataKnowledgeApi.update(row.id, buildSavePayload(row, { enabled: Boolean(nextEnabled) }))
    await loadKnowledge()
    ElMessage.success(nextEnabled ? '已启用该知识条目' : '已停用该知识条目')
  } catch (e) {
    ElMessage.error(e.message || '切换启用状态失败')
  } finally {
    togglingRowId.value = null
  }
}

async function handleReindexItem(row) {
  if (reindexingRowId.value === row.id) return
  reindexingRowId.value = row.id
  try {
    const updated = await askdataKnowledgeApi.reindexItem(row.id)
    await loadKnowledge()
    if (updated?.indexStatus === 'FAILED') {
      ElMessage.warning(`重索引失败：${updated.indexError || '请检查向量模型配置'}`)
    } else if (updated?.indexStatus === 'PENDING') {
      ElMessage.info('已完成文本切片，等待配置 Embedding 模型后生成向量')
    } else {
      ElMessage.success('重索引完成')
    }
  } catch (e) {
    ElMessage.error(e.message || '重索引失败')
  } finally {
    reindexingRowId.value = null
  }
}

async function handleReindexAll() {
  if (reindexingAll.value) return
  try {
    await ElMessageBox.confirm(
      '确定对所有已启用的知识条目重新切片并生成向量索引吗？',
      '重建向量索引',
      {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      },
    )
  } catch {
    return
  }
  reindexingAll.value = true
  try {
    const summary = await askdataKnowledgeApi.reindexAll()
    await loadKnowledge()
    const totalCount = summary?.total ?? 0
    const readyCount = summary?.ready ?? 0
    const pendingCount = summary?.pending ?? 0
    const failedCount = summary?.failed ?? 0
    const text = `重建完成：共 ${totalCount} 条，就绪 ${readyCount} 条，待向量化 ${pendingCount} 条，失败 ${failedCount} 条`
    if (failedCount > 0) {
      ElMessage.warning(text)
    } else {
      ElMessage.success(text)
    }
  } catch (e) {
    ElMessage.error(e.message || '重建向量索引失败')
  } finally {
    reindexingAll.value = false
  }
}

async function handleDelete(row) {
  try {
    await ElMessageBox.confirm(
      `确定删除知识条目「${row.title}」吗？删除后关联切片与向量索引也将一并清除。`,
      '删除知识条目',
      {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      },
    )
    await askdataKnowledgeApi.remove(row.id)
    await loadKnowledge()
    ElMessage.success('知识条目已删除')
  } catch (e) {
    if (e instanceof Error) {
      ElMessage.error(e.message || '删除知识条目失败')
    }
  }
}

async function handleBatchDelete() {
  const ids = selectedRows.value.map(row => row.id).filter(Boolean)
  if (!ids.length || batchDeleting.value) return
  try {
    await ElMessageBox.confirm(
      `确定批量删除选中的 ${ids.length} 条知识条目吗？删除后关联切片与向量索引也将一并清除。`,
      '批量删除知识条目',
      {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消',
      },
    )
  } catch {
    return
  }
  batchDeleting.value = true
  try {
    await askdataKnowledgeApi.batchDelete(ids)
    selectedRows.value = []
    await loadKnowledge()
    ElMessage.success(`已删除 ${ids.length} 条知识条目`)
  } catch (e) {
    ElMessage.error(e.message || '批量删除失败')
  } finally {
    batchDeleting.value = false
  }
}

function openImportDialog() {
  importFile.value = null
  importForm.value = createEmptyImportForm()
  importUploadRef.value?.clearFiles?.()
  importVisible.value = true
  void ensureTargetsLoaded()
}

function handleImportFileChange(uploadFile) {
  const raw = uploadFile?.raw
  if (!raw) return
  const lower = (raw.name || '').toLowerCase()
  if (!lower.endsWith('.md') && !lower.endsWith('.markdown') && !lower.endsWith('.txt')) {
    ElMessage.warning('仅支持导入 .md、.markdown 或 .txt 文本文件')
    importUploadRef.value?.clearFiles?.()
    importFile.value = null
    return
  }
  if (raw.size > 2 * 1024 * 1024) {
    ElMessage.warning('文档大小不能超过 2MB')
    importUploadRef.value?.clearFiles?.()
    importFile.value = null
    return
  }
  importFile.value = raw
  if (!importForm.value.title.trim()) {
    importForm.value.title = raw.name.replace(/\.[^.]+$/, '').slice(0, 255)
  }
}

function handleImportFileRemove() {
  importFile.value = null
}

function handleImportFileExceed(files) {
  importUploadRef.value?.clearFiles?.()
  const nextRaw = files?.[0]
  if (nextRaw) {
    importUploadRef.value?.handleStart?.(nextRaw)
  }
}

function handleImportScopeTypeChange(nextType) {
  applyScopeTypeChange(importForm.value, nextType, resolveScopeOptions(nextType))
}

function handleImportScopeIdChange(nextId) {
  applyScopeIdChange(importForm.value, nextId, importScopeOptions.value)
}

function handleImportChunkSizeChange(nextSize) {
  const maxOverlap = Math.floor((nextSize || 500) / 2)
  if ((importForm.value.chunkOverlap ?? 0) > maxOverlap) {
    importForm.value.chunkOverlap = maxOverlap
  }
}

async function handleSubmitImport() {
  if (importing.value) return
  if (!importFile.value) {
    ElMessage.warning('请先选择要导入的文档文件')
    return
  }
  if (importForm.value.scopeType !== 'GLOBAL' && !importForm.value.scopeId) {
    ElMessage.warning('请选择关联的数据集或数据源，或切换为全局通用')
    return
  }
  importing.value = true
  try {
    const fd = new FormData()
    fd.append('file', importFile.value)
    if (importForm.value.dirId != null) {
      fd.append('dirId', String(importForm.value.dirId))
    }
    if (importForm.value.title.trim()) {
      fd.append('title', importForm.value.title.trim())
    }
    fd.append('scopeType', importForm.value.scopeType)
    if (importForm.value.scopeType !== 'GLOBAL' && importForm.value.scopeId != null) {
      fd.append('scopeId', String(importForm.value.scopeId))
    }
    if (importForm.value.scopeName) {
      fd.append('scopeName', importForm.value.scopeName)
    }
    fd.append('chunkSize', String(importForm.value.chunkSize || 500))
    fd.append('chunkOverlap', String(importForm.value.chunkOverlap ?? 80))

    const res = await askdataKnowledgeApi.importDoc(fd)
    importVisible.value = false
    await loadKnowledge()
    ElMessage.success(`文档导入成功，共生成 ${res?.chunkCount ?? 0} 个切片`)
  } catch (e) {
    ElMessage.error(e.message || '文档导入失败')
  } finally {
    importing.value = false
  }
}

function openRetrievalDrawer() {
  retrievalError.value = ''
  drawerVisible.value = true
  void ensureTargetsLoaded()
}

function handleRetrievalScopeTypeChange(nextType) {
  applyScopeTypeChange(retrievalForm.value, nextType, resolveScopeOptions(nextType))
}

function handleRetrievalScopeIdChange(nextId) {
  applyScopeIdChange(retrievalForm.value, nextId, retrievalScopeOptions.value)
}

async function runRetrievalDebug() {
  const query = (retrievalForm.value.query || '').trim()
  if (!query) {
    ElMessage.warning('请输入需要调试检索的业务问题')
    return
  }
  if (retrievalForm.value.scopeType !== 'GLOBAL' && !retrievalForm.value.scopeId) {
    ElMessage.warning('请选择数据集或数据源，或切换为全局范围')
    return
  }
  if (retrievalLoading.value) return
  retrievalLoading.value = true
  retrievalError.value = ''
  try {
    retrievalResult.value = await askdataKnowledgeApi.retrievalDebug({
      query,
      scopeType: retrievalForm.value.scopeType,
      scopeId: retrievalForm.value.scopeType === 'GLOBAL' ? null : retrievalForm.value.scopeId,
      topN: retrievalForm.value.topN || 6,
    })
  } catch (e) {
    retrievalError.value = e.message || '执行召回测试失败'
  } finally {
    retrievalLoading.value = false
  }
}

onMounted(() => {
  void refreshAll()
  void ensureTargetsLoaded()
})
</script>

<template>
  <section class="askdata-knowledge-page">
    <el-alert
      v-if="error"
      :title="error"
      type="error"
      show-icon
      closable
      @close="error = ''"
    />

    <div class="knowledge-layout">
      <DirectoryTree
        :key="treeRevision"
        :directories="dirs"
        root-label="知识目录"
        :selected="selectedDirId"
        :can-create="canPermission('askdata.knowledge.create')"
        :can-update="canPermission('askdata.knowledge.update')"
        :can-delete="canPermission('askdata.knowledge.delete')"
        @select="selectDirectory"
        @action="handleDirectoryAction"
        @sort="handleDirectorySort"
      />

      <div class="knowledge-main">
        <el-tabs v-model="activeType" class="knowledge-tabs" @tab-change="handleTabChange">
          <el-tab-pane
            v-for="tab in ITEM_TYPE_TABS"
            :key="tab.name"
            :label="tab.label"
            :name="tab.name"
          />
        </el-tabs>

        <div class="toolbar list-query-toolbar has-query-divider">
          <div class="list-query-controls">
            <el-input
              v-model="filterKeyword"
              placeholder="搜索标题、内容、同义词或 SQL"
              clearable
              @keyup.enter="handleQuery"
            />
            <el-select
              v-model="filterIndexStatus"
              placeholder="索引状态"
              clearable
              class="filter-status"
            >
              <el-option
                v-for="opt in INDEX_STATUS_OPTIONS"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
            <el-select
              v-model="filterScopeType"
              placeholder="全部作用域"
              clearable
              class="filter-scope"
            >
              <el-option
                v-for="opt in SCOPE_TYPE_OPTIONS"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
            <el-button type="primary" @click="handleQuery">查询</el-button>
          </div>

          <div class="list-query-actions">
            <el-button v-if="!isNarrow" @click="openRetrievalDrawer">召回测试</el-button>
            <el-button
              v-if="canPermission('askdata.knowledge.update') && !isNarrow"
              :loading="reindexingAll"
              @click="handleReindexAll"
            >
              重建向量索引
            </el-button>
            <el-button
              v-if="activeType === 'DOCUMENT' && canPermission('askdata.knowledge.import')"
              @click="openImportDialog"
            >
              导入文档
            </el-button>
            <el-button
              v-if="canPermission('askdata.knowledge.delete') && !isNarrow"
              type="danger"
              plain
              :disabled="selectedRows.length === 0 || batchDeleting"
              :loading="batchDeleting"
              @click="handleBatchDelete"
            >
              批量删除{{ selectedRows.length ? ` (${selectedRows.length})` : '' }}
            </el-button>
            <MoreActionsDropdown
              v-if="isNarrow && knowledgeMoreActions.length"
              :items="knowledgeMoreActions"
              @select="runKnowledgeMoreAction"
            />
            <el-button
              v-if="canPermission('askdata.knowledge.create')"
              type="primary"
              @click="openCreateDialog"
            >
              新增
            </el-button>
            <el-button
              class="refresh-button"
              title="刷新"
              aria-label="刷新"
              @click="refreshAll"
            >
              <RefreshIcon />
            </el-button>
          </div>
        </div>

        <div class="table-fill">
          <el-table
            v-loading="loading"
            :data="items"
            height="100%"
            :empty-text="emptyTableText"
            @selection-change="rows => (selectedRows = rows)"
          >
            <el-table-column type="selection" width="46" />

            <!-- TERM columns -->
            <template v-if="activeType === 'TERM'">
              <el-table-column prop="title" label="术语名称" min-width="150" show-overflow-tooltip />
              <el-table-column label="同义词" min-width="190">
                <template #default="{ row }">
                  <div v-if="row.synonyms?.length" class="tag-list">
                    <el-tag
                      v-for="syn in row.synonyms"
                      :key="syn"
                      size="small"
                      effect="plain"
                    >
                      {{ syn }}
                    </el-tag>
                  </div>
                  <span v-else class="muted-dash">—</span>
                </template>
              </el-table-column>
              <el-table-column label="口径定义" min-width="230">
                <template #default="{ row }">
                  <el-tooltip :content="row.content" placement="top" :disabled="!row.content">
                    <div class="text-ellipsis-2">{{ row.content }}</div>
                  </el-tooltip>
                </template>
              </el-table-column>
            </template>

            <!-- SQL_EXAMPLE columns -->
            <template v-else-if="activeType === 'SQL_EXAMPLE'">
              <el-table-column prop="title" label="标准问法" min-width="180" show-overflow-tooltip />
              <el-table-column label="标准 SQL 摘要" min-width="230">
                <template #default="{ row }">
                  <el-tooltip :content="row.sqlText" placement="top" :disabled="!row.sqlText">
                    <code v-if="row.sqlText" class="sql-snippet">{{ row.sqlText }}</code>
                    <span v-else class="muted-dash">—</span>
                  </el-tooltip>
                </template>
              </el-table-column>
              <el-table-column label="口径备注" min-width="180">
                <template #default="{ row }">
                  <el-tooltip :content="row.content" placement="top" :disabled="!row.content">
                    <div class="text-ellipsis-2">{{ row.content || '—' }}</div>
                  </el-tooltip>
                </template>
              </el-table-column>
            </template>

            <!-- RULE columns -->
            <template v-else-if="activeType === 'RULE'">
              <el-table-column prop="title" label="规则名称" min-width="170" show-overflow-tooltip />
              <el-table-column label="规则约束内容" min-width="270">
                <template #default="{ row }">
                  <el-tooltip :content="row.content" placement="top" :disabled="!row.content">
                    <div class="text-ellipsis-2">{{ row.content }}</div>
                  </el-tooltip>
                </template>
              </el-table-column>
            </template>

            <!-- DOCUMENT columns -->
            <template v-else>
              <el-table-column prop="title" label="文档标题" min-width="190" show-overflow-tooltip />
              <el-table-column label="切片配置" width="130">
                <template #default="{ row }">
                  <span class="chunk-config-text">{{ row.chunkSize }} / {{ row.chunkOverlap }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="chunkCount" label="切片数" width="85" />
            </template>

            <!-- Common trailing columns -->
            <el-table-column label="作用域" min-width="155">
              <template #default="{ row }">
                <div class="scope-cell">
                  <el-tag size="small" effect="plain">
                    {{ scopeTypeMeta(row.scopeType).shortLabel }}
                  </el-tag>
                  <span class="scope-name" :title="row.scopeName">
                    {{ row.scopeName || (row.scopeType === 'GLOBAL' ? '全局通用' : `#${row.scopeId}`) }}
                  </span>
                </div>
              </template>
            </el-table-column>

            <el-table-column
              :label="activeType === 'DOCUMENT' ? '向量索引状态' : '索引状态'"
              width="115"
            >
              <template #default="{ row }">
                <el-tooltip
                  :content="row.indexError || ''"
                  placement="top"
                  :disabled="!row.indexError"
                >
                  <el-tag :type="indexStatusMeta(row.indexStatus).tagType" size="small">
                    {{ indexStatusMeta(row.indexStatus).label }}
                  </el-tag>
                </el-tooltip>
              </template>
            </el-table-column>

            <el-table-column label="来源" width="95">
              <template #default="{ row }">
                <span>{{ sourceTypeLabel(row.sourceType) }}</span>
              </template>
            </el-table-column>

            <el-table-column label="启用" width="80">
              <template #default="{ row }">
                <el-switch
                  :model-value="row.enabled"
                  :loading="togglingRowId === row.id"
                  :disabled="!canPermission('askdata.knowledge.update')"
                  @change="val => handleToggleEnabled(row, val)"
                />
              </template>
            </el-table-column>

            <el-table-column label="操作" width="185" fixed="right">
              <template #default="{ row }">
                <el-button
                  v-if="canPermission('askdata.knowledge.update')"
                  link
                  type="primary"
                  @click="openEditDialog(row)"
                >
                  编辑
                </el-button>
                <el-button
                  v-if="canPermission('askdata.knowledge.update')"
                  link
                  type="primary"
                  :loading="reindexingRowId === row.id"
                  @click="handleReindexItem(row)"
                >
                  重索引
                </el-button>
                <el-button
                  v-if="canPermission('askdata.knowledge.delete')"
                  link
                  type="danger"
                  @click="handleDelete(row)"
                >
                  删除
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </div>

        <div class="panel-footer-pagination">
          <el-pagination
            v-model:current-page="page"
            v-model:page-size="pageSize"
            :total="total"
            :page-sizes="[10, 20, 50]"
            layout="total, sizes, prev, pager, next"
            @current-change="loadKnowledge"
            @size-change="handlePageSizeChange"
          />
        </div>
      </div>
    </div>

    <!-- Add / Edit Knowledge Dialog -->
    <el-dialog
      v-model="dialogVisible"
      :title="dialogTitle"
      width="min(760px, 95vw)"
      destroy-on-close
    >
      <el-form label-position="top" :model="form">
        <div class="form-grid">
          <el-form-item
            :label="form.itemType === 'TERM' ? '术语名称' : form.itemType === 'SQL_EXAMPLE' ? '标准问法' : form.itemType === 'RULE' ? '规则名称' : '文档标题'"
            required
          >
            <el-input
              v-model="form.title"
              maxlength="255"
              :placeholder="form.itemType === 'TERM' ? '例如：GMV、净销售额' : form.itemType === 'SQL_EXAMPLE' ? '例如：查询近30天各渠道销售额' : form.itemType === 'RULE' ? '例如：订单统计默认口径' : '请输入参考文档标题'"
            />
          </el-form-item>

          <el-form-item label="所属目录">
            <el-select
              v-model="form.dirId"
              clearable
              placeholder="根目录（不指定子目录）"
              class="full-width"
            >
              <el-option
                v-for="d in dirOptions"
                :key="d.id"
                :label="d.label"
                :value="d.id"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="作用域类型" required>
            <el-select
              v-model="form.scopeType"
              class="full-width"
              @change="handleFormScopeTypeChange"
            >
              <el-option
                v-for="opt in SCOPE_TYPE_OPTIONS"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
          </el-form-item>

          <el-form-item v-if="form.scopeType !== 'GLOBAL'" label="关联目标" required>
            <el-select
              v-model="form.scopeId"
              filterable
              :placeholder="form.scopeType === 'BI_DATASET' ? '请选择数据集' : '请选择数据源'"
              class="full-width"
              @change="handleFormScopeIdChange"
            >
              <el-option
                v-for="opt in formScopeOptions"
                :key="opt.id"
                :label="opt.label"
                :value="opt.id"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="启用状态">
            <div class="switch-row">
              <el-switch v-model="form.enabled" />
              <span class="switch-label">{{ form.enabled ? '参与问数检索' : '已停用' }}</span>
            </div>
          </el-form-item>
        </div>

        <!-- Synonyms for TERM (and optional for SQL_EXAMPLE) -->
        <el-form-item
          v-if="form.itemType === 'TERM' || form.itemType === 'SQL_EXAMPLE'"
          :label="form.itemType === 'TERM' ? '同义词' : '同义问法（可选）'"
        >
          <div class="synonym-editor">
            <div class="synonym-input-row">
              <el-input
                v-model="synonymInput"
                placeholder="输入同义词，支持逗号或顿号分隔，按回车添加"
                @keyup.enter.prevent="commitSynonymInput"
                @blur="commitSynonymInput"
              />
              <el-button @click="commitSynonymInput">添加</el-button>
            </div>
            <div v-if="form.synonyms?.length" class="synonym-tags">
              <el-tag
                v-for="tag in form.synonyms"
                :key="tag"
                closable
                @close="removeSynonymTag(tag)"
              >
                {{ tag }}
              </el-tag>
            </div>
          </div>
        </el-form-item>

        <!-- SQL Example textarea + test button + inline preview table -->
        <el-form-item v-if="form.itemType === 'SQL_EXAMPLE'" label="标准 SQL" required>
          <el-input
            v-model="form.sqlText"
            type="textarea"
            :rows="5"
            class="mono-textarea"
            placeholder="请输入仅含 SELECT / WITH 的标准只读 SQL"
          />
          <div class="sql-test-actions">
            <el-button :loading="sqlTesting" @click="handleTestSql">
              SQL 试跑验证
            </el-button>
            <span class="sql-test-hint">
              {{ form.scopeType === 'GLOBAL' ? '全局作用域将执行语法及只读安全校验' : '将针对所选目标执行只读校验并预览前 20 行结果' }}
            </span>
          </div>
          <div v-if="sqlTestResult" class="sql-test-result">
            <el-alert
              :title="sqlTestResult.message"
              :type="sqlTestResult.valid ? 'success' : 'error'"
              show-icon
              :closable="false"
            />
            <el-table
              v-if="sqlTestResult.valid && sqlTestResult.columns?.length"
              :data="sqlTestResult.rows || []"
              max-height="220"
              border
              size="small"
              class="sql-preview-table"
            >
              <el-table-column
                v-for="col in sqlTestResult.columns"
                :key="col"
                :label="col"
                min-width="120"
                show-overflow-tooltip
              >
                <template #default="{ row }">{{ row[col] }}</template>
              </el-table-column>
            </el-table>
          </div>
        </el-form-item>

        <!-- Document chunk config -->
        <div v-if="form.itemType === 'DOCUMENT'" class="form-grid">
          <el-form-item label="切片大小（字符）">
            <el-input-number
              v-model="form.chunkSize"
              :min="100"
              :max="2000"
              :step="50"
              class="full-width"
              @change="handleChunkSizeChange"
            />
          </el-form-item>
          <el-form-item label="切片重叠（字符）">
            <el-input-number
              v-model="form.chunkOverlap"
              :min="0"
              :max="Math.floor((form.chunkSize || 500) / 2)"
              :step="10"
              class="full-width"
            />
          </el-form-item>
        </div>

        <el-form-item
          :label="form.itemType === 'TERM' ? '口径定义' : form.itemType === 'SQL_EXAMPLE' ? '口径备注 / 业务说明' : form.itemType === 'RULE' ? '规则约束内容' : '文档正文内容'"
          required
        >
          <el-input
            v-model="form.content"
            type="textarea"
            :rows="form.itemType === 'DOCUMENT' ? 8 : 4"
            :placeholder="form.itemType === 'TERM' ? '请描述业务术语的精确计算公式与统计口径' : form.itemType === 'SQL_EXAMPLE' ? '请说明该 SQL 的适用场景、过滤条件及注意事项' : form.itemType === 'RULE' ? '请描述指标过滤、排除测试数据、默认时间范围等硬性约束' : '请输入 Markdown 或纯文本参考文档内容'"
          />
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="handleSave">保存</el-button>
      </template>
    </el-dialog>

    <!-- Import Document Dialog -->
    <el-dialog
      v-model="importVisible"
      title="导入参考文档"
      width="min(620px, 95vw)"
      destroy-on-close
    >
      <el-form label-position="top" :model="importForm">
        <el-form-item label="选择文档文件（支持 .md / .markdown / .txt，UTF-8 编码，不超过 2MB）" required>
          <el-upload
            ref="importUploadRef"
            class="full-width"
            drag
            :auto-upload="false"
            :limit="1"
            accept=".md,.markdown,.txt"
            :on-change="handleImportFileChange"
            :on-remove="handleImportFileRemove"
            :on-exceed="handleImportFileExceed"
          >
            <div class="upload-hint">
              <strong>点击选择文件</strong> 或将 Markdown / 文本文件拖拽到此处
            </div>
          </el-upload>
        </el-form-item>

        <div class="form-grid">
          <el-form-item label="文档标题（留空则自动使用文件名）">
            <el-input v-model="importForm.title" maxlength="255" placeholder="留空默认使用文件名" />
          </el-form-item>

          <el-form-item label="所属目录">
            <el-select
              v-model="importForm.dirId"
              clearable
              placeholder="根目录（不指定子目录）"
              class="full-width"
            >
              <el-option
                v-for="d in dirOptions"
                :key="d.id"
                :label="d.label"
                :value="d.id"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="作用域类型">
            <el-select
              v-model="importForm.scopeType"
              class="full-width"
              @change="handleImportScopeTypeChange"
            >
              <el-option
                v-for="opt in SCOPE_TYPE_OPTIONS"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
          </el-form-item>

          <el-form-item v-if="importForm.scopeType !== 'GLOBAL'" label="关联目标" required>
            <el-select
              v-model="importForm.scopeId"
              filterable
              :placeholder="importForm.scopeType === 'BI_DATASET' ? '请选择数据集' : '请选择数据源'"
              class="full-width"
              @change="handleImportScopeIdChange"
            >
              <el-option
                v-for="opt in importScopeOptions"
                :key="opt.id"
                :label="opt.label"
                :value="opt.id"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="切片大小（字符）">
            <el-input-number
              v-model="importForm.chunkSize"
              :min="100"
              :max="2000"
              :step="50"
              class="full-width"
              @change="handleImportChunkSizeChange"
            />
          </el-form-item>

          <el-form-item label="切片重叠（字符）">
            <el-input-number
              v-model="importForm.chunkOverlap"
              :min="0"
              :max="Math.floor((importForm.chunkSize || 500) / 2)"
              :step="10"
              class="full-width"
            />
          </el-form-item>
        </div>
      </el-form>

      <template #footer>
        <el-button @click="importVisible = false">取消</el-button>
        <el-button type="primary" :loading="importing" @click="handleSubmitImport">开始导入</el-button>
      </template>
    </el-dialog>

    <!-- Enterprise RAG Retrieval Debug Drawer -->
    <el-drawer
      v-model="drawerVisible"
      title="企业级知识召回与精排调试"
      size="min(780px, 95vw)"
    >
      <div class="retrieval-drawer-body">
        <div class="retrieval-query-panel">
          <el-input
            v-model="retrievalForm.query"
            placeholder="输入自然语言测试问题，按回车或点击“执行检索”"
            clearable
            @keyup.enter="runRetrievalDebug"
          />
          <div class="retrieval-controls-row">
            <el-select
              v-model="retrievalForm.scopeType"
              class="retrieval-scope-select"
              @change="handleRetrievalScopeTypeChange"
            >
              <el-option
                v-for="opt in SCOPE_TYPE_OPTIONS"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
            <el-select
              v-if="retrievalForm.scopeType !== 'GLOBAL'"
              v-model="retrievalForm.scopeId"
              filterable
              :placeholder="retrievalForm.scopeType === 'BI_DATASET' ? '选择数据集' : '选择数据源'"
              class="retrieval-target-select"
              @change="handleRetrievalScopeIdChange"
            >
              <el-option
                v-for="opt in retrievalScopeOptions"
                :key="opt.id"
                :label="opt.label"
                :value="opt.id"
              />
            </el-select>
            <el-select v-model="retrievalForm.topN" class="retrieval-topn-select">
              <el-option :value="3" label="Top 3" />
              <el-option :value="6" label="Top 6" />
              <el-option :value="10" label="Top 10" />
              <el-option :value="15" label="Top 15" />
            </el-select>
            <el-button
              type="primary"
              :loading="retrievalLoading"
              @click="runRetrievalDebug"
            >
              执行检索
            </el-button>
          </div>
        </div>

        <el-alert
          v-if="retrievalError"
          :title="retrievalError"
          type="error"
          show-icon
          closable
          @close="retrievalError = ''"
        />

        <template v-if="retrievalResult">
          <div class="retrieval-summary-banner">
            <span>检索耗时：<strong>{{ retrievalResult.latencyMs ?? 0 }} ms</strong></span>
            <span>
              入选 Prompt：<strong>{{ retrievalResult.keptChunks?.length ?? 0 }}</strong> /
              候选切片：<strong>{{ retrievalResult.allCandidates?.length ?? 0 }}</strong>
            </span>
          </div>

          <el-alert
            v-if="retrievalResult.vectorDegraded || retrievalResult.rerankDegraded"
            type="warning"
            show-icon
            :closable="false"
            :title="`检索链路降级提示：${retrievalResult.degradeReason || '部分模型未启用或调用异常，已自动降级'}`"
          />

          <el-empty
            v-if="!retrievalResult.allCandidates?.length"
            description="未召回到匹配的知识切片，请尝试更换关键词或检查知识条目索引状态"
          />

          <div v-else class="candidate-list">
            <article
              v-for="(chunk, idx) in retrievalResult.allCandidates"
              :key="chunk.chunkId || `${chunk.itemId}-${idx}`"
              class="candidate-card"
              :class="chunk.kept ? 'is-kept' : 'is-dropped'"
            >
              <header class="candidate-header">
                <div class="candidate-title-group">
                  <span class="candidate-rank">#{{ idx + 1 }}</span>
                  <el-tag size="small" effect="plain">
                    {{ itemTypeShortLabel(chunk.itemType) }}
                  </el-tag>
                  <strong class="candidate-title">{{ chunk.title }}</strong>
                  <el-tag size="small" type="info" effect="plain">
                    {{ chunk.scopeName || scopeTypeMeta(chunk.scopeType).shortLabel }}
                  </el-tag>
                </div>
                <el-tag :type="chunk.kept ? 'success' : 'info'" size="small">
                  {{ chunk.kept ? '入选 Prompt' : '阈值截断/未入选' }}
                </el-tag>
              </header>

              <pre class="candidate-text">{{ chunk.chunkText }}</pre>

              <div class="score-grid">
                <div class="score-box">
                  <span class="score-label">BM25 词法分</span>
                  <strong class="score-value">{{ formatScore(chunk.bm25Score) }}</strong>
                </div>
                <div class="score-box">
                  <span class="score-label">Embedding 向量分</span>
                  <strong class="score-value">{{ formatScore(chunk.vectorScore) }}</strong>
                </div>
                <div class="score-box">
                  <span class="score-label">RRF 融合分</span>
                  <strong class="score-value">{{ formatScore(chunk.rrfScore) }}</strong>
                </div>
                <div class="score-box">
                  <span class="score-label">Rerank 精排分</span>
                  <strong class="score-value">{{ formatScore(chunk.rerankScore) }}</strong>
                </div>
              </div>
            </article>
          </div>
        </template>
      </div>
    </el-drawer>
  </section>
</template>

<style scoped>
.askdata-knowledge-page {
  height: 100%;
  display: flex;
  flex-direction: column;
  min-height: 0;
  gap: 10px;
}

.knowledge-layout {
  display: flex;
  gap: 14px;
  flex: 1;
  min-height: 0;
}

.knowledge-main {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: 12px 14px 14px;
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
  box-shadow: var(--el-box-shadow-lighter);
}

.knowledge-tabs {
  flex: 0 0 auto;
}

.knowledge-tabs :deep(.el-tabs__header) {
  margin-bottom: 10px;
}

.knowledge-tabs :deep(.el-tabs__content) {
  display: none;
}

.filter-status {
  width: 130px;
}

.filter-scope {
  width: 135px;
}

.table-fill {
  flex: 1;
  min-height: 0;
}

.tag-list {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 4px;
}

.text-ellipsis-2 {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  line-height: 1.4;
  text-align: left;
}

.sql-snippet {
  display: block;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  padding: 2px 6px;
  border-radius: 3px;
  background: #f5f7fa;
  color: #2f4b6e;
  font-family: Consolas, 'Courier New', monospace;
  font-size: 12px;
  text-align: left;
}

.chunk-config-text {
  font-size: 12px;
  color: var(--el-text-color-regular);
}

.scope-cell {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  max-width: 100%;
}

.scope-name {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.muted-dash {
  color: var(--el-text-color-placeholder);
}

.panel-footer-pagination {
  flex: 0 0 auto;
  display: flex;
  justify-content: flex-end;
  padding-top: 10px;
  border-top: 1px solid var(--el-border-color-lighter);
}

.knowledge-main .panel-footer-pagination :deep(.el-pagination) {
  margin: 0;
}

.form-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 18px;
}

.full-width {
  width: 100%;
}

.switch-row {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 32px;
}

.switch-label {
  font-size: 13px;
  color: var(--el-text-color-regular);
}

.synonym-editor {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.synonym-input-row {
  display: flex;
  gap: 8px;
}

.synonym-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.mono-textarea :deep(.el-textarea__inner) {
  font-family: Consolas, 'Courier New', monospace;
}

.sql-test-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 8px;
  flex-wrap: wrap;
}

.sql-test-hint {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.sql-test-result {
  width: 100%;
  margin-top: 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sql-preview-table {
  width: 100%;
}

.upload-hint {
  padding: 18px 12px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.retrieval-drawer-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.retrieval-query-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
  border-radius: 6px;
  background: #f8fafc;
  border: 1px solid var(--el-border-color-lighter);
}

.retrieval-controls-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.retrieval-scope-select {
  width: 130px;
}

.retrieval-target-select {
  flex: 1;
  min-width: 180px;
}

.retrieval-topn-select {
  width: 100px;
}

.retrieval-summary-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 10px 14px;
  border-radius: 6px;
  background: #f3f7fc;
  border: 1px solid #d9e7f7;
  font-size: 13px;
  color: var(--el-text-color-regular);
}

.candidate-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.candidate-card {
  padding: 12px 14px;
  border-radius: 6px;
  border: 1px solid #d6dce5;
  background: #fff;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.candidate-card.is-kept {
  border-color: #67c23a;
  border-left: 4px solid #67c23a;
  background: #f8fdf5;
}

.candidate-card.is-dropped {
  border-color: #dcdfe6;
  border-left: 4px solid #c0c4cc;
  background: #fafafa;
  opacity: 0.9;
}

.candidate-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.candidate-title-group {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex-wrap: wrap;
}

.candidate-rank {
  font-size: 12px;
  font-weight: 700;
  color: #4f6682;
}

.candidate-title {
  font-size: 14px;
  color: var(--el-text-color-primary);
}

.candidate-text {
  margin: 0;
  padding: 10px;
  border-radius: 4px;
  background: rgba(255, 255, 255, 0.85);
  border: 1px solid #e7ecf2;
  font-family: inherit;
  font-size: 12.5px;
  line-height: 1.55;
  color: var(--el-text-color-regular);
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 200px;
  overflow: auto;
}

.score-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 8px;
}

.score-box {
  padding: 8px 10px;
  border-radius: 4px;
  background: #fff;
  border: 1px solid #e4eaf2;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.score-label {
  font-size: 11px;
  color: var(--el-text-color-secondary);
}

.score-value {
  font-size: 14px;
  font-weight: 650;
  color: var(--el-text-color-primary);
  font-variant-numeric: tabular-nums;
}

@media (max-width: 700px) {
  .askdata-knowledge-page {
    height: auto;
  }

  .knowledge-layout {
    flex-direction: column;
  }

  .filter-status,
  .filter-scope {
    width: 100%;
  }

  .table-fill {
    min-height: 300px;
  }

  .panel-footer-pagination {
    justify-content: flex-start;
    overflow-x: auto;
  }

  .form-grid {
    grid-template-columns: 1fr;
  }

  .score-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>

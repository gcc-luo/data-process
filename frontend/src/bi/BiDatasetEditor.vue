<script setup>
import { computed, inject, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import RefreshIcon from '../RefreshIcon.vue'
import { biDatasetApi } from './bi-dataset-api.js'
import {
  extractSqlParams,
  findUnionNode,
  flattenUnionNodes,
  mergeDiscoveredFields,
  nextNodeKey,
  removeUnionNode,
  resolveDatasetMode,
} from './bi-dataset-model.js'
import BiJoinCanvas from './BiJoinCanvas.vue'
import BiFieldManager from './BiFieldManager.vue'
import BiSqlEditorDialog from './BiSqlEditorDialog.vue'

const PARAM_TYPES = ['TEXT', 'NUMBER', 'TIME', 'BOOLEAN']

const props = defineProps({
  datasetId: { type: [Number, String], default: null },
  parentId: { type: [Number, String], default: null },
  folders: { type: Array, default: () => [] },
  readonly: { type: Boolean, default: false },
})

const emit = defineEmits(['back', 'saved'])
const can = inject('canPermission', () => false)

const loading = ref(false)
const saving = ref(false)
const errorMessage = ref('')

const datasetName = ref('')
const datasetDescription = ref('')
const datasetParentId = ref(null)
const union = ref(null)
const fields = ref([])
const sqlParams = ref([])

const sources = ref([])
const selectedSourceId = ref(null)
const tables = ref([])
const tablesLoading = ref(false)
const tableSearch = ref('')
const tableQuery = ref('')
const addingTableKey = ref('')
const activeParentKey = ref('')

const activeTab = ref('fields')
const sqlDialogOpen = ref(false)
const editingSqlNode = ref(null)

const previewLoading = ref(false)
const previewError = ref('')
const previewResult = ref(null)
const previewLimit = ref(100)
const previewParamValues = ref({})
const previewSearch = ref('')
const previewQuery = ref('')
const previewPage = ref(1)
const previewPageSize = ref(20)

const datasetMode = computed(() => resolveDatasetMode(union.value))

const activeParentLabel = computed(() => {
  const node = findUnionNode(union.value, activeParentKey.value) || union.value
  if (!node) return ''
  if (String(node.tableType || '').toUpperCase() === 'SQL') {
    return `SQL (${node.alias || node.nodeKey})`
  }
  return node.tableName || node.alias || node.nodeKey
})

const filteredTables = computed(() => {
  const needle = tableQuery.value.trim().toLowerCase()
  if (!needle) return tables.value
  return tables.value.filter(t => {
    const full = [t.catalog, t.schema, t.name].filter(Boolean).join('.').toLowerCase()
    return full.includes(needle)
  })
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

function tableKey(table) {
  return `${table?.catalog || ''}::${table?.schema || ''}::${table?.name || ''}`
}

function tableLabel(table) {
  return [table?.schema, table?.name].filter(Boolean).join('.') || table?.name || ''
}

function formatCell(val) {
  if (val === null || val === undefined) return 'NULL'
  if (typeof val === 'object') return JSON.stringify(val)
  return String(val)
}

function applyTableQuery() {
  tableQuery.value = tableSearch.value.trim()
}

function applyPreviewQuery() {
  previewQuery.value = previewSearch.value.trim()
  previewPage.value = 1
}

function syncPreviewParamDefaults() {
  const next = {}
  for (const p of sqlParams.value) {
    if (!p?.name) continue
    next[p.name] = Object.prototype.hasOwnProperty.call(previewParamValues.value, p.name)
      ? previewParamValues.value[p.name]
      : (p.defaultValue ?? '')
  }
  previewParamValues.value = next
}

function syncSqlParamsFromUnion(incomingParams = []) {
  const incomingMap = new Map()
  for (const p of sqlParams.value || []) {
    if (p?.name) incomingMap.set(p.name, p)
  }
  for (const p of incomingParams || []) {
    if (p?.name) incomingMap.set(p.name, p)
  }

  const orderedNames = []
  const seen = new Set()
  for (const node of flattenUnionNodes(union.value)) {
    if (String(node.tableType || '').toUpperCase() !== 'SQL') continue
    for (const name of extractSqlParams(node.sqlText)) {
      if (!seen.has(name)) {
        seen.add(name)
        orderedNames.push(name)
      }
    }
  }

  sqlParams.value = orderedNames.map(name => {
    const prev = incomingMap.get(name)
    return {
      name,
      type: PARAM_TYPES.includes(prev?.type) ? prev.type : 'TEXT',
      defaultValue: prev?.defaultValue != null ? String(prev.defaultValue) : '',
      description: prev?.description != null ? String(prev.description) : '',
    }
  })
  syncPreviewParamDefaults()
}

function mapUnionNode(node, fn) {
  if (!node) return null
  const mappedChildren = Array.isArray(node.children)
    ? node.children.map(child => mapUnionNode(child, fn)).filter(Boolean)
    : []
  return fn({ ...node, children: mappedChildren })
}

function attachChildNode(parentKey, childNode) {
  if (!union.value) {
    union.value = childNode
    activeParentKey.value = childNode.nodeKey
    return true
  }
  const targetKey = findUnionNode(union.value, parentKey) ? parentKey : union.value.nodeKey
  union.value = mapUnionNode(union.value, node => {
    if (node.nodeKey !== targetKey) return node
    return {
      ...node,
      children: [...(node.children || []), childNode],
    }
  })
  return false
}

function validateUnionJoins(node) {
  if (!node) return '请先选择数据表或添加自定义 SQL 节点'
  for (const child of node.children || []) {
    const pairs = Array.isArray(child.joinFields) ? child.joinFields : []
    if (!pairs.length || pairs.some(p => !String(p?.leftField || '').trim() || !String(p?.rightField || '').trim())) {
      const label = child.tableName || child.alias || child.nodeKey
      return `关联节点「${label}」尚未配置关联字段，请点击节点上的关联标签（如 LEFT (0)）完成配置`
    }
    const err = validateUnionJoins(child)
    if (err) return err
  }
  return ''
}

let tablesSeq = 0
let datasetSeq = 0
let previewSeq = 0

async function loadSources() {
  try {
    const rows = await biDatasetApi.sources()
    sources.value = Array.isArray(rows) ? rows : []
    if (!selectedSourceId.value && sources.value.length) {
      selectedSourceId.value = sources.value[0].id
    }
  } catch (err) {
    errorMessage.value = err?.message || '读取数据源列表失败'
  }
}

async function loadTables() {
  const seq = ++tablesSeq
  if (!selectedSourceId.value) {
    tables.value = []
    tablesLoading.value = false
    return
  }
  tablesLoading.value = true
  try {
    const rows = await biDatasetApi.tables(selectedSourceId.value)
    if (seq !== tablesSeq) return
    tables.value = Array.isArray(rows) ? rows : []
  } catch (err) {
    if (seq !== tablesSeq) return
    tables.value = []
    ElMessage.error(err?.message || '读取数据表失败')
  } finally {
    if (seq === tablesSeq) {
      tablesLoading.value = false
    }
  }
}

async function loadDataset({ preserveError = false } = {}) {
  const seq = ++datasetSeq
  previewSeq += 1
  previewLoading.value = false
  if (!preserveError) {
    errorMessage.value = ''
  }
  previewResult.value = null
  previewError.value = ''
  previewSearch.value = ''
  previewQuery.value = ''

  if (!props.datasetId) {
    loading.value = false
    datasetName.value = ''
    datasetDescription.value = ''
    datasetParentId.value = props.parentId != null ? Number(props.parentId) : null
    union.value = null
    fields.value = []
    sqlParams.value = []
    activeParentKey.value = ''
    previewParamValues.value = {}
    return
  }

  loading.value = true
  try {
    const detail = await biDatasetApi.get(props.datasetId)
    if (seq !== datasetSeq) return
    datasetName.value = detail?.name || ''
    datasetDescription.value = detail?.description || ''
    datasetParentId.value = detail?.parentId ?? null
    union.value = detail?.union || null
    fields.value = Array.isArray(detail?.fields) ? detail.fields : []
    sqlParams.value = Array.isArray(detail?.sqlParams) ? detail.sqlParams : []
    activeParentKey.value = union.value?.nodeKey || ''
    if (union.value?.sourceId) {
      selectedSourceId.value = union.value.sourceId
    }
    syncPreviewParamDefaults()
  } catch (err) {
    if (seq !== datasetSeq) return
    errorMessage.value = err?.message || '加载数据集详情失败'
  } finally {
    if (seq === datasetSeq) {
      loading.value = false
    }
  }
}

async function handleTableClick(table) {
  if (props.readonly || !selectedSourceId.value || addingTableKey.value) return
  const key = tableKey(table)
  addingTableKey.value = key
  errorMessage.value = ''
  try {
    const cols = await biDatasetApi.columns(selectedSourceId.value, {
      catalog: table.catalog || '',
      schema: table.schema || '',
      table: table.name,
    })
    const nodeKey = nextNodeKey(union.value)
    const isChild = Boolean(union.value)
    const newNode = {
      nodeKey,
      sourceId: selectedSourceId.value,
      tableType: 'DB',
      catalogName: table.catalog || null,
      schemaName: table.schema || null,
      tableName: table.name,
      sqlText: null,
      alias: nodeKey,
      joinType: isChild ? 'LEFT' : null,
      joinFields: [],
      children: [],
    }
    attachChildNode(activeParentKey.value, newNode)
    fields.value = mergeDiscoveredFields(fields.value, nodeKey, cols || [])
    if (isChild) {
      ElMessage.info(`已添加关联表「${table.name}」，请点击节点上的 LEFT (0) 配置关联字段`)
    }
  } catch (err) {
    ElMessage.error(err?.message || `读取表「${table.name}」字段失败`)
  } finally {
    addingTableKey.value = ''
  }
}

function openNewSqlDialog() {
  if (props.readonly) return
  editingSqlNode.value = null
  sqlDialogOpen.value = true
}

function handleEditSql(node) {
  if (props.readonly || !node) return
  editingSqlNode.value = { ...node }
  sqlDialogOpen.value = true
}

function mergeEditedSqlNodeFields(existingFields, nodeKey, discoveredColumns) {
  const discoveredByOrigin = new Map()
  for (const col of discoveredColumns || []) {
    if (col?.originName) {
      discoveredByOrigin.set(String(col.originName).trim().toLowerCase(), col)
    }
  }
  const retained = (existingFields || []).filter(field => {
    if (!field || field.isCalculated || field.tableNodeKey !== nodeKey) return true
    const key = String(field.originName || '').trim().toLowerCase()
    return discoveredByOrigin.has(key)
  })
  return mergeDiscoveredFields(retained, nodeKey, discoveredColumns)
}

function handleSqlConfirm(payload) {
  errorMessage.value = ''
  if (payload.nodeKey) {
    union.value = mapUnionNode(union.value, node => {
      if (node.nodeKey !== payload.nodeKey) return node
      return {
        ...node,
        sourceId: payload.sourceId,
        alias: payload.alias || node.alias || node.nodeKey,
        sqlText: payload.sqlText,
      }
    })
    fields.value = mergeEditedSqlNodeFields(fields.value, payload.nodeKey, payload.fields)
  } else {
    const nodeKey = nextNodeKey(union.value)
    const isChild = Boolean(union.value)
    const newNode = {
      nodeKey,
      sourceId: payload.sourceId,
      tableType: 'SQL',
      catalogName: null,
      schemaName: null,
      tableName: null,
      sqlText: payload.sqlText,
      alias: payload.alias || nodeKey,
      joinType: isChild ? 'LEFT' : null,
      joinFields: [],
      children: [],
    }
    attachChildNode(activeParentKey.value, newNode)
    fields.value = mergeDiscoveredFields(fields.value, nodeKey, payload.fields)
    if (isChild) {
      ElMessage.info(`已添加 SQL 关联节点「${newNode.alias}」，请点击节点上的 LEFT (0) 配置关联字段`)
    }
  }
  syncSqlParamsFromUnion(payload.sqlParams)
}

function handleRemoveNode(nodeKey) {
  union.value = removeUnionNode(union.value, nodeKey)
  const remainingKeys = new Set(flattenUnionNodes(union.value).map(n => n.nodeKey))
  fields.value = (fields.value || []).filter(f => {
    if (!f) return false
    if (f.isCalculated) return true
    return remainingKeys.has(f.tableNodeKey)
  })
  if (!remainingKeys.has(activeParentKey.value)) {
    activeParentKey.value = union.value?.nodeKey || ''
  }
  syncSqlParamsFromUnion()
}

function handleUpdateJoin({ nodeKey, joinType, joinFields }) {
  union.value = mapUnionNode(union.value, node => {
    if (node.nodeKey !== nodeKey) return node
    return {
      ...node,
      joinType,
      joinFields,
    }
  })
}

function handleSelectParent(nodeKey) {
  activeParentKey.value = nodeKey
}

async function runPreview() {
  previewError.value = ''
  if (!union.value) {
    previewError.value = '请先选择数据表或添加自定义 SQL 节点'
    activeTab.value = 'preview'
    return
  }
  const joinErr = validateUnionJoins(union.value)
  if (joinErr) {
    previewError.value = joinErr
    activeTab.value = 'preview'
    return
  }
  if (!fields.value.some(f => f && f.checked)) {
    previewError.value = '请至少勾选一个输出字段后再预览'
    activeTab.value = 'preview'
    return
  }

  const seq = ++previewSeq
  activeTab.value = 'preview'
  previewLoading.value = true
  try {
    const res = await biDatasetApi.preview({
      union: union.value,
      sqlParams: sqlParams.value,
      fields: fields.value,
      paramValues: previewParamValues.value,
      limit: previewLimit.value,
    })
    if (seq !== previewSeq) return
    previewResult.value = res || { columns: [], rows: [], totalElapsedMs: 0, executedMode: datasetMode.value }
    previewPage.value = 1
  } catch (err) {
    if (seq !== previewSeq) return
    previewError.value = err?.message || '预览查询失败'
  } finally {
    if (seq === previewSeq) {
      previewLoading.value = false
    }
  }
}

async function handleSave() {
  if (props.readonly || saving.value) return
  errorMessage.value = ''

  const cleanName = datasetName.value.trim()
  if (!cleanName) {
    errorMessage.value = '请输入数据集名称'
    return
  }
  if (!union.value) {
    errorMessage.value = '请至少选择一个数据表或添加自定义 SQL 节点'
    return
  }
  const joinErr = validateUnionJoins(union.value)
  if (joinErr) {
    errorMessage.value = joinErr
    return
  }
  if (!fields.value.length) {
    errorMessage.value = '数据集至少需要包含一个字段'
    return
  }
  if (!fields.value.some(f => f && f.checked)) {
    errorMessage.value = '请至少勾选一个输出字段'
    return
  }

  const seenDisplay = new Set()
  for (const f of fields.value) {
    const display = String(f?.displayName || f?.originName || '').trim()
    if (!display) {
      errorMessage.value = '字段展示名称不能为空'
      return
    }
    if (seenDisplay.has(display)) {
      errorMessage.value = `字段展示名称重复: ${display}`
      return
    }
    seenDisplay.add(display)
  }

  const payload = {
    parentId: datasetParentId.value ?? null,
    name: cleanName,
    description: datasetDescription.value.trim(),
    union: union.value,
    sqlParams: sqlParams.value,
    fields: fields.value.map((f, idx) => ({
      id: f.id ?? null,
      tableNodeKey: f.isCalculated ? (f.tableNodeKey || null) : f.tableNodeKey,
      originName: f.originName,
      displayName: String(f.displayName || f.originName || '').trim(),
      dataType: f.dataType || 'TEXT',
      fieldGroup: f.fieldGroup || 'DIMENSION',
      isCalculated: Boolean(f.isCalculated),
      expression: f.isCalculated ? f.expression : null,
      checked: Boolean(f.checked),
      sortOrder: Number.isFinite(f.sortOrder) ? f.sortOrder : idx,
    })),
  }

  saving.value = true
  try {
    if (props.datasetId) {
      await biDatasetApi.update(props.datasetId, payload)
      ElMessage.success('数据集已保存')
      emit('saved', { id: Number(props.datasetId), isNew: false })
    } else {
      const created = await biDatasetApi.create(payload)
      ElMessage.success('数据集已创建')
      emit('saved', { id: created?.id ?? null, isNew: true })
    }
  } catch (err) {
    errorMessage.value = err?.message || '保存数据集失败'
  } finally {
    saving.value = false
  }
}

watch(selectedSourceId, () => {
  tableSearch.value = ''
  tableQuery.value = ''
  void loadTables()
})

watch(
  () => props.datasetId,
  () => {
    void loadDataset()
  }
)

onMounted(async () => {
  await loadSources()
  await loadDataset({ preserveError: true })
})
</script>

<template>
  <section class="bi-dataset-editor" v-loading="loading">
    <div class="editor-header">
      <div class="header-left">
        <el-button @click="emit('back')">返回</el-button>
        <el-input
          v-model="datasetName"
          :disabled="readonly"
          maxlength="160"
          placeholder="请输入数据集名称"
          class="name-input"
        />
        <el-select
          v-model="datasetParentId"
          :disabled="readonly"
          clearable
          filterable
          placeholder="所属目录（默认根目录）"
          class="folder-select"
        >
          <el-option
            v-for="folder in folders"
            :key="folder.id"
            :label="folder.label"
            :value="folder.id"
          />
        </el-select>
        <el-tag :type="datasetMode === 'FEDERATED' ? 'warning' : 'success'" effect="light">
          {{ datasetMode === 'FEDERATED' ? '跨源联邦（Calcite）' : '单源直连（下推）' }}
        </el-tag>
      </div>

      <div class="header-actions">
        <el-button
          v-if="can('bi.dataset.preview')"
          :loading="previewLoading"
          @click="runPreview"
        >
          预览数据
        </el-button>
        <el-button
          v-if="!readonly"
          type="primary"
          :loading="saving"
          @click="handleSave"
        >
          保存
        </el-button>
      </div>
    </div>

    <div class="editor-desc-row">
      <el-input
        v-model="datasetDescription"
        :disabled="readonly"
        maxlength="1000"
        placeholder="数据集描述（可选）"
        clearable
      />
    </div>

    <el-alert
      v-if="errorMessage"
      :title="errorMessage"
      type="error"
      show-icon
      closable
      class="editor-alert"
      @close="errorMessage = ''"
    />

    <div class="editor-body">
      <aside class="source-sidebar">
        <div class="sidebar-section">
          <div class="sidebar-label">数据源</div>
          <el-select
            v-model="selectedSourceId"
            filterable
            placeholder="选择数据源"
            class="full-width"
          >
            <el-option
              v-for="src in sources"
              :key="src.id"
              :label="`${src.name} (${src.type})`"
              :value="src.id"
            />
          </el-select>
        </div>

        <div class="sidebar-actions">
          <el-button
            v-if="!readonly"
            type="primary"
            plain
            class="full-width"
            @click="openNewSqlDialog"
          >
            + 自定义 SQL
          </el-button>
        </div>

        <div class="table-search-row">
          <el-input
            v-model="tableSearch"
            placeholder="搜索数据表"
            clearable
            @keyup.enter="applyTableQuery"
            @clear="applyTableQuery"
          />
          <el-button type="primary" @click="applyTableQuery">查询</el-button>
          <el-button
            class="refresh-button"
            title="刷新表列表"
            aria-label="刷新表列表"
            @click="loadTables"
          >
            <RefreshIcon />
          </el-button>
        </div>

        <div class="table-list-scroll" v-loading="tablesLoading">
          <div v-if="!filteredTables.length" class="table-empty">
            {{ selectedSourceId ? '暂无匹配数据表' : '请先选择数据源' }}
          </div>
          <button
            v-for="table in filteredTables"
            :key="tableKey(table)"
            type="button"
            class="table-item"
            :disabled="readonly || addingTableKey === tableKey(table)"
            :title="tableLabel(table)"
            @click="handleTableClick(table)"
          >
            <span class="table-name">{{ tableLabel(table) }}</span>
            <span class="table-add-hint">
              {{ addingTableKey === tableKey(table) ? '读取中…' : '+ 添加' }}
            </span>
          </button>
        </div>
      </aside>

      <div class="editor-workspace">
        <div class="canvas-card">
          <div class="canvas-card-head">
            <span class="canvas-title">数据关联画布</span>
            <span v-if="activeParentLabel" class="active-parent-hint">
              当前挂载父节点：<strong>{{ activeParentLabel }}</strong>
            </span>
          </div>
          <BiJoinCanvas
            :union="union"
            :fields="fields"
            :sources="sources"
            :readonly="readonly"
            :active-parent-key="activeParentKey"
            @remove-node="handleRemoveNode"
            @edit-sql="handleEditSql"
            @update-join="handleUpdateJoin"
            @select-parent="handleSelectParent"
          />
        </div>

        <div class="editor-tabs-card">
          <el-tabs v-model="activeTab" class="editor-tabs">
            <el-tab-pane label="字段管理" name="fields">
              <div class="tab-scroll-body">
                <BiFieldManager v-model:fields="fields" :readonly="readonly" />
              </div>
            </el-tab-pane>

            <el-tab-pane label="数据预览" name="preview">
              <div class="preview-tab-body">
                <div v-if="sqlParams.length" class="param-inputs-bar">
                  <span class="param-bar-title">SQL 参数值：</span>
                  <div v-for="p in sqlParams" :key="p.name" class="param-input-item">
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
                    点击右上角「预览数据」或「刷新」执行实时数据预览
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

            <el-tab-pane v-if="sqlParams.length" label="SQL 参数" name="params">
              <div class="tab-scroll-body">
                <el-table :data="sqlParams" border empty-text="暂无 SQL 参数">
                  <el-table-column prop="name" label="参数名" min-width="140">
                    <template #default="{ row }">
                      <code>{{ row.name }}</code>
                    </template>
                  </el-table-column>
                  <el-table-column label="类型" width="150">
                    <template #default="{ row }">
                      <el-select v-model="row.type" :disabled="readonly" size="small">
                        <el-option v-for="t in PARAM_TYPES" :key="t" :label="t" :value="t" />
                      </el-select>
                    </template>
                  </el-table-column>
                  <el-table-column label="默认值" min-width="180">
                    <template #default="{ row }">
                      <el-input v-model="row.defaultValue" :disabled="readonly" size="small" />
                    </template>
                  </el-table-column>
                  <el-table-column label="说明" min-width="200">
                    <template #default="{ row }">
                      <el-input v-model="row.description" :disabled="readonly" size="small" />
                    </template>
                  </el-table-column>
                </el-table>
              </div>
            </el-tab-pane>
          </el-tabs>
        </div>
      </div>
    </div>

    <BiSqlEditorDialog
      v-model="sqlDialogOpen"
      :sources="sources"
      :initial-node="editingSqlNode"
      :initial-params="sqlParams"
      @confirm="handleSqlConfirm"
    />
  </section>
</template>

<style scoped>
.bi-dataset-editor {
  height: 100%;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.editor-header {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  min-height: 52px;
  padding: 10px 14px;
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 5px;
}

.editor-header :deep(.el-button) {
  height: 32px;
  min-height: 32px;
  border-radius: 8px;
  padding: 0 12px;
  font-size: 12px;
}

.header-left {
  display: flex;
  align-items: center;
  gap: 10px;
  flex: 1;
  min-width: 0;
  flex-wrap: wrap;
}

.name-input {
  width: min(240px, 100%);
}

.folder-select {
  width: min(200px, 100%);
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.editor-desc-row {
  flex: 0 0 auto;
}

.editor-alert {
  flex: 0 0 auto;
}

.editor-body {
  flex: 1;
  min-height: 0;
  display: flex;
  gap: 14px;
}

.source-sidebar {
  flex: 0 0 280px;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
  background: #fff;
  border: 1px solid #e0e8f1;
  border-radius: 5px;
}

.sidebar-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.sidebar-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--el-text-color-secondary);
}

.full-width {
  width: 100%;
}

.table-search-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

.table-search-row .el-input {
  flex: 1;
  min-width: 0;
}

.table-list-scroll {
  flex: 1;
  min-height: 0;
  overflow: auto;
  display: flex;
  flex-direction: column;
  gap: 4px;
  border-top: 1px solid #eef2f6;
  padding-top: 8px;
}

.table-empty {
  padding: 20px 8px;
  text-align: center;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.table-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  padding: 7px 10px;
  border: 1px solid transparent;
  border-radius: 4px;
  background: #f8fafd;
  color: var(--el-text-color-primary);
  text-align: left;
  font-size: 13px;
  cursor: pointer;
  transition: background-color 0.15s ease, border-color 0.15s ease;
}

.table-item:hover:not(:disabled) {
  background: #eef5ff;
  border-color: #c6e2ff;
}

.table-item:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.table-name {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.table-add-hint {
  flex-shrink: 0;
  font-size: 11px;
  color: var(--el-color-primary);
}

.editor-workspace {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.canvas-card {
  flex: 0 0 auto;
  max-height: 240px;
  overflow: auto;
  padding: 12px 14px;
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 5px;
}

.canvas-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.canvas-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.active-parent-hint {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.editor-tabs-card {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: #fff;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 5px;
  padding: 8px 14px 12px;
}

.editor-tabs {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.bi-dataset-editor :deep(.el-tabs__content) {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.bi-dataset-editor .editor-tabs :deep(.el-tabs__content > .el-tab-pane) {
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
  min-height: 140px;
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

.editor-workspace .preview-tab-body .panel-footer-pagination :deep(.el-pagination) {
  margin: 0;
}

@media (max-width: 700px) {
  .bi-dataset-editor {
    height: auto;
  }

  .editor-body {
    flex-direction: column;
  }

  .source-sidebar {
    flex: 0 0 auto;
    max-height: 280px;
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

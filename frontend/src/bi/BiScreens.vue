<script setup>
import { computed, inject, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import BiCatalogTree from './BiCatalogTree.vue'
import { biScreenApi } from './bi-screen-api.js'
import { biShareApi } from './bi-share-api.js'
import { collectScreenExportSheets, exportElementToPdf, exportElementToPng } from './bi-export.js'
import { createPage, defaultScreenConfig } from './bi-screen-model.js'
import { exportTemplate, instantiateScreenFromTemplate } from './bi-template.js'
import BiScreenEditor from './BiScreenEditor.vue'
import BiShareDialog from './BiShareDialog.vue'
import BiTemplateDialog from './BiTemplateDialog.vue'
import { clearPageContext, onUiAction, reportPageContext } from '../agent/agent-bridge.js'

const can = inject('canPermission', () => false)
const rootActions = computed(() => can('bi.screen.create')
  ? [{ key: 'create-folder', label: '新增目录', icon: 'folder-add' }]
  : [])
const folderActions = computed(() => [
  ...(can('bi.screen.create') ? [
    { key: 'create-child', label: '新增子目录', icon: 'folder-add' },
  ] : []),
  ...(can('bi.screen.update') ? [
    { key: 'rename', label: '重命名', icon: 'rename', separatorBefore: can('bi.screen.create') },
  ] : []),
  ...(can('bi.screen.delete') ? [
    { key: 'delete', label: '删除', icon: 'delete', danger: true, separatorBefore: !can('bi.screen.update') && can('bi.screen.create') },
  ] : []),
])
const screenActions = computed(() => [
  ...(can('bi.screen.update') ? [
    { key: 'rename-screen', label: '重命名', icon: 'rename' },
  ] : []),
  ...(can('bi.screen.delete') ? [
    { key: 'delete-screen', label: '删除', icon: 'delete', danger: true, separatorBefore: can('bi.screen.update') },
  ] : []),
])

const rows = ref([])
const treeLoading = ref(false)
const treeSearch = ref('')
const pageError = ref('')
const current = ref(null)
const selectedNodeKey = ref(0)
const selectedFolder = ref({ id: 0, parentId: null })
const editMode = ref(false)
const isEditing = computed(() => Boolean(editMode.value && current.value && can('bi.screen.update')))
const viewerKey = ref(0)
const editor = ref(null)
const templateDialog = ref(false)
const shareDialog = ref(false)
const exporting = ref(false)

async function handleExport(kind) {
  const target = current.value
  const el = editor.value?.getExportElement?.()
  const snap = editor.value?.getExportSnapshot?.()
  if (!target || !el || !snap) {
    ElMessage.warning('请先发布或打开大屏预览后再导出')
    return
  }
  exporting.value = true
  try {
    if (kind === 'excel') {
      const sheets = collectScreenExportSheets(snap)
      if (!sheets.length) {
        ElMessage.warning('当前大屏页面没有可导出的图表或动态指标数据集')
        return
      }
      await biShareApi.downloadExcelExport({
        url: '/api/bi/screens/export/excel',
        payload: { title: target.name, sheets },
        filename: target.name,
      })
      ElMessage.success('已导出 Excel')
      return
    }
    const opts = snap?.config ? { width: snap.config.width, height: snap.config.height, resetTransform: true } : {}
    if (kind === 'png') {
      await exportElementToPng(el, target.name, opts)
      ElMessage.success('已导出 PNG 图片')
    } else if (kind === 'pdf') {
      await exportElementToPdf(el, target.name, opts)
      ElMessage.success('已导出 PDF 文档')
    }
  } catch (error) {
    ElMessage.error(error?.message || '导出失败')
  } finally {
    exporting.value = false
  }
}

function buildTree(parentId = null) {
  return rows.value
    .filter(r => (r.parentId ?? null) === parentId)
    .sort((a, b) => a.sortOrder - b.sortOrder || a.name.localeCompare(b.name))
    .map(r => ({ ...r, children: r.nodeType === 'FOLDER' ? buildTree(r.id) : [] }))
}
const treeData = computed(() => buildTree())

const isScreenNode = node => node && node.nodeType !== 'FOLDER' && node.screenId

async function loadTree() {
  if (!can('bi.screen.read')) return
  pageError.value = ''
  treeLoading.value = true
  try {
    rows.value = (await biScreenApi.tree()) || []
    if (current.value) {
      current.value = rows.value.find(r => r.screenId === current.value.screenId) || null
      if (current.value) selectedNodeKey.value = current.value.id
    }
    if (!current.value) {
      const folder = rows.value.find(r => r.id === selectedFolder.value?.id && r.nodeType === 'FOLDER')
      selectedFolder.value = folder || { id: 0, parentId: null }
      selectedNodeKey.value = folder?.id ?? 0
    }
  } catch (error) {
    pageError.value = error?.message || '加载大屏目录失败'
  } finally {
    treeLoading.value = false
  }
}

async function confirmLeave() {
  return !editMode.value || await editor.value?.confirmLeave() !== false
}

defineExpose({ confirmLeave })

async function onNodeClick(data) {
  if (!(await confirmLeave())) return
  editMode.value = false
  selectedNodeKey.value = data.id
  if (isScreenNode(data)) {
    current.value = data
    selectedFolder.value = data
    viewerKey.value++
  } else {
    current.value = null
    selectedFolder.value = data
  }
}

function runDirectoryAction(action, node) {
  if (action === 'create-folder' || action === 'create-child') {
    void createFolder(node.nodeType === 'ROOT' ? null : node.id)
  } else if (action === 'rename') {
    void renameFolder(node)
  } else if (action === 'delete') {
    void deleteFolder(node)
  } else if (action === 'rename-screen') {
    void renameScreen(node)
  } else if (action === 'delete-screen') {
    void deleteScreen(node)
  }
}


function targetParentId() {
  if (current.value) return current.value.parentId ?? null
  return selectedFolder.value?.id || null
}

async function promptName(title, value = '') {
  try {
    const { value: name } = await ElMessageBox.prompt('请输入名称', title, {
      inputValue: value, confirmButtonText: '确定', cancelButtonText: '取消',
      inputValidator: v => (v?.trim() && v.trim().length <= 128 ? true : '请输入 1–128 字的名称'),
    })
    return name.trim()
  } catch { return null }
}

async function createFolder(parentId) {
  const name = await promptName('新增目录')
  if (!name) return
  try {
    await biScreenApi.createFolder({ parentId, name })
    ElMessage.success('目录已创建')
    await loadTree()
  } catch (error) { ElMessage.error(error?.message || '创建目录失败') }
}

async function renameFolder(data) {
  const name = await promptName('重命名目录', data.name)
  if (!name) return
  try {
    await biScreenApi.updateFolder(data.id, { parentId: data.parentId ?? null, name })
    ElMessage.success('目录已重命名')
    await loadTree()
  } catch (error) { ElMessage.error(error?.message || '重命名失败') }
}

async function deleteFolder(data) {
  try {
    await ElMessageBox.confirm(`确定删除目录“${data.name}”吗？仅空目录可以删除。`, `删除目录`, {
      type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消',
    })
  } catch { return }
  try {
    await biScreenApi.deleteFolder(data.id)
    ElMessage.success('目录已删除')
    await loadTree()
  } catch (error) { ElMessage.error(error?.message || '删除目录失败') }
}

async function createScreen() {
  const name = await promptName('新增大屏')
  if (!name) return
  try {
    const created = await biScreenApi.create({
      parentId: targetParentId(), name, description: '', config: defaultScreenConfig(), pages: [createPage(1)],
    })
    ElMessage.success('大屏已创建')
    treeSearch.value = ''
    await loadTree()
    current.value = rows.value.find(r => r.screenId === created.id) || null
    selectedNodeKey.value = current.value?.id ?? 0
    editMode.value = Boolean(current.value && can('bi.screen.update'))
    viewerKey.value++
  } catch (error) { ElMessage.error(error?.message || '创建大屏失败') }
}

async function createScreenFromTemplate(tpl) {
  const name = await promptName('从模板创建大屏', tpl.name)
  if (!name) return
  try {
    const payload = instantiateScreenFromTemplate(tpl, name)
    // Filter out any unbound chart items whose datasetId is missing so backend save passes cleanly
    for (const p of payload.pages) {
      p.items = (p.items || []).filter(it => it.type !== 'chart' || (it.chart?.datasetId && it.chart.datasetId > 0))
    }
    const created = await biScreenApi.create({ parentId: targetParentId(), ...payload })
    ElMessage.success('已按模板创建大屏')
    treeSearch.value = ''
    await loadTree()
    current.value = rows.value.find(r => r.screenId === created.id) || null
    selectedNodeKey.value = current.value?.id ?? 0
    editMode.value = Boolean(current.value && can('bi.screen.update'))
    viewerKey.value++
  } catch (error) { ElMessage.error(error?.message || '从模板创建大屏失败') }
}

async function exportScreenTemplate(target = current.value) {
  if (!target?.screenId) return
  try {
    const detail = await biScreenApi.get(target.screenId)
    const tpl = exportTemplate('screen', detail)
    const blob = new Blob([JSON.stringify(tpl, null, 2)], { type: 'application/json;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `${detail.name || 'screen'}.bi-template.json`
    a.click()
    URL.revokeObjectURL(url)
    ElMessage.success('大屏模板已导出')
  } catch (error) { ElMessage.error(error?.message || '导出模板失败') }
}

async function renameScreen(target = current.value) {
  if (!target?.screenId) return
  const name = await promptName('重命名大屏', target.name)
  if (!name || name === target.name) return
  try {
    const detail = await biScreenApi.get(target.screenId)
    await biScreenApi.update(target.screenId, {
      parentId: detail.parentId,
      name,
      description: detail.description,
      config: detail.config,
      pages: detail.pages,
    })
    ElMessage.success('大屏已重命名')
    await loadTree()
    if (current.value?.screenId === target.screenId) viewerKey.value++
  } catch (error) { ElMessage.error(error?.message || '重命名大屏失败') }
}

async function deleteScreen(target = current.value) {
  if (!target?.screenId) return
  try {
    await ElMessageBox.confirm(`确定删除大屏“${target.name}”吗？其页面与组件配置将一并删除，且无法恢复。`, `删除大屏`, {
      type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消',
    })
  } catch { return }
  try {
    await biScreenApi.remove(target.screenId)
    ElMessage.success('大屏已删除')
    if (current.value?.screenId === target.screenId) current.value = null
    await loadTree()
  } catch (error) { ElMessage.error(error?.message || '删除失败') }
}

async function setPublished(publishing) {
  const target = current.value
  if (!target) return
  const action = publishing ? '发布大屏' : '撤回大屏'
  const message = publishing
    ? `将“${target.name}”最近保存的草稿设为发布版本？`
    : `撤回“${target.name}”后将停止投屏访问，并保留草稿。`
  try {
    await ElMessageBox.confirm(message, action, {
      type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消',
    })
  } catch { return }
  try {
    if (publishing) await biScreenApi.publish(target.screenId)
    else await biScreenApi.unpublish(target.screenId)
    ElMessage.success(publishing ? '已发布' : '已撤回')
    await loadTree()
    viewerKey.value++
  } catch (error) { ElMessage.error(error?.message || '操作失败') }
}

function onEditorClose() { editMode.value = false; viewerKey.value++ }
function onSaved() { loadTree() }

function syncPageContext() {
  if (current.value?.screenId) {
    reportPageContext({
      page: 'bi-screens',
      screenId: current.value.screenId,
      label: current.value.name || 'BI 大屏',
    })
  } else {
    reportPageContext({ page: 'bi-screens', label: 'BI 大屏' })
  }
}

watch(() => [current.value?.screenId, current.value?.name], syncPageContext)

let offAgentUiAction = null
onMounted(() => {
  void loadTree()
  syncPageContext()
  offAgentUiAction = onUiAction(async action => {
    if (action?.type !== 'refresh' || action?.target !== 'bi-screen') return
    await loadTree()
    const isEditingTarget =
      editMode.value &&
      (action.id === undefined ||
        action.id === null ||
        String(current.value?.screenId) === String(action.id))
    if (isEditingTarget) {
      ElMessage.info('AI 已更新大屏数据，退出编辑后可查看最新内容')
      return
    }
    if (action.id !== undefined && action.id !== null) {
      const matched = rows.value.find(r => String(r.screenId) === String(action.id))
      if (matched) {
        current.value = matched
        selectedNodeKey.value = matched.id
        selectedFolder.value = matched
        viewerKey.value++
      }
    } else if (current.value) {
      viewerKey.value++
    }
  })
})

onBeforeUnmount(() => {
  offAgentUiAction?.()
  clearPageContext('bi-screens')
})
</script>

<template>
  <section class="bi-page bi-screens-page">
    <el-alert v-if="pageError" :title="pageError" type="error" show-icon closable class="page-alert" @close="pageError = ''" />
    <div v-if="isEditing" class="dash-stage">
      <BiScreenEditor ref="editor" :key="`${current.screenId}-edit-${viewerKey}`" :screen-id="current.screenId"
        :published="current.status === 'PUBLISHED'" :can-edit="can('bi.screen.update')" mode="edit"
        @close="onEditorClose" @edit="editMode = true" @saved="onSaved" />
    </div>
    <div v-else class="bi-dash-layout">
      <BiCatalogTree
        :items="treeData"
        root-label="大屏目录"
        v-model:search="treeSearch"
        :selected-key="selectedNodeKey"
        :root-actions="rootActions"
        :folder-actions="folderActions"
        :item-actions="screenActions"
        empty-text="暂无大屏"
        :loading="treeLoading"
        @select="onNodeClick"
        @action="runDirectoryAction"
      >
        <template #badge="{ data }">
            <el-tag size="small" effect="plain" :type="data.status === 'PUBLISHED' ? 'success' : 'info'">
              {{ data.status === 'PUBLISHED' ? '已发布' : '草稿' }}
            </el-tag>
        </template>
      </BiCatalogTree>

      <div class="bi-main-panel">
        <div class="toolbar list-query-toolbar">
          <div class="list-query-actions">
            <el-button v-if="can('bi.screen.create')" type="primary" :disabled="editMode" @click="createScreen">新增</el-button>
            <el-button v-if="can('bi.screen.create')" :disabled="editMode" @click="templateDialog = true">从模板新增</el-button>
            <template v-if="current && !editMode">
              <el-button v-if="can('bi.screen.update')" @click="renameScreen(current)">重命名</el-button>
              <el-button @click="exportScreenTemplate(current)">导出模板</el-button>
              <el-dropdown trigger="click" :disabled="exporting" @command="handleExport">
                <el-button :loading="exporting">导出</el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <el-dropdown-item command="png">导出 PNG</el-dropdown-item>
                    <el-dropdown-item command="pdf">导出 PDF</el-dropdown-item>
                    <el-dropdown-item command="excel">导出 Excel</el-dropdown-item>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
              <el-button v-if="can('bi.screen.publish')" @click="shareDialog = true">分享</el-button>
              <el-button v-if="can('bi.screen.publish')" @click="setPublished(true)">{{ current.status === 'PUBLISHED' ? '发布更新' : '发布' }}</el-button>
              <el-button v-if="can('bi.screen.publish') && current.status === 'PUBLISHED'" @click="setPublished(false)">撤回发布</el-button>
              <el-button v-if="can('bi.screen.delete')" type="danger" plain @click="deleteScreen(current)">删除</el-button>
            </template>
          </div>
        </div>
        <template v-if="current">
          <div class="dash-stage">
            <BiScreenEditor ref="editor" :key="`${current.screenId}-view-${viewerKey}`" :screen-id="current.screenId" :published="current.status === 'PUBLISHED'" :can-edit="can('bi.screen.update')"
              mode="view" @close="onEditorClose" @edit="editMode = true" @saved="onSaved" />
          </div>
        </template>
        <div v-else class="empty-panel">
          <div class="empty-state">
            <div class="empty-title">请选择或新增大屏</div>
            <p class="empty-desc">在左侧目录选择大屏查看，或点击“新增”创建。</p>
          </div>
        </div>
      </div>
    </div>
    <BiTemplateDialog v-model="templateDialog" kind="screen" @apply="createScreenFromTemplate" />
    <BiShareDialog v-if="current" v-model="shareDialog" resource-type="SCREEN"
      :resource-id="current.screenId" :resource-name="current.name" :published="current.status === 'PUBLISHED'" />
  </section>
</template>

<style scoped>
.bi-screens-page { height: 100%; display: flex; flex-direction: column; min-height: 0; gap: 10px; }
.bi-dash-layout { display: flex; gap: 14px; flex: 1; min-height: 0; }
.bi-main-panel { flex: 1; min-width: 0; min-height: 0; display: flex; flex-direction: column; gap: 8px; }
.dash-stage { flex: 1; min-height: 0; border: 1px solid var(--el-border-color-lighter); border-radius: 5px; overflow: hidden; }
.empty-panel { flex: 1; min-height: 0; display: flex; padding: 14px; background: #fff; border: 1px solid var(--el-border-color-lighter); border-radius: 5px; }
.empty-state { flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center; text-align: center; border: 1px dashed var(--el-border-color); border-radius: 5px; background: #fafcff; }
.empty-title { font-size: 15px; font-weight: 600; margin-bottom: 8px; }
.empty-desc { margin: 0; font-size: 13px; color: var(--el-text-color-secondary); }

@media (max-width: 900px) {
  .bi-dash-layout { flex-direction: column; }
  .dash-stage { min-height: 420px; }
  .bi-directory-pane { flex: none; width: 100%; max-height: 240px; }
}
</style>

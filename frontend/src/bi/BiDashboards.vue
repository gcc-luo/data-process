<script setup>
import { computed, inject, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import BiCatalogTree from './BiCatalogTree.vue'
import { biDashboardApi } from './bi-dashboard-api.js'
import { biShareApi } from './bi-share-api.js'
import { collectDashboardExportSheets, exportElementToPdf, exportElementToPng } from './bi-export.js'
import { exportTemplate } from './bi-template.js'
import BiDashboardEditor from './BiDashboardEditor.vue'
import BiShareDialog from './BiShareDialog.vue'
import BiTemplateDialog from './BiTemplateDialog.vue'

const can = inject('canPermission', () => false)
const rootActions = computed(() => can('bi.dashboard.create')
  ? [{ key: 'create-folder', label: '新增目录', icon: 'folder-add' }]
  : [])
const folderActions = computed(() => [
  ...(can('bi.dashboard.create') ? [
    { key: 'create-child', label: '新增子目录', icon: 'folder-add' },
  ] : []),
  ...(can('bi.dashboard.update') ? [
    { key: 'rename', label: '重命名', icon: 'rename', separatorBefore: can('bi.dashboard.create') },
  ] : []),
  ...(can('bi.dashboard.delete') ? [
    { key: 'delete', label: '删除', icon: 'delete', danger: true, separatorBefore: !can('bi.dashboard.update') && can('bi.dashboard.create') },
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
const viewerKey = ref(0)
const templateDialog = ref(false)
const dashEditor = ref(null)
const shareDialog = ref(false)
const exporting = ref(false)

async function handleExport(kind) {
  const target = current.value
  const el = dashEditor.value?.getExportElement?.()
  const snap = dashEditor.value?.getExportSnapshot?.()
  if (!target || !el || !snap) {
    ElMessage.warning('请先加载仪表板后再导出')
    return
  }
  exporting.value = true
  try {
    if (kind === 'excel') {
      const sheets = collectDashboardExportSheets(snap)
      if (!sheets.length) {
        ElMessage.warning('当前仪表板没有可导出的图表')
        return
      }
      await biShareApi.downloadExcelExport({
        url: '/api/bi/charts/export/excel',
        payload: { title: target.name, sheets },
        filename: target.name,
      })
      ElMessage.success('已导出 Excel')
      return
    }
    if (kind === 'png') {
      await exportElementToPng(el, target.name)
      ElMessage.success('已导出 PNG 图片')
    } else if (kind === 'pdf') {
      await exportElementToPdf(el, target.name)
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

const isDashboardNode = node => node && node.nodeType !== 'FOLDER' && node.dashboardId

async function loadTree() {
  if (!can('bi.dashboard.read')) return
  treeLoading.value = true
  try {
    rows.value = (await biDashboardApi.tree()) || []
    if (current.value) {
      current.value = rows.value.find(r => r.dashboardId === current.value.dashboardId) || null
      if (current.value) selectedNodeKey.value = current.value.id
    }
    if (!current.value) {
      const folder = rows.value.find(r => r.id === selectedFolder.value?.id && r.nodeType === 'FOLDER')
      selectedFolder.value = folder || { id: 0, parentId: null }
      selectedNodeKey.value = folder?.id ?? 0
    }
  } catch (error) {
    pageError.value = error?.message || '加载仪表板目录失败'
  } finally {
    treeLoading.value = false
  }
}

function onNodeClick(data) {
  selectedNodeKey.value = data.id
  if (isDashboardNode(data)) {
    editMode.value = false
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
      inputValidator: v => (v && v.trim() ? true : '名称不能为空'),
    })
    return name.trim()
  } catch { return null }
}

async function createFolder(parentId) {
  const name = await promptName('新增目录')
  if (!name) return
  try {
    await biDashboardApi.createFolder({ parentId, name })
    ElMessage.success('目录已创建')
    await loadTree()
  } catch (error) { ElMessage.error(error?.message || '创建目录失败') }
}

async function renameFolder(data) {
  const name = await promptName('重命名目录', data.name)
  if (!name) return
  try {
    await biDashboardApi.updateFolder(data.id, { parentId: data.parentId ?? null, name })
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
    await biDashboardApi.deleteFolder(data.id)
    ElMessage.success('目录已删除')
    await loadTree()
  } catch (error) { ElMessage.error(error?.message || '删除目录失败') }
}

async function createDashboard() {
  const name = await promptName('新增仪表板')
  if (!name) return
  try {
    const created = await biDashboardApi.create({
      parentId: targetParentId(), name, description: '', canvasStyle: { theme: 'light', backgroundColor: '#f5f7fb', linkages: [] }, layout: [],
    })
    ElMessage.success('仪表板已创建')
    treeSearch.value = ''
    await loadTree()
    current.value = rows.value.find(r => r.dashboardId === created.id) || null
    selectedNodeKey.value = current.value?.id ?? 0
    editMode.value = true
    viewerKey.value++
  } catch (error) { ElMessage.error(error?.message || '创建仪表板失败') }
}

async function createDashboardFromTemplate(tpl) {
  const name = await promptName('从模板创建仪表板', tpl.name)
  if (!name) return
  try {
    const safeLayout = (tpl.layout || []).filter(it => it.type !== 'chart')
    const created = await biDashboardApi.create({
      parentId: targetParentId(),
      name,
      description: tpl.description || '',
      canvasStyle: tpl.canvasStyle || { themeId: 'business-white', linkages: [] },
      layout: safeLayout,
    })
    ElMessage.success('已按模板创建仪表板')
    treeSearch.value = ''
    await loadTree()
    current.value = rows.value.find(r => r.dashboardId === created.id) || null
    selectedNodeKey.value = current.value?.id ?? 0
    editMode.value = true
    viewerKey.value++
  } catch (error) { ElMessage.error(error?.message || '从模板创建仪表板失败') }
}

async function exportDashboardTemplate() {
  const d = current.value
  if (!d?.dashboardId) return
  try {
    const detail = await biDashboardApi.get(d.dashboardId)
    const tpl = exportTemplate('dashboard', detail)
    const blob = new Blob([JSON.stringify(tpl, null, 2)], { type: 'application/json;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `${detail.name || 'dashboard'}.bi-template.json`
    a.click()
    URL.revokeObjectURL(url)
    ElMessage.success('仪表板模板已导出')
  } catch (error) { ElMessage.error(error?.message || '导出模板失败') }
}

async function deleteDashboard() {
  const d = current.value
  if (!d) return
  try {
    await ElMessageBox.confirm(`确定删除仪表板“${d.name}”吗？其下所有图表配置将一并删除，且无法恢复。`, `删除仪表板`, {
      type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消',
    })
  } catch { return }
  try {
    await biDashboardApi.remove(d.dashboardId)
    ElMessage.success('仪表板已删除')
    current.value = null
    await loadTree()
  } catch (error) { ElMessage.error(error?.message || '删除失败') }
}

async function togglePublish() {
  const d = current.value
  if (!d) return
  const publishing = d.status !== 'PUBLISHED'
  if (!publishing) {
    try {
      await ElMessageBox.confirm(`确定取消发布仪表板“${d.name}”吗？取消后将恢复为草稿。`, `停用仪表板`, {
        type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消',
      })
    } catch { return }
  }
  try {
    if (publishing) await biDashboardApi.publish(d.dashboardId)
    else await biDashboardApi.unpublish(d.dashboardId)
    ElMessage.success(publishing ? '已发布' : '已取消发布')
    await loadTree()
    viewerKey.value++
  } catch (error) { ElMessage.error(error?.message || '操作失败') }
}

function onEditorClose() { editMode.value = false; viewerKey.value++ }
function onSaved() { loadTree() }

onMounted(loadTree)
</script>

<template>
  <section class="bi-page bi-dashboards-page">
    <el-alert v-if="pageError" :title="pageError" type="error" show-icon closable class="page-alert" @close="pageError = ''" />
    <div class="bi-dash-layout">
      <BiCatalogTree
        :items="treeData"
        root-label="仪表板目录"
        v-model:search="treeSearch"
        :selected-key="selectedNodeKey"
        :root-actions="rootActions"
        :folder-actions="folderActions"
        empty-text="暂无仪表板"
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
            <el-button v-if="can('bi.dashboard.create')" type="primary" @click="createDashboard">新增</el-button>
            <el-button v-if="can('bi.dashboard.create')" @click="templateDialog = true">从模板新增</el-button>
            <template v-if="current">
              <el-button @click="exportDashboardTemplate">导出模板</el-button>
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
              <el-button v-if="can('bi.dashboard.publish')" @click="shareDialog = true">分享</el-button>
              <el-button v-if="can('bi.dashboard.publish')" @click="togglePublish">{{ current.status === 'PUBLISHED' ? '取消发布' : '发布' }}</el-button>
              <el-button v-if="can('bi.dashboard.delete')" type="danger" plain @click="deleteDashboard">删除</el-button>
            </template>
          </div>
        </div>
        <template v-if="current">
          <div class="dash-stage">
            <BiDashboardEditor ref="dashEditor" :key="`${current.dashboardId}-${editMode}-${viewerKey}`" :dashboard-id="current.dashboardId"
              :mode="editMode && can('bi.dashboard.update') ? 'edit' : 'view'" @close="onEditorClose" @edit="editMode = true" @saved="onSaved" />
          </div>
        </template>
        <div v-else class="empty-panel">
          <div class="empty-state">
            <div class="empty-title">请选择或新增仪表板</div>
            <p class="empty-desc">在左侧目录选择仪表板查看，或点击“新增”创建。</p>
          </div>
        </div>
      </div>
    </div>
    <BiTemplateDialog v-model="templateDialog" kind="dashboard" @apply="createDashboardFromTemplate" />
    <BiShareDialog v-if="current" v-model="shareDialog" resource-type="DASHBOARD"
      :resource-id="current.dashboardId" :resource-name="current.name" :published="current.status === 'PUBLISHED'" />
  </section>
</template>

<style scoped>
.bi-dashboards-page { height: 100%; display: flex; flex-direction: column; min-height: 0; gap: 10px; }
.bi-dash-layout { display: flex; gap: 14px; flex: 1; min-height: 0; }
.bi-main-panel { flex: 1; min-width: 0; min-height: 0; display: flex; flex-direction: column; gap: 8px; }
.dash-stage { flex: 1; min-height: 0; border: 1px solid var(--el-border-color-lighter); border-radius: 5px; overflow: hidden; }
.empty-panel { flex: 1; min-height: 0; display: flex; padding: 14px; background: #fff; border: 1px solid var(--el-border-color-lighter); border-radius: 5px; }
.empty-state { flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center; text-align: center; border: 1px dashed var(--el-border-color); border-radius: 5px; background: #fafcff; }
.empty-title { font-size: 15px; font-weight: 600; margin-bottom: 8px; }
.empty-desc { margin: 0; font-size: 13px; color: var(--el-text-color-secondary); }

@media (max-width: 900px) {
  .bi-dash-layout { flex-direction: column; }
  .bi-directory-pane { flex: none; width: 100%; max-height: 240px; }
}
</style>

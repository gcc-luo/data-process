<script setup>
import { computed, inject, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { biDashboardApi } from './bi-dashboard-api.js'
import BiDashboardEditor from './BiDashboardEditor.vue'

const can = inject('canPermission', () => false)

const rows = ref([])
const treeLoading = ref(false)
const treeSearch = ref('')
const treeRef = ref(null)
const pageError = ref('')
const current = ref(null)
const editMode = ref(false)
const viewerKey = ref(0)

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
    if (current.value && !rows.value.some(r => r.dashboardId === current.value.dashboardId)) current.value = null
    else if (current.value) current.value = rows.value.find(r => r.dashboardId === current.value.dashboardId) || null
  } catch (error) {
    pageError.value = error?.message || '加载仪表板目录失败'
  } finally {
    treeLoading.value = false
  }
}

function filterTreeNode(value, data) {
  return !value || data.name.toLowerCase().includes(value.trim().toLowerCase())
}
function onSearch() { treeRef.value?.filter(treeSearch.value) }

function onNodeClick(data) {
  if (isDashboardNode(data)) {
    editMode.value = false
    current.value = data
    viewerKey.value++
  } else {
    current.value = null
    selectedFolder.value = data
  }
}
const selectedFolder = ref(null)

function targetParentId() {
  if (current.value) return current.value.parentId ?? null
  return selectedFolder.value?.id ?? null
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
    await loadTree()
    current.value = rows.value.find(r => r.dashboardId === created.id) || null
    editMode.value = true
    viewerKey.value++
  } catch (error) { ElMessage.error(error?.message || '创建仪表板失败') }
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
      <aside class="bi-tree-panel catalog-panel" v-loading="treeLoading">
        <div class="catalog-header">
          <div>
            <div class="catalog-title">仪表板目录</div>
            <div class="catalog-subtitle">按目录浏览仪表板</div>
          </div>
          <div class="tree-header-actions">
            <el-button v-if="can('bi.dashboard.create')" size="small" @click="createFolder(selectedFolder?.id ?? null)">+ 目录</el-button>
            <el-button v-if="can('bi.dashboard.create')" size="small" type="primary" @click="createDashboard">新增</el-button>
          </div>
        </div>
        <div class="catalog-search">
          <el-input v-model="treeSearch" placeholder="搜索目录或仪表板" clearable @input="onSearch" />
        </div>
        <div class="tree-scroll">
          <el-tree ref="treeRef" :data="treeData" node-key="id" :props="{ label: 'name', children: 'children' }"
            :filter-node-method="filterTreeNode" highlight-current default-expand-all empty-text="暂无仪表板"
            @node-click="onNodeClick">
            <template #default="{ data }">
              <span class="tree-node-row">
                <span class="tree-node-label" :title="data.name">{{ data.nodeType === 'FOLDER' ? '📁' : '📊' }} {{ data.name }}</span>
                <el-tag v-if="data.nodeType !== 'FOLDER'" size="small" effect="plain" :type="data.status === 'PUBLISHED' ? 'success' : 'info'">
                  {{ data.status === 'PUBLISHED' ? '已发布' : '草稿' }}
                </el-tag>
                <el-dropdown v-if="data.nodeType === 'FOLDER' && (can('bi.dashboard.update') || can('bi.dashboard.delete') || can('bi.dashboard.create'))"
                  trigger="click" @click.stop>
                  <button type="button" class="folder-menu-trigger" aria-label="目录操作" @click.stop>⋯</button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item v-if="can('bi.dashboard.create')" @click="createFolder(data.id)">新增子目录</el-dropdown-item>
                      <el-dropdown-item v-if="can('bi.dashboard.update')" @click="renameFolder(data)">重命名</el-dropdown-item>
                      <el-dropdown-item v-if="can('bi.dashboard.delete')" @click="deleteFolder(data)">删除</el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </span>
            </template>
          </el-tree>
        </div>
      </aside>

      <div class="bi-main-panel">
        <template v-if="current">
          <div class="dash-actions">
            <el-button v-if="can('bi.dashboard.publish')" @click="togglePublish">{{ current.status === 'PUBLISHED' ? '取消发布' : '发布' }}</el-button>
            <el-button v-if="can('bi.dashboard.delete')" type="danger" plain @click="deleteDashboard">删除</el-button>
          </div>
          <div class="dash-stage">
            <BiDashboardEditor :key="`${current.dashboardId}-${editMode}-${viewerKey}`" :dashboard-id="current.dashboardId"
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
  </section>
</template>

<style scoped>
.bi-dashboards-page { height: 100%; display: flex; flex-direction: column; min-height: 0; gap: 10px; }
.bi-dash-layout { display: flex; gap: 14px; flex: 1; min-height: 0; }
.bi-tree-panel { flex: 0 0 260px; display: flex; flex-direction: column; min-height: 0; }
.tree-header-actions { display: flex; align-items: center; gap: 6px; }
.tree-scroll { flex: 1; min-height: 0; overflow: auto; padding: 10px 8px; }
.tree-node-row { display: flex; align-items: center; gap: 6px; flex: 1; min-width: 0; padding-right: 4px; }
.tree-node-label { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.folder-menu-trigger { width: 22px; height: 22px; padding: 0; border: 0; border-radius: 4px; background: transparent; color: #61758e; font-size: 18px; line-height: 1; cursor: pointer; margin-left: auto; }
.folder-menu-trigger:hover { background: #eaf1fa; }
.bi-main-panel { flex: 1; min-width: 0; min-height: 0; display: flex; flex-direction: column; gap: 8px; }
.dash-actions { display: flex; justify-content: flex-end; gap: 8px; flex: none; }
.dash-stage { flex: 1; min-height: 0; border: 1px solid var(--el-border-color-lighter); border-radius: 5px; overflow: hidden; }
.empty-panel { flex: 1; min-height: 0; display: flex; padding: 14px; background: #fff; border: 1px solid var(--el-border-color-lighter); border-radius: 5px; }
.empty-state { flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center; text-align: center; border: 1px dashed var(--el-border-color); border-radius: 5px; background: #fafcff; }
.empty-title { font-size: 15px; font-weight: 600; margin-bottom: 8px; }
.empty-desc { margin: 0; font-size: 13px; color: var(--el-text-color-secondary); }

@media (max-width: 900px) {
  .bi-dash-layout { flex-direction: column; }
  .bi-tree-panel { flex: 0 0 auto; max-height: 240px; }
}
</style>

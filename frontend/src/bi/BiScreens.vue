<script setup>
import { computed, inject, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { biScreenApi } from './bi-screen-api.js'
import { createPage, defaultScreenConfig } from './bi-screen-model.js'
import BiScreenEditor from './BiScreenEditor.vue'

const can = inject('canPermission', () => false)

const rows = ref([])
const treeLoading = ref(false)
const treeSearch = ref('')
const appliedSearch = ref('')
const pageError = ref('')
const current = ref(null)
const editMode = ref(false)
const viewerKey = ref(0)
const editor = ref(null)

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
    rows.value = (await biScreenApi.tree(appliedSearch.value)) || []
    if (current.value && !rows.value.some(r => r.screenId === current.value.screenId)) current.value = null
    else if (current.value) current.value = rows.value.find(r => r.screenId === current.value.screenId) || null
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

async function onSearch() {
  if (!(await confirmLeave())) return
  editMode.value = false
  appliedSearch.value = treeSearch.value.trim()
  loadTree()
}

async function onNodeClick(data) {
  if (!(await confirmLeave())) return
  editMode.value = false
  if (isScreenNode(data)) {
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
    appliedSearch.value = ''
    await loadTree()
    current.value = rows.value.find(r => r.screenId === created.id) || null
    editMode.value = Boolean(current.value && can('bi.screen.update'))
    viewerKey.value++
  } catch (error) { ElMessage.error(error?.message || '创建大屏失败') }
}

async function deleteScreen() {
  const d = current.value
  if (!d) return
  try {
    await ElMessageBox.confirm(`确定删除大屏“${d.name}”吗？其页面与组件配置将一并删除，且无法恢复。`, `删除大屏`, {
      type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消',
    })
  } catch { return }
  try {
    await biScreenApi.remove(d.screenId)
    ElMessage.success('大屏已删除')
    current.value = null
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

onMounted(loadTree)
</script>

<template>
  <section class="bi-page bi-screens-page">
    <el-alert v-if="pageError" :title="pageError" type="error" show-icon closable class="page-alert" @close="pageError = ''" />
    <div class="bi-dash-layout">
      <aside class="bi-tree-panel catalog-panel" v-loading="treeLoading">
        <div class="catalog-header">
          <div class="catalog-title">大屏目录</div>
        </div>
        <div class="catalog-search">
          <el-input v-model="treeSearch" placeholder="搜索目录或大屏" clearable @keyup.enter="onSearch" />
          <el-button @click="onSearch">查询</el-button>
        </div>
        <div class="tree-scroll">
          <el-tree :data="treeData" node-key="id" :props="{ label: 'name', children: 'children' }"
            highlight-current default-expand-all empty-text="暂无大屏"
            @node-click="onNodeClick">
            <template #default="{ data }">
              <span class="tree-node-row">
                <span class="tree-node-label" :title="data.name">{{ data.nodeType === 'FOLDER' ? '📁' : '📊' }} {{ data.name }}</span>
                <el-tag v-if="data.nodeType !== 'FOLDER'" size="small" effect="plain" :type="data.status === 'PUBLISHED' ? 'success' : 'info'">
                  {{ data.status === 'PUBLISHED' ? '已发布' : '草稿' }}
                </el-tag>
                <el-dropdown v-if="data.nodeType === 'FOLDER' && (can('bi.screen.update') || can('bi.screen.delete') || can('bi.screen.create'))"
                  trigger="click" @click.stop>
                  <button type="button" class="folder-menu-trigger" aria-label="目录操作" @click.stop>⋯</button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item v-if="can('bi.screen.create')" @click="createFolder(data.id)">新增子目录</el-dropdown-item>
                      <el-dropdown-item v-if="can('bi.screen.update')" @click="renameFolder(data)">重命名</el-dropdown-item>
                      <el-dropdown-item v-if="can('bi.screen.delete')" @click="deleteFolder(data)">删除</el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </span>
            </template>
          </el-tree>
        </div>
      </aside>

      <div class="bi-main-panel">
        <div class="dash-actions">
          <el-button v-if="can('bi.screen.create')" @click="createFolder(targetParentId())">新增目录</el-button>
          <el-button v-if="can('bi.screen.create')" type="primary" :disabled="editMode" @click="createScreen">新增</el-button>
          <template v-if="current && !editMode">
            <el-button v-if="can('bi.screen.publish')" @click="setPublished(true)">{{ current.status === 'PUBLISHED' ? '发布更新' : '发布' }}</el-button>
            <el-button v-if="can('bi.screen.publish') && current.status === 'PUBLISHED'" @click="setPublished(false)">撤回发布</el-button>
            <el-button v-if="can('bi.screen.delete')" type="danger" plain @click="deleteScreen">删除</el-button>
          </template>
        </div>
        <template v-if="current">
          <div class="dash-stage">
            <BiScreenEditor ref="editor" :key="`${current.screenId}-${editMode}-${viewerKey}`" :screen-id="current.screenId" :published="current.status === 'PUBLISHED'" :can-edit="can('bi.screen.update')"
              :mode="editMode && can('bi.screen.update') ? 'edit' : 'view'" @close="onEditorClose" @edit="editMode = true" @saved="onSaved" />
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
  </section>
</template>

<style scoped>
.bi-screens-page { height: 100%; display: flex; flex-direction: column; min-height: 0; gap: 10px; }
.bi-dash-layout { display: flex; gap: 14px; flex: 1; min-height: 0; }
.bi-tree-panel { flex: 0 0 260px; display: flex; flex-direction: column; min-height: 0; }
.catalog-search { display: flex; gap: 6px; }
.tree-scroll { flex: 1; min-height: 0; overflow: auto; padding: 10px 8px; }
.tree-node-row { display: flex; align-items: center; gap: 6px; flex: 1; min-width: 0; padding-right: 4px; }
.tree-node-label { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.folder-menu-trigger { width: 22px; height: 22px; padding: 0; border: 0; border-radius: 4px; background: transparent; color: #61758e; font-size: 18px; line-height: 1; cursor: pointer; margin-left: auto; }
.folder-menu-trigger:hover { background: #eaf1fa; }
.bi-main-panel { flex: 1; min-width: 0; min-height: 0; display: flex; flex-direction: column; gap: 8px; }
.dash-actions { display: flex; justify-content: flex-end; flex-wrap: wrap; gap: 8px; flex: none; }
.dash-stage { flex: 1; min-height: 0; border: 1px solid var(--el-border-color-lighter); border-radius: 5px; overflow: hidden; }
.empty-panel { flex: 1; min-height: 0; display: flex; padding: 14px; background: #fff; border: 1px solid var(--el-border-color-lighter); border-radius: 5px; }
.empty-state { flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center; text-align: center; border: 1px dashed var(--el-border-color); border-radius: 5px; background: #fafcff; }
.empty-title { font-size: 15px; font-weight: 600; margin-bottom: 8px; }
.empty-desc { margin: 0; font-size: 13px; color: var(--el-text-color-secondary); }

@media (max-width: 900px) {
  .bi-dash-layout { flex-direction: column; }
  .dash-stage { min-height: 420px; }
  .bi-tree-panel { flex: 0 0 auto; height: min(220px, 32vh); }
}
</style>

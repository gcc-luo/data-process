<script setup>
import { computed, inject, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import RefreshIcon from '../../RefreshIcon.vue'
import { serviceRequest, serviceWrite } from '../../service-api.js'
import { buildServiceMarkdown, downloadServiceDocument } from '../../service-documentation.js'

const can = inject('canPermission', () => false)

const canRead = computed(() => can('service.space.read'))
const canCreate = computed(() => can('service.space.create'))
const canUpdate = computed(() => can('service.space.update'))
const canDisable = computed(() => can('service.space.disable'))
const canDelete = computed(() => can('service.space.delete'))
const canManageKey = computed(() => can('service.space.manage_key'))
const canManageGrant = computed(() => can('service.space.manage_grant'))
const canReadUsage = computed(() => can('service.space.read_usage'))
const canReadServices = computed(() => can('service.definition.read'))

const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(10)
const loading = ref(false)
const error = ref('')

const keywordInput = ref('')
const enabledInput = ref('')
const appliedFilters = ref({ keyword: '', enabled: '' })

const spaceDialog = ref(false)
const editingId = ref(null)
const spaceSaving = ref(false)
const spaceForm = ref({ name: '', contactName: '', contactInfo: '' })
const dialogError = ref('')

const activeSpace = ref(null)

const keysDialog = ref(false)
const keysLoading = ref(false)
const keys = ref([])
const newKeyName = ref('')
const keyCreating = ref(false)
const createdToken = ref('')

const grantsDialog = ref(false)
const grantsLoading = ref(false)
const grants = ref([])
const availableServices = ref([])
const grantForm = ref({ serviceId: null, limitPerMinute: 60 })
const grantSaving = ref(false)

const usageDialog = ref(false)
const usageLoading = ref(false)
const usageRows = ref([])

let listSeq = 0

async function loadSpaces() {
  if (!canRead.value) return
  const seq = ++listSeq
  loading.value = true
  error.value = ''
  try {
    const q = new URLSearchParams({
      keyword: appliedFilters.value.keyword,
      page: String(page.value),
      size: String(size.value),
    })
    if (appliedFilters.value.enabled === 'true' || appliedFilters.value.enabled === 'false') {
      q.set('enabled', appliedFilters.value.enabled)
    }
    const res = await serviceRequest(`/api/data-service-admin/spaces?${q}`)
    if (seq !== listSeq) return
    if (page.value > 1 && !(res?.rows || []).length && res?.total) {
      page.value = Math.ceil(res.total / size.value)
      return loadSpaces()
    }
    rows.value = res?.rows || []
    total.value = res?.total || 0
  } catch (e) {
    if (seq === listSeq) error.value = e.message || '加载服务空间失败'
  } finally {
    if (seq === listSeq) loading.value = false
  }
}

function applyQuery() {
  appliedFilters.value = { keyword: keywordInput.value.trim(), enabled: enabledInput.value }
  page.value = 1
  void loadSpaces()
}

async function exportDocumentation(row, format) {
  error.value = ''
  try {
    const doc = await serviceRequest(`/api/data-service-admin/spaces/${row.id}/documentation`)
    await downloadServiceDocument(doc.name, buildServiceMarkdown(doc.name, doc.services, doc.enabled), format)
  } catch (e) {
    error.value = e.message || '导出接口文档失败'
  }
}

function openCreate() {
  dialogError.value = ''
  editingId.value = null
  spaceForm.value = { name: '', contactName: '', contactInfo: '' }
  spaceDialog.value = true
}

function openEdit(row) {
  dialogError.value = ''
  editingId.value = row.id
  spaceForm.value = {
    name: row.name || '',
    contactName: row.contactName || '',
    contactInfo: row.contactInfo || '',
  }
  spaceDialog.value = true
}

async function saveSpace() {
  dialogError.value = ''
  if (!spaceForm.value.name.trim()) {
    dialogError.value = '请输入服务空间名称'
    return
  }
  spaceSaving.value = true
  try {
    const body = {
      name: spaceForm.value.name.trim(),
      contactName: spaceForm.value.contactName.trim(),
      contactInfo: spaceForm.value.contactInfo.trim(),
    }
    if (editingId.value) {
      await serviceWrite(`/api/data-service-admin/spaces/${editingId.value}`, 'PUT', body)
      ElMessage.success('服务空间已更新')
    } else {
      await serviceWrite('/api/data-service-admin/spaces', 'POST', body)
      ElMessage.success('服务空间已创建')
    }
    spaceDialog.value = false
    await loadSpaces()
  } catch (e) {
    dialogError.value = e.message || '保存服务空间失败'
  } finally {
    spaceSaving.value = false
  }
}

async function disableSpace(row) {
  error.value = ''
  try { await ElMessageBox.confirm(`确定停用服务空间「${row.name}」？停用后该空间的密钥和已授权调用将立即失效。`, '停用服务空间', { type: 'warning' }) } catch { return }
  try {
    await serviceWrite(`/api/data-service-admin/spaces/${row.id}/disable`, 'POST', {})
    ElMessage.success(`服务空间「${row.name}」已停用`)
    await loadSpaces()
  } catch (e) {
    error.value = e.message || '停用服务空间失败'
  }
}

async function deleteSpace(row) {
  error.value = ''
  try { await ElMessageBox.confirm(`确定删除服务空间「${row.name}」？删除后将移除授权并停用密钥，历史调用记录将保留。`, '删除服务空间', { type: 'warning' }) } catch { return }
  try {
    await serviceWrite(`/api/data-service-admin/spaces/${row.id}`, 'DELETE')
    ElMessage.success(`服务空间「${row.name}」已删除`)
    await loadSpaces()
  } catch (e) { error.value = e.message || '删除服务空间失败' }
}

async function loadKeys(spaceId) {
  keysLoading.value = true
  try {
    keys.value = (await serviceRequest(`/api/data-service-admin/spaces/${spaceId}/keys`)) || []
  } catch (e) {
    dialogError.value = e.message || '加载密钥列表失败'
  } finally {
    keysLoading.value = false
  }
}

function openKeys(row) {
  dialogError.value = ''
  createdToken.value = ''
  newKeyName.value = ''
  activeSpace.value = row
  keysDialog.value = true
  void loadKeys(row.id)
}

function clearCreatedToken() {
  createdToken.value = ''
}

async function createKey() {
  dialogError.value = ''
  if (!activeSpace.value) return
  if (!newKeyName.value.trim()) {
    dialogError.value = '请输入密钥名称'
    return
  }
  keyCreating.value = true
  try {
    const created = await serviceWrite(`/api/data-service-admin/spaces/${activeSpace.value.id}/keys`, 'POST', {
      name: newKeyName.value.trim(),
    })
    createdToken.value = created.token || ''
    newKeyName.value = ''
    ElMessage.success('密钥已生成，请立即安全保存')
    await loadKeys(activeSpace.value.id)
  } catch (e) {
    dialogError.value = e.message || '创建密钥失败'
  } finally {
    keyCreating.value = false
  }
}

async function copyToken() {
  if (!createdToken.value) return
  try {
    await navigator.clipboard?.writeText(createdToken.value)
    ElMessage.success('密钥已复制到剪贴板')
  } catch {
    ElMessage.warning('请手动全选复制上方密钥')
  }
}

async function disableKey(keyRow) {
  dialogError.value = ''
  if (!activeSpace.value) return
  try { await ElMessageBox.confirm(`确定停用密钥「${keyRow.name}」？停用后使用该密钥的外部调用将立即返回 401。`, '停用密钥', { type: 'warning' }) } catch { return }
  try {
    await serviceWrite(`/api/data-service-admin/spaces/${activeSpace.value.id}/keys/${keyRow.id}/disable`, 'POST', {})
    ElMessage.success(`密钥「${keyRow.name}」已停用`)
    await loadKeys(activeSpace.value.id)
  } catch (e) {
    dialogError.value = e.message || '停用密钥失败'
  }
}

async function loadAvailableServices() {
  if (!canReadServices.value) {
    availableServices.value = []
    return
  }
  try {
    const res = await serviceRequest('/api/data-service-admin/services?page=1&size=100')
    availableServices.value = res?.rows || []
  } catch {
    availableServices.value = []
  }
}

async function loadGrants(spaceId) {
  grantsLoading.value = true
  try {
    grants.value = (await serviceRequest(`/api/data-service-admin/spaces/${spaceId}/services`)) || []
  } catch (e) {
    dialogError.value = e.message || '加载服务授权失败'
  } finally {
    grantsLoading.value = false
  }
}

function openGrants(row) {
  dialogError.value = ''
  activeSpace.value = row
  grantForm.value = { serviceId: null, limitPerMinute: 60 }
  grantsDialog.value = true
  void Promise.all([loadGrants(row.id), loadAvailableServices()])
}

function editGrant(row) {
  grantForm.value = { serviceId: row.serviceId, limitPerMinute: row.limitPerMinute || 60 }
}

async function saveGrant() {
  dialogError.value = ''
  if (!activeSpace.value || !grantForm.value.serviceId) {
    dialogError.value = '请选择或填写待授权的服务'
    return
  }
  grantSaving.value = true
  try {
    await serviceWrite(
      `/api/data-service-admin/spaces/${activeSpace.value.id}/services/${grantForm.value.serviceId}`,
      'PUT',
      { limitPerMinute: Number(grantForm.value.limitPerMinute || 60) }
    )
    ElMessage.success('服务授权已保存')
    grantForm.value = { serviceId: null, limitPerMinute: 60 }
    await loadGrants(activeSpace.value.id)
  } catch (e) {
    dialogError.value = e.message || '保存授权失败'
  } finally {
    grantSaving.value = false
  }
}

async function revokeGrant(row) {
  dialogError.value = ''
  if (!activeSpace.value) return
  try { await ElMessageBox.confirm(`确定撤销服务「${row.serviceName}」的授权？撤销后该空间将无法访问此服务。`, '撤销服务授权', { type: 'warning' }) } catch { return }
  try {
    await serviceRequest(
      `/api/data-service-admin/spaces/${activeSpace.value.id}/services/${row.serviceId}`,
      { method: 'DELETE' }
    )
    ElMessage.success('授权已撤销')
    await loadGrants(activeSpace.value.id)
  } catch (e) {
    dialogError.value = e.message || '撤销授权失败'
  }
}

async function openUsage(row) {
  dialogError.value = ''
  activeSpace.value = row
  usageRows.value = []
  usageDialog.value = true
  usageLoading.value = true
  try {
    usageRows.value = (await serviceRequest(`/api/data-service-admin/spaces/${row.id}/usage`)) || []
  } catch (e) {
    dialogError.value = e.message || '加载调用统计失败'
  } finally {
    usageLoading.value = false
  }
}

function formatTime(val) {
  return val ? String(val).replace('T', ' ').slice(0, 19) : '—'
}

onMounted(loadSpaces)
onBeforeUnmount(() => {
  createdToken.value = ''
})
</script>

<template>
  <section class="spaces-page">
    <div v-if="!canRead" class="unavailable">
      <h2>没有服务空间查看权限</h2>
      <p>当前账号缺少 `service.space.read` 权限，请联系平台管理员分配权限后再访问。</p>
    </div>

    <template v-else>
      <el-alert v-if="error" :title="error" type="error" show-icon closable @close="error = ''" />

      <div class="toolbar list-query-toolbar">
        <div class="list-query-controls">
          <el-input v-model="keywordInput" clearable placeholder="搜索空间名称或联系人" @keyup.enter="applyQuery" />
          <el-select v-model="enabledInput" clearable placeholder="全部状态" style="width: 140px">
            <el-option label="启用" value="true" />
            <el-option label="停用" value="false" />
          </el-select>
          <el-button type="primary" @click="applyQuery">查询</el-button>
        </div>
        <div class="list-query-actions">
          <el-button v-if="canCreate" type="primary" @click="openCreate">新增</el-button>
          <el-button class="refresh-button" title="刷新" aria-label="刷新" @click="loadSpaces"><RefreshIcon /></el-button>
        </div>
      </div>

      <div class="list">
        <el-table v-loading="loading" :data="rows" height="100%" empty-text="暂无服务空间">
          <el-table-column prop="name" label="空间名称" min-width="160" show-overflow-tooltip />
          <el-table-column prop="contactName" label="联系人" min-width="120" show-overflow-tooltip>
            <template #default="s">{{ s.row.contactName || '—' }}</template>
          </el-table-column>
          <el-table-column prop="contactInfo" label="联系方式" min-width="160" show-overflow-tooltip>
            <template #default="s">{{ s.row.contactInfo || '—' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="s">
              <el-tag :type="s.row.enabled ? 'success' : 'info'" size="small">{{ s.row.enabled ? '启用' : '停用' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="更新时间" min-width="160">
            <template #default="s">{{ formatTime(s.row.updatedAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" fixed="right" min-width="360">
            <template #default="s">
              <div class="row-actions">
              <el-button v-if="canUpdate" link type="primary" @click="openEdit(s.row)">编辑</el-button>
              <el-button link type="primary" @click="openKeys(s.row)">密钥管理</el-button>
              <el-button link type="primary" @click="openGrants(s.row)">服务授权</el-button>
              <el-dropdown trigger="click" @command="format => exportDocumentation(s.row, format)">
                <el-button link type="primary">导出文档</el-button>
                <template #dropdown><el-dropdown-menu><el-dropdown-item command="md">Markdown</el-dropdown-item><el-dropdown-item command="html">HTML</el-dropdown-item><el-dropdown-item command="docx">Word（DOCX）</el-dropdown-item></el-dropdown-menu></template>
              </el-dropdown>
              <el-button v-if="canReadUsage" link type="primary" @click="openUsage(s.row)">调用统计</el-button>
              <el-button v-if="s.row.enabled && canDisable" link type="danger" @click="disableSpace(s.row)">停用</el-button>
              <el-button v-if="!s.row.enabled && canDelete" link type="danger" @click="deleteSpace(s.row)">删除</el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>

        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :total="total"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          @current-change="loadSpaces"
          @size-change="page = 1; loadSpaces()"
        />
      </div>
    </template>

    <!-- Create / Edit Space Dialog -->
    <el-dialog v-model="spaceDialog" :title="editingId ? '编辑服务空间' : '新增服务空间'" width="min(520px, 94vw)">
      <el-alert v-if="dialogError" :title="dialogError" type="error" show-icon :closable="false" style="margin-bottom: 12px" />
      <el-form label-position="top" @submit.prevent="saveSpace">
        <el-form-item label="空间名称" required>
          <el-input v-model="spaceForm.name" maxlength="160" placeholder="例如：核心交易系统接入空间" />
        </el-form-item>
        <el-form-item label="联系人">
          <el-input v-model="spaceForm.contactName" maxlength="128" placeholder="负责人姓名" />
        </el-form-item>
        <el-form-item label="联系方式">
          <el-input v-model="spaceForm.contactInfo" maxlength="255" placeholder="邮箱或企业内部联系渠道" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="spaceDialog = false">取消</el-button>
        <el-button type="primary" :loading="spaceSaving" @click="saveSpace">保存</el-button>
      </template>
    </el-dialog>

    <!-- Key Management Dialog -->
    <el-dialog
      v-model="keysDialog"
      :title="`密钥管理 · ${activeSpace?.name || ''}`"
      width="min(760px, 95vw)"
      @close="clearCreatedToken"
    >
      <el-alert v-if="dialogError" :title="dialogError" type="error" show-icon :closable="false" style="margin-bottom: 12px" />
      <el-alert
        v-if="createdToken"
        type="warning"
        show-icon
        closable
        style="margin-bottom: 12px"
        @close="clearCreatedToken"
      >
        <template #title>请立即安全保存新密钥（仅此一次展示，关闭弹窗后将永久清除）</template>
        <div class="token-box">
          <code class="token-value">{{ createdToken }}</code>
          <el-button size="small" type="primary" @click="copyToken">复制密钥</el-button>
        </div>
      </el-alert>

      <el-alert
        title="支持同一空间多把有效密钥并存，便于平滑轮换：请先创建新密钥并切换调用方，验证无误后再停用旧密钥。列表不展示明文或摘要。"
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
      />

      <div v-if="canManageKey && activeSpace?.enabled" class="dialog-bar">
        <el-input v-model="newKeyName" clearable maxlength="160" placeholder="输入新密钥名称（如 生产主密钥-2026）" @keyup.enter="createKey" />
        <el-button type="primary" :loading="keyCreating" @click="createKey">生成密钥</el-button>
      </div>

      <el-table v-loading="keysLoading" :data="keys" max-height="320" empty-text="暂无访问密钥">
        <el-table-column prop="name" label="密钥名称" min-width="160" show-overflow-tooltip />
        <el-table-column label="状态" width="90">
          <template #default="s">
            <el-tag :type="s.row.enabled ? 'success' : 'info'" size="small">{{ s.row.enabled ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" min-width="160">
          <template #default="s">{{ formatTime(s.row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="停用时间" min-width="160">
          <template #default="s">{{ formatTime(s.row.disabledAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="90">
          <template #default="s">
            <el-button v-if="s.row.enabled && canManageKey" link type="danger" @click="disableKey(s.row)">停用</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>

    <!-- Service Grants Dialog -->
    <el-dialog v-model="grantsDialog" :title="`服务授权与限流 · ${activeSpace?.name || ''}`" width="min(840px, 95vw)">
      <el-alert v-if="dialogError" :title="dialogError" type="error" show-icon :closable="false" style="margin-bottom: 12px" />

      <div v-if="canManageGrant && activeSpace?.enabled" class="dialog-bar">
        <el-select v-if="canReadServices" v-model="grantForm.serviceId" filterable placeholder="选择要授权的数据服务" style="flex: 2">
          <el-option
            v-for="srv in availableServices"
            :key="srv.id"
            :label="`${srv.name} (${srv.method} /api/data-service/${srv.path}) [${srv.state}]`"
            :value="srv.id"
          />
        </el-select>
        <el-input-number v-else v-model="grantForm.serviceId" :min="1" placeholder="服务编号" />
        <el-input-number v-model="grantForm.limitPerMinute" :min="1" :max="10000" controls-position="right" />
        <span class="unit-label">次/分钟</span>
        <el-button type="primary" :loading="grantSaving" @click="saveGrant">保存授权</el-button>
      </div>

      <el-table v-loading="grantsLoading" :data="grants" max-height="340" empty-text="暂未授权任何数据服务">
        <el-table-column prop="serviceName" label="服务名称" min-width="150" show-overflow-tooltip />
        <el-table-column label="路径" min-width="200" show-overflow-tooltip>
          <template #default="s">
            <code>{{ s.row.method }} /api/data-service/{{ s.row.path || '未发布' }}</code>
          </template>
        </el-table-column>
        <el-table-column label="服务状态" width="100">
          <template #default="s">
            <el-tag :type="s.row.serviceState === 'PUBLISHED' ? 'success' : 'info'" size="small">{{ s.row.serviceState }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="限流 (次/分)" width="110">
          <template #default="s">{{ s.row.limitPerMinute }}</template>
        </el-table-column>
        <el-table-column v-if="canManageGrant" label="操作" width="130">
          <template #default="s">
            <el-button link type="primary" @click="editGrant(s.row)">调整</el-button>
            <el-button link type="danger" @click="revokeGrant(s.row)">撤销</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>

    <!-- Usage Stats Dialog -->
    <el-dialog v-model="usageDialog" :title="`调用统计 · ${activeSpace?.name || ''}`" width="min(800px, 95vw)">
      <el-alert v-if="dialogError" :title="dialogError" type="error" show-icon :closable="false" style="margin-bottom: 12px" />
      <el-table v-loading="usageLoading" :data="usageRows" max-height="360" empty-text="暂无调用记录">
        <el-table-column prop="serviceName" label="服务名称" min-width="160" show-overflow-tooltip />
        <el-table-column prop="totalCalls" label="总调用" width="90" />
        <el-table-column prop="successCalls" label="成功" width="90" />
        <el-table-column prop="failedCalls" label="失败" width="90" />
        <el-table-column label="平均耗时" width="100">
          <template #default="s">{{ s.row.avgDurationMs != null ? `${s.row.avgDurationMs} ms` : '—' }}</template>
        </el-table-column>
        <el-table-column label="最近调用" min-width="160">
          <template #default="s">{{ formatTime(s.row.lastCalledAt) }}</template>
        </el-table-column>
      </el-table>
    </el-dialog>
  </section>
</template>

<style scoped>
.spaces-page { height: 100%; display: flex; flex-direction: column; min-height: 0; }
.row-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 0 12px; }
.row-actions :deep(.el-button + .el-button) { margin-left: 0; }
.list { display: flex; flex-direction: column; flex: 1; min-height: 0; padding: 14px; background: #fff; border: 1px solid var(--el-border-color-lighter); border-radius: 4px; box-shadow: var(--el-box-shadow-lighter); }
.list .el-pagination { flex: none; padding: 12px 0 0; justify-content: flex-end; }
.dialog-bar { display: flex; align-items: center; gap: 10px; margin-bottom: 12px; flex-wrap: wrap; }
.dialog-bar :deep(.el-input), .dialog-bar :deep(.el-select) { flex: 1; min-width: 180px; }
.unit-label { color: var(--ui-text-secondary); font-size: 13px; white-space: nowrap; }
.token-box { display: flex; align-items: center; gap: 12px; margin-top: 6px; flex-wrap: wrap; }
.token-value { padding: 6px 10px; background: #fff; border: 1px solid #f0c78a; border-radius: 4px; font-family: Consolas, monospace; user-select: all; word-break: break-all; }
@media (max-width: 700px) {
  .list { padding: 10px; min-height: 0; }
}
</style>

<script setup>
import { computed, inject, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import RefreshIcon from './RefreshIcon.vue'
import ServiceWizard from './components/service/ServiceWizard.vue'
import SpaceManagement from './components/service/SpaceManagement.vue'
import { serviceRequest, serviceWrite } from './service-api.js'
import { buildDebugParams, buildExternalRequest } from './service-form.js'

const props = defineProps({
  view: { type: String, default: 'manage' },
})

const can = inject('canPermission', () => false)

const canRead = computed(() => can('service.definition.read'))
const canCreate = computed(() =>
  can('service.definition.create') &&
  can('datasource.source.read') &&
  can('datasource.object.read') &&
  can('datasource.object.preview')
)
const canUpdate = computed(() => can('service.definition.update'))
const canDebug = computed(() => can('service.definition.debug'))
const canPublish = computed(() => can('service.definition.publish'))
const canOffline = computed(() => can('service.definition.offline'))
const canCredential = computed(() => can('service.credential.manage') && can('datasource.source.read'))

const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(10)
const sqlDialects = ref({})
const sources = ref([])
const loading = ref(false)
const error = ref('')

const keywordInput = ref('')
const stateInput = ref('')
const appliedFilters = ref({ keyword: '', state: '' })

const wizardOpen = ref(false)
const wizardServiceId = ref(null)
const wizardStep = ref(0)

const credentialDialog = ref(false)
const credentialSourceId = ref(null)
const credentialInfo = ref(null)
const credentialForm = ref({ username: '', password: '' })
const credentialLoading = ref(false)
const credentialSaving = ref(false)
const credentialError = ref('')

const grantsDialog = ref(false)
const grantsTitle = ref('')
const grantsRows = ref([])
const grantsLoading = ref(false)

const verifyDialog = ref(false)
const verifyLoading = ref(false)
const verifySending = ref(false)
const verifyService = ref(null)
const verifyToken = ref('')
const verifyValues = ref({})
const verifyPage = ref(1)
const verifySize = ref(20)
const verifyError = ref('')
const verifyResponse = ref(null)

let listSeq = 0

const verifyPreview = computed(() => {
  if (!verifyService.value) return ''
  const d = verifyService.value.definition
  const clean = {}
  for (const p of d.parameters || []) {
    const val = verifyValues.value[p.name]
    if (val !== undefined && val !== null && String(val).trim() !== '') {
      clean[p.name] = val
    }
  }
  clean.page = verifyPage.value
  clean.size = verifySize.value
  if (d.method === 'GET') {
    const q = new URLSearchParams()
    for (const [k, v] of Object.entries(clean)) q.set(k, String(v))
    return `GET /api/data-service/${d.path}?${q.toString()}\nAuthorization: Bearer ••••••••`
  }
  return `POST /api/data-service/${d.path}\nAuthorization: Bearer ••••••••\nContent-Type: application/json\n\n${JSON.stringify(clean, null, 2)}`
})

async function loadSources() {
  if (!can('datasource.source.read')) {
    sources.value = []
    return
  }
  try {
    sources.value = (await serviceRequest('/api/data-sources')) || []
  } catch {
    sources.value = []
  }
}

async function loadServices() {
  if (!canRead.value || props.view === 'spaces') return
  const seq = ++listSeq
  loading.value = true
  error.value = ''
  try {
    const q = new URLSearchParams({
      keyword: appliedFilters.value.keyword,
      state: appliedFilters.value.state,
      page: String(page.value),
      size: String(size.value),
    })
    const res = await serviceRequest(`/api/data-service-admin/services?${q}`)
    if (seq !== listSeq) return
    if (page.value > 1 && !(res?.rows || []).length && res?.total) {
      page.value = Math.ceil(res.total / size.value)
      return loadServices()
    }
    rows.value = res?.rows || []
    total.value = res?.total || 0
    sqlDialects.value = res?.sqlDialects || {}
  } catch (e) {
    if (seq === listSeq) error.value = e.message || '加载数据服务列表失败'
  } finally {
    if (seq === listSeq) loading.value = false
  }
}

function applyQuery() {
  appliedFilters.value = { keyword: keywordInput.value.trim(), state: stateInput.value }
  page.value = 1
  void loadServices()
}

function openCreate() {
  wizardServiceId.value = null
  wizardStep.value = 0
  wizardOpen.value = true
}

function openWizard(row, initialStep) {
  wizardServiceId.value = row.id
  wizardStep.value = initialStep
  wizardOpen.value = true
}

async function offlineService(row) {
  error.value = ''
  try {
    await serviceWrite(`/api/data-service-admin/services/${row.id}/offline`, 'POST', {})
    ElMessage.success(`服务「${row.name}」已下线`)
    await loadServices()
  } catch (e) {
    error.value = e.message || '下线服务失败'
  }
}

async function openServiceGrants(row) {
  grantsTitle.value = row.name
  grantsRows.value = []
  grantsDialog.value = true
  grantsLoading.value = true
  try {
    grantsRows.value = (await serviceRequest(`/api/data-service-admin/services/${row.id}/grants`)) || []
  } catch (e) {
    error.value = e.message || '查询授权空间失败'
    grantsDialog.value = false
  } finally {
    grantsLoading.value = false
  }
}

async function loadCredential() {
  credentialInfo.value = null
  credentialForm.value = { username: '', password: '' }
  credentialError.value = ''
  if (!credentialSourceId.value) return
  credentialLoading.value = true
  try {
    const info = await serviceRequest(`/api/data-service-admin/sources/${credentialSourceId.value}/credential`)
    credentialInfo.value = info
    credentialForm.value = { username: info?.username || '', password: '' }
  } catch (e) {
    credentialError.value = e.message || '读取只读凭据失败'
  } finally {
    credentialLoading.value = false
  }
}

function openCredentialDialog() {
  credentialError.value = ''
  credentialSourceId.value = sources.value[0]?.id || null
  credentialDialog.value = true
  if (credentialSourceId.value) void loadCredential()
}

function closeCredentialDialog() {
  credentialForm.value = { username: '', password: '' }
  credentialError.value = ''
}

async function saveCredential() {
  credentialError.value = ''
  if (!credentialSourceId.value) { credentialError.value = '请选择数据源'; return }
  if (!credentialForm.value.username.trim() || !credentialForm.value.password) {
    credentialError.value = '请输入只读账号用户名与密码'
    return
  }
  credentialSaving.value = true
  try {
    await serviceWrite(`/api/data-service-admin/sources/${credentialSourceId.value}/credential`, 'PUT', {
      username: credentialForm.value.username.trim(),
      password: credentialForm.value.password,
    })
    credentialForm.value.password = ''
    ElMessage.success('只读凭据已加密保存，请核验数据库账号权限后点击“核验通过”')
    await loadCredential()
  } catch (e) {
    credentialError.value = e.message || '保存只读凭据失败'
  } finally {
    credentialSaving.value = false
  }
}

async function attestCredential() {
  credentialError.value = ''
  if (!credentialSourceId.value || !credentialInfo.value?.revision) return
  credentialSaving.value = true
  try {
    await serviceWrite(`/api/data-service-admin/sources/${credentialSourceId.value}/credential/attest`, 'POST', {
      revision: credentialInfo.value.revision,
    })
    ElMessage.success('只读凭据已标记为核验通过')
    await loadCredential()
  } catch (e) {
    credentialError.value = e.message || '核验操作失败'
  } finally {
    credentialSaving.value = false
  }
}

async function deleteCredential() {
  credentialError.value = ''
  if (!credentialSourceId.value) return
  credentialSaving.value = true
  try {
    await serviceRequest(`/api/data-service-admin/sources/${credentialSourceId.value}/credential`, { method: 'DELETE' })
    ElMessage.success('只读凭据已删除')
    await loadCredential()
  } catch (e) {
    credentialError.value = e.message || '删除只读凭据失败'
  } finally {
    credentialSaving.value = false
  }
}

function clearVerifyState() {
  verifyToken.value = ''
  verifyValues.value = {}
  verifyResponse.value = null
  verifyError.value = ''
  verifyService.value = null
}

async function openVerifyDialog(row) {
  clearVerifyState()
  verifyDialog.value = true
  verifyLoading.value = true
  try {
    const detail = await serviceRequest(`/api/data-service-admin/services/${row.id}`)
    verifyService.value = detail
    verifyPage.value = 1
    verifySize.value = Math.min(20, detail?.definition?.maxPageSize || 20)
  } catch (e) {
    verifyError.value = e.message || '加载服务详情失败'
  } finally {
    verifyLoading.value = false
  }
}

async function sendExternalVerify() {
  verifyError.value = ''
  verifyResponse.value = null
  if (!verifyService.value) return
  const def = verifyService.value.definition
  if (!verifyToken.value.trim()) {
    verifyError.value = '请输入空间访问密钥（Bearer Token）'
    return
  }
  let params
  try {
    params = buildDebugParams(def.parameters, verifyValues.value)
    params.page = verifyPage.value
    params.size = verifySize.value
  } catch (e) {
    verifyError.value = e.message
    return
  }
  let req
  try {
    req = buildExternalRequest(def.method, def.path, params, verifyToken.value.trim())
  } catch (e) {
    verifyError.value = e.message || '请求构造失败'
    return
  }

  verifySending.value = true
  const start = performance.now()
  try {
    // Strictly omit credentials and never use authorizedRequest so external 401 never triggers platform logout.
    const response = await fetch(req.url, {
      method: req.method,
      headers: req.headers,
      body: req.body,
      credentials: req.credentials,
    })
    const durationMs = Math.round(performance.now() - start)
    const text = await response.text()
    let parsed = text
    try {
      parsed = text ? JSON.stringify(JSON.parse(text), null, 2) : ''
    } catch { /* Keep plain text body when response is not JSON. */ }
    verifyResponse.value = {
      ok: response.ok,
      status: response.status,
      durationMs,
      body: parsed,
    }
    if (response.status === 401) {
      verifyError.value = '外部调用鉴权失败（401）：空间密钥无效、已停用或未绑定'
    } else if (response.status === 403) {
      verifyError.value = '外部调用被拒绝（403）：空间未获此服务授权或已停用'
    } else if (response.status === 429) {
      verifyError.value = '触发空间限流（429）：请稍后重试或调整限流额度'
    }
  } catch {
    verifyError.value = '外部验证请求发送失败，请检查网络与服务端状态'
  } finally {
    verifySending.value = false
  }
}

function stateLabel(row) {
  if (row.state === 'PUBLISHED') return `已发布 v${row.publishedVersion || ''}`
  if (row.state === 'OFFLINE') return '已下线'
  return '草稿'
}

function stateTagType(state) {
  if (state === 'PUBLISHED') return 'success'
  if (state === 'OFFLINE') return 'warning'
  return 'info'
}

function formatTime(val) {
  return val ? String(val).replace('T', ' ').slice(0, 19) : '—'
}

onMounted(() => {
  if (props.view !== 'spaces') {
    void Promise.all([loadSources(), loadServices()])
  }
})

watch(
  () => props.view,
  next => {
    if (next !== 'spaces') {
      void Promise.all([loadSources(), loadServices()])
    }
  }
)

onBeforeUnmount(() => {
  verifyToken.value = ''
  credentialForm.value.password = ''
})
</script>

<template>
  <SpaceManagement v-if="view === 'spaces'" />

  <section v-else class="services-page">
    <div v-if="!canRead" class="unavailable">
      <h2>没有服务管理查看权限</h2>
      <p>当前账号缺少 `service.definition.read` 权限，请联系平台管理员分配权限后再访问。</p>
    </div>

    <template v-else>
      <el-alert v-if="error" :title="error" type="error" show-icon closable @close="error = ''" />

      <div class="toolbar list-query-toolbar">
        <div class="list-query-controls">
          <el-input v-model="keywordInput" clearable placeholder="搜索服务名称或路径" @keyup.enter="applyQuery" />
          <el-select v-model="stateInput" clearable placeholder="全部状态" style="width: 140px">
            <el-option label="草稿" value="DRAFT" />
            <el-option label="已发布" value="PUBLISHED" />
            <el-option label="已下线" value="OFFLINE" />
          </el-select>
          <el-button type="primary" @click="applyQuery">查询</el-button>
        </div>
        <div class="list-query-actions">
          <el-button v-if="canCreate" type="primary" @click="openCreate">新增</el-button>
          <el-button v-if="canCredential" @click="openCredentialDialog">只读凭据</el-button>
          <el-button class="refresh-button" title="刷新" aria-label="刷新" @click="loadServices"><RefreshIcon /></el-button>
        </div>
      </div>

      <div class="list">
        <el-table v-loading="loading" :data="rows" height="100%" empty-text="暂无数据服务">
          <el-table-column prop="name" label="服务名称" min-width="160" show-overflow-tooltip />
          <el-table-column label="服务路径" min-width="210" show-overflow-tooltip>
            <template #default="s"><code>/api/data-service/{{ s.row.path }}</code></template>
          </el-table-column>
          <el-table-column label="请求方式" width="90">
            <template #default="s">
              <el-tag :type="s.row.method === 'POST' ? 'warning' : 'primary'" size="small" effect="plain">{{ s.row.method }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="查询方式" width="105">
            <template #default="s">
              <el-tag type="info" size="small" effect="plain">{{ s.row.mode === 'SQL' ? 'SQL' : '单对象' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="120">
            <template #default="s">
              <el-tag :type="stateTagType(s.row.state)" size="small">{{ stateLabel(s.row) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="更新时间" min-width="160">
            <template #default="s">{{ formatTime(s.row.updatedAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" fixed="right" min-width="280">
            <template #default="s">
              <el-button v-if="canUpdate" link type="primary" @click="openWizard(s.row, 0)">编辑</el-button>
              <el-button v-if="canDebug" link type="primary" @click="openWizard(s.row, 2)">调试</el-button>
              <el-button v-if="canPublish" link type="primary" @click="openWizard(s.row, 3)">发布</el-button>
              <el-button v-if="s.row.state === 'PUBLISHED' && canDebug" link type="primary" @click="openVerifyDialog(s.row)">外部验证</el-button>
              <el-button link type="primary" @click="openServiceGrants(s.row)">授权空间</el-button>
              <el-popconfirm
                v-if="s.row.state === 'PUBLISHED' && canOffline"
                title="下线后已授权服务空间将立即无法调用此路径，确定下线？"
                @confirm="offlineService(s.row)"
              >
                <template #reference>
                  <el-button link type="danger">下线</el-button>
                </template>
              </el-popconfirm>
            </template>
          </el-table-column>
        </el-table>

        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :total="total"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          @current-change="loadServices"
          @size-change="page = 1; loadServices()"
        />
      </div>
    </template>

    <ServiceWizard
      v-model="wizardOpen"
      :service-id="wizardServiceId"
      :initial-step="wizardStep"
      :sources="sources"
      :sql-dialects="sqlDialects"
      @saved="loadServices"
      @published="loadServices"
    />

    <!-- Dedicated Read-Only Source Credential Dialog -->
    <el-dialog v-model="credentialDialog" title="服务专用只读凭据" width="min(620px, 95vw)" @close="closeCredentialDialog">
      <el-alert
        title="JDBC setReadOnly(true) 仅是驱动提示，无法证明数据库账号无写权限。请先在目标数据库创建仅具备只读权限的独立账号并验证拒绝 INSERT/UPDATE/DELETE/DDL 与存储过程，再保存并点击“核验通过”。"
        type="warning"
        :closable="false"
        show-icon
        style="margin-bottom: 14px"
      />
      <el-alert v-if="credentialError" :title="credentialError" type="error" show-icon :closable="false" style="margin-bottom: 12px" />
      <div v-loading="credentialLoading">
        <el-form label-position="top">
          <el-form-item label="选择数据源">
            <el-select v-model="credentialSourceId" filterable placeholder="选择数据源" style="width: 100%" @change="loadCredential">
              <el-option v-for="s in sources" :key="s.id" :label="`${s.name}（${s.type}）`" :value="s.id" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="credentialInfo" label="当前状态">
            <el-tag :type="credentialInfo.attested ? 'success' : (credentialInfo.configured ? 'warning' : 'info')">
              {{ credentialInfo.attested ? `已核验（修订 v${credentialInfo.revision}）` : (credentialInfo.configured ? `已配置待核验（修订 v${credentialInfo.revision}）` : '尚未配置') }}
            </el-tag>
          </el-form-item>
          <el-form-item label="只读数据库账号" required>
            <el-input v-model="credentialForm.username" maxlength="128" autocomplete="off" placeholder="例如：svc_readonly" />
          </el-form-item>
          <el-form-item label="账号密码" required>
            <el-input v-model="credentialForm.password" type="password" show-password autocomplete="new-password" placeholder="保存后密码立即从浏览器内存清除" />
          </el-form-item>
        </el-form>
      </div>
      <template #footer>
        <div class="dialog-footer-split">
          <div>
            <el-popconfirm v-if="credentialInfo?.configured" title="删除后依赖该数据源的所有服务将无法调试或发布，确定删除？" @confirm="deleteCredential">
              <template #reference>
                <el-button type="danger" plain :loading="credentialSaving">删除凭据</el-button>
              </template>
            </el-popconfirm>
          </div>
          <div class="dialog-footer-actions">
            <el-button @click="credentialDialog = false">关闭</el-button>
            <el-button type="primary" plain :loading="credentialSaving" @click="saveCredential">保存凭据</el-button>
            <el-button
              v-if="credentialInfo?.configured && !credentialInfo?.attested"
              type="primary"
              :loading="credentialSaving"
              @click="attestCredential"
            >
              核验通过
            </el-button>
          </div>
        </div>
      </template>
    </el-dialog>

    <!-- Service Authorized Spaces Dialog -->
    <el-dialog v-model="grantsDialog" :title="`已授权服务空间 · ${grantsTitle}`" width="min(620px, 94vw)">
      <el-table v-loading="grantsLoading" :data="grantsRows" max-height="340" empty-text="暂未授权任何服务空间">
        <el-table-column prop="spaceName" label="服务空间" min-width="180" />
        <el-table-column label="空间状态" width="100">
          <template #default="s">
            <el-tag :type="s.row.spaceEnabled ? 'success' : 'info'" size="small">{{ s.row.spaceEnabled ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="限流 (次/分)" width="120">
          <template #default="s">{{ s.row.limitPerMinute }}</template>
        </el-table-column>
      </el-table>
    </el-dialog>

    <!-- External Published Call Verification Dialog -->
    <el-dialog v-model="verifyDialog" title="外部接口调用验证（仅针对已发布版本）" width="min(840px, 95vw)" @close="clearVerifyState">
      <div v-loading="verifyLoading">
        <el-alert v-if="verifyError" :title="verifyError" type="error" show-icon :closable="false" style="margin-bottom: 12px" />
        <template v-if="verifyService">
          <el-alert
            :title="`正在调用线上版本 v${verifyService.publishedVersion}（${verifyService.definition.method} /api/data-service/${verifyService.definition.path}）。请求不携带平台 Cookie，401 不会影响当前登录态；密钥仅暂存于弹窗内存中，关闭后立即清除。`"
            type="info"
            :closable="false"
            show-icon
            style="margin-bottom: 12px"
          />
          <el-alert
            v-if="verifyService.definition.method === 'GET'"
            title="GET 方法会将查询参数拼接在 URL 中，请勿在此验证中填写真实敏感数据。"
            type="warning"
            :closable="false"
            show-icon
            style="margin-bottom: 12px"
          />

          <el-form label-position="top">
            <el-form-item label="服务空间密钥 (Bearer Token)" required>
              <el-input v-model="verifyToken" type="password" show-password autocomplete="off" placeholder="粘贴服务空间密钥" />
            </el-form-item>
            <div class="verify-grid">
              <el-form-item v-for="p in verifyService.definition.parameters" :key="p.name" :label="`${p.name} (${p.type})${p.required ? ' *' : ''}`">
                <el-select v-if="p.type === 'BOOLEAN'" v-model="verifyValues[p.name]" clearable placeholder="true / false">
                  <el-option label="true" value="true" />
                  <el-option label="false" value="false" />
                </el-select>
                <el-input v-else v-model="verifyValues[p.name]" clearable :placeholder="`输入 ${p.name}`" />
              </el-form-item>
              <el-form-item label="页码 (page)">
                <el-input-number v-model="verifyPage" :min="1" :max="10000" />
              </el-form-item>
              <el-form-item label="每页条数 (size)">
                <el-input-number v-model="verifySize" :min="1" :max="verifyService.definition.maxPageSize || 100" />
              </el-form-item>
            </div>
          </el-form>

          <div class="preview-block">
            <div class="preview-title">请求预览</div>
            <pre class="code-preview">{{ verifyPreview }}</pre>
          </div>

          <div v-if="verifyResponse" class="preview-block" style="margin-top: 12px">
            <div class="preview-title">
              响应状态：<el-tag :type="verifyResponse.ok ? 'success' : 'danger'" size="small">HTTP {{ verifyResponse.status }}</el-tag>
              <span style="margin-left: 8px">耗时 {{ verifyResponse.durationMs }} ms</span>
            </div>
            <pre class="code-preview">{{ verifyResponse.body || '(空响应体)' }}</pre>
          </div>
        </template>
      </div>
      <template #footer>
        <el-button @click="verifyDialog = false">关闭</el-button>
        <el-button type="primary" :loading="verifySending" :disabled="!verifyService" @click="sendExternalVerify">发送调用</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.services-page { height: 100%; display: flex; flex-direction: column; min-height: 0; }
.list { display: flex; flex-direction: column; flex: 1; min-height: 0; padding: 14px; background: #fff; border: 1px solid var(--el-border-color-lighter); border-radius: 4px; box-shadow: var(--el-box-shadow-lighter); }
.list .el-pagination { flex: none; padding: 12px 0 0; justify-content: flex-end; }
.dialog-footer-split { display: flex; justify-content: space-between; align-items: center; width: 100%; }
.dialog-footer-actions { display: flex; gap: 8px; }
.verify-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 16px; }
.preview-block { border: 1px solid var(--el-border-color-lighter); border-radius: 6px; padding: 10px 12px; background: #fafcff; }
.preview-title { font-size: 13px; font-weight: 600; margin-bottom: 8px; color: var(--ui-text-primary); }
.code-preview { margin: 0; padding: 10px 12px; background: #fff; border: 1px solid #e4ebf3; border-radius: 4px; font-family: Consolas, "SFMono-Regular", monospace; font-size: 12px; white-space: pre-wrap; word-break: break-all; max-height: 220px; overflow: auto; }
@media (max-width: 700px) {
  .list { padding: 10px; min-height: 0; }
  .verify-grid { grid-template-columns: 1fr; }
}
</style>

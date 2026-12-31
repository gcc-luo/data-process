<script setup>
import { computed, inject, nextTick, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { authorizedRequest, sessionExpired } from './auth.js'
import { allowedDepartmentParents, departmentName } from './organization.js'
import { menuIconOptions, menuIconPath } from './menu-icons.js'
import RefreshIcon from './RefreshIcon.vue'
import DirectoryPanelHeader from './DirectoryPanelHeader.vue'

const props = defineProps({ view: { type: String, default: 'departments' } })
const emit = defineEmits(['navigation-updated'])
const can = inject('canPermission', () => false)
const emptyData = () => ({ departments: [], departmentOptions: [], roles: [], users: [], menus: [], permissionCatalog: [], assignablePermissionCodes: [] })
const data = ref(emptyData())
const error = ref('')
const message = ref('')
const search = ref('')
const enabledFilter = ref('')
const departmentFilter = ref('')
const appliedSearch = ref('')
const appliedEnabledFilter = ref('')
const appliedDepartmentFilter = ref('')
const deptTree = ref(null)
const departmentTreeSearch = ref('')
watch([departmentTreeSearch, deptTree, () => data.value.departmentOptions], async () => { await nextTick(); deptTree.value?.filter(departmentTreeSearch.value.trim()) })
function filterDepartmentTree(value, node) { return !value || node.name.toLowerCase().includes(value.toLowerCase()) }
const departmentTreeRows = computed(() => nested(data.value.departmentOptions))
const departmentDescendants = computed(() => {
  const selected = appliedDepartmentFilter.value
  if (selected === '' || selected == null) return null
  const ids = new Set([Number(selected)])
  let changed = true
  while (changed) {
    changed = false
    for (const item of data.value.departmentOptions) if (item.parentId != null && ids.has(item.parentId) && !ids.has(item.id)) { ids.add(item.id); changed = true }
  }
  return ids
})
function selectDepartment(node) { departmentFilter.value = node.id }
function clearDepartmentFilter() { departmentFilter.value = ''; deptTree.value?.setCurrentKey(null) }
function applyListQuery() {
  appliedSearch.value = search.value.trim()
  appliedEnabledFilter.value = enabledFilter.value
  appliedDepartmentFilter.value = departmentFilter.value
}
const pageSizeOptions = [10, 20, 50, 100]
const pageSizes = ref({ roles: 10, users: 10, permissions: 10, audit: 10 })
const pages = ref({ roles: 1, users: 1, permissions: 1, audit: 1 })
const departmentDialog = ref(false)
const roleDialog = ref(false)
const userDialog = ref(false)
const menuDialog = ref(false)
const permissionDialog = ref(false)
const passwordDialog = ref(false)
const auditAction = ref('')
const auditEvents = ref([])
const auditTotal = ref(0)
const auditLoadedAction = ref('')
const auditBusy = ref(false)
const auditCatalog = ref({ actions: [], objectTypes: [], results: [] })
const auditDetail = ref(null)
const auditDetailOpen = ref(false)
const loading = ref(false)
const auditActor = ref('')
const auditResult = ref('')
const auditFrom = ref('')
const auditTo = ref('')
const auditTone = computed(() => auditDetail.value?.result === 'SUCCESS' ? 'success' : auditDetail.value?.result === 'FAILURE' ? 'danger' : 'neutral')
const auditTimeText = computed(() => auditDetail.value?.occurredAtText || timeText(auditDetail.value?.occurredAt))
const auditObjectText = computed(() => {
  const row = auditDetail.value
  if (!row) return '—'
  const type = row.objectTypeLabel || row.objectType
  return [type, row.objectId].filter(value => value !== null && value !== undefined && value !== '').join(' · ') || '—'
})
const auditIcons = {
  actor: 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8ZM4.5 20a7.5 7.5 0 0 1 15 0',
  ip: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18ZM3 12h18M12 3c2.5 2.4 3.8 5.5 3.8 9S14.5 18.6 12 21c-2.5-2.4-3.8-5.5-3.8-9S9.5 5.4 12 3Z',
  object: 'M12 3.5 20 8v8l-8 4.5L4 16V8l8-4.5ZM4 8l8 4.5L20 8M12 12.5v8',
  agent: 'M4.5 5.5h15a1 1 0 0 1 1 1v11a1 1 0 0 1-1 1h-15a1 1 0 0 1-1-1v-11a1 1 0 0 1 1-1ZM7.5 10l2.4 2.4-2.4 2.4M12.8 15h3.9',
  note: 'M7 4h7l4 4v12H7ZM14 4v4h4M10 12.5h5M10 16h5',
  lock: 'M7.5 10.5V8a4.5 4.5 0 0 1 9 0v2.5M6 10.5h12v9H6z'
}
function auditDetailText() {
  const row = auditDetail.value
  if (!row) return ''
  return [
    '审计详情' + (row.id != null ? ' #' + row.id : ''),
    '时间：' + auditTimeText.value,
    '操作者：' + (row.username || '系统或未知账号'),
    '操作：' + (row.actionLabel || row.action || '—'),
    '对象：' + auditObjectText.value,
    '结果：' + (row.resultLabel || row.result || '—'),
    'IP：' + (row.ip || '—'),
    '终端：' + (row.userAgent || '—'),
    '说明：' + (row.message || '—')
  ].join('\n')
}
async function copyAuditText(value, label) {
  if (!value) return
  try {
    if (navigator.clipboard?.writeText) await navigator.clipboard.writeText(value)
    else {
      const textarea = document.createElement('textarea')
      textarea.value = value
      textarea.setAttribute('readonly', '')
      textarea.style.position = 'fixed'
      textarea.style.opacity = '0'
      document.body.appendChild(textarea)
      textarea.select()
      document.execCommand('copy')
      textarea.remove()
    }
    ElMessage.success(label + '已复制')
  } catch { ElMessage.error('复制失败，请手动选择文本') }
}
const importDialog = ref(false)
const importFile = ref(null)
const importResult = ref(null)
const importBusy = ref(false)
const onlineDialog = ref(false)
const onlineRows = ref([])
const onlineBusy = ref(false)
const roleUsersDialog = ref(false)
const roleUsersRows = ref([])
const roleUsersRole = ref(null)
function timeText(value) { return value ? String(value).replace('T', ' ').slice(0, 19) : '—' }
function fmtEpoch(value) {
  if (!value) return '—'
  const d = new Date(value)
  const pad = n => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}
function downloadBlob(blob, filename) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url; link.download = filename
  document.body.appendChild(link); link.click(); link.remove()
  URL.revokeObjectURL(url)
}
async function exportCsv(path, filename) {
  try {
    const response = await fetch(path, { credentials: 'same-origin' })
    if (sessionExpired(response)) return
    if (!response.ok) throw new Error('导出失败，请检查权限')
    downloadBlob(await response.blob(), filename)
  } catch (e) { error.value = e.message }
}
function exportUsers() { void exportCsv('/api/organization/users/export', 'users.csv') }
function exportAudit() {
  const query = new URLSearchParams()
  if (auditAction.value) query.set('action', auditAction.value)
  if (auditActor.value.trim()) query.set('actor', auditActor.value.trim())
  if (auditResult.value) query.set('result', auditResult.value)
  if (auditFrom.value) query.set('from', auditFrom.value)
  if (auditTo.value) query.set('to', auditTo.value)
  void exportCsv(`/api/organization/audit/export?${query}`, 'audit.csv')
}
function openImport() { importFile.value = null; importResult.value = null; importDialog.value = true }
function downloadTemplate() { downloadBlob(new Blob(['\uFEFF账号,姓名,密码,部门ID,手机,邮箱\r\nzhangsan,张三,Str0ng-Pass!1,1,13800000000,zhangsan@example.com\r\n'], { type: 'text/csv;charset=UTF-8' }), 'users-template.csv') }
async function submitImport() {
  if (!importFile.value) { importResult.value = { error: '请先选择 CSV 文件' }; return }
  importBusy.value = true
  try {
    const form = new FormData()
    form.append('file', importFile.value)
    const response = await authorizedRequest('/api/organization/users/import', { method: 'POST', body: form })
    const payload = await response.json().catch(() => null)
    if (!response.ok) throw new Error(payload?.error || '导入失败')
    importResult.value = payload
    await load()
  } catch (e) { importResult.value = { error: e.message } } finally { importBusy.value = false }
}
async function openOnline() {
  onlineDialog.value = true
  onlineBusy.value = true
  try {
    const response = await fetch('/api/organization/online', { credentials: 'same-origin' })
    if (sessionExpired(response)) return
    if (!response.ok) throw new Error('读取在线会话失败')
    onlineRows.value = await response.json()
  } catch (e) { error.value = e.message } finally { onlineBusy.value = false }
}
async function kickSession(row) {
  try { await ElMessageBox.confirm(`确定踢下线「${row.username}」的该会话？`, '踢下线', { type: 'warning', confirmButtonText: '踢下线', cancelButtonText: '取消' }) } catch { return }
  if (await mutate(`/online/${row.sessionId}/kick`, undefined, '会话已踢下线')) await openOnline()
}
async function openRoleUsers(role) {
  roleUsersRole.value = role
  roleUsersDialog.value = true
  try {
    const response = await fetch(`/api/organization/roles/${role.id}/users`, { credentials: 'same-origin' })
    if (sessionExpired(response)) return
    if (!response.ok) throw new Error('读取角色用户失败')
    roleUsersRows.value = await response.json()
  } catch (e) { error.value = e.message }
}
function openAuditDetail(row) { auditDetail.value = row; auditDetailOpen.value = true }
async function loadAuditCatalog() {
  try {
    const response = await fetch('/api/organization/audit/catalog', { credentials: 'same-origin' })
    if (response.ok) auditCatalog.value = await response.json()
  } catch { /* Keep empty filter options when the catalog cannot be loaded. */ }
}
const permissionRole = ref(null)
const selectedPermissions = ref([])
const permissionTree = ref(null)
const permissionSearch = ref('')
const permissionSelectedCount = ref(0)
const passwordTarget = ref(null)
const newPassword = ref('')
const departmentForm = ref({ id: null, name: '', parentId: null, sortOrder: 0, leader: '', phone: '', email: '', enabled: true })
const roleForm = ref({ id: null, name: '', roleKey: '', description: '', sortOrder: 0, enabled: true })
const userForm = ref({ id: null, username: '', nickname: '', email: '', phone: '', password: '', departmentId: null, enabled: true, roles: [] })
const menuForm = ref({ id: null, name: '', parentId: null, menuType: 'M', sortOrder: 0, routePath: '', component: '', icon: '', visible: true, enabled: true })
const selectedMenuIcon = computed(() => menuIconOptions.find(item => item.key === menuForm.value.icon) || null)
const platformMenu = row => !!row.component && !row.component.startsWith('system')

const componentOptions = [
  ['system', '系统管理目录'],
  ['system/departments', '部门管理'], ['system/roles', '角色管理'], ['system/users', '用户管理'], ['system/menus', '菜单管理'], ['system/permissions', '权限管理'], ['system/audit', '审计记录'],
]
const pageComponentOptions = componentOptions.filter(([value]) => value !== 'system')
const menuComponentOptions = computed(() => menuForm.value.menuType === 'D' ? componentOptions.filter(([value]) => value === 'system') : pageComponentOptions)

function matches(value, query) { return String(value ?? '').toLocaleLowerCase().includes(query) }
const filtered = computed(() => {
  const query = appliedSearch.value.toLocaleLowerCase()
  const enabled = appliedEnabledFilter.value || ''
  const matchState = item => enabled === '' || String(item.enabled) === enabled
  return {
    departments: data.value.departments.filter(item => matchState(item) && (!query || [item.name, item.id, item.leader, item.phone].some(value => matches(value, query)))),
    roles: data.value.roles.filter(item => matchState(item) && (!query || [item.name, item.roleKey, item.id].some(value => matches(value, query)))),
    users: data.value.users.filter(item => matchState(item) && (!departmentDescendants.value || departmentDescendants.value.has(item.departmentId)) && (!query || [item.username, item.nickname, item.email, item.phone, departmentName(data.value.departmentOptions, item.departmentId)].some(value => matches(value, query)))),
    menus: data.value.menus.filter(item => matchState(item) && (!query || [item.name, item.routePath, item.component].some(value => matches(value, query)))),
  }
})
function page(items, name) {
  const size = pageSizes.value[name]
  const totalPages = Math.max(1, Math.ceil(items.length / size))
  const index = Math.min(pages.value[name], totalPages)
  if (pages.value[name] !== index) pages.value[name] = index
  return items.slice((index - 1) * size, index * size)
}
watch([appliedSearch, appliedEnabledFilter, appliedDepartmentFilter], () => { pages.value = { roles: 1, users: 1, permissions: 1, audit: 1 } })

function nested(items, parentId = null) {
  return items.filter(item => item.parentId === parentId).map(item => ({ ...item, children: nested(items, item.id) }))
}
const departmentRows = computed(() => appliedSearch.value || (appliedEnabledFilter.value || '') !== '' ? filtered.value.departments : nested(data.value.departments))
const menuRows = computed(() => appliedSearch.value || (appliedEnabledFilter.value || '') !== '' ? filtered.value.menus : nested(data.value.menus))
const menuOptions = computed(() => nested(data.value.menus.filter(item => item.menuType !== 'F' && item.id !== menuForm.value.id)))

async function load() {
  loading.value = true
  try {
    const response = await fetch('/api/organization', { credentials: 'same-origin' })
    if (sessionExpired(response)) throw new Error('登录已失效，请重新登录')
    if (!response.ok) throw new Error(response.status === 403 ? '当前账号没有读取该模块的权限' : '无法读取系统管理数据')
    data.value = { ...emptyData(), ...(await response.json()) }
    error.value = ''
  } catch (e) { error.value = e.message } finally { loading.value = false }
}
async function mutate(path, body, success, method = 'POST') {
  try {
    error.value = ''
    const options = { method }
    if (body !== undefined) { options.headers = { 'Content-Type': 'application/json' }; options.body = JSON.stringify(body) }
    const response = await authorizedRequest(`/api/organization${path}`, options)
    if (sessionExpired(response)) throw new Error('登录已失效，请重新登录')
    if (!response.ok) {
      const payload = await response.json().catch(() => null)
      throw new Error(payload?.error || (response.status === 403 ? '当前账号没有组织管理权限' : '保存失败，请检查输入'))
    }
    message.value = success
    await load()
    emit('navigation-updated')
    return true
  } catch (e) { error.value = e.message; return false }
}

function openDepartment(item = null) {
  departmentForm.value = item ? { id: item.id, name: item.name, parentId: item.parentId, sortOrder: item.sortOrder, leader: item.leader || '', phone: item.phone || '', email: item.email || '', enabled: item.enabled } : { id: null, name: '', parentId: null, sortOrder: 0, leader: '', phone: '', email: '', enabled: true }
  departmentDialog.value = true
}
async function saveDepartment() {
  const form = departmentForm.value
  const { id, ...body } = form
  const ok = await mutate(id ? `/departments/${id}` : '/departments', body, id ? '部门信息已更新' : '部门已创建')
  if (ok) departmentDialog.value = false
}
function openRole(item = null) {
  roleForm.value = item ? { id: item.id, name: item.name, roleKey: item.roleKey, description: item.description || '', sortOrder: item.sortOrder, enabled: item.enabled } : { id: null, name: '', roleKey: '', description: '', sortOrder: 0, enabled: true }
  roleDialog.value = true
}
async function saveRole() {
  const form = roleForm.value
  const { id, ...body } = form
  const ok = await mutate(id ? `/roles/${id}` : '/roles', body, id ? '角色信息已更新' : '角色已创建')
  if (ok) roleDialog.value = false
}
async function setMenuVisible(item, visible) {
  const body = { name: item.name, parentId: item.parentId, menuType: item.menuType, sortOrder: item.sortOrder, routePath: item.routePath, component: item.component, icon: item.icon, visible, enabled: item.enabled }
  await mutate(`/menus/${item.id}`, body, visible ? '菜单已设为显示' : '菜单已设为隐藏')
}
async function openPermissions(item) {
  permissionRole.value = item
  selectedPermissions.value = [...item.permissions]
  permissionSearch.value = ''
  permissionDialog.value = true
  await nextTick()
  permissionTree.value?.setCheckedKeys(selectedPermissions.value, false)
  updatePermissionSelection()
}
async function savePermissions() {
  const permissions = permissionTree.value?.getCheckedKeys(true) || selectedPermissions.value
  if (await mutate(`/roles/${permissionRole.value.id}/permissions`, { permissions }, '角色操作权限已更新')) permissionDialog.value = false
}
function updatePermissionSelection(_node, state) {
  selectedPermissions.value = state?.checkedKeys?.filter(key => data.value.permissionCatalog.some(item => item.code === key)) || permissionTree.value?.getCheckedKeys(true) || []
  permissionSelectedCount.value = selectedPermissions.value.length
}
function filterPermissionNode(value, item) {
  const query = String(value || '').trim().toLocaleLowerCase()
  return !query || [item.label, item.code, item.description].some(value => String(value || '').toLocaleLowerCase().includes(query))
}
function openUser(item = null) {
  userForm.value = item ? { id: item.id, username: item.username, nickname: item.nickname || '', email: item.email || '', phone: item.phone || '', password: '', departmentId: item.departmentId, enabled: item.enabled, roles: [...item.roles] } : { id: null, username: '', nickname: '', email: '', phone: '', password: '', departmentId: data.value.departmentOptions.find(department => department.enabled)?.id ?? null, enabled: true, roles: [] }
  userDialog.value = true
}
async function saveUser() {
  const form = userForm.value
  const { id, ...body } = form
  if (id && !can('system.user.update') && can('system.user.assign_roles')) {
    if (await mutate(`/users/${id}/roles`, { roles: form.roles }, '用户角色已更新')) userDialog.value = false
    return
  }
  const ok = await mutate(id ? `/users/${id}` : '/users', body, id ? '用户信息已更新' : '用户已创建')
  if (ok) userDialog.value = false
}
async function toggleUserEnabled(item) {
  if (item.enabled) {
    try { await ElMessageBox.confirm(`确定停用用户「${item.username}」？停用后该用户将无法登录。`, '停用用户', { type: 'warning' }) } catch { return }
  }
  await mutate(`/users/${item.id}/enabled`, { enabled: !item.enabled }, item.enabled ? '用户已停用' : '用户已启用')
}
function openMenu(item = null) {
  menuForm.value = item ? { id: item.id, name: item.name, parentId: item.parentId, menuType: item.menuType, sortOrder: item.sortOrder, routePath: item.routePath, component: item.component, icon: item.icon, visible: item.visible, enabled: item.enabled } : { id: null, name: '', parentId: null, menuType: 'M', sortOrder: 0, routePath: '', component: 'system/users', icon: '', visible: true, enabled: true }
  menuDialog.value = true
}
watch(() => menuForm.value.menuType, type => {
  if (type === 'D') { menuForm.value.routePath = ''; menuForm.value.component = 'system' }
  if (type === 'F') { menuForm.value.routePath = ''; menuForm.value.component = '' }
  if (type === 'M' && (!menuForm.value.component || menuForm.value.component === 'system')) menuForm.value.component = 'system/users'
})
async function saveMenu() {
  const form = menuForm.value
  const { id, ...body } = form
  const ok = await mutate(id ? `/menus/${id}` : '/menus', body, id ? '菜单信息已更新' : '菜单已创建')
  if (ok) menuDialog.value = false
}

function roleLabels(ids) { return ids.map(id => data.value.roles.find(role => role.id === id)?.name ?? `角色 ${id}`).join('、') || '暂无角色' }
function menuTypeLabel(type) { return ({ D: '目录', M: '菜单', F: '按钮' })[type] || type }
function menuName(id) { return data.value.menus.find(item => item.id === id)?.name ?? `菜单 ${id}` }
const permissionTreeRows = computed(() => {
  const groups = new Map()
  for (const entry of data.value.permissionCatalog) {
    if (!groups.has(entry.moduleCode)) groups.set(entry.moduleCode, { id: `module:${entry.moduleCode}`, label: entry.moduleName, moduleCode: entry.moduleCode, children: [] })
    const assigned = permissionRole.value?.permissions?.includes(entry.code) ?? false
    const grantable = data.value.assignablePermissionCodes.includes(entry.code)
    groups.get(entry.moduleCode).children.push({ id: entry.code, code: entry.code, label: entry.actionName, description: entry.description, disabled: !grantable && !assigned })
  }
  return [...groups.values()]
})
const allPermissionCount = computed(() => data.value.permissionCatalog.length)
const allPermissionsSelected = computed(() => allPermissionCount.value > 0 && permissionSelectedCount.value === allPermissionCount.value)
const permissionRows = computed(() => {
  const query = appliedSearch.value.toLocaleLowerCase()
  return data.value.permissionCatalog.filter(item => !query || [item.moduleName, item.moduleCode, item.actionName, item.code, item.description].some(value => matches(value, query)))
})
watch([filtered, permissionRows, pageSizes], () => {
  const totals = { roles: filtered.value.roles.length, users: filtered.value.users.length, permissions: permissionRows.value.length, audit: auditTotal.value }
  for (const name of ['roles', 'users', 'permissions', 'audit']) pages.value[name] = Math.min(pages.value[name], Math.max(1, Math.ceil(totals[name] / pageSizes.value[name])))
}, { deep: true })
function setAllPermissions(checked) {
  const keys = checked ? [...new Set([...data.value.assignablePermissionCodes, ...(permissionRole.value?.permissions || [])])] : []
  permissionTree.value?.setCheckedKeys(keys, false)
  updatePermissionSelection()
}
watch(permissionSearch, value => permissionTree.value?.filter(value))

async function confirmDelete(path, label, success) {
  try {
    await ElMessageBox.confirm(`确定删除${label}？`, '删除确认', { type: 'warning' })
    await mutate(path, undefined, success, 'DELETE')
  } catch { /* Cancelled by the operator. */ }
}
function setPassword(item) { passwordTarget.value = item; newPassword.value = ''; passwordDialog.value = true }
async function resetPassword() {
  if (await mutate(`/users/${passwordTarget.value.id}/password`, { password: newPassword.value }, '密码已重置，原会话将失效')) passwordDialog.value = false
}

async function loadAudit(reset = false) {
  if (auditBusy.value) return
  auditBusy.value = true
  try {
    const action = (auditAction.value || '').trim()
    if (reset || action !== auditLoadedAction.value) pages.value.audit = 1
    const size = pageSizes.value.audit
    const query = new URLSearchParams({ limit: String(size), offset: String((pages.value.audit - 1) * size) })
    if (action) query.set('action', action)
    if (auditActor.value.trim()) query.set('actor', auditActor.value.trim())
    if (auditResult.value) query.set('result', auditResult.value)
    if (auditFrom.value) query.set('from', auditFrom.value)
    if (auditTo.value) query.set('to', auditTo.value)
    const response = await fetch(`/api/organization/audit?${query}`, { credentials: 'same-origin' })
    if (sessionExpired(response)) throw new Error('登录已失效，请重新登录')
    if (!response.ok) throw new Error('读取审计记录失败，请检查权限')
    auditTotal.value = Number(response.headers.get('X-Total-Count') || 0)
    auditEvents.value = await response.json()
    auditLoadedAction.value = action; error.value = ''
    const maxPage = Math.max(1, Math.ceil(auditTotal.value / size))
    if (pages.value.audit > maxPage) { pages.value.audit = maxPage; auditBusy.value = false; return loadAudit() }
  } catch (e) { error.value = e.message } finally { auditBusy.value = false }
}
function changeAuditSize() { pages.value.audit = 1; void loadAudit() }
watch(() => props.view, view => { search.value = ''; enabledFilter.value = ''; departmentFilter.value = ''; appliedSearch.value = ''; appliedEnabledFilter.value = ''; appliedDepartmentFilter.value = ''; if (view === 'audit') { void loadAuditCatalog(); loadAudit(true) } }, { immediate: true })
onMounted(load)
</script>

<template>
  <section class="organization-page" :class="{ 'organization-users-page': props.view === 'users' }">
    <el-alert v-if="error" class="notice" :title="error" type="error" :closable="true" show-icon @close="error = ''" />
    <el-alert v-if="message" class="notice" :title="message" type="success" :closable="true" show-icon @close="message = ''" />

    <template v-if="props.view === 'departments'">
      <div class="toolbar list-query-toolbar">
        <div class="list-query-controls"><el-input v-model="search" clearable placeholder="搜索部门名称、负责人或编号" @keyup.enter="applyListQuery" /><el-select v-model="enabledFilter" clearable placeholder="部门状态"><el-option label="启用" value="true" /><el-option label="停用" value="false" /></el-select><el-button type="primary" @click="applyListQuery">查询</el-button></div>
        <div class="list-query-actions"><el-button v-if="can('system.department.create')" class="toolbar-add" type="primary" @click="openDepartment()">新增</el-button><el-button class="refresh-button" title="刷新" aria-label="刷新" @click="load"><RefreshIcon /></el-button></div>
      </div>
      <el-table :data="departmentRows" row-key="id" :tree-props="{ children: 'children' }" default-expand-all v-loading="loading">
        <el-table-column prop="name" label="部门名称" min-width="190" />
        <el-table-column prop="id" label="部门编号" min-width="100" />
        <el-table-column label="上级部门" min-width="150"><template #default="scope">{{ departmentName(data.departments, scope.row.parentId) }}</template></el-table-column>
        <el-table-column prop="leader" label="负责人" min-width="130"><template #default="scope">{{ scope.row.leader || '—' }}</template></el-table-column>
        <el-table-column prop="phone" label="联系电话" min-width="140"><template #default="scope">{{ scope.row.phone || '—' }}</template></el-table-column>
        <el-table-column prop="sortOrder" label="排序" width="90" />
        <el-table-column label="状态" width="100"><template #default="scope"><el-tag :type="scope.row.enabled ? 'success' : 'info'" effect="light">{{ scope.row.enabled ? '启用' : '停用' }}</el-tag></template></el-table-column>
        <el-table-column v-if="can('system.department.update') || can('system.department.delete')" label="操作" width="190" fixed="right"><template #default="scope"><el-button v-if="can('system.department.update')" link type="primary" @click="openDepartment(scope.row)">修改</el-button><el-button v-if="can('system.department.delete')" link type="danger" @click="confirmDelete(`/departments/${scope.row.id}`, `部门「${scope.row.name}」`, '部门已删除')">删除</el-button></template></el-table-column>
      </el-table>
    </template>

    <template v-else-if="props.view === 'roles'">
      <div class="toolbar list-query-toolbar">
        <div class="list-query-controls"><el-input v-model="search" clearable placeholder="搜索角色名称、权限字符或编号" @keyup.enter="applyListQuery" /><el-select v-model="enabledFilter" clearable placeholder="角色状态"><el-option label="启用" value="true" /><el-option label="停用" value="false" /></el-select><el-button type="primary" @click="applyListQuery">查询</el-button></div>
        <div class="list-query-actions"><el-button v-if="can('system.role.create')" class="toolbar-add" type="primary" @click="openRole()">新增</el-button><el-button class="refresh-button" title="刷新" aria-label="刷新" @click="load"><RefreshIcon /></el-button></div>
      </div>
      <el-table :data="page(filtered.roles, 'roles')" row-key="id" v-loading="loading">
        <el-table-column prop="name" label="角色名称" min-width="150" />
        <el-table-column prop="roleKey" label="权限字符" min-width="170" />
        <el-table-column prop="sortOrder" label="排序" width="85" />
        <el-table-column label="状态" width="95"><template #default="scope"><el-tag :type="scope.row.enabled ? 'success' : 'info'" effect="light">{{ scope.row.enabled ? '启用' : '停用' }}</el-tag></template></el-table-column>
        <el-table-column label="操作" min-width="220" fixed="right"><template #default="scope"><el-button v-if="can('system.role.update')" link type="primary" @click="openRole(scope.row)">修改</el-button><el-button v-if="can('system.role.assign_permissions')" link type="primary" @click="openPermissions(scope.row)">配置操作权限</el-button><el-button v-if="can('system.role.read')" link @click="openRoleUsers(scope.row)">查看用户</el-button><el-button v-if="can('system.role.delete')" link type="danger" @click="confirmDelete(`/roles/${scope.row.id}`, `角色「${scope.row.name}」`, '角色已删除')">删除</el-button></template></el-table-column>
      </el-table>
      <el-pagination v-model:current-page="pages.roles" v-model:page-size="pageSizes.roles" class="pagination" layout="total, sizes, prev, pager, next, jumper" :page-sizes="pageSizeOptions" :total="filtered.roles.length" />
    </template>

    <template v-else-if="props.view === 'users'">
      <div class="users-layout">
        <div class="dept-tree-card catalog-panel">
          <DirectoryPanelHeader v-model="departmentTreeSearch" title="组织机构" placeholder="搜索组织机构"><span class="dept-tree-tools"><el-button link :disabled="departmentFilter === '' || departmentFilter == null" @click="clearDepartmentFilter">清除</el-button></span></DirectoryPanelHeader>
          <div class="dept-tree-scroll">
            <el-tree ref="deptTree" :filter-node-method="filterDepartmentTree" :data="departmentTreeRows" node-key="id" highlight-current default-expand-all :expand-on-click-node="false" :props="{ label: 'name', children: 'children' }" @node-click="selectDepartment">
              <template #default="{ data: node }"><span class="dept-node" :class="{ 'dept-disabled': !node.enabled }"><span class="dept-node-name">{{ node.name }}</span><span v-if="!node.enabled" class="dept-disabled-tag">停用</span></span></template>
            </el-tree>
            <div v-if="!departmentTreeRows.length" class="dept-tree-empty">暂无部门数据</div>
          </div>
        </div>
        <div class="users-main">
      <div class="toolbar list-query-toolbar">
        <div class="list-query-controls"><el-input v-model="search" clearable placeholder="搜索账号、姓名、部门或手机号" @keyup.enter="applyListQuery" /><el-select v-if="can('system.user.read')" v-model="enabledFilter" clearable placeholder="用户状态"><el-option label="启用" value="true" /><el-option label="停用" value="false" /></el-select><el-button type="primary" @click="applyListQuery">查询</el-button></div>
        <div class="list-query-actions"><el-button v-if="can('system.user.create')" class="toolbar-add" type="primary" @click="openUser()">新增</el-button><el-button v-if="can('system.user.read')" @click="exportUsers">导出</el-button><el-button v-if="can('system.user.create')" @click="openImport">导入</el-button><el-button v-if="can('system.user.read')" @click="openOnline">在线用户</el-button><el-button class="refresh-button" title="刷新" aria-label="刷新" @click="load"><RefreshIcon /></el-button></div>
      </div>
      <el-table class="users-table" :data="page(filtered.users, 'users')" row-key="id" v-loading="loading">
        <el-table-column prop="username" label="用户账号" min-width="140" />
        <el-table-column v-if="can('system.user.read')" prop="nickname" label="用户姓名" min-width="140" />
        <el-table-column v-if="can('system.user.read')" label="所属部门" min-width="150"><template #default="scope">{{ departmentName(data.departmentOptions, scope.row.departmentId) }}</template></el-table-column>
        <el-table-column v-if="can('system.user.read')" prop="phone" label="手机号码" min-width="140"><template #default="scope">{{ scope.row.phone || '—' }}</template></el-table-column>
        <el-table-column label="角色" min-width="180"><template #default="scope">{{ roleLabels(scope.row.roles) }}</template></el-table-column>
        <el-table-column v-if="can('system.user.read') || can('system.user.set_status')" label="状态" width="95"><template #default="scope"><el-tag :type="scope.row.enabled ? 'success' : 'info'" effect="light">{{ scope.row.enabled ? '启用' : '停用' }}</el-tag></template></el-table-column>
        <el-table-column v-if="can('system.user.read')" label="创建时间" min-width="160"><template #default="scope">{{ timeText(scope.row.createdAt) }}</template></el-table-column>
        <el-table-column v-if="can('system.user.read')" label="最后登录" min-width="160"><template #default="scope">{{ timeText(scope.row.lastLoginAt) }}</template></el-table-column>
        <el-table-column label="操作" min-width="300" fixed="right"><template #default="scope"><el-button v-if="can('system.user.update') || can('system.user.assign_roles')" link type="primary" @click="openUser(scope.row)">{{ can('system.user.update') ? '修改' : '分配角色' }}</el-button><el-button v-if="can('system.user.set_status')" link @click="toggleUserEnabled(scope.row)">{{ scope.row.enabled ? '停用' : '启用' }}</el-button><el-button v-if="can('system.user.reset_password')" link @click="setPassword(scope.row)">重置密码</el-button><el-button v-if="can('system.user.delete')" link type="danger" @click="confirmDelete(`/users/${scope.row.id}`, `用户「${scope.row.username}」`, '用户已删除')">删除</el-button></template></el-table-column>
      </el-table>
      <el-pagination v-model:current-page="pages.users" v-model:page-size="pageSizes.users" class="pagination" layout="total, sizes, prev, pager, next, jumper" :page-sizes="pageSizeOptions" :total="filtered.users.length" />
        </div>
      </div>
    </template>

    <template v-else-if="props.view === 'menus'">
      <div class="toolbar list-query-toolbar">
        <div class="list-query-controls"><el-input v-model="search" clearable placeholder="搜索菜单名称或路由" @keyup.enter="applyListQuery" /><el-select v-model="enabledFilter" clearable placeholder="菜单状态"><el-option label="启用" value="true" /><el-option label="停用" value="false" /></el-select><el-button type="primary" @click="applyListQuery">查询</el-button></div>
        <div class="list-query-actions"><el-button v-if="can('system.menu.create')" class="toolbar-add" type="primary" @click="openMenu()">新增</el-button><el-button class="refresh-button" title="刷新" aria-label="刷新" @click="load"><RefreshIcon /></el-button></div>
      </div>
      <el-table :data="menuRows" row-key="id" :tree-props="{ children: 'children' }" default-expand-all v-loading="loading">
        <el-table-column prop="name" label="菜单名称" min-width="180" />
        <el-table-column label="类型" width="100"><template #default="scope"><el-tag effect="plain">{{ menuTypeLabel(scope.row.menuType) }}</el-tag></template></el-table-column>
        <el-table-column label="图标" width="130"><template #default="scope"><span v-if="scope.row.icon" class="menu-icon-cell"><svg viewBox="0 0 24 24" aria-hidden="true"><path :d="menuIconPath(scope.row.icon)" /></svg><span>{{ scope.row.icon }}</span></span><span v-else>—</span></template></el-table-column>
        <el-table-column prop="routePath" label="路由地址" min-width="190"><template #default="scope">{{ scope.row.routePath || '—' }}</template></el-table-column>
        <el-table-column prop="sortOrder" label="排序" width="85" />
        <el-table-column label="显示" width="100"><template #default="scope"><el-switch :model-value="scope.row.visible" :disabled="!can('system.menu.update') || [9,94].includes(scope.row.id) || ['system','system/permissions'].includes(scope.row.component) || platformMenu(scope.row)" @change="setMenuVisible(scope.row, $event)" /></template></el-table-column>
        <el-table-column label="状态" width="90"><template #default="scope"><el-tag :type="scope.row.enabled ? 'success' : 'info'" effect="light">{{ scope.row.enabled ? '启用' : '停用' }}</el-tag></template></el-table-column>
        <el-table-column v-if="can('system.menu.update') || can('system.menu.delete')" label="操作" width="150" fixed="right"><template #default="scope"><el-button v-if="can('system.menu.update')" link type="primary" :disabled="platformMenu(scope.row)" @click="openMenu(scope.row)">修改</el-button><el-button v-if="can('system.menu.delete')" link type="danger" :disabled="[94].includes(scope.row.id) || ['system/permissions'].includes(scope.row.component) || platformMenu(scope.row)" @click="confirmDelete(`/menus/${scope.row.id}`, `菜单「${scope.row.name}」`, '菜单已删除')">删除</el-button></template></el-table-column>
      </el-table>
    </template>

    <template v-else-if="props.view === 'permissions'">
      <div class="toolbar list-query-toolbar">
        <div class="list-query-controls"><el-input v-model="search" clearable placeholder="搜索模块、操作或权限码" @keyup.enter="applyListQuery" /><el-button type="primary" @click="applyListQuery">查询</el-button></div>
        <div class="list-query-actions"><el-button class="refresh-button" title="刷新" aria-label="刷新" @click="load"><RefreshIcon /></el-button></div>
      </div>
      <el-alert title="权限点由平台后端登记并逐接口校验。此目录用于查看与授权，新增操作需先在后端实现对应校验，避免配置出无效权限。" type="info" :closable="false" show-icon />
      <el-table :data="page(permissionRows, 'permissions')" row-key="code" v-loading="loading">
        <el-table-column prop="moduleName" label="所属模块" min-width="150" />
        <el-table-column prop="actionName" label="操作" min-width="110" />
        <el-table-column prop="code" label="权限码" min-width="250"><template #default="scope"><code>{{ scope.row.code }}</code></template></el-table-column>
        <el-table-column prop="description" label="用途说明" min-width="260" />
      </el-table>
      <el-pagination v-model:current-page="pages.permissions" v-model:page-size="pageSizes.permissions" class="pagination" layout="total, sizes, prev, pager, next, jumper" :page-sizes="pageSizeOptions" :total="permissionRows.length" />
      <el-empty v-if="!permissionRows.length" description="暂无权限点或当前账号无权查看" />
    </template>

    <template v-else-if="props.view === 'audit'">
      <div class="pane">
        <div class="toolbar audit-toolbar list-query-toolbar"><div class="list-query-controls"><el-select v-model="auditAction" clearable filterable placeholder="操作类型（可留空）"><el-option v-for="item in auditCatalog.actions" :key="item.code" :label="item.label" :value="item.code" /></el-select><el-select v-model="auditResult" clearable placeholder="结果"><el-option label="成功" value="SUCCESS" /><el-option label="失败" value="FAILURE" /></el-select><el-input v-model="auditActor" clearable placeholder="操作者账号" class="audit-actor" @keyup.enter="loadAudit(true)" /><el-input v-model="auditFrom" type="datetime-local" class="audit-time" aria-label="开始时间" /><el-input v-model="auditTo" type="datetime-local" class="audit-time" aria-label="结束时间" /><el-button type="primary" @click="loadAudit(true)">查询</el-button></div><div class="list-query-actions"><el-button v-if="can('system.audit.read')" @click="exportAudit">导出</el-button><el-button class="refresh-button" title="刷新" aria-label="刷新" @click="loadAudit(true)"><RefreshIcon /></el-button></div></div>
        <el-alert title="登录失败等没有关联账号的记录显示为系统或未知账号。" type="info" :closable="false" show-icon />
        <el-table :data="auditEvents" class="audit-table" v-loading="auditBusy">
          <el-table-column label="时间" min-width="180"><template #default="scope">{{ scope.row.occurredAtText || String(scope.row.occurredAt || '').replace('T', ' ') }}</template></el-table-column>
          <el-table-column label="操作者" min-width="170"><template #default="scope">{{ scope.row.username || '系统或未知账号' }}</template></el-table-column>
          <el-table-column label="IP" min-width="130"><template #default="scope">{{ scope.row.ip || '—' }}</template></el-table-column>
          <el-table-column label="操作" min-width="170"><template #default="scope">{{ scope.row.actionLabel || scope.row.action }}</template></el-table-column>
          <el-table-column label="对象类型" min-width="120"><template #default="scope">{{ scope.row.objectTypeLabel || scope.row.objectType }}</template></el-table-column>
          <el-table-column prop="objectId" label="对象编号" min-width="120" />
          <el-table-column label="结果" min-width="110"><template #default="scope"><el-tag :type="scope.row.result === 'SUCCESS' ? 'success' : 'danger'" effect="light">{{ scope.row.resultLabel || scope.row.result }}</el-tag></template></el-table-column>
          <el-table-column label="详情" width="80"><template #default="scope"><el-button link type="primary" @click="openAuditDetail(scope.row)">查看</el-button></template></el-table-column>
        </el-table>
        <el-pagination v-model:current-page="pages.audit" v-model:page-size="pageSizes.audit" class="pagination" layout="total, sizes, prev, pager, next, jumper" :page-sizes="pageSizeOptions" :total="auditTotal" :disabled="auditBusy" @current-change="loadAudit()" @size-change="changeAuditSize" />
      </div>
    </template>

    <el-dialog v-model="departmentDialog" :title="departmentForm.id ? '修改部门' : '新增部门'" width="min(620px, 95vw)">
      <el-form :model="departmentForm" label-position="top" class="form-grid" @submit.prevent="saveDepartment">
        <el-form-item label="部门名称" required><el-input v-model="departmentForm.name" maxlength="160" show-word-limit /></el-form-item>
        <el-form-item label="上级部门"><el-select v-model="departmentForm.parentId" clearable placeholder="无上级部门"><el-option v-for="item in allowedDepartmentParents(data.departmentOptions, departmentForm.id)" :key="item.id" :label="item.name" :value="item.id" /></el-select></el-form-item>
        <el-form-item label="负责人"><el-input v-model="departmentForm.leader" maxlength="160" /></el-form-item>
        <el-form-item label="联系电话"><el-input v-model="departmentForm.phone" maxlength="48" /></el-form-item>
        <el-form-item v-if="can('system.user.update') || !userForm.id" label="邮箱"><el-input v-model="departmentForm.email" maxlength="160" /></el-form-item>
        <el-form-item label="显示排序"><el-input-number v-model="departmentForm.sortOrder" :min="0" :max="100000" /></el-form-item>
        <el-form-item label="状态"><el-switch v-model="departmentForm.enabled" active-text="启用" inactive-text="停用" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="departmentDialog = false">取消</el-button><el-button type="primary" @click="saveDepartment">保存</el-button></template>
    </el-dialog>

    <el-dialog v-model="roleDialog" :title="roleForm.id ? '修改角色' : '新增角色'" width="min(620px, 95vw)">
      <el-form :model="roleForm" label-position="top" class="form-grid">
        <el-form-item label="角色名称" required><el-input v-model="roleForm.name" maxlength="160" /></el-form-item>
        <el-form-item label="权限字符" required><el-input v-model="roleForm.roleKey" maxlength="160" placeholder="例如 data_operator" /></el-form-item>
        <el-form-item label="显示排序"><el-input-number v-model="roleForm.sortOrder" :min="0" :max="100000" /></el-form-item>
        <el-form-item label="状态"><el-switch v-model="roleForm.enabled" active-text="启用" inactive-text="停用" /></el-form-item>
        <el-form-item label="备注" class="full-row"><el-input v-model="roleForm.description" type="textarea" :rows="3" maxlength="500" show-word-limit /></el-form-item>
      </el-form>
      <template #footer><el-button @click="roleDialog = false">取消</el-button><el-button type="primary" @click="saveRole">保存</el-button></template>
    </el-dialog>

    <el-dialog v-model="permissionDialog" class="role-permission-dialog" width="min(820px, 95vw)" top="4vh" :close-on-click-modal="false">
      <template #header>
        <div class="permission-dialog-heading">
          <div><h2>配置角色操作权限</h2><p>角色「{{ permissionRole?.name }}」可按模块整体授权，也可以只勾选具体操作。</p></div>
          <el-tag effect="plain">按操作控制</el-tag>
        </div>
      </template>
      <div class="permission-dialog-toolbar">
        <el-input v-model="permissionSearch" clearable placeholder="搜索模块、操作名称或权限码" aria-label="搜索权限">
          <template #prefix><svg viewBox="0 0 20 20" aria-hidden="true"><circle cx="8.5" cy="8.5" r="5.7"/><path d="m13 13 4 4"/></svg></template>
        </el-input>
        <el-button @click="setAllPermissions(!allPermissionsSelected)">{{ allPermissionsSelected ? '清空选择' : '全选所有操作' }}</el-button>
      </div>
      <el-alert title="只能新增你自己已拥有的操作权限。目标角色已有但你未拥有的权限可以取消，不能再次授予。" type="info" :closable="false" show-icon />
      <div class="permission-tree-scroll">
        <el-tree ref="permissionTree" :data="permissionTreeRows" node-key="id" show-checkbox default-expand-all :expand-on-click-node="false" :filter-node-method="filterPermissionNode" :props="{ label: 'label', children: 'children', disabled: 'disabled' }" @check="updatePermissionSelection">
          <template #default="{ data: item, node }">
            <div class="permission-tree-node" :class="{ 'permission-tree-module': !item.code }">
              <span class="permission-tree-label">{{ node.label }}</span>
              <code v-if="item.code">{{ item.code }}</code>
              <small v-if="item.description">{{ item.description }}</small>
              <span v-if="item.children?.length" class="permission-tree-count">{{ item.children.length }} 项操作</span>
            </div>
          </template>
        </el-tree>
      </div>
      <template #footer>
        <div class="permission-dialog-footer"><span>已选择 <strong>{{ permissionSelectedCount }}</strong> / {{ allPermissionCount }} 项操作权限</span><div><el-button @click="permissionDialog = false">取消</el-button><el-button type="primary" @click="savePermissions">保存权限</el-button></div></div>
      </template>
    </el-dialog>

    <el-dialog v-model="userDialog" :title="userForm.id ? (can('system.user.update') ? '修改用户' : '为用户分配角色') : '新增用户'" width="min(680px, 95vw)" @closed="userForm.password = ''">
      <el-form :model="userForm" label-position="top" class="form-grid">
        <el-form-item v-if="can('system.user.update') || !userForm.id" label="用户账号" required><el-input v-model="userForm.username" autocomplete="off" maxlength="160" :disabled="!!userForm.id && !can('system.user.update')" /></el-form-item>
        <el-form-item v-if="can('system.user.update') || !userForm.id" label="用户姓名"><el-input v-model="userForm.nickname" maxlength="160" :disabled="!!userForm.id && !can('system.user.update')" /></el-form-item>
        <el-form-item v-if="!userForm.id" label="初始密码" required><el-input v-model="userForm.password" type="password" show-password autocomplete="new-password" placeholder="至少8位，含大小写/数字/特殊字符中三类" /></el-form-item>
        <el-form-item v-if="can('system.user.update') || !userForm.id" label="所属部门" required><el-select v-model="userForm.departmentId" placeholder="请选择部门" :disabled="!!userForm.id && !can('system.user.update')"><el-option v-for="item in data.departmentOptions" :key="item.id" :label="item.name" :value="item.id" :disabled="!item.enabled && item.id !== userForm.departmentId" /></el-select></el-form-item>
        <el-form-item v-if="can('system.user.update') || !userForm.id" label="手机号码"><el-input v-model="userForm.phone" maxlength="48" :disabled="!!userForm.id && !can('system.user.update')" /></el-form-item>
        <el-form-item v-if="can('system.user.update') || !userForm.id" label="邮箱"><el-input v-model="userForm.email" maxlength="160" :disabled="!!userForm.id && !can('system.user.update')" /></el-form-item>
        <el-form-item v-if="can('system.user.assign_roles')" label="角色"><el-select v-model="userForm.roles" multiple collapse-tags collapse-tags-tooltip placeholder="选择角色" :disabled="userForm.id === 1"><el-option v-for="item in data.roles" :key="item.id" :label="item.name" :value="item.id" /></el-select></el-form-item>
        <el-form-item v-else label="角色"><span>{{ roleLabels(userForm.roles) }}</span></el-form-item>
        <el-form-item v-if="can('system.user.set_status')" label="状态"><el-switch v-model="userForm.enabled" active-text="启用" inactive-text="停用" /></el-form-item>
        <el-form-item v-else-if="!userForm.id" label="初始状态"><span>启用（默认）</span></el-form-item>
      </el-form>
      <template #footer><el-button @click="userDialog = false">取消</el-button><el-button v-if="userForm.id ? can('system.user.update') || can('system.user.assign_roles') : can('system.user.create')" type="primary" @click="saveUser">保存</el-button></template>
    </el-dialog>

    <el-dialog v-model="menuDialog" :title="menuForm.id ? '修改菜单' : '新增菜单'" width="min(680px, 95vw)">
      <el-form :model="menuForm" label-position="top" class="form-grid">
        <el-form-item label="菜单名称" required><el-input v-model="menuForm.name" maxlength="160" /></el-form-item>
        <el-form-item label="上级菜单"><el-tree-select v-model="menuForm.parentId" :data="menuOptions" node-key="id" clearable check-strictly default-expand-all :disabled="menuForm.component === 'system' || menuForm.component === 'system/menus'" :props="{ label: 'name', children: 'children', value: 'id' }" placeholder="顶级菜单" /></el-form-item>
        <el-form-item label="菜单类型" required><el-select v-model="menuForm.menuType" :disabled="menuForm.id === 9 || menuForm.id === 94"><el-option label="目录" value="D" /><el-option label="菜单" value="M" /></el-select></el-form-item>
        <el-form-item label="显示排序"><el-input-number v-model="menuForm.sortOrder" :min="0" :max="100000" /></el-form-item>
        <el-form-item v-if="menuForm.menuType === 'M'" label="路由地址" required><el-input v-model="menuForm.routePath" maxlength="255" placeholder="例如 /system/users" /></el-form-item>
        <el-form-item v-if="menuForm.menuType !== 'F'" label="组件标识" :required="menuForm.menuType === 'M'"><el-select v-model="menuForm.component" filterable :disabled="menuForm.id === 9 || menuForm.id === 94"><el-option v-for="[value, label] in menuComponentOptions" :key="value" :label="label" :value="value" /></el-select></el-form-item>
        <el-form-item v-if="menuForm.menuType !== 'F'" label="菜单图标" class="full-row">
          <div class="menu-icon-picker">
            <el-select v-model="menuForm.icon" class="menu-icon-select" clearable filterable placeholder="选择图标" aria-label="选择菜单图标">
              <template #prefix><svg v-if="selectedMenuIcon" class="menu-icon-glyph" viewBox="0 0 24 24" aria-hidden="true"><path :d="selectedMenuIcon.path" /></svg></template>
              <el-option v-for="item in menuIconOptions" :key="item.key" :label="item.label" :value="item.key">
                <span class="menu-icon-option"><svg viewBox="0 0 24 24" aria-hidden="true"><path :d="item.path" /></svg><span>{{ item.label }}</span><small>{{ item.key }}</small></span>
              </el-option>
            </el-select>
            <span class="menu-icon-help">{{ selectedMenuIcon ? `已选：${selectedMenuIcon.label}` : '清空后使用默认图标' }}，侧边栏会同步显示。</span>
          </div>
        </el-form-item>
        <el-form-item label="显示状态"><el-switch v-model="menuForm.visible" active-text="显示" inactive-text="隐藏" /></el-form-item>
        <el-form-item label="菜单状态"><el-switch v-model="menuForm.enabled" active-text="启用" inactive-text="停用" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="menuDialog = false">取消</el-button><el-button type="primary" @click="saveMenu">保存</el-button></template>
    </el-dialog>

    <el-dialog v-model="auditDetailOpen" class="audit-detail-dialog" title="审计详情" width="min(640px, 95vw)">
      <template #header>
        <div class="audit-detail-heading">
          <span class="audit-detail-mark" :class="'is-' + auditTone">
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 3.5 19 6v6c0 4.2-2.9 7.4-7 8.5-4.1-1.1-7-4.3-7-8.5V6l7-2.5Z" /><path v-if="auditTone === 'danger'" d="M12 9.2v4.2M12 16.3v.2" /><path v-else d="m8.9 12.1 2.1 2.1 4.1-4.4" /></svg>
          </span>
          <div class="audit-detail-head">
            <div class="audit-detail-title-row">
              <h2>审计详情</h2>
              <span class="audit-detail-result" :class="'is-' + auditTone"><i aria-hidden="true" />{{ auditDetail?.resultLabel || auditDetail?.result || '未知结果' }}</span>
            </div>
            <p><template v-if="auditDetail?.id != null">记录 #{{ auditDetail.id }} · </template>系统操作留痕</p>
          </div>
        </div>
      </template>
      <div v-if="auditDetail" class="audit-detail-body">
        <dl class="audit-sheet">
          <div class="audit-sheet-cell">
            <dt>操作时间</dt>
            <dd>{{ auditTimeText }}</dd>
          </div>
          <div class="audit-sheet-cell">
            <dt>操作类型</dt>
            <dd>{{ auditDetail.actionLabel || auditDetail.action || '—' }}</dd>
          </div>
          <div class="audit-sheet-cell">
            <dt>操作者</dt>
            <dd>{{ auditDetail.username || '系统或未知账号' }}</dd>
          </div>
          <div class="audit-sheet-cell">
            <dt>来源 IP</dt>
            <dd class="audit-value-mono">{{ auditDetail.ip || '—' }}<el-button v-if="auditDetail.ip" link type="primary" class="audit-copy" title="复制 IP" aria-label="复制 IP" @click="copyAuditText(auditDetail.ip, 'IP')">复制</el-button></dd>
          </div>
          <div class="audit-sheet-cell audit-sheet-wide">
            <dt>操作对象</dt>
            <dd>{{ auditObjectText }}</dd>
          </div>
          <div class="audit-sheet-cell audit-sheet-wide">
            <dt>终端</dt>
            <dd class="audit-value-mono audit-value-agent">{{ auditDetail.userAgent || '—' }}<el-button v-if="auditDetail.userAgent" link type="primary" class="audit-copy" title="复制终端信息" aria-label="复制终端信息" @click="copyAuditText(auditDetail.userAgent, '终端信息')">复制</el-button></dd>
          </div>
        </dl>
        <section class="audit-detail-note" :class="'is-' + auditTone">
          <svg class="audit-note-icon" viewBox="0 0 24 24" aria-hidden="true"><path :d="auditIcons.note" /></svg>
          <div class="audit-note-body"><span class="audit-note-label">说明</span><p :class="{ 'is-empty': !auditDetail.message }">{{ auditDetail.message || '无补充说明' }}</p></div>
        </section>
      </div>
      <template #footer>
        <div class="audit-detail-footer">
          <span class="audit-detail-readonly"><svg viewBox="0 0 24 24" aria-hidden="true"><path :d="auditIcons.lock" /></svg>只读记录 · 不支持修改</span>
          <div class="audit-detail-actions">
            <el-button @click="copyAuditText(auditDetailText(), '详情')">复制详情</el-button>
            <el-button type="primary" @click="auditDetailOpen = false">关闭</el-button>
          </div>
        </div>
      </template>
    </el-dialog>

    <el-dialog v-model="importDialog" title="导入用户" width="min(560px, 95vw)">
      <p class="dialog-hint">CSV 列：账号,姓名,密码,部门ID,手机,邮箱；密码需符合强度策略；逐行导入，失败行单独提示。</p>
      <div class="import-row"><el-button @click="downloadTemplate">下载模板</el-button><input type="file" accept=".csv,text/csv" @change="event => importFile = event.target.files[0] || null" /></div>
      <el-alert v-if="importResult?.error" :title="importResult.error" type="error" :closable="false" show-icon style="margin-top:12px" />
      <template v-if="importResult && !importResult.error">
        <el-alert :title="`成功导入 ${importResult.created} 行`" type="success" :closable="false" show-icon style="margin-top:12px" />
        <el-table v-if="importResult.errors?.length" :data="importResult.errors" size="small" style="margin-top:12px"><el-table-column prop="row" label="行号" width="80" /><el-table-column prop="error" label="原因" /></el-table>
      </template>
      <template #footer><el-button @click="importDialog = false">关闭</el-button><el-button type="primary" :loading="importBusy" @click="submitImport">开始导入</el-button></template>
    </el-dialog>

    <el-dialog v-model="onlineDialog" title="在线用户" width="min(760px, 95vw)">
      <el-table :data="onlineRows" v-loading="onlineBusy" row-key="sessionId">
        <el-table-column prop="username" label="账号" min-width="120" />
        <el-table-column prop="nickname" label="姓名" min-width="120" />
        <el-table-column prop="ip" label="IP" min-width="130" />
        <el-table-column label="登录时间" min-width="160"><template #default="scope">{{ fmtEpoch(scope.row.loginAt) }}</template></el-table-column>
        <el-table-column prop="userAgent" label="终端" min-width="200" show-overflow-tooltip />
        <el-table-column label="操作" width="100"><template #default="scope"><el-button v-if="can('system.user.set_status')" link type="primary" @click="kickSession(scope.row)">踢下线</el-button></template></el-table-column>
      </el-table>
      <template #footer><el-button class="refresh-button" title="刷新" aria-label="刷新" @click="openOnline"><RefreshIcon /></el-button><el-button @click="onlineDialog = false">关闭</el-button></template>
    </el-dialog>

    <el-dialog v-model="roleUsersDialog" :title="`角色用户 · ${roleUsersRole?.name || ''}`" width="min(560px, 95vw)">
      <el-table :data="roleUsersRows" row-key="id">
        <el-table-column prop="username" label="账号" min-width="140" />
        <el-table-column prop="nickname" label="姓名" min-width="140" />
        <el-table-column label="状态" width="90"><template #default="scope"><el-tag :type="scope.row.enabled ? 'success' : 'info'" effect="light">{{ scope.row.enabled ? '启用' : '停用' }}</el-tag></template></el-table-column>
      </el-table>
    </el-dialog>

    <el-dialog v-model="passwordDialog" title="重置密码" width="min(460px, 95vw)" @closed="newPassword = ''">
      <p class="dialog-hint">为 {{ passwordTarget?.username }} 设置新密码，原有会话将失效。</p>
      <el-input v-model="newPassword" type="password" show-password autocomplete="new-password" placeholder="至少8位，含大小写/数字/特殊字符中三类" />
      <template #footer><el-button @click="passwordDialog = false">取消</el-button><el-button type="primary" @click="resetPassword">重置密码</el-button></template>
    </el-dialog>
  </section>
</template>

<style scoped>
.organization-page{min-width:0;color:#25364a}.notice{margin-bottom:12px}.toolbar{display:flex;align-items:center;gap:10px;margin:0 0 10px;padding:10px 12px;background:#fff;border:1px solid #e5eaf0;border-radius:4px}.toolbar .el-input{width:min(340px,100%)}.toolbar .el-select{width:150px}.toolbar .toolbar-add{margin-left:auto}.el-table{width:100%;background:#fff}.pagination{display:flex;justify-content:flex-end;flex-wrap:wrap;gap:8px;margin:14px 0 0}.pane{padding:12px;background:#fff;border:1px solid #e5eaf0;border-radius:4px}.audit-toolbar{margin:0 0 10px;padding:0;border:0;flex-wrap:wrap}.audit-toolbar .el-select{width:240px}.audit-actor{width:160px}.audit-time{width:210px}.import-row{display:flex;align-items:center;gap:12px}.audit-table{margin-top:10px}.menu-state-switch{margin-left:8px}.form-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:0 18px}.form-grid .el-form-item{margin-bottom:16px}.form-grid .full-row{grid-column:1/-1}.form-grid :deep(.el-select),.form-grid :deep(.el-tree-select){width:100%}.dialog-hint{margin:0 0 16px;color:#66788a}.check-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px 12px}.pagination span{align-self:center;color:#556579}
.menu-icon-picker{display:flex;align-items:center;gap:12px;width:100%}.menu-icon-select{max-width:340px}.menu-icon-glyph,.menu-icon-cell svg,.menu-icon-option svg{width:17px;height:17px;flex:none;fill:none;stroke:currentColor;stroke-width:1.7;stroke-linecap:round;stroke-linejoin:round}.menu-icon-cell{display:inline-flex;align-items:center;gap:8px;color:#536982}.menu-icon-option{display:flex;align-items:center;gap:9px}.menu-icon-option small{margin-left:auto;color:#96a4b5;font-size:11px}.menu-icon-help{color:#8190a3;font-size:12px}
.organization-users-page{display:flex;flex-direction:column;min-height:100%}
.organization-users-page .users-layout{flex:1;min-height:0}
.users-layout{display:flex;gap:12px;align-items:stretch}
.dept-tree-card{width:clamp(180px,15%,210px);flex:none}
.dept-tree-header{display:flex;align-items:center;justify-content:space-between;padding:8px 8px;border-bottom:1px solid var(--color-border);font-weight:600;color:var(--ui-text-primary);font-size:13px}
.dept-tree-tools{display:flex;gap:2px}
.dept-tree-tools .el-button{font-size:12px;padding:0 4px}
.dept-tree-scroll{flex:1;min-height:0;overflow:auto;padding:10px 8px}
.dept-tree-scroll :deep(.el-tree-node__content){height:36px;border-radius:8px}
.dept-tree-scroll :deep(.el-tree-node.is-current > .el-tree-node__content){background:var(--color-sidebar-active);color:var(--color-primary);font-weight:500}
.dept-node{display:flex;align-items:center;gap:4px;min-width:0;flex:1;font-size:var(--ui-common-size)}
.dept-node-name{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.dept-disabled{color:#a8abb2}
.dept-disabled-tag{font-size:10px;color:#a8abb2;border:1px solid #e4e7ed;border-radius:3px;padding:0 3px}
.dept-tree-empty{padding:16px;text-align:center;color:#8796a9;font-size:12px}
.users-main{display:flex;flex:1;flex-direction:column;min-width:0;min-height:0}
.organization-users-page .users-table{flex:1;min-height:0;background:#fff}
.organization-users-page .users-main .pagination{display:flex;flex:none;align-items:center;justify-content:flex-end;min-height:50px;margin-top:auto;padding:0 12px;border-top:1px solid #e5eaf0;background:#fff}
@media(max-width:900px){.organization-users-page{min-height:0}.organization-users-page .users-layout{flex:initial;min-height:0}.organization-users-page .users-table{flex:initial;min-height:auto}.organization-users-page .users-main .pagination{margin-top:14px}.users-layout{flex-direction:column}.dept-tree-card{width:100%}.dept-tree-scroll{max-height:220px}}
@media(min-width:1440px){.toolbar{gap:clamp(10px,.65vw,16px)}.toolbar .el-input{width:clamp(340px,23vw,480px)}.pane{padding:clamp(12px,.8vw,20px)}}
@media(max-width:720px){.toolbar{flex-wrap:wrap}.toolbar .el-input{width:100%}.toolbar .el-select{flex:1;min-width:135px}.form-grid{grid-template-columns:1fr}.form-grid .full-row{grid-column:auto}.check-grid{grid-template-columns:1fr}.menu-icon-picker{align-items:flex-start;flex-direction:column}.menu-icon-select{width:100%;max-width:none}}
:global(.audit-detail-dialog.el-dialog){display:flex;flex-direction:column;max-height:calc(100dvh - 48px);overflow:hidden;border:1px solid #dfe7f1;border-radius:12px;box-shadow:0 22px 64px rgba(25,44,72,.2)}
:global(.audit-detail-dialog .el-dialog__header){flex:none;margin:0;padding:20px 26px 16px;border-bottom:1px solid #edf1f6}
:global(.audit-detail-dialog .el-dialog__headerbtn){top:18px;right:20px;width:32px;height:32px;border-radius:7px;color:#8291a4}
:global(.audit-detail-dialog .el-dialog__headerbtn:hover){background:#f1f5fa;color:#3d536e}
:global(.audit-detail-dialog .el-dialog__body){flex:1 1 auto;min-height:0;overflow:auto;padding:0}
:global(.audit-detail-dialog .el-dialog__footer){flex:none;margin:0;padding:0;border-top:1px solid #e8edf3}
.audit-detail-heading{display:flex;align-items:flex-start;gap:12px;padding-right:30px}
.audit-detail-mark{width:38px;height:38px;display:grid;place-items:center;flex:none;border:1px solid #dbe8f8;border-radius:10px;background:#eef4fc;color:#3578c4}
.audit-detail-mark svg{width:19px;height:19px;fill:none;stroke:currentColor;stroke-width:1.6;stroke-linecap:round;stroke-linejoin:round}
.audit-detail-mark.is-success{border-color:#d2ebde;background:#eef8f2;color:#2c8a63}
.audit-detail-mark.is-danger{border-color:#f3dad5;background:#fdf1ef;color:#c2554a}
.audit-detail-head{min-width:0}
.audit-detail-title-row{display:flex;align-items:center;gap:10px;flex-wrap:wrap}
.audit-detail-head h2{margin:0;color:#26384f;font-size:19px;font-weight:650;letter-spacing:.01em}
.audit-detail-head>p{margin:7px 0 0;color:#718198;font-size:12px;line-height:1.5}
.audit-detail-result{display:inline-flex;align-items:center;gap:6px;padding:3px 9px;border:1px solid #d8e7fa;border-radius:999px;background:#f5f9ff;color:#3975bd;font-size:11.5px;font-weight:600}
.audit-detail-result i{width:6px;height:6px;border-radius:50%;background:currentColor}
.audit-detail-result.is-success{border-color:#cfeadd;background:#f2fbf6;color:#2c8a63}
.audit-detail-result.is-danger{border-color:#f3d8d2;background:#fdf4f2;color:#c2554a}
.audit-sheet{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:1px;margin:0;border-bottom:1px solid #eef3f9;background:#eef3f9}
.audit-sheet-cell{display:grid;grid-template-columns:68px minmax(0,1fr);align-items:baseline;gap:10px;min-width:0;padding:13px 26px;background:#fff;transition:background .16s ease}
.audit-sheet-wide{grid-column:1/-1}
.audit-sheet-cell:hover{background:#fbfdff}
.audit-sheet dt{color:#8a99ac;font-size:11.5px;font-weight:600;letter-spacing:.06em}
.audit-sheet dd{margin:0;color:#2c4056;font-size:13px;line-height:1.6;word-break:break-word}
.audit-sheet dd.audit-value-mono{color:#31465e;font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,"Liberation Mono",monospace;font-size:12.5px;letter-spacing:-.01em}
.audit-sheet dd.audit-value-agent{max-height:104px;overflow:auto;padding-right:6px}
.audit-copy{margin-left:6px;padding:0;height:auto;min-height:0;vertical-align:baseline;opacity:0;transition:opacity .16s ease}
.audit-sheet-cell:hover .audit-copy,.audit-copy:focus-visible{opacity:1}
@media(hover:none){.audit-copy{opacity:1}}
.audit-detail-note{display:flex;gap:12px;margin:18px 26px 20px;padding:14px 16px;border:1px solid #e6edf6;border-radius:10px;background:#f8fafd}
.audit-detail-note.is-success{border-color:#dcf0e5;background:#f7fcf9}
.audit-detail-note.is-danger{border-color:#f3ddd8;background:#fdf7f5}
.audit-note-icon{width:17px;height:17px;flex:none;margin-top:1px;fill:none;stroke:#8fa1b5;stroke-width:1.5;stroke-linecap:round;stroke-linejoin:round}
.audit-detail-note.is-success .audit-note-icon{stroke:#3d9a72}
.audit-detail-note.is-danger .audit-note-icon{stroke:#c96a5d}
.audit-note-body{min-width:0}
.audit-note-label{color:#8595a8;font-size:11.5px;font-weight:600;letter-spacing:.06em}
.audit-note-body p{margin:5px 0 0;color:#3c5068;font-size:13px;line-height:1.7;white-space:pre-wrap;word-break:break-word}
.audit-note-body p.is-empty{color:#93a2b5}
.audit-detail-footer{display:flex;align-items:center;justify-content:space-between;gap:14px;padding:13px 26px}
.audit-detail-readonly{display:inline-flex;align-items:center;gap:7px;color:#8b9aad;font-size:11.5px}
.audit-detail-readonly svg{width:13px;height:13px;fill:none;stroke:currentColor;stroke-width:1.5;stroke-linecap:round;stroke-linejoin:round}
.audit-detail-actions{display:flex;gap:9px}
.audit-detail-actions :deep(.el-button){margin:0}
@keyframes audit-rise{from{opacity:0;transform:translateY(8px)}to{opacity:1;transform:none}}
.audit-sheet,.audit-detail-note{animation:audit-rise .34s cubic-bezier(.22,.9,.24,1) both}
.audit-sheet{animation-delay:.04s}.audit-detail-note{animation-delay:.08s}
@media(prefers-reduced-motion:reduce){.audit-sheet,.audit-detail-note{animation:none}}
@media(max-width:700px){:global(.audit-detail-dialog.el-dialog){max-height:calc(100dvh - 24px);margin-top:12px!important;border-radius:9px}:global(.audit-detail-dialog .el-dialog__header){padding:16px 16px 13px}.audit-sheet{grid-template-columns:1fr}.audit-sheet-cell{grid-template-columns:64px minmax(0,1fr);gap:9px;padding:11px 16px}.audit-detail-note{margin:14px 16px 18px}.audit-detail-footer{align-items:flex-start;flex-direction:column;padding:11px 16px}.audit-detail-actions{align-self:flex-end}}
:global(.role-menu-dialog.el-dialog){display:flex;flex-direction:column;max-height:calc(100dvh - 48px);overflow:hidden;border:1px solid #dde6f0;border-radius:12px;box-shadow:0 22px 64px rgba(25,44,72,.2)}
:global(.role-menu-dialog .el-dialog__header){flex:none;margin:0;padding:0;border-bottom:1px solid #edf1f6}
:global(.role-menu-dialog .el-dialog__headerbtn){top:19px;right:20px;width:32px;height:32px;border-radius:7px;color:#8291a4}
:global(.role-menu-dialog .el-dialog__headerbtn:hover){background:#f1f5fa;color:#3d536e}
:global(.role-menu-dialog .el-dialog__body){display:flex;flex:1 1 auto;flex-direction:column;min-height:0;overflow:hidden;padding:0}
:global(.role-menu-dialog .el-dialog__footer){flex:none;margin:0;padding:0;border-top:1px solid #e8edf3}
.role-menu-header{padding:20px 26px 15px}.role-menu-title-row{display:flex;align-items:center;gap:11px;padding-right:34px}.role-menu-mark{width:34px;height:34px;display:grid;place-items:center;flex:none;border-radius:9px;background:#edf5ff;color:#347ccf;font-size:15px;font-weight:700}.role-menu-header h2{margin:0;color:#26384f;font-size:19px;font-weight:650;letter-spacing:.01em}.role-menu-role{max-width:190px;overflow:hidden;padding:5px 9px;border:1px solid #d8e7fa;border-radius:6px;background:#f5f9ff;color:#3975bd;font-size:12px;font-weight:600;text-overflow:ellipsis;white-space:nowrap}.role-menu-header>p{margin:9px 0 0 45px;color:#718198;font-size:12px;line-height:1.5}.role-menu-summary{display:flex;align-items:center;gap:8px;margin:13px 0 0 45px;color:#77879c;font-size:12px}.role-menu-dot{width:6px;height:6px;flex:none;border-radius:50%;background:#438ce8}.role-menu-count{display:inline-flex;align-items:center;gap:5px;margin-left:auto;padding:5px 9px;border-radius:6px;background:#eef5ff;color:#347bc9;font-weight:600}.role-menu-count strong{font-size:13px}
.role-menu-toolbar{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:12px 26px;border-bottom:1px solid #edf1f6;background:#fbfcfe}.role-menu-search{width:min(360px,45%)}.role-menu-search :deep(.el-input__wrapper){min-height:36px;border:1px solid #dfe6ef;border-radius:7px;background:#fff;box-shadow:none}.role-menu-search :deep(.el-input__wrapper.is-focus){border-color:#86b6ef;box-shadow:0 0 0 2px rgba(67,140,232,.1)}.role-menu-search :deep(.el-input__prefix-inner svg){width:15px;height:15px;fill:none;stroke:#8494a8;stroke-width:1.7}.role-menu-tools{display:flex;align-items:center;gap:7px}.role-menu-tools :deep(.el-button){height:34px;margin:0;padding:0 10px;border-radius:6px;font-size:12px}
.role-menu-tree-area{display:flex;flex:1 1 auto;min-height:0;padding:14px 26px 16px;background:#f7f9fc}.role-menu-tree-card{display:flex;flex:1;flex-direction:column;min-width:0;min-height:0;overflow:hidden;border:1px solid #e3eaf2;border-radius:8px;background:#fff}.role-menu-tree-caption{display:flex;flex:none;align-items:center;justify-content:space-between;gap:12px;height:36px;padding:0 14px;border-bottom:1px solid #edf1f6;background:#fbfcfe;color:#718198;font-size:11px}.role-menu-tree-caption span:first-child{font-weight:650;color:#4f627b}.role-menu-tree-caption span:last-child{color:#98a5b5}.role-menu-tree-scroll{position:relative;flex:1;min-height:0;overflow:auto;padding:8px 8px 10px}.role-menu-tree-scroll :deep(.el-tree){color:#40536c;font-size:13px}.role-menu-tree-scroll :deep(.el-tree-node__content){height:36px;margin:2px 4px;padding-right:8px;border-radius:5px}.role-menu-tree-scroll :deep(.el-tree-node__content:hover){background:#f2f7fd}.role-menu-tree-scroll :deep(.el-tree-node__expand-icon){color:#8192a8}.role-menu-tree-scroll :deep(.el-checkbox){margin-right:8px}.role-menu-tree-scroll :deep(.el-checkbox__inner){width:16px;height:16px;border-radius:4px}.role-menu-node{display:flex;align-items:center;gap:9px;width:100%;min-width:0}.role-menu-node-icon{width:16px;height:16px;display:grid;place-items:center;flex:none;color:#7e92ac}.role-menu-node-icon svg{width:15px;height:15px;fill:none;stroke:currentColor;stroke-width:1.5;stroke-linecap:round;stroke-linejoin:round}.role-menu-node-label{overflow:hidden;color:#40536c;text-overflow:ellipsis;white-space:nowrap}.role-menu-child-count{margin-left:auto;padding-right:4px;color:#98a6b7;font-size:10px}.role-menu-empty{position:absolute;inset:0;z-index:1;display:grid;place-items:center;background:#fff;color:#8796a9;font-size:13px}.role-menu-tree-note{display:flex;flex:none;align-items:center;gap:7px;padding:9px 13px;border-top:1px solid #edf1f6;color:#8493a6;font-size:11px}.role-menu-info{width:14px;height:14px;display:grid;place-items:center;border:1px solid #a4b2c2;border-radius:50%;font-size:9px}.role-menu-footer{display:flex;align-items:center;justify-content:space-between;gap:16px;padding:13px 26px;background:#fff}.role-menu-footer-note{display:flex;align-items:center;gap:7px;color:#8190a3;font-size:11px}.role-menu-footer-note strong{color:#536982;font-weight:650}.role-menu-footer-actions{display:flex;gap:9px}.role-menu-footer-actions :deep(.el-button){height:36px;margin:0;padding:0 16px;border-radius:6px;font-size:13px;font-weight:600}
@media(max-width:700px){:global(.role-menu-dialog.el-dialog){max-height:calc(100dvh - 24px);margin-top:12px!important;border-radius:9px}.role-menu-header{padding:16px 16px 13px}.role-menu-toolbar{align-items:stretch;flex-direction:column;padding:10px 14px;gap:8px}.role-menu-search{width:100%}.role-menu-tools{flex-wrap:wrap}.role-menu-tree-area{padding:10px 12px}.role-menu-tree-caption{padding:0 10px}.role-menu-tree-caption span:last-child{font-size:10px}.role-menu-footer{padding:11px 14px}}
@media(max-width:430px){.role-menu-title-row{gap:8px}.role-menu-header h2{font-size:17px}.role-menu-role{max-width:120px;font-size:11px}.role-menu-header>p,.role-menu-summary{margin-left:0}.role-menu-tools :deep(.el-button){flex:1;padding:0 7px;font-size:11px}.role-menu-footer{align-items:flex-start;flex-direction:column}.role-menu-footer-actions{align-self:flex-end}}
:global(.role-permission-dialog.el-dialog){display:flex;flex-direction:column;max-height:calc(100dvh - 48px);overflow:hidden;border:1px solid #dfe7f1;border-radius:12px;box-shadow:0 22px 64px rgba(25,44,72,.2)}
:global(.role-permission-dialog .el-dialog__header){flex:none;margin:0;padding:18px 24px;border-bottom:1px solid #edf1f6}
:global(.role-permission-dialog .el-dialog__body){display:flex;flex:1 1 auto;flex-direction:column;min-height:0;overflow:hidden;padding:0}
:global(.role-permission-dialog .el-dialog__footer){flex:none;margin:0;padding:12px 24px;border-top:1px solid #e8edf3}
.permission-dialog-heading{display:flex;align-items:center;justify-content:space-between;gap:14px;padding-right:30px}.permission-dialog-heading h2{margin:0;color:#26384f;font-size:19px;font-weight:650}.permission-dialog-heading p{margin:7px 0 0;color:#718198;font-size:12px;line-height:1.5}
.permission-dialog-toolbar{display:flex;align-items:center;gap:10px;padding:12px 24px;border-bottom:1px solid #edf1f6;background:#fbfcfe}.permission-dialog-toolbar .el-input{max-width:390px}.permission-dialog-toolbar :deep(.el-input__prefix-inner svg){width:15px;height:15px;fill:none;stroke:#8494a8;stroke-width:1.7}
.permission-tree-scroll{flex:1;min-height:250px;overflow:auto;padding:12px 24px;background:#f7f9fc}.permission-tree-scroll :deep(.el-tree){padding:8px 10px;border:1px solid #e3eaf2;border-radius:8px;background:#fff;color:#40536c}.permission-tree-scroll :deep(.el-tree-node__content){height:auto;min-height:36px;margin:2px 4px;border-radius:5px}.permission-tree-scroll :deep(.el-tree-node__content:hover){background:#f2f7fd}.permission-tree-scroll :deep(.el-checkbox){margin-right:8px}.permission-tree-node{display:flex;align-items:center;gap:10px;width:100%;min-height:34px;min-width:0;padding:3px 8px 3px 0}.permission-tree-label{color:#40536c;font-size:13px}.permission-tree-node code{color:#718198;font-size:11px}.permission-tree-node small{overflow:hidden;color:#95a1b0;font-size:11px;text-overflow:ellipsis;white-space:nowrap}.permission-tree-module .permission-tree-label{color:#263e5e;font-weight:650}.permission-tree-count{margin-left:auto;padding-right:10px;color:#91a0b2;font-size:11px}.permission-dialog-footer{display:flex;align-items:center;justify-content:space-between;gap:12px;color:#8190a3;font-size:12px}.permission-dialog-footer strong{color:#397dca}
@media(max-width:700px){:global(.role-permission-dialog.el-dialog){max-height:calc(100dvh - 24px);margin-top:12px!important;border-radius:9px}:global(.role-permission-dialog .el-dialog__header){padding:15px}.permission-dialog-toolbar{align-items:stretch;flex-direction:column;padding:10px 14px}.permission-dialog-toolbar .el-input{max-width:none}.permission-tree-scroll{padding:10px}.permission-tree-node{flex-wrap:wrap;gap:5px 9px}.permission-tree-node small{flex-basis:100%;padding-left:2px}.permission-dialog-footer{align-items:flex-start;flex-direction:column}.permission-dialog-footer>div{align-self:flex-end}}
</style>

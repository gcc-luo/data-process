<script setup>
import { computed, inject, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { objectRequest, getFieldLineage, saveFieldLineage } from '../../data-object-api.js'

const props = defineProps({ modelValue: Boolean, object: Object })
const emit = defineEmits(['update:modelValue'])
const canPermission = inject('canPermission', () => false)
const canManage = computed(() => canPermission('data.lineage.manage'))

const loading = ref(false), busy = ref(false), error = ref('')
const upstream = ref([]), downstream = ref([])
const draft = ref({}), saved = ref({})

const objectTitle = computed(() => props.object?.object?.name || props.object?.object?.identity?.table || '')
const fields = computed(() => (props.object?.fields || []).map(f => f.name))
const compareSources = (a, b) => a.objectId - b.objectId || a.fieldName.localeCompare(b.fieldName)

function normalize(edges) {
  const map = {}
  for (const edge of edges) {
    const list = map[edge.targetField] || (map[edge.targetField] = [])
    list.push({ objectId: edge.sourceObjectId, fieldName: edge.sourceField, objectName: edge.sourceObjectName || edge.sourceTable || `对象 ${edge.sourceObjectId}` })
  }
  for (const field of Object.keys(map)) map[field].sort(compareSources)
  return map
}
function cloneMap(map) {
  const copy = {}
  for (const field of Object.keys(map)) copy[field] = map[field].map(item => ({ ...item }))
  return copy
}
function edgeKey(map, field) {
  return JSON.stringify((map[field] || []).map(item => [item.objectId, item.fieldName]))
}
const dirtyFields = computed(() => fields.value.filter(field => edgeKey(draft.value, field) !== edgeKey(saved.value, field)))

async function load() {
  const id = props.object?.object?.id
  if (!id) return
  loading.value = true; error.value = ''
  try {
    const data = await getFieldLineage(id)
    upstream.value = data.upstream || []
    downstream.value = data.downstream || []
    const map = normalize(upstream.value)
    saved.value = cloneMap(map)
    draft.value = cloneMap(map)
  } catch (e) { error.value = e.message } finally { loading.value = false }
}
watch(() => props.modelValue, open => { if (open) load() })

function sourcesOf(field) { return draft.value[field] || [] }
function removeSource(field, index) {
  if (!canManage.value) return
  const next = (draft.value[field] || []).slice()
  next.splice(index, 1)
  const map = { ...draft.value }
  if (next.length) map[field] = next; else delete map[field]
  draft.value = map
}

const pickerOpen = ref(false)
const picker = reactive({ targetField: '', objectId: null, fieldName: '', objects: [], fields: [], objectLoading: false, fieldLoading: false, error: '' })
function openPicker(field) {
  picker.targetField = field; picker.objectId = null; picker.fieldName = ''; picker.fields = []; picker.objects = []; picker.error = ''
  pickerOpen.value = true
  void searchObjects('')
}
async function searchObjects(query) {
  picker.objectLoading = true
  try {
    const params = new URLSearchParams({ name: query || '', page: '1', size: '50' })
    const data = await objectRequest(`/api/data-objects?${params}`)
    const rows = (data.rows || []).map(item => {
      const name = item.name || item.identity.table
      return { id: item.id, name, label: `${name}（${item.identity.table}）` }
    })
    const selected = picker.objects.find(item => item.id === picker.objectId)
    picker.objects = selected && !rows.some(item => item.id === selected.id) ? [selected, ...rows] : rows
  } catch (e) { picker.error = e.message } finally { picker.objectLoading = false }
}
async function pickObject(id) {
  picker.objectId = id; picker.fieldName = ''; picker.fields = []
  if (!id) return
  picker.fieldLoading = true
  try {
    const detail = await objectRequest(`/api/data-objects/${id}`)
    const sameObject = id === props.object.object.id
    picker.fields = (detail.fields || []).filter(item => !(sameObject && item.name === picker.targetField)).map(item => item.name)
  } catch (e) { picker.error = e.message } finally { picker.fieldLoading = false }
}
function confirmPick() {
  if (!picker.objectId || !picker.fieldName) { picker.error = '请选择来源对象和字段'; return }
  const field = picker.targetField
  const existing = draft.value[field] || []
  if (existing.some(item => item.objectId === picker.objectId && item.fieldName === picker.fieldName)) { picker.error = '该来源字段已添加'; return }
  const chosen = picker.objects.find(item => item.id === picker.objectId)
  const next = existing.concat({ objectId: picker.objectId, fieldName: picker.fieldName, objectName: chosen?.name || `对象 ${picker.objectId}` }).sort(compareSources)
  draft.value = { ...draft.value, [field]: next }
  pickerOpen.value = false
}

async function save() {
  const changed = dirtyFields.value
  if (!changed.length) { ElMessage.info('没有需要保存的血缘变更'); return }
  try {
    await ElMessageBox.confirm(`确认保存字段血缘配置？将更新 ${changed.length} 个字段的上游来源。`, '保存字段血缘', { type: 'warning' })
  } catch { return }
  busy.value = true; error.value = ''
  try {
    for (const field of changed) {
      const list = (draft.value[field] || []).map(item => ({ objectId: item.objectId, fieldName: item.fieldName }))
      await saveFieldLineage(props.object.object.id, field, list)
    }
    ElMessage.success('字段血缘已保存')
    await load()
  } catch (e) { await load(); error.value = e.message } finally { busy.value = false }
}
</script>

<template>
  <el-dialog :model-value="modelValue" :title="`字段血缘 · ${objectTitle}`" width="min(900px, 96vw)" @update:model-value="emit('update:modelValue', $event)">
    <el-alert v-if="error" :title="error" type="error" show-icon closable @close="error = ''" />
    <el-alert title="仅维护平台内已登记对象之间的字段级血缘。同一字段可来自多个上游字段，系统会拒绝形成循环的关系。" type="info" :closable="false" />
    <div class="section-heading">
      <b>上游来源</b>
      <span v-if="canManage" class="muted">删除或添加来源后，请点击“保存血缘”生效</span>
    </div>
    <el-table :data="fields" v-loading="loading" max-height="320" empty-text="该对象暂无字段">
      <el-table-column label="本对象字段" width="180">
        <template #default="s">{{ s.row }}</template>
      </el-table-column>
      <el-table-column label="上游字段">
        <template #default="s">
          <div class="tag-list">
            <el-tag v-for="(source, index) in sourcesOf(s.row)" :key="source.objectId + ':' + source.fieldName" :closable="canManage" @close="removeSource(s.row, index)">
              {{ source.objectName }}.{{ source.fieldName }}
            </el-tag>
            <span v-if="!sourcesOf(s.row).length" class="muted">未配置</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column v-if="canManage" label="操作" width="110">
        <template #default="s">
          <el-button link type="primary" @click="openPicker(s.row)">添加来源</el-button>
        </template>
      </el-table-column>
    </el-table>
    <div class="section-heading"><b>下游引用</b><span class="muted">引用本对象字段的其他已登记对象字段</span></div>
    <el-table :data="downstream" v-loading="loading" max-height="220" empty-text="暂无下游引用">
      <el-table-column label="本对象字段" width="180">
        <template #default="s">{{ s.row.sourceField }}</template>
      </el-table-column>
      <el-table-column label="下游对象">
        <template #default="s">{{ s.row.targetObjectName || s.row.targetTable }}</template>
      </el-table-column>
      <el-table-column label="下游字段">
        <template #default="s">{{ s.row.targetField }}</template>
      </el-table-column>
    </el-table>
    <template #footer>
      <el-button :disabled="busy" @click="emit('update:modelValue', false)">关闭</el-button>
      <el-button v-if="canManage" type="primary" :loading="busy" :disabled="!dirtyFields.length" @click="save">保存血缘</el-button>
    </template>
  </el-dialog>
  <el-dialog v-model="pickerOpen" :title="`添加上游 · ${picker.targetField}`" width="min(480px, 92vw)" append-to-body>
    <el-alert v-if="picker.error" :title="picker.error" type="error" show-icon :closable="false" />
    <el-form label-position="top">
      <el-form-item label="来源对象">
        <el-select v-model="picker.objectId" filterable remote :remote-method="searchObjects" :loading="picker.objectLoading" placeholder="按对象名称搜索已登记对象" style="width:100%" @change="pickObject">
          <el-option v-for="item in picker.objects" :key="item.id" :label="item.label" :value="item.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="来源字段">
        <el-select v-model="picker.fieldName" :disabled="!picker.objectId" :loading="picker.fieldLoading" placeholder="请选择来源字段" style="width:100%">
          <el-option v-for="name in picker.fields" :key="name" :label="name" :value="name" />
        </el-select>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="pickerOpen = false">取消</el-button>
      <el-button type="primary" @click="confirmPick">确认添加</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.section-heading{display:flex;justify-content:space-between;align-items:baseline;margin:16px 0 8px}
.muted{color:#8a94a6;font-size:12px}
.tag-list{display:flex;flex-wrap:wrap;gap:6px;padding:4px 0}
</style>

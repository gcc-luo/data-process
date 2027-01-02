<script setup>
import { computed, ref, watch } from 'vue'
import { getFieldLineage } from '../../data-object-api.js'

const props = defineProps({ modelValue: Boolean, object: Object })
const emit = defineEmits(['update:modelValue'])
const loading = ref(false), error = ref('')
const upstream = ref([]), downstream = ref([])

const objectTitle = computed(() => props.object?.object?.name || props.object?.object?.identity?.table || '')
const KIND_LABELS = { DIRECT: '直通', RENAME: '重命名', CAST: '类型转换', CALC: '计算', CLEAN: '清洗', MASK: '脱敏', UNRESOLVED: '未解析' }
const kindLabel = kind => KIND_LABELS[kind] || kind || '直通'
const kindType = kind => (kind === 'UNRESOLVED' ? 'warning' : kind === 'DIRECT' ? 'info' : 'success')
const endpoint = (name, field) => `${name || '—'}.${field || '（整表）'}`

async function load() {
  const id = props.object?.object?.id
  if (!id) return
  loading.value = true; error.value = ''
  try {
    const data = await getFieldLineage(id)
    upstream.value = data.upstream || []
    downstream.value = data.downstream || []
  } catch (e) { error.value = e.message } finally { loading.value = false }
}
watch(() => props.modelValue, open => { if (open) load() })
</script>

<template>
  <el-dialog :model-value="modelValue" :title="`字段血缘 · ${objectTitle}`" width="min(1060px, 96vw)" @update:model-value="emit('update:modelValue', $event)">
    <el-alert v-if="error" :title="error" type="error" show-icon closable @close="error = ''" />
    <el-alert title="血缘由已发布的处理任务定义自动解析生成：沿 来源表 → 字段映射 / 计算 / 清洗 / 脱敏 / SQL → 写入表 推导，任务重新发布后自动更新。" type="info" :closable="false" show-icon />
    <div class="section-heading">
      <b>上游来源</b>
      <span class="muted">本对象字段来自哪些表的哪个字段（{{ upstream.length }} 条）</span>
    </div>
    <el-table :data="upstream" v-loading="loading" max-height="300" empty-text="暂无上游来源：没有已发布的任务把数据写入本表">
      <el-table-column label="本对象字段" width="150">
        <template #default="s">
          <code v-if="s.row.field">{{ s.row.field }}</code>
          <span v-else class="muted">整表（未解析）</span>
        </template>
      </el-table-column>
      <el-table-column label="上游字段" min-width="230">
        <template #default="s">
          <div class="cell-main">{{ endpoint(s.row.sourceObjectName || s.row.sourceTable, s.row.sourceField) }}</div>
          <div class="cell-sub">{{ s.row.sourceTable }} · {{ s.row.sourceSourceName || `数据源 ${s.row.sourceSourceId}` }}</div>
        </template>
      </el-table-column>
      <el-table-column label="任务" min-width="170">
        <template #default="s">
          <div class="cell-main">{{ s.row.taskName || `任务 ${s.row.taskId}` }}</div>
          <div class="cell-sub">版本 v{{ s.row.taskVersion }}</div>
        </template>
      </el-table-column>
      <el-table-column label="转换" min-width="250">
        <template #default="s">
          <el-tag size="small" :type="kindType(s.row.transformKind)">{{ kindLabel(s.row.transformKind) }}</el-tag>
          <div v-if="s.row.detail" class="cell-sub detail">{{ s.row.detail }}</div>
        </template>
      </el-table-column>
    </el-table>

    <div class="section-heading">
      <b>下游引用</b>
      <span class="muted">哪些任务把本对象字段写入到哪些表字段（{{ downstream.length }} 条）</span>
    </div>
    <el-table :data="downstream" v-loading="loading" max-height="240" empty-text="暂无下游引用：没有已发布的任务读取本表写往其他表">
      <el-table-column label="本对象字段" width="150">
        <template #default="s">
          <code v-if="s.row.field">{{ s.row.field }}</code>
          <span v-else class="muted">整表（未解析）</span>
        </template>
      </el-table-column>
      <el-table-column label="下游字段" min-width="230">
        <template #default="s">
          <div class="cell-main">{{ endpoint(s.row.targetObjectName || s.row.targetTable, s.row.targetField) }}</div>
          <div class="cell-sub">{{ s.row.targetTable }} · {{ s.row.targetSourceName || `数据源 ${s.row.targetSourceId}` }}</div>
        </template>
      </el-table-column>
      <el-table-column label="任务" min-width="170">
        <template #default="s">
          <div class="cell-main">{{ s.row.taskName || `任务 ${s.row.taskId}` }}</div>
          <div class="cell-sub">版本 v{{ s.row.taskVersion }}</div>
        </template>
      </el-table-column>
      <el-table-column label="转换" min-width="250">
        <template #default="s">
          <el-tag size="small" :type="kindType(s.row.transformKind)">{{ kindLabel(s.row.transformKind) }}</el-tag>
          <div v-if="s.row.detail" class="cell-sub detail">{{ s.row.detail }}</div>
        </template>
      </el-table-column>
    </el-table>

    <template #footer>
      <el-button @click="emit('update:modelValue', false)">关闭</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.section-heading{display:flex;justify-content:space-between;align-items:baseline;gap:12px;margin:16px 0 8px}
.muted{color:#8a94a6;font-size:12px}
.cell-main{font-size:13px;line-height:1.5;word-break:break-all}
.cell-sub{color:#8a94a6;font-size:12px;line-height:1.5;word-break:break-all}
.detail{margin-top:2px}
</style>

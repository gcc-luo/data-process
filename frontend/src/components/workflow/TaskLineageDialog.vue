<script setup>
import { computed, ref, watch } from 'vue'
import { getTaskLineage } from '../../processing-tasks.js'

const props = defineProps({ open: Boolean, task: Object })
const emit = defineEmits(['update:open'])
const loading = ref(false), error = ref(''), view = ref(null)

const KIND_LABELS = { DIRECT: '直通', RENAME: '重命名', CAST: '类型转换', CALC: '计算', CLEAN: '清洗', MASK: '脱敏', UNRESOLVED: '未解析' }
const kindLabel = kind => KIND_LABELS[kind] || kind || '直通'
const kindType = kind => (kind === 'UNRESOLVED' ? 'warning' : kind === 'DIRECT' ? 'info' : 'success')
const endpoint = (name, field) => `${name || '—'}.${field || '（整表）'}`
const sourceText = row => `${row.sourceTable}${row.sourceSchema ? ' · ' + row.sourceSchema : ''}`
const targetText = row => `${row.targetTable}${row.targetSchema ? ' · ' + row.targetSchema : ''}`
const unresolved = computed(() => (view.value?.edges || []).filter(edge => !edge.resolved).length)

async function load() {
  const id = props.task?.id
  if (!id) return
  loading.value = true; error.value = ''; view.value = null
  try { view.value = await getTaskLineage(id) } catch (e) { error.value = e.message } finally { loading.value = false }
}
watch(() => props.open, open => { if (open) load() })
</script>

<template>
  <el-dialog :model-value="open" :title="`任务血缘 · ${task?.name || ''}`" width="min(1000px, 96vw)" @update:model-value="emit('update:open', $event)">
    <el-alert v-if="error" :title="error" type="error" show-icon closable @close="error = ''" />
    <el-alert :title="`血缘取自任务已发布定义（v${view?.version ?? task?.version ?? 0}），重新发布后自动更新；覆盖数据库读写节点，未解析行表示 SQL 结构复杂，仅记录到表级。`" type="info" :closable="false" show-icon />
    <div class="section-heading">
      <b>字段流向</b>
      <span class="muted">{{ (view?.edges || []).length }} 条{{ unresolved ? `（其中未解析 ${unresolved} 条）` : '' }}</span>
    </div>
    <el-table :data="view?.edges || []" v-loading="loading" max-height="420" empty-text="该任务暂无血缘：需存在已发布版本，且包含数据库来源 / 写入节点">
      <el-table-column label="来源字段" min-width="200">
        <template #default="s">
          <div class="cell-main">{{ endpoint(s.row.sourceTable, s.row.sourceField) }}</div>
          <div class="cell-sub">{{ sourceText(s.row) }} · {{ s.row.sourceSourceName || `数据源 ${s.row.sourceSourceId}` }}</div>
        </template>
      </el-table-column>
      <el-table-column label="目的字段" min-width="200">
        <template #default="s">
          <div class="cell-main">{{ endpoint(s.row.targetTable, s.row.targetField) }}</div>
          <div class="cell-sub">{{ targetText(s.row) }} · {{ s.row.targetSourceName || `数据源 ${s.row.targetSourceId}` }}</div>
        </template>
      </el-table-column>
      <el-table-column label="转换" width="100">
        <template #default="s"><el-tag size="small" :type="kindType(s.row.transformKind)">{{ kindLabel(s.row.transformKind) }}</el-tag></template>
      </el-table-column>
      <el-table-column label="处理过程" min-width="240">
        <template #default="s"><span class="cell-sub">{{ s.row.detail || '—' }}</span></template>
      </el-table-column>
    </el-table>
    <template #footer>
      <el-button @click="emit('update:open', false)">关闭</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.section-heading{display:flex;justify-content:space-between;align-items:baseline;gap:12px;margin:16px 0 8px}
.muted{color:#8a94a6;font-size:12px}
.cell-main{font-size:13px;line-height:1.5;word-break:break-all}
.cell-sub{color:#8a94a6;font-size:12px;line-height:1.5;word-break:break-all}
</style>

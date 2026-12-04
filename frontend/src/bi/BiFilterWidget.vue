<script setup>
import { ref, watch, onMounted } from 'vue'
import { biDashboardApi } from './bi-dashboard-api.js'

/** config: { id, label, field, datasetId, kind: text|select|multi|number|date }, modelValue: { operator, values } */
const props = defineProps({
  config: { type: Object, required: true },
  modelValue: { type: Object, default: () => ({ operator: 'EQ', values: [] }) },
  queryValues: { type: Function, default: biDashboardApi.queryFieldValues },
})
const emit = defineEmits(['update:modelValue'])

const options = ref([])
const loadingOptions = ref(false)
const text = ref('')
const single = ref('')
const multi = ref([])
const range = ref([])

function emitValue(operator, values) {
  emit('update:modelValue', { operator, values: values.filter(v => v !== '' && v !== null && v !== undefined).map(String) })
}

async function loadOptions(keyword = '') {
  if (!props.config.datasetId || !props.config.field) return
  loadingOptions.value = true
  try {
    const rows = await props.queryValues({
      datasetId: props.config.datasetId, field: props.config.field, keyword, limit: 200,
    })
    options.value = (Array.isArray(rows) ? rows : rows?.values || []).map(v => (v && typeof v === 'object' ? Object.values(v)[0] : v))
  } catch {
    options.value = []
  } finally {
    loadingOptions.value = false
  }
}

function sync() {
  const v = props.modelValue?.values || []
  const kind = props.config.kind
  if (kind === 'text') text.value = v[0] || ''
  else if (kind === 'select') single.value = v[0] || ''
  else if (kind === 'multi') multi.value = [...v]
  else range.value = v.length === 2 ? [...v] : []
}

function reset() {
  text.value = ''; single.value = ''; multi.value = []; range.value = []
  emit('update:modelValue', { operator: 'EQ', values: [] })
}

watch(() => props.modelValue, sync, { deep: true })
onMounted(() => {
  sync()
  if (['select', 'multi'].includes(props.config.kind)) loadOptions()
})
</script>

<template>
  <div class="filter-widget">
    <div class="filter-label">{{ config.label || config.field }}</div>
    <div class="filter-control">
      <el-input v-if="config.kind === 'text'" v-model="text" clearable placeholder="包含关键字" size="small"
        @change="emitValue('LIKE', [text])" @clear="emitValue('LIKE', [])" />
      <el-select v-else-if="config.kind === 'select'" v-model="single" clearable filterable remote size="small"
        :remote-method="loadOptions" :loading="loadingOptions" placeholder="请选择"
        @change="emitValue('EQ', [single])" @clear="emitValue('EQ', [])">
        <el-option v-for="o in options" :key="String(o)" :label="String(o)" :value="String(o)" />
      </el-select>
      <el-select v-else-if="config.kind === 'multi'" v-model="multi" multiple collapse-tags clearable filterable remote
        size="small" :remote-method="loadOptions" :loading="loadingOptions" placeholder="请选择"
        @change="emitValue('IN', multi)">
        <el-option v-for="o in options" :key="String(o)" :label="String(o)" :value="String(o)" />
      </el-select>
      <div v-else-if="config.kind === 'number'" class="range-row">
        <el-input-number v-model="range[0]" size="small" :controls="false" placeholder="最小" />
        <span>~</span>
        <el-input-number v-model="range[1]" size="small" :controls="false" placeholder="最大"
          @change="range[0] != null && range[1] != null ? emitValue('BETWEEN', [range[0], range[1]]) : emitValue('BETWEEN', [])" />
      </div>
      <el-date-picker v-else-if="config.kind === 'date'" v-model="range" type="daterange" value-format="YYYY-MM-DD"
        size="small" range-separator="~" start-placeholder="开始" end-placeholder="结束"
        @change="range && range.length === 2 ? emitValue('BETWEEN', range) : emitValue('BETWEEN', [])" />
      <el-button link type="primary" size="small" @click="reset">重置</el-button>
    </div>
  </div>
</template>

<style scoped>
.filter-widget { display: flex; flex-direction: column; gap: 4px; padding: 6px 10px; width: 100%; }
.filter-label { font-size: 12px; font-weight: 600; }
.filter-control { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.filter-control :deep(.el-select), .filter-control :deep(.el-input) { flex: 1; min-width: 120px; }
.range-row { display: flex; align-items: center; gap: 4px; }
</style>

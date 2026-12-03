<script setup>
import { computed, nextTick, reactive, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import { biDatasetApi } from './bi-dataset-api.js'

const DATA_TYPES = ['TEXT', 'NUMBER', 'TIME', 'BOOLEAN']
const FIELD_GROUPS = [
  { label: '维度', value: 'DIMENSION' },
  { label: '指标', value: 'MEASURE' },
]

const props = defineProps({
  fields: { type: Array, default: () => [] },
  readonly: { type: Boolean, default: false },
})

const emit = defineEmits(['update:fields'])

const search = ref('')
const query = ref('')

const calcDialogOpen = ref(false)
const calcEditingIndex = ref(-1)
const calcValidating = ref(false)
const calcError = ref('')
const exprInputRef = ref(null)
const calcForm = reactive({
  displayName: '',
  fieldGroup: 'MEASURE',
  dataType: 'NUMBER',
  expression: '',
})

function applyQuery() {
  query.value = search.value.trim().toLowerCase()
}

const indexedFields = computed(() =>
  (props.fields || []).map((field, index) => ({ field, index }))
)

const filteredFields = computed(() => {
  if (!query.value) return props.fields || []
  return (props.fields || []).filter(field => {
    const origin = String(field?.originName || '').toLowerCase()
    const display = String(field?.displayName || '').toLowerCase()
    const expr = String(field?.expression || '').toLowerCase()
    return origin.includes(query.value) || display.includes(query.value) || expr.includes(query.value)
  })
})

const physicalFields = computed(() =>
  (props.fields || []).filter(field => field && !field.isCalculated)
)

function findFieldIndex(target) {
  const byRef = indexedFields.value.find(item => item.field === target)
  if (byRef) return byRef.index
  return indexedFields.value.findIndex(
    item =>
      item.field?.originName === target?.originName &&
      item.field?.tableNodeKey === target?.tableNodeKey &&
      Boolean(item.field?.isCalculated) === Boolean(target?.isCalculated)
  )
}

function updateField(target, patch) {
  if (props.readonly) return
  const index = findFieldIndex(target)
  if (index < 0) return
  const next = (props.fields || []).map((item, idx) =>
    idx === index ? { ...item, ...patch } : { ...item }
  )
  emit('update:fields', next)
}

function openNewCalc() {
  if (props.readonly) return
  calcEditingIndex.value = -1
  calcError.value = ''
  calcForm.displayName = ''
  calcForm.fieldGroup = 'MEASURE'
  calcForm.dataType = 'NUMBER'
  calcForm.expression = ''
  calcDialogOpen.value = true
}

function openEditCalc(row) {
  if (props.readonly || !row?.isCalculated) return
  calcEditingIndex.value = findFieldIndex(row)
  calcError.value = ''
  calcForm.displayName = row.displayName || ''
  calcForm.fieldGroup = row.fieldGroup || 'MEASURE'
  calcForm.dataType = row.dataType || 'NUMBER'
  calcForm.expression = row.expression || ''
  calcDialogOpen.value = true
}

function insertFieldToken(field) {
  const token = `[${field.displayName || field.originName}]`
  const textarea = exprInputRef.value?.textarea || exprInputRef.value?.$el?.querySelector('textarea')
  if (textarea && typeof textarea.selectionStart === 'number') {
    const start = textarea.selectionStart
    const end = textarea.selectionEnd ?? start
    const current = calcForm.expression || ''
    calcForm.expression = current.slice(0, start) + token + current.slice(end)
    nextTick(() => {
      textarea.focus()
      const cursor = start + token.length
      textarea.setSelectionRange(cursor, cursor)
    })
    return
  }
  calcForm.expression = `${calcForm.expression || ''}${calcForm.expression ? ' ' : ''}${token}`
}

function nextCalcOriginName() {
  const used = new Set((props.fields || []).map(f => f?.originName).filter(Boolean))
  let index = 1
  while (used.has(`calc_${index}`)) index += 1
  return `calc_${index}`
}

function nextSortOrder() {
  let maxSort = -1
  for (const f of props.fields || []) {
    if (Number.isFinite(f?.sortOrder) && f.sortOrder > maxSort) {
      maxSort = f.sortOrder
    }
  }
  return maxSort + 1
}

async function saveCalcField() {
  calcError.value = ''
  const displayName = calcForm.displayName.trim()
  const expression = calcForm.expression.trim()
  if (!displayName) {
    calcError.value = '请输入计算字段名称'
    return
  }
  if (!expression) {
    calcError.value = '请输入计算表达式'
    return
  }

  const duplicateName = (props.fields || []).some(
    (f, idx) => idx !== calcEditingIndex.value && String(f?.displayName || '').trim() === displayName
  )
  if (duplicateName) {
    calcError.value = `字段展示名称重复: ${displayName}`
    return
  }

  calcValidating.value = true
  try {
    const result = await biDatasetApi.validateCalcField({
      fields: props.fields || [],
      expression,
    })
    if (!result?.valid) {
      calcError.value = result?.error || '计算字段表达式无效'
      return
    }

    const existing = props.fields || []
    let next
    if (calcEditingIndex.value >= 0 && calcEditingIndex.value < existing.length) {
      next = existing.map((item, idx) =>
        idx === calcEditingIndex.value
          ? {
              ...item,
              displayName,
              fieldGroup: calcForm.fieldGroup,
              dataType: calcForm.dataType,
              expression,
            }
          : { ...item }
      )
    } else {
      next = [
        ...existing.map(item => ({ ...item })),
        {
          id: null,
          tableNodeKey: null,
          originName: nextCalcOriginName(),
          displayName,
          dataType: calcForm.dataType,
          fieldGroup: calcForm.fieldGroup,
          isCalculated: true,
          expression,
          checked: true,
          sortOrder: nextSortOrder(),
        },
      ]
    }
    emit('update:fields', next)
    calcDialogOpen.value = false
  } catch (err) {
    calcError.value = err?.message || '计算字段校验失败'
  } finally {
    calcValidating.value = false
  }
}

async function removeCalc(row) {
  if (props.readonly || !row?.isCalculated) return
  const index = findFieldIndex(row)
  if (index < 0) return

  const label = row.displayName || row.originName || '该计算字段'
  try {
    await ElMessageBox.confirm(`确定删除计算字段「${label}」？`, '删除计算字段', {
      type: 'warning',
      confirmButtonText: '确定',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }

  const next = (props.fields || [])
    .filter((_, idx) => idx !== index)
    .map(item => ({ ...item }))
  emit('update:fields', next)
}
</script>

<template>
  <div class="bi-field-manager">
    <div class="toolbar list-query-toolbar">
      <div class="list-query-controls">
        <el-input
          v-model="search"
          placeholder="搜索物理名、展示名或表达式"
          clearable
          @keyup.enter="applyQuery"
          @clear="applyQuery"
        />
        <el-button type="primary" @click="applyQuery">查询</el-button>
      </div>
      <div v-if="!readonly" class="list-query-actions">
        <el-button type="primary" @click="openNewCalc">新增</el-button>
      </div>
    </div>

    <el-table :data="filteredFields" border empty-text="暂无字段">
      <el-table-column label="启用" width="70" align="center">
        <template #default="{ row }">
          <el-checkbox
            :model-value="Boolean(row.checked)"
            :disabled="readonly"
            @change="val => updateField(row, { checked: Boolean(val) })"
          />
        </template>
      </el-table-column>

      <el-table-column prop="originName" label="物理/内部名" min-width="150" show-overflow-tooltip />

      <el-table-column label="展示名称" min-width="170">
        <template #default="{ row }">
          <el-input
            v-if="!readonly"
            :model-value="row.displayName"
            size="small"
            maxlength="255"
            @update:model-value="val => updateField(row, { displayName: val })"
          />
          <span v-else>{{ row.displayName }}</span>
        </template>
      </el-table-column>

      <el-table-column label="维度/指标" width="130">
        <template #default="{ row }">
          <el-select
            v-if="!readonly"
            :model-value="row.fieldGroup"
            size="small"
            @update:model-value="val => updateField(row, { fieldGroup: val })"
          >
            <el-option
              v-for="opt in FIELD_GROUPS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
          <span v-else>{{ row.fieldGroup === 'MEASURE' ? '指标' : '维度' }}</span>
        </template>
      </el-table-column>

      <el-table-column label="类型" width="125">
        <template #default="{ row }">
          <el-select
            v-if="!readonly"
            :model-value="row.dataType"
            size="small"
            @update:model-value="val => updateField(row, { dataType: val })"
          >
            <el-option v-for="t in DATA_TYPES" :key="t" :label="t" :value="t" />
          </el-select>
          <span v-else>{{ row.dataType }}</span>
        </template>
      </el-table-column>

      <el-table-column label="来源" width="100" align="center">
        <template #default="{ row }">
          <el-tag :type="row.isCalculated ? 'warning' : 'info'" size="small" effect="light">
            {{ row.isCalculated ? '计算字段' : '物理列' }}
          </el-tag>
        </template>
      </el-table-column>

      <el-table-column label="操作" width="130" fixed="right" align="center">
        <template #default="{ row }">
          <template v-if="row.isCalculated && !readonly">
            <el-button link type="primary" @click="openEditCalc(row)">编辑</el-button>
            <el-button link type="danger" @click="removeCalc(row)">删除</el-button>
          </template>
          <span v-else class="muted-dash">—</span>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="calcDialogOpen"
      :title="calcEditingIndex >= 0 ? '编辑计算字段' : '新增计算字段'"
      width="min(680px, 95vw)"
      :close-on-click-modal="!calcValidating"
      append-to-body
    >
      <el-alert
        v-if="calcError"
        :title="calcError"
        type="error"
        show-icon
        :closable="false"
        class="calc-alert"
      />

      <el-form label-position="top">
        <div class="calc-grid">
          <el-form-item label="字段名称" required>
            <el-input v-model="calcForm.displayName" maxlength="255" placeholder="例如：毛利率" />
          </el-form-item>
          <el-form-item label="维度/指标" required>
            <el-select v-model="calcForm.fieldGroup" class="full-select">
              <el-option
                v-for="opt in FIELD_GROUPS"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="字段类型" required>
            <el-select v-model="calcForm.dataType" class="full-select">
              <el-option v-for="t in DATA_TYPES" :key="t" :label="t" :value="t" />
            </el-select>
          </el-form-item>
        </div>

        <el-form-item label="引用物理字段（点击插入表达式）">
          <div v-if="physicalFields.length" class="field-chips">
            <el-tag
              v-for="(f, idx) in physicalFields"
              :key="`${f.tableNodeKey || 'n'}_${f.originName}_${idx}`"
              size="small"
              effect="plain"
              class="field-chip"
              @click="insertFieldToken(f)"
            >
              {{ f.displayName || f.originName }}
            </el-tag>
          </div>
          <div v-else class="chips-empty">暂无可引用的物理字段</div>
        </el-form-item>

        <el-form-item label="计算表达式" required>
          <el-input
            ref="exprInputRef"
            v-model="calcForm.expression"
            type="textarea"
            :rows="4"
            placeholder="例如：ROUND(([金额] - [成本]) / NULLIF([金额], 0), 2)"
          />
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button :disabled="calcValidating" @click="calcDialogOpen = false">取消</el-button>
        <el-button type="primary" :loading="calcValidating" @click="saveCalcField">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.bi-field-manager {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.toolbar.list-query-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
}

.list-query-controls {
  display: flex;
  align-items: center;
  gap: 10px;
  flex: 1;
  flex-wrap: wrap;
  min-width: 0;
}

.list-query-controls .el-input {
  flex: 0 1 260px;
  width: min(260px, 100%);
}

.list-query-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-left: auto;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.muted-dash {
  color: var(--el-text-color-placeholder);
}

.calc-alert {
  margin-bottom: 12px;
}

.calc-grid {
  display: grid;
  grid-template-columns: 2fr 1fr 1fr;
  gap: 0 14px;
}

.full-select {
  width: 100%;
}

.field-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  max-height: 120px;
  overflow-y: auto;
  padding: 6px 0;
}

.field-chip {
  cursor: pointer;
  user-select: none;
}

.field-chip:hover {
  border-color: var(--el-color-primary);
  color: var(--el-color-primary);
}

.chips-empty {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

@media (max-width: 700px) {
  .list-query-controls {
    flex: 1 1 100%;
  }

  .calc-grid {
    grid-template-columns: 1fr;
  }
}
</style>

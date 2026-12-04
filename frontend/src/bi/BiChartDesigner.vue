<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import BiChartRenderer from './BiChartRenderer.vue'
import { biDatasetApi } from './bi-dataset-api.js'
import { FRAMES } from './BiFrame.vue'
import { CHART_TYPES, COLOR_PALETTES, createDefaultQueryConfig, createDefaultStyleConfig } from './bi-chart-model.js'

const props = defineProps({
  queryData: Function,
  modelValue: { type: Object, default: () => ({}) },
})
const emit = defineEmits(['confirm', 'cancel'])

const AGGS = [
  ['SUM', '求和'], ['AVG', '平均'], ['COUNT', '计数'], ['COUNT_DISTINCT', '去重计数'], ['MIN', '最小'], ['MAX', '最大'],
]
const GRANS = [['RAW', '原值'], ['YEAR', '年'], ['MONTH', '月'], ['DAY', '日']]
const OPS = [
  ['EQ', '等于'], ['NE', '不等于'], ['GT', '大于'], ['GTE', '大于等于'], ['LT', '小于'], ['LTE', '小于等于'],
  ['IN', '包含'], ['NOT_IN', '不包含'], ['LIKE', '模糊'], ['BETWEEN', '区间'], ['IS_NULL', '为空'], ['IS_NOT_NULL', '不为空'],
]

const draft = reactive({
  id: props.modelValue.id ?? null,
  name: props.modelValue.name || '未命名图表',
  datasetId: props.modelValue.datasetId ?? null,
  chartType: props.modelValue.chartType || 'BAR',
  queryConfig: createDefaultQueryConfig(JSON.parse(JSON.stringify(props.modelValue.queryConfig || {}))),
  styleConfig: createDefaultStyleConfig(props.modelValue.chartType || 'BAR', JSON.parse(JSON.stringify(props.modelValue.styleConfig || {}))),
})

const datasets = ref([])
const fields = ref([])
const fieldKeyword = ref('')
const tab = ref('data')
const refreshKey = ref(0)
const dragField = ref(null)
const meta = ref(null)

const typeInfo = computed(() => CHART_TYPES.find(t => t.type === draft.chartType) || CHART_TYPES[0])
const isTable = computed(() => draft.chartType === 'TABLE' || draft.chartType === 'SCROLL_TABLE')
const dimFields = computed(() => filterFields('DIMENSION'))
const measureFields = computed(() => filterFields('MEASURE'))
const rendererChart = computed(() => ({
  id: draft.id, name: draft.name, datasetId: draft.datasetId, chartType: draft.chartType,
  queryConfig: draft.queryConfig, styleConfig: draft.styleConfig,
}))
const fieldNames = computed(() => fields.value.map(f => f.name))

function filterFields(group) {
  const kw = fieldKeyword.value.trim().toLowerCase()
  return fields.value.filter(f => f.group === group && (!kw || f.name.toLowerCase().includes(kw)))
}

async function loadDatasets() {
  const rows = await biDatasetApi.tree().catch(() => [])
  datasets.value = (rows || []).filter(n => n.nodeType === 'DATASET' && n.datasetId)
}

async function loadFields() {
  fields.value = []
  if (!draft.datasetId) return
  try {
    const detail = await biDatasetApi.get(draft.datasetId)
    fields.value = (detail.fields || []).filter(f => f.checked).map(f => ({
      name: (f.displayName || f.originName || '').trim(),
      group: f.fieldGroup === 'MEASURE' ? 'MEASURE' : 'DIMENSION',
      dataType: f.dataType,
    }))
  } catch (error) {
    ElMessage.error(error?.message || '加载数据集字段失败')
  }
}

function onDatasetChange() {
  const qc = draft.queryConfig
  Object.assign(qc, createDefaultQueryConfig())
  loadFields()
  refreshKey.value++
}

function addTo(target, field) {
  const qc = draft.queryConfig
  const name = field.name
  if (target === 'dimensions') {
    if (!qc.dimensions.some(d => d.field === name)) qc.dimensions.push({ field: name, alias: '', dateGranularity: 'RAW' })
  } else if (target === 'seriesFields') {
    if (!qc.seriesFields.some(d => d.field === name)) qc.seriesFields.push({ field: name, alias: '', dateGranularity: 'RAW' })
  } else if (target === 'measures') {
    qc.measures.push({ field: name, alias: '', aggregation: field.group === 'MEASURE' ? 'SUM' : 'COUNT' })
  } else if (target === 'filters') {
    qc.filters.push({ field: name, operator: 'EQ', values: [''] })
  } else if (target === 'sorts') {
    if (!qc.sorts.some(s => s.field === name)) qc.sorts.push({ field: name, direction: 'DESC' })
  } else if (target === 'drillFields') {
    if (!qc.drillFields.includes(name)) qc.drillFields.push(name)
  }
}

function onDrop(target) {
  if (dragField.value) addTo(target, dragField.value)
  dragField.value = null
}

function clickAdd(field) {
  addTo(field.group === 'MEASURE' ? 'measures' : 'dimensions', field)
}

function remove(list, index) {
  draft.queryConfig[list].splice(index, 1)
}

function setFilterValues(f, text) {
  f.values = f.operator === 'IN' || f.operator === 'NOT_IN' || f.operator === 'BETWEEN'
    ? text.split(',').map(s => s.trim()).filter(Boolean) : [text]
}

function onTypeChange() {
  draft.styleConfig = createDefaultStyleConfig(draft.chartType, {
    palette: draft.styleConfig.palette, showTitle: draft.styleConfig.showTitle,
  })
  if (!typeInfo.value.supportsSeries) draft.queryConfig.seriesFields = []
  draft.queryConfig.rawMode = isTable.value ? draft.queryConfig.rawMode : false
}

function onLoaded(result) {
  meta.value = result
}

function confirm() {
  if (!draft.datasetId) return ElMessage.warning('请选择数据集')
  if (!draft.name.trim()) return ElMessage.warning('请输入图表名称')
  const qc = draft.queryConfig
  if (!isTable.value && qc.dimensions.length < typeInfo.value.minDims) return ElMessage.warning(`${typeInfo.value.label}至少需要 ${typeInfo.value.minDims} 个维度`)
  if (!isTable.value && qc.measures.length < typeInfo.value.minMeasures) return ElMessage.warning(`${typeInfo.value.label}至少需要 ${typeInfo.value.minMeasures} 个指标`)
  emit('confirm', JSON.parse(JSON.stringify({
    id: draft.id, name: draft.name.trim(), datasetId: draft.datasetId, chartType: draft.chartType,
    queryConfig: qc, styleConfig: draft.styleConfig,
  })))
}

onMounted(async () => {
  await loadDatasets()
  await loadFields()
})
watch(() => draft.datasetId, () => {}, { flush: 'post' })
</script>

<template>
  <div class="designer">
    <div class="designer-bar">
      <el-input v-model="draft.name" class="name-input" placeholder="图表名称" maxlength="60" />
      <div class="bar-actions">
        <el-button @click="refreshKey++">刷新预览</el-button>
        <el-button @click="emit('cancel')">取消</el-button>
        <el-button type="primary" @click="confirm">确定</el-button>
      </div>
    </div>
    <div class="designer-body">
      <aside class="col-fields">
        <el-select v-model="draft.datasetId" placeholder="选择数据集" filterable @change="onDatasetChange">
          <el-option v-for="d in datasets" :key="d.datasetId" :label="d.name" :value="d.datasetId" />
        </el-select>
        <el-input v-model="fieldKeyword" placeholder="搜索字段" clearable />
        <div class="field-scroll">
          <div class="field-title">维度</div>
          <div v-for="f in dimFields" :key="`d-${f.name}`" class="field-item dim" draggable="true"
            @dragstart="dragField = f" @click="clickAdd(f)">{{ f.name }}</div>
          <div class="field-title">指标</div>
          <div v-for="f in measureFields" :key="`m-${f.name}`" class="field-item measure" draggable="true"
            @dragstart="dragField = f" @click="clickAdd(f)">{{ f.name }}</div>
          <el-empty v-if="!fields.length" description="请先选择数据集" :image-size="60" />
        </div>
      </aside>

      <section class="col-preview">
        <div class="preview-box">
          <BiChartRenderer v-if="draft.datasetId" :chart="rendererChart" :query-data="queryData" :refresh-key="refreshKey" @loaded="onLoaded" />
          <el-empty v-else description="选择数据集并拖入字段后预览" />
        </div>
        <div v-if="meta" class="preview-meta">
          耗时 {{ meta.totalElapsedMs }} ms · 模式 {{ meta.executedMode }} · {{ meta.rows.length }} 行
        </div>
      </section>

      <aside class="col-config">
        <el-tabs v-model="tab" class="config-tabs">
          <el-tab-pane label="数据" name="data">
            <div class="cfg-scroll">
              <div class="cfg-block">
                <div class="cfg-title">图表类型</div>
                <div class="type-grid">
                  <button v-for="t in CHART_TYPES" :key="t.type" type="button" class="type-btn"
                    :class="{ active: draft.chartType === t.type }" @click="draft.chartType = t.type; onTypeChange()">{{ t.label }}</button>
                </div>
              </div>

              <div v-if="isTable" class="cfg-block">
                <el-checkbox v-model="draft.queryConfig.rawMode">明细模式（不聚合）</el-checkbox>
              </div>

              <div class="cfg-block" @dragover.prevent @drop.prevent="onDrop('dimensions')">
                <div class="cfg-title">{{ draft.chartType === 'PIVOT' ? '行维度' : '维度' }}</div>
                <div v-for="(d, i) in draft.queryConfig.dimensions" :key="`dim-${i}`" class="well-row">
                  <span class="well-name">{{ d.field }}</span>
                  <el-select v-model="d.dateGranularity" size="small" class="mini">
                    <el-option v-for="g in GRANS" :key="g[0]" :label="g[1]" :value="g[0]" />
                  </el-select>
                  <el-button link type="danger" @click="remove('dimensions', i)">移除</el-button>
                </div>
                <div class="well-hint">拖入或点击左侧字段</div>
              </div>

              <div v-if="typeInfo.supportsSeries" class="cfg-block" @dragover.prevent @drop.prevent="onDrop('seriesFields')">
                <div class="cfg-title">{{ draft.chartType === 'PIVOT' ? '列维度' : '系列' }}</div>
                <div v-for="(d, i) in draft.queryConfig.seriesFields" :key="`ser-${i}`" class="well-row">
                  <span class="well-name">{{ d.field }}</span>
                  <el-button link type="danger" @click="remove('seriesFields', i)">移除</el-button>
                </div>
                <div class="well-hint">拖入字段</div>
              </div>

              <div class="cfg-block" @dragover.prevent @drop.prevent="onDrop('measures')">
                <div class="cfg-title">指标</div>
                <div v-for="(m, i) in draft.queryConfig.measures" :key="`me-${i}`" class="well-row">
                  <span class="well-name">{{ m.field }}</span>
                  <el-select v-model="m.aggregation" size="small" class="mini">
                    <el-option v-for="a in AGGS" :key="a[0]" :label="a[1]" :value="a[0]" />
                  </el-select>
                  <el-button link type="danger" @click="remove('measures', i)">移除</el-button>
                </div>
                <div class="well-hint">拖入数值字段</div>
              </div>

              <div class="cfg-block" @dragover.prevent @drop.prevent="onDrop('filters')">
                <div class="cfg-title">过滤</div>
                <div v-for="(f, i) in draft.queryConfig.filters" :key="`fi-${i}`" class="well-col">
                  <div class="well-row">
                    <span class="well-name">{{ f.field }}</span>
                    <el-select v-model="f.operator" size="small" class="mini" @change="setFilterValues(f, (f.values || []).join(','))">
                      <el-option v-for="o in OPS" :key="o[0]" :label="o[1]" :value="o[0]" />
                    </el-select>
                    <el-button link type="danger" @click="remove('filters', i)">移除</el-button>
                  </div>
                  <el-input v-if="!['IS_NULL', 'IS_NOT_NULL'].includes(f.operator)" size="small"
                    :model-value="(f.values || []).join(',')" placeholder="多个值用逗号分隔"
                    @update:model-value="setFilterValues(f, $event)" />
                </div>
                <div class="well-hint">拖入字段</div>
              </div>

              <div class="cfg-block" @dragover.prevent @drop.prevent="onDrop('sorts')">
                <div class="cfg-title">排序</div>
                <div v-for="(s, i) in draft.queryConfig.sorts" :key="`so-${i}`" class="well-row">
                  <span class="well-name">{{ s.field }}</span>
                  <el-select v-model="s.direction" size="small" class="mini">
                    <el-option label="升序" value="ASC" />
                    <el-option label="降序" value="DESC" />
                  </el-select>
                  <el-button link type="danger" @click="remove('sorts', i)">移除</el-button>
                </div>
                <div class="well-hint">拖入字段</div>
              </div>

              <div class="cfg-block" @dragover.prevent @drop.prevent="onDrop('drillFields')">
                <div class="cfg-title">钻取层级（按顺序下钻）</div>
                <div v-for="(d, i) in draft.queryConfig.drillFields" :key="`dr-${i}`" class="well-row">
                  <span class="well-name">{{ i + 1 }}. {{ d }}</span>
                  <el-button link type="danger" @click="remove('drillFields', i)">移除</el-button>
                </div>
                <div class="well-hint">拖入维度字段</div>
              </div>

              <div class="cfg-block">
                <div class="cfg-title">返回行数上限</div>
                <el-input-number v-model="draft.queryConfig.limit" :min="1" :max="5000" size="small" />
              </div>
            </div>
          </el-tab-pane>

          <el-tab-pane label="样式" name="style">
            <div class="cfg-scroll">
              <el-form label-position="top" size="small">
                <el-form-item label="配色">
                  <el-select v-model="draft.styleConfig.palette">
                    <el-option v-for="p in COLOR_PALETTES" :key="p.key" :label="p.label" :value="p.key" />
                  </el-select>
                </el-form-item>
                <el-form-item label="组件外框">
                  <el-select v-model="draft.styleConfig.frameId" clearable placeholder="跟随画布">
                    <el-option v-for="f in FRAMES" :key="f.id" :label="f.label" :value="f.id" />
                  </el-select>
                </el-form-item>
                <el-form-item label="渐变与圆角">
                  <el-checkbox v-model="draft.styleConfig.gradient" :indeterminate="draft.styleConfig.gradient === undefined">渐变填充</el-checkbox>
                </el-form-item>
                <el-form-item label="柱状圆角"><el-input-number v-model="draft.styleConfig.barRadius" :min="0" :max="16" /></el-form-item>
                <el-form-item><el-checkbox v-model="draft.styleConfig.showTitle">显示标题</el-checkbox></el-form-item>
                <el-form-item><el-checkbox v-model="draft.styleConfig.showLegend">显示图例</el-checkbox></el-form-item>
                <el-form-item><el-checkbox v-model="draft.styleConfig.showLabel">显示数据标签</el-checkbox></el-form-item>
                <el-form-item v-if="['LINE', 'AREA'].includes(draft.chartType)"><el-checkbox v-model="draft.styleConfig.smooth">平滑曲线</el-checkbox></el-form-item>
                <el-form-item label="图例位置">
                  <el-select v-model="draft.styleConfig.legendPosition">
                    <el-option label="上" value="top" /><el-option label="下" value="bottom" />
                    <el-option label="左" value="left" /><el-option label="右" value="right" />
                  </el-select>
                </el-form-item>
                <el-form-item label="X 轴标题"><el-input v-model="draft.styleConfig.xAxisTitle" /></el-form-item>
                <el-form-item label="Y 轴标题"><el-input v-model="draft.styleConfig.yAxisTitle" /></el-form-item>
                <template v-if="draft.chartType === 'KPI'">
                  <el-form-item label="前缀"><el-input v-model="draft.styleConfig.kpiPrefix" /></el-form-item>
                  <el-form-item label="后缀"><el-input v-model="draft.styleConfig.kpiSuffix" /></el-form-item>
                  <el-form-item label="小数位"><el-input-number v-model="draft.styleConfig.kpiDecimals" :min="0" :max="6" /></el-form-item>
                </template>
                <el-form-item v-if="draft.chartType === 'GAUGE'" label="仪表盘最大值">
                  <el-input-number v-model="draft.styleConfig.gaugeMax" :min="1" />
                </el-form-item>
                <template v-if="draft.chartType === 'LIQUID'">
                  <el-form-item label="目标上限"><el-input-number v-model="draft.styleConfig.liquidMax" :min="1" /></el-form-item>
                  <el-form-item label="水波形状">
                    <el-select v-model="draft.styleConfig.liquidShape">
                      <el-option label="圆形" value="circle" />
                      <el-option label="圆角矩形" value="rect" />
                      <el-option label="菱形" value="diamond" />
                    </el-select>
                  </el-form-item>
                </template>
                <template v-if="draft.chartType === 'MAP'">
                  <el-form-item><el-checkbox v-model="draft.styleConfig.mapRoam">允许缩放与拖拽</el-checkbox></el-form-item>
                  <el-form-item><el-checkbox v-model="draft.styleConfig.mapShowLabel">常驻显示省份名称</el-checkbox></el-form-item>
                </template>
                <template v-if="draft.chartType === 'TABLE'">
                  <el-form-item><el-checkbox v-model="draft.styleConfig.showRowNumber">显示序号</el-checkbox></el-form-item>
                </template>
                <template v-if="draft.chartType === 'SCROLL_TABLE'">
                  <el-form-item><el-checkbox v-model="draft.styleConfig.showRowNumber">显示序号</el-checkbox></el-form-item>
                  <el-form-item label="滚动速度(像素/秒)"><el-input-number v-model="draft.styleConfig.scrollSpeed" :min="8" :max="120" /></el-form-item>
                  <el-form-item label="行高(像素)"><el-input-number v-model="draft.styleConfig.scrollRowHeight" :min="24" :max="72" /></el-form-item>
                  <el-form-item label="触发滚动行数"><el-input-number v-model="draft.styleConfig.scrollVisibleRows" :min="2" :max="30" /></el-form-item>
                </template>
                <template v-if="draft.chartType === 'PIVOT'">
                  <el-form-item><el-checkbox v-model="draft.styleConfig.showRowTotals">行总计</el-checkbox></el-form-item>
                  <el-form-item><el-checkbox v-model="draft.styleConfig.showColTotals">列总计</el-checkbox></el-form-item>
                  <el-form-item><el-checkbox v-model="draft.styleConfig.showSubTotals">小计</el-checkbox></el-form-item>
                </template>
                <el-form-item label="跳转链接（可选，http/https）">
                  <el-input v-model="draft.styleConfig.jumpUrl" placeholder="https://" />
                </el-form-item>
                <el-form-item v-if="draft.styleConfig.jumpUrl"><el-checkbox v-model="draft.styleConfig.jumpNewWindow">新窗口打开</el-checkbox></el-form-item>
              </el-form>
            </div>
          </el-tab-pane>
        </el-tabs>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.designer { display: flex; flex-direction: column; height: 100%; min-height: 0; }
.designer-bar { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 8px 0 10px; flex: none; }
.name-input { width: 280px; }
.bar-actions { display: flex; gap: 8px; }
.designer-body { display: flex; flex: 1; min-height: 0; gap: 12px; }
.col-fields { width: 220px; display: flex; flex-direction: column; gap: 8px; min-height: 0; flex: none; }
.field-scroll, .cfg-scroll { flex: 1; min-height: 0; overflow-y: auto; }
.field-title { font-size: 12px; color: #6b7280; margin: 8px 0 4px; }
.field-item { padding: 5px 8px; margin-bottom: 4px; border-radius: 4px; cursor: grab; font-size: 13px; border: 1px solid #e5e7eb; background: #fff; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.field-item.dim { border-left: 3px solid #3b82f6; }
.field-item.measure { border-left: 3px solid #10b981; }
.col-preview { flex: 1; min-width: 0; display: flex; flex-direction: column; min-height: 0; }
.preview-box { flex: 1; min-height: 0; border: 1px solid #e5e7eb; border-radius: 6px; background: #fff; padding: 8px; }
.preview-meta { font-size: 12px; color: #6b7280; padding-top: 6px; flex: none; }
.col-config { width: 320px; flex: none; min-height: 0; display: flex; flex-direction: column; border: 1px solid #e5e7eb; border-radius: 6px; padding: 0 10px; background: #fff; }
.designer .config-tabs { flex: 1; min-height: 0; display: flex; flex-direction: column; }
.designer .config-tabs :deep(.el-tabs__content) { flex: 1; min-height: 0; overflow: hidden; }
.designer .config-tabs :deep(.el-tabs__content > .el-tab-pane) { height: 100%; display: flex; flex-direction: column; }
.cfg-block { margin-bottom: 12px; padding: 8px; border: 1px dashed #d1d5db; border-radius: 6px; }
.cfg-title { font-size: 12px; font-weight: 600; margin-bottom: 6px; }
.type-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 6px; }
.type-btn { padding: 5px 2px; border: 1px solid #e5e7eb; background: #fff; border-radius: 4px; cursor: pointer; font-size: 12px; }
.type-btn.active { border-color: #3b82f6; color: #3b82f6; background: #eff6ff; }
.well-row { display: flex; align-items: center; gap: 6px; margin-bottom: 4px; }
.well-col { margin-bottom: 6px; }
.well-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 13px; }
.mini { width: 90px; flex: none; }
.well-hint { font-size: 12px; color: #9ca3af; }
</style>

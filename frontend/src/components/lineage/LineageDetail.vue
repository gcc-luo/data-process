<script setup>
import { computed, ref } from 'vue'
import { kindClass, kindLabel } from './lineage-kinds.js'

/**
 * 右侧详情三视图：对象概览 / 字段血缘 / 任务血缘。
 *
 * 「直接 / 全部」两档共用一份服务端结果：depth=1 取 hops===1，depth=all 保留全部并按跳数分组。
 * 切换档位由父层决定是否重新请求（缓存也在父层），这里只负责展示与 grouping。
 */
const props = defineProps({
  selection: { type: Object, default: () => ({ type: 'node' }) },
  graph: { type: Object, default: null },
  centerId: { type: String, default: null },
  fieldDetail: { type: Object, default: null },
  taskDetail: { type: Object, default: null },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' }
})
const emit = defineEmits(['back', 'center', 'select-task', 'request-field-depth', 'analyze-impact'])

const direction = ref('up')
const fieldDepth = ref('1')
const showAllHops = ref(false)

const node = computed(() => {
  const selection = props.selection || {}
  if (selection.type === 'node' && selection.nodeId) {
    return props.graph?.nodes?.find(item => item.id === selection.nodeId) || null
  }
  if (selection.type === 'field' && selection.nodeId) {
    return props.graph?.nodes?.find(item => item.id === selection.nodeId) || null
  }
  return props.graph?.nodes?.find(item => item.id === props.graph?.center) || null
})
const isFieldView = computed(() => props.selection?.type === 'field')
const isTaskView = computed(() => props.selection?.type === 'task')

/** 该节点相关的边：用于对象概览里的统计与关联任务。 */
const relatedEdges = computed(() => {
  const id = node.value?.id
  if (!id) return []
  return (props.graph?.edges || []).filter(edge => edge.from === id || edge.to === id)
})
const relatedTasks = computed(() => {
  const map = new Map()
  relatedEdges.value.forEach(edge => {
    if (edge.taskId == null) return
    const current = map.get(edge.taskId) || { taskId: edge.taskId, taskName: edge.taskName, taskVersion: edge.taskVersion, kinds: new Map(), outgoing: false, incoming: false }
    current.kinds.set(edge.kind, (current.kinds.get(edge.kind) || 0) + 1)
    if (edge.from === node.value?.id) current.outgoing = true
    if (edge.to === node.value?.id) current.incoming = true
    map.set(edge.taskId, current)
  })
  return [...map.values()]
})
const fieldRows = computed(() => {
  if (!props.fieldDetail) return []
  return direction.value === 'up' ? (props.fieldDetail.upstream || []) : (props.fieldDetail.downstream || [])
})
/** 「直接」只留 1 跳；「全部」按 hops 升序并按层级分组。 */
const visibleRows = computed(() => {
  if (fieldDepth.value === '1') return fieldRows.value.filter(row => row.hops === 1)
  return [...fieldRows.value].sort((a, b) => a.hops - b.hops || String(a.counterpartField).localeCompare(String(b.counterpartField)))
})
const groupedRows = computed(() => {
  const groups = new Map()
  visibleRows.value.forEach(row => {
    if (!groups.has(row.hops)) groups.set(row.hops, [])
    groups.get(row.hops).push(row)
  })
  return [...groups.entries()].sort((a, b) => a[0] - b[0]).map(([hops, rows]) => ({ hops, rows }))
})
const collapsedAfter = computed(() => 5)
const hiddenCount = computed(() => fieldDepth.value === '1' || showAllHops.value
  ? 0
  : Math.max(0, groupedRows.value.filter(group => group.hops > collapsedAfter.value).reduce((sum, group) => sum + group.rows.length, 0)))
const renderedGroups = computed(() => {
  if (fieldDepth.value === '1' || showAllHops.value) return groupedRows.value
  return groupedRows.value.filter(group => group.hops <= collapsedAfter.value)
})
const hasRows = computed(() => visibleRows.value.length > 0)
const fieldDirectionEmpty = computed(() => direction.value === 'up' ? '该字段没有上游来源' : '该字段没有下游去向')

const taskEdges = computed(() => props.taskDetail?.edges || [])
const taskGroups = computed(() => {
  const groups = new Map()
  taskEdges.value.forEach(edge => {
    const key = `${edge.from?.table} → ${edge.to?.table}`
    if (!groups.has(key)) groups.set(key, { key, from: edge.from, to: edge.to, rows: [] })
    groups.get(key).rows.push(edge)
  })
  return [...groups.values()]
})
const taskHasUnresolved = computed(() => taskEdges.value.some(edge => edge.resolved === false))

function setDirection(next) {
  direction.value = next
}
function setFieldDepth(next) {
  if (fieldDepth.value === next) return
  fieldDepth.value = next
  showAllHops.value = false
  emit('request-field-depth', next)
}
function centerOnNode() {
  if (node.value?.objectId != null) emit('center', node.value.objectId)
}
function openTask(taskId) {
  if (taskId != null) emit('select-task', taskId)
}
function tableLine(value) {
  return [value?.schema, value?.table].filter(Boolean).join('.')
}
</script>

<template>
  <aside class="lineage-detail" aria-label="血缘详情">
    <header class="detail-head">
      <button
        v-if="isFieldView || isTaskView"
        type="button"
        class="detail-back"
        aria-label="返回对象概览"
        @click="emit('back')"
      >←</button>
      <h3>{{ isTaskView ? '任务血缘' : isFieldView ? '字段血缘' : '对象概览' }}</h3>
      <span v-if="loading" class="detail-loading">读取中</span>
    </header>

    <div class="detail-body">
      <div v-if="error" class="detail-error">
        <p>{{ error }}</p>
      </div>

      <!-- 任务视图 -->
      <template v-else-if="isTaskView">
        <div v-if="!taskDetail && loading" class="detail-skeleton">
          <span class="sk-line w60"></span><span class="sk-line w80"></span><span class="sk-block"></span>
        </div>
        <template v-else-if="taskDetail">
          <div class="detail-card">
            <h4 class="detail-card-title">{{ taskDetail.taskName }}</h4>
            <p class="detail-card-sub">任务 #{{ taskDetail.taskId }} · v{{ taskDetail.taskVersion }}</p>
            <p class="detail-card-sub">{{ taskDetail.sourceObjectCount }} 个来源对象 → {{ taskDetail.targetObjectCount }} 个目的对象</p>
          </div>
          <div v-if="taskHasUnresolved" class="detail-warn">
            该任务存在未解析的写入：使用 SQL 脚本或动态表名时无法还原字段映射，只能记录到表级。
          </div>
          <div v-if="!taskEdges.length" class="detail-empty">该任务当前版本没有产生字段级血缘。</div>
          <section v-for="group in taskGroups" :key="group.key" class="detail-group">
            <h5 class="detail-group-title">
              <span class="mono-text">{{ tableLine(group.from) }}</span>
              <span class="detail-arrow">→</span>
              <span class="mono-text">{{ tableLine(group.to) }}</span>
            </h5>
            <ul class="detail-rows">
              <li v-for="(row, index) in group.rows" :key="index" class="detail-row">
                <span class="detail-row-kind" :class="kindClass(row.kind)">{{ kindLabel(row.kind) }}</span>
                <span class="detail-row-fields mono-text">
                  <template v-if="row.fromField || row.toField">{{ row.fromField || '?' }} → {{ row.toField || '?' }}</template>
                  <template v-else>表级记录（字段未解析）</template>
                </span>
                <span v-if="row.detail" class="detail-row-detail">{{ row.detail }}</span>
              </li>
            </ul>
          </section>
          <p class="detail-foot">血缘由任务发布时自动解析；修改请前往处理任务重新发布。</p>
        </template>
      </template>

      <!-- 字段视图 -->
      <template v-else-if="isFieldView">
        <div v-if="!fieldDetail && loading" class="detail-skeleton">
          <span class="sk-line w60"></span><span class="sk-line w80"></span><span class="sk-block"></span>
        </div>
        <template v-else-if="fieldDetail">
          <div class="detail-card">
            <h4 class="detail-card-title mono-text">{{ fieldDetail.field }}</h4>
            <p class="detail-card-sub">
              {{ fieldDetail.type || '类型未知' }} · {{ node?.name || '' }}
              <span v-if="fieldDetail.type === ''" class="detail-tag-quiet">该字段已不在当前结构中</span>
            </p>
          </div>
          <div class="detail-switch">
            <el-radio-group :model-value="direction" size="small" @update:model-value="setDirection">
              <el-radio-button value="up">上游</el-radio-button>
              <el-radio-button value="down">下游</el-radio-button>
            </el-radio-group>
            <el-radio-group :model-value="fieldDepth" size="small" @update:model-value="setFieldDepth">
              <el-radio-button value="1">直接</el-radio-button>
              <el-radio-button value="all">全部</el-radio-button>
            </el-radio-group>
          </div>
          <div v-if="fieldDetail.truncated" class="detail-warn">链路过长，仅显示前 500 个节点。</div>
          <div v-if="!hasRows" class="detail-empty">{{ fieldDirectionEmpty }}</div>
          <template v-else>
            <section v-for="group in renderedGroups" :key="group.hops" class="detail-group">
              <h5 v-if="fieldDepth === 'all'" class="detail-group-title">第 {{ group.hops }} 跳</h5>
              <ul class="detail-rows">
                <li v-for="(row, index) in group.rows" :key="index" class="detail-row is-card">
                  <div class="detail-row-head">
                    <span class="detail-row-field mono-text">{{ row.counterpartField }}</span>
                    <span class="detail-row-kind" :class="kindClass(row.kind)">{{ kindLabel(row.kind) }}</span>
                    <span v-if="fieldDepth === 'all'" class="detail-hop">{{ row.hops }} 跳</span>
                  </div>
                  <div class="detail-row-meta">
                    <span>{{ row.node?.name || row.node?.table }}</span>
                    <span class="mono-text detail-row-table">{{ tableLine(row.node) }}</span>
                    <span v-if="row.node?.registered === false" class="detail-tag-quiet">未登记</span>
                  </div>
                  <button type="button" class="detail-row-task" @click="openTask(row.taskId)">
                    {{ row.taskName }} v{{ row.taskVersion }} →
                  </button>
                  <p v-if="row.detail" class="detail-row-detail">{{ row.detail }}</p>
                </li>
              </ul>
            </section>
            <button
              v-if="hiddenCount"
              type="button"
              class="detail-more"
              @click="showAllHops = true"
            >展开剩余 {{ hiddenCount }} 个</button>
            <div v-if="fieldDetail.stoppedByUnresolved && fieldDepth === 'all'" class="detail-warn">
              链路在此中断：上游任务用 SQL 脚本写入，字段映射未能解析。
            </div>
          </template>
          <p class="detail-foot">字段链路来自任务定义中的字段映射、计算与清洗规则。</p>
          <div class="detail-actions">
            <el-button link type="primary" size="small" @click="emit('analyze-impact', { objectId: node?.objectId, field: fieldDetail.field, level: 'field' })">
              查看该字段的影响分析
            </el-button>
          </div>
        </template>
      </template>

      <!-- 对象概览 -->
      <template v-else>
        <div v-if="!node" class="detail-empty">在画布中选择一个对象查看详情。</div>
        <template v-else>
          <div class="detail-card">
            <h4 class="detail-card-title">{{ node.name }}</h4>
            <p class="detail-card-sub mono-text">{{ tableLine(node) }}</p>
            <div class="detail-chips">
              <span class="detail-chip">{{ node.sourceName || `数据源 ${node.sourceId}` }}</span>
              <span v-if="node.schema" class="detail-chip">{{ node.schema }}</span>
              <span v-if="!node.registered" class="detail-chip is-quiet">未登记</span>
            </div>
          </div>

          <div class="detail-stats">
            <div class="detail-stat"><strong>{{ node.hops }}</strong><span>距中心跳数</span></div>
            <div class="detail-stat"><strong>{{ relatedEdges.length }}</strong><span>相关关系</span></div>
            <div class="detail-stat"><strong>{{ node.fields?.length || 0 }}</strong><span>字段数</span></div>
          </div>

          <div class="detail-actions">
            <el-button v-if="node.objectId != null && node.id !== centerId" size="small" @click="centerOnNode">设为视图中心</el-button>
            <el-button v-if="node.objectId != null" link type="primary" size="small" @click="emit('analyze-impact', { objectId: node.objectId, field: null, level: 'table' })">
              分析下游影响
            </el-button>
          </div>

          <section v-if="relatedTasks.length" class="detail-group">
            <h5 class="detail-group-title">关联任务</h5>
            <ul class="detail-rows">
              <li v-for="task in relatedTasks" :key="task.taskId" class="detail-row is-card">
                <div class="detail-row-head">
                  <span class="detail-row-field">{{ task.taskName }}</span>
                  <span class="detail-hop">v{{ task.taskVersion }}</span>
                </div>
                <div class="detail-row-meta">
                  <span>{{ task.incoming ? '写入本对象' : '' }}{{ task.incoming && task.outgoing ? ' · ' : '' }}{{ task.outgoing ? '从本对象读出' : '' }}</span>
                </div>
                <div class="detail-kinds">
                  <span v-for="[kind, count] in [...task.kinds.entries()]" :key="kind" class="detail-row-kind" :class="kindClass(kind)">
                    {{ kindLabel(kind) }} {{ count }}
                  </span>
                </div>
                <button type="button" class="detail-row-task" @click="openTask(task.taskId)">查看任务血缘 →</button>
              </li>
            </ul>
          </section>
          <div v-else class="detail-empty">该对象在当前范围内没有关联任务。</div>

          <p class="detail-foot">血缘由已发布处理任务自动解析，本页只读。</p>
        </template>
      </template>
    </div>
  </aside>
</template>

<style scoped>
.lineage-detail {
  display: flex;
  flex-direction: column;
  min-height: 0;
  height: 100%;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-lg);
  background: var(--color-surface);
  overflow: hidden;
}
.detail-head {
  flex: none;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 9px 12px;
  border-bottom: 1px solid var(--color-border);
}
.detail-head h3 {
  margin: 0;
  font-size: var(--ui-body-size);
  font-weight: 600;
  color: var(--ui-text-primary);
}
.detail-back {
  width: 22px;
  height: 22px;
  padding: 0;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  background: #fff;
  color: var(--ui-text-body);
  cursor: pointer;
}
.detail-back:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}
.detail-loading {
  margin-left: auto;
  font-size: 11px;
  color: var(--ui-text-muted);
}
.detail-body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 10px 12px 14px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.detail-card {
  display: flex;
  flex-direction: column;
  gap: 3px;
}
.detail-card-title {
  margin: 0;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ui-text-primary);
}
.detail-card-sub {
  margin: 0;
  font-size: 11.5px;
  color: var(--ui-text-muted);
}
.detail-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 3px;
}
.detail-chip {
  font-size: 11px;
  line-height: 17px;
  padding: 0 6px;
  border-radius: var(--radius-sm);
  color: var(--ui-text-secondary);
  background: var(--color-surface-subtle);
  border: 1px solid var(--color-border);
}
.detail-chip.is-quiet {
  color: var(--ui-text-muted);
  border-style: dashed;
}
.detail-stats {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 6px;
}
.detail-stat {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 1px;
  padding: 7px 4px;
  border-radius: var(--radius-md);
  background: var(--color-surface-subtle);
  border: 1px solid var(--color-border);
}
.detail-stat strong {
  font-size: 15px;
  font-variant-numeric: tabular-nums;
  color: var(--ui-text-primary);
}
.detail-stat span {
  font-size: 10.5px;
  color: var(--ui-text-muted);
}
.detail-actions {
  display: flex;
  gap: 6px;
}
.detail-switch {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.detail-group {
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.detail-group-title {
  margin: 2px 0 0;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--ui-text-muted);
  display: flex;
  align-items: center;
  gap: 5px;
  flex-wrap: wrap;
}
.detail-arrow {
  color: var(--ui-text-muted);
}
.detail-rows {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.detail-row {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 5px;
  font-size: 12px;
  color: var(--ui-text-body);
}
.detail-row.is-card {
  flex-direction: column;
  align-items: stretch;
  gap: 4px;
  padding: 7px 8px;
  border-radius: var(--radius-md);
  border: 1px solid var(--color-border);
  background: var(--color-surface-subtle);
}
.detail-row-head {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.detail-row-field {
  font-size: 12px;
  font-weight: 600;
  color: var(--ui-text-primary);
}
.detail-row-fields {
  font-size: 11.5px;
  color: var(--ui-text-body);
}
.detail-row-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
  font-size: 11px;
  color: var(--ui-text-muted);
}
.detail-row-table {
  color: var(--ui-text-muted);
}
.detail-row-detail {
  margin: 0;
  font-size: 11px;
  line-height: 1.6;
  color: var(--ui-text-muted);
  word-break: break-word;
}
.detail-row-task {
  align-self: flex-start;
  padding: 0;
  border: 0;
  background: none;
  font-size: 11px;
  color: var(--color-primary);
  cursor: pointer;
}
.detail-row-task:hover {
  text-decoration: underline;
}
.detail-hop {
  font-size: 10.5px;
  color: var(--ui-text-muted);
  font-variant-numeric: tabular-nums;
}
.detail-row-kind {
  flex: none;
  font-size: 10.5px;
  line-height: 15px;
  padding: 0 4px;
  border-radius: 3px;
  border: 1px solid transparent;
  color: var(--ui-text-secondary);
  background: var(--color-surface-subtle);
}
/* 转换类型颜色统一从 tokens 的 --lineage-* 取，与画布边色同源 */
.k-direct { color: var(--lineage-direct); border-color: color-mix(in srgb, var(--lineage-direct) 40%, transparent); }
.k-rename { color: var(--lineage-rename); border-color: color-mix(in srgb, var(--lineage-rename) 40%, transparent); }
.k-cast { color: var(--lineage-cast); border-color: color-mix(in srgb, var(--lineage-cast) 40%, transparent); }
.k-calc { color: var(--lineage-calc); border-color: color-mix(in srgb, var(--lineage-calc) 40%, transparent); }
.k-clean { color: var(--lineage-clean); border-color: color-mix(in srgb, var(--lineage-clean) 40%, transparent); }
.k-mask { color: var(--lineage-mask); border-color: color-mix(in srgb, var(--lineage-mask) 40%, transparent); }
.k-unresolved { color: var(--lineage-unresolved); border-color: var(--lineage-unresolved); border-style: dashed; }
.detail-kinds {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}
.detail-tag-quiet {
  font-size: 10.5px;
  color: var(--ui-text-muted);
  border: 1px dashed var(--color-border-strong);
  border-radius: 3px;
  padding: 0 3px;
}
.detail-warn {
  padding: 6px 8px;
  border-radius: var(--radius-md);
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--color-accent);
  background: color-mix(in srgb, var(--color-accent) 8%, #fff);
  border: 1px solid color-mix(in srgb, var(--color-accent) 28%, transparent);
}
.detail-empty {
  padding: 14px 8px;
  text-align: center;
  font-size: 12px;
  color: var(--ui-text-muted);
  border: 1px dashed var(--color-border-strong);
  border-radius: var(--radius-md);
}
.detail-error {
  padding: 8px;
  border-radius: var(--radius-md);
  font-size: 12px;
  color: var(--color-danger);
  background: color-mix(in srgb, var(--color-danger) 7%, #fff);
  border: 1px solid color-mix(in srgb, var(--color-danger) 26%, transparent);
}
.detail-error p {
  margin: 0;
}
.detail-more {
  align-self: center;
  padding: 3px 10px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  background: #fff;
  font-size: 11.5px;
  color: var(--ui-text-secondary);
  cursor: pointer;
}
.detail-more:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}
.detail-foot {
  margin: 2px 0 0;
  font-size: 10.5px;
  line-height: 1.6;
  color: var(--ui-text-muted);
}
.detail-skeleton {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 4px 0;
}
.sk-line,
.sk-block {
  display: block;
  border-radius: var(--radius-md);
  background: linear-gradient(90deg, var(--color-surface-subtle), var(--color-border), var(--color-surface-subtle));
  background-size: 200% 100%;
  animation: lineage-detail-skeleton 1.4s ease-in-out infinite;
}
.sk-line { height: 11px; }
.sk-block { height: 96px; }
.w60 { width: 60%; }
.w80 { width: 80%; }
@keyframes lineage-detail-skeleton {
  0% { background-position: 100% 0; }
  100% { background-position: -100% 0; }
}
</style>

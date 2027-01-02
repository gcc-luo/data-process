<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { VueFlow, useVueFlow } from '@vue-flow/core'
import { Background } from '@vue-flow/background'
import '@vue-flow/core/dist/style.css'
import '@vue-flow/core/dist/theme-default.css'
import LineageNode from './LineageNode.vue'
import LineageEdge from './LineageEdge.vue'
import { layoutNodes } from './lineage-layout.js'
import { kindsInEdges, kindLabel, kindColor } from './lineage-kinds.js'

const FIELD_ANY = '__any__'
const FLOW_ID = 'data-lineage'

const props = defineProps({
  graph: { type: Object, default: null },
  centerId: { type: String, default: null },
  level: { type: String, default: 'field' },
  selection: { type: Object, default: () => ({ type: 'node' }) },
  loading: { type: Boolean, default: false }
})
const emit = defineEmits(['select', 'center', 'refresh'])

const nodeTypes = { lineageNode: LineageNode }
const edgeTypes = { lineageEdge: LineageEdge }
const canvasEl = ref(null)
const { fitView, zoomIn, zoomOut } = useVueFlow(FLOW_ID)

const nodes = computed(() => props.graph?.nodes || [])
const edges = computed(() => props.graph?.edges || [])
const isTableLevel = computed(() => props.level === 'table')
const isEmpty = computed(() => !nodes.value.length)
/** 大图默认收起边标签，减少重叠；悬停/选中时仍然显示。 */
const compactLabels = computed(() => edges.value.length > 200)

/** 当前选中/高亮的节点集合：用于给节点加 .dim，给相关边加 .highlighted。 */
const highlight = computed(() => {
  const selection = props.selection || {}
  const active = new Set()
  if (selection.type === 'task' && selection.taskId != null) {
    edges.value.filter(edge => edge.taskId === selection.taskId).forEach(edge => { active.add(edge.from); active.add(edge.to) })
    return { active, field: null }
  }
  if (selection.type === 'field' && selection.field) {
    edges.value.forEach(edge => {
      if (edge.fromField === selection.field) active.add(edge.from)
      if (edge.toField === selection.field) active.add(edge.to)
    })
    return { active, field: selection.field }
  }
  if (selection.type === 'node' && selection.nodeId) active.add(selection.nodeId)
  return { active, field: null }
})

/** 每个节点需要渲染哪些端口：vue-flow 依赖 handle 存在才能连边。 */
const portsByNode = computed(() => {
  const map = new Map()
  const ensure = id => {
    if (!map.has(id)) map.set(id, { in: new Set(), out: new Set() })
    return map.get(id)
  }
  nodes.value.forEach(node => ensure(node.id))
  edges.value.forEach(edge => {
    ensure(edge.from).out.add(edge.fromField || FIELD_ANY)
    ensure(edge.to).in.add(edge.toField || FIELD_ANY)
  })
  return map
})

/** 表级节点页脚要显示「↑入 ↓出」的对象数（不是字段边数），按节点对去重。 */
const degreeByNode = computed(() => {
  const map = new Map()
  const ensure = id => {
    if (!map.has(id)) map.set(id, { in: new Set(), out: new Set() })
    return map.get(id)
  }
  edges.value.forEach(edge => {
    ensure(edge.to).in.add(edge.from)
    ensure(edge.from).out.add(edge.to)
  })
  const result = new Map()
  map.forEach((value, id) => result.set(id, { in: value.in.size, out: value.out.size }))
  return result
})

const layout = computed(() => {
  if (!nodes.value.length) return { positions: new Map(), columns: new Map() }
  return layoutNodes({ nodes: nodes.value, edges: edges.value, centerId: props.centerId, level: props.level })
})

const flowNodes = computed(() => nodes.value.map(node => {
  const position = layout.value.positions.get(node.id) || { x: 0, y: 0 }
  const active = highlight.value.active
  const degree = degreeByNode.value.get(node.id) || { in: 0, out: 0 }
  return {
    id: node.id,
    type: 'lineageNode',
    position: { x: position.x, y: position.y },
    data: {
      node,
      level: props.level,
      isCenter: node.id === props.centerId,
      selected: active.has(node.id),
      dim: active.size > 0 && !active.has(node.id),
      activeField: highlight.value.field,
      ports: portsByNode.value.get(node.id) || { in: new Set(), out: new Set() },
      tableIn: degree.in,
      tableOut: degree.out,
      onSelect: payload => emit('select', payload),
      onCenter: objectId => emit('center', objectId)
    },
    draggable: false,
    connectable: false
  }
}))

const flowEdges = computed(() => edges.value.map(edge => {
  const active = highlight.value.active
  const related = active.has(edge.from) || active.has(edge.to)
  const fieldRelated = highlight.value.field
    ? edge.fromField === highlight.value.field || edge.toField === highlight.value.field
    : false
  return {
    id: edge.id,
    type: 'lineageEdge',
    source: edge.from,
    target: edge.to,
    sourceHandle: isTableLevel.value ? FIELD_ANY : (edge.fromField || FIELD_ANY),
    targetHandle: isTableLevel.value ? FIELD_ANY : (edge.toField || FIELD_ANY),
    data: {
      edge,
      level: props.level,
      highlighted: active.size > 0 && (related || fieldRelated),
      dim: active.size > 0 && !related && !fieldRelated,
      compact: compactLabels.value,
      onSelect: payload => emit('select', payload)
    }
  }
}))

const legend = computed(() => kindsInEdges(edges.value).map(kind => ({
  kind,
  label: kindLabel(kind),
  color: kindColor(kind)
})))

const columnCount = computed(() => new Set([...layout.value.columns.values()]).size)

/**
 * fitView 依赖节点 dimensions：首帧节点尚未测量时 fitView 会直接返回 false，
 * 因此既在下次 tick 尝试，也在 nodesInitialized 后补一次，避免图上节点被裁到画布外。
 *
 * minZoom 给 0.85：整图缩放到 0.7 时字段名的中文只有 7px 左右，读不出来。
 * 宁可让画布可以横向拖动，也不把中文压成灰块。
 */
const FIT_MIN_ZOOM = 0.85
let fitTimer = null
function fit(retry = 2) {
  if (fitTimer) { clearTimeout(fitTimer); fitTimer = null }
  const attempt = remaining => {
    Promise.resolve(fitView({ padding: 0.12, minZoom: FIT_MIN_ZOOM, maxZoom: 1, duration: 220 })).then(done => {
      if (done === false && remaining > 0) fitTimer = setTimeout(() => attempt(remaining - 1), 120)
    })
  }
  nextTick(() => attempt(retry))
}

function onNodesReady() {
  fit(3)
}

watch(() => [props.graph?.center, props.level, props.graph?.edges?.length, props.graph?.nodes?.length], () => fit(4), { flush: 'post' })

onBeforeUnmount(() => { if (fitTimer) clearTimeout(fitTimer) })

function zoom(direction) {
  if (direction === 'in') zoomIn({ duration: 160 })
  else zoomOut({ duration: 160 })
}
</script>

<template>
  <div ref="canvasEl" class="lineage-canvas">
    <VueFlow
      :id="FLOW_ID"
      :nodes="flowNodes"
      :edges="flowEdges"
      :node-types="nodeTypes"
      :edge-types="edgeTypes"
      :min-zoom="0.4"
      :max-zoom="2"
      :nodes-draggable="false"
      :nodes-connectable="false"
      :edges-updatable="false"
      :delete-key-code="null"
      :default-viewport="{ zoom: 1 }"
      class="lineage-flow"
      @nodes-initialized="onNodesReady"
    >
      <Background :gap="20" :size="1" pattern-color="#dfe6f0" />
    </VueFlow>

    <!-- 画布浮层：任何一层都不拦截画布拖拽（除控件本身） -->
    <div v-if="graph?.truncated" class="ln-overlay ln-overlay-top">
      <span>图较大，已按跳数截断显示前 {{ nodes.length }} 个节点。完整下游请看「影响分析」。</span>
    </div>

    <div v-if="isEmpty && !loading" class="ln-empty">
      <h3>这个对象还没有血缘</h3>
      <p>血缘只来自已发布处理任务。为该对象创建或引用它的任务并发布后，这里会自动出现表级与字段级链路。</p>
      <el-button size="small" @click="emit('refresh')">重新读取</el-button>
    </div>

    <div v-if="!isEmpty" class="ln-legend">
      <span v-for="item in legend" :key="item.kind" class="ln-legend-item">
        <i class="ln-legend-dot" :style="{ background: item.color }"></i>{{ item.label }}
      </span>
      <span v-if="isTableLevel" class="ln-legend-hint">表级 · 边标签为任务与字段数</span>
    </div>

    <div v-if="!isEmpty" class="ln-toolbar" role="toolbar" aria-label="画布缩放">
      <button type="button" title="放大" aria-label="放大" @click="zoom('in')">＋</button>
      <button type="button" title="缩小" aria-label="缩小" @click="zoom('out')">－</button>
      <button type="button" title="适应画布" aria-label="适应画布" @click="fit">⤢</button>
      <span class="ln-toolbar-meta">{{ nodes.length }} 节点 · {{ edges.length }} 关系 · {{ columnCount }} 层</span>
    </div>

    <div v-if="loading" class="ln-loading" aria-live="polite">正在读取血缘…</div>
  </div>
</template>

<style scoped>
.lineage-canvas {
  position: relative;
  flex: 1;
  min-height: 0;
  height: 100%;
}
.lineage-flow {
  width: 100%;
  height: 100%;
  background: var(--lineage-canvas-bg);
}
.ln-overlay {
  position: absolute;
  left: 12px;
  right: 12px;
  z-index: 6;
  pointer-events: none;
}
.ln-overlay-top {
  top: 10px;
  display: flex;
  justify-content: center;
}
.ln-overlay-top span {
  pointer-events: auto;
  max-width: 620px;
  padding: 5px 10px;
  border-radius: var(--radius-md);
  font-size: 12px;
  line-height: 18px;
  color: var(--ui-text-secondary);
  background: color-mix(in srgb, #fff 92%, var(--color-accent));
  border: 1px solid color-mix(in srgb, var(--color-accent) 32%, transparent);
  box-shadow: var(--shadow-card);
}
.ln-empty {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 24px;
  text-align: center;
  z-index: 5;
  pointer-events: none;
}
.ln-empty h3 {
  margin: 0;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ui-text-primary);
}
.ln-empty p {
  margin: 0 0 6px;
  max-width: 380px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--ui-text-muted);
}
.ln-empty .el-button {
  pointer-events: auto;
}
.ln-legend {
  position: absolute;
  left: 10px;
  bottom: 10px;
  z-index: 5;
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  max-width: calc(100% - 20px);
  padding: 5px 9px;
  border-radius: var(--radius-md);
  background: color-mix(in srgb, #fff 94%, transparent);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
}
.ln-legend-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  color: var(--ui-text-secondary);
}
.ln-legend-dot {
  width: 8px;
  height: 2px;
  border-radius: 1px;
}
.ln-legend-hint {
  font-size: 11px;
  color: var(--ui-text-muted);
}
.ln-toolbar {
  position: absolute;
  right: 10px;
  bottom: 10px;
  z-index: 5;
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 4px 6px;
  border-radius: var(--radius-md);
  background: color-mix(in srgb, #fff 94%, transparent);
  border: 1px solid var(--color-border);
  box-shadow: var(--shadow-card);
}
.ln-toolbar button {
  width: 24px;
  height: 24px;
  padding: 0;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-sm);
  background: #fff;
  color: var(--ui-text-body);
  font-size: 13px;
  line-height: 1;
  cursor: pointer;
}
.ln-toolbar button:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}
.ln-toolbar button:focus-visible {
  outline: 2px solid var(--color-primary);
  outline-offset: 1px;
}
.ln-toolbar-meta {
  margin-left: 4px;
  padding-left: 8px;
  border-left: 1px solid var(--color-border);
  font-size: 11px;
  color: var(--ui-text-muted);
  font-variant-numeric: tabular-nums;
}
.ln-loading {
  position: absolute;
  top: 10px;
  right: 10px;
  z-index: 6;
  padding: 3px 8px;
  border-radius: var(--radius-sm);
  font-size: 11.5px;
  color: var(--ui-text-secondary);
  background: color-mix(in srgb, #fff 92%, transparent);
  border: 1px solid var(--color-border);
}
</style>

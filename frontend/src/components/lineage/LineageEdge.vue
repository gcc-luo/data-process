<script setup>
import { computed, ref } from 'vue'
import { EdgeLabelRenderer, getSmoothStepPath } from '@vue-flow/core'
import { kindClass, kindColor, kindLabel } from './lineage-kinds.js'

/** 血缘边：颜色只看转换类型（--lineage-*），未解析为虚线。 */
const props = defineProps({
  id: String,
  sourceX: Number,
  sourceY: Number,
  targetX: Number,
  targetY: Number,
  sourcePosition: String,
  targetPosition: String,
  markerEnd: String,
  data: Object,
  selected: Boolean
})

const edge = computed(() => props.data?.edge || {})
const kind = computed(() => edge.value.kind || 'DIRECT')
const isUnresolved = computed(() => edge.value.resolved === false || kind.value === 'UNRESOLVED')
const isTableLevel = computed(() => props.data?.level === 'table')
const highlighted = computed(() => Boolean(props.data?.highlighted))
const dimmed = computed(() => Boolean(props.data?.dim))
const hovered = ref(false)

/** 表级标签抬高量（画布坐标）：足够压住标签自身高度而不碰到节点标题栏。 */
const TABLE_LABEL_LIFT = 52

/**
 * 标签显示策略（对齐 spec「悬停连线才显示浮层标签」）：
 * - 表级：常驻「任务名 v版本」，那是表级唯一要读的信息；
 * - 字段级：列间隙只有几十像素，`from → to` 常驻必然压住端口的字段名，
 *   所以只在悬停、命中高亮、或大图收起标签时按需渲染。
 */
const showLabel = computed(() => {
  if (!labelText.value) return false
  if (isTableLevel.value) return true
  if (props.data?.compact) return highlighted.value || hovered.value
  return highlighted.value || hovered.value
})

const visibleLabel = computed(() => (isTableLevel.value || highlighted.value || hovered.value ? labelText.value : kindLabel(kind.value)))

const pathInfo = computed(() => {
  const [path, labelX, labelY] = getSmoothStepPath({
    sourceX: props.sourceX,
    sourceY: props.sourceY,
    sourcePosition: props.sourcePosition,
    targetX: props.targetX,
    targetY: props.targetY,
    targetPosition: props.targetPosition,
    borderRadius: 10
  })
  return { path, labelX, labelY }
})

/**
 * getSmoothStepPath 的 labelX 落在节点边缘，标签会压住端口的字段名。
 * 这里改放到两列间隙的中线上：标签宽度一半的余量由 transform 的 -50% 消化。
 *
 * 表级标签比列间隙宽得多（任务名 + 版本），横向放在间隙里必然压住节点文字，
 * 因此抬到连线上方的空白带，只跟自己的连线重叠。
 */
const labelPos = computed(() => {
  const gapCenter = (props.sourceX + props.targetX) / 2
  const y = isTableLevel.value ? props.sourceY - TABLE_LABEL_LIFT : props.sourceY
  return { x: gapCenter, y }
})

const pathStyle = computed(() => {
  const style = {
    stroke: kindColor(kind.value),
    strokeWidth: highlighted.value ? 2.2 : 1.5,
    opacity: dimmed.value ? 0.25 : 1
  }
  if (isUnresolved.value) style.strokeDasharray = '4 3'
  return style
})

const labelText = computed(() => {
  if (isTableLevel.value) {
    // 表级一屏里列间隙很窄，标签只承担「这是哪个任务」；字段数与类型分布放在悬停 tooltip。
    const task = edge.value.taskName ? `${edge.value.taskName} v${edge.value.taskVersion}` : ''
    return task || kindLabel(kind.value)
  }
  const from = edge.value.fromField
  const to = edge.value.toField
  if (!from && !to) return `${kindLabel(kind.value)}${edge.value.taskName ? ` · ${edge.value.taskName}` : ''}`
  return `${from || '?'} → ${to || '?'}`
})

/** 表级标签的悬停补充：任务名之外还要能立刻读到类型分布与字段数。 */
const tableSummary = computed(() => {
  const count = edge.value.fieldCount
  const kinds = edge.value.kinds ? Object.keys(edge.value.kinds).map(kindLabel).join('/') : ''
  const parts = [kinds, count != null ? `${count} 字段` : ''].filter(Boolean)
  return parts.join(' · ')
})

const tooltip = computed(() => {
  const parts = []
  if (edge.value.taskName) parts.push(`${edge.value.taskName} v${edge.value.taskVersion}`)
  parts.push(kindLabel(kind.value))
  if (isTableLevel.value && tableSummary.value) parts.push(tableSummary.value)
  if (edge.value.detail) parts.push(edge.value.detail)
  if (isUnresolved.value) parts.push('字段映射未解析，链路在此中断')
  return parts.join(' · ')
})

function click() {
  if (edge.value.taskId == null) return
  props.data?.onSelect?.({ type: 'task', taskId: edge.value.taskId, edgeId: props.id })
}
</script>

<template>
  <g :class="{ 'is-dim': dimmed }" @mouseenter="hovered = true" @mouseleave="hovered = false">
    <path :d="pathInfo.path" fill="none" stroke="transparent" stroke-width="14" class="ln-edge-hit" @click.stop="click" />
    <path
      :id="id"
      class="ln-edge-path"
      :class="[kindClass(kind), { 'is-unresolved': isUnresolved, 'is-hovered': hovered }]"
      :d="pathInfo.path"
      :style="pathStyle"
      :marker-end="markerEnd"
    >
      <title>{{ tooltip }}</title>
    </path>
    <EdgeLabelRenderer v-if="showLabel">
      <div
        class="ln-edge-label nodrag nopan"
        :class="[kindClass(kind), { 'is-highlighted': highlighted, 'is-table': isTableLevel }]"
        :style="{ transform: `translate(-50%, -50%) translate(${labelPos.x}px, ${labelPos.y}px)` }"
        @click.stop="click"
      >
        {{ visibleLabel }}<span v-if="isTableLevel && tableSummary" class="ln-edge-label-sub">{{ tableSummary }}</span>
      </div>
    </EdgeLabelRenderer>
  </g>
</template>

<style scoped>
.ln-edge-path {
  fill: none;
  transition: stroke-width .16s ease, opacity .16s ease;
}
.ln-edge-hit {
  cursor: pointer;
}
.ln-edge-path.is-hovered {
  stroke-width: 2.4;
}
.ln-edge-label {
  position: absolute;
  pointer-events: all;
  max-width: 220px;
  padding: 1px 6px;
  border-radius: var(--radius-sm);
  font-size: 10.5px;
  line-height: 16px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  color: var(--ui-text-body);
  background: #fff;
  border: 1px solid var(--color-border-strong);
  box-shadow: var(--shadow-card);
  cursor: pointer;
  z-index: 4;
}
/* 表级标签常驻且更长，白底要能压住连线而不是被连线压住 */
.ln-edge-label.is-table {
  max-width: 240px;
  z-index: 5;
}
.ln-edge-label-sub {
  margin-left: 5px;
  font-size: 10px;
  color: var(--ui-text-muted);
}
.ln-edge-label.is-highlighted {
  color: var(--ui-text-primary);
  border-color: currentColor;
  z-index: 6;
}
.ln-edge-label.k-unresolved {
  color: var(--lineage-unresolved);
  border-style: dashed;
  border-color: var(--lineage-unresolved);
  background: color-mix(in srgb, var(--lineage-unresolved) 8%, #fff);
}
</style>

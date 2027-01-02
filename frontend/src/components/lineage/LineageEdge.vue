<script setup>
import { computed } from 'vue'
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
const showLabel = computed(() => {
  if (props.data?.compact && !highlighted.value) return false
  return Boolean(labelText.value)
})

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
    const count = edge.value.fieldCount
    const task = edge.value.taskName ? `${edge.value.taskName} v${edge.value.taskVersion}` : ''
    const kinds = edge.value.kinds ? Object.keys(edge.value.kinds).map(kindLabel).join('/') : ''
    const parts = [task, kinds, count != null ? `${count} 字段` : ''].filter(Boolean)
    return parts.join(' · ')
  }
  const from = edge.value.fromField
  const to = edge.value.toField
  if (!from && !to) return `${kindLabel(kind.value)}${edge.value.taskName ? ` · ${edge.value.taskName}` : ''}`
  return `${from || '?'} → ${to || '?'}`
})

const tooltip = computed(() => {
  const parts = []
  if (edge.value.taskName) parts.push(`${edge.value.taskName} v${edge.value.taskVersion}`)
  parts.push(kindLabel(kind.value))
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
  <g :class="{ 'is-dim': dimmed }">
    <path :d="pathInfo.path" fill="none" stroke="transparent" stroke-width="14" class="ln-edge-hit" @click.stop="click" />
    <path
      :id="id"
      class="ln-edge-path"
      :class="[kindClass(kind), { 'is-unresolved': isUnresolved }]"
      :d="pathInfo.path"
      :style="pathStyle"
      :marker-end="markerEnd"
    >
      <title>{{ tooltip }}</title>
    </path>
    <EdgeLabelRenderer v-if="showLabel">
      <div
        class="ln-edge-label nodrag nopan"
        :class="[kindClass(kind), { 'is-highlighted': highlighted }]"
        :style="{ transform: `translate(-50%, -50%) translate(${pathInfo.labelX}px, ${pathInfo.labelY}px)` }"
        @click.stop="click"
      >
        {{ labelText }}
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
}
.ln-edge-label.is-highlighted {
  color: var(--ui-text-primary);
  border-color: currentColor;
}
.ln-edge-label.k-unresolved {
  color: var(--lineage-unresolved);
  border-style: dashed;
  border-color: var(--lineage-unresolved);
  background: color-mix(in srgb, var(--lineage-unresolved) 8%, #fff);
}
</style>

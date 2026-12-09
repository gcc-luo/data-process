<script setup>
import { computed, inject, ref } from 'vue'
import { EdgeLabelRenderer, getSmoothStepPath } from '@vue-flow/core'

const props = defineProps({
  id: String,
  sourceX: Number,
  sourceY: Number,
  targetX: Number,
  targetY: Number,
  sourcePosition: String,
  targetPosition: String,
  style: Object,
  markerEnd: String,
  label: String,
  data: Object,
  selected: Boolean
})

const HOP_MS = 900
const PAUSE_MS = 320

const pathEl = ref(null)
const flowClock = inject('orchFlowClock', null)
const reducedMotion = typeof window !== 'undefined'
  && window.matchMedia?.('(prefers-reduced-motion: reduce)').matches

const pathInfo = computed(() => {
  const [path, labelX, labelY] = getSmoothStepPath({
    sourceX: props.sourceX,
    sourceY: props.sourceY,
    sourcePosition: props.sourcePosition,
    targetX: props.targetX,
    targetY: props.targetY,
    targetPosition: props.targetPosition,
    borderRadius: 8
  })
  return { path, labelX, labelY }
})

const edgeStyle = computed(() => {
  const base = { ...(props.style || {}) }
  if (props.selected) {
    base.stroke = '#2575e6'
    base.strokeWidth = 2.4
  }
  return base
})

const edgeLabel = computed(() => props.label || props.data?.label || '')

const particlePos = computed(() => {
  if (reducedMotion || !flowClock || !props.data?.downstream) return null
  const depth = props.data.depth
  const maxDepth = props.data.maxDepth
  if (depth == null || depth < 0 || maxDepth == null || maxDepth < 0) return null
  const totalCycle = (maxDepth + 1) * HOP_MS + PAUSE_MS
  const elapsed = flowClock.elapsed % totalCycle
  const localMs = elapsed - depth * HOP_MS
  if (localMs < 0 || localMs > HOP_MS) return null
  const el = pathEl.value
  if (!el || typeof el.getTotalLength !== 'function') return null
  const totalLen = el.getTotalLength()
  if (!totalLen) return null
  const t = localMs / HOP_MS
  const eased = t < 0.5 ? 2 * t * t : 1 - Math.pow(-2 * t + 2, 2) / 2
  const pt = el.getPointAtLength(eased * totalLen)
  return { x: pt.x, y: pt.y }
})
</script>

<template>
  <g>
    <path
      class="vue-flow__edge-interaction"
      :d="pathInfo.path"
      fill="none"
      stroke="transparent"
      stroke-width="14"
    />
    <path
      :id="id"
      ref="pathEl"
      class="vue-flow__edge-path orch-edge-path"
      :d="pathInfo.path"
      :style="edgeStyle"
      :marker-end="markerEnd"
    />
    <g v-if="particlePos" class="orch-flow-particle" pointer-events="none">
      <circle :cx="particlePos.x" :cy="particlePos.y" r="7" fill="#ef5350" opacity="0.2" />
      <circle :cx="particlePos.x" :cy="particlePos.y" r="3.8" fill="#ef5350" stroke="#ffffff" stroke-width="1.2" />
    </g>
    <EdgeLabelRenderer v-if="edgeLabel">
      <div
        class="orch-edge-label nodrag nopan"
        :style="{ transform: `translate(-50%, -50%) translate(${pathInfo.labelX}px, ${pathInfo.labelY}px)` }"
      >
        {{ edgeLabel }}
      </div>
    </EdgeLabelRenderer>
  </g>
</template>

<style scoped>
.orch-edge-path {
  fill: none;
  transition: stroke 0.18s ease, stroke-width 0.18s ease;
}

.orch-edge-label {
  position: absolute;
  pointer-events: all;
  background: #ffffff;
  border: 1px solid #f5dfb4;
  color: #b86e00;
  font-size: 11px;
  line-height: 16px;
  padding: 1px 6px;
  border-radius: 4px;
}
</style>

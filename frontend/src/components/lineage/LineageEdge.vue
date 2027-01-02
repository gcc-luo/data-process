<script setup>
import { computed, ref } from 'vue'
import { EdgeLabelRenderer, getSmoothStepPath } from '@vue-flow/core'
import { kindClass, kindColor, kindLabel } from './lineage-kinds.js'
import { corridorAnchor, corridorOf, tableLabelY } from './lineage-layout.js'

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

/**
 * 标签显示策略（对齐 spec「悬停连线才显示浮层标签」）：
 * - 表级常态：常驻「任务名 v版本」，那是表级唯一要读的信息；
 * - 表级大图（边数超过阈值）：收起常驻标签，只在悬停这一条时显示——
 *   走廊只容得下一条标签宽，边一密集，常驻标签必然在走廊里前后叠住；
 * - 字段级：始终只在悬停这一条边时显示。**不要**因为 highlighted 就批量弹出 ——
 *   选中一个字段时命中它的边可能有好几条，同时弹标签会叠成一团。
 */
const showLabel = computed(() => {
  if (!labelText.value) return false
  if (isTableLevel.value) return !props.data?.compact || hovered.value
  return hovered.value
})

const visibleLabel = computed(() => (isTableLevel.value || hovered.value ? labelText.value : kindLabel(kind.value)))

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
 * 这里改放到走线走廊的中线上：标签宽度一半的余量由 transform 的 -50% 消化。
 *
 * 表级标签比列间隙宽得多（任务名 + 版本），横向放在间隙里必然压住节点文字，
 * 因此抬到连线上方的空白带，只跟自己的连线重叠；同一源表的多条出边再逐层错开。
 *
 * 横向锚点是「源侧走线走廊的中线」，不是源与目标的中点：只有相邻列时两者才相等。
 * 跨列边（ODS 直连 ADS、跳层加工）的中点会落在中途某列的节点带上，标签直接盖住那张表，
 * 所以按走廊算，与跨几列无关。
 */
const labelPos = computed(() => {
  const x = corridorAnchor({ sourceX: props.sourceX, targetX: props.targetX, level: props.data?.level })
  const y = isTableLevel.value
    ? tableLabelY(props.sourceY, props.data?.labelIndex || 0)
    : props.sourceY
  return { x, y }
})

/**
 * 标签宽度按走廊宽度**精确**给定，而不是只给 max-width。
 *
 * 走廊是唯一没有节点的横向带：标签只要严格落在走廊内，纵向放在哪个高度都不会压住节点。
 * 只设 max-width 是不够的——`max-width` 是内容宽度，再加上 padding 与 border 后实际渲染
 * 比走廊宽出十几像素，两侧各溢出一截就压到邻列节点上（压测实测溢出 51px 的横向重叠）。
 * 因此给死宽度并配 box-sizing: border-box，让 padding 也算在这段宽度里。
 *
 * 另减 4px：走廊宽度是整数、节点边框有亚像素，标签取满会与两侧节点边框相切，
 * 判定与视觉上都算「贴上去了」。留 2px 内缩，两侧都不接触。
 */
const labelStyle = computed(() => {
  const corridor = corridorOf(props.data?.level)
  return {
    transform: `translate(-50%, -50%) translate(${labelPos.value.x}px, ${labelPos.value.y}px)`,
    width: `${corridor - 4}px`,
    boxSizing: 'border-box'
  }
})

/** 字段级两行排布：来源字段一行、目的字段一行。 */
const fieldParts = computed(() => {
  if (isTableLevel.value) return null
  const from = edge.value.fromField
  const to = edge.value.toField
  if (!from && !to) return null
  return { from: from || '?', to: to || '?' }
})

/** 表级两行排布：任务名一行，版本与字段统计一行。 */
const tableParts = computed(() => {
  if (!isTableLevel.value) return null
  const name = edge.value.taskName
  if (!name) return null
  return { name, meta: `v${edge.value.taskVersion}${tableSummary.value ? ` · ${tableSummary.value}` : ''}` }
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
        :class="[kindClass(kind), { 'is-highlighted': highlighted, 'is-table': isTableLevel, 'is-field': !isTableLevel }]"
        :style="labelStyle"
        @click.stop="click"
      >
        <template v-if="tableParts">
          <span class="ln-edge-label-line">{{ tableParts.name }}</span>
          <span class="ln-edge-label-line ln-edge-label-sub">{{ tableParts.meta }}</span>
        </template>
        <template v-else-if="fieldParts">
          <span class="ln-edge-label-line">{{ fieldParts.from }}</span>
          <span class="ln-edge-label-line">{{ fieldParts.to }}</span>
        </template>
        <template v-else>{{ visibleLabel }}</template>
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
  /* 宽度上限由 labelStyle 按走廊宽度给出：这里不再写死数值，否则两处会打架 */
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
/* 表级标签常驻，白底要能压住连线而不是被连线压住 */
.ln-edge-label.is-table {
  z-index: 5;
}
/*
 * 两种标签都必须是两行：走廊只有几十像素宽，单行放不下「任务名 v版本」或「from → to」，
 * 单行一旦溢出走廊，横向就会压住两侧节点——纵向挪到哪一行都没用。
 */
.ln-edge-label.is-table,
.ln-edge-label.is-field {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  padding: 1px 4px;
  line-height: 14px;
  text-align: center;
}
.ln-edge-label-line {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ln-edge-label.is-table .ln-edge-label-line,
.ln-edge-label.is-field .ln-edge-label-line {
  text-align: center;
}
.ln-edge-label-sub {
  margin-left: 0;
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

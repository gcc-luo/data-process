<script setup>
import { computed } from 'vue'
import { Handle, Position } from '@vue-flow/core'
import { kindClass, kindColor, kindLabel } from './lineage-kinds.js'

/**
 * 血缘节点：表级只显示表信息，字段级逐字段一行并在行尾挂 Handle。
 * 端口 id 直接用字段名（与 OrchestratorEditor 的逐行 Handle 同构），未解析/表级用 FIELD_ANY。
 */
const FIELD_ANY = '__any__'

const props = defineProps({
  id: { type: String, required: true },
  data: { type: Object, required: true }
})

const node = computed(() => props.data.node || {})
const level = computed(() => props.data.level || 'field')
const isCenter = computed(() => Boolean(props.data.isCenter))
const isSelected = computed(() => Boolean(props.data.selected))
const isFieldLevel = computed(() => level.value === 'field')
const fields = computed(() => node.value.fields || [])
const hasFields = computed(() => isFieldLevel.value && fields.value.length > 0)
const registered = computed(() => node.value.registered !== false)
const ports = computed(() => props.data.ports || { in: new Set(), out: new Set() })
/** 宽度由布局给定：节点不允许被长表名撑开，否则会压住下一列。 */
const nodeWidth = computed(() => props.data.nodeWidth || null)
const widthStyle = computed(() => (nodeWidth.value ? { width: `${nodeWidth.value}px` } : {}))

function portId(field) {
  return field?.name || FIELD_ANY
}
function hasIn(field) {
  return ports.value.in?.has(portId(field)) || ports.value.in?.has(FIELD_ANY)
}
function hasOut(field) {
  return ports.value.out?.has(portId(field)) || ports.value.out?.has(FIELD_ANY)
}
function selectNode() {
  props.data.onSelect?.({ type: 'node', objectId: node.value.objectId, nodeId: props.id })
}
function selectField(field) {
  if (node.value.objectId == null) {
    props.data.onSelect?.({ type: 'node', objectId: null, nodeId: props.id })
    return
  }
  props.data.onSelect?.({ type: 'field', objectId: node.value.objectId, field: field.name, nodeId: props.id, depth: '1' })
}
function center() {
  if (node.value.objectId != null) props.data.onCenter?.(node.value.objectId)
}
function onKey(event, handler) {
  if (event.key === 'Enter' || event.key === ' ') {
    event.preventDefault()
    handler()
  }
}
function tableLine() {
  return [node.value.schema, node.value.table].filter(Boolean).join('.')
}
/** 表级页脚第二行：入/出关系数，让表级视图也能读到「这张表在链路里的位置」。 */
const tableSummary = computed(() => {
  const ins = props.data.tableIn ?? 0
  const outs = props.data.tableOut ?? 0
  return ins || outs ? `↑${ins} ↓${outs}` : ''
})
</script>

<template>
  <div
    class="ln-node"
    :style="widthStyle"
    :class="{
      'is-center': isCenter,
      'is-selected': isSelected,
      'is-unregistered': !registered,
      'is-table-level': !isFieldLevel,
      'is-dim': data.dim
    }"
  >
    <!-- 表级只有一个节点级端口；字段级每行一对 -->
    <template v-if="!hasFields">
      <Handle :id="FIELD_ANY" type="target" :position="Position.Left" class="ln-handle" />
      <Handle :id="FIELD_ANY" type="source" :position="Position.Right" class="ln-handle" />
    </template>

    <div
      class="ln-node-head"
      role="button"
      tabindex="0"
      :aria-label="`${node.name || node.table} ${tableLine()}`"
      @click.stop="selectNode"
      @keydown="onKey($event, selectNode)"
      @dblclick.stop="center"
    >
      <span class="ln-node-icon" aria-hidden="true">
        <svg viewBox="0 0 24 24">
          <path v-if="registered" d="M4 5h16v14H4zM4 9h16M9 9v10M4 14h16" />
          <path v-else d="M4 5h16v14H4zM4 9h16M10 13h4" />
        </svg>
      </span>
      <span class="ln-node-titles">
        <strong class="ln-node-name" :title="node.name || node.table">{{ node.name || node.table }}</strong>
        <span class="ln-node-table mono-text" :title="tableLine()">{{ tableLine() }}</span>
      </span>
      <span v-if="!registered" class="ln-badge ln-badge-quiet">未登记</span>
      <span v-else-if="isCenter" class="ln-badge ln-badge-center">中心对象</span>
    </div>

    <div v-if="hasFields" class="ln-field-list">
      <div
        v-for="field in fields"
        :key="field.name"
        class="ln-field-row"
        :class="{ 'has-lineage': field.hasLineage, 'is-active': data.activeField === field.name }"
        role="button"
        tabindex="0"
        :aria-label="`字段 ${field.name}${field.primaryKey ? '（主键）' : ''}`"
        @click.stop="selectField(field)"
        @keydown="onKey($event, () => selectField(field))"
      >
        <Handle
          v-if="hasIn(field)"
          :id="portId(field)"
          type="target"
          :position="Position.Left"
          class="ln-handle ln-field-handle"
        />
        <span v-if="field.primaryKey" class="ln-pk" title="主键">PK</span>
        <span class="ln-field-name mono-text">{{ field.name }}</span>
        <span class="ln-field-type">{{ field.type || '—' }}</span>
        <span v-if="field.hasLineage" class="ln-field-dot" aria-hidden="true"></span>
        <Handle
          v-if="hasOut(field)"
          :id="portId(field)"
          type="source"
          :position="Position.Right"
          class="ln-handle ln-field-handle"
        />
      </div>
      <p v-if="!fields.length" class="ln-field-empty">该对象在当前范围没有可用字段</p>
    </div>

    <div v-if="!isFieldLevel" class="ln-node-foot">
      <span>{{ node.fields?.length ? `${node.fields.length} 个字段` : (node.sourceName || '表级') }}</span>
      <span v-if="tableSummary" class="ln-node-foot-task">{{ tableSummary }}</span>
    </div>
  </div>
</template>

<style scoped>
.ln-node {
  position: relative;
  width: 100%;
  /* 宽度以布局给定的内联 width 为准；不设 min-width，否则窄列会被反向撑开 */
  min-width: 0;
  max-width: 100%;
  box-sizing: border-box;
  border: 1px solid var(--lineage-node-border);
  border-radius: var(--radius-lg);
  background: var(--lineage-node-bg);
  box-shadow: var(--shadow-card);
  font-size: 12px;
  overflow: hidden;
}
.ln-node.is-center {
  border-color: var(--color-primary);
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--color-primary) 18%, transparent), var(--shadow-card);
}
.ln-node.is-selected {
  border-color: var(--color-primary-active);
}
.ln-node.is-dim {
  opacity: .42;
}
.ln-node.is-unregistered {
  border-style: dashed;
  border-color: var(--color-border-strong);
  background: var(--color-surface-subtle);
}
.ln-node-head {
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 8px 9px;
  border-bottom: 1px solid var(--color-border);
  cursor: pointer;
  background: linear-gradient(180deg, var(--color-surface-subtle), var(--lineage-node-bg));
}
.ln-node-head:focus-visible {
  outline: 2px solid var(--color-primary);
  outline-offset: -2px;
}
.ln-node-icon {
  flex: none;
  width: 20px;
  height: 20px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-sm);
  background: #fff;
  border: 1px solid var(--color-border);
}
.ln-node-icon svg {
  width: 14px;
  height: 14px;
  fill: none;
  stroke: var(--ui-text-secondary);
  stroke-width: 1.5;
  stroke-linecap: round;
  stroke-linejoin: round;
}
.ln-node-titles {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  line-height: 1.25;
}
.ln-node-name {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ui-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ln-node-table {
  font-size: 11px;
  color: var(--ui-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ln-badge {
  flex: none;
  font-size: 10.5px;
  line-height: 15px;
  padding: 0 4px;
  border-radius: var(--radius-sm);
  white-space: nowrap;
}
.ln-badge-center {
  color: var(--color-primary-active);
  background: var(--color-primary-soft);
  border: 1px solid color-mix(in srgb, var(--color-primary) 28%, transparent);
}
.ln-badge-quiet {
  color: var(--ui-text-muted);
  background: var(--color-surface-subtle);
  border: 1px solid var(--color-border-strong);
}
.ln-field-list {
  display: flex;
  flex-direction: column;
  padding: 2px 0;
}
.ln-field-row {
  position: relative;
  display: flex;
  align-items: center;
  gap: 5px;
  height: 22px;
  padding: 0 10px;
  cursor: pointer;
  color: var(--ui-text-body);
}
.ln-field-row:hover {
  background: var(--color-surface-subtle);
}
.ln-field-row:focus-visible {
  outline: 2px solid var(--color-primary);
  outline-offset: -2px;
}
.ln-field-row.is-active {
  background: var(--color-primary-soft);
}
.ln-field-row:not(.has-lineage) .ln-field-name {
  color: var(--ui-text-muted);
}
.ln-pk {
  flex: none;
  font-size: 9.5px;
  font-weight: 700;
  line-height: 13px;
  padding: 0 3px;
  border-radius: 3px;
  color: var(--color-accent);
  background: color-mix(in srgb, var(--color-accent) 12%, #fff);
}
.ln-field-name {
  flex: 1;
  min-width: 0;
  font-size: 11.5px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ln-field-type {
  flex: none;
  /* 类型是弱信息，压到上限并允许截断（VARCHAR/INTEGER 才是常态长度），把余量让给字段名 */
  max-width: 52px;
  font-size: 10.5px;
  color: var(--ui-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ln-field-dot {
  flex: none;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--color-primary);
  opacity: .55;
}
.ln-field-empty {
  margin: 6px 10px 8px;
  font-size: 11px;
  color: var(--ui-text-muted);
}
.ln-node-foot {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  padding: 5px 9px;
  border-top: 1px solid var(--color-border);
  font-size: 10.5px;
  color: var(--ui-text-muted);
  background: var(--color-surface-subtle);
}
.ln-node-foot-task {
  color: var(--ui-text-secondary);
}
.ln-handle {
  width: 7px;
  height: 7px;
  background: #fff;
  border: 1.5px solid var(--color-border-strong);
}
.ln-field-row.has-lineage .ln-field-handle {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
}
.ln-field-handle {
  top: 50%;
  transform: translateY(-50%);
}
</style>

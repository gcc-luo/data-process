<script setup>
import { computed } from 'vue'

const props = defineProps({
  items: { type: Array, default: () => [] },
  center: { type: [Number, null], default: null },
  keyword: { type: String, default: '' },
  loading: { type: Boolean, default: false }
})
const emit = defineEmits(['pick', 'search'])

/** 已接入血缘的排在前面——用户来这个页面是为了看有链路的东西。 */
const linked = computed(() => props.items.filter(item => item.linked))
const unlinked = computed(() => props.items.filter(item => !item.linked))
const total = computed(() => props.items.length)

function pick(item) {
  if (item.objectId != null) emit('pick', item.objectId)
}
function onInput(value) {
  emit('search', value)
}
function isCenter(item) {
  return props.center != null && item.objectId === props.center
}
function sourceLabel(item) {
  return item.sourceName || `数据源 ${item.sourceId}`
}
function tableLabel(item) {
  return [item.schema, item.table].filter(Boolean).join('.')
}
</script>

<template>
  <aside class="lineage-rail" aria-label="数据对象定位栏">
    <header class="rail-head">
      <div class="rail-title">
        <h3>数据对象</h3>
        <span class="rail-count">{{ total }}</span>
      </div>
      <el-input
        :model-value="keyword"
        placeholder="搜索对象名或表名"
        clearable
        size="small"
        @update:model-value="onInput"
      />
    </header>

    <div class="rail-body">
      <p v-if="loading && !total" class="rail-hint">正在读取数据对象…</p>
      <p v-else-if="!total" class="rail-hint">未找到匹配的数据对象</p>
      <template v-else>
        <section v-if="linked.length" class="rail-group">
          <h4 class="rail-group-title">已接入血缘 <span>{{ linked.length }}</span></h4>
          <ul class="rail-list">
            <li v-for="item in linked" :key="item.objectId">
              <button
                type="button"
                class="rail-row"
                :class="{ 'is-center': isCenter(item) }"
                :aria-current="isCenter(item) ? 'true' : undefined"
                @click="pick(item)"
              >
                <span class="rail-row-main">
                  <span class="rail-row-name">{{ item.name }}</span>
                  <span class="rail-row-table mono-text">{{ tableLabel(item) }}</span>
                </span>
                <span class="rail-row-meta">
                  <span class="rail-row-flow" :title="`上游 ${item.upstreamObjectCount} 个对象，下游 ${item.downstreamObjectCount} 个对象`">
                    <span class="flow-up">↑{{ item.upstreamObjectCount }}</span>
                    <span class="flow-down">↓{{ item.downstreamObjectCount }}</span>
                  </span>
                  <span class="rail-row-source">{{ sourceLabel(item) }}</span>
                </span>
              </button>
            </li>
          </ul>
        </section>

        <section v-if="unlinked.length" class="rail-group">
          <h4 class="rail-group-title">未接入血缘 <span>{{ unlinked.length }}</span></h4>
          <ul class="rail-list">
            <li v-for="item in unlinked" :key="item.objectId">
              <button
                type="button"
                class="rail-row is-quiet"
                :class="{ 'is-center': isCenter(item) }"
                @click="pick(item)"
              >
                <span class="rail-row-main">
                  <span class="rail-row-name">{{ item.name }}</span>
                  <span class="rail-row-table mono-text">{{ tableLabel(item) }}</span>
                </span>
                <span class="rail-row-meta">
                  <span class="rail-tag">未接入</span>
                  <span class="rail-row-source">{{ sourceLabel(item) }}</span>
                </span>
              </button>
            </li>
          </ul>
        </section>
      </template>
    </div>

    <footer class="rail-foot">
      血缘由已发布处理任务自动解析，本页只读。
    </footer>
  </aside>
</template>

<style scoped>
.lineage-rail {
  flex: none;
  width: 216px;
  display: flex;
  flex-direction: column;
  min-height: 0;
  height: 100%;
  border-right: 1px solid var(--color-border);
  background: var(--color-surface);
}
.rail-head {
  flex: none;
  padding: 12px 12px 10px;
  border-bottom: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.rail-title {
  display: flex;
  align-items: baseline;
  gap: 8px;
}
.rail-title h3 {
  margin: 0;
  font-size: var(--ui-body-size);
  font-weight: 600;
  color: var(--ui-text-primary);
}
.rail-count {
  font-size: 12px;
  color: var(--ui-text-muted);
  font-variant-numeric: tabular-nums;
}
.rail-body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 8px;
}
.rail-hint {
  margin: 12px 4px;
  font-size: 12px;
  color: var(--ui-text-muted);
}
.rail-group + .rail-group {
  margin-top: 12px;
}
.rail-group-title {
  margin: 4px 6px 6px;
  font-size: 11.5px;
  font-weight: 600;
  letter-spacing: .02em;
  color: var(--ui-text-muted);
  display: flex;
  justify-content: space-between;
}
.rail-list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.rail-row {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 8px 9px;
  margin-bottom: 2px;
  border: 1px solid transparent;
  border-radius: var(--radius-md);
  background: transparent;
  text-align: left;
  cursor: pointer;
  font: inherit;
  color: inherit;
}
.rail-row:hover {
  background: var(--color-surface-subtle);
}
.rail-row.is-center {
  background: var(--color-primary-soft);
  border-color: color-mix(in srgb, var(--color-primary) 32%, transparent);
}
.rail-row.is-quiet .rail-row-name {
  color: var(--ui-text-body);
}
.rail-row-main {
  display: flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
}
.rail-row-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--ui-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rail-row-table {
  font-size: 11.5px;
  color: var(--ui-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rail-row-meta {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.rail-row-flow {
  display: inline-flex;
  gap: 5px;
  font-size: 11.5px;
  font-variant-numeric: tabular-nums;
  flex: none;
}
.flow-up { color: var(--ui-text-secondary); }
.flow-down { color: var(--color-primary); }
.rail-row-source {
  font-size: 11.5px;
  color: var(--ui-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  margin-left: auto;
}
.rail-tag {
  flex: none;
  font-size: 11px;
  line-height: 16px;
  padding: 0 5px;
  border-radius: var(--radius-sm);
  color: var(--ui-text-muted);
  background: var(--color-surface-subtle);
  border: 1px solid var(--color-border);
}
.rail-foot {
  flex: none;
  padding: 8px 12px;
  border-top: 1px solid var(--color-border);
  font-size: 11.5px;
  color: var(--ui-text-muted);
  background: var(--color-surface-subtle);
}
@media (max-width: 1180px) {
  .lineage-rail { width: 196px; }
}
@media (max-width: 900px) {
  /* 窄屏改为上下布局：树有界高度并在自身内部滚动，不挤压画布 */
  .lineage-rail {
    width: 100%;
    height: auto;
    min-height: 0;
    max-height: 300px;
    border-right: 0;
    border-bottom: 1px solid var(--color-border);
  }
  .rail-list { overflow-y: auto; }
}
</style>

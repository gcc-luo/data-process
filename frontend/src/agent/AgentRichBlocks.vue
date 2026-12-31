<script setup>
import { computed, ref } from 'vue'
import { buildChartModel } from './agent-rich.js'

const props = defineProps({
  blocks: { type: Array, default: () => [] },
  streaming: { type: Boolean, default: false },
})

const emit = defineEmits(['choose'])

const chartModels = computed(() => {
  const models = {}
  props.blocks.forEach((block, index) => {
    if (block.type === 'chart') models[index] = buildChartModel(block)
  })
  return models
})

const sentKeys = ref([])

function isSent(key) {
  return sentKeys.value.includes(key)
}

function onChoose(item) {
  if (props.streaming) return
  if (!isSent(item.send)) sentKeys.value = [...sentKeys.value, item.send]
  emit('choose', item.send)
}

function statsStyle(items) {
  const count = items.length === 4 ? 2 : Math.max(1, Math.min(items.length, 3))
  return { gridTemplateColumns: `repeat(${count}, minmax(0, 1fr))` }
}

function alignStyle(column) {
  const align = column?.align || 'left'
  return { textAlign: align }
}
</script>

<template>
  <div class="rich-blocks">
    <template v-for="(block, index) in blocks" :key="index">
      <!-- 指标块：顶部细线 + 等宽大数字 -->
      <div v-if="block.type === 'stats'" class="stat-row" :style="statsStyle(block.items)">
        <div v-for="(item, itemIndex) in block.items" :key="itemIndex" class="stat">
          <div class="stat-label" :title="item.label">{{ item.label }}</div>
          <div class="stat-value">
            {{ item.value }}<small v-if="item.unit">{{ item.unit }}</small>
          </div>
          <div
            v-if="item.delta"
            class="stat-delta"
            :class="item.tone ? `is-${item.tone}` : ''"
            :title="item.delta"
          >{{ item.delta }}</div>
        </div>
      </div>

      <!-- 折线 / 柱状图块 -->
      <div v-else-if="block.type === 'chart' && chartModels[index]" class="rich-block">
        <div v-if="block.title || block.unit" class="block-head">
          <span class="block-title">{{ block.title }}</span>
          <span v-if="block.unit" class="block-unit">单位：{{ block.unit }}</span>
        </div>
        <svg
          class="chart-svg"
          :viewBox="`0 0 ${chartModels[index].width} ${chartModels[index].height}`"
          role="img"
          :aria-label="block.title || '数据图表'"
        >
          <g class="chart-grid">
            <line
              v-for="(tick, tickIndex) in chartModels[index].ticks"
              :key="tickIndex"
              :x1="chartModels[index].plot.left"
              :y1="tick.y"
              :x2="chartModels[index].plot.right"
              :y2="tick.y"
            />
          </g>
          <g class="chart-y-ticks" text-anchor="end">
            <text
              v-for="(tick, tickIndex) in chartModels[index].ticks"
              :key="tickIndex"
              :x="chartModels[index].plot.left - 7"
              :y="tick.y + 3.5"
            >{{ tick.label }}</text>
          </g>
          <g class="chart-x-ticks" text-anchor="middle">
            <text
              v-for="(item, labelIndex) in chartModels[index].xLabels"
              :key="labelIndex"
              :x="item.x"
              :y="chartModels[index].labelY"
            >{{ item.label }}</text>
          </g>

          <template v-if="chartModels[index].variant === 'line'">
            <polyline
              :points="chartModels[index].linePoints"
              class="chart-line"
            />
            <circle
              v-for="(point, pointIndex) in chartModels[index].points"
              :key="pointIndex"
              :cx="point.x"
              :cy="point.y"
              r="2.9"
              class="chart-point"
            />
            <g v-if="chartModels[index].showValues" class="chart-values" text-anchor="middle">
              <text
                v-for="(point, pointIndex) in chartModels[index].points"
                :key="pointIndex"
                :x="point.x"
                :y="point.y - 8"
              >{{ point.display }}</text>
            </g>
          </template>

          <template v-else>
            <rect
              v-for="(point, pointIndex) in chartModels[index].points"
              :key="pointIndex"
              :x="point.cx - chartModels[index].barWidth / 2"
              :y="point.y"
              :width="chartModels[index].barWidth"
              :height="point.height"
              rx="2"
              class="chart-bar"
            />
            <g v-if="chartModels[index].showValues" class="chart-values" text-anchor="middle">
              <text
                v-for="(point, pointIndex) in chartModels[index].points"
                :key="pointIndex"
                :x="point.cx"
                :y="point.y - 4"
              >{{ point.display }}</text>
            </g>
          </template>
        </svg>
      </div>

      <!-- 数据表格：与 Markdown 表格一致的完整网格边框 -->
      <div v-else-if="block.type === 'table'" class="rich-block">
        <div v-if="block.title || block.note" class="block-head">
          <span class="block-title">{{ block.title }}</span>
          <span v-if="block.note" class="block-unit">{{ block.note }}</span>
        </div>
        <div class="rich-table-wrap">
          <table class="rich-table">
            <thead>
              <tr>
                <th
                  v-for="(column, columnIndex) in block.columns"
                  :key="columnIndex"
                  :style="alignStyle(column)"
                >{{ column.label }}</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(row, rowIndex) in block.rows" :key="rowIndex">
                <td
                  v-for="(cell, cellIndex) in row"
                  :key="cellIndex"
                  :style="alignStyle(block.columns[cellIndex])"
                >
                  <span v-if="cell.tone" class="cell-dot" :class="`is-${cell.tone}`"></span>{{ cell.text }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <!-- 下一步选择：整行按钮，点击直接作为消息发送 -->
      <div v-else-if="block.type === 'choices'" class="choice-block">
        <div v-if="block.caption" class="choice-caption">{{ block.caption }}</div>
        <button
          v-for="(item, itemIndex) in block.items"
          :key="itemIndex"
          type="button"
          class="choice-btn"
          :class="{ sent: isSent(item.send) }"
          :disabled="streaming"
          @click="onChoose(item)"
        >
          <span>{{ item.label }}</span>
          <svg class="choice-arrow" viewBox="0 0 16 16" aria-hidden="true">
            <path d="m6 3.5 4.5 4.5L6 12.5" />
          </svg>
        </button>
      </div>
    </template>
  </div>
</template>

<style scoped>
.rich-blocks {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
}

/* ---------- 指标块 ---------- */
.stat-row {
  display: grid;
  gap: 12px;
  margin-top: 2px;
}

.stat {
  min-width: 0;
  padding-top: 9px;
  border-top: 1px solid #e7ecf3;
}

.stat-label {
  font-size: 11px;
  color: var(--ui-text-muted, #6b7787);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.stat-value {
  display: flex;
  align-items: baseline;
  gap: 3px;
  margin-top: 3px;
  font-size: 20px;
  line-height: 1.2;
  font-weight: 650;
  letter-spacing: -0.01em;
  color: var(--ui-text-primary, #1d2129);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.stat-value small {
  font-size: 11px;
  font-weight: 400;
  letter-spacing: 0;
  color: var(--ui-text-muted, #6b7787);
}

.stat-delta {
  margin-top: 3px;
  font-size: 10.5px;
  color: var(--ui-text-muted, #6b7787);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.stat-delta.is-up {
  color: var(--color-success, #059669);
}

.stat-delta.is-down {
  color: var(--color-danger, #dc2626);
}

.stat-delta.is-warn {
  color: var(--color-warning, #d97706);
}

/* ---------- 图表块 ---------- */
.rich-block {
  min-width: 0;
  margin-top: 2px;
}

.block-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 4px;
}

.block-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--ui-text-primary, #1d2129);
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.block-unit {
  flex: none;
  font-size: 10.5px;
  color: var(--ui-text-placeholder, #98a3b3);
  white-space: nowrap;
}

.chart-svg {
  display: block;
  width: 100%;
  height: auto;
  overflow: visible;
}

.chart-grid line {
  stroke: #eef1f5;
  stroke-width: 1;
}

.chart-svg text {
  font-family: inherit;
  font-size: 10px;
  fill: #98a3b3;
}

.chart-values text {
  fill: #526071;
  font-weight: 500;
}

.chart-line {
  fill: none;
  stroke: var(--color-primary, #1677ff);
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.chart-point {
  fill: var(--color-primary, #1677ff);
  stroke: #ffffff;
  stroke-width: 1.4;
}

.chart-bar {
  fill: var(--color-primary, #1677ff);
}

/* ---------- 数据表格：与 Markdown 表格一致的完整网格边框 ---------- */
.rich-table-wrap {
  width: 100%;
  max-width: 100%;
  overflow-x: auto;
  border: 1px solid #dbe3ee;
  border-radius: 10px;
  background: #ffffff;
  scrollbar-width: thin;
}

.rich-table-wrap::-webkit-scrollbar {
  height: 5px;
}

.rich-table-wrap::-webkit-scrollbar-thumb {
  background: #e2e8f0;
  border-radius: 999px;
}

.rich-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
  line-height: 1.45;
}

.rich-table th,
.rich-table td {
  padding: 8px 11px;
  border-right: 1px solid #e4eaf2;
  border-bottom: 1px solid #e4eaf2;
}

.rich-table th {
  border-bottom-color: #d7e0ec;
  background: #f4f7fb;
  font-size: 11.5px;
  font-weight: 600;
  color: #5b6b80;
  text-align: left;
  white-space: nowrap;
}

.rich-table td {
  color: var(--ui-text-body, #4e5969);
  vertical-align: middle;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.rich-table th:last-child,
.rich-table td:last-child {
  border-right: 0;
}

.rich-table tbody tr:last-child td {
  border-bottom: 0;
}

.rich-table tbody tr:hover td {
  background: #f8fbff;
}

.cell-dot {
  display: inline-block;
  width: 5px;
  height: 5px;
  margin-right: 6px;
  border-radius: 50%;
  vertical-align: 1px;
  background: var(--ui-text-placeholder, #98a3b3);
}

.cell-dot.is-danger {
  background: var(--color-danger, #dc2626);
}

.cell-dot.is-warn {
  background: var(--color-warning, #d97706);
}

.cell-dot.is-success {
  background: var(--color-success, #059669);
}

/* ---------- 下一步选择 ---------- */
.choice-block {
  display: flex;
  flex-direction: column;
  gap: 7px;
  margin-top: 3px;
}

.choice-caption {
  margin-bottom: 1px;
  font-size: 11px;
  color: var(--ui-text-muted, #6b7787);
}

.choice-btn {
  width: 100%;
  min-height: 36px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 11px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #ffffff;
  color: var(--ui-text-primary, #1d2129);
  font-family: inherit;
  font-size: 12.5px;
  line-height: 1.4;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease, color 0.15s ease;
}

.choice-btn:hover:not(:disabled) {
  border-color: var(--color-primary, #1677ff);
  background: #f7faff;
  color: var(--color-primary, #1677ff);
}

.choice-btn:active:not(:disabled) {
  background: #eff6ff;
}

.choice-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.choice-btn.sent {
  border-color: var(--color-primary, #1677ff);
  background: #f2f7ff;
  color: var(--color-primary, #1677ff);
}

.choice-arrow {
  width: 13px;
  height: 13px;
  flex: none;
  fill: none;
  stroke: #a4aebd;
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
  transition: transform 0.15s ease, stroke 0.15s ease;
}

.choice-btn:hover:not(:disabled) .choice-arrow {
  stroke: var(--color-primary, #1677ff);
  transform: translateX(2px);
}

.choice-btn.sent .choice-arrow {
  stroke: var(--color-primary, #1677ff);
  transform: none;
}
</style>

<script setup>
import { computed, reactive, ref } from 'vue'
import { ElMessageBox } from 'element-plus'

const props = defineProps({
  union: { type: Object, default: null },
  fields: { type: Array, default: () => [] },
  sources: { type: Array, default: () => [] },
  readonly: { type: Boolean, default: false },
  activeParentKey: { type: String, default: '' },
})

const emit = defineEmits(['remove-node', 'edit-sql', 'update-join', 'select-parent'])

const joinDialogOpen = ref(false)
const joinError = ref('')
const joinForm = reactive({
  nodeKey: '',
  parentKey: '',
  parentLabel: '',
  childLabel: '',
  joinType: 'LEFT',
  joinFields: [{ leftField: '', rightField: '' }],
})

const sourceNameMap = computed(() => {
  const map = new Map()
  for (const src of props.sources || []) {
    if (src && src.id != null) {
      map.set(String(src.id), src.name || `数据源 #${src.id}`)
    }
  }
  return map
})

const flattenedEntries = computed(() => {
  if (!props.union) return []
  const list = []
  const visit = (node, parent, depth) => {
    if (!node) return
    list.push({ node, parent, depth })
    if (Array.isArray(node.children)) {
      for (const child of node.children) {
        visit(child, node, depth + 1)
      }
    }
  }
  visit(props.union, null, 0)
  return list
})

function sourceNameOf(sourceId) {
  if (sourceId == null || sourceId === '') return '未指定数据源'
  return sourceNameMap.value.get(String(sourceId)) || `数据源 #${sourceId}`
}

function isSqlNode(node) {
  return String(node?.tableType || '').toUpperCase() === 'SQL'
}

function nodeTitle(node) {
  if (!node) return ''
  if (isSqlNode(node)) {
    return `SQL (${node.alias || node.nodeKey || '未命名'})`
  }
  return node.tableName || node.alias || node.nodeKey || '未命名表'
}

function joinLabel(node) {
  const type = String(node?.joinType || 'LEFT').toUpperCase()
  const count = Array.isArray(node?.joinFields) ? node.joinFields.length : 0
  return `${type} (${count})`
}

function columnOptionsForNode(nodeKey) {
  if (!nodeKey) return []
  const seen = new Set()
  const options = []
  for (const field of props.fields || []) {
    if (!field || field.isCalculated || field.tableNodeKey !== nodeKey) continue
    const origin = String(field.originName || '').trim()
    if (!origin || seen.has(origin)) continue
    seen.add(origin)
    const display = String(field.displayName || '').trim()
    const label = display && display !== origin ? `${display} (${origin})` : origin
    options.push({ label, value: origin })
  }
  return options
}

const leftColumnOptions = computed(() => columnOptionsForNode(joinForm.parentKey))
const rightColumnOptions = computed(() => columnOptionsForNode(joinForm.nodeKey))

function openJoinDialog(entry) {
  if (props.readonly || !entry?.parent) return
  joinError.value = ''
  joinForm.nodeKey = entry.node.nodeKey
  joinForm.parentKey = entry.parent.nodeKey
  joinForm.parentLabel = nodeTitle(entry.parent)
  joinForm.childLabel = nodeTitle(entry.node)
  joinForm.joinType = String(entry.node.joinType || 'LEFT').toUpperCase()
  const existingPairs = Array.isArray(entry.node.joinFields) ? entry.node.joinFields : []
  joinForm.joinFields = existingPairs.length
    ? existingPairs.map(pair => ({
        leftField: pair?.leftField || '',
        rightField: pair?.rightField || '',
      }))
    : [{ leftField: '', rightField: '' }]
  joinDialogOpen.value = true
}

function addJoinPair() {
  joinForm.joinFields.push({ leftField: '', rightField: '' })
}

function removeJoinPair(index) {
  if (joinForm.joinFields.length <= 1) return
  joinForm.joinFields.splice(index, 1)
}

function confirmJoin() {
  const cleaned = joinForm.joinFields
    .map(pair => ({
      leftField: String(pair.leftField || '').trim(),
      rightField: String(pair.rightField || '').trim(),
    }))
    .filter(pair => pair.leftField || pair.rightField)

  if (!cleaned.length || cleaned.some(pair => !pair.leftField || !pair.rightField)) {
    joinError.value = '请至少配置一组完整的左右关联字段'
    return
  }

  emit('update-join', {
    nodeKey: joinForm.nodeKey,
    joinType: joinForm.joinType,
    joinFields: cleaned,
  })
  joinDialogOpen.value = false
}

async function handleRemoveNode(entry) {
  if (props.readonly || !entry?.node) return
  const hasChildren = Array.isArray(entry.node.children) && entry.node.children.length > 0
  const label = nodeTitle(entry.node)
  const impact = hasChildren
    ? `确定移除数据节点「${label}」？该操作将同时移除其下级关联子节点及对应字段。`
    : `确定移除数据节点「${label}」？`

  try {
    await ElMessageBox.confirm(impact, '移除数据节点', {
      type: 'warning',
      confirmButtonText: '确定',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  emit('remove-node', entry.node.nodeKey)
}
</script>

<template>
  <div class="bi-join-canvas">
    <div v-if="!flattenedEntries.length" class="canvas-empty">
      请先从左侧选择数据表或添加自定义 SQL 节点
    </div>

    <div v-else class="node-tree">
      <div
        v-for="entry in flattenedEntries"
        :key="entry.node.nodeKey"
        class="node-row-wrap"
        :style="{ paddingLeft: `${entry.depth * 26}px` }"
      >
        <div
          class="node-card"
          :class="{
            'is-active-parent': activeParentKey && activeParentKey === entry.node.nodeKey,
            'is-child': entry.depth > 0,
          }"
        >
          <div class="node-main">
            <span v-if="entry.depth > 0" class="branch-connector" aria-hidden="true">└</span>
            <el-button
              v-if="entry.depth > 0"
              size="small"
              class="join-badge"
              :disabled="readonly"
              @click="openJoinDialog(entry)"
            >
              {{ joinLabel(entry.node) }}
            </el-button>

            <el-tag size="small" effect="plain" class="source-badge">
              {{ sourceNameOf(entry.node.sourceId) }}
            </el-tag>

            <span class="node-title" :title="nodeTitle(entry.node)">
              {{ nodeTitle(entry.node) }}
            </span>

            <el-tag v-if="entry.depth === 0" size="small" type="info" effect="light">
              主表
            </el-tag>
          </div>

          <div v-if="!readonly" class="node-actions">
            <el-button
              link
              type="primary"
              size="small"
              @click="emit('select-parent', entry.node.nodeKey)"
            >
              + 关联子表
            </el-button>
            <el-button
              v-if="isSqlNode(entry.node)"
              link
              type="primary"
              size="small"
              @click="emit('edit-sql', entry.node)"
            >
              编辑SQL
            </el-button>
            <el-button
              link
              type="danger"
              size="small"
              @click="handleRemoveNode(entry)"
            >
              移除
            </el-button>
          </div>
        </div>
      </div>
    </div>

    <el-dialog
      v-model="joinDialogOpen"
      title="配置表关联关系"
      width="min(640px, 95vw)"
      append-to-body
    >
      <el-alert
        v-if="joinError"
        :title="joinError"
        type="error"
        show-icon
        :closable="false"
        class="join-alert"
      />

      <div class="join-summary">
        <span>左表（父节点）：<strong>{{ joinForm.parentLabel }}</strong></span>
        <span>右表（子节点）：<strong>{{ joinForm.childLabel }}</strong></span>
      </div>

      <el-form label-position="top">
        <el-form-item label="关联方式" required>
          <el-radio-group v-model="joinForm.joinType">
            <el-radio-button value="LEFT">LEFT JOIN</el-radio-button>
            <el-radio-button value="INNER">INNER JOIN</el-radio-button>
            <el-radio-button value="RIGHT">RIGHT JOIN</el-radio-button>
          </el-radio-group>
        </el-form-item>

        <el-form-item label="关联字段" required>
          <div class="join-pairs">
            <div v-for="(pair, idx) in joinForm.joinFields" :key="idx" class="join-pair-row">
              <el-select
                v-model="pair.leftField"
                filterable
                allow-create
                default-first-option
                placeholder="选择左表字段"
                class="pair-select"
              >
                <el-option
                  v-for="opt in leftColumnOptions"
                  :key="opt.value"
                  :label="opt.label"
                  :value="opt.value"
                />
              </el-select>
              <span class="pair-eq">=</span>
              <el-select
                v-model="pair.rightField"
                filterable
                allow-create
                default-first-option
                placeholder="选择右表字段"
                class="pair-select"
              >
                <el-option
                  v-for="opt in rightColumnOptions"
                  :key="opt.value"
                  :label="opt.label"
                  :value="opt.value"
                />
              </el-select>
              <el-button
                link
                type="danger"
                :disabled="joinForm.joinFields.length <= 1"
                @click="removeJoinPair(idx)"
              >
                删除
              </el-button>
            </div>
            <div>
              <el-button size="small" @click="addJoinPair">+ 添加关联字段</el-button>
            </div>
          </div>
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="joinDialogOpen = false">取消</el-button>
        <el-button type="primary" @click="confirmJoin">确定</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.bi-join-canvas {
  min-height: 120px;
}

.canvas-empty {
  padding: 28px 16px;
  text-align: center;
  color: var(--el-text-color-secondary);
  border: 1px dashed var(--el-border-color);
  border-radius: 6px;
  background: #fafcff;
}

.node-tree {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.node-row-wrap {
  min-width: 0;
}

.node-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 10px 12px;
  border: 1px solid #e1e8f0;
  border-radius: 6px;
  background: #fff;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}

.node-card.is-active-parent {
  border-color: var(--el-color-primary);
  background: #f3f8ff;
}

.node-main {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 1;
  flex-wrap: wrap;
}

.branch-connector {
  color: #94a3b8;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

.join-badge {
  font-weight: 600;
  color: var(--el-color-primary);
  border-color: #c6e2ff;
  background: #ecf5ff;
}

.source-badge {
  flex-shrink: 0;
}

.node-title {
  font-weight: 600;
  color: var(--el-text-color-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.node-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.join-alert {
  margin-bottom: 12px;
}

.join-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin-bottom: 14px;
  padding: 10px 12px;
  border-radius: 6px;
  background: #f8fafc;
  color: var(--el-text-color-regular);
  font-size: 13px;
}

.join-pairs {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}

.join-pair-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.pair-select {
  flex: 1;
  min-width: 0;
}

.pair-eq {
  color: var(--el-text-color-secondary);
  font-weight: 600;
}

@media (max-width: 640px) {
  .join-pair-row {
    flex-wrap: wrap;
  }
}
</style>

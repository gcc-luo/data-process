<script setup>
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { BUILTIN_TEMPLATES, parseTemplateJson } from './bi-template.js'

const props = defineProps({
  modelValue: Boolean,
  kind: { type: String, required: true },
})
const emit = defineEmits(['update:modelValue', 'apply'])

const templates = computed(() => BUILTIN_TEMPLATES.filter(t => t.kind === props.kind))
const selected = ref(null)

function close() {
  emit('update:modelValue', false)
}

function choose(tpl) {
  selected.value = tpl
}

function confirmPreset() {
  if (!selected.value) return ElMessage.warning('请先选择一个内置模板')
  emit('apply', selected.value)
  close()
}

function onImportFile(file) {
  const raw = file?.raw
  if (!raw) return
  if (raw.size > 5 * 1024 * 1024) return ElMessage.warning('模板文件不能超过 5 MB')
  const reader = new FileReader()
  reader.onload = () => {
    try {
      const parsed = parseTemplateJson(String(reader.result || ''), props.kind)
      emit('apply', parsed)
      close()
    } catch (error) {
      ElMessage.error(error?.message || '模板文件无效')
    }
  }
  reader.readAsText(raw, 'utf-8')
}
</script>

<template>
  <el-dialog :model-value="modelValue" :title="kind === 'screen' ? '从大屏模板新增' : '从仪表板模板新增'"
    width="760px" @close="close">
    <div class="tpl-bar">
      <span>选择内置模板，或导入本地 `.json` 模板文件：</span>
      <el-upload :show-file-list="false" accept=".json,application/json" :auto-upload="false" :on-change="onImportFile">
        <el-button size="small" plain>导入本地模板 JSON</el-button>
      </el-upload>
    </div>
    <div class="tpl-grid">
      <button v-for="tpl in templates" :key="tpl.id" type="button" class="tpl-card"
        :class="{ active: selected?.id === tpl.id }" @click="choose(tpl)">
        <div class="tpl-preview" :style="{ background: tpl.previewBg }">
          <span v-for="c in tpl.previewPalette" :key="c" class="tpl-dot" :style="{ background: c }" />
        </div>
        <div class="tpl-meta">
          <div class="tpl-name">{{ tpl.name }}</div>
          <div class="tpl-desc">{{ tpl.description }}</div>
        </div>
      </button>
    </div>
    <template #footer>
      <el-button @click="close">取消</el-button>
      <el-button type="primary" :disabled="!selected" @click="confirmPreset">使用所选模板</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.tpl-bar { display: flex; align-items: center; justify-content: space-between; margin-bottom: 12px; font-size: 13px; color: var(--el-text-color-regular); }
.tpl-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 12px; max-height: 440px; overflow-y: auto; padding: 2px; }
.tpl-card {
  display: flex; gap: 12px; align-items: center; padding: 10px;
  border: 1px solid var(--el-border-color); border-radius: 6px; background: #fff;
  cursor: pointer; text-align: left; transition: all .15s;
}
.tpl-card:hover { border-color: #93c5fd; background: #fafcff; }
.tpl-card.active { border-color: var(--el-color-primary); background: var(--el-color-primary-light-9); box-shadow: 0 0 0 2px rgba(64, 158, 255, .15); }
.tpl-preview {
  width: 72px; height: 50px; flex: none; border-radius: 4px; border: 1px solid rgba(15, 23, 42, .12);
  display: flex; align-items: flex-end; justify-content: center; gap: 4px; padding-bottom: 6px;
}
.tpl-dot { width: 8px; height: 8px; border-radius: 50%; }
.tpl-meta { flex: 1; min-width: 0; }
.tpl-name { font-size: 13px; font-weight: 600; color: var(--el-text-color-primary); margin-bottom: 4px; }
.tpl-desc { font-size: 12px; color: var(--el-text-color-secondary); line-height: 1.4; }
</style>

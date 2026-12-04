<script setup>
import { BI_THEME_LIST } from './bi-theme.js'

defineProps({
  modelValue: { type: String, default: '' },
  compact: { type: Boolean, default: false },
})
const emit = defineEmits(['update:modelValue', 'change'])

function pick(id) {
  emit('update:modelValue', id)
  emit('change', id)
}
</script>

<template>
  <div class="theme-grid" :class="{ compact }" role="listbox" aria-label="主题">
    <button v-for="th in BI_THEME_LIST" :key="th.id" type="button" class="theme-card" :class="{ active: modelValue === th.id, slim: compact }"
      role="option" :aria-selected="modelValue === th.id" :aria-label="`主题 ${th.label}`" @click="pick(th.id)">
      <span v-if="compact" class="slim-swatch" :style="{ background: th.canvasBackground }">
        <i class="slim-dot" :style="{ background: th.accent }" />
      </span>
      <span v-else class="theme-swatch" :style="{ background: th.canvasBackground }">
        <i class="sw-panel" :style="{ background: th.panelBackground, borderColor: th.panelBorderColor }" />
        <i v-for="(c, i) in th.palette.slice(0, 4)" :key="c" class="sw-dot" :style="{ background: c, left: `${8 + i * 16}px` }" />
      </span>
      <span class="theme-name">{{ th.label }}</span>
    </button>
  </div>
</template>

<style scoped>
.theme-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 10px; }
.theme-grid.compact { gap: 6px; }
.theme-card { display: flex; flex-direction: column; gap: 4px; padding: 6px; border: 1px solid #e4e7ed; border-radius: 4px; background: #fff; cursor: pointer; text-align: left; }
.theme-card.slim { flex-direction: row; align-items: center; gap: 7px; height: 36px; padding: 0 8px; }
.theme-card.active { border-color: var(--el-color-primary, #409eff); background: var(--el-color-primary-light-9, #ecf5ff); }
.theme-card.slim.active .theme-name { color: var(--el-color-primary, #409eff); font-weight: 600; }
.theme-swatch { position: relative; height: 54px; border-radius: 4px; overflow: hidden; display: block; }
.sw-panel { position: absolute; left: 6px; top: 6px; right: 6px; height: 24px; border: 1px solid; border-radius: 3px; }
.sw-dot { position: absolute; bottom: 6px; width: 10px; height: 10px; border-radius: 50%; }
.slim-swatch { position: relative; width: 18px; height: 18px; border-radius: 3px; border: 1px solid rgba(15, 23, 42, .16); flex: none; overflow: hidden; }
.slim-dot { position: absolute; right: 2px; bottom: 2px; width: 6px; height: 6px; border-radius: 50%; }
.theme-name { font-size: 12px; color: var(--el-text-color-primary, #303133); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
</style>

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
.theme-grid.compact { gap: 8px; }
.theme-card { display: flex; flex-direction: column; gap: 4px; padding: 6px; border: 1px solid #e4e7ed; border-radius: 6px; background: #fff; cursor: pointer; text-align: left; transition: all .15s ease; }
.theme-card.slim { flex-direction: row; align-items: center; gap: 8px; height: 36px; padding: 0 10px; border-radius: 8px; border: 1px solid #e6ecf4; background: #f8fafc; }
.theme-card.slim:hover { border-color: #bfdbfe; background: #f0f7ff; }
.theme-card.active { border: 1.5px solid #3b82f6; background: #eff6ff; box-shadow: 0 1px 4px rgba(59, 130, 246, .14); }
.theme-card.slim.active .theme-name { color: #1d4ed8; font-weight: 600; }
.theme-swatch { position: relative; height: 54px; border-radius: 4px; overflow: hidden; display: block; }
.sw-panel { position: absolute; left: 6px; top: 6px; right: 6px; height: 24px; border: 1px solid; border-radius: 3px; }
.sw-dot { position: absolute; bottom: 6px; width: 10px; height: 10px; border-radius: 50%; }
.slim-swatch { position: relative; width: 18px; height: 18px; border-radius: 4px; border: 1px solid rgba(15, 23, 42, .14); flex: none; display: grid; place-items: center; overflow: hidden; }
.slim-dot { width: 6px; height: 6px; border-radius: 50%; box-shadow: 0 0 0 1px rgba(255, 255, 255, .4); }
.theme-name { font-size: 12px; color: #334155; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
</style>

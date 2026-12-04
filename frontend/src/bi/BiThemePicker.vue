<script setup>
import { BI_THEME_LIST } from './bi-theme.js'

defineProps({ modelValue: { type: String, default: '' } })
const emit = defineEmits(['update:modelValue', 'change'])

function pick(id) {
  emit('update:modelValue', id)
  emit('change', id)
}
</script>

<template>
  <div class="theme-grid" role="listbox" aria-label="主题">
    <button v-for="th in BI_THEME_LIST" :key="th.id" type="button" class="theme-card" :class="{ active: modelValue === th.id }"
      role="option" :aria-selected="modelValue === th.id" :aria-label="`主题 ${th.label}`" @click="pick(th.id)">
      <span class="theme-swatch" :style="{ background: th.canvasBackground }">
        <i class="sw-panel" :style="{ background: th.panelBackground, borderColor: th.panelBorderColor }" />
        <i v-for="(c, i) in th.palette.slice(0, 4)" :key="c" class="sw-dot" :style="{ background: c, left: `${8 + i * 16}px` }" />
      </span>
      <span class="theme-name">{{ th.label }}</span>
    </button>
  </div>
</template>

<style scoped>
.theme-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 10px; }
.theme-card { display: flex; flex-direction: column; gap: 4px; padding: 6px; border: 1px solid #e5e7eb; border-radius: 6px; background: #fff; cursor: pointer; text-align: left; }
.theme-card.active { border-color: #3b82f6; box-shadow: 0 0 0 2px rgba(59, 130, 246, .25); }
.theme-swatch { position: relative; height: 54px; border-radius: 4px; overflow: hidden; display: block; }
.sw-panel { position: absolute; left: 6px; top: 6px; right: 6px; height: 24px; border: 1px solid; border-radius: 3px; }
.sw-dot { position: absolute; bottom: 6px; width: 10px; height: 10px; border-radius: 50%; }
.theme-name { font-size: 12px; color: #1f2937; }
</style>

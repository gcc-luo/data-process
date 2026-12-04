<script>
export const FRAMES = Object.freeze([
  { id: 'none', label: '无外框' },
  { id: 'plain', label: '细线框' },
  { id: 'corner', label: '四角折线' },
  { id: 'glow', label: '发光描边' },
  { id: 'titlebar', label: '渐变标题栏' },
  { id: 'glass', label: '毛玻璃' },
  { id: 'dash', label: '虚线框' },
  { id: 'double', label: '双线框' },
  { id: 'notch', label: '切角框' },
])
</script>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  frameId: { type: String, default: 'plain' },
  title: { type: String, default: '' },
  showTitle: { type: Boolean, default: false },
  opacity: { type: Number, default: null },
})

const kind = computed(() => (FRAMES.some(f => f.id === props.frameId) ? props.frameId : 'plain'))
const panelOpacity = computed(() => (Number.isFinite(props.opacity) ? Math.min(1, Math.max(0.1, props.opacity)) : null))
</script>

<template>
  <div class="bi-frame" :class="`frame-${kind}`" :style="panelOpacity !== null ? { '--bi-frame-alpha': panelOpacity } : null">
    <i v-if="kind === 'corner'" class="corner tl" /><i v-if="kind === 'corner'" class="corner tr" />
    <i v-if="kind === 'corner'" class="corner bl" /><i v-if="kind === 'corner'" class="corner br" />
    <div v-if="kind === 'titlebar' && showTitle && title" class="frame-titlebar">{{ title }}</div>
    <div class="frame-body"><slot /></div>
  </div>
</template>

<style scoped>
.bi-frame {
  --bi-frame-alpha: 1;
  position: relative; width: 100%; height: 100%; box-sizing: border-box; overflow: hidden;
  display: flex; flex-direction: column;
  color: var(--bi-text, #1f2937);
  border-radius: var(--bi-panel-radius, 6px);
  background: color-mix(in srgb, var(--bi-panel-bg, #fff) calc(var(--bi-frame-alpha) * var(--bi-panel-opacity, 1) * 100%), transparent);
  border: var(--bi-panel-border-width, 1px) solid var(--bi-panel-border, #e3e8ef);
  box-shadow: var(--bi-panel-shadow, none);
}
.frame-body { position: relative; flex: 1; min-height: 0; z-index: 1; }

.frame-none { background: transparent; border-color: transparent; box-shadow: none; }
.frame-glow {
  border-color: var(--bi-accent, #3b82f6);
  box-shadow: 0 0 10px color-mix(in srgb, var(--bi-accent, #3b82f6) 55%, transparent), inset 0 0 14px color-mix(in srgb, var(--bi-accent, #3b82f6) 18%, transparent);
}
.frame-glass {
  background: color-mix(in srgb, var(--bi-panel-bg, #fff) 55%, transparent);
  backdrop-filter: blur(10px);
  border-color: color-mix(in srgb, var(--bi-accent, #3b82f6) 35%, transparent);
}
.frame-dash { border-style: dashed; border-color: var(--bi-accent, #3b82f6); }
.frame-double {
  border-color: var(--bi-accent, #3b82f6);
  box-shadow: inset 0 0 0 3px var(--bi-panel-bg, #fff), inset 0 0 0 4px color-mix(in srgb, var(--bi-accent, #3b82f6) 60%, transparent);
}
.frame-notch {
  border-radius: 0; border-color: var(--bi-accent, #3b82f6);
  clip-path: polygon(14px 0, 100% 0, 100% calc(100% - 14px), calc(100% - 14px) 100%, 0 100%, 0 14px);
}
.frame-titlebar { flex: none; padding: 6px 12px; font-size: 13px; font-weight: 600; letter-spacing: .5px;
  color: var(--bi-title, inherit);
  background: linear-gradient(90deg, color-mix(in srgb, var(--bi-accent, #3b82f6) 35%, transparent), transparent);
  border-bottom: 1px solid color-mix(in srgb, var(--bi-accent, #3b82f6) 40%, transparent); }
.frame-corner { border-color: color-mix(in srgb, var(--bi-accent, #3b82f6) 25%, transparent); }
.corner { position: absolute; width: 14px; height: 14px; z-index: 2; border: 0 solid var(--bi-accent, #3b82f6); pointer-events: none; }
.corner.tl { left: -1px; top: -1px; border-left-width: 2px; border-top-width: 2px; }
.corner.tr { right: -1px; top: -1px; border-right-width: 2px; border-top-width: 2px; }
.corner.bl { left: -1px; bottom: -1px; border-left-width: 2px; border-bottom-width: 2px; }
.corner.br { right: -1px; bottom: -1px; border-right-width: 2px; border-bottom-width: 2px; }
</style>

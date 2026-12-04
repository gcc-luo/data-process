<script setup>
import { computed, onBeforeUnmount, ref, useId, watch } from 'vue'
import { buildDecorationQueryConfig, buildTextStyle, formatDecorationNumericValue } from './bi-decoration-model.js'

const props = defineProps({
  item: { type: Object, required: true },
  theme: { type: Object, default: null },
  queryData: { type: Function, default: null },
  extraFilters: { type: Array, default: () => [] },
  refreshKey: { type: Number, default: 0 },
})

const uid = useId().replace(/[^a-zA-Z0-9_-]/g, '')
const type = computed(() => props.item?.type || 'header')
const variant = computed(() => props.item?.variant || '')
const accent = computed(() => props.item?.accent || props.theme?.accent || 'var(--bi-accent, #3ea8ff)')
const glowStrength = computed(() => {
  const g = Number(props.item?.glow)
  return Number.isFinite(g) ? Math.max(0, Math.min(1.5, g)) : 0.8
})
const strokeW = computed(() => {
  const s = Number(props.item?.strokeWidth)
  return Number.isFinite(s) ? Math.max(1, Math.min(8, s)) : 2
})
const animate = computed(() => props.item?.animate !== false)
const animDuration = computed(() => {
  const s = Number(props.item?.animSpeed)
  return Number.isFinite(s) && s >= 1 ? `${s}s` : '12s'
})

const rootStyle = computed(() => ({
  '--dec-accent': accent.value,
  '--dec-glow': `${Math.round(glowStrength.value * 12)}px`,
  '--dec-stroke': `${strokeW.value}px`,
  '--dec-speed': animDuration.value,
}))

const titleStyle = computed(() => buildTextStyle(props.item))
const valueStyle = computed(() => ({
  fontSize: `${Number(props.item?.valueSize) || 32}px`,
  fontWeight: Number(props.item?.fontWeight) || 700,
  fontFamily: props.item?.fontFamily || '"DIN Alternate", "Roboto Mono", ui-monospace, monospace',
  color: props.item?.color || '#ffffff',
  textShadow: glowStrength.value > 0
    ? `0 0 ${Math.round(glowStrength.value * 14)}px ${accent.value}`
    : 'none',
}))

// Dynamic dataset value + Count-up animation for kpi-badge & ring numeric values
const animatedValue = ref('')
const boundValue = ref(null)
let rafId = null
let querySeq = 0

async function loadDynamicValue() {
  const it = props.item
  if (!it || !['kpi-badge', 'ring'].includes(type.value) || it.dataMode !== 'dataset' || !props.queryData) {
    boundValue.value = null
    return
  }
  const queryConfig = buildDecorationQueryConfig(it)
  if (!queryConfig) {
    boundValue.value = null
    return
  }
  const seq = ++querySeq
  try {
    const res = await props.queryData({
      datasetId: it.datasetId,
      queryConfig,
      extraFilters: Array.isArray(props.extraFilters) ? props.extraFilters : [],
      drillPath: [],
    })
    if (seq !== querySeq) return
    const firstRow = Array.isArray(res?.rows) ? res.rows[0] : null
    const firstKey = res?.columns?.[0]?.key
    const rawVal = firstRow ? (firstKey ? firstRow[firstKey] : Object.values(firstRow)[0]) : null
    boundValue.value = formatDecorationNumericValue(rawVal, it)
  } catch {
    if (seq === querySeq) boundValue.value = '--'
  }
}

watch(
  () => [
    props.item?.type,
    props.item?.dataMode,
    props.item?.datasetId,
    props.item?.metricField,
    props.item?.aggregation,
    props.item?.decimals,
    props.item?.thousandsSep,
    props.extraFilters,
    props.refreshKey,
    props.queryData,
  ],
  () => {
    loadDynamicValue()
  },
  { immediate: true, deep: true },
)

const displayRawValue = computed(() => {
  if (props.item?.dataMode === 'dataset' && ['kpi-badge', 'ring'].includes(type.value)) {
    return boundValue.value ?? props.item?.value ?? '0'
  }
  return props.item?.value
})

function formatLikeTemplate(template, currentNum, decimals) {
  const hasComma = template.includes(',')
  if (hasComma) {
    return currentNum.toLocaleString('en-US', {
      minimumFractionDigits: decimals,
      maximumFractionDigits: decimals,
    })
  }
  return currentNum.toFixed(decimals)
}

function startCountUp(raw) {
  if (rafId != null) {
    cancelAnimationFrame(rafId)
    rafId = null
  }
  const str = raw == null ? '' : String(raw)
  const clean = str.replace(/,/g, '').trim()
  const num = Number(clean)
  const reduceMotion = typeof window !== 'undefined' && window.matchMedia?.('(prefers-reduced-motion: reduce)').matches
  if (!animate.value || reduceMotion || !clean || !Number.isFinite(num) || !['kpi-badge', 'ring'].includes(type.value)) {
    animatedValue.value = str
    return
  }
  const dotIdx = clean.indexOf('.')
  const decimals = dotIdx >= 0 ? Math.min(4, clean.length - dotIdx - 1) : 0
  const start = performance.now()
  const duration = 700
  const tick = now => {
    const t = Math.min(1, (now - start) / duration)
    const eased = 1 - Math.pow(1 - t, 3)
    animatedValue.value = formatLikeTemplate(str, num * eased, decimals)
    if (t < 1) {
      rafId = requestAnimationFrame(tick)
    } else {
      animatedValue.value = str
      rafId = null
    }
  }
  rafId = requestAnimationFrame(tick)
}

watch(() => [displayRawValue.value, props.item?.animate, props.item?.type], ([val]) => {
  startCountUp(val)
}, { immediate: true })

onBeforeUnmount(() => {
  querySeq++
  if (rafId != null) cancelAnimationFrame(rafId)
})

// Generate 60 radial tick coordinates for concentric-ticks ring
const radialTicks = Array.from({ length: 60 }, (_, i) => {
  const angle = (i * 6 * Math.PI) / 180
  const rInner = i % 5 === 0 ? 156 : 163
  const rOuter = 172
  return {
    x1: +(200 + rInner * Math.cos(angle)).toFixed(2),
    y1: +(200 + rInner * Math.sin(angle)).toFixed(2),
    x2: +(200 + rOuter * Math.cos(angle)).toFixed(2),
    y2: +(200 + rOuter * Math.sin(angle)).toFixed(2),
    major: i % 5 === 0,
  }
})
</script>

<template>
  <div class="bi-decoration" :class="[`dec-${type}`, `var-${variant}`, { animated: animate }]" :style="rootStyle">
    <!-- 1. TOP HEADER BANNER (6 variants) -->
    <template v-if="type === 'header'">
      <svg class="dec-svg" viewBox="0 0 1920 96" preserveAspectRatio="none" aria-hidden="true">
        <defs>
          <linearGradient :id="`${uid}-hb`" x1="0%" y1="0%" x2="100%" y2="0%">
            <stop offset="0%" :stop-color="accent" stop-opacity="0" />
            <stop offset="22%" :stop-color="accent" stop-opacity="0.22" />
            <stop offset="50%" :stop-color="accent" stop-opacity="0.36" />
            <stop offset="78%" :stop-color="accent" stop-opacity="0.22" />
            <stop offset="100%" :stop-color="accent" stop-opacity="0" />
          </linearGradient>
          <linearGradient :id="`${uid}-hs`" x1="0%" y1="0%" x2="100%" y2="0%">
            <stop offset="0%" :stop-color="accent" stop-opacity="0.08" />
            <stop offset="28%" :stop-color="accent" stop-opacity="0.9" />
            <stop offset="50%" stop-color="#ffffff" stop-opacity="0.95" />
            <stop offset="72%" :stop-color="accent" stop-opacity="0.9" />
            <stop offset="100%" :stop-color="accent" stop-opacity="0.08" />
          </linearGradient>
        </defs>

        <!-- bevel-glow (default) -->
        <template v-if="!variant || variant === 'bevel-glow'">
          <polygon points="480,6 1440,6 1388,78 532,78" :fill="`url(#${uid}-hb)`" />
          <polyline points="20,44 456,44 480,6 1440,6 1464,44 1900,44" fill="none" :stroke="`url(#${uid}-hs)`" :stroke-width="strokeW" />
          <polyline points="320,62 496,62 532,78 1388,78 1424,62 1600,62" fill="none" :stroke="accent" :stroke-width="strokeW" stroke-opacity="0.85" />
          <polygon points="62,36 150,36 162,50 74,50" :fill="accent" fill-opacity="0.45" />
          <polygon points="184,36 226,36 238,50 196,50" :fill="accent" fill-opacity="0.7" />
          <polygon points="1858,36 1770,36 1758,50 1846,50" :fill="accent" fill-opacity="0.45" />
          <polygon points="1736,36 1694,36 1682,50 1724,50" :fill="accent" fill-opacity="0.7" />
        </template>

        <!-- wings -->
        <template v-else-if="variant === 'wings'">
          <polygon points="560,10 1360,10 1310,76 610,76" :fill="`url(#${uid}-hb)`" />
          <polyline points="16,32 510,32 560,10 1360,10 1410,32 1904,32" fill="none" :stroke="`url(#${uid}-hs)`" :stroke-width="strokeW" />
          <polyline points="140,56 540,56 610,76 1310,76 1380,56 1780,56" fill="none" :stroke="accent" :stroke-width="strokeW" stroke-opacity="0.75" />
          <polyline points="24,44 260,44 290,22" fill="none" :stroke="accent" stroke-width="2" stroke-opacity="0.6" />
          <polyline points="1896,44 1660,44 1630,22" fill="none" :stroke="accent" stroke-width="2" stroke-opacity="0.6" />
        </template>

        <!-- trapezoid -->
        <template v-else-if="variant === 'trapezoid'">
          <polygon points="520,8 1400,8 1340,80 580,80" :fill="`url(#${uid}-hb)`" :stroke="accent" :stroke-width="strokeW" />
          <line x1="20" y1="44" x2="500" y2="44" :stroke="`url(#${uid}-hs)`" :stroke-width="strokeW" />
          <line x1="1420" y1="44" x2="1900" y2="44" :stroke="`url(#${uid}-hs)`" :stroke-width="strokeW" />
          <polygon points="620,80 1300,80 1280,88 640,88" :fill="accent" fill-opacity="0.65" />
        </template>

        <!-- tech-corner -->
        <template v-else-if="variant === 'tech-corner'">
          <rect x="440" y="10" width="1040" height="66" rx="4" :fill="`url(#${uid}-hb)`" />
          <polyline points="440,34 440,10 510,10" fill="none" :stroke="accent" stroke-width="3" />
          <polyline points="1410,10 1480,10 1480,34" fill="none" :stroke="accent" stroke-width="3" />
          <polyline points="440,52 440,76 510,76" fill="none" :stroke="accent" stroke-width="3" />
          <polyline points="1410,76 1480,76 1480,52" fill="none" :stroke="accent" stroke-width="3" />
          <line x1="24" y1="44" x2="420" y2="44" :stroke="`url(#${uid}-hs)`" stroke-width="2" />
          <line x1="1500" y1="44" x2="1896" y2="44" :stroke="`url(#${uid}-hs)`" stroke-width="2" />
        </template>

        <!-- gradient-bar -->
        <template v-else-if="variant === 'gradient-bar'">
          <rect x="0" y="0" width="1920" height="86" :fill="`url(#${uid}-hb)`" />
          <line x1="0" y1="84" x2="1920" y2="84" :stroke="`url(#${uid}-hs)`" :stroke-width="strokeW + 1" />
          <line x1="560" y1="4" x2="1360" y2="4" :stroke="`url(#${uid}-hs)`" stroke-width="2" />
        </template>

        <!-- minimal-line -->
        <template v-else>
          <line x1="40" y1="74" x2="1880" y2="74" :stroke="`url(#${uid}-hs)`" :stroke-width="strokeW" />
          <circle cx="960" cy="74" r="5" :fill="accent" />
          <circle cx="640" cy="74" r="3" :fill="accent" fill-opacity="0.7" />
          <circle cx="1280" cy="74" r="3" :fill="accent" fill-opacity="0.7" />
        </template>
      </svg>

      <div v-if="animate" class="header-sweep" aria-hidden="true" />
      <div class="header-content">
        <div class="header-title" :style="titleStyle">{{ item.text || '数据监控中心' }}</div>
        <div v-if="item.subtitle" class="header-subtitle">{{ item.subtitle }}</div>
      </div>
    </template>

    <!-- 2. SECTION TITLE (5 variants) -->
    <template v-else-if="type === 'section-title'">
      <div class="sec-row">
        <svg class="sec-icon" viewBox="0 0 36 22" aria-hidden="true">
          <template v-if="!variant || variant === 'slash-line'">
            <polygon points="4,18 11,4 16,4 9,18" :fill="accent" />
            <polygon points="15,18 22,4 27,4 20,18" :fill="accent" fill-opacity="0.65" />
          </template>
          <template v-else-if="variant === 'glow-bar'">
            <rect x="8" y="3" width="6" height="16" rx="3" :fill="accent" />
            <rect x="18" y="7" width="4" height="12" rx="2" :fill="accent" fill-opacity="0.55" />
          </template>
          <template v-else-if="variant === 'tech-blocks'">
            <rect x="4" y="4" width="7" height="14" :fill="accent" />
            <rect x="14" y="8" width="6" height="10" :fill="accent" fill-opacity="0.7" />
            <rect x="23" y="12" width="5" height="6" :fill="accent" fill-opacity="0.4" />
          </template>
          <template v-else-if="variant === 'chevron'">
            <polyline points="6,4 15,11 6,18" fill="none" :stroke="accent" stroke-width="3" stroke-linecap="round" stroke-linejoin="round" />
            <polyline points="16,4 25,11 16,18" fill="none" :stroke="accent" stroke-opacity="0.6" stroke-width="3" stroke-linecap="round" stroke-linejoin="round" />
          </template>
          <template v-else>
            <rect x="4" y="6" width="22" height="10" rx="5" :fill="accent" />
          </template>
        </svg>
        <div class="sec-text" :style="titleStyle">{{ item.text || '核心指标概览' }}</div>
      </div>
      <div class="sec-underline" aria-hidden="true" />
    </template>

    <!-- 3. SCREEN BORDER (4 variants, non-stretching corners + crisp rails) -->
    <template v-else-if="type === 'screen-border'">
      <template v-if="variant !== 'top-bottom'">
        <svg v-for="pos in ['tl', 'tr', 'bl', 'br']" :key="pos" class="sb-corner" :class="pos" viewBox="0 0 80 80" aria-hidden="true">
          <polyline points="4,60 4,14 14,4 60,4" fill="none" :stroke="accent" :stroke-width="strokeW + 1" />
          <polyline v-if="variant === 'full-frame' || variant === 'tech-corners'" points="12,42 12,18 18,12 42,12" fill="none" :stroke="accent" stroke-width="1.5" stroke-opacity="0.6" />
          <polygon points="4,4 12,4 4,12" :fill="accent" />
        </svg>
      </template>
      <template v-if="variant === 'full-frame' || variant === 'top-bottom'">
        <div class="sb-rail top" aria-hidden="true" />
        <div class="sb-rail bottom" aria-hidden="true" />
      </template>
      <template v-if="variant === 'full-frame' || variant === 'side-rails'">
        <div class="sb-rail left" aria-hidden="true">
          <span class="rail-node" /><span class="rail-node mid" /><span class="rail-node end" />
        </div>
        <div class="sb-rail right" aria-hidden="true">
          <span class="rail-node" /><span class="rail-node mid" /><span class="rail-node end" />
        </div>
      </template>
    </template>

    <!-- 4. KPI BADGE (3 variants: hex, arrow, chamfer) -->
    <template v-else-if="type === 'kpi-badge'">
      <div class="badge-header">
        <svg class="badge-svg" viewBox="0 0 220 40" preserveAspectRatio="none" aria-hidden="true">
          <defs>
            <linearGradient :id="`${uid}-bg`" x1="0%" y1="0%" x2="100%" y2="0%">
              <stop offset="0%" :stop-color="accent" stop-opacity="0.18" />
              <stop offset="50%" :stop-color="accent" stop-opacity="0.52" />
              <stop offset="100%" :stop-color="accent" stop-opacity="0.18" />
            </linearGradient>
          </defs>
          <polygon v-if="variant === 'arrow'" points="4,4 198,4 216,20 198,36 4,36 18,20" :fill="`url(#${uid}-bg)`" :stroke="accent" stroke-width="1.6" />
          <polygon v-else-if="variant === 'chamfer'" points="14,4 216,4 216,26 206,36 4,36 4,14" :fill="`url(#${uid}-bg)`" :stroke="accent" stroke-width="1.6" />
          <polygon v-else points="18,4 202,4 216,20 202,36 18,36 4,20" :fill="`url(#${uid}-bg)`" :stroke="accent" stroke-width="1.8" />
        </svg>
        <span class="badge-label" :style="titleStyle">{{ item.text || '指标名称' }}</span>
      </div>
      <div class="badge-value-row">
        <span class="badge-value" :style="valueStyle">{{ animatedValue || '0' }}</span>
        <span v-if="item.unit" class="badge-unit">{{ item.unit }}</span>
      </div>
    </template>

    <!-- 5. RING DECORATION (3 variants) -->
    <template v-else-if="type === 'ring'">
      <svg class="ring-svg" viewBox="0 0 400 400" aria-hidden="true">
        <defs>
          <linearGradient :id="`${uid}-rg`" x1="0%" y1="0%" x2="100%" y2="100%">
            <stop offset="0%" :stop-color="accent" stop-opacity="0.95" />
            <stop offset="50%" :stop-color="accent" stop-opacity="0.2" />
            <stop offset="100%" :stop-color="accent" stop-opacity="0.95" />
          </linearGradient>
          <radialGradient :id="`${uid}-rc`" cx="50%" cy="50%" r="50%">
            <stop offset="0%" :stop-color="accent" stop-opacity="0.18" />
            <stop offset="70%" :stop-color="accent" stop-opacity="0.06" />
            <stop offset="100%" :stop-color="accent" stop-opacity="0" />
          </radialGradient>
        </defs>
        <circle cx="200" cy="200" r="184" :fill="`url(#${uid}-rc)`" />

        <!-- Outer slow spin track -->
        <g class="ring-spin">
          <circle cx="200" cy="200" r="186" fill="none" :stroke="accent" stroke-opacity="0.35" stroke-width="1.5" stroke-dasharray="14 8 4 8" />
          <path d="M 48 112 A 176 176 0 0 1 160 28" fill="none" :stroke="accent" stroke-width="4" stroke-linecap="round" />
          <path d="M 352 288 A 176 176 0 0 1 240 372" fill="none" :stroke="accent" stroke-width="4" stroke-linecap="round" />
        </g>

        <!-- Radial ticks or radar sweep -->
        <g v-if="!variant || variant === 'concentric-ticks'">
          <line v-for="(tk, idx) in radialTicks" :key="idx" :x1="tk.x1" :y1="tk.y1" :x2="tk.x2" :y2="tk.y2"
            :stroke="accent" :stroke-opacity="tk.major ? 0.85 : 0.35" :stroke-width="tk.major ? 2.4 : 1.2" />
        </g>
        <g v-else-if="variant === 'radar-sweep'" class="ring-spin">
          <path d="M200,200 L200,26 A174,174 0 0,1 350,113 Z" :fill="accent" fill-opacity="0.18" />
          <line x1="200" y1="200" x2="200" y2="26" :stroke="accent" stroke-width="2" />
          <circle cx="200" cy="200" r="174" fill="none" :stroke="accent" stroke-opacity="0.3" stroke-width="1" />
        </g>
        <g v-else class="ring-spin-rev">
          <circle cx="200" cy="200" r="168" fill="none" :stroke="`url(#${uid}-rg)`" stroke-width="6" stroke-dasharray="60 30" />
        </g>

        <!-- Inner reverse track -->
        <g class="ring-spin-rev">
          <circle cx="200" cy="200" r="142" fill="none" :stroke="`url(#${uid}-rg)`" :stroke-width="strokeW" stroke-dasharray="32 14 8 14" />
          <circle cx="200" cy="200" r="126" fill="none" :stroke="accent" stroke-opacity="0.3" stroke-width="1" />
        </g>
      </svg>

      <div class="ring-center">
        <div class="ring-title" :style="titleStyle">{{ item.text || '监控总量' }}</div>
        <div class="ring-value-wrap">
          <span class="ring-value" :style="valueStyle">{{ animatedValue || '0' }}</span>
          <span v-if="item.unit" class="ring-unit">{{ item.unit }}</span>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.bi-decoration {
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  box-sizing: border-box;
  user-select: none;
  color: var(--bi-text, #e6f1ff);
}

.dec-svg {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  filter: drop-shadow(0 0 var(--dec-glow, 8px) color-mix(in srgb, var(--dec-accent) 55%, transparent));
}

/* Header */
.dec-header { display: flex; align-items: center; justify-content: center; }
.header-content { position: relative; z-index: 2; width: 100%; padding: 0 12%; text-align: center; }
.header-title { line-height: 1.15; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.header-subtitle { font-size: 11px; letter-spacing: 3px; opacity: 0.72; color: var(--dec-accent); margin-top: 2px; }
.header-sweep {
  position: absolute;
  top: 0;
  bottom: 0;
  left: -30%;
  width: 24%;
  z-index: 1;
  background: linear-gradient(90deg, transparent, color-mix(in srgb, var(--dec-accent) 28%, transparent), transparent);
  transform: skewX(-24deg);
  pointer-events: none;
  animation: bi-sweep var(--dec-speed, 6s) linear infinite;
}

/* Section Title */
.dec-section-title { display: flex; flex-direction: column; justify-content: center; padding: 2px 6px; }
.sec-row { display: flex; align-items: center; gap: 8px; min-width: 0; }
.sec-icon { width: 28px; height: 18px; flex: none; filter: drop-shadow(0 0 6px var(--dec-accent)); }
.sec-text { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--bi-title, inherit); }
.sec-underline {
  margin-top: 4px;
  height: 2px;
  width: 100%;
  background: linear-gradient(90deg, var(--dec-accent), color-mix(in srgb, var(--dec-accent) 30%, transparent) 55%, transparent);
}

/* Screen Border */
.dec-screen-border { overflow: visible; }
.sb-corner {
  position: absolute;
  width: 68px;
  height: 68px;
  pointer-events: none;
  filter: drop-shadow(0 0 var(--dec-glow, 8px) var(--dec-accent));
}
.sb-corner.tl { top: 4px; left: 4px; }
.sb-corner.tr { top: 4px; right: 4px; transform: scaleX(-1); }
.sb-corner.bl { bottom: 4px; left: 4px; transform: scaleY(-1); }
.sb-corner.br { bottom: 4px; right: 4px; transform: scale(-1); }

.sb-rail {
  position: absolute;
  pointer-events: none;
  background: linear-gradient(90deg, transparent, var(--dec-accent), transparent);
  opacity: 0.65;
  box-shadow: 0 0 var(--dec-glow, 8px) color-mix(in srgb, var(--dec-accent) 60%, transparent);
}
.sb-rail.top { top: 8px; left: 76px; right: 76px; height: var(--dec-stroke, 2px); }
.sb-rail.bottom { bottom: 8px; left: 76px; right: 76px; height: var(--dec-stroke, 2px); }
.sb-rail.left, .sb-rail.right {
  top: 76px;
  bottom: 76px;
  width: var(--dec-stroke, 2px);
  background: linear-gradient(180deg, transparent, var(--dec-accent), transparent);
}
.sb-rail.left { left: 8px; }
.sb-rail.right { right: 8px; }
.rail-node {
  position: absolute;
  left: -3px;
  top: 12%;
  width: 8px;
  height: 28px;
  border-radius: 2px;
  background: var(--dec-accent);
  box-shadow: 0 0 8px var(--dec-accent);
}
.rail-node.mid { top: 48%; height: 42px; }
.rail-node.end { top: 82%; height: 22px; }
.dec-screen-border.animated .sb-rail { animation: bi-pulse var(--dec-speed, 8s) ease-in-out infinite; }

/* KPI Badge */
.dec-kpi-badge {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 6px;
}
.badge-header {
  position: relative;
  width: 100%;
  height: 38px;
  display: flex;
  align-items: center;
  justify-content: center;
}
.badge-svg {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  filter: drop-shadow(0 0 var(--dec-glow, 6px) color-mix(in srgb, var(--dec-accent) 45%, transparent));
}
.badge-label { position: relative; z-index: 1; padding: 0 18px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.badge-value-row { display: flex; align-items: baseline; justify-content: center; gap: 6px; }
.badge-value { line-height: 1.1; font-variant-numeric: tabular-nums; }
.badge-unit { font-size: 13px; opacity: 0.78; color: var(--dec-accent); }

/* Ring */
.dec-ring { display: flex; align-items: center; justify-content: center; }
.ring-svg {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  filter: drop-shadow(0 0 var(--dec-glow, 10px) color-mix(in srgb, var(--dec-accent) 50%, transparent));
}
.ring-spin, .ring-spin-rev { transform-origin: 200px 200px; }
.dec-ring.animated .ring-spin { animation: bi-spin var(--dec-speed, 18s) linear infinite; }
.dec-ring.animated .ring-spin-rev { animation: bi-spin-rev calc(var(--dec-speed, 18s) * 1.35) linear infinite; }
.ring-center { position: relative; z-index: 2; text-align: center; padding: 0 18%; }
.ring-title { opacity: 0.88; margin-bottom: 6px; }
.ring-value-wrap { display: flex; align-items: baseline; justify-content: center; gap: 6px; }
.ring-value { line-height: 1.05; font-variant-numeric: tabular-nums; }
.ring-unit { font-size: 15px; color: var(--dec-accent); }

@keyframes bi-sweep {
  0% { left: -30%; opacity: 0; }
  12% { opacity: 1; }
  45% { left: 115%; opacity: 0; }
  100% { left: 115%; opacity: 0; }
}
@keyframes bi-spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}
@keyframes bi-spin-rev {
  from { transform: rotate(360deg); }
  to { transform: rotate(0deg); }
}
@keyframes bi-pulse {
  0%, 100% { opacity: 0.48; }
  50% { opacity: 0.92; }
}

@media (prefers-reduced-motion: reduce) {
  .header-sweep,
  .dec-screen-border.animated .sb-rail,
  .dec-ring.animated .ring-spin,
  .dec-ring.animated .ring-spin-rev {
    animation: none !important;
  }
}
</style>

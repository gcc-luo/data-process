<template>
  <button
    type="button"
    class="filter-more-trigger"
    :class="{ 'is-active': expanded }"
    :aria-expanded="expanded ? 'true' : 'false'"
    :title="expanded ? '收起筛选项' : '展开更多筛选项'"
    @click="emit('update:expanded', !expanded)"
  >
    <span>{{ expanded ? '收起' : '更多筛选' }}</span>
    <svg viewBox="0 0 12 12" aria-hidden="true"><path d="m2.5 4.5 3.5 3.5 3.5-3.5" /></svg>
  </button>
</template>

<script setup>
defineProps({
  expanded: { type: Boolean, default: false },
})
const emit = defineEmits(['update:expanded'])
</script>

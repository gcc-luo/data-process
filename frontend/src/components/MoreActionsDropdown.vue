<template>
  <el-dropdown v-if="items.length" trigger="click" placement="bottom-end" @command="onCommand">
    <el-button class="more-actions-trigger" :title="label">
      {{ label }}
      <svg viewBox="0 0 12 12" aria-hidden="true"><path d="m2.5 4.5 3.5 3.5 3.5-3.5" /></svg>
    </el-button>
    <template #dropdown>
      <el-dropdown-menu>
        <el-dropdown-item v-for="item in items" :key="item.key" :command="item.key" :disabled="item.disabled">
          {{ item.label }}
        </el-dropdown-item>
      </el-dropdown-menu>
    </template>
  </el-dropdown>
</template>

<script setup>
const props = defineProps({
  /** [{ key, label, disabled }] */
  items: { type: Array, default: () => [] },
  label: { type: String, default: '更多操作' },
})
const emit = defineEmits(['select'])
function onCommand(key) {
  emit('select', key)
}
</script>

<style scoped>
.more-actions-trigger {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.more-actions-trigger svg {
  width: 12px;
  height: 12px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
  opacity: 0.7;
}
</style>

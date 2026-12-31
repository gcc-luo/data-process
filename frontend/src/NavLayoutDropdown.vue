<script setup>
defineProps({
  modelValue: {
    type: String,
    default: 'sidebar',
    validator: value => value === 'sidebar' || value === 'mix',
  },
  dark: {
    type: Boolean,
    default: false,
  },
})

const emit = defineEmits(['update:modelValue'])

const options = [
  {
    value: 'sidebar',
    label: '侧边导航',
    desc: '一二级菜单统一位于左侧',
  },
  {
    value: 'mix',
    label: '混合导航',
    desc: '一级菜单置顶，二级菜单位于左侧',
  },
]

function selectLayout(command) {
  if (command === 'sidebar' || command === 'mix') {
    emit('update:modelValue', command)
  }
}
</script>

<template>
  <el-dropdown
    class="nav-layout-dropdown"
    trigger="click"
    placement="bottom-end"
    popper-class="nav-layout-popper"
    @command="selectLayout"
  >
    <button
      type="button"
      class="nav-layout-trigger"
      :class="{ 'is-dark': dark }"
      title="切换导航布局"
      aria-label="切换导航布局"
    >
      <svg class="nav-layout-icon" viewBox="0 0 20 20" aria-hidden="true">
        <rect x="2.5" y="3" width="15" height="14" rx="2" />
        <path :d="modelValue === 'sidebar' ? 'M7.5 3v14M7.5 7.5h10' : 'M2.5 7h15M7.5 7v10'" />
      </svg>
      <span>导航布局</span>
      <svg class="nav-layout-caret" viewBox="0 0 20 20" aria-hidden="true">
        <path d="m5 7.5 5 5 5-5" />
      </svg>
    </button>
    <template #dropdown>
      <el-dropdown-menu>
        <div class="nav-layout-header">
          <span>导航布局</span>
          <small>点击即切换</small>
        </div>
        <el-dropdown-item
          v-for="item in options"
          :key="item.value"
          :command="item.value"
          class="nav-layout-item"
          :class="{ 'is-active': modelValue === item.value }"
        >
          <svg
            v-if="item.value === 'sidebar'"
            class="nav-layout-thumb"
            viewBox="0 0 42 30"
            aria-hidden="true"
          >
            <rect x="0" y="0" width="42" height="30" fill="#F1F5F9" />
            <rect x="0" y="0" width="12" height="30" fill="#FFFFFF" stroke="#E2E8F0" stroke-width="0.6" />
            <rect x="2" y="4" width="8" height="2" rx="1" fill="#1677FF" />
            <rect x="2" y="9" width="7" height="1.8" rx="0.9" fill="#64748B" />
            <rect x="2" y="13" width="8" height="1.8" rx="0.9" fill="#64748B" />
            <rect x="2" y="17" width="6" height="1.8" rx="0.9" fill="#64748B" />
            <rect x="12" y="0" width="30" height="6" fill="#FFFFFF" />
            <line x1="12" y1="6" x2="42" y2="6" stroke="#E2E8F0" stroke-width="1" />
            <rect x="15" y="9" width="24" height="18" rx="1.5" fill="#FFFFFF" stroke="#E2E8F0" stroke-width="0.8" />
          </svg>
          <svg
            v-else
            class="nav-layout-thumb"
            viewBox="0 0 42 30"
            aria-hidden="true"
          >
            <rect x="0" y="0" width="42" height="30" fill="#F1F5F9" />
            <rect x="0" y="0" width="42" height="7" fill="#FFFFFF" stroke="#E2E8F0" stroke-width="0.6" />
            <rect x="3" y="2.5" width="7" height="2" rx="1" fill="#1677FF" />
            <rect x="12" y="2.5" width="5" height="2" rx="1" fill="#94A3B8" />
            <rect x="19" y="2.5" width="5" height="2" rx="1" fill="#94A3B8" />
            <rect x="0" y="7" width="11" height="23" fill="#FFFFFF" />
            <line x1="11" y1="7" x2="11" y2="30" stroke="#E2E8F0" stroke-width="1" />
            <rect x="2" y="10.5" width="7" height="2" rx="1" fill="#1677FF" />
            <rect x="2" y="14.5" width="6" height="1.8" rx="0.9" fill="#CBD5E1" />
            <rect x="2" y="18.5" width="7" height="1.8" rx="0.9" fill="#CBD5E1" />
            <rect x="14" y="10" width="25" height="17" rx="1.5" fill="#FFFFFF" stroke="#E2E8F0" stroke-width="0.8" />
          </svg>
          <span class="nav-layout-meta">
            <span class="nav-layout-name">{{ item.label }}</span>
            <span class="nav-layout-desc">{{ item.desc }}</span>
          </span>
          <svg class="nav-layout-check" viewBox="0 0 20 20" aria-hidden="true">
            <path d="m4.5 10.5 3.5 3.5 7.5-8" />
          </svg>
        </el-dropdown-item>
      </el-dropdown-menu>
    </template>
  </el-dropdown>
</template>

<style>
.nav-layout-dropdown {
  display: inline-flex;
  align-items: center;
}
.nav-layout-trigger {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 32px;
  padding: 0 10px 0 9px;
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background: var(--color-surface);
  color: var(--ui-text-body);
  font-size: var(--ui-common-size);
  font-weight: 500;
  white-space: nowrap;
  cursor: pointer;
  transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease;
}
.nav-layout-trigger:hover,
.nav-layout-trigger:focus-visible {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
  color: var(--color-primary);
}
.nav-layout-trigger:focus-visible {
  outline: 2px solid var(--color-primary);
  outline-offset: 2px;
}
.nav-layout-trigger.is-dark {
  background: rgba(255, 255, 255, 0.08);
  border-color: rgba(148, 163, 184, 0.28);
  color: #e2e8f0;
}
.nav-layout-trigger.is-dark:hover,
.nav-layout-trigger.is-dark:focus-visible {
  background: rgba(79, 163, 247, 0.22);
  border-color: var(--color-sidebar-accent);
  color: #ffffff;
}
.nav-layout-trigger.is-dark:focus-visible {
  outline-color: var(--color-sidebar-accent);
}
.nav-layout-icon {
  width: 15px;
  height: 15px;
  flex: 0 0 15px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.7;
  stroke-linecap: round;
  stroke-linejoin: round;
}
.nav-layout-caret {
  width: 13px;
  height: 13px;
  flex: 0 0 13px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
  opacity: 0.72;
}

.nav-layout-popper.el-popper {
  border: 1px solid var(--color-border);
  border-radius: 10px;
  box-shadow: 0 14px 34px rgba(15, 23, 42, 0.16), 0 3px 8px rgba(15, 23, 42, 0.06);
  overflow: hidden;
}
.nav-layout-popper .el-dropdown-menu {
  width: 288px;
  padding: 6px;
  background: var(--color-surface);
}
.nav-layout-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 10px 7px;
  margin-bottom: 4px;
  border-bottom: 1px solid var(--color-surface-subtle);
  font-size: 11.5px;
  font-weight: 600;
  color: var(--ui-text-muted);
  letter-spacing: 0.03em;
}
.nav-layout-header small {
  font-size: 11px;
  font-weight: 400;
  color: #94a3b8;
}
.nav-layout-popper .el-dropdown-menu__item.nav-layout-item {
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 9px 10px;
  margin: 2px 0;
  border: 1px solid transparent;
  border-radius: 7px;
  line-height: 1.3;
  transition: background 0.14s ease, border-color 0.14s ease;
}
.nav-layout-popper .el-dropdown-menu__item.nav-layout-item:not(.is-disabled):focus,
.nav-layout-popper .el-dropdown-menu__item.nav-layout-item:not(.is-disabled):hover {
  background: var(--color-bg-page);
  border-color: var(--color-border);
  color: var(--ui-text-primary);
}
.nav-layout-popper .el-dropdown-menu__item.nav-layout-item.is-active,
.nav-layout-popper .el-dropdown-menu__item.nav-layout-item.is-active:hover {
  background: var(--color-primary-soft);
  border-color: #bfdbfe;
  color: var(--color-primary);
}
.nav-layout-thumb {
  width: 42px;
  height: 30px;
  flex: 0 0 42px;
  border: 1px solid var(--color-border-strong);
  border-radius: var(--radius-sm);
  background: var(--color-surface-subtle);
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.05);
}
.nav-layout-item.is-active .nav-layout-thumb {
  border-color: var(--color-primary);
  box-shadow: 0 0 0 1px rgba(22, 104, 220, 0.16);
}
.nav-layout-meta {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.nav-layout-name {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ui-text-primary);
}
.nav-layout-item.is-active .nav-layout-name {
  color: var(--color-primary);
}
.nav-layout-desc {
  font-size: 11.5px;
  color: var(--ui-text-muted);
  white-space: normal;
}
.nav-layout-check {
  width: 16px;
  height: 16px;
  flex: 0 0 16px;
  fill: none;
  stroke: var(--color-primary);
  stroke-width: 2.3;
  stroke-linecap: round;
  stroke-linejoin: round;
  opacity: 0;
}
.nav-layout-item.is-active .nav-layout-check {
  opacity: 1;
}
</style>

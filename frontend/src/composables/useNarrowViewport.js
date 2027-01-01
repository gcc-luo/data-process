import { onBeforeUnmount, onMounted, ref } from 'vue'

/**
 * 窄屏检测：查询条件较多时，低频条件折叠进「更多筛选」。
 * 默认断点 900px，可通过参数覆盖。
 */
export function useNarrowViewport(maxWidth = 900) {
  const isNarrow = ref(false)
  let media = null
  const sync = event => { isNarrow.value = event.matches }

  onMounted(() => {
    if (typeof window === 'undefined' || !window.matchMedia) return
    media = window.matchMedia(`(max-width: ${maxWidth}px)`)
    isNarrow.value = media.matches
    media.addEventListener('change', sync)
  })

  onBeforeUnmount(() => {
    if (media) media.removeEventListener('change', sync)
  })

  return isNarrow
}

/**
 * 结合窄屏状态与用户手动展开，得出低频筛选条件当前是否可见。
 * 宽屏恒为可见；窄屏默认折叠，用户可手动展开。
 */
export function useFilterFold(isNarrow) {
  const pinnedOpen = ref(false)
  const toggle = () => { pinnedOpen.value = !pinnedOpen.value }
  return { pinnedOpen, toggle, syncOpen: pinnedOpen }
}

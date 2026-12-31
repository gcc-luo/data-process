import { readonly, ref } from 'vue'

const pageContext = ref(null)
const listeners = new Set()

function cloneContext(ctx) {
  if (!ctx || typeof ctx !== 'object' || Array.isArray(ctx)) return null
  return { ...ctx }
}

export function reportPageContext(ctx) {
  pageContext.value = cloneContext(ctx)
}

export function clearPageContext() {
  pageContext.value = null
}

export function getPageContext() {
  return pageContext.value ? { ...pageContext.value } : null
}

export function usePageContext() {
  return readonly(pageContext)
}

export function onUiAction(listener) {
  if (typeof listener !== 'function') return () => {}
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

export function emitUiAction(action) {
  if (!action || typeof action !== 'object' || Array.isArray(action)) return
  const payload = { ...action }
  for (const listener of [...listeners]) {
    try {
      listener(payload)
    } catch {
      // Isolate individual listener errors so other subscribers still receive the action.
    }
  }
}

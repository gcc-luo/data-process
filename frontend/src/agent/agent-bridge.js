import { getCurrentScope, onScopeDispose, readonly, ref, toRaw } from 'vue'

const pageContext = ref(null)
const readonlyPageContext = readonly(pageContext)
const listeners = new Set()

function deepClone(value, seen = new WeakMap()) {
  const raw = toRaw(value)
  if (raw === null || typeof raw !== 'object') return raw
  if (seen.has(raw)) return seen.get(raw)
  if (raw instanceof Date) return new Date(raw.getTime())
  if (raw instanceof RegExp) return new RegExp(raw.source, raw.flags)

  if (Array.isArray(raw)) {
    const cloned = []
    seen.set(raw, cloned)
    for (let i = 0; i < raw.length; i += 1) {
      cloned[i] = deepClone(raw[i], seen)
    }
    return cloned
  }

  const cloned = {}
  seen.set(raw, cloned)
  for (const key of Object.keys(raw)) {
    cloned[key] = deepClone(raw[key], seen)
  }
  return cloned
}

function cloneContext(ctx) {
  const raw = toRaw(ctx)
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null
  return deepClone(raw)
}

export function reportPageContext(ctx) {
  pageContext.value = cloneContext(ctx)
}

export function clearPageContext(expectedPage) {
  if (expectedPage !== undefined && pageContext.value?.page !== expectedPage) {
    return
  }
  pageContext.value = null
}

export function getPageContext() {
  return pageContext.value ? deepClone(pageContext.value) : null
}

export function usePageContext() {
  return readonlyPageContext
}

export function onUiAction(listener) {
  if (typeof listener !== 'function') return () => {}
  listeners.add(listener)
  const unsubscribe = () => {
    listeners.delete(listener)
  }
  if (getCurrentScope()) {
    onScopeDispose(unsubscribe)
  }
  return unsubscribe
}

export function emitUiAction(action) {
  const raw = toRaw(action)
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return
  for (const listener of [...listeners]) {
    try {
      listener(deepClone(raw))
    } catch (err) {
      console.warn('[agent-bridge] uiAction listener error:', err)
    }
  }
}

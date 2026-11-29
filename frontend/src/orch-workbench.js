/** Human-readable engine names; only the server's validated choice is authoritative. */
export function describeExecutionEngine(engine) {
  if (engine === 'CAMEL_ROUTE') return { label: 'Apache Camel', detail: '当前配置可由 Camel 路由执行', kind: 'camel' }
  if (engine === 'LIGHTWEIGHT') return { label: '兼容执行方式', detail: '当前配置暂由兼容执行器运行', kind: 'compatibility' }
  if (engine) return { label: '执行方式待确认', detail: '无法确定当前配置的执行方式', kind: 'unknown' }
  return { label: '尚未校验', detail: '校验当前画布后查看执行方式', kind: 'unknown' }
}

/** List only actual graph edges; this is not a representation of generated Camel DSL. */
export function routeConnections(definition) {
  const nodes = new Map((definition?.nodes || []).map(node => [node.id, node]))
  return (definition?.edges || []).map(edge => {
    const from = nodes.get(edge.from)
    const portId = edge.fromPort || 'out'
    let port = portId === 'out' ? '' : portId
    if (from?.component === 'control.branch') {
      const rule = (from.config?.rules || []).find(item => item.key === portId)
      if (rule) port = rule.label || rule.key
      else if (from.config?.defaultKey === portId) port = '默认出口'
    }
    return { id: edge.id, from: from?.name || edge.from, port, to: nodes.get(edge.to)?.name || edge.to, kind: edge.kind || 'DATA' }
  })
}

/** Clicking the active dock tab closes it; a different tab opens or switches the dock. */
export function toggleWorkbenchDock(current, tab) {
  return { tab, expanded: !(current.expanded && current.tab === tab) }
}

/** Pixel translation needed to keep a selected node within the visible canvas. */
export function visibleNodeShift(canvas, node, margin = 16) {
  const axis = (low, high, start, end) => {
    if (end - start > high - low - margin * 2) return low + margin - start
    if (start < low + margin) return low + margin - start
    if (end > high - margin) return high - margin - end
    return 0
  }
  return { x: axis(canvas.left, canvas.right, node.left, node.right), y: axis(canvas.top, canvas.bottom, node.top, node.bottom) }
}

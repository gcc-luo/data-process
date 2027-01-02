/**
 * 血缘画布的布局纯函数。
 *
 * 只算坐标，不碰渲染：边路径与标签位置交给 vue-flow 的 getSmoothStepPath / EdgeLabelRenderer。
 * 所以这个文件可以在 node 里直接跑断言，不需要 DOM。
 *
 * 列的语义（与后端的无向跳数对齐）：
 *   中心对象 = 0 列；上游（数据来源）为负列；下游（数据去向）为正列。
 * 跳数是「无向距离」，但列号是「有向符号 × 距离」——同一个节点既是上游又是下游时，
 * 取先被发现的那一侧，避免它同时占两列。
 */

/**
 * 列宽与节点宽（`LineageNode` 的 min-width 184）配套：
 * 三列 + 边标签要塞进 1440 屏下约 660px 的画布，所以字段级取 220。
 * 再宽会让 fitView 缩到 0.8 以下，字段名的中文就只剩 8px 左右读不出来了。
 */
const COLUMN_WIDTH = { field: 220, table: 230 }
const NODE_GAP = 24
const GROUP_GAP = 18
const DEFAULT_NODE_HEIGHT = { field: 96, table: 84 }
/** 表级标签画在连线上方，需要给整图预留这段高度，否则首行标签会被画布上沿裁掉。 */
const TABLE_LABEL_HEADROOM = 52

/** 无向 BFS 跳数；maxDepth 为 Infinity 时走到尽头。返回 Map<id, hops>。 */
export function hopDistances(edges, centerId, maxDepth = Infinity) {
  const distances = new Map()
  if (centerId == null) return distances
  distances.set(centerId, 0)
  const adjacency = new Map()
  const link = (from, to) => {
    if (!adjacency.has(from)) adjacency.set(from, [])
    adjacency.get(from).push(to)
  }
  ;(edges || []).forEach(edge => {
    if (!edge?.from || !edge?.to) return
    link(edge.from, edge.to)
    link(edge.to, edge.from)
  })
  let frontier = [centerId]
  let hop = 0
  while (frontier.length && hop < maxDepth) {
    const next = []
    for (const id of frontier) {
      for (const neighbour of adjacency.get(id) || []) {
        if (distances.has(neighbour)) continue
        distances.set(neighbour, hop + 1)
        next.push(neighbour)
      }
    }
    frontier = next
    hop += 1
  }
  return distances
}

/**
 * 有向列号：从中心向外扩散时，沿 edge.from → edge.to 走进正列（下游），反向走进负列（上游）。
 * 同一节点被两侧都触达时保留先到的符号。
 */
export function signedColumns(edges, centerId) {
  const columns = new Map()
  if (centerId == null) return columns
  columns.set(centerId, 0)
  const outgoing = new Map()
  const incoming = new Map()
  ;(edges || []).forEach(edge => {
    if (!edge?.from || !edge?.to) return
    if (!outgoing.has(edge.from)) outgoing.set(edge.from, [])
    outgoing.get(edge.from).push(edge.to)
    if (!incoming.has(edge.to)) incoming.set(edge.to, [])
    incoming.get(edge.to).push(edge.from)
  })
  let frontier = [centerId]
  while (frontier.length) {
    const next = []
    for (const id of frontier) {
      const column = columns.get(id)
      for (const target of outgoing.get(id) || []) {
        if (columns.has(target)) continue
        columns.set(target, column + 1)
        next.push(target)
      }
      for (const source of incoming.get(id) || []) {
        if (columns.has(source)) continue
        columns.set(source, column - 1)
        next.push(source)
      }
    }
    frontier = next
  }
  return columns
}

function nodeHeight(node, level) {
  if (level !== 'field') return DEFAULT_NODE_HEIGHT.table
  const rows = Array.isArray(node?.fields) ? node.fields.length : 0
  return 40 + rows * 22 + 12
}

/**
 * 布局：列 → 列内重心排序 → 纵向堆叠 → 整体平移让中心节点垂直居中。
 * 返回 { positions: Map<id,{x,y,width,height,column}>, columns: Map<id,column> }。
 */
export function layoutNodes({ nodes = [], edges = [], centerId = null, level = 'field' } = {}) {
  const positions = new Map()
  const columns = new Map()
  if (!nodes.length) return { positions, columns }

  if (!nodes.some(node => node.id === centerId)) {
    // 中心对象不在图上（理论上不会发生）：退化为按无向跳数分层，中心取第一个节点。
    centerId = nodes[0].id
  }

  const signed = signedColumns(edges, centerId)
  const hops = hopDistances(edges, centerId)

  const buckets = new Map()
  nodes.forEach(node => {
    const column = signed.has(node.id) ? signed.get(node.id) : 0
    columns.set(node.id, column)
    if (!buckets.has(column)) buckets.set(column, [])
    buckets.get(column).push(node)
  })

  const width = COLUMN_WIDTH[level] === undefined ? COLUMN_WIDTH.field : COLUMN_WIDTH[level]
  const orderedColumns = [...buckets.keys()].sort((a, b) => a - b)

  // 先按列算重心（相邻列已排好的节点 y 均值），再纵向堆叠。
  const neighborSearch = buildNeighbourIndex(edges)
  const placedY = new Map()

  orderedColumns.forEach(column => {
    const members = buckets.get(column)
    const decorated = members.map(node => {
      const neighbours = (neighborSearch.get(node.id) || []).filter(id => placedY.has(id))
      const barycentre = neighbours.length
        ? neighbours.reduce((sum, id) => sum + placedY.get(id), 0) / neighbours.length
        : null
      return {
        node,
        height: nodeHeight(node, level),
        hops: hops.get(node.id) ?? 0,
        barycentre
      }
    })
    // 有重心的按重心升序；没有相邻节点的（孤立/首列）按跳数、然后按 id 稳定排序。
    decorated.sort((a, b) => {
      if (a.barycentre != null && b.barycentre != null) return a.barycentre - b.barycentre
      if (a.barycentre != null) return -1
      if (b.barycentre != null) return 1
      if (a.hops !== b.hops) return a.hops - b.hops
      return String(a.node.id).localeCompare(String(b.node.id))
    })

    let cursor = 0
    let previousBarycentre = null
    decorated.forEach((entry, index) => {
      // 跳列分组：同列里连接方向差异大的节点之间留出额外间距，减少长边穿过中间节点。
      if (index > 0) {
        const jumped = entry.barycentre != null && previousBarycentre != null && Math.abs(entry.barycentre - previousBarycentre) > 120
        cursor += NODE_GAP + (jumped ? GROUP_GAP : 0)
      }
      placedY.set(entry.node.id, cursor)
      positions.set(entry.node.id, {
        x: column * width,
        y: cursor,
        width,
        height: entry.height,
        column
      })
      cursor += entry.height
      previousBarycentre = entry.barycentre
    })
  })

  // 垂直居中：让中心节点的中心落在整图高度的中线。
  const all = [...positions.values()]
  const minY = Math.min(...all.map(item => item.y))
  const maxY = Math.max(...all.map(item => item.y + item.height))
  const centerEntry = positions.get(centerId)
  if (centerEntry) {
    const targetCenter = (minY + maxY) / 2
    const delta = targetCenter - (centerEntry.y + centerEntry.height / 2)
    positions.forEach(item => { item.y += delta })
  }

  // 表级标签画在连线上方 30px，整图整体下移，避免首行标签被画布上沿裁掉。
  if (level === 'table') positions.forEach(item => { item.y += TABLE_LABEL_HEADROOM })
  return { positions, columns }
}

function buildNeighbourIndex(edges) {
  const index = new Map()
  const push = (from, to) => {
    if (!index.has(from)) index.set(from, [])
    if (!index.get(from).includes(to)) index.get(from).push(to)
  }
  ;(edges || []).forEach(edge => {
    if (!edge?.from || !edge?.to) return
    push(edge.from, edge.to)
    push(edge.to, edge.from)
  })
  return index
}

/** 画布尺寸估计：fitView 之前用不到，但导出与自适应宽度需要。 */
export function boundsOf(positions) {
  if (!positions?.size) return { minX: 0, minY: 0, maxX: 0, maxY: 0, width: 0, height: 0 }
  let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity
  positions.forEach(item => {
    minX = Math.min(minX, item.x)
    minY = Math.min(minY, item.y)
    maxX = Math.max(maxX, item.x + item.width)
    maxY = Math.max(maxY, item.y + item.height)
  })
  return { minX, minY, maxX, maxY, width: maxX - minX, height: maxY - minY }
}

export { COLUMN_WIDTH, NODE_GAP, GROUP_GAP }

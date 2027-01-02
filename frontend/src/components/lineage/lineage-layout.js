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
 * 列宽与节点宽配套：节点的真实宽度由这里给定（LineageCanvas 把它写进 node style），
 * 不再让内容撑开。此前只按固定列宽算坐标、节点却被表名撑到 252px，
 * 相邻列起点又正好等于列宽，结果后一列被前一列压住 —— 必须「宽度单点定义」。
 *
 * 走廊（CORRIDOR）是独立于节点宽的一段空白：连线与标签只允许在这条带子里通过。
 * 列间距若为 0，边会贴着节点边框走、标签无处安放，所以走廊是结构而不是留白。
 */
const COLUMN_WIDTH = { field: 232, table: 208 }
/**
 * 走廊（CORRIDOR）是独立于节点宽的一段空白：连线与标签只允许在这条带子里通过。
 * 列间距若为 0，边会贴着节点边框走、标签无处安放，所以走廊是结构而不是留白。
 *
 * 走廊宽度同时是**标签的宽度上限**：标签一旦宽过走廊，横向必然溢出到两侧节点上，
 * 纵向放在哪一行都没用（压测 60 节点时表级标签横向溢出 19px 压住邻列节点）。
 * 所以这个数值由标签内容反推，而不是随手给一个间距：
 * - 表级：标签两行，第一行任务名最重要，112px 约合 9 个中文字，够读任务名主干；
 *   再宽会把整图推得过宽（走廊每加 1px，每列都要多付 1px，4 列就多 4px），
 *   而 fitView 有 0.85 的最小缩放保护，图一宽就横向溢出、首列被裁。
 * - 字段级：字段名两行，72px 约合 6 个中文字 / 11 个英文字符（`brand_code` 正好）。
 */
const CORRIDOR = { field: 72, table: 112 }
const NODE_GAP = 24
const GROUP_GAP = 18
const DEFAULT_NODE_HEIGHT = { field: 96, table: 84 }
/**
 * 表级标签画在连线上方（画布坐标）。
 *
 * 表级节点高 84、端口在中心（距顶 42）；标签两行约 34 高、中心锚定后下半幅占 17。
 * 要让标签底边不碰节点顶边（留 9px 间隙）：lift = 42 + 9 + 17 = 68。
 * 这个值只管「不压源节点自己」，与邻列节点无关——标签横向在走廊里，那里本来就没有节点。
 */
const TABLE_LABEL_LIFT = 68
/**
 * 同一源表出发的多条表级边，锚点 x 与 sourceY 完全一致（表级端口固定在节点中心），
 * 标签会一字不差地叠在一起，所以按出边序号往上逐层错开。
 * 步进取标签高度（两行约 34px）+ 6px 间隙。
 */
const TABLE_LABEL_STACK = 40
/** 表级标签自身高度的一半（两行约 34px）：中心锚定，顶上还要多出这一段。 */
const TABLE_LABEL_HALF = 17

/** 节点宽对外可见：边组件判断「源与目标之间有没有走廊」时要用。 */
export function widthOf(level) {
  return COLUMN_WIDTH[level] === undefined ? COLUMN_WIDTH.field : COLUMN_WIDTH[level]
}

/** 走廊宽度对外可见：边组件要按它约束标签宽度，否则标签会横向溢出压住节点。 */
export function corridorOf(level) {
  return CORRIDOR[level] === undefined ? CORRIDOR.field : CORRIDOR[level]
}

/** 一列的步进：节点宽 + 走线走廊。x 必须按步进推进，否则走廊会变成 0。 */
export function columnPitch(level = 'field') {
  return widthOf(level) + corridorOf(level)
}

/**
 * 边标签的横向锚点：落在一条**真的没有节点**的走廊中线。
 *
 * 走廊是画布上唯一的空白带 —— 标签锚在走廊中线，就不可能压住节点。
 * 原实现取 (sourceX + targetX) / 2，这个中点只在相邻列成立：跨列时（ODS 直连 ADS、跳层加工）
 * 它恰好落在中途某列的节点带中心上，标签就盖住中间那张表。
 *
 * 三种情形必须分开，因为它们的空白带位置不同（sourceX 是源节点右边缘，targetX 是目标节点左边缘）：
 *
 *   正向（目标在右）：走廊 = [sourceX, targetX]，锚点 sourceX + corridor/2
 *   反向（目标在左）：走廊 = [targetX + width, sourceX]，锚点 sourceX - corridor/2
 *   同列（两者同一列）：targetX + width === sourceX，两者之间**没有**走廊。
 *     此时若按「向左」处理，锚点会落进源节点自己身上（实测压住 130px）。
 *     正确做法是绕到本列右侧那条走廊——smoothstep 也是先向右出、再折回来。
 */
export function corridorAnchor({ sourceX, targetX, level = 'field' } = {}) {
  if (!Number.isFinite(sourceX) || !Number.isFinite(targetX)) return sourceX
  const width = widthOf(level)
  const corridor = corridorOf(level)
  // 目标在右且确有间隙
  if (targetX - sourceX >= corridor - 1) return sourceX + corridor / 2
  // 目标在左，且中间容得下一条完整走廊
  if (sourceX - targetX >= width + corridor - 1) return sourceX - corridor / 2
  // 同列（含极近的容差情况）：走本列右侧的走廊
  return sourceX + corridor / 2
}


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

  const width = widthOf(level)
  const pitch = columnPitch(level)
  const orderedColumns = [...buckets.keys()].sort((a, b) => a - b)

  // 先按列算重心（相邻列已排好的节点 y 均值），再纵向堆叠。
  const neighborSearch = buildNeighbourIndex(edges)
  const placedY = new Map()
  /**
   * 表级标签不需要在布局里逐节点预留纵向空间。
   *
   * 标签宽度已经精确等于走廊宽度（见 LineageEdge 的 labelStyle），横向必然落在两列之间的
   * 空白带里，因此**无论纵向放在哪个高度都不会压住节点**——纵向位置是自由的。
   * 之前按出边数给每个节点预留纵向空间，结果 6 个节点一列就多撑出上千像素，
   * 整图被拉长到 fitView 缩到最小仍装不下。纵向唯一的约束是整图顶部要留出标签高度，
   * 那由 labelHeadroom 按最大出边数算一次即可。
   */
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
      if (index > 0) {
        // 跳列分组：同列里连接方向差异大的节点之间留出额外间距，减少长边穿过中间节点。
        const jumped = entry.barycentre != null && previousBarycentre != null && Math.abs(entry.barycentre - previousBarycentre) > 120
        cursor += NODE_GAP + (jumped ? GROUP_GAP : 0)
      }
      placedY.set(entry.node.id, cursor)
      positions.set(entry.node.id, {
        x: column * pitch,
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

  // 表级标签画在连线上方，整图整体下移，避免最上层的标签被画布上沿裁掉。
  if (level === 'table') {
    const headroom = labelHeadroom(edges)
    positions.forEach(item => { item.y += headroom })
  }
  return { positions, columns }
}

/**
 * 表级标签需要的顶部预留高度：基础抬升 + 最深那一组标签的堆叠高度。
 *
 * 只需要按「全局最大出边数」算一次：标签横向在走廊里、纵向自由，
 * 唯一会被裁掉的是整图顶部那一层，而最顶层由出边最多的源表决定。
 * 这也是为什么不能逐节点预留——那样纵向会被撑成出边数之和。
 */
export function labelHeadroom(edges) {
  return TABLE_LABEL_LIFT + Math.max(maxOutDegree(edges) - 1, 0) * TABLE_LABEL_STACK
}

/** 单个源表的最大出边数：决定表级标签最多往上叠几层。 */
function maxOutDegree(edges) {
  let max = 0
  outDegreeMap(edges).forEach(value => { max = Math.max(max, value) })
  return max
}

function outDegreeMap(edges) {
  const counts = new Map()
  ;(edges || []).forEach(edge => {
    if (!edge?.from || !edge?.to) return
    counts.set(edge.from, (counts.get(edge.from) || 0) + 1)
  })
  return counts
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

/**
 * 表级标签的纵向锚点：抬到连线上方，并按「同一源表的出边序号」逐层错开。
 *
 * 表级端口固定在节点中心，所以从一个源表出发的所有边，sourceX / sourceY 完全相同，
 * 不做区分就会一字不差地叠成一坨（实测 2 条边就完全重合）。
 *
 * 为什么可以放心一路向上：标签宽度已精确等于走廊宽度（见 LineageEdge 的 labelStyle），
 * 横向必然落在两列之间的空白带里——那条带子在任何高度都没有节点。
 * 所以纵向位置是自由的，只有画布上沿会裁掉它，而那只由「全局最大出边数」决定，
 * 在 labelHeadroom 里留一次空间，不必逐节点预留（那样 6 节点一列就会多撑出上千像素）。
 *
 * @param {number} sourceY 边的源点 y（画布坐标），即源节点中心
 * @param {number} stackIndex 该源表的第几条出边，从 0 开始
 */
export function tableLabelY(sourceY, stackIndex = 0) {
  if (!Number.isFinite(sourceY)) return sourceY
  return sourceY - TABLE_LABEL_LIFT - Math.max(stackIndex, 0) * TABLE_LABEL_STACK
}


export { COLUMN_WIDTH, CORRIDOR, NODE_GAP, GROUP_GAP, TABLE_LABEL_LIFT, TABLE_LABEL_STACK }

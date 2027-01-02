import { test } from 'node:test'
import assert from 'node:assert/strict'
import { layoutNodes, columnPitch, COLUMN_WIDTH, CORRIDOR, signedColumns, hopDistances, corridorAnchor, tableLabelY, labelHeadroom, TABLE_LABEL_LIFT, TABLE_LABEL_STACK } from '../src/components/lineage/lineage-layout.js'

/**
 * 回归背景：布局曾按固定列宽算 x（x = column × width），节点却被长表名撑到 252px，
 * 而列间距正好为 0，导致下游列被上游列压住、连线没有走线空间。
 * 这里把「任何两列的节点带不得相交」固化为断言。
 */

const table = (id, name, fields) => ({ id, objectId: 1, name, table: name, fields })
const edge = (from, to, id) => ({ id, from, to, kind: 'DIRECT' })

function bands(positions) {
  const byColumn = new Map()
  positions.forEach(item => {
    if (!byColumn.has(item.column)) byColumn.set(item.column, [])
    byColumn.get(item.column).push(item)
  })
  return byColumn
}

test('相邻列的节点带之间留有走线走廊，不得相交', () => {
  const nodes = [table('a', 'ods_sale_order'), table('b', 'dwd_sale_order_detail'), table('c', 'ads_sale_dashboard')]
  const edges = [edge('a', 'b', 'e1'), edge('b', 'c', 'e2')]
  const { positions } = layoutNodes({ nodes, edges, centerId: 'b', level: 'table' })
  const byColumn = bands(positions)
  const columns = [...byColumn.keys()].sort((x, y) => x - y)
  for (let i = 0; i < columns.length - 1; i += 1) {
    const left = byColumn.get(columns[i])[0]
    const right = byColumn.get(columns[i + 1])[0]
    const corridor = right.x - (left.x + left.width)
    assert.ok(corridor > 0, `第 ${columns[i]} 列与第 ${columns[i + 1]} 列重叠：走廊 ${corridor}`)
    assert.ok(corridor >= CORRIDOR.table - 1, `走廊过窄（${corridor}），标签无处安放`)
  }
})

test('列步进等于节点宽 + 走廊，避免宽度与间距各算一套', () => {
  for (const level of ['field', 'table']) {
    const nodes = [table('a', 'ods_x'), table('b', 'dwd_x')]
    const { positions } = layoutNodes({ nodes, edges: [edge('a', 'b', 'e1')], centerId: 'b', level })
    const pitch = columns => positions.get(columns[1]).x - positions.get(columns[0]).x
    assert.equal(pitch(['a', 'b']), COLUMN_WIDTH[level] + CORRIDOR[level])
    assert.equal(pitch(['a', 'b']), columnPitch(level))
  }
})

test('所有节点都按统一宽度输出，长表名不得改变节点宽', () => {
  const nodes = [
    table('a', 'ods_yly_planting_record_with_extremely_long_name'),
    table('b', 'dwd_x'),
    table('c', '一个非常非常长的中文表名用于验证宽度不被内容撑开')
  ]
  const edges = [edge('a', 'b', 'e1'), edge('b', 'c', 'e2')]
  const { positions } = layoutNodes({ nodes, edges, centerId: 'b', level: 'table' })
  const widths = new Set([...positions.values()].map(item => item.width))
  assert.equal(widths.size, 1, '同一层级内节点宽必须一致')
  assert.equal([...widths][0], COLUMN_WIDTH.table)
})

test('字段级节点高按行数增长，但宽度同样固定', () => {
  const many = Array.from({ length: 14 }, (_, i) => ({ name: `field_${i}`, type: 'VARCHAR' }))
  const nodes = [{ id: 'a', objectId: 1, name: 'ods', table: 'ods', fields: many }, { id: 'b', objectId: 2, name: 'dwd', table: 'dwd', fields: [] }]
  const { positions } = layoutNodes({ nodes, edges: [edge('a', 'b', 'e1')], centerId: 'a', level: 'field' })
  assert.equal(positions.get('a').width, COLUMN_WIDTH.field)
  assert.ok(positions.get('a').height > positions.get('b').height, '字段多的节点应更高')
  assert.equal(positions.get('a').height, 40 + many.length * 22 + 12)
})

test('单元测试覆盖 signedColumns/hopDistances 的符号语义，中心为 0', () => {
  const edges = [edge('up', 'center', 'e1'), edge('center', 'down', 'e2')]
  const columns = signedColumns(edges, 'center')
  assert.equal(columns.get('center'), 0)
  assert.equal(columns.get('up'), -1)
  assert.equal(columns.get('down'), 1)
  const hops = hopDistances(edges, 'center')
  assert.equal(hops.get('center'), 0)
  assert.equal(hops.get('up'), 1)
  assert.equal(hops.get('down'), 1)
})

/**
 * 标签定位：中点只在相邻列成立，跨列时会落到中途节点上。
 * 这里直接用布局算出的坐标验证「锚点必在走廊内、且不在任何节点带内」。
 */
test('边标签锚点在走廊内，不落在任何节点上（含跨列边）', () => {
  const nodes = [table('ods', 'ods_sale_order'), table('dwd', 'dwd_sale_order_detail'), table('dws', 'dws_sale_channel_month'), table('ads', 'ads_sale_dashboard')]
  const edges = [
    edge('ods', 'dwd', 'e1'),
    edge('dwd', 'dws', 'e2'),
    edge('dws', 'ads', 'e3'),
    edge('ods', 'ads', 'e4') // ODS 直连 ADS：跨两列
  ]
  const { positions, columns } = layoutNodes({ nodes, edges, centerId: 'dwd', level: 'table' })
  // 确认这条边确实是跨列的，否则用例没测到东西
  assert.ok(Math.abs(columns.get('ads') - columns.get('ods')) > 1, '跨列边未成立，用例失效')

  for (const level of ['table', 'field']) {
    const layout = layoutNodes({ nodes, edges, centerId: 'dwd', level })
    for (const item of edges) {
      const from = layout.positions.get(item.from)
      const to = layout.positions.get(item.to)
      // vue-flow 传给边组件的坐标：源点是最右边缘，目标点是最左边缘
      const sourceX = from.x + from.width
      const targetX = to.x
      const anchor = corridorAnchor({ sourceX, targetX, level })
      const offending = [...layout.positions.entries()].filter(([, box]) => anchor > box.x && anchor < box.x + box.width)
      assert.deepEqual(offending.map(([id]) => id), [], `${level} 级 ${item.from} → ${item.to} 的标签锚点 ${anchor} 落在节点内`)
    }
  }
})

test('相邻列的标签锚点与旧的中点算法一致，不改动现有观感', () => {
  const nodes = [table('a', 'ods_x'), table('b', 'dwd_x')]
  const { positions } = layoutNodes({ nodes, edges: [edge('a', 'b', 'e1')], centerId: 'b', level: 'table' })
  const sourceX = positions.get('a').x + positions.get('a').width
  const targetX = positions.get('b').x
  const legacy = (sourceX + targetX) / 2
  const anchor = corridorAnchor({ sourceX, targetX, level: 'table' })
  assert.ok(Math.abs(anchor - legacy) < 0.001, `相邻列锚点偏移：${anchor} vs ${legacy}`)
})

test('跨列边的标签退回源侧走廊，而不是源目标中点', () => {
  const nodes = [table('a', 'ods'), table('b', 'dwd'), table('c', 'dws'), table('d', 'ads')]
  // dwd 为中心：ods=-1、dws=+1、ads=+2。ods→dws 是跨过中心列的直连边（跳层加工）
  const edges = [edge('a', 'b', 'e1'), edge('b', 'c', 'e2'), edge('c', 'd', 'e3'), edge('a', 'c', 'e4')]
  const { positions, columns } = layoutNodes({ nodes, edges, centerId: 'b', level: 'table' })
  assert.equal(columns.get('a'), -1)
  assert.equal(columns.get('c'), 1)
  const sourceX = positions.get('a').x + positions.get('a').width
  const targetX = positions.get('c').x
  const anchor = corridorAnchor({ sourceX, targetX, level: 'table' })
  assert.equal(anchor, sourceX + CORRIDOR.table / 2)
  assert.notEqual(anchor, (sourceX + targetX) / 2, '跨列时不应退回中点')
  // 旧算法的中点确实压在中心节点上，说明这条用例覆盖了真实缺陷
  const legacy = (sourceX + targetX) / 2
  const center = positions.get('b')
  assert.ok(legacy > center.x && legacy < center.x + center.width, `旧中点 ${legacy} 未落在中心节点上，用例没覆盖缺陷`)
})

/**
 * 表级端口固定在节点中心，同一源表的所有出边 sourceX/sourceY 完全相同，
 * 只做横向锚定会让标签一字不差地叠在一起。用例把「逐层错开」固化下来。
 */
test('同一源表的多条表级标签按出边序号向上错开', () => {
  const sourceY = 400
  const ys = [0, 1, 2].map(i => tableLabelY(sourceY, i))
  assert.equal(ys[0], sourceY - TABLE_LABEL_LIFT)
  assert.equal(ys[1], sourceY - TABLE_LABEL_LIFT - TABLE_LABEL_STACK)
  assert.equal(new Set(ys).size, 3, '三条出边的标签必须落在不同高度')
})

test('表级标签预留高度按最大出边数增长，最上层的标签不会被画布上沿裁掉', () => {
  const oneEdge = [edge('a', 'b', 'e1')]
  const threeEdges = [edge('a', 'b', 'e1'), edge('a', 'c', 'e2'), edge('a', 'd', 'e3')]
  assert.equal(labelHeadroom(oneEdge), TABLE_LABEL_LIFT)
  assert.equal(labelHeadroom(threeEdges), TABLE_LABEL_LIFT + 2 * TABLE_LABEL_STACK)
  // 预留高度必须覆盖最深的一组：否则最上面的标签会被画布上沿裁掉
  assert.equal(labelHeadroom([]), TABLE_LABEL_LIFT, '没有边时也要保留基础抬升')
})

/**
 * 同列边（源与目标在同一列）：目标左边缘 + 节点宽 恰好等于源右边缘，两者之间没有走廊。
 * 旧实现按「目标在左」处理，锚点落进源节点自身，实测压住 130px。
 */
test('同列边的标签锚点绕到本列右侧走廊，不落进任何节点', () => {
  const width = COLUMN_WIDTH.table
  const corridor = CORRIDOR.table
  // 同一列的上下两个节点：源右边缘与「目标左边缘 + 宽」重合
  const sourceX = 340
  const targetX = 340
  const anchor = corridorAnchor({ sourceX, targetX, level: 'table' })
  assert.equal(anchor, sourceX + corridor / 2, '同列时应走右侧走廊')
  assert.ok(anchor > sourceX, '锚点必须在源节点右边缘之外')
  assert.ok(anchor < sourceX + corridor, '锚点必须在走廊范围内')
})

test('反向边的标签锚点落在目标与源之间的走廊，而不是节点内', () => {
  const width = COLUMN_WIDTH.table
  const corridor = CORRIDOR.table
  // 目标在左一列：targetX=340，sourceX=340+width+corridor=680
  const targetX = 340
  const sourceX = 340 + width + corridor
  const anchor = corridorAnchor({ sourceX, targetX, level: 'table' })
  assert.equal(anchor, sourceX - corridor / 2)
  // 必须落在 [targetX + width, sourceX] 这条走廊内，不碰任何节点
  assert.ok(anchor > targetX + width, '锚点不得压到目标节点')
  assert.ok(anchor < sourceX, '锚点不得压到源节点')
})

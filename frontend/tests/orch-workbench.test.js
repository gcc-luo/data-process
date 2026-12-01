import test from 'node:test'
import assert from 'node:assert/strict'
import { describeExecutionEngine, routeConnections, visibleNodeShift } from '../src/orch-workbench.js'

test('execution engine labels distinguish Camel from compatibility mode', () => {
  assert.equal(describeExecutionEngine('CAMEL_ROUTE').label, 'Apache Camel')
  assert.equal(describeExecutionEngine('UNSUPPORTED', '节点启用了重试；Camel 路径暂不支持').label, '暂不支持')
  assert.equal(describeExecutionEngine('UNSUPPORTED', '节点启用了重试；Camel 路径暂不支持').detail, '节点启用了重试；Camel 路径暂不支持')
  assert.equal(describeExecutionEngine(null).label, '尚未校验')
})

test('data flow lists the actual edges and branch port names without inventing a route', () => {
  const definition = { nodes: [
    { id: 's', name: '来源', component: 'source.mysql' },
    { id: 'b', name: '分流', component: 'control.branch', config: { rules: [{ key: 'high', label: '大额' }], defaultKey: 'low' } },
    { id: 'k', name: '目标', component: 'sink.mysql' }
  ], edges: [
    { id: 'e1', from: 's', fromPort: 'out', to: 'b', toPort: 'in', kind: 'DATA' },
    { id: 'e2', from: 'b', fromPort: 'high', to: 'k', toPort: 'in', kind: 'DATA' }
  ] }
  assert.deepEqual(routeConnections(definition), [
    { id: 'e1', from: '来源', port: '', to: '分流', kind: 'DATA' },
    { id: 'e2', from: '分流', port: '大额', to: '目标', kind: 'DATA' }
  ])
})



test('keeps a clipped node visible without changing zoom', () => {
  const canvas = { left: 0, top: 0, right: 500, bottom: 400 }
  assert.deepEqual(visibleNodeShift(canvas, { left: 420, right: 620, top: 100, bottom: 180 }), { x: -136, y: 0 })
  assert.deepEqual(visibleNodeShift(canvas, { left: 30, right: 200, top: 20, bottom: 120 }), { x: 0, y: 0 })
  assert.deepEqual(visibleNodeShift(canvas, { left: -10, right: 200, top: 350, bottom: 440 }), { x: 26, y: -56 })
})

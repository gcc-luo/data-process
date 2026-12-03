import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  extractSqlParams,
  flattenUnionNodes,
  resolveDatasetMode,
  nextNodeKey,
  findUnionNode,
  removeUnionNode,
  mergeDiscoveredFields,
} from '../src/bi/bi-dataset-model.js'
import { biDatasetApi } from '../src/bi/bi-dataset-api.js'
import { menuIconPaths, menuIconOptions } from '../src/menu-icons.js'

test('extractSqlParams extracts unique ${param} names in appearance order and handles null/empty SQL', () => {
  assert.deepEqual(extractSqlParams(null), [])
  assert.deepEqual(extractSqlParams(undefined), [])
  assert.deepEqual(extractSqlParams(''), [])
  assert.deepEqual(extractSqlParams('SELECT 1'), [])

  const sql = `
    SELECT *
    FROM orders
    WHERE order_date >= \${start_date}
      AND region = \${region}
      AND created_at >= \${start_date}
      AND tenant_id = \${_tenant2}
  `
  assert.deepEqual(extractSqlParams(sql), ['start_date', 'region', '_tenant2'])
})

test('flattenUnionNodes, resolveDatasetMode, nextNodeKey, findUnionNode, and removeUnionNode handle tree operations', () => {
  assert.deepEqual(flattenUnionNodes(null), [])
  assert.equal(resolveDatasetMode(null), 'SINGLE_SOURCE')
  assert.equal(findUnionNode(null, 'n_1'), null)
  assert.equal(removeUnionNode(null, 'n_1'), null)
  assert.equal(nextNodeKey(null), 'n_1')

  const tree = {
    nodeKey: 'n_1',
    sourceId: 1,
    tableType: 'DB',
    tableName: 'orders',
    alias: 't1',
    children: [
      {
        nodeKey: 'n_2',
        sourceId: 2,
        tableType: 'DB',
        tableName: 'customers',
        alias: 't2',
        joinType: 'LEFT',
        children: [
          {
            nodeKey: 'n_4',
            sourceId: 2,
            tableType: 'SQL',
            sqlText: 'SELECT id FROM vip',
            alias: 't4',
            joinType: 'INNER',
            children: [],
          },
        ],
      },
      {
        nodeKey: 'n_3',
        sourceId: 1,
        tableType: 'DB',
        tableName: 'order_items',
        alias: 't3',
        joinType: 'LEFT',
        children: [],
      },
    ],
  }

  assert.deepEqual(
    flattenUnionNodes(tree).map(n => n.nodeKey),
    ['n_1', 'n_2', 'n_4', 'n_3']
  )
  assert.equal(resolveDatasetMode(tree), 'FEDERATED')
  assert.equal(nextNodeKey(tree), 'n_5')
  assert.equal(findUnionNode(tree, 'n_4')?.alias, 't4')
  assert.equal(findUnionNode(tree, 'missing'), null)

  // Removing root returns null
  assert.equal(removeUnionNode(tree, 'n_1'), null)

  // Removing child node preserves siblings and updates resolveDatasetMode without mutating original
  const afterRemove = removeUnionNode(tree, 'n_2')
  assert.deepEqual(
    flattenUnionNodes(afterRemove).map(n => n.nodeKey),
    ['n_1', 'n_3']
  )
  assert.equal(resolveDatasetMode(afterRemove), 'SINGLE_SOURCE')
  assert.equal(flattenUnionNodes(tree).length, 4)
})

test('mergeDiscoveredFields avoids duplicates on node, preserves displayName, and disambiguates collisions across tables', () => {
  const existing = [
    {
      id: 101,
      tableNodeKey: 'n_1',
      originName: 'id',
      displayName: '订单ID',
      dataType: 'NUMBER',
      fieldGroup: 'MEASURE',
      isCalculated: false,
      expression: null,
      checked: true,
      sortOrder: 0,
    },
    {
      id: 102,
      tableNodeKey: 'n_1',
      originName: 'name',
      displayName: 'name',
      dataType: 'TEXT',
      fieldGroup: 'DIMENSION',
      isCalculated: false,
      expression: null,
      checked: false,
      sortOrder: 1,
    },
  ]

  // Re-syncing n_1 should not duplicate existing 'id' (even case-insensitively) or 'name', and preserves displayName
  const syncedN1 = mergeDiscoveredFields(existing, 'n_1', [
    { originName: 'ID', displayName: 'ID_NEW', dataType: 'NUMBER', fieldGroup: 'MEASURE' },
    { originName: 'name', displayName: '名称', dataType: 'TEXT', fieldGroup: 'DIMENSION' },
    { originName: 'amount', displayName: '金额', dataType: 'NUMBER', fieldGroup: 'MEASURE' },
  ])
  assert.equal(syncedN1.length, 3)
  assert.equal(syncedN1[0].displayName, '订单ID')
  assert.equal(syncedN1[1].displayName, 'name')
  assert.equal(syncedN1[1].checked, false)
  assert.deepEqual(
    {
      tableNodeKey: syncedN1[2].tableNodeKey,
      originName: syncedN1[2].originName,
      displayName: syncedN1[2].displayName,
      sortOrder: syncedN1[2].sortOrder,
    },
    {
      tableNodeKey: 'n_1',
      originName: 'amount',
      displayName: '金额',
      sortOrder: 2,
    }
  )

  // Merging n_2 with colliding 'name' should disambiguate to 'name_2', and a third table to 'name_3'
  const syncedN2 = mergeDiscoveredFields(syncedN1, 'n_2', [
    { originName: 'name', displayName: 'name', dataType: 'TEXT', fieldGroup: 'DIMENSION' },
    { originName: 'city', displayName: '城市', dataType: 'TEXT', fieldGroup: 'DIMENSION' },
  ])
  assert.equal(syncedN2.length, 5)
  assert.equal(syncedN2[3].tableNodeKey, 'n_2')
  assert.equal(syncedN2[3].originName, 'name')
  assert.equal(syncedN2[3].displayName, 'name_2')
  assert.equal(syncedN2[4].displayName, '城市')

  const syncedN3 = mergeDiscoveredFields(syncedN2, 'n_3', [
    { originName: 'name', displayName: 'name', dataType: 'TEXT', fieldGroup: 'DIMENSION' },
  ])
  assert.equal(syncedN3[5].displayName, 'name_3')
})

test('biDatasetApi exposes all 15 methods and menu icons include bi and biDataset', () => {
  const expectedMethods = [
    'tree',
    'createFolder',
    'updateFolder',
    'deleteFolder',
    'sources',
    'tables',
    'columns',
    'get',
    'create',
    'update',
    'remove',
    'syncFields',
    'preview',
    'parseSqlFields',
    'validateCalcField',
  ]
  for (const method of expectedMethods) {
    assert.equal(typeof biDatasetApi[method], 'function', `Expected biDatasetApi.${method} to be a function`)
  }
  assert.ok(menuIconPaths.bi)
  assert.ok(menuIconPaths.biDataset)
  assert.equal(menuIconOptions.find(o => o.key === 'bi')?.label, 'BI报表')
  assert.equal(menuIconOptions.find(o => o.key === 'biDataset')?.label, '数据集')
})

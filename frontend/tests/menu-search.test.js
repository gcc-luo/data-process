import { test } from 'node:test'
import { strict as assert } from 'node:assert'
import { buildSearchPages, highlightTitle, pageKey, searchPages } from '../src/menu-search.js'

const menus = [
  { label: '首页', component: 'home', icon: 'home-path' },
  {
    label: '数据资产',
    component: 'assets',
    icon: 'assets-path',
    children: [
      { label: '数据字典', component: 'assets/dictionary', icon: 'dict-path' },
      { label: '数据源', component: 'assets/sources', icon: 'source-path' },
      { label: '数据对象', component: 'assets/objects', icon: 'object-path' },
    ],
  },
  {
    label: '系统管理',
    component: 'system',
    children: [{ label: '用户管理', component: 'system/users' }],
  },
]

test('builds flat searchable pages including top-level and child pages', () => {
  const pages = buildSearchPages(menus)
  assert.deepEqual(pages.map(page => `${page.section}:${page.child || ''}`), ['home:', 'assets:dictionary', 'assets:sources', 'assets:objects', 'system:users'])
  const dict = pages.find(page => page.section === 'assets' && page.child === 'dictionary')
  assert.equal(dict.chain, '工作空间 / 数据资产')
  assert.equal(dict.icon, 'dict-path')
  assert.equal(pages[0].child, null)
  assert.equal(pages[0].icon, 'home-path')
  assert.equal(pageKey('bi/screens'), 'screens')
  assert.equal(pageKey('home'), 'home')
})

test('returns all accessible pages in menu order when keyword is empty', () => {
  const pages = buildSearchPages(menus)
  const results = searchPages(pages, '   ')
  assert.deepEqual(results.map(page => page.title), ['首页', '数据字典', '数据源', '数据对象', '用户管理'])
})

test('matches all space-separated keywords across title and module chain', () => {
  const pages = buildSearchPages(menus)
  const results = searchPages(pages, '资产 源')
  assert.deepEqual(results.map(page => page.title), ['数据源'])
})

test('ranks title prefix matches first and shorter titles before longer ones', () => {
  const pages = buildSearchPages(menus)
  const results = searchPages(pages, '数据')
  assert.deepEqual(results.map(page => page.title), ['数据源', '数据字典', '数据对象'])
})

test('matches module chain when page title does not contain the keyword', () => {
  const pages = buildSearchPages(menus)
  assert.deepEqual(searchPages(pages, '系统').map(page => page.title), ['用户管理'])
  assert.deepEqual(searchPages(pages, '工作空间').map(page => page.title), ['首页', '数据源', '数据字典', '数据对象', '用户管理'])
})

test('highlights every keyword occurrence inside the title', () => {
  const parts = highlightTitle('数据字典', '字典 数据')
  assert.deepEqual(parts, [{ text: '数据字典', hit: true }])
  const mixed = highlightTitle('用户管理', '用户')
  assert.deepEqual(mixed, [{ text: '用户', hit: true }, { text: '管理', hit: false }])
  assert.deepEqual(highlightTitle('首页', '  '), [{ text: '首页', hit: false }])
})

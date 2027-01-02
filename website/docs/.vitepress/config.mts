import { defineConfig, type DefaultTheme } from 'vitepress'
import fs from 'node:fs'
import path from 'node:path'
import { withMermaid } from 'vitepress-plugin-mermaid'

const DOCS = path.resolve(__dirname, '..')
const BASE = '/data-process/'
const REPO = 'https://github.com/gcc-luo/data-process'

/** 用户手册各章节：目录 → 标题，顺序即侧边栏顺序 */
const MANUAL: [string, string][] = [
  ['guide', '入门指南'],
  ['home', '首页工作台'],
  ['assets', '数据资产'],
  ['processing', '数据处理'],
  ['service', '数据服务'],
  ['bi', 'BI 分析'],
  ['askdata', '智能问数'],
  ['agent', 'AI 助手'],
  ['system', '系统管理'],
  ['faq', '常见问题']
]

/** 部署指南章节 */
const DEPLOY: [string, string][] = [
  ['', '部署与运维']
]

/** 读取页面 frontmatter 的 order / title（没有 title 时取一级标题） */
function pageMeta(file: string) {
  const src = fs.readFileSync(file, 'utf-8').replace(/^\uFEFF/, '')
  const fm = src.match(/^---\r?\n([\s\S]*?)\r?\n---/)
  const get = (k: string) =>
    fm?.[1].match(new RegExp(`^${k}:\\s*(.+)$`, 'm'))?.[1].trim().replace(/^['"]|['"]$/g, '')
  const h1 = src.match(/^#\s+(.+)$/m)?.[1].trim()
  return {
    order: Number(get('order') ?? 999),
    title: get('title') ?? h1 ?? path.basename(file, '.md')
  }
}

/** 按目录生成一个侧边栏分组：index.md 排第一，其余按 frontmatter order 排序 */
function group(root: string, dir: string, text: string, collapsed: boolean): DefaultTheme.SidebarItem | null {
  const abs = dir ? path.join(DOCS, root, dir) : path.join(DOCS, root)
  if (!fs.existsSync(abs)) return null
  const prefix = dir ? `/${root}/${dir}` : `/${root}`
  const items = fs.readdirSync(abs)
    .filter((f) => f.endsWith('.md'))
    .map((f) => ({ f, ...pageMeta(path.join(abs, f)) }))
    .sort((a, b) => (a.f === 'index.md' ? -1 : b.f === 'index.md' ? 1 : a.order - b.order))
    .map(({ f, title }) => ({
      text: f === 'index.md' && title === text ? '概述' : title,
      link: `${prefix}/${f === 'index.md' ? '' : f.replace(/\.md$/, '')}`
    }))
  return { text, items, collapsed }
}

const sidebarOf = (root: string, sections: [string, string][]) =>
  sections
    .map(([dir, text], i) => group(root, dir, text, i > 0))
    .filter((g): g is DefaultTheme.SidebarItem => !!g)

export default withMermaid(defineConfig({
  lang: 'zh-CN',
  title: '数据治理平台',
  description: '真正 100% 开源、无功能限制的数据治理与集成平台：统一管理数据资产、编排数据处理任务、发布数据 API，并通过 BI 仪表板、数据大屏和智能问数使用数据，Apache-2.0 免费商用。',
  base: BASE,
  cleanUrls: true,
  lastUpdated: true,
  sitemap: { hostname: 'https://gcc-luo.github.io/data-process/' },
  head: [
    ['link', { rel: 'icon', href: `${BASE}logo.svg` }],
    ['meta', { property: 'og:type', content: 'website' }],
    ['meta', { property: 'og:site_name', content: '数据治理平台' }],
    ['meta', { property: 'og:title', content: '数据治理平台 - 在线用户手册' }],
    ['meta', { property: 'og:description', content: '真正 100% 开源、无功能限制的数据治理与集成平台，全部源码开放，Apache-2.0 免费商用。' }],
    ['meta', { property: 'og:image', content: 'https://gcc-luo.github.io/data-process/images/00-home.png' }]
  ],
  markdown: {
    image: { lazyLoading: true }
  },
  themeConfig: {
    logo: '/logo.svg',
    nav: [
      { text: '首页', link: '/' },
      { text: '用户手册', link: '/manual/guide/', activeMatch: '^/manual/' },
      { text: '核心流程', link: '/manual/guide/flows' },
      { text: '部署指南', link: '/deploy/', activeMatch: '^/deploy/' },
      { text: 'GitHub 源码', link: REPO }
    ],
    sidebar: {
      '/manual/': sidebarOf('manual', MANUAL),
      '/deploy/': sidebarOf('deploy', DEPLOY)
    },
    socialLinks: [{ icon: 'github', link: REPO }],
    outline: { level: [2, 3], label: '本页目录' },
    search: {
      provider: 'local',
      options: {
        translations: {
          button: { buttonText: '搜索', buttonAriaLabel: '搜索' },
          modal: {
            noResultsText: '没有找到相关结果',
            resetButtonTitle: '清除查询',
            footer: { selectText: '选择', navigateText: '切换', closeText: '关闭' }
          }
        }
      }
    },
    editLink: {
      pattern: `${REPO}/edit/main/website/docs/:path`,
      text: '在 GitHub 上编辑此页'
    },
    lastUpdated: { text: '最后更新' },
    docFooter: { prev: '上一页', next: '下一页' },
    darkModeSwitchLabel: '外观',
    lightModeSwitchTitle: '切换到浅色模式',
    darkModeSwitchTitle: '切换到深色模式',
    sidebarMenuLabel: '菜单',
    returnToTopLabel: '回到顶部',
    notFound: {
      title: '页面不存在',
      quote: '你访问的页面不存在或已被移动。',
      linkText: '返回首页'
    },
    footer: {
      message: '真正 100% 开源、无功能限制 · 基于 Apache-2.0 协议免费商用',
      copyright: 'Copyright © 2026 数据治理平台'
    }
  },
  mermaid: {
    fontFamily: '-apple-system, BlinkMacSystemFont, "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", "Noto Sans CJK SC", sans-serif',
    flowchart: { htmlLabels: true, curve: 'basis', wrappingWidth: 480, padding: 12 }
  }
}))

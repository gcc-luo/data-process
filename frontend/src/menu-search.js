/** 菜单搜索：把平台菜单拍平成可搜索页面，支持按页面名称、所属模块/分组的
 * 多关键字（空格分隔，需全部命中）匹配与命中高亮，交互与柠檬 ERP 菜单搜索一致。
 */

export const RESULT_MAX = 50

/** 子菜单组件标识去掉路径前缀，如 'bi/screens' -> 'screens'。 */
export function pageKey(component) {
  const value = String(component || '')
  const index = value.indexOf('/')
  return index >= 0 ? value.slice(index + 1) : value
}

/** 把树形菜单拍平成页面列表，附带「工作空间 / 模块」路径用于展示和匹配。 */
export function buildSearchPages(menus = []) {
  const pages = []
  for (const item of menus) {
    if (!item || item.disabled) continue
    const section = item.component
    if (!section) continue
    const children = Array.isArray(item.children) ? item.children.filter(child => child && child.component) : []
    if (children.length) {
      for (const child of children) {
        const childKey = pageKey(child.component)
        const chain = `工作空间 / ${item.label}`
        pages.push({
          section,
          child: childKey,
          title: child.label || childKey,
          chain,
          icon: child.icon || item.icon,
          search: `${child.label || ''} ${chain}`.toLowerCase(),
        })
      }
    } else {
      const chain = '工作空间'
      pages.push({
        section,
        child: null,
        title: item.label || section,
        chain,
        icon: item.icon,
        search: `${item.label || ''} ${chain}`.toLowerCase(),
      })
    }
  }
  return pages
}

function wordsOf(keyword) {
  return String(keyword || '').trim().toLowerCase().split(/\s+/).filter(Boolean)
}

/**
 * 匹配页面：没有关键字时按菜单顺序返回全部可访问页面；
 * 有关键字时多关键字需全部命中，名称开头命中权重 3、名称包含权重 2，
 * 按得分降序、名称长度升序排列，最多返回 RESULT_MAX 条。
 */
export function searchPages(pages, keyword, limit = RESULT_MAX) {
  const words = wordsOf(keyword)
  if (!words.length) return pages.slice(0, limit)
  return pages
    .filter(page => words.every(word => page.search.includes(word)))
    .map(page => {
      const title = page.title.toLowerCase()
      const score = words.reduce((sum, word) => sum + (title.startsWith(word) ? 3 : title.includes(word) ? 2 : 0), 0)
      return { page, score }
    })
    .sort((a, b) => b.score - a.score || a.page.title.length - b.page.title.length)
    .slice(0, limit)
    .map(entry => entry.page)
}

/** 把标题按关键字切分成片段，命中的片段标记 hit=true 用于高亮。 */
export function highlightTitle(title, keyword) {
  const text = String(title || '')
  const words = wordsOf(keyword)
  if (!words.length || !text) return [{ text, hit: false }]
  const hits = new Array(text.length).fill(false)
  const lower = text.toLowerCase()
  for (const word of words) {
    let index = lower.indexOf(word)
    while (index >= 0) {
      hits.fill(true, index, index + word.length)
      index = lower.indexOf(word, index + word.length)
    }
  }
  const parts = []
  for (let i = 0; i < text.length; i++) {
    const last = parts[parts.length - 1]
    if (last && last.hit === hits[i]) last.text += text[i]
    else parts.push({ text: text[i], hit: hits[i] })
  }
  return parts
}

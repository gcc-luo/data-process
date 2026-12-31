const ESC = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }

export function escapeHtml(text) {
  return String(text ?? '').replace(/[&<>"']/g, ch => ESC[ch])
}

const formatInline = line =>
  line
    .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
    .replace(/\*([^*\n]+)\*/g, '<em>$1</em>')
    .replace(/~~([^~\n]+)~~/g, '<del>$1</del>')

/** Split a table row into cells (linear scan; supports escaped \| and optional outer pipes). */
function splitRow(line) {
  let s = line.trim()
  if (s.startsWith('|')) s = s.slice(1)
  const cells = []
  let cur = ''
  for (let i = 0; i < s.length; i += 1) {
    const ch = s[i]
    if (ch === '\\' && s[i + 1] === '|') {
      cur += '|'
      i += 1
    } else if (ch === '|') {
      cells.push(cur.trim())
      cur = ''
    } else {
      cur += ch
    }
  }
  // trailing text after the last pipe is a cell only when the row did not end with a pipe
  if (cur.trim() !== '' || !s.endsWith('|')) cells.push(cur.trim())
  return cells
}

function isTableRow(line) {
  return line.includes('|') && !/^\u0000CB\d+\u0000$/.test(line.trim())
}

function parseAlignRow(line) {
  if (!line.includes('-') || !line.includes('|') && !/^\s*:?-+:?\s*$/.test(line)) return null
  const cells = splitRow(line)
  if (!cells.length) return null
  const aligns = []
  for (const cell of cells) {
    if (!/^:?-+:?$/.test(cell)) return null
    const left = cell.startsWith(':')
    const right = cell.endsWith(':')
    aligns.push(left && right ? 'center' : right ? 'right' : left ? 'left' : '')
  }
  return aligns
}

/** 去除行内标记后用于数值列判断。 */
function plainCellText(text) {
  return String(text ?? '')
    .replace(/\u0000(?:CB|IC)\d+\u0000/g, '')
    .replace(/\*\*|\*|~~|`/g, '')
    .trim()
}

const NUMERIC_RE = /^[+\-−]?[¥￥$€]?\d[\d,]*(?:\.\d+)?(?:\s*(?:%|％|万|亿|千|百|次|个|条|行|天|秒|小时|分钟|人|元|年))?$/

function isNumericCell(text) {
  const s = plainCellText(text)
  if (!s) return false
  // 日期（2026-12-31 / 2026/12/31 / 2026年12月）不按数值列右对齐
  if (/^\d{4}\s*[-/年]/.test(s)) return false
  return NUMERIC_RE.test(s)
}

function detectNumericColumns(rows, cols) {
  const flags = new Array(cols).fill(false)
  for (let c = 0; c < cols; c += 1) {
    let seen = 0
    let numeric = true
    for (const row of rows) {
      const cell = plainCellText(row[c])
      if (!cell) continue
      seen += 1
      if (!isNumericCell(cell)) {
        numeric = false
        break
      }
    }
    flags[c] = seen > 0 && numeric
  }
  return flags
}

function renderCell(tag, text, align, numeric) {
  const cls = numeric ? ' class="is-num"' : ''
  const style = align ? ` style="text-align:${align}"` : ''
  return `<${tag}${cls}${style}>${formatInline(text)}</${tag}>`
}

function renderTable(header, aligns, rows) {
  const cols = header.length
  const numericCols = detectNumericColumns(rows, cols)
  const head = header.map((h, i) => renderCell('th', h, aligns[i], numericCols[i])).join('')
  const body = rows
    .map(r => {
      const cells = []
      for (let i = 0; i < cols; i += 1) cells.push(renderCell('td', r[i] ?? '', aligns[i], numericCols[i]))
      return `<tr>${cells.join('')}</tr>`
    })
    .join('')
  return `<div class="md-table-wrap"><table class="md-table"><thead><tr>${head}</tr></thead><tbody>${body}</tbody></table></div>`
}

/** 解析列表项标记：支持无序（- * +）、有序（1. / 1)）、缩进嵌套与任务列表。 */
function parseListMarker(line) {
  const m = line.match(/^(\s*)([-*+]|\d+[.)])\s+(.*)$/)
  if (!m) return null
  const indent = m[1].replace(/\t/g, '  ').length
  const bullet = m[2]
  const ordered = /\d/.test(bullet)
  const start = ordered ? Number.parseInt(bullet, 10) : 1
  let text = m[3]
  let checked = null
  if (!ordered) {
    const task = text.match(/^\[([ xX])\]\s+(.*)$/)
    if (task) {
      checked = task[1].toLowerCase() === 'x'
      text = task[2]
    }
  }
  return { indent, ordered, start, text, checked }
}

function renderListItems(node, depth) {
  if (node.kind !== 'list') return ''
  const tag = node.ordered ? 'ol' : 'ul'
  const cls = ['md-list', node.ordered ? 'md-ol' : 'md-ul']
  if (depth > 0) cls.push('md-list-nested')
  let attrs = ` class="${cls.join(' ')}"`
  if (node.ordered) {
    if (node.start && node.start !== 1) {
      attrs += ` start="${node.start}" style="counter-reset: md-ol ${node.start - 1}"`
    }
  }
  const items = node.children
    .map(li => {
      const taskCls = li.checked === null ? '' : ' md-task'
      const check = li.checked === null
        ? ''
        : `<span class="md-check${li.checked ? ' is-on' : ''}" aria-hidden="true"></span>`
      const nested = li.children.map(child => renderListItems(child, depth + 1)).join('')
      return `<li class="md-li${taskCls}">${check}${formatInline(li.text)}${nested}</li>`
    })
    .join('')
  return `<${tag}${attrs}>${items}</${tag}>`
}

/** 把连续列表项按缩进组装成嵌套树后渲染。 */
function renderListBlock(items) {
  const root = { children: [] }
  const stack = [{ indent: -1, node: root }]
  for (const item of items) {
    while (stack.length > 1 && item.indent <= stack[stack.length - 1].indent) stack.pop()
    const parent = stack[stack.length - 1].node
    let group = parent.children[parent.children.length - 1]
    if (!group || group.kind !== 'list' || group.ordered !== item.ordered || group.indent !== item.indent) {
      group = { kind: 'list', ordered: item.ordered, start: item.start, indent: item.indent, children: [] }
      parent.children.push(group)
    }
    const li = { kind: 'item', text: item.text, checked: item.checked, children: [] }
    group.children.push(li)
    stack.push({ indent: item.indent, node: li })
  }
  return root.children.map(node => renderListItems(node, 0)).join('')
}

function renderCodeBlock(lang, codeBody) {
  const label = lang || '代码'
  return `<div class="md-code-wrap"><div class="md-code-bar"><span class="md-code-lang">${escapeHtml(label)}</span><button type="button" class="md-code-copy">复制</button></div><pre class="md-code-block"><code>${codeBody}</code></pre></div>`
}

/**
 * Safe escaped Markdown renderer (pure function).
 * Strips NUL bytes, escapes HTML BEFORE introducing fixed allowlisted tags,
 * scans fenced code blocks linearly (no backtracking), supports GFM tables
 * (with numeric column detection), nested / ordered / task lists, headings,
 * blockquotes, horizontal rules and emphasis. No <a>/<img> are ever produced.
 */
export function renderSafeMarkdown(raw) {
  if (!raw) return ''
  const normalized = String(raw).replace(/\u0000/g, '').replace(/\r\n?/g, '\n')
  const codeBlocks = []
  const inlineCodes = []

  const parts = []
  let cursor = 0
  while (cursor < normalized.length) {
    const openIdx = normalized.indexOf('```', cursor)
    if (openIdx === -1) {
      parts.push(escapeHtml(normalized.slice(cursor)))
      break
    }
    if (openIdx > cursor) {
      parts.push(escapeHtml(normalized.slice(cursor, openIdx)))
    }
    const lineEnd = normalized.indexOf('\n', openIdx + 3)
    const headerEnd = lineEnd === -1 ? normalized.length : lineEnd
    const rawLang = normalized.slice(openIdx + 3, headerEnd).trim()
    const lang = /^[a-zA-Z0-9_-]{1,24}$/.test(rawLang) ? rawLang : ''
    const codeStart = lineEnd === -1 ? normalized.length : lineEnd + 1
    const closeIdx = normalized.indexOf('```', codeStart)
    if (closeIdx === -1) {
      parts.push(escapeHtml(normalized.slice(openIdx)))
      break
    }
    const codeBody = escapeHtml(normalized.slice(codeStart, closeIdx).replace(/\n$/, ''))
    const token = `\u0000CB${codeBlocks.length}\u0000`
    codeBlocks.push(renderCodeBlock(lang, codeBody))
    parts.push(`\n${token}\n`)
    cursor = closeIdx + 3
  }

  let text = parts.join('')
  text = text.replace(/`([^`\n]+)`/g, (_, code) => {
    const token = `\u0000IC${inlineCodes.length}\u0000`
    inlineCodes.push(`<code class="md-inline-code">${code}</code>`)
    return token
  })

  const lines = text.split('\n')
  const html = []
  let paraLines = []
  let quoteLines = []

  const flushPara = () => {
    if (!paraLines.length) return
    html.push(`<p class="md-p">${paraLines.map(formatInline).join('<br>')}</p>`)
    paraLines = []
  }

  const flushQuote = () => {
    if (!quoteLines.length) return
    const inner = quoteLines
      .filter(line => line.trim())
      .map(line => `<p class="md-quote-p">${formatInline(line)}</p>`)
      .join('')
    if (inner) html.push(`<blockquote class="md-quote">${inner}</blockquote>`)
    quoteLines = []
  }

  for (let i = 0; i < lines.length; i += 1) {
    const line = lines[i]
    const trimmed = line.trim()

    if (!trimmed) {
      flushPara()
      flushQuote()
      continue
    }

    if (/^\u0000CB\d+\u0000$/.test(trimmed)) {
      flushPara()
      flushQuote()
      html.push(trimmed)
      continue
    }

    const quoteMatch = line.match(/^\s*(?:&gt;)\s?(.*)$/)
    if (quoteMatch) {
      flushPara()
      quoteLines.push(quoteMatch[1])
      continue
    }
    flushQuote()

    if (/^(?:-{3,}|\*{3,}|_{3,})$/.test(trimmed)) {
      flushPara()
      html.push('<hr class="md-hr">')
      continue
    }

    if (isTableRow(trimmed) && i + 1 < lines.length) {
      const aligns = parseAlignRow(lines[i + 1])
      const header = aligns ? splitRow(trimmed) : null
      if (aligns && header && header.length === aligns.length) {
        flushPara()
        const rows = []
        let j = i + 2
        while (j < lines.length && lines[j].trim() && isTableRow(lines[j])) {
          rows.push(splitRow(lines[j]))
          j += 1
        }
        html.push(renderTable(header, aligns, rows))
        i = j - 1
        continue
      }
    }

    const headingMatch = trimmed.match(/^(#{1,6})\s+(.+?)\s*#*$/)
    if (headingMatch) {
      flushPara()
      const level = Math.min(headingMatch[1].length + 2, 5)
      html.push(`<h${level} class="md-heading">${formatInline(headingMatch[2])}</h${level}>`)
      continue
    }

    const marker = parseListMarker(line)
    if (marker) {
      flushPara()
      const items = [marker]
      let j = i + 1
      while (j < lines.length) {
        const nextLine = lines[j]
        if (!nextLine.trim()) break
        const nextMarker = parseListMarker(nextLine)
        if (!nextMarker) break
        items.push(nextMarker)
        j += 1
      }
      html.push(renderListBlock(items))
      i = j - 1
      continue
    }

    paraLines.push(trimmed)
  }
  flushPara()
  flushQuote()

  return html
    .join('')
    .replace(/\u0000(CB|IC)(\d+)\u0000/g, (_, kind, i) =>
      (kind === 'CB' ? codeBlocks : inlineCodes)[Number(i)] || '',
    )
}

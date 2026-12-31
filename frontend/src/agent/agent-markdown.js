const ESC = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }

export function escapeHtml(text) {
  return String(text ?? '').replace(/[&<>"']/g, ch => ESC[ch])
}

const formatInline = line =>
  line
    .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
    .replace(/\*([^*\n]+)\*/g, '<em>$1</em>')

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

function renderCell(tag, text, align) {
  const style = align ? ` style="text-align:${align}"` : ''
  return `<${tag}${style}>${formatInline(text)}</${tag}>`
}

function renderTable(header, aligns, rows) {
  const cols = header.length
  const head = header.map((h, i) => renderCell('th', h, aligns[i])).join('')
  const body = rows
    .map(r => {
      const cells = []
      for (let i = 0; i < cols; i += 1) cells.push(renderCell('td', r[i] ?? '', aligns[i]))
      return `<tr>${cells.join('')}</tr>`
    })
    .join('')
  return `<div class="md-table-wrap"><table class="md-table"><thead><tr>${head}</tr></thead><tbody>${body}</tbody></table></div>`
}

/**
 * Safe escaped Markdown renderer (pure function).
 * Strips NUL bytes, escapes HTML BEFORE introducing fixed allowlisted tags,
 * scans fenced code blocks linearly (no backtracking), supports GFM tables,
 * and restores all placeholders in a single pass. No <a>/<img> are ever produced.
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
    const langTag = lang ? `<span class="md-code-lang">${lang}</span>` : ''
    codeBlocks.push(`<pre class="md-code-block">${langTag}<code>${codeBody}</code></pre>`)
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
  let listType = null

  const closeList = () => {
    if (listType) {
      html.push(`</${listType}>`)
      listType = null
    }
  }

  for (let idx = 0; idx < lines.length; idx += 1) {
    const line = lines[idx]
    const trimmed = line.trim()
    if (!trimmed) {
      closeList()
      html.push('<div class="md-spacer"></div>')
      continue
    }
    if (/^\u0000CB\d+\u0000$/.test(trimmed)) {
      closeList()
      html.push(trimmed)
      continue
    }
    if (isTableRow(trimmed) && idx + 1 < lines.length) {
      const aligns = parseAlignRow(lines[idx + 1])
      const header = aligns ? splitRow(trimmed) : null
      if (aligns && header && header.length === aligns.length) {
        closeList()
        const rows = []
        let j = idx + 2
        while (j < lines.length && lines[j].trim() && isTableRow(lines[j])) {
          rows.push(splitRow(lines[j]))
          j += 1
        }
        html.push(renderTable(header, aligns, rows))
        idx = j - 1
        continue
      }
    }
    const headingMatch = trimmed.match(/^(#{1,4})\s+(.+)$/)
    if (headingMatch) {
      closeList()
      const level = Math.min(headingMatch[1].length + 2, 5)
      html.push(`<h${level} class="md-heading">${formatInline(headingMatch[2])}</h${level}>`)
      continue
    }
    const ulMatch = trimmed.match(/^[-*]\s+(.+)$/)
    if (ulMatch) {
      if (listType !== 'ul') {
        closeList()
        html.push('<ul class="md-list">')
        listType = 'ul'
      }
      html.push(`<li>${formatInline(ulMatch[1])}</li>`)
      continue
    }
    const olMatch = trimmed.match(/^\d+\.\s+(.+)$/)
    if (olMatch) {
      if (listType !== 'ol') {
        closeList()
        html.push('<ol class="md-list">')
        listType = 'ol'
      }
      html.push(`<li>${formatInline(olMatch[1])}</li>`)
      continue
    }
    const quoteMatch = trimmed.match(/^&gt;\s?(.*)$/)
    if (quoteMatch) {
      closeList()
      html.push(`<blockquote class="md-quote">${formatInline(quoteMatch[1])}</blockquote>`)
      continue
    }
    closeList()
    html.push(`<p class="md-p">${formatInline(line)}</p>`)
  }
  closeList()

  return html
    .join('')
    .replace(/\u0000(CB|IC)(\d+)\u0000/g, (_, kind, i) =>
      (kind === 'CB' ? codeBlocks : inlineCodes)[Number(i)] || '',
    )
}
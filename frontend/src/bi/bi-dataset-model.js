/** Pure model helpers for BI dataset SQL parameters, union trees, and field merging. */

const SQL_PARAM_REGEX = /\$\{([A-Za-z_][A-Za-z0-9_]*)\}/g

/** Extracts unique `${param}` placeholder names in order of first appearance. */
export function extractSqlParams(sql) {
  if (typeof sql !== 'string' || !sql) return []
  const seen = new Set()
  for (const match of sql.matchAll(SQL_PARAM_REGEX)) {
    seen.add(match[1])
  }
  return Array.from(seen)
}

/** Flattens a union node tree in depth-first pre-order. */
export function flattenUnionNodes(root) {
  if (!root) return []
  const nodes = []
  const visit = node => {
    if (!node) return
    nodes.push(node)
    if (Array.isArray(node.children)) {
      for (const child of node.children) visit(child)
    }
  }
  visit(root)
  return nodes
}

/** Resolves whether a union tree runs in SINGLE_SOURCE or FEDERATED mode. */
export function resolveDatasetMode(root) {
  const sourceIds = new Set()
  for (const node of flattenUnionNodes(root)) {
    if (node.sourceId != null && node.sourceId !== '') {
      sourceIds.add(String(node.sourceId).trim())
    }
  }
  return sourceIds.size > 1 ? 'FEDERATED' : 'SINGLE_SOURCE'
}

/** Allocates the next unique `n_<index>` node key not already present in the tree. */
export function nextNodeKey(root) {
  const used = new Set(flattenUnionNodes(root).map(node => node.nodeKey).filter(Boolean))
  let index = 1
  while (used.has(`n_${index}`)) index += 1
  return `n_${index}`
}

/** Finds a union node by `nodeKey`, or returns `null` if not found. */
export function findUnionNode(root, nodeKey) {
  if (!root || !nodeKey) return null
  for (const node of flattenUnionNodes(root)) {
    if (node.nodeKey === nodeKey) return node
  }
  return null
}

/** Immutably removes the node matching `targetKey` (and its subtree); returns `null` if root is removed. */
export function removeUnionNode(root, targetKey) {
  if (!root) return null
  if (root.nodeKey === targetKey) return null
  const children = Array.isArray(root.children)
    ? root.children.map(child => removeUnionNode(child, targetKey)).filter(Boolean)
    : []
  return { ...root, children }
}

function disambiguateDisplayName(baseName, usedDisplayNames) {
  if (!usedDisplayNames.has(baseName)) return baseName
  let suffix = 2
  while (usedDisplayNames.has(`${baseName}_${suffix}`)) suffix += 1
  return `${baseName}_${suffix}`
}

/**
 * Merges newly discovered columns for `nodeKey` into `existingFields` without
 * duplicating existing columns on that node, preserving existing display names,
 * and disambiguating display name collisions across tables (`name` -> `name_2`).
 */
export function mergeDiscoveredFields(existingFields, nodeKey, discoveredColumns) {
  const existing = Array.isArray(existingFields) ? [...existingFields] : []
  const existingOriginsForNode = new Set()
  const usedDisplayNames = new Set()
  let nextSort = 0

  for (const field of existing) {
    if (!field) continue
    if (field.displayName != null && String(field.displayName).trim()) {
      usedDisplayNames.add(String(field.displayName).trim())
    }
    if (!field.isCalculated && field.tableNodeKey === nodeKey && field.originName != null) {
      existingOriginsForNode.add(String(field.originName).trim().toLowerCase())
    }
    if (Number.isFinite(field.sortOrder) && field.sortOrder >= nextSort) {
      nextSort = field.sortOrder + 1
    }
  }

  if (!Array.isArray(discoveredColumns) || !nodeKey) return existing

  const added = []
  for (const col of discoveredColumns) {
    if (!col || col.isCalculated) continue
    const originName = String(col.originName ?? col.name ?? '').trim()
    if (!originName) continue
    const originKey = originName.toLowerCase()
    if (existingOriginsForNode.has(originKey)) continue
    existingOriginsForNode.add(originKey)

    const baseDisplay = (col.displayName != null && String(col.displayName).trim())
      ? String(col.displayName).trim()
      : originName
    const displayName = disambiguateDisplayName(baseDisplay, usedDisplayNames)
    usedDisplayNames.add(displayName)

    const dataType = col.dataType || 'TEXT'
    const fieldGroup = col.fieldGroup || (dataType === 'NUMBER' ? 'MEASURE' : 'DIMENSION')
    added.push({
      id: col.id ?? null,
      tableNodeKey: nodeKey,
      originName,
      displayName,
      dataType,
      fieldGroup,
      isCalculated: false,
      expression: null,
      checked: col.checked !== undefined ? Boolean(col.checked) : true,
      sortOrder: nextSort++,
    })
  }

  return [...existing, ...added]
}

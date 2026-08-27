import { useState, useEffect, useRef } from 'react'
import ReactMarkdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import mermaid from 'mermaid'
import { GIFEncoder, quantize, applyPalette } from 'gifenc'
import './App.css'

mermaid.initialize({ startOnLoad: false, theme: 'dark', securityLevel: 'strict' })

// Real AWS service icons for architecture-beta diagrams (855+ icons, from AWS's own official
// Architecture Icons set, packaged for Mermaid by github.com/harmalh/aws-mermaid-icons). Served
// from our own /public — not fetched from a third-party CDN at runtime, so this doesn't add a
// live external dependency. Icon reference syntax in diagrams: (aws:amazon-rds), (aws:aws-fargate), etc.
mermaid.registerIconPacks([
  { name: 'aws', loader: () => fetch('/aws-icons.json').then((res) => res.json()) },
])
// Note: mermaid renders labels via <foreignObject> (HTML embedded in SVG) in this version even
// with flowchart.htmlLabels:false requested, and any foreignObject content taints a <canvas> on
// export (getImageData/toDataURL throw) regardless of origin. The GIF export below sidesteps
// this by parsing the mermaid source and drawing its own canvas rendering instead of
// rasterizing the live SVG — see parsedGraphToGifBlob.

/**
 * Parses a mermaid `flowchart`/`graph` OR `architecture-beta` source into a simple graph
 * structure. Best-effort: both mermaid grammars have more variants than covered here — this
 * handles what our own backend and Copilot's diagrams actually produce. Shared by both the
 * draw.io/Lucidchart XML export and the GIF export (the latter draws its own canvas rendering
 * rather than rasterizing mermaid's live SVG — see parsedGraphToGifBlob).
 */
function parseMermaidFlowchart(mermaidCode) {
  const lines = mermaidCode.split('\n').map((l) => l.trim()).filter(Boolean)
  const isArchitecture = /^architecture-beta/i.test(lines[0] || '')

  if (isArchitecture) return parseArchitectureBeta(lines)

  const isVertical = /^(flowchart|graph)\s+(TD|TB)/i.test(lines[0] || '')

  const nodeOrder = []
  const nodeLabels = new Map()
  const edges = []

  const nodeDeclRe = /^([A-Za-z0-9_]+)\s*[[({]+\s*"?([^"[\](){}]*)"?\s*[\])}]+/
  const edgeRe = /^([A-Za-z0-9_]+)\s*(-->|-\.->|==>|-\.-|---)\s*(?:\|"?([^"|]*)"?\|)?\s*([A-Za-z0-9_]+)/

  function ensureNode(id, label) {
    if (!nodeLabels.has(id)) {
      nodeOrder.push(id)
      nodeLabels.set(id, label || id)
    } else if (label) {
      nodeLabels.set(id, label)
    }
  }

  for (const line of lines) {
    const edgeMatch = line.match(edgeRe)
    if (edgeMatch) {
      const [, from, arrow, label, to] = edgeMatch
      ensureNode(from)
      ensureNode(to)
      edges.push({ from, to, label: label || '', dashed: arrow.includes('.') })
      continue
    }
    const nodeMatch = line.match(nodeDeclRe)
    if (nodeMatch) {
      const [, id, label] = nodeMatch
      ensureNode(id, label)
    }
  }

  return { isVertical, nodeOrder, nodeLabels, edges }
}

/**
 * architecture-beta syntax: `service id(icon)[Label] in parent`, `group id(icon)[Label] in
 * parent`, and edges as `id1:SIDE arrow SIDE:id2` (SIDE = T/B/L/R, arrow = -->/<-->/<--). Groups
 * are parsed (so they don't get misread as edges) but not rendered as boxes here — the GIF/
 * drawio exporters only draw a flat box-per-service layout, no nested containers.
 */
function parseArchitectureBeta(lines) {
  const nodeOrder = []
  const nodeLabels = new Map()
  const edges = []

  const serviceRe = /^(?:service|group)\s+([A-Za-z0-9_]+)\s*\([^)]*\)\s*\[([^\]]*)\]/;
  const edgeRe = /^([A-Za-z0-9_]+)(?:\{group\})?\s*:\s*[TBLR]\s*(-->|<-->|<--)\s*[TBLR]\s*:\s*([A-Za-z0-9_]+)(?:\{group\})?/;

  for (const line of lines) {
    const svcMatch = line.match(serviceRe)
    if (svcMatch && line.startsWith('service')) {
      const [, id, label] = svcMatch
      if (!nodeLabels.has(id)) {
        nodeOrder.push(id)
        nodeLabels.set(id, label || id)
      }
      continue
    }
    const edgeMatch = line.match(edgeRe)
    if (edgeMatch) {
      const [, from, arrow, to] = edgeMatch
      if (nodeLabels.has(from) && nodeLabels.has(to)) {
        edges.push({ from, to, label: '', dashed: arrow === '<-->' })
      }
    }
  }

  return { isVertical: false, nodeOrder, nodeLabels, edges }
}

function mermaidFlowchartToDrawioXml(mermaidCode, diagramName) {
  const { isVertical, nodeOrder, nodeLabels, edges } = parseMermaidFlowchart(mermaidCode)

  const NODE_W = 180
  const NODE_H = 60
  const GAP = 60
  const cells = []
  const idFor = (id) => `n_${id}`

  nodeOrder.forEach((id, i) => {
    const x = isVertical ? 40 : 40 + i * (NODE_W + GAP)
    const y = isVertical ? 40 + i * (NODE_H + GAP) : 40
    cells.push(
      `<mxCell id="${idFor(id)}" value="${escapeXml(nodeLabels.get(id))}" style="rounded=1;whiteSpace=wrap;html=1;fillColor=#dae8fc;strokeColor=#6c8ebf;" vertex="1" parent="1">` +
        `<mxGeometry x="${x}" y="${y}" width="${NODE_W}" height="${NODE_H}" as="geometry" /></mxCell>`
    )
  })

  edges.forEach((e, i) => {
    const style = e.dashed
      ? 'edgeStyle=orthogonalEdgeStyle;rounded=0;html=1;dashed=1;'
      : 'edgeStyle=orthogonalEdgeStyle;rounded=0;html=1;'
    cells.push(
      `<mxCell id="e_${i}" value="${escapeXml(e.label)}" style="${style}" edge="1" parent="1" source="${idFor(e.from)}" target="${idFor(e.to)}">` +
        `<mxGeometry relative="1" as="geometry" /></mxCell>`
    )
  })

  const now = new Date().toISOString()
  return (
    `<mxfile host="app.diagrams.net" modified="${now}" agent="RefactorAI" version="24.7.17" type="device">` +
    `<diagram id="refactorai-architecture" name="${escapeXml(diagramName || 'Architecture')}">` +
    `<mxGraphModel dx="800" dy="600" grid="1" gridSize="10" guides="1" tooltips="1" connect="1" arrows="1" fold="1" page="1" pageScale="1" pageWidth="850" pageHeight="1100" math="0" shadow="0">` +
    `<root><mxCell id="0" /><mxCell id="1" parent="0" />${cells.join('')}</root>` +
    `</mxGraphModel></diagram></mxfile>`
  )
}

function escapeXml(str) {
  return String(str ?? '').replace(/[<>&"']/g, (c) => ({
    '<': '&lt;', '>': '&gt;', '&': '&amp;', '"': '&quot;', "'": '&apos;',
  }[c]))
}

// 8081 is the convention for your real, Copilot-backed backend (planner.provider=copilot),
// started via `.\mvnw.cmd spring-boot:run "-Dspring-boot.run.arguments=--planner.provider=copilot --server.port=8081"`.
// Change this back to 8080 (or edit the field in the UI) to point at a local-heuristic-only instance instead.
const DEFAULT_API_BASE = 'http://localhost:8081/api'

let mermaidIdCounter = 0

const DIAGRAM_BG_COLOR = '#131620' // matches --bg-elevated
const NODE_FILL = '#1e2130'
const NODE_STROKE = '#818cf8'
const NODE_TEXT = '#e8eaf1'
const EDGE_COLOR = '#8b93a7'
const EDGE_TEXT = '#a5b4fc'
const GIF_NODE_W = 200
const GIF_NODE_H = 70
const GIF_GAP = 70
const GIF_PADDING = 50

/**
 * Draws the parsed graph directly with canvas primitives instead of rasterizing mermaid's own
 * SVG — mermaid renders labels via <foreignObject> (HTML embedded in SVG) in this version even
 * with htmlLabels:false requested, and *any* foreignObject content taints a canvas on
 * getImageData/toDataURL, regardless of origin. Drawing our own boxes/arrows/text sidesteps
 * that entirely. Visually simpler than mermaid's real rendering, but reliable, and it reuses
 * the exact same parse + layout as the draw.io export for consistency between the two.
 */
function parsedGraphToGifBlob(mermaidCode) {
  const { isVertical, nodeOrder, nodeLabels, edges } = parseMermaidFlowchart(mermaidCode)
  if (nodeOrder.length === 0) throw new Error('No nodes found to render')

  const positions = new Map()
  nodeOrder.forEach((id, i) => {
    const x = isVertical ? GIF_PADDING : GIF_PADDING + i * (GIF_NODE_W + GIF_GAP)
    const y = isVertical ? GIF_PADDING + i * (GIF_NODE_H + GIF_GAP) : GIF_PADDING
    positions.set(id, { x, y })
  })

  const width = isVertical
    ? GIF_NODE_W + GIF_PADDING * 2
    : nodeOrder.length * (GIF_NODE_W + GIF_GAP) - GIF_GAP + GIF_PADDING * 2
  const height = isVertical
    ? nodeOrder.length * (GIF_NODE_H + GIF_GAP) - GIF_GAP + GIF_PADDING * 2
    : GIF_NODE_H + GIF_PADDING * 2

  const canvas = document.createElement('canvas')
  canvas.width = width
  canvas.height = height
  const ctx = canvas.getContext('2d')
  ctx.fillStyle = DIAGRAM_BG_COLOR
  ctx.fillRect(0, 0, width, height)

  function center(id) {
    const p = positions.get(id)
    return { cx: p.x + GIF_NODE_W / 2, cy: p.y + GIF_NODE_H / 2 }
  }

  // edges first, so they sit behind the node boxes
  ctx.strokeStyle = EDGE_COLOR
  ctx.fillStyle = EDGE_TEXT
  ctx.font = '13px sans-serif'
  ctx.textAlign = 'center'
  edges.forEach((e) => {
    const from = positions.get(e.from)
    const to = positions.get(e.to)
    if (!from || !to) return
    const a = center(e.from)
    const b = center(e.to)
    ctx.save()
    ctx.setLineDash(e.dashed ? [6, 4] : [])
    ctx.beginPath()
    ctx.moveTo(a.cx, a.cy)
    ctx.lineTo(b.cx, b.cy)
    ctx.stroke()
    ctx.restore()
    // simple arrowhead at the target end
    const angle = Math.atan2(b.cy - a.cy, b.cx - a.cx)
    const headLen = 10
    ctx.beginPath()
    ctx.moveTo(b.cx, b.cy)
    ctx.lineTo(b.cx - headLen * Math.cos(angle - Math.PI / 6), b.cy - headLen * Math.sin(angle - Math.PI / 6))
    ctx.lineTo(b.cx - headLen * Math.cos(angle + Math.PI / 6), b.cy - headLen * Math.sin(angle + Math.PI / 6))
    ctx.closePath()
    ctx.fillStyle = EDGE_COLOR
    ctx.fill()
    if (e.label) {
      ctx.fillStyle = EDGE_TEXT
      ctx.fillText(e.label, (a.cx + b.cx) / 2, (a.cy + b.cy) / 2 - 8)
    }
  })

  // nodes on top
  nodeOrder.forEach((id) => {
    const { x, y } = positions.get(id)
    ctx.fillStyle = NODE_FILL
    ctx.strokeStyle = NODE_STROKE
    ctx.lineWidth = 2
    const r = 8
    ctx.beginPath()
    ctx.moveTo(x + r, y)
    ctx.arcTo(x + GIF_NODE_W, y, x + GIF_NODE_W, y + GIF_NODE_H, r)
    ctx.arcTo(x + GIF_NODE_W, y + GIF_NODE_H, x, y + GIF_NODE_H, r)
    ctx.arcTo(x, y + GIF_NODE_H, x, y, r)
    ctx.arcTo(x, y, x + GIF_NODE_W, y, r)
    ctx.closePath()
    ctx.fill()
    ctx.stroke()

    ctx.fillStyle = NODE_TEXT
    ctx.font = '14px sans-serif'
    ctx.textAlign = 'center'
    ctx.textBaseline = 'middle'
    ctx.fillText(nodeLabels.get(id), x + GIF_NODE_W / 2, y + GIF_NODE_H / 2, GIF_NODE_W - 16)
  })

  const { data } = ctx.getImageData(0, 0, width, height)
  const palette = quantize(data, 256)
  const index = applyPalette(data, palette)

  const gif = GIFEncoder()
  gif.writeFrame(index, width, height, { palette })
  gif.finish()

  return new Blob([gif.bytes()], { type: 'image/gif' })
}

/**
 * An inline SVG rather than a unicode arrow glyph (⬇) — the glyph's rendering depends on
 * whatever font the browser falls back to for that codepoint, and on at least one real
 * environment it rendered as a bare vertical bar instead of an arrow. An SVG renders identically
 * everywhere.
 */
function DownloadIcon() {
  return (
    <svg className="download-icon" width="13" height="13" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M8 1.5v9M4.5 7l3.5 3.5L11.5 7M2.5 13.5h11" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  )
}

function downloadBlob(blob, filename) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(url)
}

let crc32Table
function crc32(bytes) {
  if (!crc32Table) {
    crc32Table = new Uint32Array(256)
    for (let n = 0; n < 256; n++) {
      let c = n
      for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1
      crc32Table[n] = c
    }
  }
  let crc = 0xffffffff
  for (let i = 0; i < bytes.length; i++) crc = crc32Table[(crc ^ bytes[i]) & 0xff] ^ (crc >>> 8)
  return (crc ^ 0xffffffff) >>> 0
}

/**
 * A minimal ZIP file (STORE method — no compression, so no deflate implementation needed).
 * Same "write it ourselves instead of adding a dependency" approach as the GIF/drawio exporters
 * above: this only needs to produce a file a normal unzip tool accepts, not compress anything.
 */
function createZipBlob(files) {
  const encoder = new TextEncoder()
  const now = new Date()
  const dosTime = ((now.getHours() & 0x1f) << 11) | ((now.getMinutes() & 0x3f) << 5) | ((now.getSeconds() >> 1) & 0x1f)
  const dosDate = (((now.getFullYear() - 1980) & 0x7f) << 9) | (((now.getMonth() + 1) & 0xf) << 5) | (now.getDate() & 0x1f)

  const localChunks = []
  const centralChunks = []
  let offset = 0

  for (const { name, content } of files) {
    const nameBytes = encoder.encode(name)
    const dataBytes = encoder.encode(content)
    const crc = crc32(dataBytes)

    const local = new DataView(new ArrayBuffer(30))
    local.setUint32(0, 0x04034b50, true)
    local.setUint16(4, 20, true)
    local.setUint16(6, 0, true)
    local.setUint16(8, 0, true)
    local.setUint16(10, dosTime, true)
    local.setUint16(12, dosDate, true)
    local.setUint32(14, crc, true)
    local.setUint32(18, dataBytes.length, true)
    local.setUint32(22, dataBytes.length, true)
    local.setUint16(26, nameBytes.length, true)
    local.setUint16(28, 0, true)
    localChunks.push(new Uint8Array(local.buffer), nameBytes, dataBytes)

    const central = new DataView(new ArrayBuffer(46))
    central.setUint32(0, 0x02014b50, true)
    central.setUint16(4, 20, true)
    central.setUint16(6, 20, true)
    central.setUint16(8, 0, true)
    central.setUint16(10, 0, true)
    central.setUint16(12, dosTime, true)
    central.setUint16(14, dosDate, true)
    central.setUint32(16, crc, true)
    central.setUint32(20, dataBytes.length, true)
    central.setUint32(24, dataBytes.length, true)
    central.setUint16(28, nameBytes.length, true)
    central.setUint16(30, 0, true)
    central.setUint16(32, 0, true)
    central.setUint16(34, 0, true)
    central.setUint16(36, 0, true)
    central.setUint32(38, 0, true)
    central.setUint32(42, offset, true)
    centralChunks.push(new Uint8Array(central.buffer), nameBytes)

    offset += 30 + nameBytes.length + dataBytes.length
  }

  const centralDirOffset = offset
  const centralDirSize = centralChunks.reduce((sum, c) => sum + c.length, 0)

  const eocd = new DataView(new ArrayBuffer(22))
  eocd.setUint32(0, 0x06054b50, true)
  eocd.setUint16(4, 0, true)
  eocd.setUint16(6, 0, true)
  eocd.setUint16(8, files.length, true)
  eocd.setUint16(10, files.length, true)
  eocd.setUint32(12, centralDirSize, true)
  eocd.setUint32(16, centralDirOffset, true)
  eocd.setUint16(20, 0, true)

  return new Blob([...localChunks, ...centralChunks, new Uint8Array(eocd.buffer)], { type: 'application/zip' })
}

/**
 * The AWS Terraform system prompt (see CopilotSdkPlannerClient's AWS_TERRAFORM_SYSTEM_PROMPT)
 * asks for one "### `filename.tf`" heading immediately followed by one fenced code block per
 * file, inside a "## ... Generated Terraform Code" section. Pulling that section out of the raw
 * markdown string (rather than trying to restructure react-markdown's already-rendered element
 * tree) lets it render as a tabbed file viewer instead of one long scroll of code blocks.
 * Returns null if the markdown doesn't have a recognizable Terraform-code section (e.g. the
 * plain refactor-plan report, or the local heuristic planner's AWS output).
 */
function extractTerraformFiles(markdown) {
  const headingRe = /^##\s+.*Terraform Code.*$/im
  const headingMatch = headingRe.exec(markdown)
  if (!headingMatch) return null

  const afterHeadingStart = headingMatch.index + headingMatch[0].length
  const rest = markdown.slice(afterHeadingStart)
  const nextHeadingMatch = /^##\s+/m.exec(rest)
  const sectionEnd = nextHeadingMatch ? afterHeadingStart + nextHeadingMatch.index : markdown.length
  const sectionBody = markdown.slice(afterHeadingStart, sectionEnd)

  const fileRe = /###\s*`([^`]+)`\s*\n+```[a-zA-Z]*\n([\s\S]*?)```/g
  const files = []
  let m
  while ((m = fileRe.exec(sectionBody))) {
    files.push({ name: m[1].trim(), code: m[2].replace(/\n$/, '') })
  }
  if (files.length === 0) return null

  return {
    before: markdown.slice(0, headingMatch.index),
    heading: headingMatch[0].replace(/^##\s+/, ''),
    files,
    after: markdown.slice(sectionEnd),
  }
}

const markdownComponents = {
  pre({ children }) {
    const child = Array.isArray(children) ? children[0] : children
    if (child?.type === MermaidDiagram) return child
    return <pre>{children}</pre>
  },
  code({ className, children }) {
    if (/language-(mermaid|mmd)/i.test(className || '')) {
      return <MermaidDiagram code={String(children).replace(/\n$/, '')} />
    }
    return <code className={className}>{children}</code>
  },
  table({ children }) {
    return (
      <div className="table-scroll">
        <table>{children}</table>
      </div>
    )
  },
  /**
   * Reports (esp. "Notes and Simplifications") tend to write list items as "**Term**: long
   * explanation" — as plain prose that reads as a dense wall of near-identical paragraphs. When
   * an item starts with a bold term, pull it out as a card label instead, so the list becomes
   * scannable by term first. Plain list items (no leading bold) render unchanged.
   */
  li({ children }) {
    const items = Array.isArray(children) ? children : [children]
    const unwrapped = items.length === 1 && items[0]?.type === 'p' ? items[0].props.children : items
    const parts = Array.isArray(unwrapped) ? unwrapped : [unwrapped]
    const [first, ...rest] = parts
    if (first?.type === 'strong') {
      return (
        <li className="note-card">
          <span className="note-card-term">{first.props.children}</span>
          <span className="note-card-body">{rest}</span>
        </li>
      )
    }
    return <li>{children}</li>
  },
}

function TerraformFilesPanel({ heading, files }) {
  const [activeIndex, setActiveIndex] = useState(0)
  const [copiedIndex, setCopiedIndex] = useState(null)
  const [copiedAll, setCopiedAll] = useState(false)
  const [copyError, setCopyError] = useState(null)
  const active = files[activeIndex]

  async function copyFile(index) {
    setCopyError(null)
    try {
      await navigator.clipboard.writeText(files[index].code)
      setCopiedIndex(index)
      setTimeout(() => setCopiedIndex((i) => (i === index ? null : i)), 1500)
    } catch {
      setCopyError("Couldn't copy — your browser blocked clipboard access. Select the code below and copy it manually.")
    }
  }

  async function copyAll() {
    setCopyError(null)
    try {
      await navigator.clipboard.writeText(files.map((f) => `# ${f.name}\n${f.code}`).join('\n\n'))
      setCopiedAll(true)
      setTimeout(() => setCopiedAll(false), 1500)
    } catch {
      setCopyError("Couldn't copy — your browser blocked clipboard access. Try the download button instead.")
    }
  }

  function downloadZip() {
    downloadBlob(createZipBlob(files.map((f) => ({ name: f.name, content: f.code }))), 'terraform.zip')
  }

  const codeLines = active.code.split('\n')

  return (
    <div className="tf-files">
      <h2>{heading}</h2>

      <div className="tf-tabs">
        {files.map((f, i) => (
          <button
            key={f.name}
            type="button"
            className={`tf-tab${i === activeIndex ? ' tf-tab-active' : ''}`}
            onClick={() => setActiveIndex(i)}
          >
            {f.name}
          </button>
        ))}
      </div>

      <div className="tf-code-frame">
        <div className="tf-code-toolbar">
          <span className="tf-code-filename">{active.name}</span>
          <div className="tf-file-actions">
            <button type="button" className="tf-action-btn" onClick={() => copyFile(activeIndex)}>
              {copiedIndex === activeIndex ? 'Copied' : 'Copy file'}
            </button>
            <button type="button" className="tf-action-btn" onClick={copyAll}>
              {copiedAll ? 'Copied all' : 'Copy all'}
            </button>
            <button type="button" className="tf-action-btn" onClick={downloadZip}>
              <DownloadIcon /> Download .zip
            </button>
          </div>
        </div>
        {copyError && <p className="tf-copy-error">{copyError}</p>}
        <div className="tf-code">
          {codeLines.map((line, i) => (
            <div className="tf-code-line" key={i}>
              <span className="tf-line-number">{i + 1}</span>
              <span className="tf-line-content">{line}</span>
            </div>
          ))}
        </div>
      </div>
    </div>
  )
}

/**
 * Models get architecture-beta wrong in a handful of specific, mechanical ways, confirmed
 * against real generated output rather than suspected — and prompt wording alone hasn't
 * reliably stopped them (one kept doing the exact "wrong" example the prompt itself showed).
 * Rather than keep chasing new wrong-keyword variants in the prompt indefinitely, correct the
 * well-understood cases here so any provider's output renders even when it gets these details
 * wrong:
 *
 * 1. A bare `end` line — that's flowchart/subgraph's closing keyword; architecture-beta has no
 *    closing keyword at all (nesting is purely the `in {parentId}` clause), so it's dropped.
 * 2. An invented statement keyword instead of the only two this grammar actually has (`group`,
 *    `service`) — e.g. `internet-gateway igw(...)[...]` or `endpoint sqs(...)[...]`. Whichever
 *    keyword it used is discarded and replaced with `group` if that id is later referenced as
 *    a parent (`in {id}`) anywhere else in the diagram, `service` otherwise.
 * 3. A spurious trailing `:SIDE` after an edge's target id, e.g. `alb:R --> T:eks:L` instead of
 *    `alb:R --> T:eks`.
 */
function sanitizeMermaidCode(code) {
  if (!/^\s*architecture-beta/i.test(code)) return code

  const lines = code.split('\n')
  const parentIds = new Set()
  for (const line of lines) {
    const m = line.match(/\bin\s+([\w-]+)\b/)
    if (m) parentIds.add(m[1])
  }

  const declRe = /^(\s*)([\w-]+)\s+([\w-]+)\(([^)]*)\)\[([^\]]*)\](.*)$/
  const edgeRe = /^(\s*[\w-]+:[TBLR]\s*(?:-->|<-->|<--)\s*[TBLR]:[\w-]+)(?::[\w-]+)+(\s*)$/

  return lines
    .map((line) => {
      if (/^\s*end\s*$/i.test(line)) return ''

      const decl = line.match(declRe)
      if (decl) {
        const [, indent, keyword, id, icon, label, rest] = decl
        if (keyword !== 'group' && keyword !== 'service') {
          const correctKeyword = parentIds.has(id) ? 'group' : 'service'
          return `${indent}${correctKeyword} ${id}(${icon})[${label}]${rest}`
        }
        return line
      }

      const edge = line.match(edgeRe)
      return edge ? edge[1] + edge[2] : line
    })
    .join('\n')
}

function MermaidDiagram({ code: rawCode }) {
  const code = sanitizeMermaidCode(rawCode)
  const containerRef = useRef(null)
  const [error, setError] = useState(null)
  const [downloading, setDownloading] = useState(false)
  const [downloadError, setDownloadError] = useState(null)

  useEffect(() => {
    let cancelled = false
    const id = `mermaid-diagram-${++mermaidIdCounter}`
    mermaid
      .render(id, code)
      .then(({ svg }) => {
        if (!cancelled && containerRef.current) containerRef.current.innerHTML = svg
      })
      .catch((err) => {
        if (!cancelled) setError(err.message)
      })
    return () => {
      cancelled = true
    }
  }, [code])

  function handleDownloadGif() {
    setDownloadError(null)
    setDownloading(true)
    try {
      const blob = parsedGraphToGifBlob(code)
      downloadBlob(blob, `architecture-diagram-${Date.now()}.gif`)
    } catch (err) {
      setDownloadError(err.message)
    } finally {
      setDownloading(false)
    }
  }

  function handleDownloadDrawio() {
    setDownloadError(null)
    try {
      const xml = mermaidFlowchartToDrawioXml(code, 'Architecture')
      downloadBlob(new Blob([xml], { type: 'application/xml' }), `architecture-diagram-${Date.now()}.drawio`)
    } catch (err) {
      setDownloadError(err.message)
    }
  }

  if (error) {
    return (
      <div className="mermaid-error">
        Diagram failed to render: {error}
        <pre>{code}</pre>
      </div>
    )
  }
  return (
    <div className="mermaid-wrapper">
      <div className="mermaid-diagram" ref={containerRef} />
      <div className="mermaid-toolbar">
        <button type="button" onClick={handleDownloadGif} disabled={downloading} className="mermaid-download-btn">
          {downloading ? 'Exporting…' : <><DownloadIcon /> GIF</>}
        </button>
        <button type="button" onClick={handleDownloadDrawio} className="mermaid-download-btn">
          <DownloadIcon /> draw.io / Lucidchart (.drawio)
        </button>
        {downloadError && <span className="mermaid-download-error">{downloadError}</span>}
      </div>
    </div>
  )
}

function MarkdownReport({ markdown }) {
  const tf = extractTerraformFiles(markdown)

  if (!tf) {
    return (
      <ReactMarkdown remarkPlugins={[remarkGfm]} components={markdownComponents}>
        {markdown}
      </ReactMarkdown>
    )
  }

  return (
    <>
      <ReactMarkdown remarkPlugins={[remarkGfm]} components={markdownComponents}>
        {tf.before}
      </ReactMarkdown>
      <TerraformFilesPanel heading={tf.heading} files={tf.files} />
      <ReactMarkdown remarkPlugins={[remarkGfm]} components={markdownComponents}>
        {tf.after}
      </ReactMarkdown>
    </>
  )
}

function StatTable({ title, rows, columns }) {
  if (!rows || rows.length === 0) {
    return (
      <section className="panel">
        <h3>{title} (0)</h3>
        <p className="empty">None found.</p>
      </section>
    )
  }
  return (
    <section className="panel">
      <h3>{title} ({rows.length})</h3>
      <div className="table-scroll">
        <table>
          <thead>
            <tr>{columns.map((c) => <th key={c.key}>{c.label}</th>)}</tr>
          </thead>
          <tbody>
            {rows.map((row, i) => (
              <tr key={i}>
                {columns.map((c) => <td key={c.key}>{row[c.key]}</td>)}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  )
}

/**
 * fetch() itself (as opposed to an HTTP error response) only throws when the request never
 * reached a server at all — wrong port, nothing listening, DNS failure, etc. Browsers report
 * that as a generic TypeError ("Failed to fetch" in Chrome, "NetworkError..." in Firefox) with
 * no indication of *why* — which reads as a mysterious app bug when it's actually almost always
 * just the API field pointing at a port nothing is running on. Naming that explicitly here saves
 * whoever hits this a debugging session.
 */
function describeFetchError(err, apiBase) {
  if (err instanceof TypeError) {
    return `Can't reach the backend at ${apiBase} — check that it's running and that this ` +
      `field has the right port (the default assumes a Copilot-connected backend on 8081; a ` +
      `plain "mvnw spring-boot:run" backend runs on 8080).`
  }
  return err.message
}

const STEPS = [
  { id: 'step-1', number: 1, label: 'Ingest repo' },
  { id: 'step-2', number: 2, label: 'Analysis' },
  { id: 'step-3', number: 3, label: 'Refactor plan' },
  { id: 'step-4', number: 4, label: 'AWS plan' },
]

/**
 * A fixed step tracker so the pipeline's current position stays visible once the page scrolls
 * past a screen or two of report content. Reflects app *state* (done/active/pending), not
 * scroll position — simpler than a scroll-spy and still answers "where am I in the pipeline".
 */
function StepNav({ status, showStep4 }) {
  const steps = showStep4 ? STEPS : STEPS.slice(0, 3)
  return (
    <nav className="step-nav" aria-label="Pipeline progress">
      {steps.map((step) => (
        <button
          key={step.id}
          type="button"
          className={`step-nav-item step-nav-${status[step.id]}`}
          onClick={() => document.getElementById(step.id)?.scrollIntoView({ behavior: 'smooth', block: 'start' })}
        >
          <span className="step-nav-dot">{status[step.id] === 'done' ? '✓' : step.number}</span>
          <span className="step-nav-label">{step.label}</span>
        </button>
      ))}
    </nav>
  )
}

export default function App() {
  const [apiBase, setApiBase] = useState(DEFAULT_API_BASE)
  const [sourceMode, setSourceMode] = useState('path')
  const [repoUrl, setRepoUrl] = useState('')
  const [repoPath, setRepoPath] = useState('')

  const [includeInfraRepo, setIncludeInfraRepo] = useState(false)
  const [infraSourceMode, setInfraSourceMode] = useState('path')
  const [infraRepoUrl, setInfraRepoUrl] = useState('')
  const [infraRepoPath, setInfraRepoPath] = useState('')

  const [instructions, setInstructions] = useState('')

  const [analysis, setAnalysis] = useState(null)
  const [reportMarkdown, setReportMarkdown] = useState(null)
  const [awsPlanMarkdown, setAwsPlanMarkdown] = useState(null)

  const [analyzing, setAnalyzing] = useState(false)
  const [planning, setPlanning] = useState(false)
  const [generatingAwsPlan, setGeneratingAwsPlan] = useState(false)
  const [error, setError] = useState(null)

  async function handleAnalyze(e) {
    e.preventDefault()
    setError(null)
    setAnalysis(null)
    setReportMarkdown(null)
    setAwsPlanMarkdown(null)
    setAnalyzing(true)
    try {
      const body = sourceMode === 'url' ? { repoUrl } : { repoPath }
      if (includeInfraRepo) {
        if (infraSourceMode === 'url') body.infraRepoUrl = infraRepoUrl
        else body.infraRepoPath = infraRepoPath
      }
      const res = await fetch(`${apiBase}/analyze`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
      })
      const data = await res.json()
      if (!res.ok) throw new Error(data.message || 'Analysis failed')
      setAnalysis(data)
    } catch (err) {
      setError(describeFetchError(err, apiBase))
    } finally {
      setAnalyzing(false)
    }
  }

  async function handleGeneratePlan() {
    if (!analysis) return
    setError(null)
    setPlanning(true)
    try {
      const res = await fetch(`${apiBase}/plan`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ analysis, instructions }),
      })
      const data = await res.json()
      if (!res.ok) throw new Error(data.message || 'Plan generation failed')
      setReportMarkdown(data.reportMarkdown)
    } catch (err) {
      setError(describeFetchError(err, apiBase))
    } finally {
      setPlanning(false)
    }
  }

  async function handleGenerateAwsPlan() {
    if (!analysis?.infraSummary) return
    setError(null)
    setGeneratingAwsPlan(true)
    try {
      const res = await fetch(`${apiBase}/infra-plan`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ infraSummary: analysis.infraSummary, instructions }),
      })
      const data = await res.json()
      if (!res.ok) throw new Error(data.message || 'AWS Terraform plan generation failed')
      setAwsPlanMarkdown(data.reportMarkdown)
    } catch (err) {
      setError(describeFetchError(err, apiBase))
    } finally {
      setGeneratingAwsPlan(false)
    }
  }

  const stepStatus = {
    'step-1': analyzing ? 'active' : analysis ? 'done' : 'pending',
    'step-2': !analysis ? 'pending' : 'done',
    'step-3': reportMarkdown ? 'done' : planning ? 'active' : 'pending',
    'step-4': awsPlanMarkdown ? 'done' : generatingAwsPlan ? 'active' : 'pending',
  }

  return (
    <div className="app">
      <StepNav status={stepStatus} showStep4={!!analysis?.infraSummary} />

      <header className="hero">
        <div className="brand-row">
          <div className="brand-mark">🧩</div>
          <h1>RefactorAI</h1>
        </div>
        <p className="subtitle">MVP: static analysis + refactor plan, single repo, single pass.</p>
      </header>

      <form className="panel" id="step-1" onSubmit={handleAnalyze}>
        <div className="panel-heading">
          <span className="step-badge">1</span>
          <h2>Ingest repo</h2>
          <div className="api-base-field">
            <label htmlFor="api-base-input">API</label>
            <input
              id="api-base-input"
              className="api-base-input"
              type="text"
              value={apiBase}
              onChange={(e) => setApiBase(e.target.value)}
            />
          </div>
        </div>
        <div className="radio-row">
          <label>
            <input
              type="radio"
              checked={sourceMode === 'path'}
              onChange={() => setSourceMode('path')}
            />
            Local path
          </label>
          <label>
            <input
              type="radio"
              checked={sourceMode === 'url'}
              onChange={() => setSourceMode('url')}
            />
            Git URL
          </label>
        </div>

        {sourceMode === 'path' ? (
          <input
            type="text"
            placeholder="C:\path\to\java-spring-monolith"
            value={repoPath}
            onChange={(e) => setRepoPath(e.target.value)}
          />
        ) : (
          <input
            type="text"
            placeholder="https://github.com/org/monolith.git"
            value={repoUrl}
            onChange={(e) => setRepoUrl(e.target.value)}
          />
        )}

        <label className="infra-toggle">
          <input
            type="checkbox"
            checked={includeInfraRepo}
            onChange={(e) => setIncludeInfraRepo(e.target.checked)}
          />
          Infra lives in a <em>different</em> repo (optional — if it's in this same repo, it's
          detected automatically)
        </label>

        {includeInfraRepo && (
          <div className="infra-repo-fields">
            <div className="radio-row">
              <label>
                <input
                  type="radio"
                  checked={infraSourceMode === 'path'}
                  onChange={() => setInfraSourceMode('path')}
                />
                Local path
              </label>
              <label>
                <input
                  type="radio"
                  checked={infraSourceMode === 'url'}
                  onChange={() => setInfraSourceMode('url')}
                />
                Git URL
              </label>
            </div>
            {infraSourceMode === 'path' ? (
              <input
                type="text"
                placeholder="C:\path\to\infra-repo"
                value={infraRepoPath}
                onChange={(e) => setInfraRepoPath(e.target.value)}
              />
            ) : (
              <input
                type="text"
                placeholder="https://github.com/org/infra.git"
                value={infraRepoUrl}
                onChange={(e) => setInfraRepoUrl(e.target.value)}
              />
            )}
          </div>
        )}

        <textarea
          placeholder="Free-text instructions for the refactor (e.g. keep the payments flow synchronous)..."
          value={instructions}
          onChange={(e) => setInstructions(e.target.value)}
          rows={3}
        />

        <button type="submit" disabled={analyzing}>
          {analyzing ? 'Analyzing…' : 'Analyze'}
        </button>
      </form>

      {error && <div className="panel error">{error}</div>}

      {!analysis ? (
        <section className="panel panel-pending" id="step-2">
          <div className="panel-heading">
            <span className="step-badge step-badge-pending">2</span>
            <h2>Analysis summary</h2>
          </div>
          <p className="empty">
            Run analysis to see API endpoints, Spring beans, bean dependencies, JPA entities,
            and entity relations pulled from the repo.
          </p>
        </section>
      ) : (
        <>
          <section className="panel summary" id="step-2">
            <div className="panel-heading">
              <span className="step-badge">2</span>
              <h2>Analysis summary — {analysis.repoName}</h2>
            </div>
            <ul>
              <li>Java files scanned<strong>{analysis.javaFilesScanned}</strong></li>
              <li>API endpoints<strong>{analysis.apiEndpoints.length}</strong></li>
              <li>Spring beans<strong>{analysis.beans.length}</strong></li>
              <li>Bean dependencies<strong>{analysis.beanDependencies.length}</strong></li>
              <li>JPA entities<strong>{analysis.entities.length}</strong></li>
              <li>Entity relations<strong>{analysis.entityRelations.length}</strong></li>
              <li>Package deps (jdeps)<strong>{analysis.packageDependencies.length}</strong></li>
            </ul>
            {analysis.infraSummary && (
              <div className="infra-summary">
                <strong>Infra repo — {analysis.infraSummary.repoName}</strong>
                <span className="infra-summary-note">file inventory only, not deeply analyzed</span>
                <ul>
                  <li>Terraform<strong>{analysis.infraSummary.terraformFiles.length}</strong></li>
                  <li>Kubernetes/Helm<strong>{analysis.infraSummary.kubernetesOrHelmFiles.length}</strong></li>
                  <li>Docker/Compose<strong>{analysis.infraSummary.dockerFiles.length}</strong></li>
                  <li>CI config<strong>{analysis.infraSummary.ciConfigFiles.length}</strong></li>
                </ul>
              </div>
            )}
            {analysis.warnings.length > 0 && (
              <div className="warnings">
                <strong>Warnings:</strong>
                <ul>
                  {analysis.warnings.map((w, i) => <li key={i}>{w}</li>)}
                </ul>
              </div>
            )}
            <div className="button-row">
              <button onClick={handleGeneratePlan} disabled={planning}>
                {planning ? 'Generating refactor plan…' : 'Generate refactor plan'}
              </button>
              {analysis.infraSummary && (
                <button onClick={handleGenerateAwsPlan} disabled={generatingAwsPlan}>
                  {generatingAwsPlan ? 'Generating AWS plan…' : 'Generate AWS Terraform plan'}
                </button>
              )}
            </div>
          </section>

          <StatTable
            title="API endpoints"
            rows={analysis.apiEndpoints}
            columns={[
              { key: 'httpMethod', label: 'Method' },
              { key: 'path', label: 'Path' },
              { key: 'controllerClass', label: 'Controller' },
              { key: 'methodName', label: 'Method name' },
            ]}
          />
          <StatTable
            title="Spring beans"
            rows={analysis.beans}
            columns={[
              { key: 'className', label: 'Class' },
              { key: 'packageName', label: 'Package' },
              { key: 'stereotype', label: 'Stereotype' },
            ]}
          />
          <StatTable
            title="JPA entities"
            rows={analysis.entities}
            columns={[
              { key: 'className', label: 'Class' },
              { key: 'packageName', label: 'Package' },
              { key: 'tableName', label: 'Table' },
            ]}
          />
        </>
      )}

      {!reportMarkdown ? (
        <section className="panel panel-pending" id="step-3">
          <div className="panel-heading">
            <span className="step-badge step-badge-pending">3</span>
            <h2>Refactor plan</h2>
          </div>
          {planning ? (
            <div className="loading-state">
              <span className="spinner" aria-hidden="true" />
              Generating refactor plan…
            </div>
          ) : (
            <p className="empty">
              Once analysis is complete, generate a refactor plan with proposed service
              boundaries, coupling/shared-table risks, and a strangler-fig migration sequence.
            </p>
          )}
        </section>
      ) : (
        <section className="panel report" id="step-3">
          <div className="panel-heading">
            <span className="step-badge">3</span>
            <h2>Refactor plan</h2>
          </div>
          <div className="markdown-body">
            <MarkdownReport markdown={reportMarkdown} />
          </div>
        </section>
      )}

      {analysis?.infraSummary && (
        awsPlanMarkdown ? (
          <section className="panel report" id="step-4">
            <div className="panel-heading">
              <span className="step-badge">4</span>
              <h2>AWS Terraform plan</h2>
            </div>
            <div className="markdown-body">
              <MarkdownReport markdown={awsPlanMarkdown} />
            </div>
          </section>
        ) : (
          <section className="panel panel-pending" id="step-4">
            <div className="panel-heading">
              <span className="step-badge step-badge-pending">4</span>
              <h2>AWS Terraform plan</h2>
            </div>
            {generatingAwsPlan ? (
              <div className="loading-state">
                <span className="spinner" aria-hidden="true" />
                Generating AWS Terraform plan… this calls a real Copilot session and can take a
                couple of minutes.
              </div>
            ) : (
              <p className="empty">
                Click "Generate AWS Terraform plan" above to propose an AWS architecture and
                generate Terraform for the infra repo you provided.
              </p>
            )}
          </section>
        )
      )}

      <footer className="app-footer">
        <button
          type="button"
          className="footer-action-btn"
          onClick={() => document.getElementById('step-1')?.scrollIntoView({ behavior: 'smooth', block: 'start' })}
        >
          ↑ Back to top
        </button>
        {analysis && (
          <button
            type="button"
            className="footer-action-btn footer-action-btn-primary"
            disabled={analyzing}
            onClick={() => handleAnalyze({ preventDefault: () => {} })}
          >
            ↻ Re-run analysis
          </button>
        )}
      </footer>
    </div>
  )
}

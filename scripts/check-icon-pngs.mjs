#!/usr/bin/env node
/*
 * Drift-Guard für die gerenderten App-Icons (#637): jedes Ziel aus scripts/icon-targets.mjs
 * muss existieren, ein PNG sein und die deklarierte Kantenlänge haben (IHDR lesen, keine
 * Dependency). Bewusst KEIN Byte-Vergleich mit einer Neu-Rasterung — Chromium rendert nicht
 * stabil über Runner/Versionen (siehe .github/workflows/web-screenshots.yml).
 *
 * Aufruf (aus dem Repo-Root):  node scripts/check-icon-pngs.mjs
 * Rot? SVG in web/public/ geändert oder Ziel neu → `node scripts/render-icons.mjs` und PNGs committen.
 */
import { readFileSync, existsSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'
import { TARGETS } from './icon-targets.mjs'

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..')
const SIGNATURE = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])

/** Breite/Höhe aus dem IHDR-Chunk (Bytes 16–23), oder ein Fehlertext. */
export function pngSize(buf) {
  if (buf.length < 24 || !buf.subarray(0, 8).equals(SIGNATURE)) return 'kein PNG'
  if (buf.toString('ascii', 12, 16) !== 'IHDR') return 'kein IHDR-Chunk'
  return { width: buf.readUInt32BE(16), height: buf.readUInt32BE(20) }
}

const errors = []
for (const [src, out, size] of TARGETS) {
  const path = join(ROOT, out)
  if (!existsSync(path)) { errors.push(`${out}: fehlt (aus ${src})`); continue }
  const dim = pngSize(readFileSync(path))
  if (typeof dim === 'string') errors.push(`${out}: ${dim}`)
  else if (dim.width !== size || dim.height !== size) errors.push(`${out}: ${dim.width}x${dim.height}, erwartet ${size}x${size}`)
}
// die SVG-Quellen selbst müssen auch da sein
for (const src of new Set(TARGETS.map(([s]) => s))) {
  if (!existsSync(join(ROOT, 'web/public', src))) errors.push(`web/public/${src}: SVG-Quelle fehlt`)
}

if (errors.length) {
  console.error(`✗ ${errors.length} Icon-Problem(e):\n  ${errors.join('\n  ')}\n→ node scripts/render-icons.mjs laufen lassen und die PNGs committen.`)
  process.exit(1)
}
console.log(`✓ ${TARGETS.length} Icon-PNGs vorhanden mit korrekter Kantenlänge.`)

// node check-tree.mjs <I01|I07|P02|X01|X02|All> <dependency-tree.json>
import { readFileSync } from 'node:fs'

const [, , stage, input] = process.argv
const [header, ...rows] = readFileSync(new URL('./maven-dependencies.tsv', import.meta.url), 'utf8')
  .trimEnd().split(/\r?\n/).map(line => line.split('\t'))
const column = header.indexOf(stage)
if (column < 3 || !input) {
  throw new Error('Expected a stage (' + header.slice(3).join(', ') + ') and dependency-tree.json')
}
const expected = new Map(rows.filter(row => row[column] !== '-')
  .map(row => [row[0], [row[1], row[2], row[column], 'jar'].join(' ')]))
const actual = new Map()
function visit(parent, origin) {
  for (const child of parent.children ?? []) {
    const key = [child.groupId, child.artifactId, child.classifier].filter(Boolean).join(':')
    const spec = [child.version, origin, child.scope, child.type].join(' ')
    if (actual.has(key) && actual.get(key) !== spec) throw new Error('Conflicting entries for ' + key)
    actual.set(key, spec)
    visit(child, 'transitive')
  }
}
visit(JSON.parse(readFileSync(input, 'utf8').replace(/^\uFEFF/, '')), 'direct')
for (const key of new Set([...expected.keys(), ...actual.keys()])) {
  if (expected.get(key) === actual.get(key)) continue
  console.error(key, 'expected', expected.get(key) ?? 'absent', 'found', actual.get(key) ?? 'absent')
  process.exitCode = 1
}
if (!process.exitCode) console.log(stage, 'OK', actual.size, 'dependencies')

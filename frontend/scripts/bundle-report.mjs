import { readFileSync } from 'node:fs'
import { gzipSync } from 'node:zlib'
import { resolve } from 'node:path'
const base = resolve('dist')
const manifest = JSON.parse(readFileSync(resolve(base, '.vite/manifest.json'), 'utf8'))
const entry = Object.keys(manifest).find((key) => manifest[key].isEntry)
const keys = (...parts) =>
  Object.keys(manifest).filter((key) => parts.some((part) => key.includes(part)))
function graph(roots) {
  const seen = new Set()
  function visit(key) {
    if (seen.has(key) || !manifest[key]) return
    seen.add(key)
    for (const dep of manifest[key].imports ?? []) visit(dep)
  }
  roots.forEach(visit)
  const files = [...new Set([...seen].map((key) => manifest[key].file))].filter((file) =>
    file.endsWith('.js'),
  )
  return {
    bytes: files.reduce((total, file) => total + readFileSync(resolve(base, file)).length, 0),
    gzipBytes: files.reduce(
      (total, file) => total + gzipSync(readFileSync(resolve(base, file))).length,
      0,
    ),
    files,
  }
}
const entryFile = manifest[entry].file
const entryData = readFileSync(resolve(base, entryFile))
process.stdout.write(
  JSON.stringify(
    {
      entry: { bytes: entryData.length, gzipBytes: gzipSync(entryData).length },
      initialStaticGraph: graph([entry]),
      coldLoginGraph: graph([entry, ...keys('pages/AuthPage', 'layouts/AuthLayout')]),
      customerDashboardGraph: graph([
        entry,
        ...keys('context/PaymentProviders', 'layouts/CustomerLayout', 'pages/DashboardPage'),
      ]),
    },
    null,
    2,
  ) + '\n',
)

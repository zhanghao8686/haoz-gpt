import { readFile, writeFile } from 'node:fs/promises'

const [inputPath, outputPath] = process.argv.slice(2)

if (!inputPath || !outputPath) {
  throw new Error('用法: node normalize-npm-lock-registry.mjs <输入锁文件> <输出锁文件>')
}

const lockfile = JSON.parse(await readFile(inputPath, 'utf8'))
let replacementCount = 0

function normalizeResolvedUrls(value) {
  if (Array.isArray(value)) {
    value.forEach(normalizeResolvedUrls)
    return
  }
  if (!value || typeof value !== 'object') {
    return
  }

  for (const [key, nestedValue] of Object.entries(value)) {
    if (key === 'resolved' && typeof nestedValue === 'string') {
      const match = nestedValue.match(
        /^https:\/\/packages\.aliyun\.com\/[^/]+\/npm\/[^/]+\/(.+)$/,
      )
      if (match) {
        value[key] = `https://registry.npmjs.org/${match[1]}`
        replacementCount += 1
      }
      continue
    }
    normalizeResolvedUrls(nestedValue)
  }
}

normalizeResolvedUrls(lockfile)
await writeFile(outputPath, `${JSON.stringify(lockfile, null, 2)}\n`)
console.log(`已将 ${replacementCount} 个私有 npm 制品地址替换为公开 Registry`)

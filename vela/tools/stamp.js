// Writes the build's version into src/manifest.json before `aiot build`: the watch keeps a cached package
// and takes a new one only when versionCode grows, and the phone compares it to decide on an update.
// CI passes FULLSKAT_VERSION_CODE / FULLSKAT_VERSION_NAME (the same numbers as the APKs); without them
// the manifest is left as it is.
const fs = require('fs')
const path = require('path')

const code = process.env.FULLSKAT_VERSION_CODE
const name = process.env.FULLSKAT_VERSION_NAME
if (!code) {
  console.log('stamp: no FULLSKAT_VERSION_CODE, manifest unchanged')
  process.exit(0)
}
const n = Number.parseInt(code, 10)
if (!Number.isInteger(n) || n < 1) {
  console.error(`stamp: bad FULLSKAT_VERSION_CODE ${code}`)
  process.exit(1)
}
const file = path.join(__dirname, '..', 'src', 'manifest.json')
const manifest = JSON.parse(fs.readFileSync(file, 'utf8'))
manifest.versionCode = n
if (name) manifest.versionName = name
fs.writeFileSync(file, JSON.stringify(manifest, null, 2) + '\n')
console.log(`stamp: ${manifest.versionName} (${manifest.versionCode})`)

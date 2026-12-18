// Node 24 resolves "node --test eval" as a module, not a recursive test glob.
// Limit discovery to offline suites, never live runner entry points.
const {globSync} = require('node:fs')
const {join} = require('node:path')
for (const file of globSync('{agent,part7,part10,part11,part12}/**/*.test.mjs', {cwd: __dirname}).sort()) {
  require(join(__dirname, file))
}

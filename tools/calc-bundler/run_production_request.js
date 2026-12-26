// JVM boundary integration: execute its serialized production request with the shipped bundle.
//   run_production_request.js BUNDLE            one JSON request on stdin -> its answer on stdout
//   run_production_request.js BUNDLE --ndjson   one request per line -> one answer per line, in order
// The NDJSON mode holds one request at a time, so a batch of any size runs in constant memory.
const fs = require('fs');
const vm = require('vm');
const { once } = require('events');
vm.runInThisContext(fs.readFileSync(process.argv[2], 'utf8'));

async function stream() {
  const lines = require('readline').createInterface({ input: process.stdin, crlfDelay: Infinity });
  for await (const line of lines) {
    if (!process.stdout.write(DualDexCalc.calculateDamage(line) + '\n')) await once(process.stdout, 'drain');
  }
}

if (process.argv[3] === '--ndjson') {
  stream().catch(error => { console.error(error); process.exitCode = 1; });
} else {
  process.stdout.write(DualDexCalc.calculateDamage(fs.readFileSync(0, 'utf8')));
}

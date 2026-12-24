// JVM boundary integration: execute its serialized production request with the shipped bundle.
// A JSON array of requests answers with an array, so a large batch costs one process.
const fs = require('fs');
const vm = require('vm');
vm.runInThisContext(fs.readFileSync(process.argv[2], 'utf8'));
const text = fs.readFileSync(0, 'utf8');
process.stdout.write(text.startsWith('[')
  ? '[' + JSON.parse(text).map(request => DualDexCalc.calculateDamage(JSON.stringify(request))).join(',') + ']'
  : DualDexCalc.calculateDamage(text));

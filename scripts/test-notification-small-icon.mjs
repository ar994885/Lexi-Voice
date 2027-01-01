// Source-level regression check; Android/OEM status-bar visibility is device-tested separately.
import { strict as assert } from 'node:assert';
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = dirname(dirname(fileURLToPath(import.meta.url)));
const src = join(root, 'app', 'src');
const files = [];
function walk(dir) {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) walk(path);
    else files.push(path);
  }
}
walk(src);
const icon = join(src, 'main/res/drawable/ic_notification_lexivoice.xml');
const xml = readFileSync(icon, 'utf8');
assert.match(xml, /android:width="24dp"/);
assert.match(xml, /android:height="24dp"/);
assert.match(xml, /android:viewportWidth="24"/);
assert.match(xml, /android:viewportHeight="24"/);
assert.ok(xml.includes('android:pathData='));
const colors = [...xml.matchAll(/android:(?:fillColor|strokeColor)="([^"]+)"/g)].map(m => m[1]);
assert.ok(colors.length >= 2 && colors.every(color => color === '#FFFFFFFF'));
assert.doesNotMatch(xml, /<(?:bitmap|layer-list|shape|adaptive-icon)\b/);
assert.deepEqual(files.filter(path => /\/res\/[^/]+\/ic_notification_lexivoice\.[^/]+$/.test(path.replaceAll('\\', '/'))), [icon]);

const expectedServices = new Map([
  ['AudioExportService.kt', 2],
  ['WholeBookCastService.kt', 2],
  ['FloatingOverlayService.kt', 1],
  ['TtsPlaybackService.kt', 1],
  ['M4bPlaybackService.kt', 1],
]);
let count = 0;
for (const path of files.filter(path => /\.(?:kt|java)$/.test(path))) {
  const source = readFileSync(path, 'utf8');
  const matches = [...source.matchAll(/\.setSmallIcon\(\s*([^)]*?)\s*\)/g)];
  if (!matches.length) continue;
  for (const match of matches) {
    assert.equal(match[1], 'R.drawable.ic_notification_lexivoice', relative(root, path));
  }
  assert.match(source, /import com\.example\.R\b/, relative(root, path));
  const name = path.split(/[\\/]/).at(-1);
  if (expectedServices.has(name)) {
    assert.ok(matches.length >= expectedServices.get(name), name);
    expectedServices.delete(name);
  }
  count += matches.length;
}
assert.equal(expectedServices.size, 0, 'Some notification services were not checked');
assert.ok(count >= 7, 'Expected all seven existing notification builders');
console.log(`PASS: ${count} app-owned notification small-icon call sites, shared monochrome 24dp resource and no edition overrides`);

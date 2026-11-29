// Runs scripts/mfp/diary-structure.js once in the MyFitnessPal page that Next's own web view has open on the phone,
// through the debugging socket Android gives the web views of a debuggable build (ADR 0032, "Página real saneada").
// Only with the owner present and his explicit yes.
//
//   adb forward tcp:9222 localabstract:webview_devtools_remote_<pid of org.bolusai.next>
//   node scripts/mfp/read-diary-structure.mjs 9222 <output file outside the repository>
//   adb forward --remove tcp:9222
//
// It sends exactly one command, `Runtime.evaluate`, with that script. It never asks for cookies, storage, network
// traffic or page content, never navigates and never prints the address or the title of the page.
import { readFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

const [port, outputPath] = process.argv.slice(2);
if (!/^\d+$/.test(port ?? '') || !outputPath) {
  console.error('usage: node read-diary-structure.mjs <forwarded port> <output file>');
  process.exit(2);
}
const script = await readFile(fileURLToPath(new URL('./diary-structure.js', import.meta.url)), 'utf8');
const targets = await (await fetch(`http://127.0.0.1:${port}/json`)).json();
const pages = targets.filter((target) => {
  try {
    const url = new URL(target.url);
    return target.type === 'page' && url.protocol === 'https:' && url.hostname === 'www.myfitnesspal.com';
  } catch {
    return false;
  }
});
if (pages.length !== 1) {
  console.error(`expected exactly one MyFitnessPal page in the web view, found ${pages.length} of ${targets.length}`);
  process.exit(1);
}
const socket = new WebSocket(pages[0].webSocketDebuggerUrl);
const answer = await new Promise((resolve, reject) => {
  const timer = setTimeout(() => reject(new Error('no answer in 20 s')), 20_000);
  socket.addEventListener('open', () => {
    socket.send(JSON.stringify({ id: 1, method: 'Runtime.evaluate', params: { expression: script, returnByValue: true } }));
  });
  socket.addEventListener('message', (event) => {
    const message = JSON.parse(event.data);
    if (message.id !== 1) return;
    clearTimeout(timer);
    resolve(message);
  });
  socket.addEventListener('error', () => reject(new Error('debugging socket failed')));
});
socket.close();
const value = answer.result?.result?.value;
if (typeof value !== 'string' || !value.startsWith('mfp-structure-v1\n') || !value.endsWith('\nend')) {
  console.error('the page did not answer with a structure');
  process.exit(1);
}
await writeFile(outputPath, value, 'utf8');
console.log(`structure written: ${value.length} characters, ${value.split('\n').length} lines`);

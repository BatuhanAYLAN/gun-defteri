// index.html betiğini sahte arayüz ve sahte sunucuyla çalıştırır.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const code = readFileSync(new URL('../index.html', import.meta.url), 'utf8').split('<script>')[1].split('</script>')[0];

async function start() {
  const element = () => ({children: [], dataset: {}, classList: {toggle() {}}, listeners: {}, value: '',
    setAttribute() {}, append(...c) { this.children.push(...c); }, replaceChildren(...c) { this.children = c; },
    addEventListener(name, fn) { this.listeners[name] = fn; }, focus() {}, setSelectionRange() {}});
  const ids = {}, store = {};
  let server = {rev: 0, data: null};
  const context = vm.createContext({Intl, AbortSignal, navigator: {userAgent: ''},
    setTimeout: () => 0, clearTimeout() {}, setInterval() {}, addEventListener() {},
    document: {getElementById: id => ids[id] ??= element(), createElement: element, querySelector: element,
      querySelectorAll: () => [], documentElement: element(), addEventListener() {}},
    localStorage: {getItem: k => store[k] ?? null, setItem: (k, v) => { store[k] = String(v); }, removeItem: k => { delete store[k]; }},
    fetch: async (url, options) => {
      if (options.method === 'PUT') server = {rev: server.rev + 1, data: JSON.parse(options.body).data};
      return {ok: true, status: 200, json: async () => structuredClone(server)};
    }});
  context.window = context;
  vm.runInContext(code, context);
  for (const text of ['A', 'B', 'C']) {
    ids.task.value = text;
    ids['task-form'].onsubmit({preventDefault() {}});
  }
  store['gun-defteri-sync'] = JSON.stringify({url: 'https://x', key: 'k'.repeat(12)});
  await context.sync();
  const stored = () => Object.values(JSON.parse(store['gun-defteri-v1']).days)
    .flatMap(day => day.tasks.map(task => task.text + (task.done ? '+' : ''))).join();
  const row = index => {
    const [label, remove] = ids.tasks.children[index].children;
    return {check: label.children[0], remove};
  };
  return {context, stored, row};
}

test('eşitlemeden sonra işaretleme kaydedilir', async () => {
  const {stored, row} = await start();
  const {check} = row(0);
  check.checked = true;
  check.listeners.change();
  assert.equal(stored(), 'A+,B,C');
});

test('eşitlemeden sonra doğru görev silinir', async () => {
  const {context, stored, row} = await start();
  await context.sync();
  row(0).remove.listeners.click();
  assert.equal(stored(), 'B,C');
});

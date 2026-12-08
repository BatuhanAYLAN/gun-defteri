// index.html betiğini sahte arayüz ve sahte sunucuyla çalıştırır.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const code = readFileSync(new URL('../index.html', import.meta.url), 'utf8').split('<script>')[1].split('</script>')[0];

async function start({seed = ['A', 'B', 'C'], invoke} = {}) {
  const element = () => ({children: [], dataset: {}, classList: {toggle() {}}, listeners: {}, value: '',
    setAttribute() {}, append(...c) { this.children.push(...c); }, replaceChildren(...c) { this.children = c; },
    addEventListener(name, fn) { this.listeners[name] = fn; }, focus() {}, setSelectionRange() {}});
  const ids = {}, store = {};
  let server = {rev: 0, data: null};
  const net = {online: true, data: () => server.data};
  const context = vm.createContext({Intl, AbortSignal, navigator: {userAgent: ''},
    setTimeout: () => 0, clearTimeout() {}, setInterval() {}, addEventListener() {},
    document: {getElementById: id => ids[id] ??= element(), createElement: element, querySelector: element,
      querySelectorAll: () => [], documentElement: element(), addEventListener() {}},
    localStorage: {getItem: k => store[k] ?? null, setItem: (k, v) => { store[k] = String(v); }, removeItem: k => { delete store[k]; }},
    __TAURI_INTERNALS__: invoke && {invoke},
    fetch: async (url, options) => {
      if (!net.online) throw Error('offline');
      if (options.method === 'PUT') server = {rev: server.rev + 1, data: JSON.parse(options.body).data};
      return {ok: true, status: 200, json: async () => structuredClone(server)};
    }});
  context.window = context;
  vm.runInContext(code, context);
  await vm.runInContext('restored', context);
  for (const text of seed) {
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
  return {context, stored, row, net, ids};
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

test('tarayıcı kaydı boşsa disk yedeğinden döner ve yedek silinmez', async () => {
  let file = JSON.stringify({version: 2, history: [],
    days: {'2026-01-01': {note: '', tasks: [{id: 'z', text: 'Z', done: false}]}}});
  const {stored, net} = await start({seed: [], invoke: async (command, args) => {
    if (command === 'read_backup') return file;
    if (command === 'write_backup') file = args.data;
  }});
  assert.equal(stored(), 'Z');
  assert.match(file, /"Z"/);
  assert.match(JSON.stringify(net.data()), /"Z"/);
});

test('yedek okunamazsa dosyanın üzerine yazılmaz', async () => {
  let writes = 0;
  await start({invoke: async command => {
    if (command === 'read_backup') throw Error('io');
    if (command === 'write_backup') writes++;
  }});
  assert.equal(writes, 0);
});

test('bağlantı yokken yazılan, bağlantı gelince sunucuya gider', async () => {
  const {context, net, ids} = await start();
  net.online = false;
  ids.task.value = 'D';
  ids['task-form'].onsubmit({preventDefault() {}});
  await context.sync();
  assert.equal(ids['sync-open'].textContent, 'Eşitleme: gönderilemedi');
  assert.doesNotMatch(JSON.stringify(net.data()), /"D"/);
  net.online = true;
  await context.sync();
  assert.match(JSON.stringify(net.data()), /"D"/);
});

test('çeyrek saatli planlar geçerli sayılır, diğer dakikalar sayılmaz', async () => {
  const {context} = await start();
  const day = time => ({'2026-01-01': {note: '', tasks: [], hours: {[time]: 'x'}}});
  context.validate(day('09:45'));
  assert.throws(() => context.validate(day('09:10')));
});

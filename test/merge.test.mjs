// Üç yönlü birleştirme: base son ortak hal, mine bu cihaz, theirs diğer taraf.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const code = readFileSync(new URL('../index.html', import.meta.url), 'utf8').split('<script>')[1].split('</script>')[0];
// Yalnızca saf birleştirme bölümü çalıştırılır; arayüz gerekmez.
const from = code.indexOf('function normalize(');
const to = code.indexOf('const emptyData');
assert.ok(from > 0 && to > from, 'birleştirme bölümü bulunamadı');
const context = vm.createContext({});
vm.runInContext(code.slice(from, to), context);

const plain = value => JSON.parse(JSON.stringify(value));
const task = (id, extra = {}) => ({id, text: id, done: false, ...extra});
const data = (tasks = [], note = '', hours, history = []) =>
  ({days: {'2026-01-01': {note, tasks, ...(hours ? {hours} : {})}}, history});
const merge = (base, mine, theirs) => plain(context.mergeData(base, mine, theirs));
const day = result => result.days['2026-01-01'];
const ids = result => day(result).tasks.map(item => item.id).sort();

test('iki tarafın eklediği görevler korunur', () => {
  assert.deepEqual(ids(merge(data([task('a')]), data([task('a'), task('b')]), data([task('a'), task('c')]))), ['a', 'b', 'c']);
});

test('silme, diğer taraf dokunmadıysa uygulanır', () => {
  const base = data([task('a'), task('b')]);
  assert.deepEqual(ids(merge(base, data([task('b')]), base)), ['b']);
  assert.deepEqual(ids(merge(base, base, data([task('a')]))), ['a']);
});

test('silinen ama diğer tarafta değişen görev kalır', () => {
  const result = merge(data([task('a')]), data(), data([task('a', {done: true})]));
  assert.equal(day(result).tasks[0].done, true);
});

test('aynı görevin farklı alanlarındaki değişiklikler birleşir', () => {
  const result = merge(data([task('a')]), data([task('a', {text: 'yeni'})]), data([task('a', {done: true})]));
  assert.deepEqual(day(result).tasks, [{id: 'a', text: 'yeni', done: true}]);
});

test('notu tek taraf değiştirdiyse o kalır, silme dahil', () => {
  const base = data([], 'eski');
  assert.equal(day(merge(base, data([], 'benim'), base)).note, 'benim');
  assert.equal(day(merge(base, base, data([], 'onun'))).note, 'onun');
  assert.deepEqual(merge(base, data([], ''), base).days, {});
});

test('iki taraf notu farklı değiştirdiyse ikisi de kalır', () => {
  assert.equal(day(merge(data([], 'x'), data([], 'benim'), data([], 'onun'))).note, 'onun\n\nbenim');
});

test('saatlik planlar saat saat birleşir', () => {
  const result = merge(data(), data([], '', {'09:00': 'a'}), data([], '', {'10:00': 'b'}));
  assert.deepEqual(day(result).hours, {'09:00': 'a', '10:00': 'b'});
});

test('geçmiş kayıtları birleşir', () => {
  const entry = id => ({id, text: id, date: '2026-01-01'});
  const result = merge(data(), data([], '', undefined, [entry('a')]), data([], '', undefined, [entry('b')]));
  assert.deepEqual(result.history.map(item => item.id).sort(), ['a', 'b']);
});

test('aynı saate iki cihazdan eklenen maddeler çiftlenmeden birleşir', () => {
  const at = text => data([], '', {'09:00': text});
  assert.equal(day(merge(at('a\nb'), at('a\nb\nc'), at('a\nd'))).hours['09:00'], 'a\nd\nc');
});

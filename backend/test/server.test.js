const { test, before, after } = require('node:test');
const assert = require('node:assert');
process.env.JARVIS_DEVICE_TOKEN = 'token-teste';
// Sem AI_API_KEY de propósito: cérebro deve responder 503 honesto.
const { server } = require('../server.js');
let base;
before(async () => { await new Promise((r) => server.listen(0, r)); base = 'http://127.0.0.1:' + server.address().port; });
after(() => server.close());

test('health informa cérebro não configurado sem chave', async () => {
  const r = await fetch(base + '/health'); const j = await r.json();
  assert.equal(r.status, 200); assert.equal(j.brainConfigured, false);
});
test('sessão exige token do aparelho', async () => {
  const r = await fetch(base + '/v1/session', { method: 'POST' });
  assert.equal(r.status, 401);
});
test('token efêmero emitido e chat sem chave = 503 honesto', async () => {
  const r = await fetch(base + '/v1/session', { method: 'POST', headers: { Authorization: 'Bearer token-teste' } });
  const j = await r.json(); assert.equal(r.status, 200); assert.ok(j.token.length >= 32);
  const c = await fetch(base + '/v1/chat', { method: 'POST', headers: { Authorization: 'Bearer ' + j.token, 'Content-Type': 'application/json' }, body: JSON.stringify({ message: 'oi' }) });
  const cj = await c.json(); assert.equal(c.status, 503); assert.equal(cj.error, 'BRAIN_NOT_CONFIGURED');
});
test('chat sem sessão = 401', async () => {
  const c = await fetch(base + '/v1/chat', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' });
  assert.equal(c.status, 401);
});

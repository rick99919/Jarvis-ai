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

test('com GEMINI_API_KEY chama o endpoint Gemini (mock) e devolve a resposta', async () => {
  const http = require('node:http');
  let seen = null;
  const mock = http.createServer((req, res) => {
    let d = ''; req.on('data', (c) => { d += c; });
    req.on('end', () => {
      seen = { url: req.url, auth: req.headers.authorization, body: JSON.parse(d || '{}') };
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ choices: [{ message: { content: 'Olá, Ricardo. Sou a Sexta-Feira.' } }] }));
    });
  });
  await new Promise((r) => mock.listen(0, r));
  process.env.GEMINI_API_KEY = 'chave-de-teste-nao-real';
  process.env.AI_BASE_URL = 'http://127.0.0.1:' + mock.address().port;
  try {
    const h = await (await fetch(base + '/health')).json();
    assert.equal(h.provider, 'gemini'); assert.equal(h.brainConfigured, true);
    assert.equal(h.model, 'gemini-3.5-flash-lite');
    const s = await (await fetch(base + '/v1/session', { method: 'POST', headers: { Authorization: 'Bearer token-teste' } })).json();
    const c = await fetch(base + '/v1/chat', { method: 'POST', headers: { Authorization: 'Bearer ' + s.token, 'Content-Type': 'application/json' }, body: JSON.stringify({ message: 'oi', memories: ['prefere respostas curtas'] }) });
    const cj = await c.json();
    assert.equal(c.status, 200); assert.match(cj.reply, /Sexta-Feira/);
    assert.equal(seen.url, '/chat/completions');
    assert.equal(seen.auth, 'Bearer chave-de-teste-nao-real');
    assert.equal(seen.body.model, 'gemini-3.5-flash-lite');
    assert.match(seen.body.messages[0].content, /Sexta-Feira/);
  } finally {
    delete process.env.GEMINI_API_KEY; delete process.env.AI_BASE_URL;
    mock.close();
  }
});

test('Fase1: token com espaços acidentais é aceito (paridade com Worker/app)', async () => {
  const spaced = process.env.JARVIS_DEVICE_TOKEN.slice(0, 3) + ' ' + process.env.JARVIS_DEVICE_TOKEN.slice(3);
  const r = await fetch(base + '/v1/session', { method: 'POST', headers: { Authorization: 'Bearer ' + spaced } });
  assert.equal(r.status, 200);
});
test('Fase1: corpo gigante = 413 sem travar', async () => {
  const s = await (await fetch(base + '/v1/session', { method: 'POST', headers: { Authorization: 'Bearer ' + process.env.JARVIS_DEVICE_TOKEN } })).json();
  const c = await fetch(base + '/v1/chat', { method: 'POST', headers: { Authorization: 'Bearer ' + s.token, 'Content-Type': 'application/json' }, body: JSON.stringify({ message: 'x'.repeat(70000) }) });
  assert.equal(c.status, 413);
});

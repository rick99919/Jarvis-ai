// Teste local da troca automática do Worker (mock do Gemini, sem chave real).
// Rodar: node --test worker.test.mjs
import { test } from 'node:test';
import assert from 'node:assert/strict';
import worker from './worker.js';

const ENV = {
  JARVIS_DEVICE_TOKEN: 'token-de-teste',
  GEMINI_API_KEY: 'chave-falsa-1',
  GEMINI_API_KEY_2: 'chave-falsa-2',
};

async function sessionToken(env) {
  const r = await worker.fetch(new Request('https://x/v1/session', {
    method: 'POST', headers: { Authorization: 'Bearer ' + env.JARVIS_DEVICE_TOKEN },
  }), env);
  return (await r.json()).token;
}

async function chat(env, fetchMock) {
  const token = await sessionToken(env);
  const realFetch = globalThis.fetch;
  globalThis.fetch = fetchMock;
  try {
    return await worker.fetch(new Request('https://x/v1/chat', {
      method: 'POST',
      headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' },
      body: JSON.stringify({ message: 'oi' }),
    }), env);
  } finally {
    globalThis.fetch = realFetch;
  }
}

function okReply(text) {
  return new Response(JSON.stringify({ choices: [{ message: { content: text } }] }),
    { status: 200, headers: { 'Content-Type': 'application/json' } });
}
function statusReply(status) {
  return new Response(JSON.stringify({ error: { code: status } }),
    { status, headers: { 'Content-Type': 'application/json' } });
}

test('429 na chave 1 troca sozinho para a chave 2 no mesmo modelo', async () => {
  const seen = [];
  const r = await chat(ENV, async (url, opts) => {
    seen.push({ auth: opts.headers.Authorization, model: JSON.parse(opts.body).model });
    return seen.length === 1 ? statusReply(429) : okReply('resposta da chave 2');
  });
  const data = await r.json();
  assert.equal(r.status, 200);
  assert.equal(data.reply, 'resposta da chave 2');
  assert.equal(data.keyUsed, 2);
  assert.equal(data.fallback, true);
  assert.equal(seen[0].model, 'gemini-3.5-flash-lite');
  assert.equal(seen[1].model, 'gemini-3.5-flash-lite');
  assert.notEqual(seen[0].auth, seen[1].auth);
});

test('sem chave 2, 429 desce a cascata de modelos', async () => {
  const models = [];
  const env = { JARVIS_DEVICE_TOKEN: ENV.JARVIS_DEVICE_TOKEN, GEMINI_API_KEY: ENV.GEMINI_API_KEY };
  const r = await chat(env, async (url, opts) => {
    models.push(JSON.parse(opts.body).model);
    return models.length < 3 ? statusReply(429) : okReply('resposta do terceiro modelo');
  });
  const data = await r.json();
  assert.equal(r.status, 200);
  assert.equal(data.reply, 'resposta do terceiro modelo');
  assert.deepEqual(models, ['gemini-3.5-flash-lite', 'gemini-3.5-flash', 'gemini-2.5-flash']);
});

test('404 de modelo indisponível também cai para o próximo', async () => {
  let calls = 0;
  const env = { JARVIS_DEVICE_TOKEN: ENV.JARVIS_DEVICE_TOKEN, GEMINI_API_KEY: ENV.GEMINI_API_KEY };
  const r = await chat(env, async () => (++calls === 1 ? statusReply(404) : okReply('ok no alternativo')));
  assert.equal(r.status, 200);
  assert.equal((await r.json()).model, 'gemini-3.5-flash');
});

test('tudo no limite: 429 honesto, sem inventar resposta', async () => {
  let calls = 0;
  const r = await chat(ENV, async () => { calls++; return statusReply(429); });
  const data = await r.json();
  assert.equal(r.status, 429);
  assert.equal(data.error, 'provider_rate_limited');
  assert.equal(calls, 6); // 3 modelos x 2 chaves
  assert.equal(data.attempts, 6);
});

test('health mostra cascata e contagem de chaves, sem vazar segredo', async () => {
  const r = await worker.fetch(new Request('https://x/health'), ENV);
  const text = await r.text();
  const data = JSON.parse(text);
  assert.equal(data.brainConfigured, true);
  assert.equal(data.keysConfigured, 2);
  assert.equal(data.autoFallback, true);
  assert.deepEqual(data.models, ['gemini-3.5-flash-lite', 'gemini-3.5-flash', 'gemini-2.5-flash']);
  assert.ok(!text.includes('chave-falsa'));
});

test('Fase1: rate limit barra força-bruta no /v1/session (31ª req/min = 429)', async () => {
  const env = { JARVIS_DEVICE_TOKEN: 'tok', GEMINI_API_KEY: 'k' };
  let last;
  for (let i = 0; i < 31; i++) {
    last = await worker.fetch(new Request('https://x/v1/session', {
      method: 'POST', headers: { Authorization: 'Bearer errado', 'cf-connecting-ip': '203.0.113.9' },
    }), env);
  }
  assert.equal(last.status, 429);
  assert.equal((await last.json()).error, 'rate_limited');
  // health continua livre
  const h = await worker.fetch(new Request('https://x/health',
    { headers: { 'cf-connecting-ip': '203.0.113.9' } }), env);
  assert.equal(h.status, 200);
});

test('Fase1: memórias não-string/gigantes são filtradas antes do Gemini', async () => {
  let seenBody = null;
  const env = { JARVIS_DEVICE_TOKEN: 'tok2', GEMINI_API_KEY: 'k' };
  const token = await sessionToken(env);
  const realFetch = globalThis.fetch;
  globalThis.fetch = async (url, opts) => { seenBody = JSON.parse(opts.body); return okReply('ok'); };
  try {
    const r = await worker.fetch(new Request('https://x/v1/chat', {
      method: 'POST',
      headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json', 'cf-connecting-ip': '203.0.113.10' },
      body: JSON.stringify({ message: 'oi', memories: [{ x: 1 }, 'a'.repeat(5000), 42, 'prefere curto'] }),
    }), env);
    assert.equal(r.status, 200);
  } finally { globalThis.fetch = realFetch; }
  const sys = seenBody.messages[0].content;
  assert.ok(sys.includes('prefere curto'));
  assert.ok(!sys.includes('[object Object]'));
  assert.ok(sys.length < 2000);
});

test('Fase1: corpo gigante = 413', async () => {
  const env = { JARVIS_DEVICE_TOKEN: 'tok3', GEMINI_API_KEY: 'k' };
  const token = await sessionToken(env);
  const r = await worker.fetch(new Request('https://x/v1/chat', {
    method: 'POST',
    headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json',
               'content-length': '999999', 'cf-connecting-ip': '203.0.113.11' },
    body: JSON.stringify({ message: 'oi' }),
  }), env);
  assert.equal(r.status, 413);
});

test('pair: código certo devolve device token uma vez; errado/expirado/reuso = 401', async () => {
  const env = { JARVIS_DEVICE_TOKEN: 'token-falso-pair', GEMINI_API_KEY: 'k',
    PAIR_CODE: '123456', PAIR_EXPIRES: String(Date.now() + 3600000) };
  const pair = (code, e = env) => worker.fetch(new Request('https://x/v1/pair', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ code }),
  }), e);
  assert.equal((await pair('000000')).status, 401);
  const ok = await pair('123456');
  assert.equal(ok.status, 200);
  assert.equal((await ok.json()).deviceToken, 'token-falso-pair');
  assert.equal((await pair('123456')).status, 401); // reuso
  const expired = { ...env, PAIR_CODE: '654321', PAIR_EXPIRES: String(Date.now() - 1000) };
  assert.equal((await pair('654321', expired)).status, 401);
  const health = await worker.fetch(new Request('https://x/health'), env);
  assert.equal((await health.json()).pairConfigured, true);
});

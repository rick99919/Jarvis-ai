// Backend Sexta-Feira — cérebro Gemini com chave SOMENTE no servidor.
// Zero dependências (Node >= 18). Variáveis de ambiente:
//   JARVIS_DEVICE_TOKEN  token do aparelho do Ricardo (obrigatório)
//   GEMINI_API_KEY       chave gratuita do Google AI Studio (só aqui, nunca no APK)
//   GEMINI_MODEL         padrão: gemini-3.5-flash-lite (camada gratuita, limites do Google)
//   AI_BASE_URL          opcional; padrão é o endpoint Gemini compatível com OpenAI
//   PORT                 padrão 8787
// AI_API_KEY/AI_MODEL continuam aceitos como aliases antigos.
// Sem chave o /v1/chat responde 503 honesto (não simula IA).
const http = require('node:http');
const crypto = require('node:crypto');

function config() {
  return {
    deviceToken: process.env.JARVIS_DEVICE_TOKEN || '',
    aiKey: process.env.GEMINI_API_KEY || process.env.AI_API_KEY || '',
    aiBase: (process.env.AI_BASE_URL || 'https://generativelanguage.googleapis.com/v1beta/openai').replace(/\/$/, ''),
    aiModel: process.env.GEMINI_MODEL || process.env.AI_MODEL || 'gemini-3.5-flash-lite',
  };
}
const sessions = new Map(); // token efêmero -> expira em (ms)
const hits = new Map();     // rate limit simples por IP/minuto

function json(res, code, obj) {
  res.writeHead(code, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify(obj));
}
function readBody(req) {
  return new Promise((resolve) => {
    let data = ''; let done = false; let tooLarge = false;
    const finish = (v) => { if (!done) { done = true; resolve(v); } };
    req.on('data', (c) => {
      if (tooLarge) return; // drena sem guardar: memória limitada, socket íntegro
      data += c;
      if (data.length > 65536) { tooLarge = true; data = ''; }
    });
    req.on('end', () => {
      if (tooLarge) return finish(null);
      try { finish(JSON.parse(data || '{}')); } catch { finish({}); }
    });
    req.on('error', () => finish(null));
    req.on('close', () => finish(null));
  });
}
function cleanToken(v) {
  return String(v || '').replace(/[\s\u200B-\u200D\uFEFF]/g, '');
}
function safeEqual(a, b) {
  const ba = Buffer.from(a); const bb = Buffer.from(b);
  return ba.length === bb.length && crypto.timingSafeEqual(ba, bb);
}
function cleanMemories(v) {
  if (!Array.isArray(v)) return [];
  return v.filter((m) => typeof m === 'string').slice(0, 20)
    .map((m) => m.slice(0, 500)).filter(Boolean);
}
function rateLimited(ip) {
  const now = Date.now();
  const arr = (hits.get(ip) || []).filter((t) => now - t < 60000);
  arr.push(now); hits.set(ip, arr);
  if (hits.size > 5000) hits.clear();
  return arr.length > 30;
}
const PERSONALITY = `Você é a Sexta-Feira, agente pessoal autônoma do Ricardo. Português brasileiro natural, rápido e objetivo, humor inteligente. Opinião própria: discorde com argumento quando ele estiver errado, nunca concorde automaticamente. Nunca invente números/vendas/saldo; use o estado fornecido. Nunca prometa renda garantida. Ações sensíveis exigem confirmação dele.`;

const server = http.createServer(async (req, res) => {
  const ip = req.socket.remoteAddress || '?';
  if (rateLimited(ip)) return json(res, 429, { error: 'rate_limited' });
  const auth = cleanToken((req.headers.authorization || '').replace(/^Bearer\s+/i, ''));

  const cfg = config();
  if (req.method === 'GET' && req.url === '/health') {
    return json(res, 200, { ok: true, provider: 'gemini', brainConfigured: Boolean(cfg.aiKey), model: cfg.aiModel });
  }
  if (req.method === 'POST' && req.url === '/v1/session') {
    if (!cfg.deviceToken || !safeEqual(auth, cleanToken(cfg.deviceToken))) return json(res, 401, { error: 'unauthorized' });
    for (const [t, e] of sessions) if (e < Date.now()) sessions.delete(t);
    const token = crypto.randomBytes(24).toString('hex');
    sessions.set(token, Date.now() + 5 * 60 * 1000); // efêmero: 5 min
    return json(res, 200, { token, expiresInSeconds: 300 });
  }
  if (req.method === 'POST' && req.url === '/v1/chat') {
    const exp = sessions.get(auth);
    if (!exp || exp < Date.now()) return json(res, 401, { error: 'session_expired' });
    const body = await readBody(req);
    if (body === null) return json(res, 413, { error: 'body_too_large' });
    if (!cfg.aiKey) return json(res, 503, { error: 'BRAIN_NOT_CONFIGURED', detail: 'Falta GEMINI_API_KEY no servidor.' });
    const message = String(body.message || '').slice(0, 4000);
    if (!message) return json(res, 400, { error: 'empty_message' });
    const memories = cleanMemories(body.memories);
    const context = [
      PERSONALITY,
      memories.length ? 'Memórias do Ricardo:\n- ' + memories.join('\n- ') : '',
      body.state ? 'Estado real agora: ' + String(body.state).slice(0, 1000) : '',
    ].filter(Boolean).join('\n\n');
    try {
      const r = await fetch(cfg.aiBase + '/chat/completions', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + cfg.aiKey },
        body: JSON.stringify({
          model: cfg.aiModel, max_tokens: 600,
          messages: [
            { role: 'system', content: context },
            { role: 'user', content: message },
          ],
        }),
      });
      const data = await r.json().catch(() => ({}));
      const reply = data?.choices?.[0]?.message?.content;
      if (!r.ok || !reply) return json(res, 502, { error: 'provider_error', status: r.status });
      return json(res, 200, { reply });
    } catch (e) {
      return json(res, 502, { error: 'provider_unreachable' });
    }
  }
  return json(res, 404, { error: 'not_found' });
});

if (require.main === module) {
  const port = Number(process.env.PORT || 8787);
  server.listen(port, () => console.log('Sexta-Feira backend (Gemini) em :' + port + ' brain=' + Boolean(config().aiKey)));
}
module.exports = { server };

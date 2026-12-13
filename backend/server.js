// Backend Jarvis — cérebro por API com chave SOMENTE no servidor.
// Zero dependências (Node >= 18). Variáveis de ambiente:
//   JARVIS_DEVICE_TOKEN  token do aparelho do Ricardo (obrigatório)
//   AI_API_KEY           chave do provedor de IA (só aqui, nunca no APK)
//   AI_BASE_URL          ex.: https://api.openai.com/v1  (compatível OpenAI)
//   AI_MODEL             ex.: gpt-4o-mini
//   PORT                 padrão 8787
// Sem AI_API_KEY o /v1/chat responde 503 honesto (não simula IA).
const http = require('node:http');
const crypto = require('node:crypto');

const DEVICE_TOKEN = process.env.JARVIS_DEVICE_TOKEN || '';
const AI_KEY = process.env.AI_API_KEY || '';
const AI_BASE = (process.env.AI_BASE_URL || 'https://api.openai.com/v1').replace(/\/$/, '');
const AI_MODEL = process.env.AI_MODEL || 'gpt-4o-mini';
const sessions = new Map(); // token efêmero -> expira em (ms)
const hits = new Map();     // rate limit simples por IP/minuto

function json(res, code, obj) {
  res.writeHead(code, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify(obj));
}
function readBody(req) {
  return new Promise((resolve) => {
    let data = '';
    req.on('data', (c) => { data += c; if (data.length > 65536) req.destroy(); });
    req.on('end', () => { try { resolve(JSON.parse(data || '{}')); } catch { resolve({}); } });
  });
}
function rateLimited(ip) {
  const now = Date.now();
  const arr = (hits.get(ip) || []).filter((t) => now - t < 60000);
  arr.push(now); hits.set(ip, arr);
  return arr.length > 30;
}
const PERSONALITY = `Você é a Jarvis, assistente pessoal do Ricardo. Português brasileiro natural, rápido e objetivo, humor inteligente. Opinião própria: discorde com argumento quando ele estiver errado, nunca concorde automaticamente. Nunca invente números/vendas/saldo; use o estado fornecido. Nunca prometa renda garantida. Ações sensíveis exigem confirmação dele.`;

const server = http.createServer(async (req, res) => {
  const ip = req.socket.remoteAddress || '?';
  if (rateLimited(ip)) return json(res, 429, { error: 'rate_limited' });
  const auth = (req.headers.authorization || '').replace(/^Bearer\s+/i, '');

  if (req.method === 'GET' && req.url === '/health') {
    return json(res, 200, { ok: true, brainConfigured: Boolean(AI_KEY), model: AI_MODEL });
  }
  if (req.method === 'POST' && req.url === '/v1/session') {
    if (!DEVICE_TOKEN || auth !== DEVICE_TOKEN) return json(res, 401, { error: 'unauthorized' });
    const token = crypto.randomBytes(24).toString('hex');
    sessions.set(token, Date.now() + 5 * 60 * 1000); // efêmero: 5 min
    return json(res, 200, { token, expiresInSeconds: 300 });
  }
  if (req.method === 'POST' && req.url === '/v1/chat') {
    const exp = sessions.get(auth);
    if (!exp || exp < Date.now()) return json(res, 401, { error: 'session_expired' });
    if (!AI_KEY) return json(res, 503, { error: 'BRAIN_NOT_CONFIGURED', detail: 'Falta AI_API_KEY no servidor.' });
    const body = await readBody(req);
    const message = String(body.message || '').slice(0, 4000);
    if (!message) return json(res, 400, { error: 'empty_message' });
    const memories = Array.isArray(body.memories) ? body.memories.slice(0, 20) : [];
    const context = [
      PERSONALITY,
      memories.length ? 'Memórias do Ricardo:\n- ' + memories.join('\n- ') : '',
      body.state ? 'Estado real agora: ' + String(body.state).slice(0, 1000) : '',
    ].filter(Boolean).join('\n\n');
    try {
      const r = await fetch(AI_BASE + '/chat/completions', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + AI_KEY },
        body: JSON.stringify({
          model: AI_MODEL, max_tokens: 600,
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
  server.listen(port, () => console.log('Jarvis backend em :' + port + ' brain=' + Boolean(AI_KEY)));
}
module.exports = { server };

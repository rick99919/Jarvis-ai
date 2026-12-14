// Sexta-Feira backend — Cloudflare Worker (plano gratuito, HTTPS, sem dormir).
// Mesmos endpoints do server.js: GET /health, POST /v1/session, POST /v1/chat.
// Segredos (wrangler secret / dashboard): GEMINI_API_KEY, JARVIS_DEVICE_TOKEN.
// Pareamento (14/12/2026): PAIR_CODE (6 dígitos) + PAIR_EXPIRES (epoch ms).
// POST /v1/pair {code} devolve o device token UMA vez dentro da validade.
// Limite honesto: sem storage, "uso único" é por isolate (memória do Worker)
// + expiração curta + freio de tentativas por IP; após parear, apague
// PAIR_CODE/PAIR_EXPIRES do dashboard para fechar a porta de vez.
// Opcional: GEMINI_API_KEY_2 (segunda chave gratuita; entra sozinha se a
// primeira bater no limite). Nunca cole chave nenhuma neste arquivo.
// Token de sessão é stateless: expira-em + HMAC-SHA256 com o token do aparelho,
// porque Workers não garantem memória entre requisições.
//
// Troca automática (aprovada pelo Ricardo em 13/12/2026): se o Gemini
// responder 429 (limite da camada gratuita), 404 (modelo indisponível) ou
// 5xx, o Worker tenta sozinho, nesta ordem, sem o Ricardo fazer nada:
//   modelo principal na chave 1 → modelo principal na chave 2 (se houver)
//   → modelo alternativo 1 na chave 1 → alternativo 1 na chave 2
//   → modelo alternativo 2 na chave 1 → alternativo 2 na chave 2
// A lista pode ser trocada sem mexer no código com a variável GEMINI_MODELS
// (nomes separados por vírgula, o primeiro é o principal).
const PERSONALITY = `Você é a Sexta-Feira, agente pessoal autônoma do Ricardo. Português brasileiro natural, rápido e objetivo, humor inteligente. Opinião própria: discorde com argumento quando ele estiver errado, nunca concorde automaticamente. Nunca invente números/vendas/saldo; use o estado fornecido. Nunca prometa renda garantida. Ações sensíveis exigem confirmação dele.`;

const DEFAULT_MODELS = ['gemini-3.5-flash-lite', 'gemini-3.5-flash', 'gemini-2.5-flash'];
// Status que valem tentar o próximo modelo/chave em vez de desistir.
const RETRYABLE = new Set([404, 429, 500, 502, 503]);

function json(code, obj) {
  return new Response(JSON.stringify(obj), { status: code, headers: { 'Content-Type': 'application/json' } });
}
async function hmacHex(secret, msg) {
  const key = await crypto.subtle.importKey('raw', new TextEncoder().encode(secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  const sig = await crypto.subtle.sign('HMAC', key, new TextEncoder().encode(msg));
  return [...new Uint8Array(sig)].map((b) => b.toString(16).padStart(2, '0')).join('');
}
// Token do aparelho sem nenhum espaço/invisível: o app faz a mesma limpeza,
// então espaço acidental ao digitar na Cloudflare ou no celular não trava.
// (O token não deve depender de espaços — use só letras e números.)
function cleanToken(v) {
  return String(v || '').replace(/[\s\u200B-\u200D\uFEFF]/g, '');
}
function safeEqual(a, b) {
  if (a.length !== b.length) return false;
  let d = 0; for (let i = 0; i < a.length; i++) d |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return d === 0;
}
function modelChain(env) {
  const fromEnv = String(env.GEMINI_MODELS || '').split(',').map((s) => s.trim()).filter(Boolean);
  const primary = String(env.GEMINI_MODEL || '').trim();
  const chain = fromEnv.length ? fromEnv : [primary || DEFAULT_MODELS[0], ...DEFAULT_MODELS.slice(1)];
  return [...new Set(chain)];
}
// Rate limit por IP (best-effort por isolate; a Cloudflare pode rodar
// vários isolates, então é freio contra força-bruta/queima de cota, não
// garantia absoluta — limite duro é o binding Rate Limiting da conta).
const hits = new Map();
function rateLimited(ip) {
  const now = Date.now();
  const arr = (hits.get(ip) || []).filter((t) => now - t < 60000);
  arr.push(now); hits.set(ip, arr);
  if (hits.size > 5000) hits.clear();
  return arr.length > 30;
}
// Memórias vêm do cliente: só strings curtas, nunca objetos gigantes.
function cleanMemories(v) {
  if (!Array.isArray(v)) return [];
  return v.filter((m) => typeof m === 'string').slice(0, 20)
    .map((m) => m.slice(0, 500)).filter(Boolean);
}
// Freio extra do pareamento: máx. 5 tentativas por IP a cada 10 min
// (best-effort por isolate, igual ao rate limit geral).
const pairHits = new Map();
const usedPairCodes = new Set();
function pairRateLimited(ip) {
  const now = Date.now();
  const arr = (pairHits.get(ip) || []).filter((t) => now - t < 10 * 60000);
  arr.push(now); pairHits.set(ip, arr);
  if (pairHits.size > 5000) pairHits.clear();
  return arr.length > 5;
}
function apiKeys(env) {
  return [...new Set([env.GEMINI_API_KEY, env.GEMINI_API_KEY_2]
    .map((k) => String(k || '').trim()).filter(Boolean))];
}

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const auth = cleanToken((req.headers.get('authorization') || '').replace(/^Bearer\s+/i, ''));
    const deviceToken = cleanToken(env.JARVIS_DEVICE_TOKEN);
    const models = modelChain(env);
    const keys = apiKeys(env);
    const aiBase = (env.AI_BASE_URL || 'https://generativelanguage.googleapis.com/v1beta/openai').replace(/\/$/, '');
    const ip = req.headers.get('cf-connecting-ip') || 'sem-ip';
    if (url.pathname !== '/health' && rateLimited(ip)) {
      return json(429, { error: 'rate_limited', detail: 'Muitas requisições. Tente de novo em um minuto.' });
    }

    if (req.method === 'GET' && url.pathname === '/health') {
      return json(200, {
        ok: true, provider: 'gemini', brainConfigured: keys.length > 0,
        model: models[0], models, keysConfigured: keys.length, autoFallback: true,
        pairConfigured: String(env.PAIR_CODE || '').replace(/\D/g, '').length === 6 &&
          Number(env.PAIR_EXPIRES || 0) > Date.now(),
      });
    }
    if (req.method === 'POST' && url.pathname === '/v1/pair') {
      if (pairRateLimited(ip)) return json(429, { error: 'rate_limited' });
      if (Number(req.headers.get('content-length') || 0) > 4096) return json(413, { error: 'body_too_large' });
      const body = await req.json().catch(() => ({}));
      const code = String(body.code || '').replace(/\D/g, '');
      const pairCode = String(env.PAIR_CODE || '').replace(/\D/g, '');
      const pairExpires = Number(env.PAIR_EXPIRES || 0);
      const valid = deviceToken && pairCode.length === 6 && code.length === 6 &&
        pairExpires > Date.now() && safeEqual(code, pairCode) && !usedPairCodes.has(code);
      if (!valid) return json(401, { error: 'unauthorized' });
      usedPairCodes.add(code);
      return json(200, { deviceToken });
    }
    if (req.method === 'POST' && url.pathname === '/v1/session') {
      if (!deviceToken || !safeEqual(auth, deviceToken)) return json(401, { error: 'unauthorized' });
      const exp = Date.now() + 5 * 60 * 1000;
      const token = exp + '.' + (await hmacHex(deviceToken, String(exp)));
      return json(200, { token, expiresInSeconds: 300 });
    }
    if (req.method === 'POST' && url.pathname === '/v1/chat') {
      const [expStr, sig] = auth.split('.');
      const exp = Number(expStr);
      if (!deviceToken || !exp || exp < Date.now() || exp > Date.now() + 10 * 60 * 1000 || !sig ||
          !safeEqual(sig, await hmacHex(deviceToken, expStr))) {
        return json(401, { error: 'session_expired' });
      }
      if (!keys.length) return json(503, { error: 'BRAIN_NOT_CONFIGURED', detail: 'Falta GEMINI_API_KEY no servidor.' });
      if (Number(req.headers.get('content-length') || 0) > 65536) {
        return json(413, { error: 'body_too_large' });
      }
      const body = await req.json().catch(() => ({}));
      const message = String(body.message || '').slice(0, 4000);
      if (!message) return json(400, { error: 'empty_message' });
      const memories = cleanMemories(body.memories);
      const context = [
        PERSONALITY,
        memories.length ? 'Memórias do Ricardo:\n- ' + memories.join('\n- ') : '',
        body.state ? 'Estado real agora: ' + String(body.state).slice(0, 1000) : '',
      ].filter(Boolean).join('\n\n');

      // Cascata automática: modelo por modelo, chave por chave.
      const deadKeys = new Set(); // chave recusada (401/403): não insiste nela
      let attempts = 0;
      let lastStatus = 0;
      let sawRateLimit = false;
      for (const model of models) {
        for (let ki = 0; ki < keys.length; ki++) {
          if (deadKeys.has(ki)) continue;
          attempts++;
          let r;
          try {
            r = await fetch(aiBase + '/chat/completions', {
              method: 'POST',
              headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + keys[ki] },
              body: JSON.stringify({
                model, max_tokens: 600,
                messages: [
                  { role: 'system', content: context },
                  { role: 'user', content: message },
                ],
              }),
            });
          } catch (e) {
            lastStatus = 0; // rede: tenta o próximo da cascata
            continue;
          }
          const data = await r.json().catch(() => ({}));
          const reply = data?.choices?.[0]?.message?.content;
          if (r.ok && reply) {
            return json(200, { reply, model, keyUsed: ki + 1, attempts, fallback: attempts > 1 });
          }
          lastStatus = r.status;
          if (r.status === 429) sawRateLimit = true;
          if (r.status === 401 || r.status === 403) { deadKeys.add(ki); continue; }
          if (!RETRYABLE.has(r.status)) {
            return json(502, { error: 'provider_error', status: r.status, attempts });
          }
          // 429/404/5xx: cai para a próxima chave/modelo sozinho.
        }
      }
      if (sawRateLimit) {
        return json(429, {
          error: 'provider_rate_limited', status: 429, attempts,
          detail: 'Limite gratuito atingido em todos os modelos/chaves configurados. Tente de novo em alguns minutos.',
        });
      }
      return json(502, { error: 'provider_error', status: lastStatus, attempts });
    }
    return json(404, { error: 'not_found' });
  },
};

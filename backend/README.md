# Backend Jarvis — cérebro por API

Servidor Node sem dependências. A chave do provedor de IA fica **só aqui**, nunca no APK.

## Rodar
```bash
JARVIS_DEVICE_TOKEN=<token-do-aparelho> AI_API_KEY=<chave-do-provedor> \
AI_BASE_URL=https://api.openai.com/v1 AI_MODEL=gpt-4o-mini node server.js
```
Testes: `node --test` (4 testes: health, auth, token efêmero, 503 sem chave).

## Endpoints
- `GET /health` — diz se o cérebro está configurado.
- `POST /v1/session` (Bearer = token do aparelho) — emite token efêmero de 5 min.
- `POST /v1/chat` (Bearer = token efêmero) — `{message, memories[], state}` → `{reply}`.
  Sem `AI_API_KEY`: `503 BRAIN_NOT_CONFIGURED` (não simula IA).

## O que falta pra ligar o cérebro de verdade
1. Conta num provedor de IA com cobrança ativa (ex.: OpenAI) e a chave `AI_API_KEY`.
2. Um lugar pra hospedar este servidor com HTTPS (ex.: VPS/Render/Railway) e a URL pública.
3. Definir `JARVIS_DEVICE_TOKEN` no servidor e o mesmo valor em `Config.kt` (DEVICE_TOKEN) + `BACKEND_URL`.

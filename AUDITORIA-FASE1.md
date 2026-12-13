# Sexta-Feira — Fase 1: Auditoria integral, diagnóstico e correções

Data: 2026-12-13. Escopo: `~/workspace/jarvis-android/` (Kotlin APK v1.4.2→1.4.3,
backend Cloudflare Worker + `server.js` Node, Gemini, SQLite, voz pt-BR,
widget). Nada reconstruído, nada removido. Backup prévio:
`backups/pre-fase1-2026-12-13.zip` (sha256 0f3195e2…3149).

## O que existe de verdade hoje (verificado no código)

- APK Kotlin (11 arquivos, ~1.900 linhas): esfera dourada, chat com histórico
  local (100 msgs), memória SQLite (`lembra que…/o que você lembra/esquece`),
  personalidade com discordância local, voz nativa pt-BR (TTS + reconhecedor
  com watchdogs e fallback p/ janela do sistema), widget + WorkManager 15min.
- Cérebro: `BrainClient` → Worker Cloudflare (`/health`, `/v1/session` HMAC
  5min, `/v1/chat`) → Gemini com cascata automática de 3 modelos × até 2
  chaves. Chave do Gemini só no secret da Cloudflare; nenhum segredo no
  código/APK (grep limpo). Health ao vivo conferido em 13/12: ok, 1 chave.
- Estado comercial lido de `estado.json` público no GitHub (somente leitura).
- Testes existentes: 10 (5 Worker + 5 server), todos passando antes.

## Problemas encontrados e CORRIGIDOS nesta fase

1. **`esquece %` apagaria TODAS as memórias** — `forget/search` usavam
   `LIKE '%termo%'` sem escapar curingas (`%`, `_`). Corrigido com
   `ESCAPE '\'` + escape; validado em SQLite real.
2. **Comandos de memória falhavam em silêncio** — "guarda isso: X",
   "lembre-se que X", "anota aí: X" caíam pro cérebro e nada era guardado;
   "apaga a memória sobre X" extraía o termo errado. Parser refeito,
   tolerante a acento.
3. **Token recusado aparecia como "Cérebro conectado"** ao reabrir o app
   (bastava existir token salvo). Agora só mostra conectado após aceite
   real do servidor (`device_token_verified`).
4. **`allowBackup=true`** expunha token do aparelho, histórico e memória
   em backup do Android. Agora `false`.
5. **Worker sem rate limit** (força-bruta no token / queima de cota Gemini),
   corpo sem teto e memórias do cliente sem validação (objetos gigantes
   viravam `[object Object]` no prompt). Adicionados: 30 req/min/IP
   (best-effort por isolate), teto 64KB → 413, memórias só strings ≤500
   chars (máx. 20), sessão com expiração máxima de 10min.
6. **`server.js` divergia do Worker**: comparação de token não-constante e
   sem limpeza de espaços, `Map` de sessões/hits crescendo sem limite,
   corpo gigante destruía o socket e o cliente nunca recebia o 413.
   Paridade aplicada + drenagem sem guardar em memória.
7. **Identidade/versão inconsistentes**: prompt dizia "Você é a Jarvis",
   `ChatEngine` idem, diagnóstico mostrava v1.4.1 num APK 1.4.2. Corrigido
   p/ Sexta-Feira; versão 1.4.3 (versionCode 15).
8. **Rede sem teto/fechamento**: `BrainClient`/`JarvisRepository` liam
   resposta ilimitada e não desconectavam; `ask()` ignorava o status da
   sessão. Teto de 256KB, `disconnect()` em `finally`, status conferido.
9. `ChatEngine.fmt` usava locale padrão + troca de ponto (quebrava milhar);
   agora pt-BR.

## Arquivos modificados

- `app/src/main/java/com/ricardo/jarvis/MemoryStore.kt`
- `app/src/main/java/com/ricardo/jarvis/MainActivity.kt`
- `app/src/main/java/com/ricardo/jarvis/BrainClient.kt`
- `app/src/main/java/com/ricardo/jarvis/JarvisState.kt`
- `app/src/main/java/com/ricardo/jarvis/Personality.kt`
- `app/src/main/java/com/ricardo/jarvis/ChatEngine.kt`
- `app/src/main/AndroidManifest.xml` (allowBackup=false)
- `app/build.gradle` (1.4.3 / versionCode 15)
- `backend/cloudflare/worker.js`, `backend/cloudflare/worker.test.mjs` (+3 testes)
- `backend/server.js`, `backend/test/server.test.js` (+2 testes)
- `AUDITORIA-FASE1.md` (este relatório)

## Testes

- Backend: **15/15 passando** (`node --test test/server.test.js
  cloudflare/worker.test.mjs`), incluindo os 5 novos da Fase 1.
- Escape de LIKE validado em SQLite real (`%`, `_`, `a_b`, `100%`).
- Sintaxe JS conferida (`node --check`).
- Kotlin: sem Java/Gradle nesta VM — compilação provada pelo build do
  GitHub Actions após o push (ver relatório da entrega). Voz/memória no
  aparelho continuam dependendo de teste do Ricardo no celular; nada aqui
  declara voz ou cérebro-no-celular como confirmados.

## Diagnóstico — o que falta por fase (riscos e ordem)

- **Fase 2 (memória inteligente)**: hoje é lista cronológica; envio ao
  Gemini são as 20 mais recentes, sem relevância, sem curto/longo prazo,
  sem fonte/confiança, sem contradição, sem resumo. Schema v1 sem
  `updated_at`/categoria real. Risco: migração SQLite precisa preservar
  memórias existentes (onUpgrade hoje é vazio).
- **Fase 3 (motor de autonomia)**: não existe no APK/backend — conversa é
  1 pergunta → 1 resposta, sem histórico enviado ao Gemini, sem objetivos,
  plano, tarefas persistentes ou recuperação. A autonomia comercial atual
  roda fora do APK (ciclos no servidor Muse), não dentro da Sexta-Feira.
- **Fase 4 (ferramentas)**: nenhuma ferramenta real no app (sem busca web,
  documentos, lembretes, cálculos). Exige arquitetura de ferramentas com
  validação/log e níveis de autorização (leitura/preparação/execução/
  crítico) — hoje só há regra textual no prompt.
- **Fase 5 (segundo plano)**: só widget/WorkManager de 15min. Sem
  Foreground Service, notificações, fila de tarefas ou retomada pós-reboot.
  Android limita: nada de escuta permanente garantida.
- **Fase 6 (voz)**: base boa (watchdogs/fallback), mas sem interrupção
  (barge-in), sem wake-word, sem ajustes de voz/velocidade, e a escuta
  direta ainda não foi confirmada de ponta a ponta no aparelho do Ricardo.
- **Fase 7 (segurança/testes)**: token em SharedPreferences em texto puro
  (mitigado: backup desligado; ideal: EncryptedSharedPreferences/Keystore);
  chave de assinatura versionada em repo público com senha no
  `build.gradle` — trade-off conhecido p/ instalar por cima; trocar a chave
  exige desinstalar uma vez (decisão do Ricardo). Release sem minify,
  APK debug distribuído, sem testes Android/CI de backend, `estado.json`
  público, health expõe modelos/contagem de chaves (baixo risco).
  Pendência do Ricardo: rotacionar a chave Gemini colada no chat em
  13/12 e, se quiser, adicionar `GEMINI_API_KEY_2`.
- **Estrutura**: `MainActivity` monolítica (861 linhas, 65 `catch
  Throwable` que engolem erro) e `VoiceManager` (465) — refatorar por
  módulos nas fases seguintes, sem quebrar comportamento.
- **Custo**: tudo em camada gratuita (Cloudflare + Gemini free). Worker
  rate limit é por isolate; limite duro exigiria binding pago/Rate
  Limiting da conta — não necessário agora.

## Critério de conclusão (estado honesto)

Hoje ela: lembra entre sessões (básico), conversa com Gemini, discorda com
fundamento, fala/ouve com fallback, mostra estado real. Ainda NÃO: entende
objetivo complexo, planeja, usa ferramentas, executa tarefas autorizadas,
verifica resultados, recupera interrupções ou trabalha em segundo plano
além do widget. Isso é exatamente o trabalho das Fases 2–7, nesta ordem.

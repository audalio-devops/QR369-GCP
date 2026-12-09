# Estudo do Fillipo e Plano de Implementação da Antonella (Prospecção por Telefone Fixo)

Dez 08, 2026 · branch `telnyx-voicebot`

> **Alinhamentos recebidos (08/12/2026), ainda não incorporados ao corpo do plano:**
> 1. A Antonella fará **somente prospecção**, sem atendimento virtual. Sai o item "Atendente Virtual → Antonella" da Fase 5. O painel de chamadas (lista, transcrição, áudio, ligação de teste) passa a ser, se mantido, uma seção do painel de Prospecção da Antonella.
> 2. A **porta da Antonella é a 8087**, já configurada no `telnyx-voicebot`. A porta 8088 proposta para o `prospecting-service-antonella` deve ser revista junto com a escolha de arquitetura da seção 5 (onde fica o orquestrador da campanha).

## 1. Resumo

O Fillipo não é um serviço único. Ele é a soma de três peças configuradas por variáveis de ambiente:

1. **`prospecting-service`** (porta 8081) faz o disparo ativo: lê a fila de leads, valida o telefone, envia a mensagem de abertura pelo Z-API, registra auditoria e espera um intervalo aleatório.
2. **`virtual-assistant`** (porta 8080) é o cérebro da conversa: recebe o webhook do Z-API, conversa usando Spring AI com Claude, RAG em pgvector e memória no Redis, e responde pelo WhatsApp.
3. **`frontend-app`** tem duas telas: um chat de teste com o Fillipo e o painel de prospecção (Iniciar, Parar, Status e Auditoria).

O Luiggi já provou que essa estrutura se replica **sem duplicar código**: ele usa a mesma imagem com outro `PROSPECTING_SEGMENTO`, outras mensagens, outro prompt e outra porta.

A Antonella muda a natureza do canal. A conversa deixa de ser texto assíncrono e vira voz síncrona, e quem conversa é o **AI Assistant da Telnyx**, não o `virtual-assistant`. O `telnyx-voicebot` já resolve a parte de telefonia: discagem, transcrição, MP3, custo, classificação HOT/COLD e alerta no WhatsApp. **Falta o orquestrador de campanha**, que é exatamente o papel do `prospecting-service`.

**Recomendação:** criar uma terceira instância do `prospecting-service` (`prospecting-service-antonella`) com um **canal de contato plugável** (`WHATSAPP` | `VOICE`). Assim reaproveitamos fila, horário, intervalo, auditoria, scripts de cron e o painel do frontend como estão. O `telnyx-voicebot` continua sendo apenas o "motor de ligação".

---

## 2. Estudo do Fillipo

### 2.1 Arquitetura

```
                   cron 08:00 seg-sex (exceto feriados.txt)
                                │ POST /prospecting-account
                                ▼
┌──────────────────────── prospecting-service :8081 ────────────────────────┐
│ fila: prospecting_data_source (status IS NULL, segmento, prioridade ASC)  │
│ → valida tel (regex BR + já contactado? + Z-API phone-exists)             │
│ → grava prospecting_processed → sorteia msg_contador_{1..6}.txt           │
│ → Z-API send-text → POST VA /chat/initial-contact (grava no Redis)        │
│ → prospecting_audit → sleep aleatório (5–22 min, respeitando 16:40)       │
└───────────────────────────────────────────────────────────────────────────┘
                                │ resposta do lead no WhatsApp
                                ▼
Z-API webhook → nginx /webhooks → virtual-assistant :8080
   WebhookProtectionService (fromMe, grupo, dedup 5 min, rate limit 10/tel, 50 global)
   → áudio? transcreve via AssemblyAI → ChatService.chat(conversationId = "fillipo:<phone>")
   → ChatClient (system-prompt.st + RAG pgvector + Redis, 20 msgs, TTL 7d + CNPJTools)
   → resposta contém [NAO_RESPONDER]? silêncio : Z-API send-text
```

### 2.2 Modo de trabalho: prospecção ativa

Arquivo principal: [ProspectingAccountService.java](../../prospecting-service/src/main/java/br/com/ia369/prospecting_service/service/ProspectingAccountService.java)

| Etapa | Comportamento | Onde |
| --- | --- | --- |
| Disparo | `POST /prospecting-account` responde 202 (ou 409 se já estiver rodando). O loop é `@Async`, com um `AtomicBoolean isRunning` em memória. | Controller, `startProspecting()` |
| Fila | `findPendentesPorSegmento(segmento)`: `status IS NULL`, ordem por `prioridade ASC`. No segmento CONTADORES, inclui registros com `segmento` nulo. | linha 145 |
| Horário | Segunda a sexta, de 08:00 a 16:40. Leads cuja `razao_social` começa com `TesteControlado` ignoram o horário. | `dentroDoHorario()` linha 377 |
| Telefone | Normaliza para `55+DDD+número`, aceita fixo (`[2-5]xxxxxxx`) ou celular (`9xxxxxxxx`), descarta número já contactado em **qualquer** segmento e confirma `phoneExists` no Z-API. | [PhoneValidationService.java:31](../../prospecting-service/src/main/java/br/com/ia369/prospecting_service/service/PhoneValidationService.java#L31) |
| Status do lead | O próprio telefone escolhido, ou "Nenhum telefone válido", ou "Número já contactado". | `processarLead()` linha 287 |
| Envio | Sorteia uma entre N mensagens em `.txt` (anti-bloqueio), envia pelo Z-API e registra a mensagem no Redis do VA para dar contexto à conversa. | `enviarMensagem()` linha 334 |
| Ritmo | Sorteia T entre min e max minutos. Se T ultrapassar 16:40, ajusta para 16:39 ou encerra. | `aguardarIntervalo()` |
| Falhas | Z-API desconectada interrompe o loop e alimenta `lastError`. Erro em um lead é auditado e o loop segue para o próximo. | catch no loop |
| Parada | `DELETE` liga `shouldStop`, que é verificado entre leads. | `stop()` |

**Tabelas:** `prospecting_data_source` (fila), `prospecting_processed` (contatados: `status` = "Contato Inicial"; `data_resposta` existe mas **não é preenchida em nenhum lugar**), `prospecting_audit` (eventos por `segmento`).

**Operação:** [crontab.conf](../../prospecting-service/scripts/crontab.conf) inicia às 08:00 e para às 17:00, pulando [feriados.txt](../../feriados.txt). O `monitor-*.sh` (e-mail de alerta) está comentado no cron.

### 2.3 Modo de trabalho: conversa

- Prompt em [system-prompt.st](../../virtual-assistant/src/main/resources/prompts/system-prompt.st), com 254 linhas e 13 seções. As que mais importam para a Antonella:
  - **Regra Zero:** responder sempre que houver humano.
  - **Apresentação só na 1ª resposta.**
  - **Detecção de robô** (menu, URA, protocolo, mensagem de ausência) com no máximo uma tentativa, seguida de `[NAO_RESPONDER]`.
  - **Confidencialidade:** não citar fundos, parceiros ou clientes. **Nunca** informar taxa, prazo ou aprovação.
  - **Prospecção ativa:** sete aberturas, cenários de resposta e follow-up 1-2-3.
  - **Escalonamento ao Gustavo** e **encerramento**.
- O segundo assistente sai da mesma imagem com `ASSISTANT_ID`, `APP_PROMPT_*`, `PGVECTOR_TABLE_NAME` e `APP_RAG_DEFAULT_DOC_RESOURCE`.

### 2.4 Frontend

- [MainScreen.jsx](../../frontend-app/src/components/MainScreen.jsx) tem dois grupos de menu, **Atendente Virtual** (Fillipo, Luiggi) e **Prospecção** (Fillipo, Luiggi, Contatos em Geral). Cada item é um painel sempre montado, alternado por `isActive`.
- [PanelProspeccaoContadores.jsx](../../frontend-app/src/components/panels/PanelProspeccaoContadores.jsx) é **genérico** por props (`assistantId`, `assistantName`, `segmentName`, `baseEndpoint`, `icon`). Usa só `POST`/`DELETE` em `baseEndpoint` e `GET {base}/status` e `{base}/audit?limit=50`, com toasts e diálogo de confirmação. Do status, lê apenas `running` e `lastError`.
- [PanelChat.jsx](../../frontend-app/src/components/panels/PanelChat.jsx) é um chat SSE com `X-Conversation-Id` salvo no localStorage. Serve como bancada de teste do prompt.
- Roteamento: o proxy do Vite ([vite.config.js](../../frontend-app/vite.config.js)) e o nginx ([nginx/qr369](../../frontend-app/nginx/qr369)) reescrevem `/prospecting-account/luiggi` para `:8085/prospecting-account`. O sufixo do assistente é removido pelo proxy.

### 2.5 Pontos de atenção encontrados no estudo

1. **Não existe autenticação no backend.** O login é só um estado do React ([App.jsx](../../frontend-app/src/App.jsx)). Qualquer pessoa que alcance o nginx consegue chamar `POST /prospecting-account`. No WhatsApp o risco já existe. **Na voz, cada chamada custa dinheiro**, então a Antonella não pode herdar essa exposição.
2. **O nginx não tem rota para `/webhooks/telnyx/`.** O `location /webhooks` envia tudo para `:8080` (VA do Fillipo). Se o proxy de produção (`integra369.duckdns.org`) for outro, é preciso confirmar lá.
3. O deduplicador `existsByTelefoneValido` é **global, sem filtro de segmento nem de canal**. Hoje isso é o desejado, mas afeta a fila da Antonella (decisão D3).
4. Há diretórios vazios com nome errado na raiz do `telnyx-voicebot` (`srcmainjavabrcomia369atendente…`), sobras de um `mkdir` sem barras. Não estão no git e podem ser removidos.
5. O prompt da Antonella vive **só no portal da Telnyx**. O do Fillipo é versionado no repositório.

---

## 3. Estado atual do `telnyx-voicebot`

| Já existe | Lacuna para virar prospecção |
| --- | --- |
| `POST /api/v1/calls` (Bearer) com `to` E.164, `externalRef`, `variables` (dynamic variables da Telnyx) e `callbackUrl` com HMAC | Ninguém chama automaticamente: não há fila, horário, intervalo nem limite diário |
| Ciclo de status completo (`QUEUED`, `RINGING`, `IN_PROGRESS`, `ENDED`, `COLLECTING`, `COMPLETED`/`PARTIAL`, `NO_ANSWER`, `BUSY`, `FAILED`, `CANCELED`) | Não há política de rediscagem para não atendidas |
| Transcrição, MP3, custo (Session Analysis) e arquivo em `calls/<numero>/` | Não há tela no frontend para ver chamadas, ouvir o áudio ou ler a transcrição |
| Classificação HOT/COLD via Claude, com alerta WhatsApp quando HOT | Prompt do classificador fixo no código e genérico (sem contexto QR Gold) |
| AMD configurável (`TELNYX_MACHINE_DETECTION=disabled` hoje) | Caixa postal e URA consomem minutos de IA |
| `GET /api/v1/calls` paginado com filtros | Não sabe nada de CNPJ, razão social ou segmento (só `externalRef`) |

---

## 4. Mapeamento Fillipo → Antonella

| Conceito | Fillipo (WhatsApp) | Antonella (Fixo) |
| --- | --- | --- |
| Orquestrador | `prospecting-service` :8081 | `prospecting-service-antonella` :8088 (`PROSPECTING_CHANNEL=VOICE`) |
| Validação do canal | Z-API `phone-exists` | Regex de fixo (e talvez celular, D2) + blocklist do voicebot |
| Canal "conectado" | `zApiClient.isConnected()` | `GET telnyx-voicebot/actuator/health` |
| Abordagem | Sorteio de `msg_contador_{X}.txt` | Sorteio de `abordagem_id` enviado como dynamic variable `{{abordagem}}` |
| Envio | `send-text`, retorno imediato | `POST /api/v1/calls` e **espera o fim da chamada** (status terminal) |
| Contexto da conversa | Redis do VA (`/chat/initial-contact`) | Dynamic variables (`{{razao_social}}`, `{{abordagem}}`) |
| Cérebro | `virtual-assistant` + `system-prompt.st` + RAG | Telnyx AI Assistant (prompt no portal, versionado em repositório) |
| Resultado | Conversa contínua no WhatsApp | Pacote da chamada + HOT/COLD + melhor horário |
| Escalonamento | Texto ao cliente + Gustavo (manual) | Alerta WhatsApp automático ao Gustavo quando HOT (já existe) |
| Tela de bancada | PanelChat (chat SSE) | PanelChamadas (lista, transcrição, áudio, "ligação de teste") |
| Tela de prospecção | PanelProspeccaoContadores | **O mesmo componente**, com `baseEndpoint="/prospecting-account/antonella"` |

---

## 5. Arquitetura proposta

```
cron 09:00 ─► prospecting-service-antonella :8088  (mesma imagem, PROSPECTING_CHANNEL=VOICE)
                 │ fila / horário / intervalo / auditoria (código atual)
                 │ ContactChannel = VoiceChannel
                 │   POST  telnyx-voicebot:8087/api/v1/calls  (Bearer, rede Docker interna)
                 │   GET   /api/v1/calls/{id}  (polling até status terminal)
                 ▼
            telnyx-voicebot :8087 ─► Telnyx Call Control + AI Assistant "Antonella"
                 │ webhooks ◄─ nginx /webhooks/telnyx/ (público, Ed25519)
                 └─► coleta → classificação HOT/COLD → alerta Z-API ao Gustavo

frontend ─► /prospecting-account/antonella/**  (painel de prospecção + BFF de chamadas)
```

**Por que não colocar a campanha dentro do `telnyx-voicebot`:**

- Duplicaria fila, horário, intervalo, auditoria e painel, que já estão testados (71 testes) e em produção.
- O voicebot usa uma role de banco dedicada (least privilege, ver `.env.example`) e teria de ganhar acesso às tabelas de prospecção.
- Misturaria campanha com telefonia, quebrando a separação hexagonal que ele já tem.

**Por que polling e não callback:**

- O loop é síncrono e já dorme minutos entre leads. Fazer polling a cada 15 s no `GET /api/v1/calls/{id}`, com timeout de `CALL_TIMEOUT_SEC + CALL_TIME_LIMIT_SEC + margem` (cerca de 12 min), é simples e não exige endpoint público nem correlação em memória.
- O `callbackUrl` com HMAC continua disponível para uma evolução futura.

---

## 6. Plano de implementação por fases

Tamanho relativo: **P** ≈ até 1 dia, **M** ≈ 2–3 dias, **G** ≈ 4–5 dias.

### Fase 0: Pré-requisitos e higiene (P)

- [ ] Remover os diretórios vazios `telnyx-voicebot/srcmain*`.
- [ ] Exportar o prompt atual da Antonella do portal Telnyx para `telnyx-voicebot/docs/prompts/ANTONELLA_PROMPT_v1.md`, que passa a ser a fonte da verdade.
- [ ] Rota nginx `location /webhooks/telnyx/ → 127.0.0.1:8087`, **declarada antes de `location /webhooks`**. Confirmar no proxy de produção.
- [ ] Fechar as decisões D1–D8 (seção 7), em especial a regulatória (D8).

**Aceite:** uma chamada manual pelo Postman completa com status `COMPLETED`, MP3 e transcrição.

### Fase 1: Canal de voz no `prospecting-service` (G)

1. Extrair a interface `ContactChannel`:
   ```java
   interface ContactChannel {
       boolean isAvailable();                          // Z-API conectada | voicebot UP
       PhoneSelection selectPhone(ProspectingDataSource lead);
       ContactOutcome contact(ProspectingDataSource lead, String phone, ProspectingProcessed p);
   }
   ```
   - `WhatsAppChannel` recebe **sem mudança de comportamento** o código atual de `PhoneValidationService` + `MessageService` + `ZApiClient` + `VirtualAssistantClient`.
   - `VoiceChannel` é novo. A escolha entre os dois vem de `prospecting.channel` (`@ConditionalOnProperty`, padrão `WHATSAPP`).
2. Generalizar `ZApiDisconnectedException` para `ChannelUnavailableException`. A mensagem de `lastError` passa a vir do canal ("Telnyx Voicebot indisponível").
3. Criar o `TelnyxVoicebotClient` (RestClient com Bearer): `startCall`, `getCall` e `health`.
4. Implementar o `VoiceChannel.selectPhone`:
   - reaproveitar a normalização e a regex atuais, aceitando só fixo `55DDD[2-5]xxxxxxx` (ou também celular, conforme D2);
   - aplicar o deduplicador conforme D3;
   - converter para E.164 `+55…`, porque o voicebot exige `^\+55\d{10,11}$`.
5. Implementar o `VoiceChannel.contact`:
   - sortear a abordagem;
   - enviar `variables = {razao_social, abordagem, segmento}` e `externalRef = "ANT-" + processed.id`;
   - fazer polling até um status terminal;
   - mapear o resultado:

   | Voicebot | `prospecting_processed.status` | Auditoria |
   | --- | --- | --- |
   | COMPLETED/PARTIAL + HOT | `Ligação – Lead Quente` | Ok |
   | COMPLETED/PARTIAL + COLD | `Ligação – Lead Frio` | Ok |
   | NO_ANSWER / BUSY | `Não atendeu` / `Ocupado` (volta para a fila, Fase 2) | Ignorado |
   | FAILED / CANCELED | `Falha na ligação` | Erro |
   | `answered_by = machine` (com AMD) | `Caixa postal` | Ignorado |
6. `verificarStatusEMonitorar()` passa a devolver `channelConnected` e mantém `zapiConnected` por compatibilidade.

**Aceite:**
- Os 71 testes existentes passam sem alteração (garantia de regressão para Fillipo e Luiggi).
- Há testes novos do `VoiceChannel` com `MockRestServiceServer`, cobrindo a tabela de mapeamento e o timeout de polling.

### Fase 2: Dados e regras de fila de voz (M)

- Migration V7 (seguindo o padrão de `DatabaseAuditMigration`/`ddl-auto`). Em `prospecting_processed`, adicionar:
  - `canal VARCHAR(20)`;
  - `call_id UUID`;
  - `lead_status VARCHAR(20)`;
  - `melhor_horario VARCHAR(255)`;
  - `tentativas INT`;
  - `proxima_tentativa_em TIMESTAMP`.
- Consulta de fila de voz conforme D1, por exemplo os leads do Fillipo com `status = 'Nenhum telefone válido'` que têm fixo.
- Rediscagem para NO_ANSWER/BUSY: até N tentativas, em dias ou turnos diferentes (D6).
- Travas de custo:
  - `prospecting.voice.max-calls-per-day`;
  - `prospecting.voice.max-cost-per-day-usd`, somando `cost_total` via `GET /api/v1/calls`.
  - Ao atingir uma trava, auditar "Finalizado: limite diário atingido".
- Segmento de teste dedicado (ex.: `ANTONELLA_TESTE`), para que o teste controlado **não precise mais "estacionar" os ~11 mil leads reais**.

### Fase 3: Antonella na Telnyx (conversa e classificação) (M)

- Adaptar o prompt do Fillipo para voz:
  - **Identidade** "Antonella, assistente do Gustavo na QR Gold";
  - frases curtas e faladas, sem markdown nem emoji, uma pergunta por fala;
  - **URA/menu:** uma tentativa de "falar com o comercial", depois desligar;
  - **caixa postal:** desligar sem recado (ou recado curto, D4);
  - **confidencialidade e "nunca informar taxa"** idênticas às do Fillipo;
  - **objetivo da ligação:** qualificar e obter o melhor dia/horário e, se possível, o WhatsApp do decisor;
  - **encerramento** cordial com a tool `hangup`.
- Usar `{{razao_social}}` e `{{abordagem}}` na saudação, no papel que as sete aberturas da seção 10 têm no Fillipo.
- Classificador:
  - mover o `SYSTEM_PROMPT` ([AnthropicLeadClassifierAdapter.java:32](../src/main/java/br/com/ia369/atendente/adapter/out/llm/AnthropicLeadClassifierAdapter.java#L32)) para um resource configurável;
  - incluir o contexto QR Gold e novos campos opcionais: `whatsappDecisor`, `nomeDecisor` e `produtoInteresse`;
  - incluir os novos campos no alerta Z-API.
- Habilitar AMD (`TELNYX_MACHINE_DETECTION=detect`) se D4 for "sim".

### Fase 4: Infraestrutura e operação (P)

- `docker-compose.yml`: serviço `prospecting-service-antonella` (porta 8088), configurado assim:
  ```yaml
  PROSPECTING_CHANNEL: VOICE
  PROSPECTING_SEGMENTO: ${PROSPECTING_ANTONELLA_SEGMENTO}
  VOICEBOT_BASE_URL: http://telnyx-voicebot:8087
  VOICEBOT_API_TOKEN: ${API_AUTH_TOKEN}
  PROSPECTING_INTERVAL_MIN/MAX: ...
  PROSPECTING_WORKING_START/END: ...   # hoje fixos no application.yml → externalizar
  ```
- nginx e Vite: `/prospecting-account/antonella` → `:8088/prospecting-account`.
- Scripts `start|stop|monitor-prospecting-antonella.sh` e entradas no `crontab.conf` com o mesmo filtro de `feriados.txt`.

### Fase 5: Frontend (M)

- **Prospecção → Antonella (☎️):** reusar `PanelProspeccaoContadores` com `baseEndpoint="/prospecting-account/antonella"` e `segmentName` conforme D1. Incluir `panel-prospeccao-antonella` em `isProspeccaoParentActive` ([MainScreen.jsx:79](../../frontend-app/src/components/MainScreen.jsx#L79)). Acrescentar badges para "Não atendeu", "Ignorado" e "Lead Quente" em `getStatusBadgeClass`.
- **Atendente Virtual → Antonella:** novo `PanelChamadas.jsx`, equivalente ao PanelChat do Fillipo.
  - Tabela paginada com data, telefone, razão social, status, duração, custo e badge HOT/COLD, filtrável por status e lead.
  - Detalhe com transcrição em bolhas (reaproveitando o CSS do chat), `<audio>` do MP3 e motivo e melhor horário.
  - Botão "📞 Ligação de teste" com diálogo de confirmação. É a bancada para validar o prompt, como o chat é para o Fillipo.
- **Acesso aos dados de chamada por BFF, sem token no navegador:**
  - O `prospecting-service-antonella` expõe `GET /prospecting-account/calls`, `/calls/{id}`, `/calls/{id}/recording.mp3` e `POST /calls/test`, repassando ao voicebot com o Bearer.
  - Não injetar o token pelo nginx: isso deixaria o disparo de chamadas pagas público.

### Fase 6: Teste controlado real (P)

- Inserir de 3 a 5 registros `TesteControlado` no segmento de teste, com fixos reais da equipe.
- Validar:
  - auditoria e `prospecting_processed`;
  - pacote no voicebot (MP3, transcrição, custo);
  - classificação;
  - alerta WhatsApp quando HOT;
  - telas novas;
  - parada via DELETE no meio de uma chamada (deve terminar a chamada atual e parar).
- Escrever um runbook no mesmo formato de `docs/teste_controlado_real_plan.md`.

### Fase 7 (opcional): Ponte Antonella → Fillipo (M)

- Lead HOT que informou WhatsApp vira um contato do Fillipo. A mensagem de abertura referencia a ligação ("Conforme falamos por telefone…") e é registrada no Redis via `/chat/initial-contact`, com o resumo da ligação como contexto.

---

## 7. Decisões em aberto (bloqueiam as Fases 1 e 2)

| # | Decisão | Recomendação |
| --- | --- | --- |
| D1 | **Quem a Antonella liga?** (a) leads do Fillipo sem WhatsApp (`Nenhum telefone válido`); (b) segmento novo, importado à parte; (c) mistura | **(a)**: é o complemento natural, porque esses leads hoje morrem na fila |
| D2 | Só fixo, ou fixo + celular sem WhatsApp? | Só fixo no piloto |
| D3 | Número já contatado pelo WhatsApp pode receber ligação? | Não, por padrão (manter o deduplicador global) |
| D4 | AMD e caixa postal | Ativar `detect`; em caixa postal, desligar sem recado |
| D5 | Janela, intervalo e limite diário | 09:00–11:45 e 14:00–16:40; intervalo de 3–8 min; teto de 40 chamadas/dia no piloto |
| D6 | Rediscagem de não atendidas | Até 3 tentativas, em turnos ou dias diferentes |
| D7 | Pós-HOT: só alerta ao Gustavo, ou também a ponte para o Fillipo (Fase 7)? | Só alerta no piloto |
| D8 | **Regulatório:** prefixo 0303 da Anatel para telemarketing ativo, aviso de gravação (LGPD) e identificação como assistente virtual | Validar com o jurídico **antes** da primeira chamada real em escala |

---

## 8. Riscos

| Risco | Mitigação |
| --- | --- |
| Endpoints sem autenticação: alguém dispara chamadas pagas | BFF + travas diárias (Fase 2). A médio prazo, autenticação real no backend (vale para todo o QR369) |
| Custo de IA em URA, caixa postal ou chamadas longas | AMD, `CALL_TIME_LIMIT_SEC` menor no piloto (ex.: 300) e teto de custo diário |
| Bloqueio ou rotulagem do número como spam | Volume baixo, intervalos aleatórios, janela comercial, número com 0303 se exigido |
| Prompt editado no portal e divergente do repositório | Versionar no repositório e, no futuro, sincronizar via `PATCH /ai/assistants/{id}` |
| Regressão no Fillipo e no Luiggi ao extrair `ContactChannel` | Padrão `WHATSAPP` + suíte atual inalterada como critério de aceite da Fase 1 |
| Polling longo prende a thread do loop | É o comportamento desejado (uma ligação por vez). O `DELETE` é respeitado ao fim da ligação atual |

## 9. Ordem sugerida

Fase 0 → decisões D1–D8 → Fase 1 → Fase 2 → Fase 3 (em paralelo com a Fase 4) → Fase 5 → Fase 6 → piloto de 1–2 semanas → Fase 7.

# PERFORMANCE.md — Backend performance and observability

## 1. Princípio

Otimize gargalos medidos, sem sacrificar autorização, isolamento, integridade e manutenibilidade. Não introduza Redis, filas, réplicas ou microsserviços por padrão. Estabeleça baseline com dados sintéticos representativos, ambiente e carga equivalentes; registre antes/depois e limitações.

## 2. JPA e SQL

- Detecte N+1 por contagem de queries, trace e profiling. Use projeções DTO, fetch join ou EntityGraph quando adequado. Não torne todos os relacionamentos EAGER; evite fetch join de coleção junto a paginação sem estratégia em duas fases/teste.
- Listagens retornam somente campos necessários, com limite máximo e ordenação estável. Evite serializar entidade/grafo lazy. Avalie `Slice` quando total desnecessário, cursor/keyset para offsets profundos. Queries de count podem dominar custo.
- Mantenha transações curtas; evite I/O remoto e processamento pesado com conexão/lock retidos. Configure timeouts coerentes com caso de uso; não trate timeout como garantia de cancelamento efetivo no banco.
- Batch de inserts/updates quando compatível com estratégia de ID e driver; `saveAll` não garante batching. Flush/clear controlados em lotes grandes; nunca ignorar versionamento e auditoria.
- Para relatórios, agregue no PostgreSQL com SQL parametrizado/projeções apropriadas em vez de carregar entidades em memória. Preserve predicado tenant, timezone, moeda e semântica dos totais.
- Avalie planos `EXPLAIN`/`EXPLAIN ANALYZE` em ambiente seguro, com cardinalidade representativa. Este último executa a instrução; não rodar mutações em produção para profiling. Índices compostos conforme filtros reais; medir custo de escrita e espaço.

## 3. Pool de conexões e concorrência

Verifique pool real (por exemplo HikariCP se resolvido). Dimensione com orçamento de conexões PostgreSQL dividido por réplicas, workers e outras aplicações; mantenha reserva operacional. Não aumentar pool para esconder query lenta. Monitore active, idle, pending, timeout e duração das transações. Configure acquisition timeout, lifetime e limites de acordo com infra; não copie números universais.

Limite concorrência de jobs, exports e integrações. Virtual threads, se disponíveis e justificadas, não aumentam capacidade do banco; teste compatibilidade e limites de recursos. Evite executores sem limite, filas ilimitadas e retry storms.

## 4. Cache

Cache apenas para leitura com benefício demonstrado e política de consistência. Não adicionar biblioteca/provedor automaticamente. Chave privada inclui tenant, identidade/permission scope quando necessário, filtros, paginação e versão pertinente. Autorize antes de consultar cache. Defina TTL, invalidação, eviction e limite de memória. Não cachear token, segredo ou decisão de autorização obsoleta. Não usar cache como fonte de verdade de saldo/estoque. Teste troca de tenant, alteração de membership e concorrência.

## 5. Async, e-mail e outbox

Separe processamento que não precisa bloquear a requisição, sem perder consistência. Preserve contrato síncrono existente até aprovação de mudança. `@Async` em proxy mode exige chamada interceptável e executor configurado; propague contexto explicitamente, não confie em ThreadLocal. Outbox durável para efeitos cuja entrega precisa sobreviver a restart, com retry limitado, backoff, idempotência, concorrência segura, monitoramento de backlog e recuperação de falhas. Não enviar efeitos irreversíveis antes de commit quando dependem da transação.

## 6. HTTP e resiliência

Timeouts de conexão/leitura, limite de payload/resposta, circuit breaking apenas quando justificado e disponível. Retries limitados com jitter para falhas transitórias e operações seguras. Evite loops de retry em múltiplas camadas. Use streaming/paginação para exports grandes quando adequado; proteger consumo de memória, tempo de conexão e autorização durante todo o fluxo. Retornar 429/503 quando definidos pelo contrato de proteção de carga.

## 7. Actuator, Micrometer e Prometheus

A stack declara Actuator e Prometheus registry. Inspecione `ApiMetrics`, `CorrelationFilter` e configurações atuais. Reutilize instrumentação do framework antes de duplicar métricas.

| Sinal | Observar |
|---|---|
| HTTP | throughput, latência p50/p95/p99, taxa 4xx/5xx |
| JVM | heap, GC, threads, CPU, memória do container |
| DB | pool pending, latência, slow queries, locks/deadlocks |
| Jobs/outbox | backlog, oldest age, tentativas, falhas |
| Finance | conflitos/erros operacionais sem valores privados |

- Tags de baixa cardinalidade: método, route template, outcome, operação; nunca tenantId, userId, raw URL, token ou correlationId como tag de métrica. Histograms/SLO buckets conforme orçamento e configuração real; percentis não devem ser agregados incorretamente entre réplicas.
- Logs estruturados com correlation ID e dados mínimos, sem PII/secrets; trace distribuído somente se stack suportar ou houver aprovação.
- Exponha health/readiness/liveness conforme deployment; liveness não deve reiniciar serviço apenas por falha transitória de dependência externa. Proteja `/actuator/prometheus` e demais endpoints conforme SECURITY. Não publicar heapdump/env/configprops.

## 8. Docker, Gradle e runtime

- Imagem base e Java compatíveis com toolchain; preserve wrapper e BOM. Build reproduzível, `../.dockerignore`, segredos fora das camadas de build, processo não-root quando viável.
- Limites CPU/memória e JVM alinhados ao container; medir heap e memória nativa. Health checks realistas, graceful shutdown, tempo para concluir/reagendar jobs. Não fixar limites sem dados do ambiente.
- Configure PostgreSQL e aplicação separadamente, volumes duráveis, backup/restauração testados e acesso restrito. Compose de desenvolvimento não é garantia de segurança de produção.
- Não alterar infraestrutura/recursos produtivos sem autorização. Teste startup e migrations em ambiente isolado.

## 9. Procedimento de otimização

1. Definir cenário, volume, concorrência, ambiente e SLO/objetivo acordado.
2. Medir baseline de latência, taxa de erro, queries e recursos; identificar gargalo.
3. Escolher mudança mínima com hipótese explícita e preservar segurança.
4. Medir novamente nas mesmas condições, incluindo comportamento sob carga e regressões.
5. Registrar resultados, trade-offs, limites, rollback e métricas que monitorar.

Não invente metas, percentis ou ganhos. Se não houver ambiente de benchmark, reporte apenas análise estática e testes executados, sem alegação de melhoria quantitativa.

## 10. Definition of Done

- [ ] Otimização justificada por medida ou problema demonstrado, sem novos riscos de isolamento.
- [ ] Queries limitadas e fetch plan adequado; pool e executores não sobrecarregados.
- [ ] Cache/async/retries possuem escopo, consistência e limites.
- [ ] Métricas com cardinalidade controlada, sem dados sensíveis; Actuator protegido.
- [ ] Evidências antes/depois ou impossibilidade de medir registradas.

Referências: https://docs.spring.io/spring-boot/reference/actuator/index.html ; https://docs.spring.io/spring-data/jpa/reference/ ; https://docs.micrometer.io/ ; https://www.postgresql.org/docs/current/using-explain.html

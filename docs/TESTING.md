# TESTING.md — Verification and delivery standards

## 1. Política

Toda mudança funcional ou estrutural deve possuir evidência proporcional ao risco. Inspecione dependências e source sets existentes; JUnit, Mockito, MockMvc e Testcontainers são opções comuns, não presumir instaladas. Não introduza bibliotecas de teste sem necessidade e aprovação quando aplicável. Utilize Gradle Wrapper e toolchain do projeto.

## 2. Pirâmide de validação

| Tipo | Responsabilidade |
|---|---|
| Unit | Invariantes de domínio, regras financeiras, validações, mappers e services com dependências isoladas |
| Web/controller | JSON, validação, status, contrato de erro, autenticação e autorização HTTP |
| Persistence | Queries, constraints, tenant predicates, locks e tipos PostgreSQL |
| Integration | Transação real, SecurityFilterChain, Flyway, concorrência e colaboração entre módulos |
| Contract/E2E | Compatibilidade com frontend e fluxos críticos de negócio |
| Architecture | Dependências entre packages, ciclos e fronteiras de módulos |

Use testes existentes antes de criar frameworks novos. `@WebMvcTest`, `@DataJpaTest`, `@SpringBootTest` e helpers correspondentes somente após verificar módulos/starter e imports da versão instalada. Teste de slice com mocks não comprova integração completa. Se Testcontainers estiver aprovado/disponível, use PostgreSQL real; H2 não comprova compatibilidade de SQL, RLS, locking e migrations PostgreSQL.

## 3. Estrutura e estilo

Espelhar packages de produção em `src/test/java/<base-package>/`, usar nome `SaleServiceTest`, `SaleRepositoryTest`, `SaleIntegrationTest` conforme convenção. Testes em inglês, Arrange/Act/Assert, dados determinísticos, fixtures pequenas e sintéticas. Evite dependência de ordem, sleep arbitrário, relógio real em testes sensíveis a tempo (injete Clock quando útil) e conexão com serviços produtivos.

Exemplo de cenários de domínio (nomes ilustrativos):

```text
shouldCreateSaleForAuthorizedTenant
shouldRejectSaleFromAnotherTenant
shouldRejectCrossTenantCustomerReference
shouldNotDuplicateSaleForSameIdempotencyKey
shouldRejectReusedKeyWithDifferentPayload
shouldRollbackWhenLedgerWriteFails
shouldPreserveMonetaryPrecision
```

Não testar somente mocks ou implementação privada; teste comportamento observável, estado persistido e ausência de efeitos indevidos.

## 4. Segurança e multi-tenancy

Crie fixtures de tenants A/B e atores distintos. Cobrir ausência de credencial, token inválido, expirado, issuer/audience errados quando JWT, membership ausente/revogada, role insuficiente, tenant ausente, ID adulterado e recursos relacionados de outro tenant. Teste listagens, count, relatórios, mutation, bulk, cache, jobs e platform access quando aplicáveis. Verifique corpo e estado do banco, não somente status. Se usar RLS, testar com role runtime real e conexão reutilizada. Teste method security e filter chain reais, não apenas mocks de autenticação.

## 5. Banco e concorrência

- Flyway: iniciar schema vazio e atualizar schema representativo anterior. Validar constraints, checksum, data migration e compatibilidade do código. Não usar clean/repair contra banco compartilhado.
- Transações: provocar falha no meio de caso de uso e verificar rollback, inclusive efeitos outbox. Teste que depende de commit não deve ser mascarado por transação de teste que sempre faz rollback.
- Concorrência: duas transações independentes para saldo, numeração, atualização de versão, idempotência e unicidade. Coordenar threads com mecanismo determinístico; validar resultado/invariante final.
- Finance: testar escala, arredondamento, moeda, limites, cancelamento e reversões conforme regras existentes.

## 6. API e integrações

Validar status HTTP e conteúdo de JSON, campos obrigatórios, null/ausência, paginação, ordenação, filtro, erros de validação, autenticação e conflitos. Preservar contrato OpenAPI e consumidores conhecidos. Integrações externas simuladas por adapter/fake/test server em ambiente isolado; testar timeout, resposta inválida, retry limitado, webhook duplicado e assinatura inválida conforme contrato. Não enviar e-mail real durante testes.

## 7. Verificações de arquitetura

Confirme ausência de acesso a repositories/entities de outros módulos, dependência de shared sobre domínio, ciclos, controllers com regras de negócio e SQL fora de adapters. Use ferramenta existente ou revisão estática; Spring Modulith/ArchUnit opcionais mediante aprovação. Se ferramenta for adotada, alinhar regras às fronteiras reais e não simplesmente ignorar violações.

## 8. Comandos

Execute a partir da raiz do backend, ajustando conforme tasks existentes:

```bash
./gradlew --version
./gradlew tasks --all
./gradlew test
./gradlew check
./gradlew build
```

`check` e `build` podem executar `test` novamente conforme dependências/up-to-date checks; evite trabalho redundante. Use `./gradlew test --tests '*SaleServiceTest'` quando apropriado, mas não substitua validação final por teste filtrado. Execute integrationTest ou outras tasks apenas se configuradas. Se bootJar/bootRun estiverem configurados, valide quando necessário usando ambiente isolado, sem disparar migrations ou e-mails contra serviços reais. Não criar tasks fictícias, não modificar permissões do wrapper sem necessidade, não desabilitar testes.

## 9. Definition of Done e relatório

- [ ] Baseline conhecida e alterações locais preservadas.
- [ ] Testes positivos e negativos relevantes adicionados/atualizados.
- [ ] Segurança, tenant, transação e contratos validados quando aplicáveis.
- [ ] Gradle checks/build e migrations aplicáveis executados; falhas preexistentes distinguidas de regressões.
- [ ] Nenhuma validação declarada bem-sucedida sem evidência; bloqueios e riscos documentados.

Relatório final: módulo, arquivos alterados, motivo, contratos consultados, comandos executados e resultado, testes não realizados com justificativa, riscos, pendências e decisões que exigem aprovação. Não executar commit, push, PR ou deploy sem autorização.

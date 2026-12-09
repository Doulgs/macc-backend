# ARCHITECTURE.md — Backend Modular Monolith

## 1. Objetivo e escopo

Contrato normativo para um monólito modular Java/Spring Boot, com um deploy principal e PostgreSQL. Organize primeiro por domínio de negócio e, internamente, por responsabilidade. Não transforme uma divisão de packages em microsserviços nem imponha Clean/Hexagonal Architecture completa a um CRUD simples.

Este contrato parte de uma captura parcial do backend HourTech e das dependências declaradas. Nomes e estruturas a seguir são alvos propostos; confirme o package raiz real, arquivos, schema e contratos antes de mover código. A presença de uma classe na captura não comprova seu comportamento.

## 2. Stack e compatibilidade

- Spring Boot BOM `4.1.2`; Spring MVC, Data JPA, Security, OAuth2 Resource Server, Validation, Flyway, AspectJ, Actuator e Mail.
- `org.flywaydb:flyway-database-postgresql`, PostgreSQL JDBC, Micrometer Prometheus, Lombok (compileOnly + annotationProcessor), springdoc WebMVC UI `3.2.0`.
- Gradle Wrapper, Docker e Compose. Java e PostgreSQL: versões não informadas; verificar toolchain, imagens e ambiente.
- Preserve BOM e resolução de dependências. O BOM não implica que todos os plugins/test starters estejam instalados. Verifique `./gradlew dependencies`, `dependencyInsight` e configuração de plugins. Não copie APIs de versões anteriores sem conferência; use `jakarta.*` quando exigido pela stack.
- Não instale Spring Modulith, ArchUnit, MapStruct, Redis, Kafka ou outras bibliotecas automaticamente. São opções, não requisitos.

## 3. Estrutura alvo

`<base-package>` representa o package real da aplicação (não criar literalmente). Mantenha `AlmachApplication` no package raiz para component scanning. Packages de domínio diretamente abaixo dele; não introduza uma camada `modules` apenas por simetria com o frontend.

```text
backend/
├── AGENTS.md
├── docs/
├── src/
│   ├── main/
│   │   ├── java/<base-package>/
│   │   │   ├── AlmachApplication.java
│   │   │   ├── finance/
│   │   │   ├── identity/
│   │   │   ├── sales/
│   │   │   ├── reports/
│   │   │   ├── platform/
│   │   │   └── shared/
│   │   │       ├── config/
│   │   │       ├── exception/
│   │   │       ├── security/
│   │   │       ├── persistence/
│   │   │       ├── observability/
│   │   │       ├── audit/
│   │   │       ├── idempotency/
│   │   │       └── value/
│   │   └── resources/
│   │       ├── application.yml
│   │       └── db/migration/
│   └── test/java/<base-package>/
├── build.gradle
├── gradlew
├── gradle/wrapper/
├── Dockerfile
├── compose.yml
└── .env.example
```

Não crie packages vazios. Testes espelham os packages produtivos. Mantenha o caminho real configurado para migrations e arquivos especiais.

## 4. Anatomia de um módulo

```text
sales/
├── controller/
│   └── SalesController.java
├── service/
│   └── SalesService.java
├── repository/
│   └── SaleRepository.java
├── entity/
│   └── Sale.java
├── dto/
│   ├── request/CreateSaleRequest.java
│   └── response/SaleResponse.java
├── mapper/SaleMapper.java
├── exception/SaleNotFoundException.java
├── api/SalesOperations.java
├── event/SaleCreatedEvent.java
└── integration/               # somente se necessário
```

Este exemplo ilustra nomenclatura e responsabilidade, não afirma que essas classes já existem. Não crie `api`, `event`, `mapper`, `integration` ou interfaces sem necessidade. Entidades JPA podem representar o domínio diretamente quando adequado; um modelo de domínio independente em `domain/` é opcional para regras complexas. Não duplique todo modelo JPA por formalismo.

| Camada | Responsabilidade | Não deve |
|---|---|---|
| controller | HTTP, validação de entrada, status e DTOs | SQL, regra de negócio, controle manual de transação |
| service | Casos de uso, autorização contextual, invariantes, transações | Conhecer servlet/HTTP ou devolver entidades à API |
| entity/domain | Estado, invariantes, transições e value objects | Depender de controller, service, HTTP |
| repository | Consultas e persistência do próprio domínio | Orquestrar fluxos de negócio |
| dto/mapper | Contratos e transformação explícita | Consultar banco implicitamente |
| api | Contrato público entre módulos | Expor repositories, entidades mutáveis ou detalhes internos |
| event/integration | Comunicação interna e adapters externos | Acoplar domínio a detalhes de transporte |

## 5. Dependências

Fluxo típico: `Controller -> Service -> Repository -> Database`; service também usa entidade/domain, mapper e contratos públicos de outros módulos. Não há obrigação de passar por repository para operações que não acessam dados.

- Um módulo não importa controllers, entities, repositories ou implementações internas de outro. Use interface/fachada de aplicação com IDs e DTOs estáveis; eventos para desacoplamento quando pertinente.
- `shared` não depende de nenhum módulo de negócio. Centralize apenas código genuinamente transversal.
- Evite ciclos. Se sales precisa de finance e finance de sales, escolha a direção a partir do caso de uso, extraia um orquestrador proprietário ou evento; não use `@Lazy` para esconder ciclos.
- Não use `ApplicationContext.getBean` como service locator. Prefira constructor injection.
- Use visibilidade package-private quando compatível com frameworks e consumo; subpackages Java são packages distintos. Classes públicas para o Spring não são automaticamente APIs públicas arquiteturais.
- Se futuramente Spring Modulith for adotado, alinhe a fachada `api/` a interfaces nomeadas ou à API do package raiz conforme a configuração; não presuma detecção automática desta convenção.

## 6. Plano de migração da captura atual

| Origem visível | Destino candidato | Condição |
|---|---|---|
| FinanceController, FinanceRequests, FinanceService | finance/controller, dto, service | Separar requests por operação quando útil, preservar JSON |
| Ledger, ObligationService | finance/domain, entity ou service | Inspecionar semântica real de Ledger antes de mover |
| IdentityController, IdentityRequests, AuthService, CompanyService, TeamService | identity/controller, dto, service | Manter domínio identity inicialmente; dividir só quando fronteira justificar |
| AuthRateLimit, Tokens, EmailOutbox | identity/security, token, integration ou outbox | Identificar escopo; infraestrutura transversal apenas quando realmente compartilhada |
| BusinessRecords em persistence | módulos proprietários | Identificar tipos internos, tabelas e dependências; não presumir JPA |
| PlatformAccess, PlatformConsole | platform/security, controller ou service | Separar administração privilegiada de operações do tenant |
| ReportController, Reports | reports/controller, service/repository | Separar consultas/projeções da escrita de domínio |
| SalesController, SalesService | sales/controller, service | Preservar contratos e efeitos transacionais |
| ApiError, ApiExceptionHandler, PageResponse | shared/exception, shared/web | Reutilizar formato HTTP existente |
| SecurityConfig, Scope, TrustedBrand | shared/config, shared/security ou módulo proprietário | Verificar finalidade e fronteira de confiança |
| BaseEntity, SqlStore, CompanyRecords | shared/persistence ou módulos proprietários | Manter apenas infraestrutura comum; revisar SQL explícito e escopo |
| ApiMetrics, CorrelationFilter, Audit | shared/observability, shared/audit | Não registrar segredos |
| Idempotency, Money, OpenApiConfig | shared/idempotency, shared/value, shared/config | Validar semântica e consumidores |

## 7. Integrações, consistência e transações

- Transação pertence ao caso de uso. O módulo proprietário mantém invariantes mesmo quando chamado por outro módulo.
- Não trate publicação de evento em memória como entrega durável. Para ações externas que exigem confiabilidade (e-mail, webhook), avalie outbox transacional, retry limitado e consumidores idempotentes.
- Operações financeiras não podem ficar parcialmente persistidas. Identifique limites de atomicidade e compensações de efeitos externos. Não invoque rede lenta dentro de transações longas.
- Reports deve preferir projeções de leitura e contratos explícitos. Consulta transversal direta somente se deliberadamente aprovada, isolada, documentada e tenant-safe; não é licença para gravar tabelas alheias.

## 8. Criar ou alterar módulo

1. Identifique dono do caso de uso, consumidores, escopo e invariantes; verifique existência de módulo semelhante.
2. Defina contrato DTO e permissões; modele estado e consulta sem duplicar abstrações.
3. Crie migration quando o schema mudar; siga DATABASE e SECURITY.
4. Implemente entity/repository, service e controller apenas quando aplicáveis. Use fachada para consumo intermodular.
5. Atualize documentação OpenAPI e consumidores; preserve compatibilidade.
6. Execute testes de unidade, integração, segurança e Gradle build conforme TESTING.

## 9. Definition of Done

- [ ] Package correto, sem dependências cíclicas ou acesso intermodular a internals.
- [ ] Controllers pequenos; regras e transações em serviços apropriados.
- [ ] DTOs separados de entidades; shared não virou depósito de código de negócio.
- [ ] Nomes em inglês; fronteiras de segurança e contratos existentes preservados.
- [ ] Testes e validações executados ou bloqueios registrados.

Referências: https://docs.spring.io/spring-boot/ ; https://docs.spring.io/spring-modulith/reference/fundamentals.html (opcional, não instalado por definição).

# SECURITY-AND-MULTI-TENANCY.md — Trust boundaries and tenant isolation

## 1. Modelo de confiança

Toda entrada HTTP, claim não verificada, header, parâmetro, payload de evento e dado de terceiro é não confiável. Autenticação identifica o principal; autorização verifica ação e recurso; tenant isolation limita os dados acessíveis. Nenhuma dessas etapas substitui outra.

A captura mostra `SecurityConfig`, `Scope`, `TrustedBrand`, `PlatformAccess`, `AuthRateLimit`, `Tokens`, `AuthService` e `Audit`; inspecione o significado real e os consumidores antes de alterar. Não presuma que o mecanismo é JWT, RBAC ou RLS apenas pela presença de starters ou nomes. O contrato a seguir define garantias esperadas.

## 2. Identidade e escopo

Documente o relacionamento real entre account, user, company, workspace, membership, brand e tenant, caso existam. Não iguale IDs de entidades diferentes. `tenant` e `tenant_owner` têm significados a confirmar no schema e no domínio; não aceite que o cliente determine campos de ownership livremente.

Fluxo obrigatório para recurso privado:

```text
Request -> SecurityFilterChain -> verified principal
        -> resolve requested tenant -> validate active membership and permission
        -> authorized scope -> service -> scoped query/command -> response DTO
```

- Tenant solicitado por URL/header é seletor, não credencial. Valide contra identidade, membership ativa, estado da empresa e permissão para ação.
- Derive ownership, tenant e actor de contexto validado; nunca de DTO arbitrário. Não adote tenant default quando o escopo faltar.
- Operações multi-tenant explícitas devem possuir política própria, sem bypass global escondido.
- Mudanças de tenant revogam ou revalidam acesso conforme contrato de sessão. Não assumir que claims de membership permanecem válidas indefinidamente; defina estratégia de atualização/revogação conforme risco.

## 3. Spring Security e tokens

Use `SecurityFilterChain` da versão efetivamente resolvida; política deny-by-default, allowlist mínima de endpoints públicos, regras específicas antes das genéricas. Quando houver múltiplas chains, valide matcher, ordem e fallback. Não utilizar configurações antigas incompatíveis com a versão.

Para JWT Bearer via Resource Server:

- Valide assinatura com algoritmos permitidos, chaves confiáveis, expiração, not-before e issuer/audience esperados conforme contrato. Não confiar em token apenas decodificado nem aceitar algoritmo indicado pelo cliente sem política.
- Configure `JwtDecoder` e mapeamento de authorities conforme emissor real; não confundir scopes OAuth com roles da aplicação. Verifique claim mapping e prefixos utilizados em `hasRole`/`hasAuthority`.
- Resource Server valida tokens; não é por si só servidor de autorização nem implementa refresh/login. Inspecione `Tokens` e `AuthService` para entender emissão, rotação e revogação antes de alterar.
- Se emitir tokens próprios, use chaves/segredos apropriados, rotação, TTL definidos, refresh protegido e revogação/reuse detection quando aplicável. Tokens de reset e convite devem ser expiráveis, de uso único, armazenados de forma protegida e não registrados em logs.
- Senhas via `PasswordEncoder` aprovado, com hash adaptativo e parâmetros revisados. Nunca armazenar senha em claro, hash rápido simples ou criptografia reversível. Erros de login/reset não devem facilitar enumeração de contas.
- Rate limit para login, reset, convites e endpoints abusáveis; combine identidade e origem confiável conforme risco. Não confiar diretamente em `X-Forwarded-For`; configure proxies confiáveis. Limites em memória não são distribuídos entre réplicas.

## 4. Sessão, CORS e CSRF

- Escolha política de sessão compatível com mecanismo real. Bearer somente via Authorization, sem credenciais automaticamente enviadas pelo navegador, pode justificar CSRF desabilitado para endpoints correspondentes; aplicações que autenticam com cookies ou sessão precisam de estratégia CSRF apropriada.
- Cookies sensíveis: HttpOnly, Secure em produção, SameSite e escopo compatíveis com arquitetura. Não copiar política de frontend sem validar fluxos de autenticação.
- CORS com origens, métodos e headers explícitos; credenciais somente quando necessárias. Não combinar credenciais com origens irrestritas. CORS não autoriza acesso a dados.
- TLS, headers de segurança e limites de request conforme infraestrutura. Preserve endpoints de health e preflight estritamente necessários.

## 5. Autorização de objeto e RBAC

Autorização deve ocorrer na fronteira de serviço ou política equivalente que proteja chamadas HTTP e internas. Se usar `@PreAuthorize`, verificar `@EnableMethodSecurity`, proxy, contexto e testes; self-invocation pode contornar advice. Controle de rota sozinho não impede acesso indevido a objetos.

Exemplo conceitual, nomes não existentes por definição:

```java
@Transactional(readOnly = true)
public SaleResponse getSale(UUID saleId) {
    var scope = accessPolicy.requirePermission("sales.read");
    var sale = saleRepository.findByIdAndTenant(saleId, scope.tenantId())
        .orElseThrow(SaleNotFoundException::new);
    return SaleResponse.from(sale);
}
```

`requirePermission` deve validar principal, tenant e autorização real; permission key é ilustrativa. Não adicione permission string nova sem verificar RBAC existente. A consulta escopada é indispensável mesmo quando o ID é UUID. A mesma regra vale para updates, deletes, associações e operações em lote.

## 6. Persistência e RLS

- Todo acesso privado: tenant predicate ou mecanismo de isolamento equivalente demonstravelmente aplicado. Inclua count, exists, aggregates, joins, SQL nativo, jobs, relatórios, cache, exports e subqueries. Não carregar tudo e filtrar em memória.
- Valide referências entre objetos pelo tenant de ambos; preferir constraints compostas conforme DATABASE. Teste troca de IDs e IDs de objetos relacionados.
- RLS PostgreSQL é defesa adicional opcional, não requisito de migração sem análise. Se adotada, defina USING e WITH CHECK, role da aplicação sem superuser/BYPASSRLS e ownership apropriado; table owner normalmente contorna RLS salvo FORCE quando aplicável. Teste com role real, não só admin.
- Se usar contexto PostgreSQL, atribua a partir de escopo autorizado, no limite transacional e conexão corretos; prefira contexto local à transação e comportamento fail-closed quando ausente. Verifique connection pool, rollback, operações async e reutilização entre tenants. Não confiar em setting livremente controlável pelo cliente. RLS não substitui autorização de negócio.

## 7. Administração da plataforma

`platform` é uma fronteira distinta. Não confundir administrador de empresa com operador de plataforma. Acesso transversal deve exigir permissão de plataforma explícita, finalidade, escopo mínimo, auditoria e controles de aprovação quando aplicáveis. Não usar wildcard de tenant em serviços normais. Impersonation, se existir, exige identificação do ator real e do representado, escopo, expiração e rastreabilidade; não implementar por suposição.

## 8. Estado, jobs, outbox e cache

- Beans singleton sem estado privado mutável por request. Se usar ThreadLocal/MDC, limpar em finally. Não depender de contexto de thread automaticamente em executor, scheduler ou async.
- Jobs e mensagens carregam identificador de tenant e ação, com autorização/política de serviço própria; validação no consumo. Não executar job com tenant default. Outbox e retries devem preservar escopo e deduplicação.
- Cache de dados privados inclui tenant e dimensão de identidade/permissão relevante; invalidação em alterações de membership, permissões ou dados. Não retornar resultado cacheado antes de verificar autorização. Evite cache compartilhado de credenciais.
- Idempotency keys escopadas, autorização no replay e resposta protegida; leia API.

## 9. Segredos, logs e infraestrutura

- `../.env` não versionado; `.env.example` somente nomes e valores fictícios. Spring properties por ambiente ou secret manager. Não assumir que Spring lê `.env` automaticamente; verificar Compose e configuração.
- Não registrar Authorization, cookies, refresh tokens, passwords, chaves, dados financeiros pessoais ou payload completo. Redação e logs estruturados. Correlation ID validado/gerado; não usar como credencial.
- Swagger, Actuator, Prometheus, heapdump, env e configprops: não expor indiscriminadamente. Separar acesso operacional, restringir rede e autorização; health público mínimo quando necessário.
- Credenciais de banco com privilégio mínimo; separar role de migration da role runtime quando viável. Não expor Postgres ou portas administrativas publicamente sem necessidade.
- Uploads com limites, validação de conteúdo, nomes seguros e armazenamento isolado; downloads revalidam acesso. Clientes externos com proteção SSRF e timeouts; consultas parametrizadas.

## 10. Auditoria e resposta a incidentes

Registre eventos relevantes: ator, tenant, ação, recurso, resultado, data e correlation ID, sem segredos. Acesso de plataforma, mudanças de permissão, operações financeiras e tentativas de acesso negado merecem atenção. Diferencie evento de tentativa do evento de sucesso confirmado; preserve atomicidade quando exigida. Restrinja acesso e retenção de logs. Em suspeita de vazamento, não reproduza dados sensíveis em relatório; isole, documente evidências e escale.

## 11. Testes obrigatórios de isolamento

Use dois tenants A/B com dados distintos e, quando adequado, mesmo usuário com memberships diferentes. Exercite leitura, listagem, filtros, totais, criação, associação, atualização, exclusão, exportação e jobs. Teste sem autenticação, token inválido/expirado, membership revogada, role insuficiente, tenant ausente, tenant adulterado, ID de outro tenant e acesso de plataforma não autorizado. Verifique ausência de efeitos no banco e ausência de vazamento na resposta, não apenas status HTTP. Teste concorrência e reuso de conexões/cache quando aplicável.

## 12. Definition of Done

- [ ] Principal autenticado, escopo validado e autorização de ação/objeto aplicada.
- [ ] Queries e writes privados isolados, inclusive relatórios, cache e jobs.
- [ ] Nenhum segredo exposto; proteção de endpoints administrativos verificada.
- [ ] Testes negativos cross-tenant, token inválido, permissões e ausência de efeito executados.
- [ ] Mudanças de segurança/contratos sensíveis autorizadas; limitações documentadas.

Referências: https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html ; https://docs.spring.io/spring-security/reference/ ; https://www.postgresql.org/docs/current/ddl-rowsecurity.html ; https://owasp.org/www-project-api-security/

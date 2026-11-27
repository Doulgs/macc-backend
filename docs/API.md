# API.md — Spring MVC REST and integration contracts

## 1. Responsabilidades

Controllers recebem HTTP e delegam ao service. Services executam casos de uso, autorização contextual e transações. Repositories acessam dados. DTOs isolam representação externa de entidades. Leia SECURITY e DATABASE para qualquer operação privada.

## 2. Rotas e contratos

- Preserve base path, versionamento, JSON, códigos e semântica já consumidos pelo frontend. Novos recursos em inglês, plural e kebab-case; IDs em path variables camelCase.
- GET seguro e sem alteração de negócio; POST criação/ações; PUT substituição idempotente; PATCH atualização parcial com distinção entre ausente e null; DELETE conforme semântica de domínio.
- Não retornar HTTP 200 com erro escondido. Padrão para novas operações: 200 sucesso, 201 criação (Location quando apropriado), 204 sem corpo, 400 input inválido, 401 não autenticado, 403 não autorizado, 404 ausente ou ocultação deliberada, 409 conflito, 429 limite. 422 somente se definido no contrato.
- Não introduzir wrapper global ou novo versionamento arbitrariamente. Datas ISO 8601, instantes com offset/UTC; valores monetários com precisão contratada, sem converter para double.

## 3. Exemplo de controller

```java
@RestController
@RequestMapping("/api/customers")
@RequiredArgsConstructor
public class CustomerController {
    private final CustomerService customerService;

    @GetMapping("/{customerId}")
    public CustomerResponse getCustomer(@PathVariable UUID customerId) {
        return customerService.getCustomer(customerId);
    }

    @PostMapping
    public ResponseEntity<CustomerResponse> createCustomer(
            @Valid @RequestBody CreateCustomerRequest request) {
        var customer = customerService.createCustomer(request);
        return ResponseEntity.created(URI.create("/api/customers/" + customer.id()))
                .body(customer);
    }
}
```

Exemplo ilustrativo, com imports e tipos auxiliares omitidos. Adeque path, IDs e contratos à aplicação real. O service deve resolver tenant e autorização confiáveis e validar as invariantes; `@Valid` não garante permissão.

## 4. DTOs e validação

- Um request/response por operação quando contratos divergem. Records ou classes imutáveis conforme configuração Jackson. Não aceitar entidade JPA como request.
- Whitelist de campos graváveis; tenant, proprietário, permissões, valores calculados e timestamps vêm de fontes confiáveis. Evite mass assignment.
- Validação Jakarta (`@Valid`, `@NotNull`, `@Size`, etc.) no boundary; regras condicionais, unicidade e estados no domínio/service e constraints apropriadas.
- Limites explícitos para payloads, uploads, listas, strings e filtros. Não expor dados administrativos inadvertidamente em responses de listagem.

## 5. Erros

Reutilize `ApiError` e `ApiExceptionHandler` observados na captura, depois de inspecionar formato real. Centralize exceções com `@RestControllerAdvice`. Erros de autenticação/autorização originados na filter chain precisam de entry point/access denied handler compatíveis; não presuma que advice os capture.

- Código de erro estável, mensagem segura, erros de campo e correlation ID quando suportados. Nunca expor stacktrace, SQL, secrets ou existência de recursos de outro tenant.
- `ProblemDetail` (RFC 9457) é opção para novos contratos ou migração aprovada, não substituição unilateral de ApiError.
- Conflitos de constraints e concorrência devem ser mapeados com precisão; não tratar toda falha de banco como 409.

## 6. Paginação e filtros

Preserve `PageResponse` existente. Use limite máximo configurado e ordenação determinística com desempate por ID. Whitelist de campos de sort e filtros. Não permitir consultas ou exportações sem limite por padrão. `Page` quando total necessário; `Slice` ou cursor para casos apropriados. Documente base do índice, defaults, máximo, nulls e significado de total. Queries de contagem e agregação também devem aplicar tenant.

## 7. Idempotência e concorrência

Operações financeiras, criação de vendas, webhooks e retries que possam duplicar efeito precisam de estratégia explícita. Inspecione `Idempotency` existente.

- Quando contrato oferecer chave idempotente, escopo inclui tenant, operação e identidade relevante; valide autorização em todo replay. Persista fingerprint do request normalizado e resultado conforme política.
- Chave repetida com payload distinto deve gerar conflito. Coordene concorrência com constraint/lock e transação; check-then-insert isolado não é suficiente.
- Defina TTL, comportamento em processamento/falha e limite de armazenamento. Não cacheie secrets ou respostas privadas sem proteção. Para efeito externo, use outbox e deduplicação no consumidor quando aplicável.
- Não retry automaticamente POST sem garantia de idempotência. Use versionamento otimista ou outra estratégia comprovada para evitar lost updates.

## 8. Integrações e e-mail

- Encapsule clientes externos no módulo proprietário; configure connect/read timeouts, limites de resposta e retry limitado para erros transitórios. Não aceite URLs arbitrárias em clientes privilegiados; valide destinos e redirecionamentos.
- Webhooks: verifique assinatura e janela de replay conforme provedor, usando corpo original quando requerido; deduplique IDs e valide escopo. Não confie em claims de tenant sem associação interna.
- `EmailOutbox`: verificar implementação atual. Se for outbox durável, persistir intenção junto à mudança de negócio e entregar fora da transação de escrita; backoff, limite de tentativas, status e recuperação. Não enviar e-mail antes de commit quando o conteúdo depende dele.
- Proteja credenciais e PII, não registre payload integral, use TLS.

## 9. OpenAPI

Use springdoc `3.2.0` declarado e `OpenApiConfig` existente. Documente operações, schemas, erros, paginação, autenticação, idempotência e exemplos fictícios. Confirme compatibilidade com BOM e versão Java efetiva. Proteja Swagger/OpenAPI em produção conforme política. Alteração breaking requer versão ou migração aprovada; valide consumidores frontend.

## 10. Definition of Done

- [ ] Controllers enxutos, DTOs validados, status e erros consistentes.
- [ ] Autorização e tenant aplicados no caso de uso e consulta; paginação limitada.
- [ ] Contratos existentes preservados, documentação OpenAPI atualizada.
- [ ] Idempotência/concorrência e timeouts tratados quando aplicáveis.
- [ ] Testes positivos, negativos e de contrato executados.

Referências: https://docs.spring.io/spring-framework/reference/web/webmvc.html ; https://springdoc.org/ ; https://www.rfc-editor.org/rfc/rfc9457

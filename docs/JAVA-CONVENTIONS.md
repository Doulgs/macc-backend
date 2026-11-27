# JAVA-CONVENTIONS.md — Implementation standards

## 1. Princípios

Classes coesas, responsabilidades explícitas, dependências injetadas por construtor, estado mutável mínimo, APIs pequenas e tipos que expressem intenção. Leia ARCHITECTURE e NAMING-CONVENTIONS. Use recursos da versão Java resolvida pelo Gradle, não da versão do JDK local por suposição.

## 2. Classes Spring e injeção

- `@RestController` para REST; `@Service` para casos de uso; `@Repository` para adapters de persistência quando necessário; interfaces Spring Data são descobertas pelo framework. `@Component` para infraestrutura sem estereótipo específico.
- Dependências `private final`, constructor injection; Lombok `@RequiredArgsConstructor` quando adequado. Não use field injection com `@Autowired`.
- `@Configuration` e `@Bean` para wiring. Preferir `@ConfigurationProperties` tipada para configurações relacionadas, com validação e registro conforme configuração atual.
- Beans singleton não armazenam dados de usuário/tenant em campos mutáveis. Estado por requisição deve ser explicitamente escopado.
- Não crie interface para toda classe de service. Interface é útil em fronteiras intermodulares, adapters alternativos ou contratos que realmente precisem de abstração.

## 3. DTOs e tipos

Use records para contratos imutáveis quando compatíveis com Java/Jackson do projeto. Uma classe/record de topo por arquivo, salvo pequenos tipos internos fortemente ligados. DTO de criação não deve aceitar campos controlados pelo servidor.

```java
public record CreateCustomerRequest(
    @NotBlank @Size(max = 120) String name,
    @NotBlank @Email String email
) {}
```

Exemplo ilustrativo: `jakarta.validation.constraints.*`; adapte restrições aos requisitos reais. Validação estrutural não substitui invariantes de negócio.

- DTOs de resposta não expõem senha, hash, tokens internos, identificadores privados ou campos administrativos sem necessidade.
- Mapeamento explícito; static factory simples ou mapper dedicado quando transformação complexa/reutilizada. Não usar reflection genérica para copiar input diretamente em entidade.
- `Optional` para retorno que pode faltar, não como campo de entidade/DTO por padrão. Coleções vazias em vez de null quando o contrato permitir.
- `enum` para conjuntos fechados; nunca dependa de ordinal persistido. Não confundir strings de contrato externo com nomes internos.
- `BigDecimal` e moeda explícita para dinheiro; `Instant` para instantes, `LocalDate` para datas civis. Leia DATABASE.

## 4. Entidades e Lombok

- Não utilize `@Data`, `@Value` ou `@ToString` irrestritos em entidades JPA. Evite equals/hashCode gerados sobre coleções, associações lazy, campos mutáveis ou segredos.
- Use `@Getter` seletivo, construtor no-args `protected` e métodos de domínio para alterar estado. `@Setter` apenas onde necessário, não global por hábito.
- `equals/hashCode` deve seguir estratégia explícita consistente com identidade JPA, proxies e IDs gerados; teste se houver uso em sets/mapas. Não use ID nulo como igualdade universal.
- Não exponha entidade diretamente em JSON. Não utilize `@Builder` em entidade sem garantir invariantes e construtor JPA. Lombok em DTOs/classes comuns é permitido quando melhora legibilidade.

## 5. Services e transações

```java
@Service
@RequiredArgsConstructor
public class CustomerService {
    private final CustomerRepository customerRepository;
    private final TenantAccess tenantAccess;

    @Transactional(readOnly = true)
    public CustomerResponse getCustomer(UUID customerId) {
        var tenantId = tenantAccess.requireAuthorizedTenant();
        var customer = customerRepository
            .findByIdAndTenant(customerId, tenantId)
            .orElseThrow(CustomerNotFoundException::new);
        return CustomerResponse.from(customer);
    }
}
```

Exemplo esquemático (tipos e métodos hipotéticos; não copiar sem adaptar). `TenantAccess` deve validar autorização para a operação, não só presença de tenant. O nome do campo e tipos dependem do schema real.

- `@Transactional` na fronteira de caso de uso; `readOnly = true` para leitura quando adequado, não como controle de segurança.
- Em proxy mode, self-invocation não ativa advice transacional; não suponha que método private ou chamada interna cria nova transação. Verifique proxy e configuração efetivos.
- Não capture exceção e continue como se o commit fosse garantido. Defina rollback de checked exceptions quando necessário; não confunda flush com commit.
- Use exceções de domínio e handler HTTP centralizado; não retornar null para esconder erro.

## 6. AOP e responsabilidades transversais

AOP é adequado para métricas, auditoria técnica e políticas transversais bem delimitadas. Não esconda regras de negócio, filtros de tenant ou invariantes críticas em pointcuts genéricos.

- Defina anotação explícita quando necessário e escopo preciso; evite interceptar todos os métodos da aplicação.
- Preserve exceções, retorno e comportamento; não faça retry indiscriminado de método transacional.
- Verifique ordenação entre segurança, transação, auditoria e métricas; teste chamadas via proxy e cenários de falha. Auditoria de sucesso só após confirmação da operação quando esse for o significado do evento.
- Limpe MDC/ThreadLocal em `finally`, inclusive falhas; propague contexto explicitamente em tarefas assíncronas.

## 7. Legibilidade e manutenção

- Métodos com uma intenção, early returns quando claros, sem boolean flags obscuras ou magic numbers.
- Evite classes `Utils`, `Manager`, `Helper` sem responsabilidade identificável; não transforme shared em biblioteca de código aleatório.
- Não engula exceções, não use `System.out.println` como logging, não registre payloads completos ou tokens.
- `var` quando tipo é evidente e política do projeto permite; generics seguros, sem raw types, sem casts para suprimir problemas.
- Imports explícitos conforme formatter do projeto; não imponha ferramenta nova sem aprovação. Comentários em inglês explicam o porquê, não repetem a linha de código.

## 8. Definition of Done

- [ ] Constructor injection, tipos seguros, nomes em inglês e responsabilidades claras.
- [ ] DTOs validados e separados de entidades; Lombok não compromete invariantes JPA.
- [ ] Transações e AOP funcionam na fronteira real; exceções têm semântica preservada.
- [ ] Sem duplicação injustificada, segredos em logs ou abstrações prematuras.
- [ ] Build e testes aplicáveis executados.

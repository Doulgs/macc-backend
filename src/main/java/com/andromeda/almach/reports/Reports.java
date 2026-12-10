package com.andromeda.almach.reports;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Scope;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Transactional(isolation = Isolation.REPEATABLE_READ)
class Reports {
    private static final String MOVEMENTS = """
            select m.amount_signed, m.financial_account_id, (m.posted_at at time zone :timezone)::date as effective_date,
                   coalesce(original.type, t.type) as kind,
                   coalesce(original.category_id, t.category_id) as category_id
            from financial_movements m
            join financial_transactions t on t.id=m.transaction_id and t.tenant=m.tenant and t.workspace_id=m.workspace_id
            left join financial_transactions original on original.id=t.reversed_transaction_id
                 and original.tenant=t.tenant and original.workspace_id=t.workspace_id
            where m.tenant=:tenant and m.workspace_id=:workspace and m.posted_at < ((cast(:end as date)+1)::timestamp at time zone :timezone)
              and (cast(:account as uuid) is null or m.financial_account_id=:account)
            """;

    private final JdbcClient jdbc;
    private final Scope scope;

    Reports(JdbcClient jdbc, Scope scope) {
        this.jdbc = jdbc;
        this.scope = scope;
    }

    private static Map<String, Object> decimalStrings(Map<String, Object> row) {
        Map<String, Object> result = new LinkedHashMap<>();
        row.forEach((key, value) -> result.put(key, value instanceof BigDecimal d ? d.toPlainString() : value));
        return result;
    }

    Object dashboard(String kind, LocalDate start, LocalDate end, UUID accountId) {
        Scope.Context c = scope.workspace("dashboard.read", null);
        var features = scope.features(c);
        boolean commercial = "SALES".equals(c.workspaceRole());
        if (!features.contains(commercial ? "SALES" : "FINANCIAL_CORE") ||
                commercial && (!kind.equals("summary") || accountId != null)) throw ApiError.forbidden();
        Query q = query(c, start, end, accountId);
        if (commercial) {
            long days = ChronoUnit.DAYS.between(q.period.startDate, q.period.endDate) + 1;
            var previous = q.range(new Range(q.period.startDate.minusDays(days), q.period.startDate.minusDays(1)));
            return Map.of("currency", q.currency, "period", q.period, "confirmedSales", confirmedSales(q),
                    "previous", Map.of("currency", q.currency, "confirmedSales", confirmedSales(previous)));
        }
        return switch (kind) {
            case "summary" -> {
                var result = new LinkedHashMap<String, Object>(summary(q, features.contains("SALES")));
                long days = ChronoUnit.DAYS.between(q.period.startDate, q.period.endDate) + 1;
                result.put("period", q.period);
                var previous = new LinkedHashMap<>(summary(q.range(new Range(q.period.startDate.minusDays(days), q.period.startDate.minusDays(1))), features.contains("SALES")));
                previous.remove("openPayables");
                previous.remove("openReceivables");
                result.put("previous", previous);
                result.put("balances", balances(q));
                yield result;
            }
            case "cashflow" -> cashflow(q);
            case "categories" -> categories(q);
            case "alerts" -> alerts(q);
            case "users" -> userMovements(q);
            case "transaction-types" -> transactionTypes(q);
            default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Indicador não encontrado.");
        };
    }

    List<Map<String, Object>> report(String report, LocalDate start, LocalDate end, UUID accountId, boolean export) {
        boolean salesReport = report.equals("sales") || report.equals("sales-items");
        Scope.Context c = scope.workspace(export ? "reports.export" : salesReport ? "sales.read" : "reports.read", "ADVANCED_REPORTS");
        if (!scope.features(c).contains(salesReport ? "SALES" : "FINANCIAL_CORE")) throw ApiError.forbidden();
        if ("SALES".equals(c.workspaceRole()) && accountId != null) throw ApiError.forbidden();
        Query q = query(c, start, end, accountId);
        List<Map<String, Object>> result = switch (report) {
            case "cashflow" -> cashflow(q);
            case "categories" -> categories(q);
            case "aging" -> aging(q);
            case "sales" -> sales(q);
            case "sales-items" -> salesItems(q);
            case "dre" -> categories(q);
            default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Relatório não encontrado.");
        };
        if (result.size() > 10000) {
            throw ApiError.invalid("O relatório tem mais de 10.000 linhas. Selecione um período menor.");
        }
        if (export) {
            jdbc.sql("""
                            insert into audit_logs (id,tenant,tenant_owner,actor_user_id,action,entity_type,entity_id,workspace_id,after_json,correlation_id)
                            values (uuidv7(),:tenant,:owner,:actor,'EXPORT','reports',:workspace,:workspace,jsonb_build_object('report',cast(:report as text)),:trace)
                            """).param("tenant", c.tenant()).param("owner", c.owner()).param("actor", c.userId())
                    .param("workspace", c.workspaceId()).param("report", report).param("trace", org.slf4j.MDC.get("traceId"), Types.VARCHAR).update();
        }
        return result;
    }

    private Query query(Scope.Context c, LocalDate start, LocalDate end, UUID account) {
        var workspace = jdbc.sql("select currency, timezone from workspaces where id=:id and tenant=:tenant")
                .param("id", c.workspaceId()).param("tenant", c.tenant()).query().singleRow();
        String timezone = (String) workspace.get("timezone");
        LocalDate today = LocalDate.now(ZoneId.of(timezone));
        LocalDate from = start == null ? today.withDayOfMonth(1) : start;
        LocalDate until = end == null ? from.plusMonths(1).withDayOfMonth(1).minusDays(1) : end;
        if (from.getYear() < 1900 || until.getYear() > 2200 || until.isBefore(from) || ChronoUnit.DAYS.between(from, until) > 365) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe um período de até 366 dias.");
        }
        if (account != null && jdbc.sql("select id from financial_accounts where tenant=:tenant and workspace_id=:workspace and id=:id")
                .param("tenant", c.tenant()).param("workspace", c.workspaceId()).param("id", account).query(UUID.class).optional().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta financeira não encontrada.");
        }
        return new Query(c.tenant(), c.workspaceId(), account, (String) workspace.get("currency"), timezone, new Range(from, until));
    }

    private JdbcClient.StatementSpec sql(String sql, Query q) {
        var statement = jdbc.sql(sql);
        if (sql.contains(":tenant")) statement.param("tenant", q.tenant);
        if (sql.contains(":workspace")) statement.param("workspace", q.workspace);
        if (sql.contains(":account")) statement.param("account", q.account, Types.OTHER);
        if (sql.contains(":start")) statement.param("start", q.period.startDate);
        if (sql.contains(":end")) statement.param("end", q.period.endDate);
        if (sql.contains(":timezone")) statement.param("timezone", q.timezone);
        if (sql.contains(":today")) statement.param("today", q.today());
        return statement;
    }

    private Map<String, Object> summary(Query q, boolean includeSales) {
        String sql = "with movement as (" + MOVEMENTS + """
                )
                select coalesce(sum(amount_signed),0) as "currentBalance",
                    coalesce(sum(amount_signed) filter(where kind='INCOME' and effective_date>=:start),0) as "incomeReceived",
                    -coalesce(sum(amount_signed) filter(where kind='EXPENSE' and effective_date>=:start),0) as "expensePaid",
                    coalesce(sum(amount_signed) filter(where kind in ('INCOME','EXPENSE') and effective_date>=:start),0) as "netCashflow",
                    (select coalesce(sum(outstanding_amount),0) from receivables where tenant=:tenant and workspace_id=:workspace
                        and status in ('OPEN','PARTIAL')) as "openReceivables",
                    (select coalesce(sum(outstanding_amount),0) from payables where tenant=:tenant and workspace_id=:workspace
                        and status in ('OPEN','PARTIAL')) as "openPayables"
                from movement
                """;
        var result = new LinkedHashMap<>(decimalStrings(sql(sql, q).query().singleRow()));
        result.put("currency", q.currency);
        if (includeSales) result.put("confirmedSales", confirmedSales(q));
        return result;
    }

    private String confirmedSales(Query q) {
        return sql("""
                select coalesce(sum(total),0) from sales where tenant=:tenant and workspace_id=:workspace and status='CONFIRMED'
                  and confirmed_at >= (cast(:start as timestamp) at time zone :timezone)
                  and confirmed_at < ((cast(:end as date)+1)::timestamp at time zone :timezone)
                """, q).query(BigDecimal.class).single().toPlainString();
    }

    private List<Map<String, Object>> balances(Query q) {
        return read("with movement as (" + MOVEMENTS + """
                )
                select a.id, a.name, coalesce(sum(m.amount_signed),0) as balance
                from financial_accounts a left join movement m on m.financial_account_id=a.id
                where a.tenant=:tenant and a.workspace_id=:workspace and (cast(:account as uuid) is null or a.id=:account)
                group by a.id, a.name order by a.name, a.id
                """, q);
    }

    private List<Map<String, Object>> cashflow(Query q) {
        return read("with movement as (" + MOVEMENTS + """
                ), posted as (
                    select effective_date as day,
                           sum(amount_signed) filter(where kind='INCOME') as income,
                           -sum(amount_signed) filter(where kind='EXPENSE') as expense
                    from movement where effective_date>=:start group by effective_date
                ), payable as (
                    select due_date as day, sum(outstanding_amount) as amount from payables
                    where tenant=:tenant and workspace_id=:workspace and status in ('OPEN','PARTIAL')
                      and outstanding_amount>0 and due_date between :start and :end group by due_date
                ), receivable as (
                    select due_date as day, sum(outstanding_amount) as amount from receivables
                    where tenant=:tenant and workspace_id=:workspace and status in ('OPEN','PARTIAL')
                      and outstanding_amount>0 and due_date between :start and :end group by due_date
                )
                select cast(d.day as date) as date, coalesce(p.income,0) as income, coalesce(p.expense,0) as expense,
                       coalesce(r.amount,0) as "projectedIncome", coalesce(o.amount,0) as "projectedExpense"
                from generate_series(cast(:start as timestamp),cast(:end as timestamp),interval '1 day') d(day)
                left join posted p on p.day=cast(d.day as date)
                left join payable o on o.day=cast(d.day as date)
                left join receivable r on r.day=cast(d.day as date) order by d.day
                """, q);
    }

    private List<Map<String, Object>> transactionTypes(Query q) {
        return read("""
                select t.type,count(*) as count
                from financial_transactions t
                where t.tenant=:tenant and t.workspace_id=:workspace
                  and t.effective_date between :start and :end
                  and (cast(:account as uuid) is null or t.financial_account_id=:account
                    or exists (select 1 from financial_movements m
                        where m.tenant=t.tenant and m.workspace_id=t.workspace_id and m.transaction_id=t.id
                          and m.financial_account_id=:account))
                group by t.type order by t.type
                """, q);
    }

    private List<Map<String, Object>> userMovements(Query q) {
        return read("""
                with creators as (
                    select distinct on (entity_type,entity_id) entity_type,entity_id,actor_user_id
                    from audit_logs
                    where tenant=:tenant and workspace_id=:workspace and action='CREATE'
                      and entity_type in ('TRANSACTION','PAYMENT') and actor_user_id is not null
                    order by entity_type,entity_id,created_at,id
                ), posted as (
                    select coalesce(tc.actor_user_id,pc.actor_user_id) as actor,
                           m.amount_signed,coalesce(original.type,t.type) as kind
                    from financial_movements m
                    join financial_transactions t on t.id=m.transaction_id and t.tenant=m.tenant and t.workspace_id=m.workspace_id
                    left join financial_transactions original on original.id=t.reversed_transaction_id
                        and original.tenant=t.tenant and original.workspace_id=t.workspace_id
                    left join payments p on p.transaction_id=coalesce(original.id,t.id)
                        and p.tenant=m.tenant and p.workspace_id=m.workspace_id
                    left join creators tc on tc.entity_type='TRANSACTION' and tc.entity_id=coalesce(original.id,t.id)
                    left join creators pc on pc.entity_type='PAYMENT' and pc.entity_id=p.id
                    where m.tenant=:tenant and m.workspace_id=:workspace
                      and m.posted_at >= (cast(:start as timestamp) at time zone :timezone)
                      and m.posted_at < ((cast(:end as date)+1)::timestamp at time zone :timezone)
                      and (cast(:account as uuid) is null or m.financial_account_id=:account)
                      and coalesce(original.type,t.type) in ('INCOME','EXPENSE')
                ), totals as (
                    select actor,coalesce(sum(amount_signed) filter(where kind='INCOME'),0) as income,
                           -coalesce(sum(amount_signed) filter(where kind='EXPENSE'),0) as expense,
                           count(*) as count
                    from posted group by actor
                ), actors as (
                    select user_id as actor from workspace_members where tenant=:tenant and workspace_id=:workspace
                    union select actor from totals
                )
                select a.actor as "userId",coalesce(u.full_name,'Sem identificação') as name,
                       coalesce(t.income,0) as income,coalesce(t.expense,0) as expense,coalesce(t.count,0) as count
                from actors a
                left join users u on u.id=a.actor
                left join totals t on t.actor is not distinct from a.actor
                order by (a.actor is null),name,a.actor
                """, q);
    }

    private List<Map<String, Object>> categories(Query q) {
        return read("with movement as (" + MOVEMENTS + """
                )
                select m.category_id as "categoryId", coalesce(c.name,'Sem categoria') as name,
                       coalesce(sum(m.amount_signed) filter(where m.kind='INCOME'),0) as income,
                       -coalesce(sum(m.amount_signed) filter(where m.kind='EXPENSE'),0) as expense
                from movement m left join financial_categories c on c.id=m.category_id and c.tenant=:tenant and c.workspace_id=:workspace
                where m.kind in ('INCOME','EXPENSE') and m.effective_date>=:start
                group by m.category_id,c.name order by name,m.category_id
                """, q);
    }

    private Map<String, Object> alerts(Query q) {
        return decimalStrings(sql("""
                select (select count(*) from payables where tenant=:tenant and workspace_id=:workspace
                          and outstanding_amount>0 and status in ('OPEN','PARTIAL')) as "openPayables",
                       (select count(*) from receivables where tenant=:tenant and workspace_id=:workspace
                          and outstanding_amount>0 and status in ('OPEN','PARTIAL')) as "openReceivables",
                       (select count(*) from payables where tenant=:tenant and workspace_id=:workspace
                          and outstanding_amount>0 and status in ('OPEN','PARTIAL') and due_date<:today) as "overduePayables",
                       (select count(*) from receivables where tenant=:tenant and workspace_id=:workspace
                          and outstanding_amount>0 and status in ('OPEN','PARTIAL') and due_date<:today) as "overdueReceivables"
                """, q).query().singleRow());
    }

    private List<Map<String, Object>> aging(Query q) {
        return read("""
                with balances as (
                    select 'PAYABLE' as type,due_date,outstanding_amount from payables where tenant=:tenant and workspace_id=:workspace
                        and outstanding_amount>0 and status in ('OPEN','PARTIAL')
                    union all
                    select 'RECEIVABLE',due_date,outstanding_amount from receivables where tenant=:tenant and workspace_id=:workspace
                        and outstanding_amount>0 and status in ('OPEN','PARTIAL')
                ), buckets as (
                    select type,outstanding_amount,
                           case when due_date>=:today then 'A vencer' when :today-due_date<=30 then '01–30 dias'
                                when :today-due_date<=60 then '31–60 dias' when :today-due_date<=90 then '61–90 dias'
                                else 'Acima de 90 dias' end as bucket
                    from balances where due_date between :start and :end
                )
                select type,bucket,count(*) as count,sum(outstanding_amount) as amount
                from buckets group by type,bucket order by type,bucket
                """, q);
    }

    private List<Map<String, Object>> sales(Query q) {
        return read("""
                select (s.confirmed_at at time zone :timezone)::date as date,c.id as "customerId",c.name as customer,
                       count(*) as count,sum(s.total) as total
                from sales s join customers c on c.id=s.customer_id and c.tenant=s.tenant and c.workspace_id=s.workspace_id
                where s.tenant=:tenant and s.workspace_id=:workspace and s.status='CONFIRMED'
                    and s.confirmed_at >= (cast(:start as timestamp) at time zone :timezone)
                    and s.confirmed_at < ((cast(:end as date)+1)::timestamp at time zone :timezone)
                group by 1,c.id,c.name order by date desc,c.name limit 10001
                """, q);
    }

    private List<Map<String, Object>> salesItems(Query q) {
        return read("""
                select i.catalog_item_id as "catalogItemId",i.description_snapshot as item,
                       sum(i.quantity) as quantity,sum(i.line_total) as total
                from sale_items i join sales s on s.id=i.sale_id and s.tenant=i.tenant and s.workspace_id=i.workspace_id
                where i.tenant=:tenant and i.workspace_id=:workspace and s.status='CONFIRMED'
                    and s.confirmed_at >= (cast(:start as timestamp) at time zone :timezone)
                    and s.confirmed_at < ((cast(:end as date)+1)::timestamp at time zone :timezone)
                group by i.catalog_item_id,i.description_snapshot order by total desc,item limit 10001
                """, q);
    }

    private List<Map<String, Object>> read(String sql, Query q) {
        return sql(sql, q).query().listOfRows().stream().map(Reports::decimalStrings).toList();
    }

    record Range(LocalDate startDate, LocalDate endDate) {
    }

    record Query(UUID tenant, UUID workspace, UUID account, String currency, String timezone, Range period) {
        LocalDate today() {
            return LocalDate.now(ZoneId.of(timezone));
        }

        Query range(Range range) {
            return new Query(tenant, workspace, account, currency, timezone, range);
        }
    }
}

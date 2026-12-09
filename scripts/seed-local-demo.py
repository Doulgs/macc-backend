#!/usr/bin/env python3
"""Populate the local debug database only. Existing records are preserved.

Run: python3 scripts/seed-local-demo.py
Creates a private pg_dump backup, then commits the whole fixture atomically.
Repeated execution is refused to avoid duplicating the demonstration dataset.
"""
import datetime as dt
import hashlib
import json
from pathlib import Path
import subprocess
import uuid
from zoneinfo import ZoneInfo

ROOT = Path(__file__).resolve().parents[1]
CONTAINER = 'postgres'
MARKER = 'ALMACH-DEMO-2026-11'


def run(*args, **kwargs):
    return subprocess.run(args, check=True, **kwargs)


def query(sql):
    return run('docker', 'exec', CONTAINER, 'psql', '-X', '-U', 'postgres', '-d', database,
               '-At', '-v', 'ON_ERROR_STOP=1', '-c', sql, capture_output=True, text=True).stdout.strip()


service = run('docker', 'inspect', CONTAINER, '--format',
              '{{index .Config.Labels "com.docker.compose.project"}}/{{index .Config.Labels "com.docker.compose.service"}}',
              capture_output=True, text=True).stdout.strip()
if service != 'andromeda/postgres':
    raise SystemExit('Refusing: container is not the local debug service.')
database = run('docker', 'exec', CONTAINER, 'printenv', 'POSTGRES_DB',
               capture_output=True, text=True).stdout.strip()
tenant = query("select id from accounts where slug='syntaxsoul' and plan_code<>'PLATFORM'")
if not tenant or '\n' in tenant:
    raise SystemExit('Expected exactly one local SyntaxSoul workspace.')
owner = query(f"select tenant_owner from accounts where id='{tenant}'")
company = query(f"select id from companies where tenant='{tenant}' and is_primary")
actor = query(f"select user_id from accounts_users where tenant='{tenant}' and is_owner limit 1")
if not company or not actor:
    raise SystemExit('Expected an existing primary company and owner membership.')
if query(f"select count(*) from idempotency_keys where endpoint='DEMO_SEED' and tenant='{tenant}'") != '0':
    raise SystemExit('Demo dataset already exists; no data changed.')

backup = ROOT / '.backups' / ('before-demo-' + dt.datetime.now().strftime('%Y%m%d-%H%M%S') + '.dump')
backup.parent.mkdir(mode=0o700, exist_ok=True)
with backup.open('xb') as output:
    backup.chmod(0o600)
    run('docker', 'exec', CONTAINER, 'pg_dump', '-U', 'postgres', '-d', database, '-Fc', stdout=output)

today = dt.datetime.now(ZoneInfo('America/Sao_Paulo')).date()
month = today.replace(day=1)
sql = ['BEGIN;', "SET LOCAL timezone='America/Sao_Paulo';",
       "SELECT pg_advisory_xact_lock(hashtext('ALMACH-local-demo'));",
       f"DO $$ BEGIN IF EXISTS(SELECT 1 FROM idempotency_keys WHERE endpoint='DEMO_SEED' AND tenant='{tenant}') THEN RAISE EXCEPTION 'Demo already loaded'; END IF; END $$;"]
counts = {}


def uid(key):
    value = uuid.uuid5(uuid.NAMESPACE_URL, MARKER + '/' + key)
    return str(uuid.UUID(int=(value.int & ~(15 << 76)) | (7 << 76)))


def literal(value):
    if value is None:
        return 'NULL'
    if isinstance(value, bool):
        return 'true' if value else 'false'
    if isinstance(value, (int, float)):
        return str(value)
    if isinstance(value, (dict, list)):
        value = json.dumps(value, ensure_ascii=False)
    return "'" + str(value).replace("'", "''") + "'"


def insert(table, fixture_key, scoped=True, **values):
    record = {'id': uid(fixture_key), 'tenant': tenant, 'tenant_owner': owner}
    if scoped:
        record['company_id'] = company
    record.update(values)
    sql.append(f"INSERT INTO {table} ({','.join(record)}) VALUES ({','.join(map(literal, record.values()))});")
    counts[table] = counts.get(table, 0) + 1
    return record['id']


def audit(entity, entity_id, user, date=None):
    insert('audit_logs', 'audit/' + entity_id, actor_user_id=user, action='CREATE',
           entity_type=entity, entity_id=entity_id, after_json={'demo': True},
           correlation_id=MARKER, **({'created_at': str(date) + ' 12:00:00-03'} if date else {}))


users = [actor]
for i, (name, role) in enumerate([('Ana Martins', 'FINANCE'), ('Bruno Costa', 'SALES'), ('Carla Souza', 'ADMIN'), ('Diego Lima', 'VIEWER')]):
    user = insert('users', f'user/{i}', False, full_name=name + ' [DEMO]',
                  email=f'demo.{i}@example.test', normalized_email=f'demo.{i}@example.test',
                  password_hash='!disabled-demo-login', email_verified_at=str(today), status='ACTIVE')
    insert('accounts_users', f'member/{i}', False, account_id=tenant, user_id=user, membership_role='MEMBER')
    insert('users_companies', f'access/{i}', user_id=user, company_role=role)
    users.append(user)

branch = insert('companies', 'branch', False, legal_name='SyntaxSoul Laboratório [DEMO]',
                trade_name='Filial de demonstração', is_primary=False)
insert('users_companies', 'branch-owner', False, company_id=branch, user_id=actor, company_role='ADMIN')
for feature in query('select id from features order by feature_key').splitlines():
    if query(f"select count(*) from account_features where tenant='{tenant}' and feature_id='{feature}'") == '0':
        insert('account_features', 'feature/' + feature, False, account_id=tenant, feature_id=feature, enabled=True)

accounts = []
for i, (name, kind, balance) in enumerate([('Conta operacional', 'CHECKING', 35000), ('Caixa', 'CASH', 1800), ('Reserva', 'SAVINGS', 18000), ('Carteira digital', 'WALLET', 3200)]):
    account = insert('financial_accounts', f'account/{i}', name=name + ' [DEMO]', type=kind,
                     institution='Instituição fictícia', initial_balance=balance, opening_date=month-dt.timedelta(days=190))
    accounts.append(account)
    entry = insert('financial_transactions', f'opening/{i}', type='ADJUSTMENT', description='Saldo inicial [DEMO]',
                   amount=balance, effective_date=month-dt.timedelta(days=190), status='CONFIRMED',
                   financial_account_id=account, reference_type='OPENING', reference_id=account)
    insert('financial_movements', f'opening-movement/{i}', transaction_id=entry, financial_account_id=account,
           amount_signed=balance, posted_at=str(month-dt.timedelta(days=190))+' 00:00:00-03', movement_type='OPENING')
    audit('TRANSACTION', entry, actor)

categories = {'INCOME': [], 'EXPENSE': []}
for kind, names in [('INCOME', ['Projetos', 'Assinaturas', 'Consultoria']), ('EXPENSE', ['Pessoal', 'Infraestrutura', 'Marketing', 'Impostos', 'Escritório', 'Serviços'])]:
    for i, name in enumerate(names):
        categories[kind].append(insert('financial_categories', f'category/{kind}/{i}', name=name+' [DEMO]', kind=kind))
insert('financial_categories', 'subcategory', name='Hospedagem [DEMO]', kind='EXPENSE', parent_id=categories['EXPENSE'][1])


def transaction(key, kind, amount, date, status='CONFIRMED', account=None, category=None, reference=None, reference_id=None, reversed_id=None):
    account = account or accounts[0]
    entry = insert('financial_transactions', key, type=kind, description=key.replace('/', ' · ')+' [DEMO]',
                   amount=amount, effective_date=date, status=status, financial_account_id=account,
                   category_id=category, reference_type=reference, reference_id=reference_id,
                   reversed_transaction_id=reversed_id, created_at=str(min(date, today))+' 12:00:00-03')
    if status in ('CONFIRMED', 'REVERSED') and kind != 'TRANSFER':
        signed = -amount if kind == 'EXPENSE' or reversed_id else amount
        insert('financial_movements', 'movement/'+key, transaction_id=entry, financial_account_id=account,
               amount_signed=signed, posted_at=str(date)+' 12:00:00-03', movement_type='REVERSAL' if reversed_id else kind)
    audit('TRANSACTION', entry, users[int(hashlib.sha256(key.encode()).hexdigest(), 16) % len(users)], min(date, today))
    return entry


for i in range(180):
    date = today - dt.timedelta(days=i % 170)
    kind = 'INCOME' if i % 3 == 0 else 'EXPENSE'
    status = ['CONFIRMED']*7 + ['SCHEDULED', 'DRAFT', 'CANCELED']
    transaction(f'Fluxo/{i+1:03}', kind, 250 + (i*397 % 6500), date, status[i % 10],
                accounts[i % 4], categories[kind][i % len(categories[kind])])
for i in range(8):
    entry = transaction(f'Transferência/{i}', 'TRANSFER', 1200+i*150, today-dt.timedelta(days=i*3))
    insert('transfers', f'transfer/{i}', transaction_id=entry, source_account_id=accounts[0], destination_account_id=accounts[2],
           amount=1200+i*150, effective_date=today-dt.timedelta(days=i*3))
    for j, sign in [(0,-1), (2,1)]:
        insert('financial_movements', f'transfer-movement/{i}/{j}', transaction_id=entry, financial_account_id=accounts[j],
               amount_signed=sign*(1200+i*150), posted_at=str(today-dt.timedelta(days=i*3))+' 12:00:00-03', movement_type='TRANSFER')
original = transaction('Estorno/original', 'INCOME', 850, today-dt.timedelta(days=3), 'REVERSED', category=categories['INCOME'][0])
transaction('Estorno/devolução', 'ADJUSTMENT', 850, today-dt.timedelta(days=1), reference='REVERSAL', reference_id=original, reversed_id=original)

customers = []
for i, name in enumerate(['Aurora Comércio', 'Horizonte Design', 'Nuvem Azul', 'Jardim Solar', 'Vila Café', 'Ponto Criativo', 'Lagoa Tech', 'Monte Verde', 'Estrela Studio', 'Maré Digital', 'Vale Serviços', 'Pérola Eventos']):
    customers.append(insert('customers', f'customer/{i}', name=name+' [DEMO]', email=f'cliente.{i}@example.test',
                            address=f'Rua Fictícia, {100+i} — Cidade de Demonstração', status='ARCHIVED' if i==11 else 'ACTIVE'))
catalog = []
for i, name in enumerate(['Consultoria técnica', 'Desenvolvimento de aplicação', 'Manutenção mensal', 'Licença de software', 'Treinamento', 'Kit de implantação']):
    catalog.append(insert('catalog_items', f'catalog/{i}', sku=f'DEMO-{i+1:03}', name=name+' [DEMO]',
                          kind='PRODUCT' if i in (3,5) else 'SERVICE', base_price=900+i*450))


def obligation_payment(key, table, obligation, kind, amount, date, category):
    payment_id = uid('payment/'+key)
    entry = transaction('Baixa/'+key, kind, amount, date, category=category, reference='PAYMENT', reference_id=payment_id)
    insert('payments', 'payment/'+key, **{'payable_id' if table=='payables' else 'receivable_id': obligation},
           financial_account_id=accounts[0], amount=amount, paid_at=str(date)+' 12:00:00-03', transaction_id=entry)
    audit('PAYMENT', payment_id, users[1], date)


for i in range(24):
    status = 'DRAFT' if i%6==4 else 'CANCELED' if i%6==5 else 'CONFIRMED'
    date = today-dt.timedelta(days=i*4)
    price = 900+(i%6)*450
    total = price*3
    sale = insert('sales', f'sale/{i}', customer_id=customers[i%11], sale_number=f'DEMO-{i+1:04}', sale_date=date,
                  status=status, subtotal=total, total=total, installment_count=3, first_due_date=date,
                  confirmed_at=str(date)+' 12:00:00-03' if status=='CONFIRMED' else None)
    insert('sale_items', f'sale-item/{i}', sale_id=sale, catalog_item_id=catalog[i%6],
           description_snapshot=['Consultoria técnica','Desenvolvimento de aplicação','Manutenção mensal','Licença de software','Treinamento','Kit de implantação'][i%6]+' [DEMO]',
           unit_snapshot='UN', quantity=3, unit_price=price, line_total=total)
    if status != 'CONFIRMED':
        continue
    for j in range(3):
        due = date+dt.timedelta(days=30*j)
        paid = price if j==0 else price/2 if j==1 and i%2==0 else 0
        category = categories['INCOME'][i%3]
        receivable = insert('receivables', f'sale-receivable/{i}/{j}', customer_id=customers[i%11], sale_id=sale,
                            installment_number=j+1, description=f'Parcela {j+1}/3 · DEMO-{i+1:04}', original_amount=price,
                            outstanding_amount=price-paid, due_date=due, status='PAID' if paid==price else 'PARTIAL' if paid else 'OPEN', category_id=category)
        insert('sale_installments', f'installment/{i}/{j}', sale_id=sale, sequence=j+1, due_date=due, amount=price, receivable_id=receivable)
        if paid:
            obligation_payment(f'sale/{i}/{j}', 'receivables', receivable, 'INCOME', paid, min(due,today), category)

for table, kind in [('payables','EXPENSE'), ('receivables','INCOME')]:
    for i in range(20):
        amount=600+i*170
        status=['OPEN','PARTIAL','PAID','CANCELED'][i%4]
        paid=amount if status=='PAID' else amount/2 if status=='PARTIAL' else 0
        category=categories[kind][i%len(categories[kind])]
        obligation=insert(table, f'{table}/{i}', description=f'{"Despesa" if kind=="EXPENSE" else "Receita"} contratada {i+1} [DEMO]',
                          original_amount=amount, outstanding_amount=0 if status=='CANCELED' else amount-paid,
                          due_date=today+dt.timedelta(days=(i-10)*10), status=status, category_id=category,
                          **({'supplier_name':f'Fornecedor {i+1} [DEMO]'} if table=='payables' else {'customer_id':customers[i%11]}))
        if paid:
            obligation_payment(f'{table}/{i}', table, obligation, kind, paid, today-dt.timedelta(days=i), category)

for i, status in enumerate(['DRAFT','SUBMITTED','APPROVED','REJECTED','ACTIVE','CLOSED','ARCHIVED']):
    approved=status in ('APPROVED','ACTIVE','CLOSED')
    budget=insert('budgets', f'budget/{i}', name=f'Planejamento {status} [DEMO]', period_start=month-dt.timedelta(days=30*i),
                  period_end=month+dt.timedelta(days=29), status=status, submitted_by=actor if status!='DRAFT' else None,
                  approved_by=users[3] if approved else None, approved_at=str(today)+' 09:00:00-03' if approved else None)
    for j, category in enumerate(categories['EXPENSE']):
        insert('budget_lines', f'budget-line/{i}/{j}', budget_id=budget, category_id=category, limit_amount=3000+j*2000,
               alert_percentage=80, notes='Cenário fictício para testar acompanhamento')
    if approved or status=='REJECTED':
        insert('budget_approvals', f'approval/{i}', budget_id=budget, user_id=users[3],
               decision='REJECTED' if status=='REJECTED' else 'APPROVED', comment='Decisão de demonstração')

for i, status in enumerate(['DRAFT','PAUSED']):
    graph={'nodes':[{'id':'trigger','type':'trigger','kind':'EXPENSE_CONFIRMED','x':80,'y':80},
                    {'id':'notify','type':'action','kind':'NOTIFY_FINANCE','x':360,'y':80},
                    {'id':'end','type':'end','kind':'END','x':640,'y':80}],
           'edges':[{'source':'trigger','target':'notify'},{'source':'notify','target':'end'}]}
    workflow=insert('workflows', f'workflow/{i}', name=f'Aviso de despesas · {status} [DEMO]', status=status,
                    definition_json=graph, published_version=1 if status=='PAUSED' else None)
    if status=='PAUSED':
        version=insert('workflow_versions', 'workflow-version', workflow_id=workflow, version_number=1, definition_json=graph)
        for j, state in enumerate(['COMPLETED','SKIPPED','FAILED']):
            event=insert('workflow_source_events', f'workflow-event/{j}', kind='EXPENSE_CONFIRMED', source_id=uid('Fluxo/002'), amount=647)
            insert('workflow_runs', f'run/{j}', workflow_version_id=version, trigger_kind='EXPENSE_CONFIRMED', event_id=event,
                   source_id=uid('Fluxo/002'), status=state, started_at=str(today)+' 11:59:00-03', finished_at=str(today)+' 12:00:00-03', attempts=1,
                   error_code='DEMO_SIMULATED_FAILURE' if state=='FAILED' else None)
for i in range(8):
    insert('notification_events', f'notification/{i}', False, user_id=actor, type='NOTIFY_FINANCE' if i%2 else 'REQUEST_APPROVAL',
           payload_json={'companyId':company,'workflow':'Aviso de despesas [DEMO]','trigger':'EXPENSE_CONFIRMED','demo':True},
           status='READ' if i%3==0 else 'UNREAD', read_at=str(today) if i%3==0 else None)

for i in range(3):
    insert('invitations', f'invitation/{i}', account_id=tenant, email=f'convite.{i}@example.test', role=['FINANCE','SALES','VIEWER'][i],
           token_hash=hashlib.sha256(f'{MARKER}/invite/{i}'.encode()).hexdigest(), expires_at=str(today-dt.timedelta(days=1)), invited_by=actor,
           accepted_at=str(today-dt.timedelta(days=2)) if i==1 else None, revoked_at=str(today) if i==2 else None)
for table in ['refresh_sessions','password_reset_tokens','email_verification_tokens']:
    extra={'family_id':uid('session-family'), 'revoked_at':str(today)} if table=='refresh_sessions' else {'used_at':str(today-dt.timedelta(days=2))}
    insert(table, table, False, user_id=users[1], token_hash=hashlib.sha256((MARKER+table).encode()).hexdigest(),
           expires_at=str(today-dt.timedelta(days=1)), **extra)
insert('idempotency_keys','idempotency',False,key=MARKER,actor_user_id=actor,endpoint='DEMO_SEED',
       payload_hash=hashlib.sha256(MARKER.encode()).hexdigest(),response_status=201,response_json={'demo':True},expires_at=str(today-dt.timedelta(days=1)))
insert('outbox_events','outbox',False,aggregate_type='DEMO',aggregate_id=company,event_type='DEMO',
       payload_json={'demo':True},published_at=str(today)+' 12:00:00-03')

# Only a revoked fictitious platform user receives inert platform fixtures.
platform='019aa000-0000-7000-8000-000000000002'
platform_user=insert('users','platform-user',False,tenant=platform,full_name='Operador inativo [DEMO]',
                     email='platform.demo@example.test',normalized_email='platform.demo@example.test',password_hash='!disabled-demo-login',status='REVOKED')
insert('platform_mfa_state','platform-mfa',False,tenant=platform,user_id=platform_user,last_tick=-1,attempts=0)
insert('platform_grants','platform-grant',False,tenant=platform,user_id=platform_user,family_id=uid('platform-family'),
       token_hash=hashlib.sha256((MARKER+'platform').encode()).hexdigest(),expires_at=str(today-dt.timedelta(days=1)))

# An extra workspace can be selected by the real owner and has its own small ledger.
company=branch
branch_account=insert('financial_accounts','branch-account',name='Caixa da filial [DEMO]',type='CASH',initial_balance=0,opening_date=month)
transaction('Filial/serviço','INCOME',2800,today,account=branch_account)

sql.extend(["SET CONSTRAINTS ALL IMMEDIATE;", 'COMMIT;'])
result=run('docker','exec','-i',CONTAINER,'psql','-X','-U','postgres','-d',database,'-v','ON_ERROR_STOP=1',
           input='\n'.join(sql),text=True,stdout=subprocess.DEVNULL)
print('Backup:',backup)
print('Inserted rows:',json.dumps(counts,ensure_ascii=False,sort_keys=True))
print('Total fixture rows:',sum(counts.values()))

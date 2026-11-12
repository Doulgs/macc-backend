# Semântica financeira

O saldo deriva dos movimentos assinados. Abertura registra movimento próprio;
transferências registram duas pernas opostas e não são receitas nem despesas.
A confirmação publica efeitos de caixa; estorno registra movimentos inversos
e mantém o histórico.

Venda confirmada gera recebíveis com residual na última parcela. O caixa só
muda quando há baixa. Obrigações podem ser liquidadas parcialmente; a baixa
e o estorno atualizam o valor em aberto na mesma transação do movimento.

Dinheiro é calculado com BigDecimal e armazenado como numeric. O MVP usa BRL.
Relatórios agrupam pelo fuso da empresa. O orçamento mede despesas de caixa
classificadas e exclui transferências. A DRE é uma visão gerencial de caixa.

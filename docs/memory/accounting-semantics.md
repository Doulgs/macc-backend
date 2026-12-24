# Semântica financeira

O saldo deriva dos movimentos assinados. Abertura registra movimento próprio;
transferências registram duas pernas opostas e não são receitas nem despesas.
A confirmação publica efeitos de caixa; estorno registra movimentos inversos
e mantém o histórico.

Venda confirmada gera recebíveis com residual na última parcela. O caixa só
muda quando há baixa. Na venda do PDV, cada forma de pagamento vira um recebível:
o que entra na hora recebe a baixa na mesma transação, na conta definida em
`sale_payment_accounts`. Sem definição, dinheiro vai para a primeira conta do tipo
Caixa, e Pix, débito e outras para a primeira conta bancária. Cartão de crédito e
crédito loja ficam a receber em 30 dias; débito sem conta, em 1 dia. Cupom e
cortesia não geram recebível. O troco é descontado do dinheiro. Cancelar a venda
estorna as baixas feitas pela confirmação; as feitas por uma pessoa continuam
exigindo estorno manual. Obrigações podem ser liquidadas parcialmente; a baixa
e o estorno atualizam o valor em aberto na mesma transação do movimento.

Dinheiro é calculado com BigDecimal e armazenado como numeric. O MVP usa BRL.
Relatórios agrupam pelo fuso da empresa. O orçamento mede despesas de caixa
classificadas e exclui transferências. A DRE é uma visão gerencial de caixa.

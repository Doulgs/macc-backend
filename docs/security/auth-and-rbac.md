# Sessão e papéis

O login recebe identificador da conta, e-mail e senha. A marca é resolvida pelo
host verificado. A API emite JWT curto e refresh opaco, com rotação por família.
Logout, troca de senha e suspensão revogam a sessão. Tokens de recuperação e
convite são temporários, de uso único e armazenados em hash.

Papéis de conta (OWNER, ADMIN, MEMBER e VIEWER) não substituem o papel da
empresa (ADMIN, FINANCE, SALES ou VIEWER). Gestão de workspaces exige
administração da conta. Gestão de membros exige administração da empresa.
Papéis financeiros e comerciais limitam comandos e indicadores; habilitar um
recurso no plano não concede a permissão correspondente.

Convites indicam e-mail, empresa e papel, com prazo exibido na interface.
Aceitar convite de uma empresa não torna a pessoa administradora da conta.
Um usuário existente informa a senha da conta antes de ganhar novo acesso.

O console técnico requer o operador configurado e TOTP. Sua concessão dura
dez minutos e é vinculada à família da sessão. A API nunca devolve JWTs ao
JavaScript do browser; o BFF controla cookies de sessão e verifica a origem
nas mutações.

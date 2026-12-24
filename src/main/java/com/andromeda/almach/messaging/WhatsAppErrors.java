package com.andromeda.almach.messaging;

/** Explains the Meta error codes that people can act on. */
final class WhatsAppErrors {
    /** The access to the number was lost, so the channel must be connected again. */
    static final int TOKEN = 190;

    private WhatsAppErrors() {
    }

    static String describe(int code) {
        return switch (code) {
            case TOKEN, 10, 200, 3 -> "O acesso ao WhatsApp expirou ou foi removido. Conecte o número novamente.";
            case 131047 -> "Passaram 24 horas da última mensagem do cliente. Use um modelo aprovado.";
            case 131026 -> "A mensagem não pôde ser entregue. O número pode não ter WhatsApp.";
            case 131042 -> "Há um problema com a forma de pagamento da conta do WhatsApp na Meta.";
            case 131049 -> "O WhatsApp não entregou esta mensagem para proteger o cliente do excesso de envios.";
            case 131050 -> "O cliente pediu para não receber mensagens de marketing.";
            case 131051, 131053 -> "O WhatsApp não aceita este tipo de arquivo ou mensagem.";
            case 131056, 130429, 80007, 4 -> "Muitas mensagens em pouco tempo. Aguarde um pouco e tente de novo.";
            case 131031, 368 -> "A conta do WhatsApp está bloqueada pela Meta. Veja o motivo no Gerenciador do WhatsApp.";
            case 131045, 133010 -> "O número ainda não está registrado na API do WhatsApp.";
            case 131021 -> "Não é possível enviar mensagem para o próprio número.";
            case 132000, 132012, 132018 -> "Os campos preenchidos não combinam com o modelo.";
            case 132001 -> "O modelo não existe ou ainda não foi aprovado neste idioma.";
            case 132015, 132016 -> "O modelo está pausado ou desativado pela Meta.";
            case 133005, 133006, 136025 -> "O número usa verificação em duas etapas. Desative o PIN no Gerenciador do WhatsApp e tente de novo.";
            case 100 -> "O WhatsApp não aceitou os dados enviados.";
            default -> "O WhatsApp não aceitou a operação" + (code == 0 ? "." : " (código " + code + ").");
        };
    }
}

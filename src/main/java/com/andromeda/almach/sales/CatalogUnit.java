package com.andromeda.almach.sales;

import java.util.Locale;
import java.util.Optional;

enum CatalogUnit {
    UN("Unidade"),
    PC("Peça"),
    PAR("Par"),
    CJ("Conjunto"),
    KIT("Kit"),
    DZ("Dúzia"),
    CX("Caixa"),
    PCT("Pacote"),
    FD("Fardo"),
    RL("Rolo"),
    SC("Saco"),
    FR("Frasco"),
    KG("Quilograma"),
    G("Grama"),
    MG("Miligrama"),
    T("Tonelada"),
    L("Litro"),
    ML("Mililitro"),
    M("Metro"),
    CM("Centímetro"),
    MM("Milímetro"),
    M2("Metro quadrado"),
    M3("Metro cúbico"),
    H("Hora"),
    MIN("Minuto"),
    DIA("Dia"),
    MES("Mês"),
    SV("Serviço");

    private final String label;

    CatalogUnit(String label) {
        this.label = label;
    }

    String label() {
        return label;
    }

    static Optional<CatalogUnit> fromCode(String code) {
        try {
            return Optional.of(valueOf(code.toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }
}

package com.andromeda.almach.assistant;

import java.util.List;
import java.util.Map;

/**
 * One dialect of model API. The transcript has the items of the provider exactly as it wrote them: reasoning and signatures
 * must return unchanged while the same answer continues.
 */
interface ModelProvider {
    int MAX_OUTPUT = 16_000;

    Reply ask(Request request);

    List<Object> person(String text);

    List<Object> assistant(String text);

    List<Object> results(List<Outcome> outcomes);

    /** Checks the key and returns the models that it can use. */
    List<Model> models(String url, String key);

    record Request(String url, String key, String model, String system, List<ToolCatalog.Tool> tools, List<Object> transcript) {
    }

    /**
     * @param items what the provider wrote, to be sent back with the results
     */
    record Reply(String text, List<Call> calls, List<Object> items, Usage usage) {
    }

    record Call(String id, String name, Map<String, Object> input) {
    }

    record Outcome(String callId, String name, String content, boolean failed) {
    }

    /**
     * @param input every token read, including the cached and the written ones
     */
    record Usage(long input, long cached, long written, long output) {
    }

    record Model(String id, String name) {
    }

    /** The message is shown to the person. */
    final class Failure extends RuntimeException {
        Failure(String message) {
            super(message);
        }

        static Failure status(int status) {
            return new Failure(switch (status) {
                case 401, 403 -> "O provedor de IA recusou a chave. Confira a chave em Configurações, Hour.IA.";
                case 402 -> "A conta no provedor de IA está sem saldo.";
                case 404 -> "O modelo escolhido não está disponível nesta chave.";
                case 413 -> "A conversa ficou grande demais. Comece uma nova.";
                case 429 -> "O provedor de IA atingiu o limite de uso. Tente de novo em instantes.";
                case 400, 422 -> "O provedor de IA não aceitou o pedido. Tente outro modelo.";
                default -> "O provedor de IA está indisponível. Tente de novo em instantes.";
            });
        }
    }
}

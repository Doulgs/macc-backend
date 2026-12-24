package com.andromeda.almach.assistant;

import com.andromeda.almach.shared.ApiError;

enum Provider {
    ANTHROPIC("Claude (Anthropic)"), OPENAI("OpenAI"), GEMINI("Gemini (Google)"), DEEPSEEK("DeepSeek"), OPENROUTER("OpenRouter");

    final String label;

    Provider(String label) {
        this.label = label;
    }

    static Provider of(String name) {
        try {
            return valueOf(name);
        } catch (IllegalArgumentException | NullPointerException unknown) {
            throw ApiError.bad("Provedor inválido.");
        }
    }
}

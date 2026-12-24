package com.andromeda.almach.assistant;

import com.andromeda.almach.shared.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/assistant")
class AssistantController {
    private final AssistantAgent agent;
    private final AssistantChats chats;
    private final AssistantSettings settings;
    private final SqlStore store;
    private final Scope scope;

    AssistantController(AssistantAgent agent, AssistantChats chats, AssistantSettings settings, SqlStore store, Scope scope) {
        this.agent = agent;
        this.chats = chats;
        this.settings = settings;
        this.store = store;
        this.scope = scope;
    }

    @GetMapping
    Object overview() {
        return chats.overview();
    }

    @GetMapping("/conversations")
    Object conversations(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return chats.list(page, size);
    }

    @GetMapping("/conversations/{id}/messages")
    Object messages(@PathVariable UUID id, @RequestParam(required = false) UUID before) {
        return chats.messages(id, before);
    }

    @DeleteMapping("/conversations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        chats.delete(id);
    }

    @PostMapping("/messages")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Object ask(@Valid @RequestBody Question input, @RequestHeader(value = "Idempotency-Key", required = false) String key, HttpServletRequest request) {
        if (key != null && (key.isBlank() || key.length() > 180)) throw ApiError.bad("Chave de idempotência inválida.");
        return agent.ask(input, key, request);
    }

    @PostMapping("/messages/{id}/decision")
    Object decide(@PathVariable UUID id, @Valid @RequestBody Decision input, HttpServletRequest request) {
        return agent.decide(id, input.approved(), request);
    }

    @PostMapping("/messages/{id}/stop")
    Object stop(@PathVariable UUID id) {
        return chats.stop(id);
    }

    @GetMapping("/settings")
    Object settings() {
        return settings.read();
    }

    @PutMapping("/settings")
    Object save(@Valid @RequestBody SettingsInput input) {
        return settings.save(input);
    }

    @PutMapping("/providers/{provider}")
    Object connect(@PathVariable String provider, @Valid @RequestBody Credential input) {
        return settings.connect(provider, input.apiKey());
    }

    @DeleteMapping("/providers/{provider}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void disconnect(@PathVariable String provider) {
        settings.disconnect(provider);
    }

    @GetMapping("/providers/{provider}/models")
    Object models(@PathVariable String provider) {
        return settings.models(provider);
    }

    /** Every change of the credits of the account, for who manages it. */
    @GetMapping("/usage")
    Object usage(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return chats.asPerson(context -> {
            if (!scope.accountAdmin(context)) throw ApiError.forbidden();
            if (page < 0 || size < 1 || size > 100) throw ApiError.bad("Paginação inválida.");
            long total = store.scalar("select count(*) from credit_entries where tenant=?", Long.class, context.tenant());
            return PageResponse.of(store.rows("""
                    select e.id,e.created_at,e.kind,e.credits,e.balance_after,e.provider,e.model,e.own_key,e.input_tokens,e.cached_tokens,e.output_tokens,
                        (select coalesce(u.display_name,u.full_name) from users u where u.id=e.user_id) as user_name
                    from credit_entries e where e.tenant=? order by e.id desc limit ? offset ?
                    """, context.tenant(), size, page * size), page, size, total);
        });
    }

    record Question(UUID conversationId, @NotBlank @Size(max = 8000) String text) {
    }

    record Decision(@NotNull Boolean approved) {
    }

    record SettingsInput(@NotBlank String provider, @NotBlank @Size(max = 120) String model, boolean ownKey, @Size(max = 2000) String instructions) {
    }

    record Credential(@NotBlank @Size(max = 400) String apiKey) {
        @Override
        public String toString() {
            return "Credential";
        }
    }
}

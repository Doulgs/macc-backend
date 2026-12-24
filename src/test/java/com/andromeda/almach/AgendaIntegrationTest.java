package com.andromeda.almach;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AgendaIntegrationTest extends ApiTestSupport {
    private static final Map<String, Object> EVENT = Map.of("kind", "EVENT", "title", "Visit", "date", TODAY.toString(),
            "status", "CONFIRMED", "allDay", false, "startTime", "09:00", "endTime", "10:00", "location", "Office");

    @Test
    void shouldKeepTheItemsOnTheServer() {
        var owner = register();
        String event = owner.post("/agenda-items", EVENT, "local-1").expect(201).text("id");
        owner.post("/agenda-items", Map.of("kind", "TASK", "title", "Call", "status", "TODO")).expect(201);

        assertThat(owner.post("/agenda-items", EVENT, "local-1").expect(201).text("id")).isEqualTo(event);
        assertThat(owner.get("/agenda-items").expect(200).body().size()).isEqualTo(2);

        var changed = owner.send("PUT", "/agenda-items/" + event, Map.of("kind", "EVENT", "title", "Late visit", "date", TODAY.toString(),
                "status", "BUSY", "startTime", "11:00", "endTime", "12:00"), null, owner.workspace).expect(200);
        assertThat(changed.text("title")).isEqualTo("Late visit");
        owner.send("DELETE", "/agenda-items/" + event, null, null, owner.workspace).expect(204);
        assertThat(owner.get("/agenda-items").body().size()).isEqualTo(1);
    }

    @Test
    void shouldRefuseInconsistentItems() {
        var owner = register();

        owner.post("/agenda-items", Map.of("kind", "EVENT", "title", "Visit", "status", "CONFIRMED")).expect(422);
        owner.post("/agenda-items", Map.of("kind", "TASK", "title", "Call", "status", "BUSY")).expect(422);
        owner.post("/agenda-items", Map.of("kind", "EVENT", "title", "Visit", "date", TODAY.toString(), "status", "CONFIRMED",
                "startTime", "10:00", "endTime", "09:00")).expect(422);
    }

    @Test
    void shouldHideTheItemsFromOtherAccounts() {
        var owner = register();
        var other = register();
        String event = owner.post("/agenda-items", EVENT).expect(201).text("id");

        assertThat(other.get("/agenda-items").expect(200).body().size()).isZero();
        other.send("DELETE", "/agenda-items/" + event, null, null, other.workspace).expect(404);
        other.send("GET", "/agenda-items", null, null, owner.workspace).expect(403);
    }
}

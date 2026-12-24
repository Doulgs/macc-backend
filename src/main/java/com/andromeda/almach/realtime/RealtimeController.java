package com.andromeda.almach.realtime;

import com.andromeda.almach.shared.Scope;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Short-lived access to the events of the active company. Each topic needs the permission to read the same data in the API. */
@RestController
@RequestMapping("/api/v1/realtime")
class RealtimeController {
    private static final List<Topic> TOPICS = List.of(new Topic("messages", "messages.read", "MESSAGING"), new Topic("sales", "sales.read", "SALES"));
    private final Realtime realtime;
    private final Scope scope;

    RealtimeController(Realtime realtime, Scope scope) {
        this.realtime = realtime;
        this.scope = scope;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public Map<String, Object> access() {
        var context = scope.workspace(null, null);
        if (!realtime.enabled()) return Map.of("enabled", false);
        var permissions = scope.permissions(context);
        var features = scope.features(context);
        var topics = new LinkedHashMap<String, Object>();
        for (var topic : TOPICS) {
            if (!permissions.contains(topic.permission) || !features.contains(topic.feature)) continue;
            String channel = Realtime.channel(topic.name, context.workspaceId());
            topics.put(topic.name, Map.of("channel", channel, "token", realtime.subscriptionToken(context.userId(), channel)));
        }
        return Map.of("enabled", true, "url", realtime.publicUrl(), "token", realtime.connectionToken(context.userId()), "topics", topics);
    }

    private record Topic(String name, String permission, String feature) {
    }
}

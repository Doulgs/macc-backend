package com.andromeda.almach;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Local stand-in for the Stripe operations used by billing. It keeps state, as Stripe does. */
class FakeStripe {
    final Map<String, Map<String, String>> sessions = new ConcurrentHashMap<>();
    final Map<String, Map<String, String>> subscriptions = new ConcurrentHashMap<>();
    final Map<String, Map<String, String>> prices = new ConcurrentHashMap<>();
    final AtomicInteger sequence = new AtomicInteger();
    volatile boolean refuseCard;
    private final HttpServer server;

    FakeStripe() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
        server.setExecutor(Executors.newCachedThreadPool(task -> {
            var thread = new Thread(task);
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/v1/", this::handle);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** The customer pays on the hosted page. */
    String pay(String session) {
        var checkout = sessions.get(session);
        String id = "sub_" + sequence.incrementAndGet();
        subscriptions.put(id, new ConcurrentHashMap<>(Map.of("status", "active", "customer", checkout.get("customer"),
                "price", checkout.get("line_items[0][price]"), "account", checkout.get("metadata[account_id]"),
                "brand", checkout.get("metadata[brand_id]"), "ending", "false")));
        checkout.put("status", "complete");
        checkout.put("subscription", id);
        return id;
    }

    String subscription(String id) {
        var value = subscriptions.get(id);
        return """
                {"id":"%s","object":"subscription","status":"%s","customer":"%s","cancel_at_period_end":%s,"cancel_at":null,
                 "metadata":{"account_id":"%s","brand_id":"%s"},
                 "items":{"data":[{"id":"si_%s","current_period_end":4102444800,
                   "price":{"id":"%s","metadata":{"plan_code":"%s"}}}]}}
                """.formatted(id, value.get("status"), value.get("customer"), value.get("ending"), value.get("account"),
                value.get("brand"), id, value.get("price"), prices.get(value.get("price")).get("metadata[plan_code]"));
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath().substring("/v1/".length());
        boolean post = exchange.getRequestMethod().equals("POST");
        var form = parse(post ? new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)
                : exchange.getRequestURI().getRawQuery());
        int status = 200;
        String body;
        if (path.equals("customers")) {
            body = "{\"id\":\"cus_" + sequence.incrementAndGet() + "\"}";
        } else if (path.equals("prices") && post) {
            String id = "price_" + sequence.incrementAndGet();
            prices.put(id, form);
            body = "{\"id\":\"" + id + "\"}";
        } else if (path.equals("prices")) {
            body = "{\"data\":[" + prices.entrySet().stream()
                    .filter(price -> price.getValue().get("lookup_key").equals(form.get("lookup_keys[]")))
                    .map(price -> "{\"id\":\"" + price.getKey() + "\"}").findFirst().orElse("") + "]}";
        } else if (path.equals("checkout/sessions")) {
            String id = "cs_" + sequence.incrementAndGet();
            var session = new ConcurrentHashMap<>(form);
            session.put("status", "open");
            sessions.put(id, session);
            body = session(id);
        } else if (path.startsWith("checkout/sessions/")) {
            String id = path.split("/")[2];
            if (path.endsWith("/expire")) sessions.get(id).put("status", "expired");
            body = session(id);
        } else if (path.equals("billing_portal/sessions")) {
            body = "{\"url\":\"https://billing.example.test/portal\"}";
        } else if (path.startsWith("subscriptions/") && subscriptions.containsKey(path.substring(14))) {
            String id = path.substring(14);
            if (post && refuseCard) {
                status = 402;
                body = "{\"error\":{\"type\":\"card_error\",\"code\":\"card_declined\"}}";
            } else {
                if (post) subscriptions.get(id).put("price", form.get("items[0][price]"));
                body = subscription(id);
            }
        } else {
            status = 404;
            body = "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"resource_missing\"}}";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private String session(String id) {
        var session = sessions.get(id);
        String subscription = session.get("subscription");
        return "{\"id\":\"" + id + "\",\"url\":\"https://checkout.example.test/" + id + "\",\"status\":\"" + session.get("status")
                + "\",\"subscription\":" + (subscription == null ? "null" : "\"" + subscription + "\"") + "}";
    }

    private static Map<String, String> parse(String form) {
        var values = new TreeMap<String, String>();
        if (form == null || form.isEmpty()) return values;
        for (String pair : form.split("&")) {
            String[] parts = pair.split("=", 2);
            values.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8), URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return values;
    }
}

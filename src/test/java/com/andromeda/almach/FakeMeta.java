package com.andromeda.almach;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** The part of the Graph API that messaging uses. Each token gives access to one account with one number. */
final class FakeMeta {
    final Map<String, String[]> tokens = new ConcurrentHashMap<>();
    final List<String> sent = new CopyOnWriteArrayList<>();
    final List<String> calls = new CopyOnWriteArrayList<>();
    final AtomicInteger sequence = new AtomicInteger();
    volatile int refuseWith;
    volatile boolean dropAnswer;
    volatile Runnable beforeAnswer;
    private final HttpServer server;

    FakeMeta() {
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
        server.createContext("/", this::handle);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath().replaceFirst("^/v[0-9.]+/", "/");
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        calls.add(exchange.getRequestMethod() + " " + path + (path.endsWith("/register") || path.endsWith("/smb_app_data") ? " " + body : ""));
        if (path.equals("/oauth/access_token")) {
            String code = exchange.getRequestURI().getQuery().replaceAll("^(?:.*&)?code=([^&]*).*$", "$1");
            reply(exchange, tokens.containsKey(code) ? 200 : 400, tokens.containsKey(code) ? "{\"access_token\":\"" + code + "\"}" : error(100));
            return;
        }
        String token = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")).replace("Bearer ", "");
        String[] access = tokens.get(token);
        if (access == null || !String.valueOf(exchange.getRequestURI().getQuery()).contains("appsecret_proof=") && !path.startsWith("/file/")) {
            reply(exchange, 401, error(190));
        } else if (path.equals("/" + access[0] + "/phone_numbers")) {
            reply(exchange, 200, """
                    {"data":[{"id":"%s","display_phone_number":"+55 11 4000-0000","verified_name":"Loja %s","is_on_biz_app":%s,"platform_type":"NOT_APPLICABLE"}]}
                    """.formatted(access[1], access[1], access.length > 2));
        } else if (path.equals("/" + access[0] + "/message_templates")) {
            reply(exchange, 200, """
                    {"data":[{"name":"order_ready","language":"pt_BR","category":"UTILITY","parameter_format":"NAMED","components":[
                        {"type":"BODY","text":"Olá {{name}}, seu pedido {{order}} está pronto."},{"type":"FOOTER","text":"Loja"}]},
                      {"name":"with_photo","language":"pt_BR","category":"MARKETING","components":[{"type":"HEADER","format":"IMAGE"},{"type":"BODY","text":"Oferta"}]}]}
                    """);
        } else if (path.equals("/" + access[1] + "/messages")) {
            if (refuseWith != 0) {
                reply(exchange, 400, error(refuseWith));
                return;
            }
            sent.add(body);
            if (dropAnswer) {
                exchange.close();
                return;
            }
            if (body.contains("\"read\"")) {
                reply(exchange, 200, "{\"success\":true}");
                return;
            }
            String id = "wamid.out" + sequence.incrementAndGet();
            if (beforeAnswer != null) beforeAnswer.run();
            String to = body.contains("\"to\":\"+") ? body.replaceAll("(?s).*\"to\":\"\\+([0-9]+)\".*", "$1") : null;
            reply(exchange, 200, "{\"contacts\":[{" + (to == null ? "" : "\"wa_id\":\"" + to + "\"") + "}],\"messages\":[{\"id\":\"" + id + "\"}]}");
        } else if (path.equals("/" + access[1] + "/media")) {
            reply(exchange, 200, "{\"id\":\"uploaded\"}");
        } else if (path.startsWith("/media-")) {
            reply(exchange, 200, "{\"url\":\"" + url() + "/file" + path + "\"}");
        } else if (path.startsWith("/file/")) {
            reply(exchange, 200, "file-content");
        } else {
            reply(exchange, 200, "{\"success\":true}");
        }
    }

    private static String error(int code) {
        return "{\"error\":{\"message\":\"refused\",\"code\":" + code + "}}";
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}

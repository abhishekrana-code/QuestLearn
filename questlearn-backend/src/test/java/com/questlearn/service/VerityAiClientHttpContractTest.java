package com.questlearn.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contract test over a real socket, because MockRestServiceServer cannot notice a
 * dropped {@code Set-Cookie}, a cookie that never travels, or a token under the
 * wrong header. The stub behaves like VerityAI: it sets both cookies and answers
 * 403 unless a mutating call carries both of them and a matching X-XSRF-TOKEN.
 */
class VerityAiClientHttpContractTest {

    private static final String DOCUMENT = "33333333-3333-3333-3333-333333333333";
    private static final String SESSION = "SESSION=session-abc";
    private static final String XSRF = "XSRF-TOKEN=xsrf-abc";
    private static final String TOKEN = "csrf-abc";

    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        server.createContext("/api/v1/auth/login", exchange -> {
            drain(exchange);
            exchange.getResponseHeaders().add("Set-Cookie", SESSION + "; Path=/; HttpOnly");
            respond(exchange, 200, "{\"authenticated\":true}");
        });

        server.createContext("/api/v1/auth/csrf", exchange -> {
            drain(exchange);
            exchange.getResponseHeaders().add("Set-Cookie", XSRF + "; Path=/");
            respond(exchange, 200, "{\"token\":\"" + TOKEN + "\"}");
        });

        server.createContext("/api/v1/documents", exchange -> {
            drain(exchange);
            String cookie = exchange.getRequestHeaders().getFirst("Cookie");
            boolean authenticated = TOKEN.equals(exchange.getRequestHeaders().getFirst("X-XSRF-TOKEN"))
                    && cookie != null
                    && cookie.contains(SESSION)
                    && cookie.contains(XSRF);
            if (!authenticated) {
                respond(exchange, 403, "{\"message\":\"CSRF token missing or invalid\"}");
                return;
            }
            respond(exchange, 201, "{\"id\":\"" + DOCUMENT + "\",\"status\":\"UPLOADED\"}");
        });

        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1";
    }

    @AfterEach
    void stopStub() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void uploadCarriesBothCookiesAndTheCsrfHeaderToARealServer() throws Exception {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2_000);
        factory.setReadTimeout(5_000);
        VerityAiClient client = new VerityAiClient(RestClient.builder().requestFactory(factory),
                new ObjectMapper(), true, baseUrl,
                "service@questlearn.test", "secret", 1024 * 1024);

        VerityAiClient.UploadedDocument uploaded = client.upload(
                "notes.pdf", "%PDF-1.4\ncontent".getBytes(StandardCharsets.UTF_8));

        // 201 is only reachable when SESSION, XSRF-TOKEN and the header all arrived.
        assertThat(uploaded.id()).isEqualTo(UUID.fromString(DOCUMENT));

        // And the guard is real, so that success is not a stub that accepts anything.
        HttpResponse<String> refused = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/documents"))
                        .header("Cookie", SESSION + "; " + XSRF)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(refused.statusCode()).isEqualTo(403);
    }

    private static void drain(HttpExchange exchange) throws IOException {
        exchange.getRequestBody().readAllBytes();
    }

    private static void respond(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (var out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}

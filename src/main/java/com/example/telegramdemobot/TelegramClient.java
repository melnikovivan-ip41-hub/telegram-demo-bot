package com.example.telegramdemobot;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class TelegramClient {

    private static final int POLL_TIMEOUT_SECONDS = 25;

    private final URI botUri;
    private final HttpClient httpClient;
    private final JsonMapper jsonMapper = new JsonMapper();

    TelegramClient(String token) {
        this(token, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
    }

    TelegramClient(String token, HttpClient httpClient) {
        if (token.isBlank()) {
            throw new IllegalStateException("Задайте переменную окружения TELEGRAM_BOT_TOKEN перед запуском приложения.");
        }
        if (!token.matches("[0-9]+:[A-Za-z0-9_-]+")) {
            throw new IllegalStateException("Проверьте формат токена в переменной окружения TELEGRAM_BOT_TOKEN.");
        }
        botUri = URI.create("https://api.telegram.org/bot" + token + "/");
        this.httpClient = httpClient;
    }

    JsonNode getUpdates(long offset) throws IOException, InterruptedException {
        JsonNode updates = request("getUpdates", Map.of(
                "offset", offset,
                "timeout", POLL_TIMEOUT_SECONDS,
                "allowed_updates", List.of("message")), Duration.ofSeconds(POLL_TIMEOUT_SECONDS + 10));
        if (!updates.isArray()) {
            throw new IOException("Telegram returned an invalid update list");
        }
        return updates;
    }

    void sendMessage(long chatId, String text) throws IOException, InterruptedException {
        request("sendMessage", Map.of("chat_id", chatId, "text", text), Duration.ofSeconds(10));
    }

    void sendMessage(long chatId, String text, Map<String, ?> replyMarkup)
            throws IOException, InterruptedException {
        request("sendMessage", Map.of("chat_id", chatId, "text", text, "reply_markup", replyMarkup),
                Duration.ofSeconds(10));
    }

    private JsonNode request(String method, Map<String, ?> body, Duration timeout)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(botUri.resolve(method))
                .header("Content-Type", "application/json")
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> response = httpClient.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        int status = response.statusCode();
        if (status != 200 && status != 429) {
            throw new ApiException(method, status, 0);
        }

        JsonNode envelope;
        try {
            envelope = jsonMapper.readTree(response.body());
        } catch (JacksonException exception) {
            throw new IOException("Telegram returned invalid JSON");
        }
        if (status != 200 || !envelope.path("ok").asBoolean(false)) {
            int errorCode = envelope.path("error_code").asInt(status);
            int retryAfter = envelope.path("parameters").path("retry_after").asInt(0);
            throw new ApiException(method, errorCode, retryAfter);
        }
        return envelope.path("result");
    }

    static final class ApiException extends IOException {

        private final int status;
        private final int retryAfterSeconds;

        ApiException(String method, int status, int retryAfterSeconds) {
            super("Telegram отклонил запрос " + method + " (код " + status + ").");
            this.status = status;
            this.retryAfterSeconds = retryAfterSeconds;
        }

        boolean isInvalidRecipient() {
            return status == 400 || status == 403;
        }

        int retryAfterSeconds() {
            return retryAfterSeconds;
        }
    }
}

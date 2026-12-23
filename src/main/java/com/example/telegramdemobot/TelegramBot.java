package com.example.telegramdemobot;

import java.io.IOException;
import java.time.Duration;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
final class TelegramBot {

    private static final Logger LOG = LoggerFactory.getLogger(TelegramBot.class);
    private final TelegramClient client;
    private final ApplicationDialog dialog;
    private final Thread pollingThread;

    @Autowired
    TelegramBot(Environment environment) {
        this(new TelegramClient(environment.getProperty("TELEGRAM_BOT_TOKEN", "").strip()),
                readOwnerChatId(environment));
    }

    TelegramBot(TelegramClient client, long ownerChatId) {
        this.client = client;
        dialog = new ApplicationDialog(client, ownerChatId);
        pollingThread = new Thread(this::poll, "telegram-polling");
    }

    private static long readOwnerChatId(Environment environment) {
        String value = environment.getProperty("TELEGRAM_OWNER_CHAT_ID", "").strip();
        if (value.isEmpty()) {
            throw new IllegalStateException("Задайте переменную окружения TELEGRAM_OWNER_CHAT_ID перед запуском приложения.");
        }
        try {
            long chatId = Long.parseLong(value);
            if (chatId > 0) {
                return chatId;
            }
        } catch (NumberFormatException exception) {
            // The configured value is unnecessary in the error message.
        }
        throw new IllegalStateException("TELEGRAM_OWNER_CHAT_ID должен быть положительным числовым ID личного чата владельца.");
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        pollingThread.start();
    }

    @PreDestroy
    void stop() {
        pollingThread.interrupt();
    }

    private void poll() {
        long offset = 0;
        try {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    for (JsonNode update : client.getUpdates(offset)) {
                        if (Thread.currentThread().isInterrupted()) {
                            return;
                        }
                        JsonNode updateId = update.path("update_id");
                        if (!updateId.isIntegralNumber()) {
                            throw new IOException("Telegram returned an update without an ID");
                        }
                        handle(updateId.asLong(), update.path("message"));
                        offset = updateId.asLong() + 1;
                    }
                } catch (TelegramClient.ApiException exception) {
                    LOG.warn("{} Повторим запрос после паузы.", exception.getMessage());
                    Thread.sleep(Duration.ofSeconds(Math.max(5, exception.retryAfterSeconds())));
                } catch (IOException exception) {
                    // HTTP errors can contain the request URL, which includes the token.
                    LOG.warn("Ошибка обмена с Telegram. Повторим запрос через 5 секунд.");
                    Thread.sleep(Duration.ofSeconds(5));
                }
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private void handle(long updateId, JsonNode message) throws IOException, InterruptedException {
        try {
            dialog.handle(updateId, message);
        } catch (TelegramClient.ApiException exception) {
            if (!exception.isInvalidRecipient()) {
                throw exception;
            }
            LOG.warn("{} Ответ пропущен.", exception.getMessage());
        }
    }
}

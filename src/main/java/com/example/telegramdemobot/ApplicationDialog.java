package com.example.telegramdemobot;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

final class ApplicationDialog {

    private static final Logger LOG = LoggerFactory.getLogger(ApplicationDialog.class);
    private static final String GREETING = "Привіт! Я бот для прийому заявок.";
    private static final String APPLY_BUTTON = "Залишити заявку";
    private static final String RETRY_BUTTON = "Повторити";
    private static final Map<String, ?> APPLY_KEYBOARD = keyboard(APPLY_BUTTON);
    private static final Map<String, ?> RETRY_KEYBOARD = keyboard(RETRY_BUTTON);
    private static final Map<String, ?> REMOVE_KEYBOARD = Map.of("remove_keyboard", true);

    private final TelegramClient client;
    private final long ownerChatId;
    private final Map<Long, Draft> drafts = new HashMap<>();
    private final Map<Long, Delivery> deliveries = new HashMap<>();

    ApplicationDialog(TelegramClient client, long ownerChatId) {
        this.client = client;
        this.ownerChatId = ownerChatId;
    }

    private static Map<String, ?> keyboard(String label) {
        return Map.of("keyboard", List.of(List.of(Map.of("text", label))), "resize_keyboard", true);
    }

    void handle(long updateId, JsonNode message) throws IOException, InterruptedException {
        JsonNode chat = message.path("chat");
        JsonNode chatIdNode = chat.path("id");
        if (!chatIdNode.isIntegralNumber()) {
            return;
        }
        long chatId = chatIdNode.asLong();
        JsonNode textNode = message.path("text");
        String text = textNode.isString() ? textNode.asString().strip() : "";
        boolean start = text.equals("/start") || text.startsWith("/start ");
        if (!chat.path("type").asString("").equals("private")) {
            if (start) {
                client.sendMessage(chatId, GREETING);
            }
            return;
        }

        JsonNode userIdNode = message.path("from").path("id");
        if (!userIdNode.isIntegralNumber()) {
            return;
        }
        long userId = userIdNode.asLong();
        Draft draft = drafts.get(userId);
        Delivery delivery = deliveries.get(userId);
        if (delivery != null && (delivery.sent() || delivery.updateId() == updateId)) {
            reportDelivery(chatId, userId, delivery);
        } else if (start) {
            client.sendMessage(chatId, GREETING, delivery == null ? APPLY_KEYBOARD : RETRY_KEYBOARD);
        } else if (text.equals("/cancel")) {
            String reply = draft == null && delivery == null
                    ? "У вас немає активної заявки." : "Заявку скасовано.";
            client.sendMessage(chatId, reply, APPLY_KEYBOARD);
            drafts.remove(userId);
            deliveries.remove(userId);
        } else if (delivery != null) {
            if (text.equals(RETRY_BUTTON)) {
                deliver(chatId, userId, updateId, delivery.details());
            } else {
                reportDelivery(chatId, userId, delivery);
            }
        } else if (text.equals(APPLY_BUTTON)) {
            Draft current = draft == null ? new Draft(null, null) : draft;
            client.sendMessage(chatId, current.step().prompt, REMOVE_KEYBOARD);
            drafts.put(userId, current);
        } else if (draft != null) {
            acceptAnswer(chatId, userId, updateId, draft, text);
        }
    }

    private void acceptAnswer(long chatId, long userId, long updateId, Draft draft, String text)
            throws IOException, InterruptedException {
        Step step = draft.step();
        if (text.isBlank()) {
            client.sendMessage(chatId, "Будь ласка, надішліть відповідь текстом.\n" + step.prompt);
            return;
        }
        if (text.codePointCount(0, text.length()) > step.maxLength) {
            client.sendMessage(chatId, "Будь ласка, введіть не більше " + step.maxLength
                    + " символів.\n" + step.prompt);
            return;
        }

        // Advance only after Telegram accepts the reply so a retried update uses the same step.
        switch (step) {
            case NAME -> {
                client.sendMessage(chatId, Step.CONTACT.prompt);
                drafts.put(userId, new Draft(text, null));
            }
            case CONTACT -> {
                client.sendMessage(chatId, Step.DESCRIPTION.prompt);
                drafts.put(userId, new Draft(draft.name(), text));
            }
            case DESCRIPTION -> {
                String details = "Ім’я: " + draft.name() + "\nКонтакт: " + draft.contact()
                        + "\nОпис запиту: " + text;
                client.sendMessage(chatId, "Ваша заявка\n" + details, REMOVE_KEYBOARD);
                drafts.remove(userId);
                deliver(chatId, userId, updateId, details);
            }
        }
    }

    private void deliver(long chatId, long userId, long updateId, String details)
            throws IOException, InterruptedException {
        boolean sent = false;
        try {
            client.sendMessage(ownerChatId, "Нова заявка\n" + details);
            sent = true;
        } catch (TelegramClient.ApiException exception) {
            LOG.warn("{} Не удалось отправить заявку владельцу.", exception.getMessage());
        } catch (IOException exception) {
            // An HTTP exception can include the bot token in the request URL.
            LOG.warn("Ошибка обмена с Telegram при отправке заявки владельцу.");
        }

        // Remember the outcome before replying so a replay only retries the reply to the client.
        Delivery delivery = new Delivery(details, updateId, sent);
        deliveries.put(userId, delivery);
        reportDelivery(chatId, userId, delivery);
    }

    private void reportDelivery(long chatId, long userId, Delivery delivery)
            throws IOException, InterruptedException {
        if (delivery.sent()) {
            client.sendMessage(chatId, "Заявку надіслано", APPLY_KEYBOARD);
            deliveries.remove(userId);
        } else {
            client.sendMessage(chatId, "Не вдалося надіслати заявку. Натисніть «Повторити».", RETRY_KEYBOARD);
        }
    }

    private record Delivery(String details, long updateId, boolean sent) {}

    private record Draft(String name, String contact) {

        Step step() {
            if (name == null) {
                return Step.NAME;
            }
            return contact == null ? Step.CONTACT : Step.DESCRIPTION;
        }
    }

    private enum Step {
        NAME("Як вас звати?", 100),
        CONTACT("Як з вами зв’язатися? Вкажіть номер телефону або @username.", 200),
        DESCRIPTION("Коротко опишіть ваш запит.", 1000);

        private final String prompt;
        private final int maxLength;

        Step(String prompt, int maxLength) {
            this.prompt = prompt;
            this.maxLength = maxLength;
        }
    }
}

package com.andromeda.almach.messaging;

import jakarta.validation.constraints.*;

import java.util.List;
import java.util.UUID;

final class MessagingRequests {
    private static final String META_ID = "[0-9]{5,32}";

    private MessagingRequests() {
    }

    /** Result of the Meta window. The number is absent when it stays in the WhatsApp Business app. */
    record Signup(@NotBlank @Size(max = 2048) String code, @NotNull @Pattern(regexp = META_ID) String accountId,
                  @Pattern(regexp = META_ID) String phoneNumberId) {
    }

    record TokenConnection(@NotBlank @Size(min = 20, max = 1024) String accessToken,
                           @NotNull @Pattern(regexp = META_ID, message = "Informe só os números do ID da conta.") String accountId,
                           @NotNull @Pattern(regexp = META_ID, message = "Informe só os números do ID do telefone.") String phoneNumberId) {
    }

    record NewConversation(@NotNull UUID channelId, UUID customerId, @Size(max = 32) String phone, @Size(max = 160) String name) {
    }

    record Text(@NotBlank @Size(max = 4096) String text, UUID replyTo) {
    }

    record TemplateMessage(@NotBlank @Size(max = 512) String name, @NotBlank @Size(max = 16) String language,
                           @NotNull @Size(max = 40) List<@Size(max = 600) String> values) {
    }

    record Attachment(@NotBlank @Size(max = 200) String name, @NotBlank @Size(max = 7_200_000) String data, @Size(max = 1024) String caption) {
    }

    record Status(@NotNull @Pattern(regexp = "OPEN|CLOSED") String status) {
    }

    record Assignee(UUID userId) {
    }

    record Customer(UUID customerId) {
    }
}

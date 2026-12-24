package com.andromeda.almach.messaging;

import com.andromeda.almach.shared.ApiError;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** File sent by the team. The type comes from the content, never only from the name that the browser informs. */
record MediaFile(String name, String type, String kind, byte[] content) {
    static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final Map<String, String> OFFICE = Map.of(
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation");
    /** Types that a browser shows without running anything. Every other file is downloaded. */
    private static final Set<String> INLINE = Set.of("image/jpeg", "image/png", "image/webp", "audio/ogg", "audio/mpeg", "audio/mp4", "audio/aac",
            "audio/amr", "video/mp4", "video/3gpp");

    static MediaFile decode(String name, String data) {
        byte[] content;
        try {
            content = Base64.getDecoder().decode(data.strip());
        } catch (IllegalArgumentException invalid) {
            throw ApiError.bad("Arquivo inválido.");
        }
        if (content.length == 0 || content.length > MAX_BYTES) throw ApiError.invalid("O arquivo deve ter até 5 MB.");
        String clean = name.replaceAll("[\\\\/\\p{Cntrl}]", "_").strip();
        String extension = clean.contains(".") ? clean.substring(clean.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        if (starts(content, 0, 0xFF, 0xD8, 0xFF)) return new MediaFile(clean, "image/jpeg", "IMAGE", content);
        if (starts(content, 0, 0x89, 'P', 'N', 'G')) return new MediaFile(clean, "image/png", "IMAGE", content);
        if (starts(content, 0, '%', 'P', 'D', 'F')) return new MediaFile(clean, "application/pdf", "DOCUMENT", content);
        if (starts(content, 0, 'P', 'K', 3, 4) && OFFICE.containsKey(extension)) return new MediaFile(clean, OFFICE.get(extension), "DOCUMENT", content);
        if (Set.of("txt", "csv").contains(extension) && !new String(content, StandardCharsets.UTF_8).contains("\u0000"))
            return new MediaFile(clean, "text/plain", "DOCUMENT", content);
        throw ApiError.invalid("Envie JPG, PNG, PDF, Word, Excel, PowerPoint ou texto.");
    }

    static String base(String type) {
        return type == null ? "application/octet-stream" : type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
    }

    static boolean inline(String type) {
        return INLINE.contains(base(type));
    }

    private static boolean starts(byte[] content, int offset, int... signature) {
        if (content.length < offset + signature.length) return false;
        for (int index = 0; index < signature.length; index++) if ((content[offset + index] & 0xFF) != signature[index]) return false;
        return true;
    }
}

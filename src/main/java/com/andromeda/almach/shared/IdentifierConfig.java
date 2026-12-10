package com.andromeda.almach.shared;

import java.util.UUID;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.format.FormatterRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.deser.std.StdDeserializer;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.StdSerializer;

@Configuration
class IdentifierConfig implements WebMvcConfigurer {
    @Override
    public void addFormatters(FormatterRegistry registry) {
        registry.addConverter(String.class, UUID.class, Identifiers::parse);
    }

    @Bean
    SimpleModule compactIdentifiers() {
        return new SimpleModule()
                .addSerializer(UUID.class, new StdSerializer<UUID>(UUID.class) {
                    @Override
                    public void serialize(UUID id, JsonGenerator generator, SerializationContext context) {
                        generator.writeString(Identifiers.format(id));
                    }
                })
                .addDeserializer(UUID.class, new StdDeserializer<UUID>(UUID.class) {
                    @Override
                    public UUID deserialize(JsonParser parser, DeserializationContext context) {
                        String value = parser.getValueAsString();
                        try {
                            return Identifiers.parse(value);
                        } catch (IllegalArgumentException error) {
                            return (UUID) context.handleWeirdStringValue(UUID.class, value, error.getMessage());
                        }
                    }
                });
    }
}

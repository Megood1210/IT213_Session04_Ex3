package com.bai3.incident;

import java.util.Map;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IncidentETLService {
    private static final Logger log = LoggerFactory.getLogger(IncidentETLService.class);
    private static final Pattern MARKDOWN_CODE_BLOCK_PATTERN = Pattern.compile("(?is)^\\s*```(?:" +
            "json)?\\s*(.*?)\\s*```\\s*$");
    private static final Pattern JSON_OBJECT_PATTERN = Pattern.compile("(?s)\\{.*}");
    private static final Pattern LICENSE_PLATE_PATTERN = Pattern.compile("^(?:\\d{2}[A-Z]-?\\d{4,5}|" +
            "\\d{2}[A-Z]{1,2}-?\\d{3}\\.\\d{2})$");

    private final ChatModel chatModel;
    private final IncidentRepository repository;
    private final BeanOutputConverter<IncidentExtraction> converter;

    public IncidentETLService(Map<String, ChatModel> chatModels, IncidentRepository repository) {
        this.chatModel = resolveChatModel(chatModels);
        this.repository = repository;
        this.converter = new BeanOutputConverter<>(IncidentExtraction.class);
    }

    private ChatModel resolveChatModel(Map<String, ChatModel> chatModels) {
        if (chatModels == null || chatModels.isEmpty()) {
            throw new IllegalStateException("No ChatModel bean is available for incident ETL processing.");
        }

        if (chatModels.containsKey("openAiChatModel")) {
            return chatModels.get("openAiChatModel");
        }

        if (chatModels.containsKey("ollamaChatModel")) {
            return chatModels.get("ollamaChatModel");
        }

        return chatModels.values().iterator().next();
    }

    @Transactional(rollbackFor = Exception.class)
    public IncidentReport processReport(String rawMessage) {
        log.info("Received incident message for ETL processing: {}", rawMessage);

        try {
            String formatInstructions = converter.getFormat();
            String promptText = "Phân tích tin nhắn sự cố sau: " + rawMessage + "\n" + formatInstructions;
            Prompt prompt = new Prompt(promptText);

            var chatResponse = chatModel.call(prompt);
            if (chatResponse == null || chatResponse.getResult() == null || chatResponse.getResult().getOutput() == null) {
                throw new IncidentValidationException("AI returned an empty chat response.");
            }

            String response = chatResponse.getResult().getOutput().getText();
            String cleanedResponse = cleanAiResponse(response);
            log.debug("Cleaned AI response: {}", cleanedResponse);

            IncidentExtraction dto = converter.convert(cleanedResponse);
            log.info("AI response parsed successfully into IncidentExtraction for orderCode={}", dto.orderCode());

            ValidatedIncidentData validated = validate(dto);
            IncidentReport entity = mapToEntity(validated);

            IncidentReport saved = repository.save(entity);
            log.info(
                    "Incident report saved successfully: id={}, orderCode={}, licensePlate={}, urgency={}",
                    saved.getId(),
                    saved.getOrderCode(),
                    saved.getLicensePlate(),
                    saved.getUrgency()
            );
            return saved;
        } catch (RuntimeException ex) {
            log.error("Incident ETL failed. rawMessage='{}'", rawMessage, ex);
            throw ex;
        }
    }

    private String cleanAiResponse(String response) {
        if (response == null || response.isBlank()) {
            throw new IncidentValidationException("AI response is empty; cannot parse incident payload.");
        }

        String trimmed = response.strip();
        Matcher markdownMatcher = MARKDOWN_CODE_BLOCK_PATTERN.matcher(trimmed);
        if (markdownMatcher.matches()) {
            return markdownMatcher.group(1).strip();
        }

        Matcher jsonMatcher = JSON_OBJECT_PATTERN.matcher(trimmed);
        if (jsonMatcher.find()) {
            return jsonMatcher.group().trim();
        }

        return trimmed;
    }

    private ValidatedIncidentData validate(IncidentExtraction dto) {
        if (dto == null) {
            throw new IncidentValidationException("AI parsing returned null DTO.");
        }

        String orderCode = requireText(dto.orderCode(), "orderCode");
        String licensePlate = requireText(dto.licensePlate(), "licensePlate").toUpperCase(Locale.ROOT);
        String incidentType = requireText(dto.incidentType(), "incidentType");
        IncidentUrgency urgency;
        try {
            urgency = IncidentUrgency.from(dto.urgency());
        } catch (IllegalArgumentException ex) {
            throw new IncidentValidationException(ex.getMessage(), ex);
        }

        if (!LICENSE_PLATE_PATTERN.matcher(licensePlate).matches()) {
            throw new IncidentValidationException(
                    "Invalid licensePlate '%s'. Expected a valid Vietnamese plate format.".formatted(licensePlate)
            );
        }

        return new ValidatedIncidentData(orderCode, licensePlate, incidentType, urgency);
    }

    private String requireText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IncidentValidationException(fieldName + " is required and must not be blank.");
        }
        return value.trim();
    }

    private IncidentReport mapToEntity(ValidatedIncidentData data) {
        IncidentReport entity = new IncidentReport();
        entity.setOrderCode(data.orderCode());
        entity.setLicensePlate(data.licensePlate());
        entity.setIncidentType(data.incidentType());
        entity.setUrgency(data.urgency());
        return entity;
    }

    private record ValidatedIncidentData(
            String orderCode,
            String licensePlate,
            String incidentType,
            IncidentUrgency urgency
    ) {
    }
}


package com.tomatolive.support.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.support.domain.DelayCategory;
import jakarta.validation.constraints.NotBlank;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class SupportDtos {

    private SupportDtos() {}

    public record SupportAskRequest(
            @JsonProperty("order_id") UUID orderId,
            @NotBlank(message = "question is required") String question
    ) {}

    public record DelayClassificationResult(
            DelayCategory category,
            double confidence,
            String summary,
            Map<String, Object> evidence
    ) {}

    public record SupportAskResponse(
            @JsonProperty("order_id") UUID orderId,
            String answer,
            String source,
            @JsonProperty("llm_used") boolean llmUsed,
            @JsonProperty("model_used") String modelUsed,
            @JsonProperty("tools_called") List<String> toolsCalled,
            @JsonProperty("order_status") String orderStatus,
            @JsonProperty("eta_minutes") Integer etaMinutes,
            @JsonProperty("delay_classification") DelayClassificationResult delayClassification,
            Map<String, Object> data
    ) {}
}

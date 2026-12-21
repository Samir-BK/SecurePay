package com.securepay.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.JsonNode;

/** Actor identity is intentionally absent: it comes exclusively from authentication. */
public record FraudReviewDecisionRequest(@NotBlank @Size(max = 2000) String justification) {
    public FraudReviewDecisionRequest {
        if (justification != null) justification = justification.strip();
    }

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public static FraudReviewDecisionRequest fromJson(@JsonProperty("justification") JsonNode value) {
        if (value == null || value.isNull()) return new FraudReviewDecisionRequest(null);
        if (!value.isString()) throw new IllegalArgumentException("Justification must be text");
        return new FraudReviewDecisionRequest(value.asText());
    }
}

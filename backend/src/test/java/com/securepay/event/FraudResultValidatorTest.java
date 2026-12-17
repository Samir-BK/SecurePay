package com.securepay.event;

import static org.junit.jupiter.api.Assertions.*;
import static org.assertj.core.api.Assertions.assertThat;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;

class FraudResultValidatorTest {
    private final JsonMapper json=JsonMapper.builder().build();
    private final UUID payment=UUID.randomUUID(),assessment=UUID.randomUUID();
    private final FraudResultValidator validator=new FraudResultValidator(Set.of("TEST_ONLY_SIGNAL"));
    private ObjectNode valid() {
        var root=json.createObjectNode();root.put("eventId",UUID.randomUUID().toString()).put("eventType","FraudAssessmentCompleted.v1")
                .put("schemaVersion",1).put("producer","securepay-fraud").put("occurredAt","2026-12-17T00:00:00Z")
                .put("paymentId",payment.toString()).put("correlationId",payment.toString()).put("causationId",UUID.randomUUID().toString())
                .put("aggregateType","FRAUD_ASSESSMENT").put("aggregateId",assessment.toString()).put("aggregateVersion",1).put("sequence",1);
        root.putObject("payload").put("assessmentId",assessment.toString()).put("assessmentGeneration",1)
                .put("requestFingerprint","ab".repeat(32)).put("acceptedPaymentVersion",0).put("policyVersion","test-policy")
                .put("modelVersion","test-model").put("modelDigest","cd".repeat(32)).put("outcome","LOW_RISK")
                .put("riskScore","0.100000").putNull("errorCode").putArray("reasonCodes");
        return root;
    }
    @Test void boundedAllowlistedReasonCodesAndExactScoresAreAccepted() {
        var root=valid();((ObjectNode)root.get("payload")).putArray("reasonCodes").add("TEST_ONLY_SIGNAL");
        assertThat(validator.validate(FraudResultValidator.TOPIC,payment.toString(),json.writeValueAsBytes(root)).riskScore()).isEqualByComparingTo("0.100000");
    }
    @ParameterizedTest @ValueSource(strings={"DUPLICATE_KEY","TRAILING_JSON","UNKNOWN_FIELD","UNKNOWN_REASON","NUMERIC_SCORE","TOO_PRECISE",
            "OUT_OF_RANGE","NULL_SUCCESS_MODEL","BAD_HASH","BAD_SCHEMA","BAD_PRODUCER","BAD_UUID","NULL_BODY","OVERSIZE","UTF8","REASON_LIMIT"})
    void rejectsMalformedUnsafeOrUnversionedRecordsWithoutExposingTheirBody(String scenario) {
        var root=valid();var payload=(ObjectNode)root.get("payload");
        switch(scenario) {
            case "UNKNOWN_FIELD" -> payload.put("jwt","test-only-private-sentinel");
            case "UNKNOWN_REASON" -> payload.putArray("reasonCodes").add("test-only-private-sentinel");
            case "NUMERIC_SCORE" -> payload.put("riskScore",0.1);
            case "TOO_PRECISE" -> payload.put("riskScore","0.1000001");
            case "OUT_OF_RANGE" -> payload.put("riskScore","1.000001");
            case "NULL_SUCCESS_MODEL" -> { payload.putNull("modelVersion");payload.putNull("modelDigest"); }
            case "BAD_HASH" -> payload.put("requestFingerprint","AB".repeat(32));
            case "BAD_SCHEMA" -> root.put("schemaVersion",2);
            case "BAD_PRODUCER" -> root.put("producer","a-header-is-not-authentication");
            case "BAD_UUID" -> root.put("eventId","1-1-1-1-1");
            case "REASON_LIMIT" -> { var reasons=payload.putArray("reasonCodes");for (int i=0;i<11;i++) reasons.add("TEST_ONLY_SIGNAL"); }
        }
        byte[] bytes=json.writeValueAsBytes(root);
        if (scenario.equals("DUPLICATE_KEY")) bytes=("{\"schemaVersion\":1,"+json.writeValueAsString(root).substring(1)).getBytes(StandardCharsets.UTF_8);
        if (scenario.equals("TRAILING_JSON")) bytes=(json.writeValueAsString(root)+" {}").getBytes(StandardCharsets.UTF_8);
        if (scenario.equals("NULL_BODY")) bytes=null;
        if (scenario.equals("OVERSIZE")) bytes=new byte[65537];
        if (scenario.equals("UTF8")) bytes=new byte[]{(byte)0xc3,(byte)0x28};
        final byte[] body=bytes;
        var error=assertThrows(InvalidFraudEventException.class,() -> validator.validate(FraudResultValidator.TOPIC,payment.toString(),body));
        assertThat(error.getMessage()).doesNotContain("test-only-private-sentinel");assertThat(error.getCause()).isNull();
    }
}

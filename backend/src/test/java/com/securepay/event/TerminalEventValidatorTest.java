package com.securepay.event;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class TerminalEventValidatorTest {
    private final UUID event=UUID.randomUUID(),payment=UUID.randomUUID();
    private final TerminalEventValidator validator=new TerminalEventValidator();
    private final JsonMapper json=JsonMapper.builder().build();

    private String valid() {
        var root=json.createObjectNode();
        root.put("eventId",event.toString()).put("paymentId",payment.toString())
                .put("eventType","PaymentCompleted.v1").put("schemaVersion",1).put("producer","securepay-backend")
                .put("occurredAt","2026-12-17T00:00:00Z").put("correlationId",payment.toString())
                .putNull("causationId").put("aggregateType","PAYMENT").put("aggregateId",payment.toString())
                .put("aggregateVersion",1).put("sequence",1);
        root.set("payload",json.valueToTree(Map.of("paymentId",payment.toString(),"type","SIMULATED_FUNDING",
                "status","COMPLETED","destinationAccountId",UUID.randomUUID().toString(),"amount","99999999999999999.99","currency","EUR")));
        return json.writeValueAsString(root);
    }
    private ClaimedOutboxEvent claim(byte[] bytes,String topic) throws Exception {
        return new ClaimedOutboxEvent(event,payment,UUID.randomUUID(),topic,bytes,
                MessageDigest.getInstance("SHA-256").digest(bytes),1,false,Instant.now());
    }
    @Test
    void acceptsExactMaximumMoneyAsString() throws Exception {
        assertDoesNotThrow(() -> validator.validate(claim(valid().getBytes(StandardCharsets.UTF_8),"securepay.payment-events.v1")));
    }
    @ParameterizedTest
    @ValueSource(strings={"REQUEST_TYPE","REQUEST_TOPIC","EXTRA_SECRET","NUMERIC_AMOUNT","FRACTIONAL_CENT",
            "OVERFLOW","ZERO","WRONG_PAYMENT","WRONG_STATUS","UNKNOWN_SCHEMA","DUPLICATE_KEY","INVALID_UTF8","OVERSIZE"})
    void rejectsUnsafeOrUnimplementedWireContracts(String scenario) throws Exception {
        String body=valid(),topic="securepay.payment-events.v1";
        body=switch(scenario) {
            case "REQUEST_TYPE" -> body.replace("PaymentCompleted.v1","PaymentRequested.v1");
            case "EXTRA_SECRET" -> body.replaceFirst("\\{","{\"jwt\":\"test-only-sentinel\",");
            case "NUMERIC_AMOUNT" -> body.replace("\"99999999999999999.99\"","99999999999999999.99");
            case "FRACTIONAL_CENT" -> body.replace("99999999999999999.99","0.001");
            case "OVERFLOW" -> body.replace("99999999999999999.99","100000000000000000.00");
            case "ZERO" -> body.replace("99999999999999999.99","0.00");
            case "WRONG_PAYMENT" -> body.replace(payment.toString(),UUID.randomUUID().toString());
            case "WRONG_STATUS" -> body.replace("COMPLETED","PENDING");
            case "UNKNOWN_SCHEMA" -> body.replace("\"schemaVersion\":1","\"schemaVersion\":2");
            case "DUPLICATE_KEY" -> body.replaceFirst("\\{","{\"schemaVersion\":1,");
            default -> body;
        };
        if (scenario.equals("REQUEST_TOPIC")) topic="securepay.payment-requests.v1";
        byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
        if (scenario.equals("INVALID_UTF8")) bytes=new byte[]{(byte)0xc3,(byte)0x28};
        if (scenario.equals("OVERSIZE")) bytes=new byte[65537];
        var claim=claim(bytes,topic);
        assertThrows(InvalidOutboxEventException.class,() -> validator.validate(claim));
    }
}

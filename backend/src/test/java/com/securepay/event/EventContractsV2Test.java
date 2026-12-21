package com.securepay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class EventContractsV2Test {
    private final JsonMapper json=JsonMapper.builder().build();
    private ObjectNode fixture(String name) throws Exception {
        try (var stream=getClass().getResourceAsStream("/contracts/"+name+"-v2.json")) {
            return (ObjectNode)json.readTree(stream.readAllBytes());
        }
    }
    private void request(ObjectNode root) throws Exception {
        byte[] bytes=json.writeValueAsBytes(root);
        new TerminalEventValidator().validate(new ClaimedOutboxEvent(UUID.fromString(root.get("eventId").asString()),
            UUID.fromString(root.get("paymentId").asString()),UUID.randomUUID(),"securepay.payment-requests.v1",
            bytes,MessageDigest.getInstance("SHA-256").digest(bytes),1,false,Instant.now()));
    }
    private FraudResultEvent result(ObjectNode root) {
        return new FraudResultValidator(Set.of()).validate(FraudResultValidator.TOPIC,
            root.get("paymentId").asString(),json.writeValueAsBytes(root));
    }
    @Test void sharedPythonFixturesValidateWithoutLosingMoneyOrCorrelation() throws Exception {
        var req=fixture("payment-requested");request(req);
        var assessed=result(fixture("fraud-assessed"));
        assertThat(assessed.schemaVersion()).isEqualTo(2);
        assertThat(assessed.threshold()).isEqualByComparingTo("0.25");
        assertThat(assessed.requestEventId().toString()).isEqualTo(req.get("eventId").asString());
    }
    @ParameterizedTest @ValueSource(strings={"MISSING_SENDER","MISSING_RECIPIENT","NUMERIC","NEGATIVE","FRACTIONAL_CENT","OVERFLOW","UNKNOWN_VERSION","WRONG_TYPE"})
    void invalidSnapshotContractsCannotBePublished(String scenario) throws Exception {
        var req=fixture("payment-requested");var payload=(ObjectNode)req.get("payload");
        switch(scenario) {
            case "MISSING_SENDER" -> payload.remove("senderBalance");
            case "MISSING_RECIPIENT" -> payload.remove("recipientBalance");
            case "NUMERIC" -> payload.put("senderBalance",100.0);
            case "NEGATIVE" -> payload.put("senderBalance","-1.00");
            case "FRACTIONAL_CENT" -> payload.put("senderBalance","100.001");
            case "OVERFLOW" -> payload.put("senderBalance","100000000000000000.00");
            case "UNKNOWN_VERSION" -> req.put("schemaVersion",3);
            case "WRONG_TYPE" -> req.put("eventType","PaymentRequested.v1");
        }
        assertThrows(InvalidOutboxEventException.class,() -> request(req));
    }
    @Test void legacyRequestsRetainTheirOwnTransportContractWithoutInventingSnapshots() throws Exception {
        var req=fixture("payment-requested");req.put("eventType","PaymentRequested.v1").put("schemaVersion",1);
        var payload=(ObjectNode)req.get("payload");payload.remove("senderBalance");payload.remove("recipientBalance");payload.remove("threshold");
        request(req);
    }
    @ParameterizedTest @ValueSource(strings={"0.250000","0.900000"})
    void thresholdEqualityCannotClaimLowRisk(String score) throws Exception {
        var root=fixture("fraud-assessed");((ObjectNode)root.get("payload")).put("riskScore",score);
        assertThrows(InvalidFraudEventException.class,() -> result(root));
        ((ObjectNode)root.get("payload")).put("outcome","REVIEW_REQUIRED");
        assertThat(result(root).outcome().name()).isEqualTo("REVIEW_REQUIRED");
    }
    @Test void trailingJsonCannotBePublishedAsARequest() throws Exception {
        var root=fixture("payment-requested");
        byte[] bytes=(json.writeValueAsString(root)+" {}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var event=new ClaimedOutboxEvent(UUID.fromString(root.get("eventId").asString()),
            UUID.fromString(root.get("paymentId").asString()),UUID.randomUUID(),"securepay.payment-requests.v1",
            bytes,MessageDigest.getInstance("SHA-256").digest(bytes),1,false,Instant.now());
        assertThrows(InvalidOutboxEventException.class,() -> new TerminalEventValidator().validate(event));
    }

}

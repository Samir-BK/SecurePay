package com.securepay.event;

import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Strict backend wire contracts: terminal outcomes and approved-catalog transfer requests only. */
public final class TerminalEventValidator {
    private static final Set<String> ENVELOPE = Set.of("eventId","eventType","schemaVersion","producer",
            "occurredAt","paymentId","correlationId","causationId","aggregateType","aggregateId",
            "aggregateVersion","sequence","payload");
    private static final Set<String> DIAGNOSTIC = Set.of("eventId","eventType","schemaVersion","observedAt",
            "source","originalTopic","originalPartition","originalOffset","originalEventId","paymentId",
            "bodySha256","reasonCode");
    private final JsonMapper json = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    public void validate(ClaimedOutboxEvent event) {
        try {
            byte[] bytes=event.bytes();
            require(bytes.length>0 && bytes.length<=65536);
            require(MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(bytes),event.sha256()));
            String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            JsonNode root=json.readTree(text);
            require(root!=null && root.isObject());
            require(uuid(root,"eventId").equals(event.id()));
            require(integer(root,"schemaVersion")==1 || integer(root,"schemaVersion")==2);
            if (event.diagnostic()) {

                fields(root,DIAGNOSTIC);
                require(integer(root,"schemaVersion")==1);
                require(string(root,"eventType").equals("MessageQuarantined.v1"));

                String originalTopic=string(root,"originalTopic");
                require(Set.of("securepay.payment-events.v1","securepay.payment-requests.v1","securepay.fraud-assessments.v1").contains(originalTopic));
                require(event.topic().equals(originalTopic+".dlq"));
                String source=string(root,"source");
                if (source.equals("OUTBOX")) {
                    require(root.get("originalPartition").isNull() && root.get("originalOffset").isNull());
                    uuid(root,"originalEventId");
                    require(uuid(root,"paymentId").equals(event.paymentId()));
                } else {
                    require(source.equals("KAFKA") && originalTopic.equals("securepay.fraud-assessments.v1"));
                    long partition=integer(root,"originalPartition");
                    require(partition>=0 && partition<=Integer.MAX_VALUE);
                    String offset=string(root,"originalOffset");
                    require(offset.matches("0|[1-9][0-9]{0,18}") && Long.parseLong(offset)>=0);
                    if (!root.get("originalEventId").isNull()) uuid(root,"originalEventId");
                    if (root.get("paymentId").isNull()) require(event.paymentId()==null);
                    else require(uuid(root,"paymentId").equals(event.paymentId()));
                }
                timestamp(root,"observedAt");
                require(string(root,"bodySha256").matches("[0-9a-f]{64}"));
                require(Set.of("PUBLISH_POISON","INVALID_JSON","UNSUPPORTED_SCHEMA","CORRELATION_MISMATCH","CONFLICTING_EVENT","RETRY_EXHAUSTED").contains(string(root,"reasonCode")));
                return;
            }

            require(uuid(root,"paymentId").equals(event.paymentId()));
            fields(root,ENVELOPE);
            String type=string(root,"eventType");
            boolean completed=type.equals("PaymentCompleted.v1");
            boolean v2=type.equals("PaymentRequested.v2");
            boolean requested=type.equals("PaymentRequested.v1") || v2;
            require(integer(root,"schemaVersion")== (v2 ? 2 : 1));
            require(completed || type.equals("PaymentRejected.v1") || requested);
            require(event.topic().equals(requested ? "securepay.payment-requests.v1" : "securepay.payment-events.v1"));
            require(string(root,"producer").equals("securepay-backend"));
            require(string(root,"aggregateType").equals("PAYMENT"));
            require(uuid(root,"aggregateId").equals(event.paymentId()));
            require(uuid(root,"correlationId").equals(event.paymentId()));
            if (requested) require(root.get("causationId").isNull());
            else if (!root.get("causationId").isNull()) uuid(root,"causationId");
            require(integer(root,"aggregateVersion")>=0 && integer(root,"sequence")>0);
            timestamp(root,"occurredAt");
            JsonNode payload=root.get("payload");
            require(payload!=null && payload.isObject());
            if (requested) {
                var requestFields=new HashSet<>(Set.of("paymentType","sourceAccountId","destinationAccountId","amount","currency",
                        "requestFingerprint","acceptedPaymentVersion","assessmentId","assessmentGeneration",
                        "policyVersion","expectedModelVersion","expectedModelDigest","assessmentDeadline"));
                if (v2) {
                    requestFields.addAll(Set.of("senderBalance","recipientBalance","threshold"));
                    for (String balance : Set.of("senderBalance","recipientBalance"))
                        require(string(payload,balance).matches("(0|[1-9][0-9]{0,16})\\.[0-9]{2}"));
                    require(string(payload,"threshold").matches("(0\\.[0-9]{6}|1\\.000000)"));
                }
                fields(payload,requestFields);
                require(string(payload,"paymentType").equals("TRANSFER"));
                require(!uuid(payload,"sourceAccountId").equals(uuid(payload,"destinationAccountId")));
                uuid(payload,"assessmentId");
                long generation=integer(payload,"assessmentGeneration");
                require(generation>0 && generation<=Integer.MAX_VALUE);
                require(integer(payload,"acceptedPaymentVersion")==integer(root,"aggregateVersion"));
                require(string(payload,"requestFingerprint").matches("[0-9a-f]{64}"));
                require(string(payload,"expectedModelDigest").matches("[0-9a-f]{64}"));
                for (String name : Set.of("policyVersion","expectedModelVersion")) {
                    String value=string(payload,name);
                    require(!value.isBlank() && value.length()<=64);
                }
                timestamp(payload,"assessmentDeadline");
                require(Instant.parse(string(payload,"assessmentDeadline")).isAfter(Instant.parse(string(root,"occurredAt"))));
                money(payload);
                return;
            }
            var names=new HashSet<>(Set.of("paymentId","type","status","destinationAccountId","amount","currency"));
            String paymentType=string(payload,"type");
            if (paymentType.equals("TRANSFER")) {
                names.add("sourceAccountId");
                require(!uuid(payload,"sourceAccountId").equals(uuid(payload,"destinationAccountId")));
            } else require(paymentType.equals("SIMULATED_FUNDING"));
            if (!completed) {
                names.add("failureCode");
                String failureCode=string(payload,"failureCode");
                require(Set.of("OWNER_NOT_ELIGIBLE","ACCOUNT_NOT_ACTIVE","INSUFFICIENT_FUNDS","BALANCE_OVERFLOW")
                        .contains(failureCode) || (paymentType.equals("TRANSFER") && failureCode.equals("FRAUD_REVIEW_REJECTED")));
            }
            fields(payload,names);
            require(uuid(payload,"paymentId").equals(event.paymentId()));
            uuid(payload,"destinationAccountId");
            require(string(payload,"status").equals(completed ? "COMPLETED" : "REJECTED"));
            money(payload);
        } catch (Exception invalid) {
            throw new InvalidOutboxEventException();
        }
    }

    private void money(JsonNode payload) {
        require(string(payload,"currency").equals("EUR"));
        String amount=string(payload,"amount");
        require(amount.matches("(0|[1-9][0-9]{0,16})\\.[0-9]{2}") && !amount.equals("0.00"));
    }

    private void fields(JsonNode node, Set<String> expected) { require(new HashSet<>(node.propertyNames()).equals(expected)); }
    private String string(JsonNode node, String name) {
        JsonNode value=node.get(name);
        require(value!=null && value.isString());
        return value.asText();
    }
    private UUID uuid(JsonNode node, String name) {
        String value=string(node,name);
        UUID uuid=UUID.fromString(value);
        require(uuid.toString().equals(value));
        return uuid;
    }
    private long integer(JsonNode node, String name) {
        JsonNode value=node.get(name);
        require(value!=null && value.isIntegralNumber() && value.longValueOpt().isPresent());
        return value.longValue();
    }
    private void timestamp(JsonNode node, String name) {
        String value=string(node,name);
        require(value.endsWith("Z"));
        Instant.parse(value);
    }
    private void require(boolean valid) { if (!valid) throw new InvalidOutboxEventException(); }
}

package com.securepay.event;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.time.Instant;
import java.util.*;
import com.securepay.enums.AssessmentOutcome;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

/** Raw, bounded JSON only. No Java type headers, actor IDs, or producer timestamps authorize posting. */
public final class FraudResultValidator {
    public static final String TOPIC="securepay.fraud-assessments.v1";
    private static final Set<String> ROOT=Set.of("eventId","eventType","schemaVersion","producer","occurredAt",
            "paymentId","correlationId","causationId","aggregateType","aggregateId","aggregateVersion","sequence","payload");
    private static final Set<String> PAYLOAD=Set.of("assessmentId","assessmentGeneration","requestFingerprint",
            "acceptedPaymentVersion","policyVersion","modelVersion","modelDigest","outcome","riskScore","reasonCodes","errorCode");
    private final Set<String> reasons;
    private final JsonMapper json=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    public FraudResultValidator(Set<String> reasons) { this.reasons=Set.copyOf(reasons); }

    public FraudResultEvent validate(String topic,String key,byte[] bytes) {
        try {
            check(TOPIC.equals(topic),"CORRELATION_MISMATCH");
            check(bytes!=null && bytes.length>0 && bytes.length<=65536,"UNSUPPORTED_SCHEMA");
            String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            JsonNode root=json.readTree(text);
            fields(root,ROOT);
            long schema=number(root,"schemaVersion");
            check((schema==1 || schema==2) && number(root,"aggregateVersion")==1 && number(root,"sequence")==1,"UNSUPPORTED_SCHEMA");
            check(text(root,"eventType").equals("FraudAssessmentCompleted.v"+schema)
                    && text(root,"producer").equals("securepay-fraud") && text(root,"aggregateType").equals("FRAUD_ASSESSMENT"),"UNSUPPORTED_SCHEMA");
            String time=text(root,"occurredAt"); check(time.endsWith("Z"),"UNSUPPORTED_SCHEMA"); Instant.parse(time);
            UUID payment=uuid(root,"paymentId");
            check(payment.toString().equals(key) && uuid(root,"correlationId").equals(payment),"CORRELATION_MISMATCH");
            JsonNode payload=root.get("payload");
            var payloadFields=new HashSet<>(PAYLOAD);
            if (schema==2) payloadFields.add("threshold");
            fields(payload,payloadFields);
            BigDecimal threshold=null;
            if (schema==2) {
                String value=text(payload,"threshold");
                check(value.matches("(0\\.[0-9]{6}|1\\.000000)"),"UNSUPPORTED_SCHEMA");
                threshold=new BigDecimal(value);
            }
            UUID assessment=uuid(payload,"assessmentId");
            check(uuid(root,"aggregateId").equals(assessment),"CORRELATION_MISMATCH");
            long generation=number(payload,"assessmentGeneration"),version=number(payload,"acceptedPaymentVersion");
            check(generation>0 && generation<=Integer.MAX_VALUE && version>=0,"UNSUPPORTED_SCHEMA");
            String policy=version(payload,"policyVersion");
            String model=nullable(payload,"modelVersion"),digest=nullable(payload,"modelDigest");
            if (model!=null) check(!model.isBlank() && model.length()<=64,"UNSUPPORTED_SCHEMA");
            check((model==null)==(digest==null),"UNSUPPORTED_SCHEMA");
            byte[] modelDigest=digest==null ? null : hash(digest);
            AssessmentOutcome outcome=AssessmentOutcome.valueOf(text(payload,"outcome"));
            String score=nullable(payload,"riskScore"),error=nullable(payload,"errorCode");
            if (outcome==AssessmentOutcome.ERROR) {
                check(score==null && error!=null && Set.of("MODEL_UNAVAILABLE","FEATURE_UNAVAILABLE","EVALUATION_FAILED").contains(error),"UNSUPPORTED_SCHEMA");
            } else {
                check(error==null && model!=null && score!=null && score.matches("(0\\.[0-9]{6}|1\\.000000)"),"UNSUPPORTED_SCHEMA");
            }
            if (schema==2 && outcome==AssessmentOutcome.LOW_RISK)
                check(new BigDecimal(score).compareTo(threshold)<0,"UNSUPPORTED_SCHEMA");
            JsonNode codes=payload.get("reasonCodes"); check(codes.isArray() && codes.size()<=10,"UNSUPPORTED_SCHEMA");
            var reasonCodes=new ArrayList<String>();
            for (JsonNode code : codes) {
                check(code.isString() && code.asText().length()<=64 && reasons.contains(code.asText()),"UNSUPPORTED_SCHEMA");
                reasonCodes.add(code.asText());
            }
            return new FraudResultEvent(uuid(root,"eventId"),payment,assessment,uuid(root,"causationId"),(int)generation,
                    hash(text(payload,"requestFingerprint")),version,policy,model,modelDigest,outcome,
                    score==null ? null : new BigDecimal(score),reasonCodes,error,(int)schema,threshold);
        } catch (InvalidFraudEventException invalid) { throw invalid; }
        catch (Exception invalid) { throw new InvalidFraudEventException("INVALID_JSON"); }
    }
    private void fields(JsonNode node,Set<String> fields) {
        check(node!=null && node.isObject() && new HashSet<>(node.propertyNames()).equals(fields),"UNSUPPORTED_SCHEMA");
    }
    private String text(JsonNode node,String name) {
        JsonNode value=node.get(name); check(value!=null && value.isString(),"UNSUPPORTED_SCHEMA"); return value.asText();
    }
    private String nullable(JsonNode node,String name) { return node.get(name).isNull() ? null : text(node,name); }
    private UUID uuid(JsonNode node,String name) {
        String value=text(node,name); UUID id=UUID.fromString(value); check(id.toString().equals(value),"UNSUPPORTED_SCHEMA"); return id;
    }
    private long number(JsonNode node,String name) {
        JsonNode value=node.get(name); check(value!=null && value.isIntegralNumber() && value.longValueOpt().isPresent(),"UNSUPPORTED_SCHEMA"); return value.longValue();
    }
    private String version(JsonNode node,String name) { String value=text(node,name); check(!value.isBlank() && value.length()<=64,"UNSUPPORTED_SCHEMA"); return value; }
    private byte[] hash(String text) { check(text.matches("[0-9a-f]{64}"),"UNSUPPORTED_SCHEMA"); return HexFormat.of().parseHex(text); }
    private void check(boolean valid,String code) { if (!valid) throw new InvalidFraudEventException(code); }
}

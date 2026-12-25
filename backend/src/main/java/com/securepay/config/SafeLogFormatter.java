package com.securepay.config;

import java.time.Instant;
import java.util.LinkedHashMap;
import ch.qos.logback.classic.spi.ILoggingEvent;
import org.springframework.boot.logging.structured.StructuredLogFormatter;
import tools.jackson.databind.json.JsonMapper;

/** Console logs deliberately omit arbitrary messages, arguments, URLs and exception text. */
public final class SafeLogFormatter implements StructuredLogFormatter<ILoggingEvent> {
    private final JsonMapper json=JsonMapper.builder().build();
    @Override public String format(ILoggingEvent event) {
        var fields=new LinkedHashMap<String,Object>();
        fields.put("timestamp",Instant.ofEpochMilli(event.getTimeStamp()).toString());
        fields.put("level",event.getLevel().toString());fields.put("service","securepay-backend");
        fields.put("code","APPLICATION_LOG");
        var context=event.getMDCPropertyMap();
        if(context!=null) for(String key:java.util.List.of("correlation_id","request_id")) {
            String value=context.get(key);
            if(value!=null && value.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) fields.put(key,value);
        }
        if(event.getLoggerName()!=null && event.getLoggerName().startsWith("com.securepay.") && event.getKeyValuePairs()!=null)
            for(var item:event.getKeyValuePairs()) {
                if(java.util.Set.of("operation","outcome","code").contains(item.key) && item.value instanceof String value
                        && value.matches("[A-Za-z_]{1,64}")) fields.put(item.key,value);
                if(item.key.equals("status") && item.value instanceof Integer value && value>=100 && value<=599) fields.put("status",value);
            }
        return json.writeValueAsString(fields)+System.lineSeparator();
    }
}

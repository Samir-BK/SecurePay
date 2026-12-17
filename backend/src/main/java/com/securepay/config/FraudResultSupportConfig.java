package com.securepay.config;

import com.securepay.event.FraudResultValidator;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods=false)
@EnableConfigurationProperties(FraudConsumerProperties.class)
public class FraudResultSupportConfig {
    @Bean FraudResultValidator fraudResultValidator(FraudConsumerProperties settings) {
        return new FraudResultValidator(settings.allowedReasonCodes());
    }
}

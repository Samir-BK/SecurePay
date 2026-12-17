package com.securepay.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "securepay.kafka.enabled", havingValue = "true")
@EnableConfigurationProperties(KafkaInfrastructureProperties.class)
public class KafkaTopicConfig {

    public static final String PAYMENT_REQUESTS = "securepay.payment-requests.v1";
    public static final String FRAUD_ASSESSMENTS = "securepay.fraud-assessments.v1";
    public static final String PAYMENT_EVENTS = "securepay.payment-events.v1";

    @Bean
    KafkaAdmin.NewTopics securePayTopics(KafkaInfrastructureProperties properties) {
        List<NewTopic> topics = new ArrayList<>();
        topics.add(topic(PAYMENT_REQUESTS, 7, properties));
        topics.add(topic(FRAUD_ASSESSMENTS, 7, properties));
        topics.add(topic(PAYMENT_EVENTS, 30, properties));
        for (String name : List.of(PAYMENT_REQUESTS, FRAUD_ASSESSMENTS, PAYMENT_EVENTS)) {
            topics.add(topic(name + ".dlq", 14, properties));
        }
        return new KafkaAdmin.NewTopics(topics.toArray(NewTopic[]::new));
    }

    private NewTopic topic(String name, int retentionDays, KafkaInfrastructureProperties properties) {
        return TopicBuilder.name(name)
                .partitions(properties.partitions())
                .replicas(properties.replicationFactor())
                .config(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE)
                .config(TopicConfig.RETENTION_MS_CONFIG,
                        Long.toString(Duration.ofDays(retentionDays).toMillis()))
                .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG,
                        Integer.toString(properties.minInSyncReplicas()))
                .config(TopicConfig.UNCLEAN_LEADER_ELECTION_ENABLE_CONFIG, "false")
                .build();
    }
}

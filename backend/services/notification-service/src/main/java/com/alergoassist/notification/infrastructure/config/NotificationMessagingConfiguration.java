package com.alergoassist.notification.infrastructure.config;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import javax.net.ssl.SSLContext;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.clients.CommonClientConfigs;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.annotation.EnableRabbit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.annotation.EnableKafka;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "notification.messaging.enabled", havingValue = "true")
@EnableKafka
@EnableRabbit
class NotificationMessagingConfiguration {
    @Bean
    ConsumerFactory<String, String> notificationKafkaConsumerFactory(NotificationSettings settings) {
        String protocol = settings.messaging().kafkaProtocol();
        if (!Set.of("PLAINTEXT", "SSL").contains(protocol)
                || ("PLAINTEXT".equals(protocol) && !settings.messaging().allowPlaintext())) {
            throw new IllegalStateException("Notification Kafka requires SSL outside the local profile.");
        }
        var properties = new HashMap<String, Object>();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, settings.messaging().kafkaBootstrap());
        properties.put(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, protocol);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, settings.messaging().kafkaGroup());
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        return new DefaultKafkaConsumerFactory<>(properties);
    }

    @Bean
    ConcurrentKafkaListenerContainerFactory<String, String> notificationKafkaListenerContainerFactory(
            ConsumerFactory<String, String> consumerFactory) {
        var factory = new ConcurrentKafkaListenerContainerFactory<String, String>();
        factory.setConsumerFactory(consumerFactory);
        return factory;
    }

    @Bean
    ConnectionFactory notificationRabbitConnectionFactory(NotificationSettings settings) throws Exception {
        var factory = new CachingConnectionFactory();
        URI uri = URI.create(settings.messaging().rabbitUri());
        boolean tls = "amqps".equalsIgnoreCase(uri.getScheme());
        if (!tls && !settings.messaging().allowPlaintext()) {
            throw new IllegalStateException("Notification RabbitMQ requires amqps outside the local profile.");
        }
        if (tls) {
            factory.getRabbitConnectionFactory().useSslProtocol(SSLContext.getDefault());
            factory.getRabbitConnectionFactory().enableHostnameVerification();
        }
        factory.setUri(uri);
        return factory;
    }

    @Bean
    Queue notificationReminderDlq(NotificationSettings settings) {
        return new Queue(settings.messaging().rabbitQueue() + ".dlq", true, false, false);
    }

    @Bean
    Queue notificationReminderQueue(NotificationSettings settings) {
        var arguments = Map.<String, Object>of("x-dead-letter-exchange", "",
                "x-dead-letter-routing-key", settings.messaging().rabbitQueue() + ".dlq");
        return new Queue(settings.messaging().rabbitQueue(), true, false, false, arguments);
    }

    @Bean
    SimpleRabbitListenerContainerFactory notificationRabbitListenerContainerFactory(ConnectionFactory connectionFactory) {
        var factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setDefaultRequeueRejected(false);
        return factory;
    }
}

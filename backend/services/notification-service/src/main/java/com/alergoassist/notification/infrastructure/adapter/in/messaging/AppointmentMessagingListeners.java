package com.alergoassist.notification.infrastructure.adapter.in.messaging;

import com.alergoassist.notification.application.AppointmentReminderHandler;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "notification.messaging.enabled", havingValue = "true")
public class AppointmentMessagingListeners {
    private final AppointmentReminderHandler handler;

    public AppointmentMessagingListeners(AppointmentReminderHandler handler) { this.handler = handler; }

    @KafkaListener(topics = "${notification.messaging.kafka-topic}", groupId = "${notification.messaging.kafka-group}",
            containerFactory = "notificationKafkaListenerContainerFactory")
    public void appointmentEvent(String raw) { deliverWithBoundedRetry(raw); }

    @RabbitListener(queues = "${notification.messaging.rabbit-queue}", containerFactory = "notificationRabbitListenerContainerFactory")
    public void reminderRequest(String raw) { deliverWithBoundedRetry(raw); }

    private void deliverWithBoundedRetry(String raw) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                handler.handle(raw);
                return;
            } catch (AppointmentReminderHandler.InvalidAppointmentEnvelopeException invalid) {
                throw invalid;
            } catch (RuntimeException transientFailure) {
                if (attempt == 3) throw transientFailure;
                try {
                    Thread.sleep(50L * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw transientFailure;
                }
            }
        }
    }
}

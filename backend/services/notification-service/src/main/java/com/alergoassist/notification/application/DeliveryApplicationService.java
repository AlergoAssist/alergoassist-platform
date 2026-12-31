package com.alergoassist.notification.application;

import com.alergoassist.notification.infrastructure.adapter.out.DynamoDeliveryRepository;
import com.alergoassist.notification.infrastructure.config.DeliveryItem;
import java.util.UUID;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import com.alergoassist.notification.infrastructure.config.NotificationSettings;
import org.springframework.web.client.ResourceAccessException;

@Service
public class DeliveryApplicationService {
    private final DynamoDeliveryRepository deliveries; private final PatientEmailClient contacts; private final JavaMailSender mail; private final NotificationSettings.Mail settings;
    public DeliveryApplicationService(DynamoDeliveryRepository deliveries, PatientEmailClient contacts, JavaMailSender mail, NotificationSettings configuration) { this.deliveries = deliveries; this.contacts = contacts; this.mail = mail; this.settings = configuration.mail(); }
    public DeliveryItem get(UUID id) { return deliveries.find(id).orElseThrow(() -> new IllegalArgumentException("Delivery not found.")); }
    public java.util.List<DeliveryItem> list(String status, int limit) { return deliveries.recent(status, limit); }
    public DeliveryItem retry(UUID id) {
        var current = get(id); if ("SENT".equals(current.getStatus()) || current.getAttempts() >= settings.maxAttempts()) return current;
        if (!settings.enabled()) { current.setLastError("Email delivery is disabled."); deliveries.save(current); return current; }
        var claimed = deliveries.claim(id); if (claimed.isEmpty()) return get(id);
        var item = claimed.get();
        try {
            String email = contacts.email(UUID.fromString(item.getPatientId()));
            if (email == null || (!settings.allowedRecipient().isBlank() && !settings.allowedRecipient().equalsIgnoreCase(email))) {
                item.setStatus("NOT_DELIVERABLE"); item.setLastError("Patient email is unavailable or not allowed.");
            }
            else { var message = new SimpleMailMessage(); message.setFrom(settings.from()); message.setTo(email); message.setSubject(item.getSubject()); message.setText(item.getBody()); mail.send(message); item.setStatus("SENT"); item.setLastError(null); }
        } catch (ResourceAccessException failure) {
            item.setStatus("RETRYABLE"); item.setLastError("Patient contact was unavailable before SMTP.");
        } catch (RuntimeException failure) { item.setStatus("AMBIGUOUS"); item.setLastError("Delivery result is uncertain; manual retry required."); }
        deliveries.save(item); return item;
    }
}

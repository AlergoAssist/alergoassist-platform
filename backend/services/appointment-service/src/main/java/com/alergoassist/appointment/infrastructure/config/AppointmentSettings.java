package com.alergoassist.appointment.infrastructure.config;

import java.time.ZoneId;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("appointment")
public record AppointmentSettings(ZoneId scheduleZone, Security security) {
    public record Security(List<String> allowedOrigins) {}
}

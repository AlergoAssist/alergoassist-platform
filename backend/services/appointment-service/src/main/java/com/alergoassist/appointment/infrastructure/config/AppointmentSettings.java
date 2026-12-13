package com.alergoassist.appointment.infrastructure.config;

import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("appointment")
public record AppointmentSettings(ZoneId scheduleZone) {}

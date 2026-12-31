package com.alergoassist.patient.infrastructure.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("patient.service-client")
public record PatientServiceClientSettings(String publicKeyPath, String issuer, String audience, String principalId) {
    public List<String> audiences() { return List.of(audience); }
}

package com.alergoassist.identity.application.port.in;

import java.util.UUID;

public record RequestInfo(UUID correlationId, String ipAddress) {}

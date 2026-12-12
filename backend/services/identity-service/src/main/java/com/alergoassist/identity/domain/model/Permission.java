package com.alergoassist.identity.domain.model;

import java.util.UUID;

public record Permission(UUID id, String code, String description) {}

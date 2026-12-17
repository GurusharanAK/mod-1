package com.org.dos.support.response;

import java.time.Instant;

public record SystemConfigResponse(
        String configKey,
        String configValue,
        String valueType,
        String description,
        String updatedBy,
        Instant updatedAt
) {}

package com.org.dos.support.request;

import jakarta.validation.constraints.NotBlank;

public record UpdateConfigRequest(
        @NotBlank(message = "Config value cannot be blank")
        String configValue,
        String reason
) {}

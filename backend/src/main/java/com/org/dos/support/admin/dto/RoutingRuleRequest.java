package com.org.dos.support.admin.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record RoutingRuleRequest(
        @NotBlank(message = "Rule name is required")
        String ruleName,
        @NotBlank(message = "Category pattern is required")
        String categoryPattern,
        String keywordPattern,
        @NotNull(message = "Target department ID is required")
        Long targetDepartmentId,
        Integer priorityOrder,
        Boolean active
) {}

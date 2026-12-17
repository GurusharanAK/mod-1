package com.org.dos.support.response;

public record RoutingRuleResponse(
        Long id,
        String ruleName,
        String categoryPattern,
        String keywordPattern,
        Long targetDepartmentId,
        String targetDepartmentCode,
        String targetDepartmentName,
        int priorityOrder,
        boolean active
) {}

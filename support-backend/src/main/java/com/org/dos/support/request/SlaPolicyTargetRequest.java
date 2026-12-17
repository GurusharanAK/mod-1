package com.org.dos.support.request;

import com.org.dos.support.enums.TicketPriority;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record SlaPolicyTargetRequest(
        @NotNull(message = "Priority is required")
        TicketPriority priority,
        @Min(value = 1, message = "Response target must be >= 1 minute")
        int responseTargetMinutes,
        @Min(value = 1, message = "Resolution target must be >= 1 minute")
        int resolutionTargetMinutes,
        String warningThresholdPcts,
        Boolean is24x7
) {}

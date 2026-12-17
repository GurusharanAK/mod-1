package com.org.dos.support.response;

import com.org.dos.support.enums.TicketPriority;

public record SlaPolicyTargetResponse(
        Long id,
        TicketPriority priority,
        int responseTargetMinutes,
        int resolutionTargetMinutes,
        String warningThresholdPcts,
        boolean is24x7
) {}

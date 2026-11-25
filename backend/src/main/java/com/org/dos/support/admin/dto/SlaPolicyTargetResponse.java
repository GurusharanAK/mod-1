package com.org.dos.support.admin.dto;

import com.org.dos.support.ticket.model.TicketPriority;

public record SlaPolicyTargetResponse(
        Long id,
        TicketPriority priority,
        int responseTargetMinutes,
        int resolutionTargetMinutes,
        String warningThresholdPcts,
        boolean is24x7
) {}

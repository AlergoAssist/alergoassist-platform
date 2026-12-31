package com.alergoassist.notification.infrastructure.adapter.in.rest;

import com.alergoassist.notification.application.ReminderProcessingService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/v1/notifications/reminders")
class ReminderProcessingController {
    private final ReminderProcessingService service;
    ReminderProcessingController(ReminderProcessingService service) { this.service = service; }
    @PostMapping("/process") int process(@RequestParam(defaultValue = "50") int limit) { return service.process(Math.min(100, Math.max(1, limit))); }
}

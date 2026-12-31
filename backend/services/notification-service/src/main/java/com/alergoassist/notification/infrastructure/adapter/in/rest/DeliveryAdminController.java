package com.alergoassist.notification.infrastructure.adapter.in.rest;

import com.alergoassist.notification.application.DeliveryApplicationService;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;
import java.util.List;

@RestController
@RequestMapping("/api/v1/notifications/admin/deliveries")
class DeliveryAdminController {
    private final DeliveryApplicationService service;
    DeliveryAdminController(DeliveryApplicationService service) { this.service = service; }
    @GetMapping List<DeliveryResponse> list(@RequestParam(defaultValue = "PENDING") String status, @RequestParam(defaultValue = "50") int limit) { return service.list(status, limit).stream().map(DeliveryResponse::from).toList(); }
    @GetMapping("/{id}") DeliveryResponse get(@PathVariable UUID id) { return DeliveryResponse.from(service.get(id)); }
    @PostMapping("/{id}/retry") DeliveryResponse retry(@PathVariable UUID id) { return DeliveryResponse.from(service.retry(id)); }
    record DeliveryResponse(String id, String patientId, String appointmentId, String slot, String status, int attempts, String lastError) {
        static DeliveryResponse from(com.alergoassist.notification.infrastructure.config.DeliveryItem item) {
            return new DeliveryResponse(item.id().toString(), item.getPatientId(), item.getAppointmentId(), item.getSlot(), item.getStatus(), item.getAttempts(), item.getLastError());
        }
    }
}

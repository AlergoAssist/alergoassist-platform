package com.alergoassist.patient.infrastructure.adapter.in.rest;

import com.alergoassist.patient.application.port.out.NotificationContactRepository;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/internal/v1/notifications/patients")
class NotificationContactController {
    private final NotificationContactRepository contacts;
    NotificationContactController(NotificationContactRepository contacts) { this.contacts = contacts; }
    @GetMapping("/{id}/email")
    EmailResponse email(@PathVariable UUID id) {
        return contacts.activeEmail(id).map(EmailResponse::new)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Patient email is unavailable."));
    }
    record EmailResponse(String email) { }
}

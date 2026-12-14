package com.alergoassist.consultation.infrastructure.adapter.out.persistence;

import com.alergoassist.consultation.application.port.out.ConsultationStore;
import com.alergoassist.consultation.domain.Consultation;
import com.alergoassist.consultation.domain.ConsultationFailure;
import jakarta.persistence.EntityManager;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class PostgresConsultations implements ConsultationStore {
    private final EntityManager entities;
    PostgresConsultations(EntityManager entities) { this.entities = entities; }
    public Optional<Consultation> find(UUID id) { return Optional.ofNullable(entities.find(ConsultationRow.class, id)).map(ConsultationRow::domain); }
    public Optional<Consultation> findByAppointment(UUID id) { return entities.createQuery("select c from ConsultationRow c where c.appointmentId = :id", ConsultationRow.class).setParameter("id", id).getResultList().stream().findFirst().map(ConsultationRow::domain); }
    public Consultation insert(Consultation c) { try { var row = new ConsultationRow(c); entities.persist(row); entities.flush(); return row.domain(); } catch (org.springframework.dao.DataIntegrityViolationException e) { throw new ConsultationFailure(ConsultationFailure.Kind.CONFLICT, "Appointment already has a consultation."); } }
    public Consultation update(Consultation c, long expectedVersion) {
        var row = entities.find(ConsultationRow.class, c.id(), jakarta.persistence.LockModeType.OPTIMISTIC);
        if (row == null || row.version != expectedVersion) throw new ConsultationFailure(ConsultationFailure.Kind.CONFLICT, "The consultation version is stale.");
        row.status=c.status(); row.reason=c.reason(); row.symptoms=c.symptoms(); row.observations=c.observations(); row.diagnosis=c.diagnosis(); row.treatment=c.treatment(); row.recommendations=c.recommendations(); row.completedAt=c.completedAt(); row.updatedAt=c.updatedAt(); entities.flush(); return row.domain();
    }
}

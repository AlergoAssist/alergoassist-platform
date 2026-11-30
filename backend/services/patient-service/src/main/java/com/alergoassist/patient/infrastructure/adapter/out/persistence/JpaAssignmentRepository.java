package com.alergoassist.patient.infrastructure.adapter.out.persistence;

import com.alergoassist.patient.application.port.out.AssignmentRepository;
import com.alergoassist.patient.domain.model.InvalidPatient;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class JpaAssignmentRepository implements AssignmentRepository {

    private final EntityManager entities;

    JpaAssignmentRepository(EntityManager entities) {
        this.entities = entities;
    }

    @Override
    public UUID currentDoctor(UUID patientId) {
        return entities.createQuery("""
                select a.doctorId from PatientAssignmentEntity a where a.patientId = :patientId and a.endedAt is null
                """, UUID.class).setParameter("patientId", patientId).getSingleResultOrNull();
    }

    @Override
    public Optional<Assignment> current(UUID patientId) {
        var row = entities.createQuery("""
                from PatientAssignmentEntity a where a.patientId = :patientId and a.endedAt is null
                """, PatientAssignmentEntity.class).setParameter("patientId", patientId).getSingleResultOrNull();
        return Optional.ofNullable(row).map(PatientAssignmentEntity::toAssignment);
    }

    @Override
    public void insert(UUID patientId, Assignment assignment) {
        entities.persist(new PatientAssignmentEntity(patientId, assignment));
    }

    @Override
    public void closeCurrent(UUID patientId, UUID actor, Instant endedAt, String reason) {
        entities.createQuery("""
                update PatientAssignmentEntity a
                set a.endedAt = :endedAt, a.endedBy = :actor, a.endReason = :reason
                where a.patientId = :patientId and a.endedAt is null
                """).setParameter("endedAt", endedAt).setParameter("actor", actor)
                .setParameter("reason", reason).setParameter("patientId", patientId).executeUpdate();
    }

    @Override
    public History history(UUID patientId, int page, int size) {
        long count = entities.createQuery("""
                select count(a) from PatientAssignmentEntity a where a.patientId = :patientId
                """, Long.class).setParameter("patientId", patientId).getSingleResult();
        long offset = (long) page * size;
        long totalPages = Math.ceilDiv(count, size);
        if (offset >= count) {
            return new History(List.of(), page, size, count, totalPages);
        }
        if (offset > Integer.MAX_VALUE) {
            throw new InvalidPatient("The requested offset is too large.");
        }
        var content = entities.createQuery("""
                from PatientAssignmentEntity a where a.patientId = :patientId order by a.assignedAt desc, a.id asc
                """, PatientAssignmentEntity.class).setParameter("patientId", patientId).setFirstResult((int) offset)
                .setMaxResults(size).getResultList().stream().map(PatientAssignmentEntity::toAssignment).toList();
        return new History(content, page, size, count, totalPages);
    }
}

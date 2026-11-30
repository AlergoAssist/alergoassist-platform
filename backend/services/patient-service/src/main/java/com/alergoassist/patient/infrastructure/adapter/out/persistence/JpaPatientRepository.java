package com.alergoassist.patient.infrastructure.adapter.out.persistence;

import com.alergoassist.patient.application.PatientQuery;
import com.alergoassist.patient.application.port.out.PatientRepository;
import com.alergoassist.patient.domain.model.InvalidPatient;
import com.alergoassist.patient.domain.model.Patient;
import com.alergoassist.patient.domain.model.PatientStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class JpaPatientRepository implements PatientRepository {

    private static final String JOIN = """
             from PatientEntity p left join PatientAssignmentEntity a
             on a.patientId = p.id and a.endedAt is null
             where
            """;
    private final EntityManager entities;

    JpaPatientRepository(EntityManager entities) {
        this.entities = entities;
    }

    @Override
    public Patient insert(Patient patient) {
        PatientEntity entity = new PatientEntity(patient);
        entities.persist(entity);
        entities.flush();
        return entity.toPatient();
    }

    @Override
    public Optional<Patient> findForChange(UUID id) {
        // All patient writes take the same lock before inspecting or changing assignments.
        return Optional.ofNullable(entities.find(PatientEntity.class, id, LockModeType.PESSIMISTIC_WRITE))
                .map(PatientEntity::toPatient);
    }

    @Override
    public Patient save(Patient patient) {
        PatientEntity entity = entities.find(PatientEntity.class, patient.id());
        entity.applyChanges(patient);
        entities.flush();
        return entity.toPatient();
    }

    @Override
    public Optional<Row> find(UUID id, ReadScope scope) {
        Filter filter = new Filter(scope);
        filter.add("p.id = :id", "id", id);
        return filter.query(entities, "select p, a.doctorId", "", Tuple.class)
                .getResultList().stream().map(JpaPatientRepository::row).findFirst();
    }

    @Override
    public Page search(PatientQuery query, ReadScope scope) {
        Filter filter = new Filter(scope);
        if (query.status() != null) {
            filter.add("p.status = :status", "status", query.status());
        }
        if (query.doctorId() != null) {
            filter.add("a.doctorId = :filterDoctor", "filterDoctor", query.doctorId());
        }
        if (query.search() != null && !query.search().isEmpty()) {
            String escaped = query.search().replace("!", "!!").replace("%", "!%").replace("_", "!_");
            filter.add("lower(concat(p.firstName, ' ', p.lastName)) like lower(:search) escape '!'",
                    "search", "%" + escaped + "%");
        }

        long count = filter.query(entities, "select count(p)", "", Long.class).getSingleResult();
        long offset = (long) query.page() * query.size();
        if (offset >= count) {
            return new Page(List.of(), count);
        }
        if (offset > Integer.MAX_VALUE) {
            throw new InvalidPatient("The requested offset is too large.");
        }

        String sort = switch (query.sortField()) {
            case FIRST_NAME -> "p.firstName";
            case LAST_NAME -> "p.lastName";
            case CREATED_AT -> "p.createdAt";
        };
        String order = " order by " + sort + (query.descending() ? " desc" : " asc") + ", p.id asc";
        List<Row> rows = filter.query(entities, "select p, a.doctorId", order, Tuple.class)
                .setFirstResult((int) offset).setMaxResults(query.size()).getResultList().stream()
                .map(JpaPatientRepository::row).toList();
        return new Page(rows, count);
    }

    private static Row row(Tuple tuple) {
        return new Row(tuple.get(0, PatientEntity.class).toPatient(), tuple.get(1, UUID.class));
    }

    private static final class Filter {

        private final StringBuilder where = new StringBuilder("1 = 1");
        private final Map<String, Object> parameters = new HashMap<>();

        private Filter(ReadScope scope) {
            if (!scope.assistant()) {
                add("p.status = :active", "active", PatientStatus.ACTIVE);
                if (!scope.nurse()) {
                    add("a.doctorId = :assignedDoctor", "assignedDoctor", scope.doctorId());
                }
            }
        }

        private void add(String clause, String parameter, Object value) {
            where.append(" and ").append(clause);
            parameters.put(parameter, value);
        }

        private <T> TypedQuery<T> query(EntityManager entities, String select, String suffix, Class<T> type) {
            TypedQuery<T> query = entities.createQuery(select + JOIN + where + suffix, type);
            parameters.forEach(query::setParameter);
            return query;
        }
    }
}

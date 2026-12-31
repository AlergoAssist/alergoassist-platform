package com.alergoassist.patient.infrastructure.adapter.out.persistence;

import com.alergoassist.patient.application.PatientQuery;
import com.alergoassist.patient.application.port.out.AppointmentContextRepository;
import com.alergoassist.patient.application.port.out.PatientRepository;
import com.alergoassist.patient.application.port.out.NotificationContactRepository;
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
class JpaPatientRepository implements PatientRepository, AppointmentContextRepository, NotificationContactRepository {

    private static final String JOIN = """
             from PatientEntity p left join PatientAssignmentEntity a
             on a.patientId = p.id and a.endedAt is null
             where
            """;
    private static final String CONTEXT_FIELDS = "select p.id, p.firstName, p.lastName, p.status, a.doctorId, a.id";
    private final EntityManager entities;

    JpaPatientRepository(EntityManager entities) {
        this.entities = entities;
    }

    @Override
    public Optional<String> activeEmail(UUID patientId) {
        return entities.createQuery("select p.email from PatientEntity p where p.id = :id and p.status = :status", String.class)
                .setParameter("id", patientId).setParameter("status", PatientStatus.ACTIVE).getResultList().stream()
                .filter(email -> email != null && !email.isBlank()).findFirst();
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
    public PatientRepository.Page search(PatientQuery query, ReadScope scope) {
        Filter filter = new Filter(scope);
        if (query.status() != null) {
            filter.add("p.status = :status", "status", query.status());
        }
        if (query.doctorId() != null) {
            filter.add("a.doctorId = :filterDoctor", "filterDoctor", query.doctorId());
        }
        filter.searchName(query.search());

        long count = filter.query(entities, "select count(p)", "", Long.class).getSingleResult();
        long offset = (long) query.page() * query.size();
        if (offset >= count) {
            return new PatientRepository.Page(List.of(), count);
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
        return new PatientRepository.Page(rows, count);
    }

    @Override
    public Optional<Context> findAppointmentContext(UUID patientId, UUID scopedDoctorId) {
        Filter filter = appointmentFilter(scopedDoctorId);
        filter.add("p.id = :id", "id", patientId);
        return filter.query(entities, CONTEXT_FIELDS, "", Tuple.class)
                .getResultList().stream().map(JpaPatientRepository::context).findFirst();
    }

    @Override
    public AppointmentContextRepository.Page searchAppointmentContexts(PatientQuery query, UUID scopedDoctorId) {
        Filter filter = appointmentFilter(scopedDoctorId);
        filter.searchName(query.search());
        long count = filter.query(entities, "select count(p)", "", Long.class).getSingleResult();
        int offset = Math.multiplyExact(query.page(), query.size());
        List<Context> content = offset >= count ? List.of() : filter.query(entities, CONTEXT_FIELDS,
                        " order by p.lastName asc, p.id asc", Tuple.class)
                .setFirstResult(offset).setMaxResults(query.size()).getResultList().stream()
                .map(JpaPatientRepository::context).toList();
        return new AppointmentContextRepository.Page(content, query.page(), query.size(), count,
                Math.ceilDiv(count, query.size()));
    }

    @Override
    public boolean isActiveForRescheduling(UUID patientId, UUID scopedDoctorId) {
        return appointmentHistoryScope("select count(p)", Long.class, patientId, scopedDoctorId,
                " and p.status = :status")
                .setParameter("status", PatientStatus.ACTIVE).getSingleResult() != 0;
    }

    @Override
    public Optional<PatientName> findNameForAppointment(UUID patientId, UUID scopedDoctorId) {
        return appointmentHistoryScope("select p.id, p.firstName, p.lastName", Tuple.class, patientId, scopedDoctorId, "")
                .getResultList().stream().map(row -> new PatientName(row.get(0, UUID.class),
                        row.get(1, String.class), row.get(2, String.class))).findFirst();
    }

    private <T> TypedQuery<T> appointmentHistoryScope(String select, Class<T> type, UUID patientId, UUID scopedDoctorId,
                                                     String condition) {
        String query = select + " from PatientEntity p where p.id = :id" + condition;
        if (scopedDoctorId != null) {
            query += """
                     and exists (select a.id from PatientAssignmentEntity a
                         where a.patientId = p.id and a.doctorId = :doctor)
                    """;
        }
        var lookup = entities.createQuery(query, type).setParameter("id", patientId);
        if (scopedDoctorId != null) {
            lookup.setParameter("doctor", scopedDoctorId);
        }
        return lookup;
    }

    private static Filter appointmentFilter(UUID scopedDoctorId) {
        Filter filter = new Filter();
        filter.add("p.status = :active", "active", PatientStatus.ACTIVE);
        filter.require("a.id is not null");
        if (scopedDoctorId != null) {
            filter.add("a.doctorId = :assignedDoctor", "assignedDoctor", scopedDoctorId);
        }
        return filter;
    }

    private static Context context(Tuple tuple) {
        return new Context(tuple.get(0, UUID.class), tuple.get(1, String.class), tuple.get(2, String.class),
                tuple.get(3, PatientStatus.class), tuple.get(4, UUID.class), tuple.get(5, UUID.class));
    }

    private static Row row(Tuple tuple) {
        return new Row(tuple.get(0, PatientEntity.class).toPatient(), tuple.get(1, UUID.class));
    }

    private static final class Filter {

        private final StringBuilder where = new StringBuilder("1 = 1");
        private final Map<String, Object> parameters = new HashMap<>();

        private Filter() {}

        private Filter(ReadScope scope) {
            if (!scope.assistant()) {
                add("p.status = :active", "active", PatientStatus.ACTIVE);
                if (!scope.nurse()) {
                    add("a.doctorId = :assignedDoctor", "assignedDoctor", scope.doctorId());
                }
            }
        }

        private void add(String clause, String parameter, Object value) {
            require(clause);
            parameters.put(parameter, value);
        }

        private void require(String clause) {
            where.append(" and ").append(clause);
        }

        private void searchName(String search) {
            if (search != null && !search.isEmpty()) {
                String escaped = search.replace("!", "!!").replace("%", "!%").replace("_", "!_");
                add("lower(concat(p.firstName, ' ', p.lastName)) like lower(:search) escape '!'",
                        "search", "%" + escaped + "%");
            }
        }

        private <T> TypedQuery<T> query(EntityManager entities, String select, String suffix, Class<T> type) {
            TypedQuery<T> query = entities.createQuery(select + JOIN + where + suffix, type);
            parameters.forEach(query::setParameter);
            return query;
        }
    }
}

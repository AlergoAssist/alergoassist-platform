package com.alergoassist.consultation.infrastructure.adapter.out.persistence;

import com.alergoassist.consultation.application.port.out.ConsultationOperationStore;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class PostgresOperations implements ConsultationOperationStore {
    private final JdbcTemplate jdbc;
    PostgresOperations(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public Optional<Operation> find(String key) { return jdbc.query("SELECT id,operation_key,operation_type,appointment_id,consultation_id,desired_status,status,attempts,available_at,last_error FROM consultation_operations WHERE operation_key=?", (rs,n) -> new Operation(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getObject(4,UUID.class),rs.getObject(5,UUID.class),rs.getString(6),rs.getString(7),rs.getInt(8),rs.getTimestamp(9).toInstant(),rs.getString(10)),key).stream().findFirst(); }
    public Operation ensureCreate(UUID appointmentId, Instant now) { return ensure("CREATE:"+appointmentId,"CREATE",appointmentId,null,"IN_CONSULTATION",now); }
    public Operation ensureComplete(UUID consultationId, UUID appointmentId, Instant now) { return ensure("COMPLETE:"+consultationId,"COMPLETE",appointmentId,consultationId,"COMPLETED",now); }
    private Operation ensure(String key,String type,UUID appointmentId,UUID consultationId,String desired,Instant now) {
        jdbc.update("INSERT INTO consultation_operations (id,operation_key,operation_type,appointment_id,consultation_id,desired_status,status,available_at,created_at,updated_at) VALUES (?,?,?,?,?,?, 'PENDING',?,?,?) ON CONFLICT (operation_key) DO UPDATE SET status=CASE WHEN consultation_operations.status='SUCCEEDED' THEN 'SUCCEEDED' ELSE 'PENDING' END, available_at=EXCLUDED.available_at, updated_at=EXCLUDED.updated_at, last_error=NULL",UUID.randomUUID(),key,type,appointmentId,consultationId,desired,Timestamp.from(now),Timestamp.from(now),Timestamp.from(now));
        return find(key).orElseThrow();
    }
    public void succeeded(String key, UUID consultationId, Instant now) { jdbc.update("UPDATE consultation_operations SET status='SUCCEEDED', consultation_id=COALESCE(?,consultation_id), updated_at=?, last_error=NULL WHERE operation_key=?",consultationId,Timestamp.from(now),key); }
    public void failed(String key, String error, Instant availableAt, Instant now) { jdbc.update("UPDATE consultation_operations SET status='PENDING', attempts=attempts+1, last_error=?, available_at=?, updated_at=? WHERE operation_key=?",error,Timestamp.from(availableAt),Timestamp.from(now),key); }
}

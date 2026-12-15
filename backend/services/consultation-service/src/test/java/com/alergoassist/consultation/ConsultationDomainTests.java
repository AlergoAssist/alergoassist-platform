package com.alergoassist.consultation;

import com.alergoassist.consultation.domain.Consultation;
import com.alergoassist.consultation.domain.ConsultationFailure;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConsultationDomainTests {
    private static final Consultation.Fields FIELDS = new Consultation.Fields("reason", "symptoms", "observations", "diagnosis", "treatment", "recommendations");

    @Test
    void updatesDraftAndCompletesWithOptimisticVersion() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        var draft = new Consultation(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Consultation.Status.DRAFT,
                null, null, null, null, null, null, now, null, now, now, 0);
        var changed = draft.update(FIELDS, now.plusSeconds(1));
        var completed = changed.complete(FIELDS, now.plusSeconds(2));
        assertThat(changed.version()).isEqualTo(1);
        assertThat(completed.status()).isEqualTo(Consultation.Status.COMPLETED);
        assertThat(completed.completedAt()).isEqualTo(now.plusSeconds(2));
    }

    @Test
    void rejectsDirectModificationAfterCompletion() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        var completed = new Consultation(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Consultation.Status.COMPLETED,
                null, null, null, null, null, null, now, now, now, now, 1);
        assertThatThrownBy(() -> completed.update(FIELDS, now.plusSeconds(1)))
                .isInstanceOf(ConsultationFailure.class)
                .extracting("kind").isEqualTo(ConsultationFailure.Kind.CONFLICT);
    }

    @Test
    void rejectsUnboundedClinicalFields() {
        assertThatThrownBy(() -> new Consultation.Fields("x".repeat(4001), null, null, null, null, null))
                .isInstanceOf(ConsultationFailure.class);
    }
}

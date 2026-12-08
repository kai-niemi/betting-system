package se.cloudneutral.betting.core.jpa;

import java.io.Serializable;
import java.time.OffsetDateTime;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.FetchType;
import jakarta.persistence.MappedSuperclass;

@MappedSuperclass
@EntityListeners(AuditingEntityListener.class)
public abstract class AbstractAuditedEntity<T extends Serializable> extends AbstractEntity<T> {
    @CreatedDate
    @Column(name = "inserted_at", updatable = false)
    @Basic(fetch = FetchType.LAZY)
    private OffsetDateTime insertedAt;

    @LastModifiedDate
    @Column(name = "last_modified_at")
    @Basic(fetch = FetchType.LAZY)
    private OffsetDateTime lastModifiedAt;

    public OffsetDateTime getInsertedAt() {
        return insertedAt;
    }

    public OffsetDateTime getLastModifiedAt() {
        return lastModifiedAt;
    }
}

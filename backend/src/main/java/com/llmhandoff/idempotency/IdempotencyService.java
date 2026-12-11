package com.llmhandoff.idempotency;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);

    public enum ClaimType {
        EXECUTE,
        REPLAY,
        IN_PROGRESS
    }

    public record Claim(IdempotencyKey record, ClaimType type) {
    }

    private final IdempotencyKeyRepository repository;

    @PersistenceContext
    private EntityManager entityManager;

    public IdempotencyService(IdempotencyKeyRepository repository) {
        this.repository = repository;
    }

    /**
     * Claims an idempotency key before executing the operation.
     * INSERTs a placeholder row guarded by a unique (key, scope) constraint:
     * - first caller wins and gets EXECUTE
     * - a completed prior call replays its stored response
     * - a still-running prior call reports IN_PROGRESS
     */
    @Transactional
    public Claim tryStart(String idempotencyKey, String scope) {
        Optional<IdempotencyKey> existing = repository.findByIdempotencyKeyAndScope(idempotencyKey, scope);
        if (existing.isPresent()) {
            return claimFor(existing.get());
        }
        try {
            IdempotencyKey record = repository.saveAndFlush(new IdempotencyKey(idempotencyKey, scope));
            return new Claim(record, ClaimType.EXECUTE);
        } catch (DataIntegrityViolationException e) {
            // A concurrent request won the insert race. The failed entity is still
            // managed by the persistence context, so clear it before re-reading.
            entityManager.clear();
            IdempotencyKey raced = repository
                    .findByIdempotencyKeyAndScope(idempotencyKey, scope)
                    .orElseThrow(() -> e);
            return claimFor(raced);
        }
    }

    private Claim claimFor(IdempotencyKey record) {
        return new Claim(record, record.getResponseBody() == null ? ClaimType.IN_PROGRESS : ClaimType.REPLAY);
    }

    @Transactional
    public void complete(IdempotencyKey record, int statusCode, String responseBody) {
        record.setStatusCode(statusCode);
        record.setResponseBody(responseBody);
        repository.save(record);
    }

    /**
     * Releases a claim after a failed execution so client retries can run fresh.
     */
    @Transactional
    public void release(IdempotencyKey record) {
        repository.delete(record);
        log.debug("Released idempotency claim {} for scope {}", record.getIdempotencyKey(), record.getScope());
    }
}

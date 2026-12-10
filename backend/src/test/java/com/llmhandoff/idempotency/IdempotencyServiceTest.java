package com.llmhandoff.idempotency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    @Mock
    private IdempotencyKeyRepository repository;

    @InjectMocks
    private IdempotencyService service;

    @Test
    void tryStart_returnsExecuteForNewKey() {
        when(repository.saveAndFlush(any(IdempotencyKey.class)))
                .thenAnswer(i -> i.getArgument(0));

        IdempotencyService.Claim claim = service.tryStart("key-1", "scope-1");

        assertEquals(IdempotencyService.ClaimType.EXECUTE, claim.type());
        assertEquals("key-1", claim.record().getIdempotencyKey());
    }

    @Test
    void tryStart_returnsReplayForCompletedKey() {
        IdempotencyKey existing = new IdempotencyKey("key-1", "scope-1");
        existing.setStatusCode(200);
        existing.setResponseBody("{\"ok\":true}");

        when(repository.saveAndFlush(any(IdempotencyKey.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate"));
        when(repository.findByIdempotencyKeyAndScope("key-1", "scope-1"))
                .thenReturn(Optional.of(existing));

        IdempotencyService.Claim claim = service.tryStart("key-1", "scope-1");

        assertEquals(IdempotencyService.ClaimType.REPLAY, claim.type());
        assertSame(existing, claim.record());
        assertEquals("{\"ok\":true}", claim.record().getResponseBody());
    }

    @Test
    void tryStart_returnsInProgressForPendingKey() {
        IdempotencyKey existing = new IdempotencyKey("key-1", "scope-1");

        when(repository.saveAndFlush(any(IdempotencyKey.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate"));
        when(repository.findByIdempotencyKeyAndScope("key-1", "scope-1"))
                .thenReturn(Optional.of(existing));

        IdempotencyService.Claim claim = service.tryStart("key-1", "scope-1");

        assertEquals(IdempotencyService.ClaimType.IN_PROGRESS, claim.type());
    }

    @Test
    void complete_storesStatusAndBody() {
        IdempotencyKey record = new IdempotencyKey("key-1", "scope-1");

        service.complete(record, 200, "{\"ok\":true}");

        assertEquals(200, record.getStatusCode());
        assertEquals("{\"ok\":true}", record.getResponseBody());
        verify(repository).save(record);
    }

    @Test
    void release_deletesClaim() {
        IdempotencyKey record = new IdempotencyKey("key-1", "scope-1");

        service.release(record);

        verify(repository).delete(record);
    }
}

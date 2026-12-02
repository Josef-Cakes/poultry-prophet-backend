package com.poultryprophet.sync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.poultryprophet.auth.RefreshTokenService;
import com.poultryprophet.common.BadRequestException;
import com.poultryprophet.common.ConflictException;
import com.poultryprophet.sync.dto.SyncOperationRequest;
import com.poultryprophet.sync.dto.SyncOperationResult;
import com.poultryprophet.user.Role;
import com.poultryprophet.user.User;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BackgroundSyncCommandServiceTest {
    @Test
    void authenticatesTheExpectedOwnerAndAppliesOneCommandInTheSameTransaction() {
        var tokens = mock(RefreshTokenService.class);
        var sync = mock(SyncOperationService.class);
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        var user = new User(); user.setId(7L); user.setFarmId(12L); user.setRole(Role.HANDLER);
        var op = operation();
        when(tokens.requireActiveBackgroundOwner("cookie", 7L, 12L)).thenReturn(user);
        when(sync.applyOne(op, 12L, 7L, Role.HANDLER)).thenReturn(SyncOperationResult.applied(op.operationId(), 55L));
        var service = new BackgroundSyncCommandService(tokens, sync, manager);
        var result = service.execute("cookie", 7L, 12L, op);
        assertThat(result.status()).isEqualTo("APPLIED");
        var order = inOrder(sync, manager);
        order.verify(sync).applyOne(op, 12L, 7L, Role.HANDLER);
        order.verify(manager).commit(any());
        order.verify(sync).recordHistory(op, 12L, 7L, result);
    }

    @Test
    void doesNotApplyWhenTheCredentialBelongsToAnotherAccount() {
        var tokens = mock(RefreshTokenService.class);
        var sync = mock(SyncOperationService.class);
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(tokens.requireActiveBackgroundOwner("cookie", 7L, 12L)).thenThrow(new BadRequestException("invalid"));
        var service = new BackgroundSyncCommandService(tokens, sync, manager);
        assertThatThrownBy(() -> service.execute("cookie", 7L, 12L, operation())).isInstanceOf(BadCredentialsException.class);
        verifyNoInteractions(sync);
        verify(manager).rollback(any());
    }

    @Test
    void rollsBackAConflictingCommandAndRetainsAnActionableResult() {
        var tokens = mock(RefreshTokenService.class);
        var sync = mock(SyncOperationService.class);
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        var user = new User(); user.setId(7L); user.setFarmId(12L); user.setRole(Role.HANDLER);
        var op = operation();
        when(tokens.requireActiveBackgroundOwner("cookie", 7L, 12L)).thenReturn(user);
        when(sync.applyOne(op, 12L, 7L, Role.HANDLER)).thenThrow(new ConflictException("Review this"));
        var service = new BackgroundSyncCommandService(tokens, sync, manager);
        var result = service.execute("cookie", 7L, 12L, op);
        assertThat(result.status()).isEqualTo("CONFLICT");
        var order = inOrder(manager, sync);
        order.verify(manager).rollback(any());
        order.verify(sync).recordHistory(op, 12L, 7L, result);
    }

    private static SyncOperationRequest operation() {
        return new SyncOperationRequest(UUID.randomUUID(), 1, "BATCH_EVENT", 4L, Instant.now(), new ObjectMapper().createObjectNode());
    }
}

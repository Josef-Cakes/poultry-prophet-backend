package com.poultryprophet.sync;

import com.poultryprophet.auth.RefreshTokenService;
import com.poultryprophet.common.BadRequestException;
import com.poultryprophet.common.ConflictException;
import com.poultryprophet.common.NotFoundException;
import com.poultryprophet.sync.dto.SyncOperationRequest;
import com.poultryprophet.sync.dto.SyncOperationResult;
import com.poultryprophet.user.User;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;

/** Authenticates and applies one queued command within a single transaction. */
@Service
public class BackgroundSyncCommandService {
    private final RefreshTokenService tokens;
    private final SyncOperationService sync;
    private final TransactionTemplate transaction;

    public BackgroundSyncCommandService(RefreshTokenService tokens, SyncOperationService sync, PlatformTransactionManager manager) {
        this.tokens = tokens;
        this.sync = sync;
        this.transaction = new TransactionTemplate(manager);
    }

    public SyncOperationResult execute(String credential, Long expectedUser, Long expectedFarm, SyncOperationRequest operation) {
        SyncOperationResult result;
        try {
            result = Objects.requireNonNull(transaction.execute(status -> {
                User user;
                try {
                    user = tokens.requireActiveBackgroundOwner(credential, expectedUser, expectedFarm);
                } catch (BadRequestException ex) {
                    throw new BadCredentialsException("Sign in again to sync records.");
                }
                return sync.applyOne(operation, expectedFarm, expectedUser, user.getRole());
            }));
        } catch (CommandReceiptsUnavailableException ex) {
            result = SyncOperationResult.retryable(operation.operationId(), ex.getMessage());
        } catch (ConflictException ex) {
            result = SyncOperationResult.conflict(operation.operationId(), ex.getMessage());
        } catch (BadRequestException | NotFoundException ex) {
            result = SyncOperationResult.rejected(operation.operationId(), ex.getMessage());
        }
        // Publish the outcome only once the authenticated transaction has finished.
        sync.recordHistory(operation, expectedFarm, expectedUser, result);
        return result;
    }
}

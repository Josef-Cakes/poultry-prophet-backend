package com.poultryprophet.sync;

import com.poultryprophet.auth.RefreshTokenService;
import com.poultryprophet.common.BadRequestException;
import com.poultryprophet.batch.dto.BatchResponse;
import com.poultryprophet.event.BatchEventService;
import com.poultryprophet.input.FarmInputService;
import com.poultryprophet.record.DailyRecordService;
import com.poultryprophet.task.TaskService;
import com.poultryprophet.event.dto.BatchEventResponse;
import com.poultryprophet.selectionreview.SelectionReviewService;
import com.poultryprophet.selectionreview.SelectionReviewPayload;
import com.poultryprophet.selectionsession.SelectionSessionService;
import com.poultryprophet.user.Role;
import com.poultryprophet.user.User;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BackgroundSnapshotServiceTest {
    @Test
    void buildsSnapshotWithAuthenticatedUserAndIncludesAnOlderEvent() {
        var tokens = mock(RefreshTokenService.class);
        var bootstrap = mock(OfflineBootstrapController.class);
        var events = mock(BatchEventService.class);
        var reviews = mock(SelectionReviewService.class);
        var selections = mock(SelectionSessionService.class);
        var user = new User(); user.setId(7L); user.setFarmId(12L); user.setRole(Role.HANDLER);
        var batch = mock(BatchResponse.class); when(batch.id()).thenReturn(4L);
        var operationId = UUID.randomUUID();
        var event = mock(BatchEventResponse.class); when(event.operationId()).thenReturn(operationId);
        when(event.forRole(Role.HANDLER)).thenReturn(event);
        when(tokens.requireActiveBackgroundOwner("cookie", 7L, 12L)).thenReturn(user);
        var data = new OfflineBootstrapResponse(12L, 7L, "HANDLER", Instant.now(), List.of(batch), List.of(), List.of(), List.of(), Map.of(), Map.of(), Map.of(4L, List.of()), Map.of());
        when(bootstrap.bootstrap(any())).thenReturn(data);
        when(events.byOperationId(4L, 12L, operationId)).thenReturn(event);
        var review = mock(SelectionReviewPayload.class);
        when(reviews.preview(4L, 12L, null, null, null, false)).thenReturn(review);
        var result = new BackgroundSnapshotService(tokens, bootstrap, events, mock(FarmInputService.class), mock(DailyRecordService.class), mock(TaskService.class), reviews, selections, mock(CommandReceiptService.class)).load("cookie", 7L, 12L, new BackgroundSnapshotService.Descriptor(4L, operationId, "BATCH_EVENT", 9L));
        assertThat(result.workingSet().userId()).isEqualTo(7L);
        assertThat(result.workingSet().farmId()).isEqualTo(12L);
        assertThat(result.workingSet().events().get(4L)).containsExactly(event);
        assertThat(result.reviews().get(4L)).isSameAs(review);
        verify(bootstrap).bootstrap(argThat(principal -> principal.getId().equals(7L) && principal.getUser().getRole() == Role.HANDLER));
        verifyNoInteractions(selections);
    }

    @Test
    void rejectsWrongOwnerBeforeReadingSnapshot() {
        var tokens = mock(RefreshTokenService.class); var bootstrap = mock(OfflineBootstrapController.class);
        var events = mock(BatchEventService.class); var reviews = mock(SelectionReviewService.class); var selections = mock(SelectionSessionService.class);
        when(tokens.requireActiveBackgroundOwner("cookie", 7L, 12L)).thenThrow(new BadRequestException("wrong owner"));
        assertThatThrownBy(() -> new BackgroundSnapshotService(tokens, bootstrap, events, mock(FarmInputService.class), mock(DailyRecordService.class), mock(TaskService.class), reviews, selections, mock(CommandReceiptService.class)).load("cookie", 7L, 12L, new BackgroundSnapshotService.Descriptor(4L, UUID.randomUUID(), "BATCH_EVENT", 9L))).isInstanceOf(BadCredentialsException.class);
        verifyNoInteractions(bootstrap, events, reviews, selections);
    }
    @Test
    void restoresOlderInputAndMeasurementOutsideRecentWindows() {
        var tokens = mock(RefreshTokenService.class); var bootstrap = mock(OfflineBootstrapController.class);
        var events = mock(BatchEventService.class); var inputs = mock(FarmInputService.class);
        var records = mock(DailyRecordService.class); var tasks = mock(TaskService.class);
        var reviews = mock(SelectionReviewService.class); var selections = mock(SelectionSessionService.class);
        var user = new User(); user.setId(7L); user.setFarmId(12L); user.setRole(Role.HANDLER);
        var batch = mock(BatchResponse.class); when(batch.id()).thenReturn(4L);
        var overview = mock(com.poultryprophet.dashboard.dto.BatchOverviewResponse.class);
        when(overview.recentRecords()).thenReturn(List.of());
        var data = new OfflineBootstrapResponse(12L, 7L, "HANDLER", Instant.now(), List.of(batch), List.of(), List.of(), List.of(), Map.of(), Map.of(4L, overview), Map.of(4L, List.of()), Map.of(4L, List.of()));
        when(bootstrap.bootstrap(any())).thenReturn(data);
        var inputId = UUID.randomUUID();
        var input = mock(com.poultryprophet.input.dto.FarmInputLogResponse.class);
        when(input.operationId()).thenReturn(inputId); when(input.forRole(Role.HANDLER)).thenReturn(input);
        when(inputs.byOperationId(12L, 4L, inputId)).thenReturn(input);
        var measurement = mock(com.poultryprophet.record.dto.DailyRecordResponse.class);
        when(measurement.id()).thenReturn(9L); when(records.byId(4L, 12L, 9L)).thenReturn(measurement);
        when(reviews.preview(4L, 12L, null, null, null, false)).thenReturn(mock(SelectionReviewPayload.class));
        var service = new BackgroundSnapshotService(tokens, bootstrap, events, inputs, records, tasks, reviews, selections, mock(CommandReceiptService.class));
        var result = service.forUser(user, List.of(new BackgroundSnapshotService.Descriptor(4L, inputId, "FARM_INPUT", 8L),
                new BackgroundSnapshotService.Descriptor(4L, UUID.randomUUID(), "DAILY_RECORD", 9L)));
        assertThat(result.workingSet().inputs().get(4L)).containsExactly(input);
        assertThat(result.workingSet().overviews().get(4L).recentRecords()).containsExactly(measurement);
        verify(inputs).byOperationId(12L, 4L, inputId); verify(records).byId(4L, 12L, 9L);
    }

}

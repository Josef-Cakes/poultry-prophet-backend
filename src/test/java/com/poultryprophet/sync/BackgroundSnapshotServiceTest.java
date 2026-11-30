package com.poultryprophet.sync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.poultryprophet.alert.AlertRepository;
import com.poultryprophet.auth.RefreshTokenService;
import com.poultryprophet.common.BadRequestException;
import com.poultryprophet.common.NotFoundException;
import com.poultryprophet.common.PageResponse;
import com.poultryprophet.batch.BatchRepository;
import com.poultryprophet.batch.BatchService;
import com.poultryprophet.batch.BatchStatus;
import com.poultryprophet.batch.dto.BatchResponse;
import com.poultryprophet.dashboard.DashboardService;
import com.poultryprophet.dashboard.OverviewService;
import com.poultryprophet.dashboard.dto.BatchOverviewResponse;
import com.poultryprophet.event.BatchEventService;
import com.poultryprophet.input.FarmInputService;
import com.poultryprophet.inventory.InventoryService;
import com.poultryprophet.record.DailyRecordService;
import com.poultryprophet.security.CustomUserDetails;
import com.poultryprophet.task.TaskService;
import com.poultryprophet.task.dto.TaskResponse;
import com.poultryprophet.event.dto.BatchEventResponse;
import com.poultryprophet.selectionreview.SelectionReviewService;
import com.poultryprophet.selectionreview.SelectionReviewPayload;
import com.poultryprophet.selectionsession.SelectionSessionService;
import com.poultryprophet.user.Role;
import com.poultryprophet.user.User;
import com.poultryprophet.vaccination.VaccinationService;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import java.time.Instant;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BackgroundSnapshotServiceTest {
    @Test
    void optedInSnapshotReadsOnlyDistinctAffectedBatchesAndRetainsOlderEventProof() throws Exception {
        var batches = mock(BatchService.class);
        var batchRows = mock(BatchRepository.class);
        var alerts = mock(AlertRepository.class);
        var reviews = mock(SelectionReviewService.class);
        var inventory = mock(InventoryService.class);
        var tasks = mock(TaskService.class);
        var plans = mock(VaccinationService.class);
        var events = mock(BatchEventService.class);
        var inputs = mock(FarmInputService.class);
        var overviews = mock(OverviewService.class);
        var dashboard = new DashboardService(batchRows, batches, alerts, reviews, Clock.systemUTC());
        var bootstrap = new OfflineBootstrapController(batches, dashboard, inventory, tasks, plans, events, inputs, overviews);
        var snapshots = new BackgroundSnapshotService(mock(RefreshTokenService.class), bootstrap, events, inputs,
                mock(DailyRecordService.class), tasks, reviews, mock(SelectionSessionService.class), mock(CommandReceiptService.class));
        var controller = new OfflineReconciliationController(snapshots);
        var user = new User(); user.setId(7L); user.setFarmId(12L); user.setRole(Role.HANDLER);
        var batch = mock(BatchResponse.class);
        when(batch.id()).thenReturn(4L);
        when(batch.status()).thenReturn(BatchStatus.ACTIVE);
        when(overviews.getOverview(4L, 12L)).thenReturn(new BatchOverviewResponse(batch, null, List.of(), List.of()));
        when(inputs.page(12L, 4L, null, false, null, 0, 50))
                .thenReturn(new PageResponse<>(List.of(), 0, 50, 0, 0, false, false));
        var review = mock(SelectionReviewPayload.class);
        when(review.population()).thenReturn(mock(SelectionReviewPayload.PopulationSummary.class));
        when(review.batch()).thenReturn(mock(SelectionReviewPayload.BatchOverview.class));
        when(review.asOfDate()).thenReturn(LocalDate.of(2026, 12, 1));
        when(reviews.preview(4L, 12L, null, null, null, false)).thenReturn(review);
        var firstId = UUID.randomUUID();
        var secondId = UUID.randomUUID();
        var first = mock(BatchEventResponse.class);
        when(first.operationId()).thenReturn(firstId);
        when(first.forRole(Role.HANDLER)).thenReturn(first);
        var second = mock(BatchEventResponse.class);
        when(second.operationId()).thenReturn(secondId);
        when(second.forRole(Role.HANDLER)).thenReturn(second);
        when(events.recent(4L, 12L, 100)).thenReturn(List.of(first));
        when(events.byOperationId(4L, 12L, secondId)).thenReturn(second);
        var mapper = new ObjectMapper().findAndRegisterModules();
        var request = mapper.readValue("""
                {"scoped":true,"operations":[
                  {"batchId":4,"operationId":"%s","entityType":"BATCH_EVENT","serverId":8},
                  {"batchId":4,"operationId":"%s","entityType":"BATCH_EVENT","serverId":9}
                ]}
                """.formatted(firstId, secondId), OfflineReconciliationController.Request.class);

        var result = controller.snapshot(request, new CustomUserDetails(user));

        JsonNode scopedIds = mapper.<JsonNode>valueToTree(result).path("scopedBatchIds");
        assertThat(scopedIds).hasSize(1);
        assertThat(scopedIds.get(0).longValue()).isEqualTo(4L);
        assertThat(result.workingSet().batches()).containsExactly(batch);
        assertThat(result.workingSet().dashboard()).singleElement().satisfies(row -> assertThat(row.batch()).isSameAs(batch));
        assertThat(result.workingSet().events()).containsOnlyKeys(4L);
        assertThat(result.workingSet().events().get(4L)).containsExactly(first, second);
        assertThat(result.workingSet().inputs()).containsOnlyKeys(4L);
        assertThat(result.workingSet().overviews()).containsOnlyKeys(4L);
        assertThat(result.workingSet().vaccinationPlans()).containsOnlyKeys(4L);
        assertThat(result.reviews()).containsOnlyKeys(4L);
        assertThat(result.reviews().get(4L).finance()).isNull();
        verify(overviews).getOverview(4L, 12L);
        verify(reviews).preview(4L, 12L, null, null, null, false);
        verify(inventory).listProducts(12L, false);
        verify(tasks).offlineTasks(12L, 7L, false);
        verify(events).recent(4L, 12L, 100);
        verify(events).byOperationId(4L, 12L, secondId);
        verifyNoMoreInteractions(overviews, reviews, events);
        verifyNoInteractions(batchRows, batches, alerts);
    }

    @Test
    void omittedOrFalseScopeKeepsLegacyWorkingSetAndWireShape() throws Exception {
        var bootstrap = mock(OfflineBootstrapController.class);
        var user = new User(); user.setId(7L); user.setFarmId(12L); user.setRole(Role.HANDLER);
        var tasks = mock(TaskService.class);
        var task = mock(TaskResponse.class); when(task.id()).thenReturn(9L);
        var unrelatedBatch = mock(BatchResponse.class); when(unrelatedBatch.id()).thenReturn(4L);
        var full = new OfflineBootstrapResponse(12L, 7L, "HANDLER", Instant.now(), List.of(unrelatedBatch), List.of(),
                List.of(), List.of(task), Map.of(), Map.of(), Map.of(), Map.of());
        when(bootstrap.bootstrap(any())).thenReturn(full);
        var snapshots = new BackgroundSnapshotService(mock(RefreshTokenService.class), bootstrap,
                mock(BatchEventService.class), mock(FarmInputService.class), mock(DailyRecordService.class), tasks,
                mock(SelectionReviewService.class), mock(SelectionSessionService.class), mock(CommandReceiptService.class));
        var controller = new OfflineReconciliationController(snapshots);
        var mapper = new ObjectMapper().findAndRegisterModules();
        for (String property : List.of("", ",\"scoped\":false")) {
            var request = mapper.readValue("""
                    {"operations":[{"batchId":0,"operationId":"%s","entityType":"TASK_STATUS","serverId":9}]%s}
                    """.formatted(UUID.randomUUID(), property), OfflineReconciliationController.Request.class);
            var result = controller.snapshot(request, new CustomUserDetails(user));
            assertThat(result.workingSet().batches()).containsExactly(unrelatedBatch);
            assertThat(result.workingSet().tasks()).containsExactly(task);
            assertThat(mapper.<JsonNode>valueToTree(result).has("scopedBatchIds")).isFalse();
        }
        verify(bootstrap, times(2)).bootstrap(any());
        verifyNoMoreInteractions(bootstrap);
    }

    @Test
    void farmWideTaskHasAnEmptyScopeAndRetainsAuthorizedTaskAndTombstoneChecks() {
        var batches = mock(BatchService.class);
        var dashboard = mock(DashboardService.class);
        var overviews = mock(OverviewService.class);
        var reviews = mock(SelectionReviewService.class);
        var tasks = mock(TaskService.class);
        var receipts = mock(CommandReceiptService.class);
        var events = mock(BatchEventService.class);
        var inputs = mock(FarmInputService.class);
        var plans = mock(VaccinationService.class);
        var inventory = mock(InventoryService.class);
        var bootstrap = new OfflineBootstrapController(batches, dashboard, inventory, tasks, plans, events, inputs, overviews);
        var service = new BackgroundSnapshotService(mock(RefreshTokenService.class), bootstrap, events, inputs,
                mock(DailyRecordService.class), tasks, reviews, mock(SelectionSessionService.class), receipts);
        var user = new User(); user.setId(7L); user.setFarmId(12L); user.setRole(Role.HANDLER);
        var pending = mock(TaskResponse.class); when(pending.id()).thenReturn(11L);
        var operationId = UUID.randomUUID();
        when(tasks.offlineTasks(12L, 7L, false)).thenReturn(List.of(pending));
        when(tasks.deletedForSyncAcknowledgement(9L, 12L, 7L, false, 0L)).thenReturn(true);
        when(receipts.hasAppliedTaskReceipt(operationId, 12L, 7L, 9L)).thenReturn(true);
        var descriptor = new BackgroundSnapshotService.Descriptor(0L, operationId, "TASK_STATUS", 9L);

        var snapshot = service.forUser(user, List.of(descriptor), true);

        assertThat(snapshot.scopedBatchIds()).isEmpty();
        JsonNode scopedIds = new ObjectMapper().findAndRegisterModules().<JsonNode>valueToTree(snapshot).path("scopedBatchIds");
        assertThat(scopedIds.isArray()).isTrue();
        assertThat(scopedIds).isEmpty();
        assertThat(snapshot.workingSet().batches()).isEmpty();
        assertThat(snapshot.workingSet().dashboard()).isEmpty();
        assertThat(snapshot.workingSet().tasks()).containsExactly(pending);
        assertThat(snapshot.deletedTaskIds()).containsExactly(9L);
        verify(receipts).hasAppliedTaskReceipt(operationId, 12L, 7L, 9L);
        verify(inventory).listProducts(12L, false);
        verifyNoInteractions(batches, dashboard, overviews, reviews, events, inputs, plans);
    }

    @Test
    void scopedWorkingSetRejectsArchivedBatchBeforeReadingItsReviewOrHistories() {
        var batches = mock(BatchService.class);
        var overviews = mock(OverviewService.class);
        var events = mock(BatchEventService.class);
        var inputs = mock(FarmInputService.class);
        var user = new User(); user.setId(7L); user.setFarmId(12L); user.setRole(Role.HANDLER);
        var archived = mock(BatchResponse.class);
        when(archived.status()).thenReturn(BatchStatus.ARCHIVED);
        when(overviews.getOverview(4L, 12L)).thenReturn(new BatchOverviewResponse(archived, null, List.of(), List.of()));
        var controller = new OfflineBootstrapController(batches, mock(DashboardService.class), mock(InventoryService.class),
                mock(TaskService.class), mock(VaccinationService.class), events, inputs, overviews);

        assertThatThrownBy(() -> controller.bootstrapForBatches(new CustomUserDetails(user), List.of(4L),
                batchId -> { throw new AssertionError("read the archived batch review"); }))
                .isInstanceOf(NotFoundException.class);
        verifyNoInteractions(batches, events, inputs);
    }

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
        assertThat(new ObjectMapper().findAndRegisterModules().<JsonNode>valueToTree(result).has("scopedBatchIds")).isFalse();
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

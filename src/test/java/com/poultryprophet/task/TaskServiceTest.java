package com.poultryprophet.task;

import com.poultryprophet.batch.BatchService;
import com.poultryprophet.common.BadRequestException;
import com.poultryprophet.incubation.IncubationService;
import com.poultryprophet.task.dto.CreateTaskRequest;
import com.poultryprophet.task.dto.TaskResponse;
import com.poultryprophet.task.dto.HandlerTaskQueueSummary;
import com.poultryprophet.task.dto.UpdateTaskStatusRequest;
import com.poultryprophet.user.Role;
import com.poultryprophet.user.User;
import com.poultryprophet.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.List;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class TaskServiceTest {
    @Mock HandlerTaskRepository taskRepository;
    @Mock TaskStatusHistoryRepository historyRepository;
    @Mock BatchService batchService;
    @Mock IncubationService incubationService;
    @Mock UserRepository userRepository;

    private TaskService service;

    @BeforeEach
    void setUp() {
        service = new TaskService(taskRepository, historyRepository, batchService, incubationService,
                userRepository, Clock.fixed(Instant.parse("2026-10-23T00:00:00Z"), ZoneId.of("Asia/Manila")));
    }

    @Test
    void deletingAnOpenTaskKeepsAuditHistoryAndRejectsLaterCompletion() {
        HandlerTask task = new HandlerTask();
        task.setId(7L); task.setFarmId(1L); task.setAssignmentScope("FARM_TEAM"); task.setStatus(TaskStatus.TODO);
        when(taskRepository.findByIdAndFarmIdForUpdate(7L, 1L)).thenReturn(Optional.of(task));
        service.delete(7L, 1L, 10L);
        assertEquals(TaskStatus.CANCELLED, task.getStatus());
        assertEquals(10L, task.getDeletedBy());
        assertEquals(Instant.parse("2026-10-23T00:00:00Z"), task.getDeletedAt());
        var history = ArgumentCaptor.forClass(TaskStatusHistory.class);
        verify(historyRepository).save(history.capture());
        assertEquals(TaskStatus.TODO, history.getValue().getPreviousStatus());
        assertEquals(TaskStatus.CANCELLED, history.getValue().getStatus());
        assertThrows(com.poultryprophet.common.NotFoundException.class, () -> service.updateStatus(7L, 1L, 22L, false,
                new UpdateTaskStatusRequest(TaskStatus.COMPLETED, "late offline completion")));
    }

    @Test
    void managerCanCloseAnUnneededTaskAndRetryWithoutDuplicateHistory() {
        HandlerTask task = new HandlerTask();
        task.setId(8L); task.setFarmId(1L); task.setAssignmentScope("FARM_TEAM"); task.setStatus(TaskStatus.TODO);
        when(taskRepository.findByIdAndFarmIdForUpdate(8L, 1L)).thenReturn(Optional.of(task));
        when(taskRepository.save(any(HandlerTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        var request = new com.poultryprophet.task.dto.CancelTaskRequest("NO_LONGER_NEEDED", "Work finished another way", null, null);
        assertEquals("CANCELLED", service.close(8L, 1L, 10L, request).status());
        assertEquals("CANCELLED", service.close(8L, 1L, 10L, request).status());
        verify(historyRepository).save(any(TaskStatusHistory.class));
    }

    @Test
    void managerCannotCloseAnActiveVaccinationAsAnOrphan() {
        HandlerTask task = new HandlerTask();
        task.setId(9L); task.setFarmId(1L); task.setSourceId(3L); task.setSourceType("VACCINATION_PLAN"); task.setStatus(TaskStatus.TODO);
        when(taskRepository.findByIdAndFarmIdForUpdate(9L, 1L)).thenReturn(Optional.of(task));
        when(taskRepository.hasScheduledVaccination(1L, 9L, 3L)).thenReturn(true);
        assertThrows(com.poultryprophet.common.ConflictException.class, () -> service.close(9L, 1L, 10L,
                new com.poultryprophet.task.dto.CancelTaskRequest("SCHEDULE_CHANGED", null, null, null)));
    }

    @Test
    void createsFarmWideTaskWithoutAHandler() {
        when(taskRepository.save(any(HandlerTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        TaskResponse saved = service.create(1L, 10L,
                new CreateTaskRequest("Check waterers", null, null, null, null, null,
                        TaskPriority.NORMAL, TaskAssignmentMode.ALL_HANDLERS));

        assertEquals("FARM_TEAM", saved.assignmentScope());
        assertNull(saved.assignedHandlerId());
    }

    @Test
    void createsBatchTeamTaskWithoutAHandler() {
        when(taskRepository.save(any(HandlerTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        TaskResponse saved = service.create(1L, 10L,
                new CreateTaskRequest("Inspect batch", null, 22L, null, null, null,
                        TaskPriority.NORMAL, TaskAssignmentMode.ALL_HANDLERS));

        assertEquals("BATCH_TEAM", saved.assignmentScope());
        assertNull(saved.assignedHandlerId());
    }

    @Test
    void requiresHandlerForSpecificAssignment() {
        assertThrows(BadRequestException.class, () -> service.create(1L, 10L,
                new CreateTaskRequest("Private task", null, null, null, null, null,
                        TaskPriority.NORMAL, TaskAssignmentMode.SPECIFIC_HANDLER)));
    }

    @Test
    void preventsManagerFromCompletingThroughNormalStatusRoute() {
        HandlerTask task = new HandlerTask();
        task.setId(7L);
        task.setFarmId(1L);
        task.setAssignedHandlerId(22L);
        task.setAssignmentScope("HANDLER");
        task.setStatus(TaskStatus.TODO);
        when(taskRepository.findByIdAndFarmIdForUpdate(7L, 1L)).thenReturn(Optional.of(task));

        assertThrows(BadRequestException.class, () -> service.updateStatus(7L, 1L, 10L, true,
                new UpdateTaskStatusRequest(TaskStatus.COMPLETED, null)));
    }

    @Test
    void allowsManagerToCompleteAReviewFollowUp() {
        HandlerTask task = new HandlerTask();
        task.setId(7L); task.setFarmId(1L); task.setAssignmentScope("BATCH_TEAM");
        task.setSourceType("SELECTION_REVIEW_FOLLOWUP"); task.setStatus(TaskStatus.TODO);
        when(taskRepository.findByIdAndFarmIdForUpdate(7L, 1L)).thenReturn(Optional.of(task));
        when(taskRepository.save(any(HandlerTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        TaskResponse result = service.updateStatus(7L, 1L, 10L, true,
                new UpdateTaskStatusRequest(TaskStatus.COMPLETED, null));
        assertEquals("COMPLETED", result.status());
        assertEquals(10L, result.completedBy());
    }

    @Test
    void allowsHandlerToCompleteATeamReviewFollowUp() {
        HandlerTask task = new HandlerTask();
        task.setId(7L); task.setFarmId(1L); task.setAssignmentScope("BATCH_TEAM");
        task.setSourceType("SELECTION_REVIEW_FOLLOWUP"); task.setStatus(TaskStatus.TODO);
        when(taskRepository.findByIdAndFarmIdForUpdate(7L, 1L)).thenReturn(Optional.of(task));
        when(taskRepository.save(any(HandlerTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        TaskResponse result = service.updateStatus(7L, 1L, 22L, false,
                new UpdateTaskStatusRequest(TaskStatus.COMPLETED, null));
        assertEquals("COMPLETED", result.status());
        assertEquals(22L, result.completedBy());
    }

    @Test
    void reschedulesTheExistingOpenFollowUpInsteadOfCreatingAnother() {
        HandlerTask task = new HandlerTask();
        task.setId(7L); task.setFarmId(1L); task.setBatchId(22L);
        task.setSourceType("SELECTION_REVIEW_FOLLOWUP"); task.setStatus(TaskStatus.TODO);
        task.setDueAt(Instant.parse("2026-10-24T15:59:59Z"));
        when(taskRepository.findFirstByFarmIdAndBatchIdAndSourceTypeAndStatusInOrderByIdAsc(
                org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.eq(22L),
                org.mockito.ArgumentMatchers.eq("SELECTION_REVIEW_FOLLOWUP"), any())).thenReturn(Optional.of(task));
        when(taskRepository.findByIdAndFarmIdForUpdate(7L, 1L)).thenReturn(Optional.of(task));
        when(taskRepository.save(any(HandlerTask.class))).thenAnswer(invocation -> invocation.getArgument(0));
        service.scheduleReviewFollowUp(1L, 22L, 10L, 44L, java.time.LocalDate.of(2026, 10, 30), ZoneId.of("Asia/Manila"));
        assertEquals(Instant.parse("2026-10-30T15:59:59Z"), task.getDueAt());
        assertEquals(44L, task.getSourceId());
        verify(taskRepository).save(task);
        verify(historyRepository).save(any());
    }

    @Test
    void createsATeamFollowUpWhenNoneIsOpen() {
        when(taskRepository.save(any(HandlerTask.class))).thenAnswer(invocation -> {
            HandlerTask saved = invocation.getArgument(0); saved.setId(77L); return saved;
        });
        service.scheduleReviewFollowUp(1L, 22L, 10L, 44L, java.time.LocalDate.of(2026, 10, 30), ZoneId.of("Asia/Manila"));
        ArgumentCaptor<HandlerTask> capture = ArgumentCaptor.forClass(HandlerTask.class);
        verify(taskRepository).save(capture.capture());
        assertEquals("BATCH_TEAM", capture.getValue().getAssignmentScope());
        assertEquals("SELECTION_REVIEW_FOLLOWUP", capture.getValue().getSourceType());
        assertEquals(44L, capture.getValue().getSourceId());
        assertEquals(Instant.parse("2026-10-30T15:59:59Z"), capture.getValue().getDueAt());
        verify(historyRepository).save(any());
    }

    @Test
    void handlerCannotCancelOrReopenTerminalTask() {
        HandlerTask task = new HandlerTask();
        task.setId(7L);
        task.setFarmId(1L);
        task.setAssignedHandlerId(22L);
        task.setAssignmentScope("HANDLER");
        task.setStatus(TaskStatus.TODO);
        when(taskRepository.findByIdAndFarmIdForUpdate(7L, 1L)).thenReturn(Optional.of(task));

        assertThrows(BadRequestException.class, () -> service.updateStatus(7L, 1L, 22L, false,
                new UpdateTaskStatusRequest(TaskStatus.CANCELLED, null)));
        task.setStatus(TaskStatus.COMPLETED);
        assertThrows(BadRequestException.class, () -> service.updateStatus(7L, 1L, 22L, false,
                new UpdateTaskStatusRequest(TaskStatus.IN_PROGRESS, null)));
    }

    @Test
    void createsHandlerQueueSummaryFromSeparateNowAndUpcomingCounts() {
        HandlerTaskQueueSummary expected = new HandlerTaskQueueSummary(2, 3, 4, 1);
        when(taskRepository.count(org.mockito.ArgumentMatchers.<Specification<HandlerTask>>any())).thenReturn(2L, 3L, 4L, 1L);

        HandlerTaskQueueSummary actual = service.handlerQueueSummary(1L, 22L);

        assertEquals(expected, actual);
        verify(taskRepository, org.mockito.Mockito.times(4)).count(org.mockito.ArgumentMatchers.<Specification<HandlerTask>>any());
    }

    @Test
    void paginatedHandlerQueueDoesNotUseUnsupportedSpringDataNullPrecedence() {
        when(taskRepository.findAll(org.mockito.ArgumentMatchers.<Specification<HandlerTask>>any(),
                org.mockito.ArgumentMatchers.any(Pageable.class))).thenReturn(Page.empty());

        service.handlerQueue(1L, 22L, HandlerTaskQueueBucket.NOW, 0, 10);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(taskRepository).findAll(org.mockito.ArgumentMatchers.<Specification<HandlerTask>>any(), pageable.capture());
        assertTrue(pageable.getValue().getSort().isUnsorted(),
                "Task ordering is applied through Criteria CASE expressions, not Sort.nullsLast()");
    }
}

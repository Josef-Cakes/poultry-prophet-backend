package com.poultryprophet.sync;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.poultryprophet.auth.RefreshTokenService;
import com.poultryprophet.common.BadRequestException;
import com.poultryprophet.dashboard.dto.BatchOverviewResponse;
import com.poultryprophet.event.BatchEventService;
import com.poultryprophet.event.dto.BatchEventResponse;
import com.poultryprophet.input.FarmInputService;
import com.poultryprophet.input.dto.FarmInputLogResponse;
import com.poultryprophet.record.DailyRecordService;
import com.poultryprophet.record.dto.DailyRecordResponse;
import com.poultryprophet.security.CustomUserDetails;
import com.poultryprophet.selectionreview.SelectionReviewPayload;
import com.poultryprophet.selectionreview.SelectionReviewService;
import com.poultryprophet.selectionsession.SelectionSessionService;
import com.poultryprophet.selectionsession.SelectionSessionResponse;
import com.poultryprophet.task.TaskService;
import com.poultryprophet.task.dto.TaskResponse;
import com.poultryprophet.user.Role;
import com.poultryprophet.user.User;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongFunction;

/** Produces one consistent, role-scoped working set after command acknowledgement. */
@Service
public class BackgroundSnapshotService {
    private static final Set<String> TYPES = Set.of("BATCH_EVENT", "FARM_INPUT", "TASK_STATUS", "DAILY_RECORD", "VACCINATION_PLAN", "VACCINATION_SCHEDULE", "SEX_COMPOSITION", "SELECTION_SESSION", "SELECTION_SESSION_UPDATE");
    private final RefreshTokenService tokens;
    private final OfflineBootstrapController bootstrap;
    private final BatchEventService events;
    private final FarmInputService inputs;
    private final DailyRecordService records;
    private final TaskService tasks;
    private final CommandReceiptService receipts;
    private final SelectionReviewService reviews;
    private final SelectionSessionService selections;

    public BackgroundSnapshotService(RefreshTokenService tokens, OfflineBootstrapController bootstrap, BatchEventService events,
                                     FarmInputService inputs, DailyRecordService records, TaskService tasks,
                                     SelectionReviewService reviews, SelectionSessionService selections, CommandReceiptService receipts) {
        this.tokens = tokens; this.bootstrap = bootstrap; this.events = events; this.inputs = inputs;
        this.records = records; this.tasks = tasks; this.reviews = reviews; this.selections = selections; this.receipts = receipts;
    }

    public record Descriptor(@NotNull @Min(0) Long batchId, @NotNull UUID operationId,
                             @NotBlank String entityType, Long serverId) {}
    public record Snapshot(OfflineBootstrapResponse workingSet, Map<Long, SelectionReviewPayload> reviews,
                           Map<Long, List<SelectionSessionResponse>> sessions, List<Long> deletedTaskIds,
                           @JsonInclude(JsonInclude.Include.NON_NULL) List<Long> scopedBatchIds) {}

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public Snapshot load(String credential, Long userId, Long farmId, Descriptor descriptor) {
        User user;
        try { user = tokens.requireActiveBackgroundOwner(credential, userId, farmId); }
        catch (BadRequestException ex) { throw new BadCredentialsException("Sign in again to sync records."); }
        return assemble(user, List.of(descriptor), false);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Snapshot forUser(User user, List<Descriptor> descriptors) {
        return assemble(user, descriptors, false);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Snapshot forUser(User user, List<Descriptor> descriptors, boolean scoped) {
        return assemble(user, descriptors, scoped);
    }

    private Snapshot assemble(User user, List<Descriptor> descriptors, boolean scoped) {
        if (user == null || user.getId() == null || user.getFarmId() == null || descriptors == null || descriptors.isEmpty() || descriptors.size() > 25)
            throw new BadRequestException("Invalid snapshot request.");
        for (var descriptor : descriptors) {
            if (descriptor == null || descriptor.operationId() == null || descriptor.batchId() == null || descriptor.batchId() < 0
                    || !TYPES.contains(descriptor.entityType()) || (descriptor.batchId() == 0 && !"TASK_STATUS".equals(descriptor.entityType())))
                throw new BadRequestException("Invalid snapshot request.");
        }
        Long farmId = user.getFarmId(); boolean manager = user.getRole() == Role.MANAGER;
        var principal = new CustomUserDetails(user);
        var reviewMap = new LinkedHashMap<Long, SelectionReviewPayload>();
        LongFunction<SelectionReviewPayload> reviewForBatch = batchId -> reviewMap.computeIfAbsent(batchId,
                key -> reviews.preview(key, farmId, null, null, null, manager));
        List<Long> scopedBatchIds = scoped
                ? descriptors.stream().map(Descriptor::batchId).filter(batchId -> batchId > 0).distinct().toList()
                : null;
        var data = scoped ? bootstrap.bootstrapForBatches(principal, scopedBatchIds, reviewForBatch)
                : bootstrap.bootstrap(principal);
        var eventMap = new LinkedHashMap<Long, List<BatchEventResponse>>(data.events());
        var inputMap = new LinkedHashMap<Long, List<FarmInputLogResponse>>(data.inputs());
        var overviewMap = new LinkedHashMap<Long, BatchOverviewResponse>(data.overviews());
        var taskList = new ArrayList<TaskResponse>(data.tasks());
        var deletedTaskIds = new java.util.LinkedHashSet<Long>();
        var sessionMap = new LinkedHashMap<Long, List<SelectionSessionResponse>>();
        for (var descriptor : descriptors) {
            Long batchId = descriptor.batchId(); UUID operationId = descriptor.operationId(); String entityType = descriptor.entityType();
            if ("BATCH_EVENT".equals(entityType)) {
                var recent = new ArrayList<>(eventMap.getOrDefault(batchId, List.of()));
                if (recent.stream().noneMatch(event -> operationId.equals(event.operationId()))) recent.add(events.byOperationId(batchId, farmId, operationId).forRole(user.getRole()));
                eventMap.put(batchId, recent);
            }
            if ("FARM_INPUT".equals(entityType)) {
                var recent = new ArrayList<>(inputMap.getOrDefault(batchId, List.of()));
                if (recent.stream().noneMatch(input -> operationId.equals(input.operationId()))) recent.add(inputs.byOperationId(farmId, batchId, operationId).forRole(user.getRole()));
                inputMap.put(batchId, recent);
            }
            if ("DAILY_RECORD".equals(entityType)) {
                if (descriptor.serverId() == null || descriptor.serverId() <= 0) throw new BadRequestException("Measurement identifier is required.");
                var overview = overviewMap.get(batchId);
                if (overview == null) throw new BadRequestException("Batch overview is unavailable.");
                var recent = new ArrayList<DailyRecordResponse>(overview.recentRecords());
                if (recent.stream().noneMatch(record -> descriptor.serverId().equals(record.id()))) recent.add(records.byId(batchId, farmId, descriptor.serverId()));
                overviewMap.put(batchId, new BatchOverviewResponse(overview.batch(), overview.latestIndicator(), recent, overview.activeAlerts()));
            }
            if ("TASK_STATUS".equals(entityType)) {
                Long taskId = descriptor.serverId();
                if (taskId == null || taskId <= 0) throw new BadRequestException("Task identifier is required.");
                if (taskList.stream().noneMatch(task -> taskId.equals(task.id()))) {
                    if (tasks.deletedForSyncAcknowledgement(taskId, farmId, user.getId(), manager, batchId)) {
                        if (!receipts.hasAppliedTaskReceipt(operationId, farmId, user.getId(), taskId))
                            throw new com.poultryprophet.common.NotFoundException("Task acknowledgement not found");
                        deletedTaskIds.add(taskId);
                    } else {
                        taskList.add(tasks.get(taskId, farmId, user.getId(), manager));
                    }
                }
            }
            if (batchId > 0 && data.batches().stream().anyMatch(batch -> batch.id().equals(batchId))) {
                reviewForBatch.apply(batchId);
            }
            if ("SELECTION_SESSION".equals(entityType) || "SELECTION_SESSION_UPDATE".equals(entityType)) {
                if (!manager) throw new BadCredentialsException("Manager access is required.");
                sessionMap.computeIfAbsent(batchId, key -> selections.list(key, farmId));
            }
        }
        data = new OfflineBootstrapResponse(data.farmId(), data.userId(), data.role(), data.generatedAt(), data.batches(), data.dashboard(),
                data.products(), List.copyOf(taskList), data.vaccinationPlans(), overviewMap, eventMap, inputMap);
        return new Snapshot(data, reviewMap, sessionMap, List.copyOf(deletedTaskIds), scopedBatchIds);
    }
}

package com.poultryprophet.task;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import java.util.List;
import java.util.Optional;
import java.time.Instant;

public interface HandlerTaskRepository extends JpaRepository<HandlerTask, Long>, JpaSpecificationExecutor<HandlerTask> {
    @org.springframework.data.jpa.repository.Query("select t from HandlerTask t where t.farmId = :farmId and t.deletedAt is null order by t.dueAt asc, t.createdAt desc")
    List<HandlerTask> findByFarmIdOrderByDueAtAscCreatedAtDesc(Long farmId);
    List<HandlerTask> findByFarmIdAndAssignedHandlerIdOrderByDueAtAscCreatedAtDesc(Long farmId, Long handlerId);
    @org.springframework.data.jpa.repository.Query("select t from HandlerTask t where t.farmId = :farmId and t.deletedAt is null and (t.assignedHandlerId = :handlerId or t.assignmentScope in ('BATCH_TEAM','FARM_TEAM')) and (t.visibleFrom is null or t.visibleFrom <= :now) order by t.dueAt asc nulls last, t.createdAt desc")
    List<HandlerTask> findVisibleToHandler(Long farmId, Long handlerId, Instant now);
    Optional<HandlerTask> findByIdAndFarmId(Long id, Long farmId);
    Optional<HandlerTask> findFirstByFarmIdAndBatchIdAndSourceTypeAndStatusInOrderByIdAsc(
            Long farmId, Long batchId, String sourceType, java.util.Collection<TaskStatus> statuses);
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select t from HandlerTask t where t.id = :id and t.farmId = :farmId")
    Optional<HandlerTask> findByIdAndFarmIdForUpdate(Long id, Long farmId);
    @org.springframework.data.jpa.repository.Query("select (count(p) > 0) from BatchVaccinationPlanItem p where p.farmId = :farmId and (p.taskId = :taskId or p.id = :planId) and p.status = 'SCHEDULED'")
    boolean hasScheduledVaccination(Long farmId, Long taskId, Long planId);
}

package com.poultryprophet.event;

import com.poultryprophet.batch.Batch;
import com.poultryprophet.batch.BatchRepository;
import com.poultryprophet.batch.BatchService;
import com.poultryprophet.common.BadRequestException;
import com.poultryprophet.common.ConflictException;
import com.poultryprophet.common.DateValidationService;
import com.poultryprophet.event.dto.CreateBatchEventRequest;
import com.poultryprophet.population.PopulationProjection;
import com.poultryprophet.population.PopulationProjectionService;
import com.poultryprophet.record.DailyRecord;
import com.poultryprophet.record.DailyRecordRepository;
import com.poultryprophet.record.event.RecordCreatedEvent;
import com.poultryprophet.sexcomposition.SexCompositionProjectionService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * The single write path for population-affecting events. Batch events are authoritative; daily
 * records only mirror confirmed health-death totals for analytics and display. Existing legacy
 * MORTALITY rows are intentionally not rewritten by this service.
 */
@Service
public class MortalityAccountingService {

    private final BatchService batchService;
    private final BatchRepository batchRepository;
    private final BatchEventRepository eventRepository;
    private final DailyRecordRepository recordRepository;
    private final ApplicationEventPublisher publisher;
    private final DateValidationService dateValidation;
    private final PopulationProjectionService populationProjectionService;
    private final SexCompositionProjectionService sexCompositionProjectionService;

    public MortalityAccountingService(BatchService batchService,
                                      BatchRepository batchRepository,
                                      BatchEventRepository eventRepository,
                                      DailyRecordRepository recordRepository,
                                      ApplicationEventPublisher publisher,
                                      DateValidationService dateValidation,
                                      PopulationProjectionService populationProjectionService,
                                      SexCompositionProjectionService sexCompositionProjectionService) {
        this.batchService = batchService;
        this.batchRepository = batchRepository;
        this.eventRepository = eventRepository;
        this.recordRepository = recordRepository;
        this.publisher = publisher;
        this.dateValidation = dateValidation;
        this.populationProjectionService = populationProjectionService;
        this.sexCompositionProjectionService = sexCompositionProjectionService;
    }

    @Transactional
    public MortalityAccountingResult record(Long batchId, Long farmId, Long handlerId,
                                            CreateBatchEventRequest request) {
        if (!request.eventType().isPopulationLedgerEvent()) {
            throw new BadRequestException("This event does not affect the population ledger");
        }
        return recordPopulationEvent(batchId, farmId, handlerId, request);
    }

    @Transactional
    public MortalityAccountingResult recordPopulationEvent(Long batchId, Long farmId, Long handlerId,
                                                            CreateBatchEventRequest request) {
        EventType type = normalize(request.eventType());
        validateSalePayload(type, request.saleDetails());
        LocalDate date = dateValidation.resolve(request.eventDate());
        Batch batch = batchService.requireBatchForUpdate(batchId, farmId);
        batchService.ensureWritable(batch);

        int delta;
        try {
            delta = type.populationDelta(request.affectedCount(), request.populationDelta());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(ex.getMessage());
        }

        if (request.operationId() != null) {
            BatchEvent existing = eventRepository.findByOperationId(request.operationId()).orElse(null);
            if (existing != null) {
                // Existing legacy retries still succeed without revalidating historical data.
                // Structured retries must agree with the saved display text.
                if (type == EventType.HEALTH_DEATH && request.deathObservation() != null) {
                    validateDeathObservation(request);
                }
                if (!batchId.equals(existing.getBatchId())
                        || (existing.reportedType() != null && existing.reportedType() != type)
                        || (existing.getEventDate() != null && !java.util.Objects.equals(existing.getEventDate(), date))
                        || existing.getAffectedCount() != request.affectedCount()
                        || !java.util.Objects.equals(existing.getSeverityLabel(), request.severityLabel())
                        || !java.util.Objects.equals(existing.getPopulationDelta(), delta)
                        || !java.util.Objects.equals(existing.getMaleDelta(), maleDelta(request))
                        || !java.util.Objects.equals(existing.getFemaleDelta(), femaleDelta(request))
                        || !java.util.Objects.equals(existing.getUnclassifiedDelta(), unclassifiedDelta(request))
                        || !java.util.Objects.equals(existing.getOccurredAt(), request.occurredAt())
                        || !sameSale(existing, request.saleDetails())
                        || (existing.reportedTitle() != null && !java.util.Objects.equals(existing.reportedTitle(), request.title()))
                        || ((request.deathObservation() != null || existing.getDetails() != null)
                            && !java.util.Objects.equals(existing.getDetails(), request.details()))
                        || (existing.getTags() != null && !java.util.Objects.equals(existing.getTags(), request.tags()))) {
                    throw new ConflictException("operationId has already been used for a different population event");
                }
                return new MortalityAccountingResult(existing, batch.getCurrentPopulation());
            }
        }

        validate(batch, date, request.affectedCount(), delta, type);
        if (type == EventType.HEALTH_DEATH) validateDeathObservation(request);

        BatchEvent event = new BatchEvent();
        event.setBatchId(batchId);
        event.setHandlerId(handlerId);
        event.setOperationId(request.operationId() != null ? request.operationId() : UUID.randomUUID());
        event.setEventDate(date);
        event.setEventType(type);
        event.setSeverityLabel(request.severityLabel());
        event.setAffectedCount(request.affectedCount());
        event.setPopulationDelta(delta);
        applySexAllocation(batch, farmId, date, type, delta, request, event);
        event.setTitle(request.title());
        event.setDetails(request.details());
        event.setTags(request.tags());
        event.setOccurredAt(request.occurredAt());
        applySaleDetails(event, request.saleDetails());

        validateChronologicalProjection(batch, date, event);

        return persistCanonicalEvent(batch, date, event, delta);
    }

    /** Validate what was recorded without treating the handler's observation as a diagnosis. */
    private void validateDeathObservation(CreateBatchEventRequest request) {
        String details = request.details();
        String observation = request.deathObservation();
        String signs = request.deathSigns();
        if (observation == null) {
            if (signs != null && !signs.isBlank()) {
                throw new BadRequestException("Choose what was observed for this health-related death");
            }
            if (details == null || details.isBlank()) {
                throw new BadRequestException("Record what was observed or that it is unknown");
            }
            // Older clients send an observation in details. A newline may introduce optional
            // notes, so it cannot be used to disguise an empty 'Signs noticed:' value.
            String firstLine = details.stripLeading().split("\\R", 2)[0];
            if (firstLine.matches("(?i)^signs\\s+noticed\\s*:.*")
                    && firstLine.replaceFirst("(?i)^signs\\s+noticed\\s*:", "").isBlank()) {
                throw new BadRequestException("Describe the signs noticed");
            }
            return;
        }
        String expected;
        switch (observation) {
            case "SIGNS" -> {
                if (signs == null || signs.isBlank() || signs.split("\\R", 2)[0].isBlank()) {
                    throw new BadRequestException("Describe the signs noticed");
                }
                expected = "Signs noticed: " + signs.strip();
            }
            case "NO_SIGNS" -> {
                if (signs != null && !signs.isBlank()) throw new BadRequestException("Signs do not match the observation choice");
                expected = "No signs noticed.";
            }
            case "UNKNOWN" -> {
                if (signs != null && !signs.isBlank()) throw new BadRequestException("Signs do not match the observation choice");
                expected = "Signs not observed / unknown.";
            }
            default -> throw new BadRequestException("Choose a valid death observation");
        }
        if (details == null || !(details.equals(expected) || details.startsWith(expected + "\n"))) {
            throw new BadRequestException("Recorded details do not match the death observation");
        }
    }

    /**
     * Imports the legacy cumulative Daily Vitals mortality field when explicitly enabled for an
     * owner-reviewed repair. Normal record writes do not call this method in production.
     */
    @Transactional
    public int reconcileLegacyMortality(Long batchId, Long farmId, Long handlerId,
                                        LocalDate date, Integer requestedMortalityCount) {
        Batch batch = batchService.requireBatchForUpdate(batchId, farmId);
        batchService.ensureWritable(batch);
        LocalDate selectedDate = dateValidation.resolve(date);
        dateValidation.validate(selectedDate, batch.getHatchDate());
        DailyRecord existingRecord = recordRepository.findByBatchIdAndRecordDate(batchId, selectedDate)
                .orElse(null);
        int eventTotal = healthDeathsForDate(batchId, selectedDate);

        if (requestedMortalityCount != null && requestedMortalityCount < 0) {
            throw new BadRequestException("Mortality count cannot be negative");
        }

        // A null value is the new client contract. If the row predates canonical events, use its
        // old value once as migration input; after events exist, the event total always wins.
        int legacyTarget = requestedMortalityCount != null
                ? requestedMortalityCount
                : eventTotal == 0 && existingRecord != null
                    ? existingRecord.getMortalityCount()
                    : eventTotal;
        int missing = Math.max(0, legacyTarget - eventTotal);

        if (missing > 0) {
            validate(batch, selectedDate, missing, -missing, EventType.HEALTH_DEATH);
            CreateBatchEventRequest importedRequest = new CreateBatchEventRequest(
                    selectedDate,
                    EventType.HEALTH_DEATH,
                    "Daily Vitals health-death import",
                    "LEGACY_IMPORT",
                    missing,
                    "Imported from the legacy Daily Vitals mortality field; review its category.",
                    null,
                    UUID.nameUUIDFromBytes(("legacy-daily:" + batchId + ":" + selectedDate + ":" + missing)
                            .getBytes(StandardCharsets.UTF_8)),
                    null);
            persistCanonicalEvent(batch, selectedDate, fromRequest(handlerId, batchId, importedRequest), -missing);
            eventTotal += missing;
        }

        syncDailyRecord(selectedDate, batchId, eventTotal);
        return eventTotal;
    }

    private MortalityAccountingResult persistCanonicalEvent(Batch batch, LocalDate date,
                                                              BatchEvent event, int delta) {
        BatchEvent saved = eventRepository.save(event);
        int remainingPopulation = Math.toIntExact((long) batch.getCurrentPopulation() + delta);
        batch.setCurrentPopulation(remainingPopulation);
        LocalDate end = dateValidation.today();
        if (end == null || end.isBefore(date)) end = date;
        List<BatchEvent> following = eventRepository
                .findByBatchIdAndEventDateBetweenOrderByEventDateAscCreatedAtAsc(batch.getId(), date, end)
                .stream().filter(other -> other != saved && (saved.getId() == null || !saved.getId().equals(other.getId())))
                .filter(other -> other.getEventDate().isAfter(date)
                        || (other.getEventDate().equals(date) && other.getCreatedAt() != null
                            && saved.getCreatedAt() != null && other.getCreatedAt().isAfter(saved.getCreatedAt())))
                .toList();
        long laterDelta = following.stream().mapToLong(populationProjectionService::effectiveDelta).sum();
        saved.setPopulationAfter(Math.toIntExact((long) remainingPopulation - laterDelta));
        for (BatchEvent later : following) {
            if (later.getPopulationAfter() != null) {
                later.setPopulationAfter(Math.toIntExact((long) later.getPopulationAfter() + delta));
            }
        }
        batchRepository.save(batch);

        if (event.getEventType().isHealthMortality()) {
            int totalForDate = healthDeathsForDate(batch.getId(), date);
            syncDailyRecord(date, batch.getId(), totalForDate);
        }

        if (event.getEventType().isDeathEvent()) {
            publisher.publishEvent(new MortalityRecordedEvent(
                    saved.getId(), batch.getId(), event.getHandlerId(), date,
                    event.getEventType(), event.getAffectedCount(), remainingPopulation, event.getTitle()));
        }
        return new MortalityAccountingResult(saved, remainingPopulation);
    }

    void onDeathCauseChanged(BatchEvent event, EventType previousType) {
        if (event.getEventType().isHealthMortality() != previousType.isHealthMortality()) {
            syncDailyRecord(event.getEventDate(), event.getBatchId(),
                    healthDeathsForDate(event.getBatchId(), event.getEventDate()));
        }
        publisher.publishEvent(new DeathCauseChangedEvent(event.getId(), event.getEventType(), event.getTitle()));
    }

    private void syncDailyRecord(LocalDate date, Long batchId, int totalMortality) {
        recordRepository.findByBatchIdAndRecordDate(batchId, date).ifPresent(record -> {
            if (record.getMortalityCount() != totalMortality) {
                record.setMortalityCount(totalMortality);
                record.setUpdatedAt(Instant.now());
                DailyRecord persisted = recordRepository.save(record);
                publisher.publishEvent(new RecordCreatedEvent(persisted.getId(), batchId));
            }
        });
    }

    public int healthDeathsForDate(Long batchId, LocalDate date) {
        return Math.toIntExact(eventRepository
                .sumAffectedCountByBatchIdAndEventDateAndEventType(batchId, date, EventType.HEALTH_DEATH));
    }

    private void validate(Batch batch, LocalDate date, int affectedCount, int delta, EventType type) {
        dateValidation.validate(date, batch.getHatchDate());
        if (affectedCount < 1 && type != EventType.COUNT_CORRECTION) {
            throw new BadRequestException("Population event count must be at least 1");
        }
        if (type == EventType.COUNT_CORRECTION && delta == 0) {
            throw new BadRequestException("A count correction must change the population");
        }
        long resultingPopulation = (long) batch.getCurrentPopulation() + delta;
        if (resultingPopulation < 0) {
            throw new BadRequestException("This event would make the population negative; current alive: "
                    + batch.getCurrentPopulation());
        }
        if (resultingPopulation > Integer.MAX_VALUE) {
            throw new BadRequestException("This event would exceed the maximum supported population");
        }
    }

    /**
     * A backdated event must be safe at every chronological point, not merely against the count
     * currently stored on the batch row. This protects the append-only ledger from creating a
     * temporary negative balance that a later event happens to hide.
     */
    private void validateChronologicalProjection(Batch batch, LocalDate date, BatchEvent candidate) {
        LocalDate projectionEnd = dateValidation.today();
        if (projectionEnd == null || projectionEnd.isBefore(date)) projectionEnd = date;
        List<BatchEvent> existing = eventRepository
                .findByBatchIdAndEventDateBetweenOrderByEventDateAscCreatedAtAsc(
                        batch.getId(), batch.getHatchDate(), projectionEnd);
        PopulationProjection existingProjection = populationProjectionService.project(
                batch, existing, projectionEnd, ZoneId.of("Asia/Manila"));
        if (existingProjection.reconciliationRequired()) {
            throw new BadRequestException("This batch needs population reconciliation before new events can sync: "
                    + existingProjection.reconciliationMessage());
        }

        List<BatchEvent> withCandidate = new ArrayList<>(existing);
        withCandidate.add(candidate);
        PopulationProjection projection = populationProjectionService.projectLedger(
                batch, withCandidate, projectionEnd, ZoneId.of("Asia/Manila"));
        if (projection.reconciliationRequired()) {
            throw new BadRequestException("This event would create an invalid chronological population ledger: "
                    + projection.reconciliationMessage());
        }
    }

    private EventType normalize(EventType type) {
        return type == EventType.MORTALITY ? EventType.HEALTH_DEATH : type;
    }

    private BatchEvent fromRequest(Long handlerId, Long batchId, CreateBatchEventRequest request) {
        BatchEvent event = new BatchEvent();
        event.setBatchId(batchId);
        event.setHandlerId(handlerId);
        event.setOperationId(request.operationId());
        event.setEventDate(request.eventDate());
        event.setEventType(normalize(request.eventType()));
        event.setSeverityLabel(request.severityLabel());
        event.setAffectedCount(request.affectedCount());
        event.setPopulationDelta(-request.affectedCount());
        event.setMaleDelta(maleDelta(request));
        event.setFemaleDelta(femaleDelta(request));
        event.setUnclassifiedDelta(unclassifiedDelta(request));
        event.setTitle(request.title());
        event.setDetails(request.details());
        event.setTags(request.tags());
        event.setSalePurpose(SalePurposeParser.parse(request.eventType(), request.tags()));
        event.setOccurredAt(request.occurredAt());
        applySaleDetails(event, request.saleDetails());
        return event;
    }

    private boolean sameSale(BatchEvent existing, CreateBatchEventRequest.SaleDetails sale) {
        if (sale == null) return existing.getSaleAmount() == null;
        return (existing.getSaleAmount() == null ? sale.amount() == null
                    : sale.amount() != null && existing.getSaleAmount().compareTo(sale.amount()) == 0)
                && java.util.Objects.equals(existing.getSaleCurrency(), normalizedCurrency(sale.currency()))
                && java.util.Objects.equals(existing.getSaleBuyer(), trim(sale.buyer()))
                && java.util.Objects.equals(existing.getSaleReference(), trim(sale.reference()));
    }

    private void applySaleDetails(BatchEvent event, CreateBatchEventRequest.SaleDetails sale) {
        if (sale == null) return;
        if (sale.amount() != null && sale.amount().signum() <= 0) {
            throw new BadRequestException("Sale amount must be greater than zero");
        }
        event.setSaleAmount(sale.amount());
        event.setSaleCurrency(normalizedCurrency(sale.currency()));
        event.setSaleBuyer(trim(sale.buyer()));
        event.setSaleReference(trim(sale.reference()));
    }

    private void validateSalePayload(EventType type, CreateBatchEventRequest.SaleDetails sale) {
        if (type == EventType.SALE && (sale == null || sale.amount() == null || sale.amount().signum() <= 0)) {
            throw new BadRequestException("A total sale amount greater than zero is required for a sale event");
        }
        if (type != EventType.SALE && sale != null) {
            throw new BadRequestException("Sale details are only valid for sale events");
        }
    }

    private String normalizedCurrency(String value) {
        return value == null || value.isBlank() ? "PHP" : value.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private String trim(String value) { return value == null || value.isBlank() ? null : value.trim(); }

    private void applySexAllocation(Batch batch, Long farmId, LocalDate date, EventType type, int populationDelta,
                                    CreateBatchEventRequest request, BatchEvent event) {
        CreateBatchEventRequest.SexAllocation allocation = request.sexAllocation();
        boolean any = allocation != null
                && (allocation.maleDelta() != null || allocation.femaleDelta() != null
                || allocation.unclassifiedDelta() != null);
        boolean hasBaseline = sexCompositionProjectionService != null
                && sexCompositionProjectionService.hasBaseline(batch.getId(), farmId, date);
        if (!any) {
            if (hasBaseline) {
                throw new BadRequestException("Select whether the affected birds were male, female, unclassified, or mixed");
            }
            return;
        }
        if (!allocation.isComplete()) {
            throw new BadRequestException("Male, female, and unclassified allocations must all be provided");
        }
        if (allocation.totalDelta() != populationDelta) {
            throw new BadRequestException("Male + female + unclassified changes must equal the population change");
        }
        if (type != EventType.COUNT_CORRECTION) {
            boolean addition = populationDelta > 0;
            if ((addition && (allocation.maleDelta() < 0 || allocation.femaleDelta() < 0 || allocation.unclassifiedDelta() < 0))
                    || (!addition && (allocation.maleDelta() > 0 || allocation.femaleDelta() > 0 || allocation.unclassifiedDelta() > 0))) {
                throw new BadRequestException("Sex allocations must use the same direction as the population event");
            }
        }
        if (sexCompositionProjectionService == null) {
            throw new BadRequestException("Sex composition validation is unavailable; try again");
        }
        event.setMaleDelta(allocation.maleDelta());
        event.setFemaleDelta(allocation.femaleDelta());
        event.setUnclassifiedDelta(allocation.unclassifiedDelta());
        sexCompositionProjectionService.validateCandidate(batch, farmId, date, event);
    }

    private Integer maleDelta(CreateBatchEventRequest request) {
        return request.sexAllocation() == null ? null : request.sexAllocation().maleDelta();
    }

    private Integer femaleDelta(CreateBatchEventRequest request) {
        return request.sexAllocation() == null ? null : request.sexAllocation().femaleDelta();
    }

    private Integer unclassifiedDelta(CreateBatchEventRequest request) {
        return request.sexAllocation() == null ? null : request.sexAllocation().unclassifiedDelta();
    }

    public record MortalityAccountingResult(BatchEvent event, int remainingPopulation) {
    }
}

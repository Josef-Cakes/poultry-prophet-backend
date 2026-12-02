package com.poultryprophet.selectionreview;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfWriter;
import com.poultryprophet.batch.Batch;
import com.poultryprophet.batch.BatchService;
import com.poultryprophet.batch.BatchAgePolicy;
import com.poultryprophet.common.BadRequestException;
import com.poultryprophet.common.NotFoundException;
import com.poultryprophet.event.BatchEvent;
import com.poultryprophet.event.BatchEventRepository;
import com.poultryprophet.event.EventType;
import com.poultryprophet.finance.FinanceTransactionStatus;
import com.poultryprophet.finance.FinanceTransactionType;
import com.poultryprophet.finance.FinancialTransaction;
import com.poultryprophet.finance.FinancialTransactionRepository;
import com.poultryprophet.incubation.IncubationCycle;
import com.poultryprophet.incubation.IncubationCycleRepository;
import com.poultryprophet.incubation.IncubationMetrics;
import com.poultryprophet.input.FarmInputLog;
import com.poultryprophet.input.FarmInputLogRepository;
import com.poultryprophet.inventory.InventoryMovement;
import com.poultryprophet.inventory.InventoryMovementRepository;
import com.poultryprophet.inventory.InventoryMovementType;
import com.poultryprophet.population.PopulationProjection;
import com.poultryprophet.population.PopulationProjectionService;
import com.poultryprophet.selectionsession.SelectionSessionResponse;
import com.poultryprophet.selectionsession.SelectionSessionService;
import com.poultryprophet.sexcomposition.BatchSexComposition;
import com.poultryprophet.sexcomposition.BatchSexCompositionRepository;
import com.poultryprophet.sexcomposition.SexCompositionProjection;
import com.poultryprophet.sexcomposition.SexCompositionProjectionService;
import com.poultryprophet.task.TaskService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds a factual, batch-level review from existing farm records. It intentionally does not
 * depend on the legacy AnalyticsService, thresholds, BirdScore, or CRS ranking logic.
 */
@Service
public class SelectionReviewService {
    public static final String PAYLOAD_VERSION = "selection-review-v3";

    private final BatchSelectionReviewRepository reviewRepository;
    private final BatchEventRepository eventRepository;
    private final FarmInputLogRepository inputRepository;
    private final IncubationCycleRepository incubationRepository;
    private final FinancialTransactionRepository financeRepository;
    private final BatchService batchService;
    private final ObjectMapper objectMapper;
    private final SelectionSessionService selectionSessionService;
    private final PopulationProjectionService populationProjectionService;
    private final BatchSexCompositionRepository sexCompositionRepository;
    private final SexCompositionProjectionService sexCompositionProjectionService;
    private final InventoryMovementRepository inventoryMovementRepository;
    private final TaskService taskService;

    @Value("${app.time-zone:Asia/Manila}")
    private String timeZone;

    @Autowired
    public SelectionReviewService(BatchSelectionReviewRepository reviewRepository,
                                  BatchEventRepository eventRepository,
                                  FarmInputLogRepository inputRepository,
                                  IncubationCycleRepository incubationRepository,
                                  FinancialTransactionRepository financeRepository,
                                  BatchService batchService,
                                  ObjectMapper objectMapper,
                                  SelectionSessionService selectionSessionService,
                                  PopulationProjectionService populationProjectionService,
                                  BatchSexCompositionRepository sexCompositionRepository,
                                  SexCompositionProjectionService sexCompositionProjectionService,
                                  InventoryMovementRepository inventoryMovementRepository,
                                  TaskService taskService) {
        this.reviewRepository = reviewRepository;
        this.eventRepository = eventRepository;
        this.inputRepository = inputRepository;
        this.incubationRepository = incubationRepository;
        this.financeRepository = financeRepository;
        this.batchService = batchService;
        this.objectMapper = objectMapper;
        this.selectionSessionService = selectionSessionService;
        this.populationProjectionService = populationProjectionService;
        this.sexCompositionRepository = sexCompositionRepository;
        this.sexCompositionProjectionService = sexCompositionProjectionService;
        this.inventoryMovementRepository = inventoryMovementRepository;
        this.taskService = taskService;
    }

    /** Compatibility constructor for callers that do not schedule follow-ups. */
    public SelectionReviewService(BatchSelectionReviewRepository reviews, BatchEventRepository events,
                                  FarmInputLogRepository inputs, IncubationCycleRepository incubation,
                                  FinancialTransactionRepository finance, BatchService batches, ObjectMapper mapper,
                                  SelectionSessionService sessions, PopulationProjectionService population,
                                  BatchSexCompositionRepository sex, SexCompositionProjectionService sexProjection,
                                  InventoryMovementRepository inventory) {
        this(reviews, events, inputs, incubation, finance, batches, mapper, sessions, population, sex, sexProjection, inventory, null);
    }

    /** Compatibility constructor retained for focused tests and older integrations. */
    public SelectionReviewService(BatchSelectionReviewRepository reviewRepository,
                                  BatchEventRepository eventRepository,
                                  FarmInputLogRepository inputRepository,
                                  IncubationCycleRepository incubationRepository,
                                  FinancialTransactionRepository financeRepository,
                                  BatchService batchService,
                                  ObjectMapper objectMapper,
                                  SelectionSessionService selectionSessionService,
                                  PopulationProjectionService populationProjectionService,
                                  BatchSexCompositionRepository sexCompositionRepository) {
        this(reviewRepository, eventRepository, inputRepository, incubationRepository,
                financeRepository, batchService, objectMapper, selectionSessionService,
                populationProjectionService, sexCompositionRepository, null, null);
    }

    /** Compatibility constructor for focused unit tests that do not load selection sessions. */
    public SelectionReviewService(BatchSelectionReviewRepository reviewRepository,
                                  BatchEventRepository eventRepository,
                                  FarmInputLogRepository inputRepository,
                                  IncubationCycleRepository incubationRepository,
                                  FinancialTransactionRepository financeRepository,
                                  BatchService batchService,
                                  ObjectMapper objectMapper) {
        this(reviewRepository, eventRepository, inputRepository, incubationRepository,
                financeRepository, batchService, objectMapper, null, new PopulationProjectionService(), null, null, null);
    }

    @Transactional(readOnly = true)
    public SelectionReviewPayload preview(Long batchId, Long farmId, LocalDate periodStart,
                                          LocalDate periodEnd, LocalDate asOfDate,
                                          boolean includeFinance) {
        Batch batch = batchService.requireBatch(batchId, farmId);
        Dates dates = normalizeDates(batch, periodStart, periodEnd, asOfDate);
        SelectionReviewPayload payload = aggregate(batch, farmId, dates.periodStart(), dates.periodEnd(), dates.asOfDate(), includeFinance);
        return includeFinance ? payload : withoutFinance(payload);
    }

    @Transactional
    public SelectionReviewResponse create(Long batchId, Long farmId, Long userId,
                                          CreateSelectionReviewRequest request) {
        Batch batch = batchService.requireBatch(batchId, farmId);
        batchService.ensureWritable(batch);
        String idempotencyKey = clean(request == null ? null : request.idempotencyKey());
        if (idempotencyKey != null) {
            var existing = reviewRepository.findByFarmIdAndBatchIdAndIdempotencyKey(farmId, batchId, idempotencyKey);
            if (existing.isPresent()) {
                return toResponse(existing.get(), true);
            }
        }
        Dates dates = normalizeDates(batch,
                request == null ? null : request.periodStart(),
                request == null ? null : request.periodEnd(),
                request == null ? null : request.asOfDate());
        SelectionReviewPayload payload = aggregate(batch, farmId, dates.periodStart(), dates.periodEnd(),
                dates.asOfDate(), true);
        Instant sourceCutoffAt = Instant.now();

        BatchSelectionReview review = new BatchSelectionReview();
        review.setFarmId(farmId);
        review.setBatchId(batchId);
        review.setPeriodStart(dates.periodStart());
        review.setPeriodEnd(dates.periodEnd());
        review.setAsOfDate(dates.asOfDate());
        review.setStatus(SelectionReviewStatus.DRAFT);
        review.setReviewStatus(ManagerReviewStatus.NOT_REVIEWED);
        review.setPayloadVersion(PAYLOAD_VERSION);
        review.setPayloadJson(writeJson(payload));
        review.setVersionNumber((int) reviewRepository.countByFarmIdAndBatchId(farmId, batchId) + 1);
        review.setPurpose(defaultPurpose(request == null ? null : request.purpose()));
        review.setSnapshotNote(clean(request == null ? null : request.snapshotNote()));
        review.setSourceCutoffAt(sourceCutoffAt);
        review.setIdempotencyKey(idempotencyKey);
        review.setGeneratedBy(userId);
        review.setGeneratedAt(sourceCutoffAt);
        return toResponse(reviewRepository.save(review), true);
    }

    @Transactional(readOnly = true)
    public List<SelectionReviewResponse> list(Long batchId, Long farmId, boolean includeFinance) {
        batchService.requireBatch(batchId, farmId);
        return reviewRepository.findByFarmIdAndBatchIdOrderByGeneratedAtDesc(farmId, batchId)
                .stream().map(review -> toResponse(review, includeFinance)).toList();
    }

    @Transactional(readOnly = true)
    public SelectionReviewResponse get(Long batchId, Long farmId, Long reviewId, boolean includeFinance) {
        batchService.requireBatch(batchId, farmId);
        BatchSelectionReview review = reviewRepository.findByIdAndFarmIdAndBatchId(reviewId, farmId, batchId)
                .orElseThrow(() -> new NotFoundException("Selection review " + reviewId + " not found"));
        return toResponse(review, includeFinance);
    }

    @Transactional
    public SelectionReviewResponse finalize(Long batchId, Long farmId, Long reviewId, Long userId,
                                            FinalizeSelectionReviewRequest request) {
        Batch batch = batchService.requireBatchForUpdate(batchId, farmId);
        batchService.ensureWritable(batch);
        BatchSelectionReview review = reviewRepository.findByIdAndFarmIdAndBatchId(reviewId, farmId, batchId)
                .orElseThrow(() -> new NotFoundException("Selection review " + reviewId + " not found"));
        if (review.getStatus() == SelectionReviewStatus.FINALIZED) {
            throw new BadRequestException("A finalized selection review is immutable; create a new review for corrected source data");
        }
        if (request == null || request.reviewStatus() == null || request.reviewStatus() == ManagerReviewStatus.NOT_REVIEWED) {
            throw new BadRequestException("Choose a review decision before finalizing the report");
        }
        if (request.reviewStatus() == ManagerReviewStatus.CONTINUE_OBSERVATION && request.nextReviewDate() == null) {
            throw new BadRequestException("Set the next review date when continuing observation");
        }
        if (request.nextReviewDate() != null && request.nextReviewDate().isBefore(review.getAsOfDate())) {
            throw new BadRequestException("The next review date cannot be before the report's as-of date");
        }
        if (request.nextReviewDate() != null && request.nextReviewDate().isBefore(LocalDate.now(farmZone()))) {
            throw new BadRequestException("The next review date must be today or later");
        }

        if (request.nextReviewDate() != null && taskService != null) {
            taskService.scheduleReviewFollowUp(farmId, batchId, userId, reviewId, request.nextReviewDate(), farmZone());
        }

        String notes = request.managerNotes() == null ? null : request.managerNotes().trim();
        review.setReviewStatus(request.reviewStatus());
        review.setManagerNotes(notes == null || notes.isBlank() ? null : notes);
        review.setNextReviewDate(request.nextReviewDate());
        review.setStatus(SelectionReviewStatus.FINALIZED);
        review.setReviewedBy(userId);
        review.setReviewedAt(Instant.now());

        SelectionReviewPayload oldPayload = readPayload(review.getPayloadJson());
        SelectionReviewPayload finalPayload = withReviewInstructions(oldPayload, new SelectionReviewPayload.ReviewInstructions(
                request.reviewStatus().name(), review.getManagerNotes(), review.getNextReviewDate(),
                String.valueOf(userId), review.getReviewedAt()));
        review.setPayloadJson(writeJson(finalPayload));
        return toResponse(reviewRepository.save(review), true);
    }

    @Transactional(readOnly = true)
    public byte[] exportPdf(Long batchId, Long farmId, Long reviewId) {
        SelectionReviewResponse response = get(batchId, farmId, reviewId, true);
        return renderPdf(response);
    }

    private SelectionReviewPayload aggregate(Batch batch, Long farmId, LocalDate periodStart,
                                             LocalDate periodEnd, LocalDate asOfDate,
                                             boolean includeFinance) {
        List<BatchEvent> events = eventRepository
                .findByBatchIdAndEventDateBetweenOrderByEventDateAscCreatedAtAsc(batch.getId(), periodStart, periodEnd);
        List<BatchEvent> eventsThroughAsOf = periodStart.equals(batch.getHatchDate())
                && periodEnd.equals(asOfDate)
                ? events
                : eventRepository.findByBatchIdAndEventDateBetweenOrderByEventDateAscCreatedAtAsc(
                        batch.getId(), batch.getHatchDate(), asOfDate);
        List<FarmInputLog> products = inputRepository
                .findByFarmIdAndBatchIdAndRecordedAtGreaterThanEqualAndRecordedAtLessThanOrderByRecordedAtDesc(
                        farmId, batch.getId(), periodStart.atStartOfDay(farmZone()).toInstant(),
                        periodEnd.plusDays(1).atStartOfDay(farmZone()).toInstant());
        List<InventoryMovement> movements = inventoryMovementRepository == null ? List.of()
                : inventoryMovementRepository.findByFarmIdAndBatchIdAndOccurredAtBetweenOrderByOccurredAtAsc(
                        farmId, batch.getId(), periodStart.atStartOfDay(farmZone()).toInstant(),
                        periodEnd.plusDays(1).atStartOfDay(farmZone()).toInstant());
        Map<Long, InventoryMovement> productMovements = movements.stream()
                .filter(value -> value.getMovementType() == InventoryMovementType.USAGE && value.getFarmInputLogId() != null)
                .collect(java.util.stream.Collectors.toMap(InventoryMovement::getFarmInputLogId, value -> value, (first, ignored) -> first));

        BatchService.StageView stage = batchService.resolveStage(batch, asOfDate);
        LocalDate latestEventDate = events.stream().map(BatchEvent::getEventDate).max(LocalDate::compareTo).orElse(null);
        SelectionReviewPayload.PopulationSummary population = populationSummary(batch, eventsThroughAsOf, asOfDate);

        List<SelectionReviewPayload.HealthEventItem> healthEvents = events.stream()
                .filter(value -> value.getEventType() == EventType.HEALTH_DEATH
                        || value.getEventType() == EventType.HEALTH_CONCERN
                        || value.getEventType() == EventType.BEHAVIOR_OBSERVATION)
                .map(value -> new SelectionReviewPayload.HealthEventItem(
                        value.getId(), value.getEventDate(), value.getEventType().name(), value.getTitle(),
                        value.getSeverityLabel(), value.getAffectedCount(), value.getDetails(), value.getTags(),
                        value.getHandlerId(), value.getOccurredAt() != null ? value.getOccurredAt() : value.getCreatedAt()))
                .toList();

        List<SelectionReviewPayload.ProductUseItem> productUse = products.stream()
                .sorted(Comparator.comparing(FarmInputLog::getRecordedAt))
                .map(value -> new SelectionReviewPayload.ProductUseItem(
                        value.getId(), value.getRecordedAt(), value.getProductType().name(), value.getBrandName(),
                        value.getProductName(), value.getQuantity(), value.getUnit(),
                        productMovements.get(value.getId()) == null ? null : productMovements.get(value.getId()).getUnitCostSnapshot(),
                        productMovements.get(value.getId()) == null || productMovements.get(value.getId()).getInventoryValueDelta() == null
                                ? null : productMovements.get(value.getId()).getInventoryValueDelta().abs(),
                        productMovements.get(value.getId()) == null || productMovements.get(value.getId()).getCostStatus() == null
                                ? null : productMovements.get(value.getId()).getCostStatus().name(),
                        value.getPurpose(), value.getNotes(), value.getRecordedBy()))
                .toList();

        SelectionReviewPayload.IncubationSummary incubation = incubationRepository
                .findByFarmIdAndCreatedBatchId(farmId, batch.getId()).stream()
                .max(Comparator.comparing(IncubationCycle::getLoadedDate))
                .map(this::incubationSummary)
                .orElse(null);

        SelectionReviewPayload.FinanceSummary finance = includeFinance
                ? financeSummary(farmId, batch.getId(), periodStart, periodEnd, products, movements)
                : null;

        List<SelectionReviewPayload.DataAvailabilityItem> availability = new ArrayList<>();
        availability.add(availability("Population events", events.size(), latestEventDate,
                "No recorded event does not prove that no event occurred."));
        if (population.reconciliationRequired()) {
            availability.add(new SelectionReviewPayload.DataAvailabilityItem(
                    "Population reconciliation", "PARTIAL", population.sourceEventCount(), latestEventDate,
                    population.reconciliationMessage()));
        }
        availability.add(availability("Health history", healthEvents.size(),
                healthEvents.stream().map(SelectionReviewPayload.HealthEventItem::eventDate).max(LocalDate::compareTo).orElse(null),
                "Only recorded observations and health-related events are shown; this is not a diagnosis."));
        availability.add(availability("Product-use history", productUse.size(),
                productUse.stream().map(value -> value.recordedAt().atZone(farmZone()).toLocalDate()).max(LocalDate::compareTo).orElse(null),
                    "Quantity or historical cost may be unavailable for legacy or unlinked product records."));
        availability.add(incubation == null
                ? new SelectionReviewPayload.DataAvailabilityItem("Incubation context", "NOT_APPLICABLE", 0, null,
                "This batch is not linked to a recorded incubation cycle.")
                : new SelectionReviewPayload.DataAvailabilityItem("Incubation context", "AVAILABLE", 1,
                incubation.actualHatchDate() != null ? incubation.actualHatchDate() : incubation.loadedDate(),
                incubation.limitation()));
        if (includeFinance) {
            availability.add(new SelectionReviewPayload.DataAvailabilityItem("Batch finance", finance == null ? "NO_RECORDS" : finance.postedTransactionCount() == 0 ? "NO_RECORDS" : "PARTIAL",
                    finance == null ? 0 : (int) finance.postedTransactionCount(),
                    finance == null ? null : finance.endDate(),
                    "Cash-flow totals exclude inventory purchase transactions from batch cost; consumed products are valued separately."));
        }

        SelectionReviewPayload.SelectionSummary selectionSummary = null;
        if (selectionSessionService != null) {
            SelectionSessionResponse latestSelection = selectionSessionService.latestFinalized(batch.getId(), farmId, asOfDate);
            if (latestSelection != null) {
                selectionSummary = new SelectionReviewPayload.SelectionSummary(
                        latestSelection.id(), latestSelection.selectionDate(), latestSelection.status().name(),
                        latestSelection.evaluatedCount(), latestSelection.acceptedCount(),
                        latestSelection.continueObservationCount(), latestSelection.notAcceptedCount(),
                        latestSelection.otherCount(), latestSelection.selectionRatePercent(),
                        latestSelection.criterionCodes(), latestSelection.reviewerId(), latestSelection.criteriaNotes(),
                        latestSelection.sessionNotes());
            }
            availability.add(selectionSummary == null
                    ? new SelectionReviewPayload.DataAvailabilityItem("Selection session", "NO_RECORDS", 0, null,
                    "No finalized batch-level selection session was recorded by the as-of date.")
                    : new SelectionReviewPayload.DataAvailabilityItem("Selection session", "AVAILABLE", 1,
                    selectionSummary.selectionDate(),
                    "Selection outcome was recorded by a manager; it does not change population automatically."));
        }

        SelectionReviewPayload.SexCompositionSummary sexComposition = sexCompositionSummary(
                farmId, batch.getId(), asOfDate);
        availability.add(sexComposition == null
                ? new SelectionReviewPayload.DataAvailabilityItem("Sex composition", "NO_RECORDS", 0, null,
                "No whole-batch male/female count was recorded by the report date.")
                : new SelectionReviewPayload.DataAvailabilityItem("Sex composition", "AVAILABLE", 1,
                sexComposition.observedOn(),
                "Whole-batch sex count recorded by the handler or manager; it does not change population."));

        SelectionReviewPayload.BatchOverview overview = new SelectionReviewPayload.BatchOverview(
                batch.getId(), batch.getName(), batch.getBloodline(), batch.getSource(), batch.getInitialPopulation(),
                population.currentPopulation(), population.currentPopulation() + " / " + batch.getInitialPopulation(),
                BatchAgePolicy.ageDays(batch.getHatchDate(), asOfDate), stage.stage().getName(),
                batch.getHatchDate(), latestEventDate);

        return new SelectionReviewPayload(
                "Batch Selection Review Report",
                "Descriptive decision support only. This report does not diagnose, predict performance, rank birds, or automatically select a bird.",
                PAYLOAD_VERSION, periodStart, periodEnd, asOfDate, overview, population, healthEvents, productUse,
                incubation, finance, availability,
                selectionSummary,
                sexComposition,
                new SelectionReviewPayload.ReviewInstructions(ManagerReviewStatus.NOT_REVIEWED.name(), null, null, null, null));
    }

    private SelectionReviewPayload.SexCompositionSummary sexCompositionSummary(Long farmId, Long batchId,
                                                                                 LocalDate asOfDate) {
        if (sexCompositionRepository == null) return null;
        BatchSexComposition baseline = sexCompositionRepository
                .findFirstByBatchIdAndFarmIdAndObservedOnLessThanEqualOrderByObservedOnDescCreatedAtDesc(
                        batchId, farmId, asOfDate)
                .orElse(null);
        if (baseline == null) return null;
        if (sexCompositionProjectionService != null) {
            Batch batch = batchService.requireBatch(batchId, farmId);
            SexCompositionProjection projection = sexCompositionProjectionService.project(batch, farmId, asOfDate);
            return new SelectionReviewPayload.SexCompositionSummary(
                    baseline.getId(), baseline.getObservedOn(), projection.total(),
                    projection.maleCount(), projection.femaleCount(), projection.unclassifiedCount(),
                    baseline.getRecordedBy(), baseline.getRevisionReason(), baseline.getNotes());
        }
        return toSexCompositionSummary(baseline);
    }

    private SelectionReviewPayload.SexCompositionSummary toSexCompositionSummary(BatchSexComposition value) {
        return new SelectionReviewPayload.SexCompositionSummary(
                value.getId(), value.getObservedOn(), value.getPopulationAsOfObservation(),
                value.getMaleCount(), value.getFemaleCount(), value.getUnclassifiedCount(),
                value.getRecordedBy(), value.getRevisionReason(), value.getNotes());
    }

    private SelectionReviewPayload.PopulationSummary populationSummary(Batch batch, List<BatchEvent> events,
                                                                         LocalDate asOfDate) {
        Map<String, Long> categories = new LinkedHashMap<>();
        categories.put("healthRelatedDeaths", 0L);
        categories.put("accidentalDeaths", 0L);
        categories.put("deathsUnderInvestigation", 0L);
        categories.put("suspectedPredatorDeaths", 0L);
        categories.put("confirmedPredatorDeaths", 0L);
        categories.put("predation", 0L);
        categories.put("missing", 0L);
        categories.put("returned", 0L);
        categories.put("transfersOut", 0L);
        categories.put("transfersIn", 0L);
        categories.put("sales", 0L);
        categories.put("culling", 0L);
        categories.put("countCorrections", 0L);
        categories.put("legacyMortalityRecords", 0L);
        categories.put("salesForBreeding", 0L);
        categories.put("salesOtherPurpose", 0L);

        for (BatchEvent event : events) {
            long amount = Math.abs(populationProjectionService.effectiveDelta(event));
            String key = event.getEventType() == null ? null : switch (event.getEventType()) {
                case HEALTH_DEATH -> "healthRelatedDeaths";
                case ACCIDENTAL_DEATH -> "accidentalDeaths";
                case DEATH_UNDER_INVESTIGATION -> "deathsUnderInvestigation";
                case DEATH_SUSPECTED_PREDATION -> "suspectedPredatorDeaths";
                case DEATH_CONFIRMED_PREDATION -> "confirmedPredatorDeaths";
                case SUSPECTED_PREDATION, CONFIRMED_PREDATION -> "predation";
                case MISSING -> "missing";
                case FOUND_RETURNED -> "returned";
                case TRANSFER_OUT -> "transfersOut";
                case TRANSFER_IN -> "transfersIn";
                case SALE -> "sales";
                case CULLING -> "culling";
                case COUNT_CORRECTION -> "countCorrections";
                case MORTALITY -> "legacyMortalityRecords";
                default -> null;
            };
            if (key != null) categories.computeIfPresent(key, (ignored, value) -> value + amount);
            if (event.getEventType() == EventType.SALE && event.getSalePurpose() != null) {
                String purposeKey = event.getSalePurpose() == com.poultryprophet.event.SalePurpose.BREEDING
                        ? "salesForBreeding" : "salesOtherPurpose";
                categories.computeIfPresent(purposeKey, (ignored, value) -> value + amount);
            }
        }

        PopulationProjection projection = populationProjectionService.project(batch, events, asOfDate, farmZone());
        boolean currentAsOfDate = asOfDate.equals(LocalDate.now(farmZone()));
        long preferredPopulation = currentAsOfDate && batch.getCurrentPopulation() >= 0
                ? batch.getCurrentPopulation()
                : projection.validPopulation() == null ? projection.boundedPopulation() : projection.validPopulation();
        int boundedPopulation = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, preferredPopulation));
        boolean reconciliationRequired = projection.reconciliationRequired();
        String reconciliationMessage = projection.reconciliationMessage();

        long healthDeaths = categories.get("healthRelatedDeaths");
        long accidentalDeaths = categories.get("accidentalDeaths");
        long totalDeaths = healthDeaths + accidentalDeaths + categories.get("deathsUnderInvestigation")
                + categories.get("suspectedPredatorDeaths") + categories.get("confirmedPredatorDeaths");
        Double rate = reconciliationRequired || batch.getInitialPopulation() == 0 || healthDeaths > batch.getInitialPopulation() ? null
                : round(healthDeaths * 100.0 / batch.getInitialPopulation(), 2);
        return new SelectionReviewPayload.PopulationSummary(
                batch.getInitialPopulation(), boundedPopulation, projection.calculatedPopulation(),
                reconciliationRequired, reconciliationMessage, healthDeaths, rate,
                totalDeaths, accidentalDeaths, categories.get("predation"), categories.get("missing"),
                categories.get("returned"), categories.get("transfersOut"), categories.get("transfersIn"),
                categories.get("sales"), categories.get("culling"), categories.get("countCorrections"),
                categories.get("legacyMortalityRecords"), events.size(), categories);
    }

    private SelectionReviewPayload.IncubationSummary incubationSummary(IncubationCycle cycle) {
        Double hatchRate = IncubationMetrics.hatchRatePercent(cycle);
        String limitation = hatchRate == null
                ? cycle.getStatus() == com.poultryprophet.incubation.IncubationStatus.CANCELLED
                    ? "This incubation cycle was cancelled."
                    : "Hatch results have not been finalized."
                : "Hatch rate is hatched eggs divided by eggs loaded; it is not a fertility diagnosis.";
        return new SelectionReviewPayload.IncubationSummary(
                cycle.getId(), cycle.getCycleName(), cycle.getIncubatorCode(), cycle.getLoadedDate(),
                cycle.getEggsLoaded(), cycle.getExpectedHatchDate(), cycle.getActualHatchDate(), cycle.getHatchedCount(),
                cycle.getUnhatchedCount(), cycle.getRemovedDamagedCount(), hatchRate, limitation);
    }

    private SelectionReviewPayload.FinanceSummary financeSummary(Long farmId, Long batchId,
                                                                  LocalDate start, LocalDate end,
                                                                  List<FarmInputLog> products,
                                                                  List<InventoryMovement> movements) {
        List<FinancialTransaction> transactions = financeRepository
                .findByFarmIdAndBatchIdAndTransactionDateBetweenOrderByTransactionDateAsc(farmId, batchId, start, end);
        List<FinancialTransaction> posted = transactions.stream()
                .filter(value -> value.getStatus() == FinanceTransactionStatus.POSTED).toList();
        BigDecimal productsConsumed = BigDecimal.ZERO;
        long unvaluedUsageCount = 0;
        boolean hasProductUsage = !products.isEmpty();
        Map<Long, InventoryMovement> usageByInput = new java.util.HashMap<>();
        for (InventoryMovement movement : movements) {
            if (movement.getMovementType() != InventoryMovementType.USAGE) continue;
            hasProductUsage = true;
            if (movement.getFarmInputLogId() != null) usageByInput.put(movement.getFarmInputLogId(), movement);
            if (movement.getInventoryValueDelta() == null) unvaluedUsageCount++;
            else productsConsumed = productsConsumed.add(movement.getInventoryValueDelta().abs());
        }
        for (FarmInputLog product : products) {
            InventoryMovement movement = product.getId() == null ? null : usageByInput.get(product.getId());
            // A missing movement or quantity means the known subtotal cannot represent all use.
            // An unvalued movement was already counted above, even when its quantity is missing.
            if (movement == null || (product.getQuantity() == null && movement.getInventoryValueDelta() != null)) {
                unvaluedUsageCount++;
            }
        }
        boolean complete = unvaluedUsageCount == 0;
        Map<String, List<FinancialTransaction>> groups = new java.util.TreeMap<>();
        for (FinancialTransaction tx : posted) {
            String currency = tx.getCurrency() == null || tx.getCurrency().isBlank()
                    ? "PHP" : tx.getCurrency().trim().toUpperCase(java.util.Locale.ROOT);
            groups.computeIfAbsent(currency, ignored -> new ArrayList<>()).add(tx);
        }
        // Inventory movements have no currency snapshot; existing inventory valuation uses PHP.
        if (hasProductUsage || groups.isEmpty()) groups.computeIfAbsent("PHP", ignored -> new ArrayList<>());
        List<SelectionReviewPayload.FinanceSummary.CurrencyTotal> totals = new ArrayList<>();
        for (var entry : groups.entrySet()) {
            List<FinancialTransaction> values = entry.getValue();
            BigDecimal income = values.stream().filter(tx -> tx.getType() == FinanceTransactionType.INCOME)
                    .map(FinancialTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            List<FinancialTransaction> sales = values.stream().filter(tx -> tx.getType() == FinanceTransactionType.INCOME)
                    .filter(tx -> "SALE_EVENT".equalsIgnoreCase(tx.getSourceType())).toList();
            BigDecimal saleIncome = sales.stream().map(FinancialTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal expense = values.stream().filter(tx -> tx.getType() == FinanceTransactionType.EXPENSE)
                    .filter(tx -> !"INVENTORY_PURCHASE".equalsIgnoreCase(tx.getSourceType()))
                    .map(FinancialTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal productCost = "PHP".equals(entry.getKey()) ? productsConsumed
                    : (hasProductUsage ? null : BigDecimal.ZERO);
            BigDecimal batchCost = productCost == null ? null : expense.add(productCost);
            totals.add(new SelectionReviewPayload.FinanceSummary.CurrencyTotal(entry.getKey(), income, saleIncome,
                    income.subtract(saleIncome), sales.size(), expense, income.subtract(expense), productCost,
                    batchCost, batchCost == null ? null : income.subtract(batchCost), values.size(),
                    !complete || productCost == null));
        }
        // Legacy scalar fields are safe only for a single PHP group; older clients assume PHP.
        var legacy = totals.size() == 1 && "PHP".equals(totals.get(0).currency()) ? totals.get(0) : null;
        return new SelectionReviewPayload.FinanceSummary(start, end,
                legacy == null ? null : legacy.recordedIncome(), legacy == null ? null : legacy.saleIncome(),
                legacy == null ? null : legacy.otherIncome(), legacy == null ? 0 : legacy.saleTransactionCount(),
                legacy == null ? null : legacy.recordedExpense(), legacy == null ? null : legacy.recordedNetCashFlow(),
                legacy == null ? null : legacy.productsConsumedCost(), legacy == null ? null : legacy.totalRecordedBatchCost(),
                legacy == null ? null : legacy.recordedContribution(), posted.size(), !complete,
                unvaluedUsageCount,
                "Currencies are shown separately without conversion. Inventory usage costs use the legacy PHP convention; records may be incomplete.", totals);
    }

    private SelectionReviewPayload.DataAvailabilityItem availability(String section, int count,
                                                                      LocalDate latest, String message) {
        return new SelectionReviewPayload.DataAvailabilityItem(section, count == 0 ? "NO_RECORDS" : "AVAILABLE",
                count, latest, message);
    }

    private ZoneId farmZone() {
        return ZoneId.of(timeZone == null || timeZone.isBlank() ? "Asia/Manila" : timeZone);
    }

    private Dates normalizeDates(Batch batch, LocalDate requestedStart, LocalDate requestedEnd, LocalDate requestedAsOf) {
        LocalDate today = LocalDate.now(farmZone());
        LocalDate end = requestedEnd == null ? today : requestedEnd;
        LocalDate start = requestedStart == null ? batch.getHatchDate() : requestedStart;
        LocalDate asOf = requestedAsOf == null ? end : requestedAsOf;
        if (start.isAfter(end)) throw new BadRequestException("periodStart must not be after periodEnd");
        if (asOf.isBefore(start) || asOf.isAfter(end)) throw new BadRequestException("asOfDate must be within the report period");
        if (end.isAfter(today)) throw new BadRequestException("Report dates cannot be in the future");
        return new Dates(start, end, asOf);
    }

    private SelectionReviewResponse toResponse(BatchSelectionReview review, boolean includeFinance) {
        SelectionReviewPayload payload = readPayload(review.getPayloadJson());
        if (!includeFinance) payload = withoutFinance(payload);
        Instant sourceCutoff = review.getSourceCutoffAt() == null ? review.getGeneratedAt() : review.getSourceCutoffAt();
        boolean newerDataAvailable = sourceCutoff != null && (
                eventRepository.existsByBatchIdAndCreatedAtAfter(review.getBatchId(), sourceCutoff)
                        || inputRepository.existsByFarmIdAndBatchIdAndCreatedAtAfter(review.getFarmId(), review.getBatchId(), sourceCutoff)
                        || financeRepository.existsByFarmIdAndBatchIdAndCreatedAtAfter(review.getFarmId(), review.getBatchId(), sourceCutoff)
                        || (sexCompositionRepository != null
                        && sexCompositionRepository.existsByBatchIdAndFarmIdAndCreatedAtAfter(review.getBatchId(), review.getFarmId(), sourceCutoff)));
        return new SelectionReviewResponse(review.getId(), review.getFarmId(), review.getBatchId(),
                payload.batch().batchName(), review.getPeriodStart(), review.getPeriodEnd(), review.getAsOfDate(),
                review.getStatus(), review.getReviewStatus(), review.getManagerNotes(), review.getNextReviewDate(),
                review.getVersionNumber() == null ? 1 : review.getVersionNumber(), review.getPurpose(), review.getSnapshotNote(),
                review.getPayloadVersion(), payload, review.getGeneratedBy(), review.getGeneratedAt(), sourceCutoff,
                newerDataAvailable,
                review.getReviewedBy(), review.getReviewedAt());
    }

    /** Remove financial fields from both current and historical payloads without modifying snapshots. */
    private SelectionReviewPayload withoutFinance(SelectionReviewPayload payload) {
        List<SelectionReviewPayload.DataAvailabilityItem> publicAvailability = payload.dataAvailability() == null
                ? List.of() : payload.dataAvailability().stream()
                .filter(item -> !"Batch finance".equals(item.section())).toList();
        List<SelectionReviewPayload.ProductUseItem> products = payload.productUse() == null ? List.of()
                : payload.productUse().stream().map(item -> new SelectionReviewPayload.ProductUseItem(
                item.sourceId(), item.recordedAt(), item.productType(), item.brandName(), item.productName(),
                item.quantity(), item.unit(), null, null, null, item.purpose(), item.notes(), item.recordedBy())).toList();
        return new SelectionReviewPayload(payload.reportTitle(), payload.disclaimer(), payload.payloadVersion(),
                payload.periodStart(), payload.periodEnd(), payload.asOfDate(), payload.batch(), payload.population(),
                payload.healthEvents(), products, payload.incubation(), null, publicAvailability,
                payload.selectionSummary(), payload.sexComposition(), payload.reviewInstructions());
    }

    private SelectionReviewPayload withReviewInstructions(SelectionReviewPayload payload,
                                                           SelectionReviewPayload.ReviewInstructions instructions) {
        return new SelectionReviewPayload(payload.reportTitle(), payload.disclaimer(), payload.payloadVersion(),
                payload.periodStart(), payload.periodEnd(), payload.asOfDate(), payload.batch(), payload.population(),
                payload.healthEvents(), payload.productUse(), payload.incubation(), payload.finance(),
                payload.dataAvailability(), payload.selectionSummary(), payload.sexComposition(), instructions);
    }

    private String writeJson(SelectionReviewPayload payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize selection review", exception);
        }
    }

    private SelectionReviewPayload readPayload(String json) {
        try {
            return normalizeStoredPopulation(objectMapper.readValue(json, SelectionReviewPayload.class));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not read selection review snapshot", exception);
        }
    }

    /**
     * Older immutable snapshots may contain an impossible negative population. Preserve their
     * recorded event totals for audit, but never present an impossible alive count as valid.
     */
    private SelectionReviewPayload normalizeStoredPopulation(SelectionReviewPayload payload) {
        if (payload == null || payload.population() == null || payload.batch() == null) return payload;
        SelectionReviewPayload.PopulationSummary population = payload.population();
        SelectionReviewPayload.BatchOverview batch = payload.batch();
        long allowedMaximum = Math.max(0L, population.initialPopulation()) + Math.max(0L, population.transfersIn());
        boolean currentOutsideBounds = population.currentPopulation() < 0 || population.currentPopulation() > allowedMaximum;
        boolean batchOutsideBounds = batch.currentPopulation() < 0 || batch.currentPopulation() > allowedMaximum;
        boolean legacyPayload = !PAYLOAD_VERSION.equals(payload.payloadVersion());
        boolean reconciliationRequired = population.reconciliationRequired()
                || currentOutsideBounds || batchOutsideBounds;
        boolean totalDeathsMissing = population.totalDeaths() == 0
                && (population.healthRelatedDeaths() > 0 || population.accidentalDeaths() > 0);
        if (!reconciliationRequired && totalDeathsMissing) {
            long totalDeaths = population.healthRelatedDeaths() + population.accidentalDeaths();
            SelectionReviewPayload.PopulationSummary compatiblePopulation = new SelectionReviewPayload.PopulationSummary(
                    population.initialPopulation(), population.currentPopulation(), population.calculatedPopulationFromEvents(),
                    population.reconciliationRequired(), population.reconciliationMessage(), population.healthRelatedDeaths(),
                    population.healthRelatedLossPercentage(), totalDeaths, population.accidentalDeaths(), population.predation(),
                    population.missing(), population.returned(), population.transfersOut(), population.transfersIn(),
                    population.sales(), population.culling(), population.countCorrections(), population.legacyMortalityRecords(),
                    population.sourceEventCount(), population.categoryCounts());
            return new SelectionReviewPayload(payload.reportTitle(), payload.disclaimer(), payload.payloadVersion(),
                    payload.periodStart(), payload.periodEnd(), payload.asOfDate(), payload.batch(), compatiblePopulation,
                    payload.healthEvents(), payload.productUse(), payload.incubation(), payload.finance(), payload.dataAvailability(),
                    payload.selectionSummary(), payload.sexComposition(), payload.reviewInstructions());
        }
        if (!reconciliationRequired) return payload;

        int boundedPopulation = (int) Math.max(0L, Math.min(Math.min(Integer.MAX_VALUE, allowedMaximum), population.currentPopulation()));
        long calculatedPopulation = legacyPayload
                ? population.currentPopulation()
                : population.calculatedPopulationFromEvents();
        String message = clean(population.reconciliationMessage());
        if (message == null) {
            message = "This saved report contained a calculated population of " + calculatedPopulation
                    + ". Showing " + boundedPopulation
                    + "; review duplicate, legacy, or incorrect population events.";
        }

        long totalDeaths = population.totalDeaths() > 0
                ? population.totalDeaths()
                : population.healthRelatedDeaths() + population.accidentalDeaths();
        SelectionReviewPayload.PopulationSummary safePopulation = new SelectionReviewPayload.PopulationSummary(
                population.initialPopulation(), boundedPopulation, calculatedPopulation, true, message,
                population.healthRelatedDeaths(), population.healthRelatedLossPercentage(),
                totalDeaths, population.accidentalDeaths(), population.predation(), population.missing(), population.returned(),
                population.transfersOut(), population.transfersIn(), population.sales(), population.culling(),
                population.countCorrections(), population.legacyMortalityRecords(), population.sourceEventCount(),
                population.categoryCounts());
        SelectionReviewPayload.BatchOverview safeBatch = new SelectionReviewPayload.BatchOverview(
                batch.batchId(), batch.batchName(), batch.bloodline(), batch.source(), batch.initialPopulation(),
                boundedPopulation, boundedPopulation + " / " + batch.initialPopulation(), batch.ageDays(),
                    batch.stageName(), batch.startDate(), batch.lastRecordedEventDate());
        List<SelectionReviewPayload.DataAvailabilityItem> availability = payload.dataAvailability() == null
                ? new ArrayList<>()
                : new ArrayList<>(payload.dataAvailability());
        if (availability.stream().noneMatch(item -> "Population reconciliation".equals(item.section()))) {
            availability.add(new SelectionReviewPayload.DataAvailabilityItem(
                    "Population reconciliation", "PARTIAL", population.sourceEventCount(),
                    batch.lastRecordedEventDate(), message));
        }
        return new SelectionReviewPayload(payload.reportTitle(), payload.disclaimer(), payload.payloadVersion(),
                payload.periodStart(), payload.periodEnd(), payload.asOfDate(), safeBatch, safePopulation,
                payload.healthEvents(), payload.productUse(), payload.incubation(), payload.finance(), availability,
                payload.selectionSummary(), payload.sexComposition(), payload.reviewInstructions());
    }

    private byte[] renderPdf(SelectionReviewResponse response) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Document document = new Document();
        try {
            PdfWriter.getInstance(document, output);
            document.open();
            SelectionReviewPayload payload = response.payload();
            document.add(new Paragraph("Poultry Prophet · Batch Review"));
            document.add(new Paragraph(payload.batch().batchName() + " | " + response.periodStart() + " to " + response.periodEnd()));
            document.add(new Paragraph("Population: " + payload.batch().currentPopulationDisplay()
                    + " | Stage: " + payload.batch().stageName() + " | Day " + payload.batch().ageDays()));
            if (payload.sexComposition() == null) {
                document.add(new Paragraph("Sex composition: Not recorded by the report date."));
            } else {
                SelectionReviewPayload.SexCompositionSummary sex = payload.sexComposition();
                document.add(new Paragraph("Sex composition: " + sex.maleCount() + " male | "
                        + sex.femaleCount() + " female | " + sex.unclassifiedCount()
                        + " unclassified (checked " + sex.observedOn() + ")"));
            }
            if (payload.population().reconciliationRequired()) {
                document.add(new Paragraph("Population record warning: "
                        + payload.population().reconciliationMessage()));
            }
            document.add(new Paragraph("Recorded data only. This report supports human review; it does not diagnose, predict, rank, or automatically select birds."));
            document.add(new Paragraph("\nSummary"));
            if (payload.selectionSummary() == null) {
                document.add(new Paragraph("Selection outcome: No finalized batch-level selection session recorded by the report date."));
            } else {
                SelectionReviewPayload.SelectionSummary selection = payload.selectionSummary();
                document.add(new Paragraph("Selection outcome: " + selection.acceptedCount() + " accepted of "
                        + selection.evaluatedCount() + " evaluated ("
                        + (selection.selectionRatePercent() == null ? "rate unavailable" : selection.selectionRatePercent() + "%") + ")"));
                document.add(new Paragraph("Continue observation: " + selection.continueObservationCount()
                        + " | Not accepted: " + selection.notAcceptedCount() + " | Other: " + selection.otherCount()));
                if (selection.criteriaNotes() != null && !selection.criteriaNotes().isBlank()) {
                    document.add(new Paragraph("Criteria notes: " + selection.criteriaNotes()));
                }
                document.add(new Paragraph("This batch-level review does not change the recorded population automatically."));
            }
            document.add(new Paragraph("Health-related deaths: " + payload.population().healthRelatedDeaths()
                    + " (" + (payload.population().healthRelatedLossPercentage() == null ? "rate unavailable" : payload.population().healthRelatedLossPercentage() + "% of start") + ")"));
            document.add(new Paragraph("Total deaths: " + payload.population().totalDeaths()));
            document.add(new Paragraph("Health events: " + payload.healthEvents().size() + " | Products used: " + payload.productUse().size()));
            document.add(new Paragraph("\nPopulation changes"));
            payload.population().categoryCounts().forEach((key, value) -> {
                if (value == null || value == 0) return;
                try { document.add(new Paragraph(key + ": " + value)); }
                catch (DocumentException exception) { throw new PdfRenderException(exception); }
            });
            document.add(new Paragraph("\nProducts used"));
            if (payload.productUse().isEmpty()) {
                document.add(new Paragraph("No product-use record was found in this period."));
            } else {
                Map<String, List<SelectionReviewPayload.ProductUseItem>> grouped = new LinkedHashMap<>();
                payload.productUse().forEach(item -> grouped.computeIfAbsent(item.productType() + " · " + item.brandName() + " · " + (item.unit() == null ? "unit" : item.unit()), ignored -> new ArrayList<>()).add(item));
                // Product-use valuations follow the inventory ledger's PHP convention.
                var finance = payload.finance();
                boolean hasPhpValuation = finance != null && finance.currencyTotals() != null
                        && finance.currencyTotals().stream().anyMatch(group -> "PHP".equals(group.currency()));
                for (var group : grouped.entrySet()) {
                    var items = group.getValue();
                    BigDecimal total = items.stream().filter(item -> item.quantity() != null)
                            .map(SelectionReviewPayload.ProductUseItem::quantity)
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
                    boolean complete = items.stream().allMatch(item -> item.quantity() != null);
                    document.add(new Paragraph(group.getKey() + ": " + (complete ? total : items.size() + " recorded use(s), quantity incomplete")));
                    if (hasPhpValuation) {
                        for (var item : items) {
                            document.add(new Paragraph(pdfProductCost(item)));
                        }
                    }
                }
            }
            addPdfFinance(document, payload);
            document.add(new Paragraph("\nManager review"));
            document.add(new Paragraph("Status: " + response.reviewStatus() + " | Notes: "
                    + (response.managerNotes() == null ? "None" : response.managerNotes())));
            document.close();
            return output.toByteArray();
        } catch (DocumentException | PdfRenderException exception) {
            throw new IllegalStateException("Could not render selection review PDF", exception);
        }
    }

    private String pdfProductCost(SelectionReviewPayload.ProductUseItem item) {
        String quantity = item.quantity() == null ? "Quantity unavailable"
                : item.quantity().stripTrailingZeros().toPlainString() + (item.unit() == null ? "" : " " + item.unit());
        String rate = pdfAmount("PHP", item.unitCost());
        String cost = pdfAmount("PHP", item.calculatedCost());
        if (item.quantity() != null && item.unitCost() != null && item.calculatedCost() != null) {
            return quantity + " × " + rate + " = " + cost;
        }
        return quantity + " | Unit cost: " + rate + " | Use cost: " + cost;
    }

    private void addPdfFinance(Document document, SelectionReviewPayload payload) throws DocumentException {
        var finance = payload.finance();
        document.add(new Paragraph("\nRecorded batch finance"));
        if (finance == null) {
            document.add(new Paragraph("Finance was not recorded in this snapshot."));
            return;
        }
        String noCurrency = "Historical finance totals unavailable: currency was not recorded in this snapshot.";
        if (finance.currencyTotals() == null || finance.currencyTotals().isEmpty()) {
            document.add(new Paragraph(noCurrency));
            return;
        }
        boolean incompleteUsage = finance.recordsMayBeIncomplete() || finance.unvaluedUsageCount() > 0
                || payload.productUse().stream().anyMatch(item -> item.quantity() == null || item.calculatedCost() == null);
        for (var total : finance.currencyTotals()) {
            String currency = clean(total.currency());
            if (currency == null) {
                document.add(new Paragraph(noCurrency));
                continue;
            }
            boolean inventoryPartial = incompleteUsage || total.recordsMayBeIncomplete();
            boolean batchPartial = inventoryPartial || total.recordedExpense() == null
                    || total.productsConsumedCost() == null || total.totalRecordedBatchCost() == null;
            document.add(new Paragraph(currency));
            document.add(new Paragraph("Cash expense: " + pdfAmount(currency, total.recordedExpense())));
            document.add(new Paragraph("Inventory-use cost: " + pdfSubtotal(currency, total.productsConsumedCost(), inventoryPartial)));
            document.add(new Paragraph("Total recorded batch cost: " + pdfSubtotal(currency, total.totalRecordedBatchCost(), batchPartial)));
            if (batchPartial) {
                document.add(new Paragraph("Batch cost is partial. Some costs are unavailable in this currency."));
            }
            document.add(new Paragraph("Income: " + pdfAmount(currency, total.recordedIncome())
                    + " | Net cash flow: " + pdfAmount(currency, total.recordedNetCashFlow())));
        }
        document.add(new Paragraph("Net cash flow reflects recorded cash entries only."));
    }

    private String pdfAmount(String currency, BigDecimal value) {
        return value == null ? "unavailable" : currency + " " + value.stripTrailingZeros().toPlainString();
    }

    private String pdfSubtotal(String currency, BigDecimal value, boolean partial) {
        if (value == null || (partial && value.signum() == 0)) return "unavailable";
        return pdfAmount(currency, value) + (partial ? " (partial)" : "");
    }

    private Double round(double value, int scale) {
        return BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_UP).doubleValue();
    }

    private String defaultPurpose(String value) {
        String purpose = clean(value);
        return purpose == null ? "ROUTINE_REVIEW" : purpose;
    }

    private String clean(String value) {
        if (value == null) return null;
        String cleaned = value.trim();
        return cleaned.isBlank() ? null : cleaned;
    }

    private record Dates(LocalDate periodStart, LocalDate periodEnd, LocalDate asOfDate) {}

    private static class PdfRenderException extends RuntimeException {
        private PdfRenderException(DocumentException cause) { super(cause); }
    }
}

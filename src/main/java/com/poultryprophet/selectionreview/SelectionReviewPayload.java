package com.poultryprophet.selectionreview;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Versioned, explainable report payload. Every displayed value is either derived from a named
 * source category or explicitly marked unavailable; no score or recommendation is generated.
 */
public record SelectionReviewPayload(
        String reportTitle,
        String disclaimer,
        String payloadVersion,
        LocalDate periodStart,
        LocalDate periodEnd,
        LocalDate asOfDate,
        BatchOverview batch,
        PopulationSummary population,
        List<HealthEventItem> healthEvents,
        List<ProductUseItem> productUse,
        IncubationSummary incubation,
        FinanceSummary finance,
        List<DataAvailabilityItem> dataAvailability,
        SelectionSummary selectionSummary,
        SexCompositionSummary sexComposition,
        ReviewInstructions reviewInstructions
) {
    public record BatchOverview(
            Long batchId,
            String batchName,
            String bloodline,
            String source,
            int initialPopulation,
            int currentPopulation,
            String currentPopulationDisplay,
            long ageDays,
            String stageName,
            LocalDate startDate,
            LocalDate lastRecordedEventDate
    ) {}

    public record PopulationSummary(
            int initialPopulation,
            int currentPopulation,
            long calculatedPopulationFromEvents,
            boolean reconciliationRequired,
            String reconciliationMessage,
            long healthRelatedDeaths,
            Double healthRelatedLossPercentage,
            long totalDeaths,
            long accidentalDeaths,
            long predation,
            long missing,
            long returned,
            long transfersOut,
            long transfersIn,
            long sales,
            long culling,
            long countCorrections,
            long legacyMortalityRecords,
            int sourceEventCount,
            Map<String, Long> categoryCounts
    ) {}

    public record HealthEventItem(
            Long sourceEventId,
            LocalDate eventDate,
            String eventType,
            String title,
            String severity,
            int affectedCount,
            String details,
            String tags,
            Long recordedBy,
            Instant occurredAt
    ) {}

    public record ProductUseItem(
            Long sourceId,
            Instant recordedAt,
            String productType,
            String brandName,
            String productName,
            BigDecimal quantity,
            String unit,
            BigDecimal unitCost,
            BigDecimal calculatedCost,
            String costStatus,
            String purpose,
            String notes,
            Long recordedBy
    ) {}

    public record IncubationSummary(
            Long cycleId,
            String cycleName,
            String incubatorCode,
            LocalDate loadedDate,
            int eggsLoaded,
            LocalDate expectedHatchDate,
            LocalDate actualHatchDate,
            Integer hatchedCount,
            Integer unhatchedCount,
            Integer removedDamagedCount,
            Double hatchRate,
            String limitation
    ) {}

    public record FinanceSummary(
            LocalDate startDate,
            LocalDate endDate,
            BigDecimal recordedIncome,
            BigDecimal saleIncome,
            BigDecimal otherIncome,
            long saleTransactionCount,
            BigDecimal recordedExpense,
            BigDecimal recordedNetCashFlow,
            BigDecimal productsConsumedCost,
            BigDecimal totalRecordedBatchCost,
            BigDecimal recordedContribution,
            long postedTransactionCount,
            boolean recordsMayBeIncomplete,
            long unvaluedUsageCount,
            String limitation,
            List<CurrencyTotal> currencyTotals
    ) {
        public record CurrencyTotal(String currency, BigDecimal recordedIncome, BigDecimal saleIncome,
                                    BigDecimal otherIncome, long saleTransactionCount, BigDecimal recordedExpense,
                                    BigDecimal recordedNetCashFlow, BigDecimal productsConsumedCost,
                                    BigDecimal totalRecordedBatchCost, BigDecimal recordedContribution,
                                    long postedTransactionCount, boolean recordsMayBeIncomplete) {}

        /** Compatibility constructor for saved snapshots created before the sale breakdown. */
        public FinanceSummary(LocalDate startDate, LocalDate endDate, BigDecimal recordedIncome,
                              BigDecimal recordedExpense, BigDecimal recordedNetCashFlow,
                              BigDecimal productsConsumedCost, BigDecimal totalRecordedBatchCost,
                              BigDecimal recordedContribution, long postedTransactionCount,
                              boolean recordsMayBeIncomplete, String limitation) {
            this(startDate, endDate, recordedIncome, BigDecimal.ZERO, recordedIncome, 0L,
                    recordedExpense, recordedNetCashFlow, productsConsumedCost, totalRecordedBatchCost,
                    recordedContribution, postedTransactionCount, recordsMayBeIncomplete, 0, limitation, null);
        }
    }

    public record DataAvailabilityItem(
            String section,
            String status,
            int recordCount,
            LocalDate latestDate,
            String message
    ) {}

    public record SelectionSummary(
            Long sessionId,
            LocalDate selectionDate,
            String status,
            int evaluatedCount,
            int acceptedCount,
            int continueObservationCount,
            int notAcceptedCount,
            int otherCount,
            Double selectionRatePercent,
            Set<String> criterionCodes,
            Long reviewerId,
            String criteriaNotes,
            String notes
    ) {}

    /** Whole-batch sex count captured as of the report date. This is descriptive only. */
    public record SexCompositionSummary(
            Long recordId,
            LocalDate observedOn,
            int populationAsOfObservation,
            int maleCount,
            int femaleCount,
            int unclassifiedCount,
            Long recordedBy,
            String revisionReason,
            String notes
    ) {}

    public record ReviewInstructions(
            String status,
            String managerNotes,
            LocalDate nextReviewDate,
            String reviewedBy,
            Instant reviewedAt
    ) {}
}

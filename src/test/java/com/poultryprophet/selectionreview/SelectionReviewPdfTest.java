package com.poultryprophet.selectionreview;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.poultryprophet.batch.BatchService;
import com.poultryprophet.event.BatchEventRepository;
import com.poultryprophet.finance.FinancialTransactionRepository;
import com.poultryprophet.input.FarmInputLogRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SelectionReviewPdfTest {
    private static final String FEED = """
            {"productType":"FEED","brandName":"Starter","quantity":2.000,"unit":"kg",
             "unitCost":20.0000,"calculatedCost":40.00}
            """;
    private static final String UNVALUED_FEED = """
            {"productType":"FEED","brandName":"Starter","quantity":1,"unit":"kg","unitCost":20}
            """;

    @Test
    void adviserDemoSnapshotShowsSavedUseAndBatchCost() throws IOException {
        String pdf = export(FEED, """
                {"currencyTotals":[{"currency":"PHP","recordedExpense":0,"productsConsumedCost":40,
                 "totalRecordedBatchCost":40,"recordedIncome":0,"recordedNetCashFlow":0}]}
                """);
        assertThat(pdf).contains("Adviser Demo Batch", "2 kg × PHP 20 = PHP 40",
                "Cash expense: PHP 0", "Inventory-use cost: PHP 40", "Total recorded batch cost: PHP 40")
                .doesNotContain("partial");
    }

    @Test
    void printsEachFrozenCurrencyGroupEvenWhenItsInventoryValuationIsUnavailable() throws IOException {
        String pdf = export(FEED, """
                {"currencyTotals":[
                  {"currency":"PHP","recordedExpense":12.50,"productsConsumedCost":45,"totalRecordedBatchCost":57.50},
                  {"currency":"USD","recordedExpense":9,"recordedIncome":12,"recordedNetCashFlow":3,
                   "recordsMayBeIncomplete":true}]}
                """);
        assertThat(pdf).containsSubsequence("Cash expense: PHP 12.5", "Inventory-use cost: PHP 45",
                "Total recorded batch cost: PHP 57.5", "Cash expense: USD 9", "Inventory-use cost: unavailable",
                "Total recorded batch cost: unavailable");
        assertThat(pdf).contains("Income: USD 12", "Net cash flow: USD 3")
                .doesNotContain("USD 40", "USD 45", "66.5");
    }

    @Test
    void olderUnvaluedProductMarksTheSavedSubtotalPartialDespiteCompleteFlags() throws IOException {
        String pdf = export(FEED + "," + UNVALUED_FEED, """
                {"currencyTotals":[{"currency":"PHP","recordedExpense":5,"productsConsumedCost":40,
                 "totalRecordedBatchCost":45,"recordsMayBeIncomplete":false}]}
                """);
        assertThat(pdf).contains("2 kg × PHP 20 = PHP 40", "1 kg", "Use cost: unavailable",
                "Inventory-use cost: PHP 40 (partial)", "Total recorded batch cost: PHP 45 (partial)");
    }

    @Test
    void zeroKnownSubtotalWithMissingUsageIsUnavailable() throws IOException {
        String pdf = export("", """
                {"unvaluedUsageCount":1,"currencyTotals":[{"currency":"PHP","recordedExpense":0,
                 "productsConsumedCost":0,"totalRecordedBatchCost":0}]}
                """);
        assertThat(pdf).contains("Cash expense: PHP 0", "Inventory-use cost: unavailable",
                "Total recorded batch cost: unavailable", "partial")
                .doesNotContain("Total recorded batch cost: PHP 0");
    }

    @Test
    void explicitlyValuedFreeUseKeepsItsZeroCost() throws IOException {
        String pdf = export("""
                {"productType":"FEED","brandName":"Starter","quantity":1,"unit":"kg","unitCost":0,"calculatedCost":0}
                """, """
                {"currencyTotals":[{"currency":"PHP","recordedExpense":0,"productsConsumedCost":0,
                 "totalRecordedBatchCost":0}]}
                """);
        assertThat(pdf).contains("1 kg × PHP 0 = PHP 0", "Inventory-use cost: PHP 0", "Total recorded batch cost: PHP 0")
                .doesNotContain("partial");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"totalRecordedBatchCost\":999}", "{\"totalRecordedBatchCost\":999,\"currencyTotals\":[]}",
            "{\"currencyTotals\":[{\"totalRecordedBatchCost\":111}]}"})
    void legacyFinanceWithoutCurrencyCannotPresentMoneyAsPhp(String finance) throws IOException {
        String pdf = export(FEED, finance);
        assertThat(pdf).contains("currency was not recorded").doesNotContain("PHP", "999", "111");
    }

    private String export(String products, String finance) throws IOException {
        BatchSelectionReview saved = new BatchSelectionReview();
        saved.setId(44L);
        saved.setBatchId(7L);
        saved.setFarmId(3L);
        saved.setPeriodStart(LocalDate.of(2026, 11, 1));
        saved.setPeriodEnd(LocalDate.of(2026, 11, 30));
        saved.setVersionNumber(2);
        saved.setPayloadJson("""
                {"payloadVersion":"selection-review-v3",
                 "batch":{"batchName":"Adviser Demo Batch","stageName":"Brooding","currentPopulationDisplay":"10 / 10"},
                 "population":{"categoryCounts":{}},"healthEvents":[],"productUse":[%s],"finance":%s}
                """.formatted(products, finance));
        var repository = mock(BatchSelectionReviewRepository.class);
        when(repository.findByIdAndFarmIdAndBatchId(44L, 3L, 7L)).thenReturn(Optional.of(saved));
        var service = new SelectionReviewService(repository, mock(BatchEventRepository.class),
                mock(FarmInputLogRepository.class), null, mock(FinancialTransactionRepository.class),
                mock(BatchService.class), new ObjectMapper().registerModule(new JavaTimeModule()));

        try (var reader = new PdfReader(service.exportPdf(7L, 3L, 44L))) {
            var extractor = new PdfTextExtractor(reader);
            var text = new StringBuilder();
            for (int page = 1; page <= reader.getNumberOfPages(); page++) {
                text.append(extractor.getTextFromPage(page)).append(' ');
            }
            return text.toString().replaceAll("\\s+", " ");
        }
    }
}

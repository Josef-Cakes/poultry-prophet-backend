package com.poultryprophet.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.poultryprophet.batch.BatchService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

class BatchEventReportCountsTest {
    @Test
    void separatesBirdsReportedMissingFromDeathsAndDoesNotSubtractReturns() {
        var repository = mock(BatchEventRepository.class);
        when(repository.findAll(org.mockito.ArgumentMatchers.<Specification<BatchEvent>>any(), any(Sort.class)))
                .thenReturn(List.of(event(EventType.MISSING, 3), event(EventType.MISSING, 4),
                        event(EventType.FOUND_RETURNED, 2), event(EventType.HEALTH_DEATH, 5)));
        var service = new BatchEventService(repository, mock(BatchService.class), null, null, null, null);
        var report = service.report(1L, 2L, null, null, null, null, null, false, null);

        assertThat(report.birdsLost()).isEqualTo(5);
        assertThat(report.missingBirds()).isEqualTo(7);
    }

    private BatchEvent event(EventType type, int birds) {
        var event = new BatchEvent();
        event.setEventType(type);
        event.setAffectedCount(birds);
        return event;
    }
}

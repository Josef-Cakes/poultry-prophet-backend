package com.poultryprophet.alert;

import com.poultryprophet.analytics.Indicator;
import com.poultryprophet.analytics.ThresholdConfigRepository;
import com.poultryprophet.batch.Batch;
import com.poultryprophet.batch.BatchRepository;
import com.poultryprophet.batch.BatchService;
import com.poultryprophet.common.BadRequestException;
import com.poultryprophet.event.BatchEvent;
import com.poultryprophet.event.BatchEventRepository;
import com.poultryprophet.event.EventType;
import com.poultryprophet.event.MortalityRecordedEvent;
import com.poultryprophet.realtime.RealtimeNotificationService;
import com.poultryprophet.user.User;
import com.poultryprophet.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AlertServiceTest {

    @Mock private AlertRepository alertRepository;
    @Mock private SeverityClassifier severityClassifier;
    @Mock private ThresholdConfigRepository thresholdRepository;
    @Mock private RealtimeNotificationService realtime;
    @Mock private UserRepository userRepository;
    @Mock private BatchService batchService;
    @Mock private BatchRepository batchRepository;
    @Mock private BatchEventRepository batchEventRepository;

    @InjectMocks
    private AlertService service;

    @Test
    void createsWarningMortalityAlertLinkedToItsSourceEvent() {
        Batch batch = batch(52);
        User handler = handler("Pedro Santos");
        BatchEvent source = new BatchEvent();
        source.setId(99L);
        when(alertRepository.existsBySourceEvent_Id(99L)).thenReturn(false);
        when(batchRepository.getReferenceById(10L)).thenReturn(batch);
        when(userRepository.findById(21L)).thenReturn(Optional.of(handler));
        when(batchEventRepository.getReferenceById(99L)).thenReturn(source);
        when(alertRepository.save(any(Alert.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.onMortalityRecorded(new MortalityRecordedEvent(
                99L, 10L, 21L, LocalDate.of(2026, 9, 12), EventType.HEALTH_DEATH,
                3, 52, "Heat stress"));

        ArgumentCaptor<Alert> captor = ArgumentCaptor.forClass(Alert.class);
        verify(alertRepository).save(captor.capture());
        Alert alert = captor.getValue();
        assertThat(alert.getSourceEvent()).isSameAs(source);
        assertThat(alert.getIndicatorType()).isEqualTo("HEALTH_DEATH");
        assertThat(alert.getSeverity()).isEqualTo(Severity.WARNING);
        assertThat(alert.getBatchName()).isEqualTo("September flock");
        assertThat(alert.getHandlerName()).isEqualTo("Pedro Santos");
        assertThat(alert.getDeathCount()).isEqualTo(3);
        assertThat(alert.getCause()).isEqualTo("Heat stress");
        assertThat(alert.getOccurrenceDate()).isEqualTo(LocalDate.of(2026, 9, 12));
        verify(realtime).publishAlertCreated(alert);
    }

    @Test
    void createsWarningAlertForAccidentalDeath() {
        Batch batch = batch(42);
        User handler = handler("Pedro Santos");
        BatchEvent source = new BatchEvent();
        source.setId(100L);
        when(alertRepository.existsBySourceEvent_Id(100L)).thenReturn(false);
        when(batchRepository.getReferenceById(10L)).thenReturn(batch);
        when(userRepository.findById(21L)).thenReturn(Optional.of(handler));
        when(batchEventRepository.getReferenceById(100L)).thenReturn(source);
        when(alertRepository.save(any(Alert.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.onMortalityRecorded(new MortalityRecordedEvent(
                100L, 10L, 21L, LocalDate.of(2026, 9, 12), EventType.ACCIDENTAL_DEATH,
                10, 42, "Accidental death"));

        ArgumentCaptor<Alert> captor = ArgumentCaptor.forClass(Alert.class);
        verify(alertRepository).save(captor.capture());
        Alert alert = captor.getValue();
        assertThat(alert.getIndicatorType()).isEqualTo("ACCIDENTAL_DEATH");
        assertThat(alert.getSeverity()).isEqualTo(Severity.WARNING);
        assertThat(alert.getMessage()).contains("10 accidental deaths");
        verify(realtime).publishAlertCreated(alert);
    }

    @Test
    void correctedCauseUpdatesTheOriginalAlertAndKeepsAcknowledgement() {
        Alert alert = new Alert();
        alert.setBatchName("September flock");
        alert.setHandlerName("Pedro Santos");
        alert.setDeathCount(3);
        alert.setOccurrenceDate(LocalDate.of(2026, 9, 12));
        var acknowledged = java.time.Instant.parse("2026-09-12T10:00:00Z");
        alert.setAcknowledgedAt(acknowledged);
        when(alertRepository.findBySourceEvent_Id(99L)).thenReturn(Optional.of(alert));
        var type = EventType.DEATH_CONFIRMED_PREDATION;
        service.onDeathCauseChanged(new com.poultryprophet.event.DeathCauseChangedEvent(99L, type, type.deathCauseTitle()));
        assertThat(alert.getIndicatorType()).isEqualTo(type.name());
        assertThat(alert.getMessage()).contains("3 deaths", "confirmed predation").doesNotContain("health-related");
        assertThat(alert.getAcknowledgedAt()).isEqualTo(acknowledged);
        verify(alertRepository, never()).save(any());
    }

    @Test
    void usesCriticalSeverityWhenMortalityEmptiesTheBatch() {
        Batch batch = batch(0);
        when(alertRepository.existsBySourceEvent_Id(99L)).thenReturn(false);
        when(batchRepository.getReferenceById(10L)).thenReturn(batch);
        when(userRepository.findById(21L)).thenReturn(Optional.empty());
        when(batchEventRepository.getReferenceById(99L)).thenReturn(new BatchEvent());
        when(alertRepository.save(any(Alert.class))).thenAnswer(invocation -> invocation.getArgument(0));

        service.onMortalityRecorded(new MortalityRecordedEvent(
                99L, 10L, 21L, LocalDate.of(2026, 9, 13), EventType.HEALTH_DEATH,
                1, 0, "Unknown"));

        ArgumentCaptor<Alert> captor = ArgumentCaptor.forClass(Alert.class);
        verify(alertRepository).save(captor.capture());
        assertThat(captor.getValue().getSeverity()).isEqualTo(Severity.CRITICAL);
    }

    @Test
    void priorityPaginationUsesCriteriaOrderingInsteadOfUnsafePropertySorting() {
        when(alertRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(Page.empty());

        service.pageForFarm(7L, true, null, null, "priority", 0, 20);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(alertRepository).findAll(any(Specification.class), pageable.capture());
        assertThat(pageable.getValue().getSort().isUnsorted()).isTrue();
    }

    @Test
    void newestPaginationUsesStableEntityProperties() {
        when(alertRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(Page.empty());

        service.pageForFarm(7L, true, null, null, "newest", 0, 20);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(alertRepository).findAll(any(Specification.class), pageable.capture());
        assertThat(pageable.getValue().getSort().getOrderFor("createdAt").getDirection())
                .isEqualTo(Sort.Direction.DESC);
        assertThat(pageable.getValue().getSort().getOrderFor("id").getDirection())
                .isEqualTo(Sort.Direction.DESC);
    }

    @Test
    void rejectsUnknownAlertSort() {
        assertThatThrownBy(() -> service.pageForFarm(7L, true, null, null, "oldest", 0, 20))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Alert sort must be priority or newest");
    }

    private static Batch batch(int currentPopulation) {
        Batch batch = new Batch();
        batch.setId(10L);
        batch.setFarmId(7L);
        batch.setName("September flock");
        batch.setCurrentPopulation(currentPopulation);
        return batch;
    }

    private static User handler(String name) {
        User handler = new User();
        handler.setId(21L);
        handler.setFullName(name);
        return handler;
    }
}

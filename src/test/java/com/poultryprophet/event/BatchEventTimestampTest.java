package com.poultryprophet.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.poultryprophet.batch.Batch;
import com.poultryprophet.batch.BatchService;
import com.poultryprophet.common.DateValidationService;
import com.poultryprophet.event.dto.BatchEventResponse;
import com.poultryprophet.event.dto.CreateBatchEventRequest;
import com.poultryprophet.sync.CommandReceiptService;
import com.poultryprophet.sync.RemainingCommandService;
import com.poultryprophet.user.Role;
import com.poultryprophet.user.UserRepository;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BatchEventTimestampTest {
    private static final Instant RECORDED = Instant.parse("2026-11-30T18:11:43.123Z");
    private static final Instant RECEIVED = Instant.parse("2026-12-02T18:12:07Z");
    private static final LocalDate SELECTED_DAY = LocalDate.parse("2026-11-29");
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final Clock clock = Clock.fixed(RECEIVED, ZoneId.of("Asia/Manila"));
    private final CommandReceiptService receipts = mock(CommandReceiptService.class);
    private final BatchEventRepository repository = mock(BatchEventRepository.class);
    private final RemainingCommandService commands;

    BatchEventTimestampTest() {
        Batch batch = new Batch();
        batch.setHatchDate(LocalDate.parse("2026-10-01"));
        BatchService batches = mock(BatchService.class);
        when(batches.requireBatchForUpdate(7L, 2L)).thenReturn(batch);
        when(repository.save(any(BatchEvent.class))).thenAnswer(invocation -> {
            BatchEvent event = invocation.getArgument(0);
            event.setId(17L);
            event.setCreatedAt(RECEIVED);
            return event;
        });
        when(receipts.executeOnce(any(), any(), any(), any())).thenAnswer(invocation ->
                new CommandReceiptService.Execution<>(((Supplier<?>) invocation.getArgument(3)).get(), false));
        var events = new BatchEventService(repository, batches, null, mock(UserRepository.class),
                new DateValidationService(clock), null);
        commands = new RemainingCommandService(receipts, mapper, clock, events, null, null, null, null, null);
    }

    private BatchEventResponse submit(LocalDate day, Instant payloadTime, Instant envelopeTime) {
        var request = new CreateBatchEventRequest(day, EventType.BEHAVIOR_OBSERVATION, "Huddling",
                null, 0, null, null, UUID.randomUUID(), null, null, payloadTime, null);
        return commands.event(7L, 2L, 4L, request, envelopeTime).response().forRole(Role.HANDLER);
    }

    @Test
    void datedEnvelopeOnlyCommandRetainsRecordingTimeAndSelectedDay() {
        var response = submit(SELECTED_DAY, null, RECORDED);
        assertEquals(RECORDED, response.occurredAt());
        assertEquals(SELECTED_DAY, response.eventDate());
        assertEquals(RECEIVED, response.createdAt());
    }

    @Test
    void legacyNoonEnvelopeDoesNotReplaceExplicitRecordingInstant() {
        var response = submit(SELECTED_DAY, RECORDED, Instant.parse("2026-11-29T12:00:00Z"));
        assertEquals(RECORDED, response.occurredAt());
        assertEquals(SELECTED_DAY, response.eventDate());
    }

    @Test
    void missingDateUsesTheEnvelopeFarmDayEvenWhenReceivedDaysLater() {
        var response = submit(null, null, RECORDED);
        assertEquals(LocalDate.parse("2026-12-01"), response.eventDate());
        assertEquals(RECORDED, response.occurredAt());
    }

    @Test
    void directDateOnlyLegacyRequestHasNoInventedOccurrence() {
        var response = submit(SELECTED_DAY, null, null);
        assertNull(response.occurredAt());
        assertEquals(SELECTED_DAY, response.eventDate());
        assertEquals(RECEIVED, response.createdAt());
    }
}

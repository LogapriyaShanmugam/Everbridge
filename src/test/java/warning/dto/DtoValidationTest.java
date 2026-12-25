package warning.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class DtoValidationTest {

    @ParameterizedTest
    @ValueSource(longs = {0, -1, Long.MIN_VALUE})
    void alertIdMustBePositiveEverywhere(long alertId) {
        assertThrows(IllegalArgumentException.class, () -> new DispatchRequest(alertId));
        assertThrows(IllegalArgumentException.class, () -> new FailurePage(alertId, 10, 0));
        assertThrows(IllegalArgumentException.class, () -> AlertIds.requirePositive(alertId));
    }

    @ParameterizedTest
    @CsvSource({"0,0", "51,0", "-1,0", "10,-1"})
    void failurePageRejectsLimitOrOffsetOutOfRange(int limit, int offset) {
        assertThrows(IllegalArgumentException.class, () -> new FailurePage(101, limit, offset));
    }

    @ParameterizedTest
    @CsvSource({"1,0", "50,0", "25,1000"})
    void failurePageAcceptsTheInclusiveBounds(int limit, int offset) {
        FailurePage page = new FailurePage(101, limit, offset);
        assertEquals(limit, page.limit());
        assertEquals(offset, page.offset());
    }

    @Test
    void dispatchResultCountsMustAddUp() {
        assertEquals(8, DispatchResult.processed(101, 6, 2).attempted());
        assertEquals(new DispatchResult(101, DispatchOutcome.BUSY, 0, 0, 0), DispatchResult.busy(101));
        assertEquals(new DispatchResult(101, DispatchOutcome.NO_WORK, 0, 0, 0), DispatchResult.noWork(101));
        assertThrows(IllegalArgumentException.class,
                () -> new DispatchResult(101, DispatchOutcome.PROCESSED, 8, 6, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new DispatchResult(101, DispatchOutcome.BUSY, 1, 1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new DispatchResult(101, DispatchOutcome.PROCESSED, 0, 0, 0));
    }

    @Test
    void channelSummaryTotalCoversEveryStatus() {
        assertThrows(IllegalArgumentException.class, () -> new ChannelSummary(Channel.SMS, 5, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new ChannelSummary(null, 0, 0, 0, 0));
    }

    @Test
    void aViolationNamesTheFieldTheRuleAndTheValue() {
        IllegalArgumentException tooLarge =
                assertThrows(IllegalArgumentException.class, () -> new FailurePage(101, 51, 0));
        assertEquals("limit must be between 1 and 50, got 51", tooLarge.getMessage());

        IllegalArgumentException several =
                assertThrows(IllegalArgumentException.class, () -> new FailurePage(0, 0, -1));
        assertEquals("alertId must be positive, got 0", several.getMessage(),
                "with several broken rules, the first field in declaration order is named");
        assertEquals("offset must not be negative, got -1",
                assertThrows(IllegalArgumentException.class, () -> new FailurePage(101, 10, -1)).getMessage());

        IllegalArgumentException crossField =
                assertThrows(IllegalArgumentException.class, () -> new ChannelSummary(Channel.SMS, 5, 1, 1, 1));
        assertEquals("total must equal pending plus sent plus failed", crossField.getMessage());
    }

    @Test
    void missingOrBlankValuesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new FailedDelivery(1005, null, Channel.SMS, "REJECTED"));
        assertThrows(IllegalArgumentException.class, () -> new FailedDelivery(1005, "Chitra Iyer", null, "REJECTED"));
        assertThrows(IllegalArgumentException.class, () -> new FailedDelivery(1005, "Chitra Iyer", Channel.SMS, " "));
        assertThrows(IllegalArgumentException.class, () -> new FailedDelivery(0, "Chitra Iyer", Channel.SMS, "REJECTED"));
        assertThrows(IllegalArgumentException.class,
                () -> new DispatchResult(101, null, 0, 0, 0));
    }

    @Test
    void dtosExposeExactlyTheRequiredFields() {
        assertEquals(List.of("alertId"), fields(DispatchRequest.class));
        assertEquals(List.of("alertId", "outcome", "attempted", "sent", "failed"), fields(DispatchResult.class));
        assertEquals(List.of("channel", "total", "pending", "sent", "failed"), fields(ChannelSummary.class));
        assertEquals(List.of("alertId", "limit", "offset"), fields(FailurePage.class));
        assertEquals(List.of("deliveryId", "displayName", "channel", "errorCode"), fields(FailedDelivery.class));
    }

    @Test
    void dtosAreImmutableRecords() {
        for (Class<?> type : List.of(DispatchRequest.class, DispatchResult.class, ChannelSummary.class,
                FailurePage.class, FailedDelivery.class)) {
            assertTrue(type.isRecord(), type + " should be a record");
        }
    }

    private static List<String> fields(Class<?> recordType) {
        return Arrays.stream(recordType.getRecordComponents()).map(RecordComponent::getName).toList();
    }
}

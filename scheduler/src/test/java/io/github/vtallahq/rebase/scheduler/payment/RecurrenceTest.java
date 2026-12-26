package io.github.vtallahq.rebase.scheduler.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vtallahq.rebase.scheduler.payment.Recurrence.Frequency;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import org.junit.jupiter.api.Test;

class RecurrenceTest {
  private static final LocalTime NINE = LocalTime.of(9, 0);

  @Test
  void monthlyOnThe31stReturnsToThe31stAfterAShortMonth() {
    Recurrence r = monthlyFrom(LocalDate.of(2027, 1, 31), null);

    assertThat(r.dateOf(1)).contains(LocalDate.of(2027, 2, 28));
    assertThat(r.dateOf(2)).contains(LocalDate.of(2027, 3, 31));
  }

  @Test
  void keepsTheLocalTimeWhenTheOffsetChanges() {
    // New York is used because its rules did not change in 2026.
    Recurrence r =
        new Recurrence(
            Frequency.WEEKLY, 1, LocalDate.of(2026, 3, 4), null, NINE, "America/New_York");

    assertThat(r.dueAt(0)).contains(Instant.parse("2026-03-04T14:00:00Z"));
    assertThat(r.dueAt(1)).contains(Instant.parse("2026-03-11T13:00:00Z"));
  }

  @Test
  void theEndDateIsIncludedAndNothingFollowsIt() {
    Recurrence r = monthlyFrom(LocalDate.of(2027, 1, 15), LocalDate.of(2027, 2, 15));

    assertThat(r.dueAt(1)).isPresent();
    assertThat(r.dueAt(2)).isEmpty();
  }

  @Test
  void anUnknownZoneFailsOnlyWhenTheTimeIsNeeded() {
    Recurrence r =
        new Recurrence(Frequency.DAILY, 1, LocalDate.of(2027, 1, 1), null, NINE, "Mars/Base");

    assertThatThrownBy(() -> r.dueAt(0)).isInstanceOf(DateTimeException.class);
  }

  private static Recurrence monthlyFrom(LocalDate start, LocalDate end) {
    return new Recurrence(Frequency.MONTHLY, 1, start, end, NINE, "America/Toronto");
  }
}

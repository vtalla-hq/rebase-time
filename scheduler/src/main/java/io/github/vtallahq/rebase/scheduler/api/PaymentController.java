package io.github.vtallahq.rebase.scheduler.api;

import io.github.vtallahq.rebase.scheduler.payment.Payment;
import io.github.vtallahq.rebase.scheduler.payment.PaymentStatus;
import io.github.vtallahq.rebase.scheduler.payment.Recurrence;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/payments")
class PaymentController {

  /** Exactly one of {@code localDateTime} and {@code recurrence} is set. */
  record NewPayment(
      @NotNull UUID customerId,
      @NotBlank String paymentType,
      @NotBlank @Size(max = 200) String payee,
      @Positive long amountCents,
      @Pattern(regexp = "[A-Z]{3}") String currency,
      @NotBlank String zoneId,
      LocalDateTime localDateTime,
      @Valid NewRecurrence recurrence) {}

  record NewRecurrence(
      @NotNull Recurrence.Frequency frequency,
      @Min(1) @Max(1000) int interval,
      @NotNull LocalDate startDate,
      LocalDate endDate,
      @NotNull LocalTime localTime) {}

  record PaymentView(
      UUID id,
      UUID customerId,
      String paymentType,
      String payee,
      long amountCents,
      String currency,
      String storageCase,
      Instant dueAt,
      LocalDateTime localDateTime,
      String zoneId,
      NewRecurrence recurrence,
      int occurrenceNo,
      PaymentStatus status,
      String heldReason,
      Instant writtenAt,
      String writerAppVersion,
      String tzdbVersion,
      long rowVersion) {
    static PaymentView of(Payment p) {
      Recurrence r = p.recurrence();
      return new PaymentView(
          p.id(),
          p.customerId(),
          p.paymentType(),
          p.payee(),
          p.amountCents(),
          p.currency(),
          p.storageCase().name(),
          p.dueAt(),
          p.localDateTime(),
          p.zoneId(),
          r == null
              ? null
              : new NewRecurrence(
                  r.frequency(), r.interval(), r.startDate(), r.endDate(), r.localTime()),
          p.occurrenceNo(),
          p.status(),
          p.heldReason(),
          p.writtenAt(),
          p.writerAppVersion(),
          p.tzdbVersion(),
          p.rowVersion());
    }
  }

  record PaymentPage(List<PaymentView> items, UUID nextCursor) {}

  record RunView(String runKey, int occurrenceNo, Instant dueAt, Instant ranAt, long amountCents) {}

  enum HeldDecision {
    RUN_NOW,
    SKIP
  }

  record Decision(@NotNull HeldDecision decision, @NotBlank @Size(max = 500) String reason) {}

  record Cancellation(@NotBlank @Size(max = 500) String reason) {}

  private final PaymentService service;

  PaymentController(PaymentService service) {
    this.service = service;
  }

  @PostMapping
  ResponseEntity<PaymentView> book(
      @Valid @RequestBody NewPayment body,
      @RequestHeader(name = "Idempotency-Key", required = false) @Size(min = 1, max = 200)
          String idempotencyKey) {
    PaymentService.Booking booking = service.book(body, idempotencyKey);
    return ResponseEntity.status(booking.created() ? HttpStatus.CREATED : HttpStatus.OK)
        .body(PaymentView.of(booking.payment()));
  }

  @GetMapping("/{id}")
  PaymentView get(@PathVariable UUID id) {
    return PaymentView.of(service.get(id));
  }

  @GetMapping
  PaymentPage list(
      @RequestParam(required = false) UUID customerId,
      @RequestParam(required = false) PaymentStatus status,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
    List<PaymentView> items =
        service.page(customerId, status, cursor, limit).stream().map(PaymentView::of).toList();
    return new PaymentPage(items, items.size() < limit ? null : items.getLast().id());
  }

  @GetMapping("/{id}/runs")
  List<RunView> runs(@PathVariable UUID id) {
    return service.runs(id);
  }

  @PostMapping("/{id}/cancel")
  PaymentView cancel(
      @PathVariable UUID id, @Valid @RequestBody Cancellation body, Authentication caller) {
    return PaymentView.of(service.cancel(id, body.reason(), caller.getName()));
  }

  /** Answers a HELD payment. */
  @PostMapping("/{id}/decision")
  PaymentView decide(
      @PathVariable UUID id, @Valid @RequestBody Decision body, Authentication caller) {
    return PaymentView.of(service.decide(id, body.decision(), body.reason(), caller.getName()));
  }
}

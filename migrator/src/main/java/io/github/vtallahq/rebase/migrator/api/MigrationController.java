package io.github.vtallahq.rebase.migrator.api;

import io.github.vtallahq.rebase.migrator.migration.LateAction;
import io.github.vtallahq.rebase.migrator.migration.MigrationRow;
import io.github.vtallahq.rebase.migrator.migration.MigrationService;
import io.github.vtallahq.rebase.migrator.migration.RowState;
import io.github.vtallahq.rebase.rules.Outcome;
import io.github.vtallahq.rebase.scheduler.api.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** docs/openapi.yaml, tag migrator. SecurityConfiguration lets only operators past the GETs. */
@RestController
@RequestMapping("/api/v1")
class MigrationController {
  record NewMigration(
      @NotBlank @Size(max = 200) String name,
      @NotBlank String fromTzdb,
      @NotBlank String toTzdb,
      @Min(1) @Max(10_000) Integer batchSize) {}

  record Start(@NotNull @Min(1) @Max(100) Integer percent) {}

  record Because(@NotBlank @Size(max = 500) String reason) {}

  enum Answer {
    APPROVE,
    REJECT,
    ACCEPT_FAILURE
  }

  record Decision(
      @NotNull Answer decision, Instant dueAt, @NotBlank @Size(max = 500) String reason) {}

  record NewPolicy(@NotNull LateAction policy) {}

  record RowPage(List<RowView> items, UUID nextCursor) {}

  private final MigrationService service;
  private final Queries queries;

  MigrationController(MigrationService service, Queries queries) {
    this.service = service;
    this.queries = queries;
  }

  @PostMapping("/migrations")
  @ResponseStatus(HttpStatus.ACCEPTED)
  MigrationView create(@Valid @RequestBody NewMigration body, Authentication caller) {
    return queries.view(
        service.create(
            body.name(),
            body.fromTzdb(),
            body.toTzdb(),
            body.batchSize() == null ? 100 : body.batchSize(),
            caller.getName()));
  }

  @GetMapping("/migrations")
  List<MigrationView> list() {
    return queries.migrations(Integer.MAX_VALUE);
  }

  @GetMapping("/migrations/{id}")
  MigrationView get(@PathVariable UUID id) {
    return queries.view(service.get(id));
  }

  @PostMapping("/migrations/{id}/start")
  MigrationView start(
      @PathVariable UUID id, @Valid @RequestBody Start body, Authentication caller) {
    return queries.view(service.start(id, body.percent(), caller.getName()));
  }

  @PostMapping("/migrations/{id}/pause")
  MigrationView pause(
      @PathVariable UUID id, @Valid @RequestBody Because body, Authentication caller) {
    return queries.view(service.pause(id, body.reason(), caller.getName()));
  }

  @PostMapping("/migrations/{id}/cancel")
  MigrationView cancel(
      @PathVariable UUID id, @Valid @RequestBody Because body, Authentication caller) {
    return queries.view(service.cancel(id, body.reason(), caller.getName()));
  }

  @PostMapping("/migrations/{id}/revert")
  @ResponseStatus(HttpStatus.ACCEPTED)
  MigrationView revert(
      @PathVariable UUID id, @Valid @RequestBody Because body, Authentication caller) {
    return queries.view(service.revert(id, body.reason(), caller.getName()));
  }

  @GetMapping("/migrations/{id}/rows")
  RowPage rows(
      @PathVariable UUID id,
      @RequestParam(required = false) RowState state,
      @RequestParam(required = false) Outcome classification,
      @RequestParam(required = false) String reasonCode,
      @RequestParam(required = false) UUID cursor,
      @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
    service.get(id);
    List<MigrationRow> rows = queries.rows(id, state, classification, reasonCode, cursor, limit);
    return new RowPage(
        rows.stream().map(queries::view).toList(),
        Queries.next(rows, limit, MigrationRow::paymentId));
  }

  @PostMapping("/migrations/{id}/rows/{paymentId}/decision")
  RowView decide(
      @PathVariable UUID id,
      @PathVariable UUID paymentId,
      @Valid @RequestBody Decision body,
      Authentication caller) {
    if (body.decision() == Answer.ACCEPT_FAILURE) {
      return queries.view(service.acceptFailure(id, paymentId, body.reason(), caller.getName()));
    }
    boolean approve = body.decision() == Answer.APPROVE;
    if (approve && body.dueAt() == null) {
      throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "APPROVE needs dueAt");
    }
    return queries.view(
        service.decide(
            id, paymentId, approve ? body.dueAt() : null, body.reason(), caller.getName()));
  }

  @PostMapping("/migrations/{id}/rows/{paymentId}/revert")
  RowView revertRow(
      @PathVariable UUID id,
      @PathVariable UUID paymentId,
      @Valid @RequestBody Because body,
      Authentication caller) {
    return queries.view(service.revertRow(id, paymentId, body.reason(), caller.getName()));
  }

  @GetMapping("/audit")
  AuditPage audit(
      @RequestParam(required = false) UUID migrationId,
      @RequestParam(required = false) UUID paymentId,
      @RequestParam(required = false) Long cursor,
      @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
    return queries.audit(migrationId, paymentId, cursor, limit);
  }

  @GetMapping("/late-policies")
  List<MigrationService.Policy> policies() {
    return service.policies();
  }

  @PutMapping("/late-policies/{paymentType}")
  MigrationService.Policy setPolicy(
      @PathVariable String paymentType, @Valid @RequestBody NewPolicy body, Authentication caller) {
    return service.setPolicy(paymentType, body.policy(), caller.getName());
  }
}

package io.github.vtallahq.rebase.scheduler.api;

import static io.github.vtallahq.rebase.scheduler.payment.PaymentRepository.utc;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/customers")
class CustomerController {
  record NewCustomer(
      @NotBlank @Size(max = 200) String displayName,
      @NotNull @Pattern(regexp = "[A-Z]{2}(-[A-Z0-9]{1,3})?") String region) {}

  record CustomerView(UUID id, String displayName, String region) {}

  private final JdbcClient jdbc;
  private final Clock clock;

  CustomerController(JdbcClient jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  CustomerView create(@Valid @RequestBody NewCustomer body) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            INSERT INTO customer (id, display_name, region, created_at)
            VALUES (:id, :name, :region, :now)
            """)
        .param("id", id)
        .param("name", body.displayName())
        .param("region", body.region())
        .param("now", utc(clock.instant()))
        .update();
    return new CustomerView(id, body.displayName(), body.region());
  }

  @GetMapping("/{id}")
  CustomerView get(@PathVariable UUID id) {
    return jdbc.sql("SELECT id, display_name, region FROM customer WHERE id = :id")
        .param("id", id)
        .query(CustomerView.class)
        .optional()
        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "No customer " + id));
  }
}

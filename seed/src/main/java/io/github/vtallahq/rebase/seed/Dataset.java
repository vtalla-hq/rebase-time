package io.github.vtallahq.rebase.seed;

import java.util.List;

/** Everything one seed produces. {@code answers} must never reach the database. */
public record Dataset(
    List<Customer> customers,
    List<PaymentRow> payments,
    List<AppRelease> appReleases,
    List<AnswerKey.Answer> answers) {}

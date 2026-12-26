package io.github.vtallahq.rebase.seed;

import java.time.Instant;

/** A row of app_release: rules a version is known to have run with. */
public record AppRelease(String appVersion, String tzdbVersion, Instant firstSeenAt) {}

package io.github.vtallahq.rebase.scheduler.payment;

/** How a row records its time. Only LOCAL_ZONE and RECURRING are written by the current API. */
public enum StorageCase {
  LOCAL_ZONE,
  UTC_ZONE,
  UTC_ONLY,
  RECURRING
}

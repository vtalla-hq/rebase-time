package io.github.vtallahq.rebase.scheduler.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** Becomes an RFC 9457 problem response. */
public class ApiException extends ErrorResponseException {
  public ApiException(HttpStatus status, String detail) {
    super(status, ProblemDetail.forStatusAndDetail(status, detail), null);
  }
}

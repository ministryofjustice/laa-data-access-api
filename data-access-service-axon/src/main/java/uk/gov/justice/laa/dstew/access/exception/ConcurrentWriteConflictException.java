package uk.gov.justice.laa.dstew.access.exception;

import uk.gov.justice.laa.dstew.access.observability.logging.ClientFacingException;

/**
 * Raised when a command still fails with a concurrent-write or lock failure after its retry.
 *
 * <p>Another request changed the same resource at the same time; the caller can safely retry. The
 * underlying failure is kept as the cause.
 */
public class ConcurrentWriteConflictException extends RuntimeException
    implements ClientFacingException {

  public static final String MESSAGE =
      "The resource was changed by a concurrent request; retry the request";

  public ConcurrentWriteConflictException(Throwable cause) {
    super(MESSAGE, cause);
  }
}

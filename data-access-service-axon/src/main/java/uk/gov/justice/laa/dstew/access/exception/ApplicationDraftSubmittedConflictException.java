package uk.gov.justice.laa.dstew.access.exception;

import java.util.UUID;
import uk.gov.justice.laa.dstew.access.ExcludeFromGeneratedCodeCoverage;
import uk.gov.justice.laa.dstew.access.observability.logging.ClientFacingException;

/** Raised when a draft-only operation targets a submitted Application. */
@ExcludeFromGeneratedCodeCoverage
public class ApplicationDraftSubmittedConflictException extends RuntimeException
    implements ClientFacingException {

  public ApplicationDraftSubmittedConflictException(UUID applicationId) {
    super("Application " + applicationId + " has already been submitted");
  }
}

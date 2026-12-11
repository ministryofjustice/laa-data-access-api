package uk.gov.justice.laa.dstew.access.exception;

/** The exception thrown when the OPA policy engine cannot give a usable decision. */
public class OpaUnavailableException extends RuntimeException {
  public OpaUnavailableException(String message) {
    super(message);
  }

  public OpaUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}

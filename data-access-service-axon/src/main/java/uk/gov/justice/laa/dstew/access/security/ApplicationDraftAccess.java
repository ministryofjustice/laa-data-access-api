package uk.gov.justice.laa.dstew.access.security;

import org.springframework.security.access.AccessDeniedException;

/** Allows delegated providers and caseworkers to access any open Application draft. */
public final class ApplicationDraftAccess {
  private ApplicationDraftAccess() {}

  /** Rejects callers without a delegated provider or caseworker scope. */
  public static void requireAccess() {
    var scopes = SecurityHelper.getScopes();
    if (!scopes.contains(SecurityHelper.ACCESS_AS_PROVIDER)
        && !scopes.contains(SecurityHelper.ACCESS_AS_USER)) {
      throw new AccessDeniedException("Caller cannot access Application drafts");
    }
  }
}

package uk.gov.justice.laa.dstew.access.security;

import org.springframework.security.access.AccessDeniedException;

/** Provider scope is required for draft writes and visibility. */
public final class DraftAccess {
  private DraftAccess() {}

  public static boolean isProvider() {
    return SecurityHelper.getScopes().contains(SecurityHelper.ACCESS_AS_PROVIDER);
  }

  public static void requireProvider() {
    if (!isProvider()) {
      throw new AccessDeniedException("Draft access requires provider scope");
    }
  }
}

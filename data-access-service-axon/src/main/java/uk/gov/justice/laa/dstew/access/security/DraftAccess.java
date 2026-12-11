package uk.gov.justice.laa.dstew.access.security;

import java.util.Set;
import org.springframework.security.access.AccessDeniedException;

/** Provider scope is required for draft writes and visibility. */
public final class DraftAccess {
  private DraftAccess() {}

  public static boolean isProvider() {
    return isProvider(SecurityHelper.getScopes());
  }

  private static boolean isProvider(Set<String> scopes) {
    return scopes.contains(SecurityHelper.ACCESS_AS_PROVIDER);
  }

  public static void requireProvider() {
    requireProvider(SecurityHelper.getScopes());
  }

  public static void requireProvider(Set<String> scopes) {
    if (!isProvider(scopes)) {
      throw new AccessDeniedException("Draft access requires provider scope");
    }
  }
}

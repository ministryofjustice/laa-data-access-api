package uk.gov.justice.laa.dstew.access.testutils;

import java.util.Optional;
import java.util.Set;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;

/** Builds provider callers for tests that exercise application-draft authorization. */
public final class AuthenticatedCallerFixture {

  private AuthenticatedCallerFixture() {}

  public static AuthenticatedCaller providerForOffice(String officeCode) {
    return new AuthenticatedCaller(
        Optional.empty(), Set.of("access_as_provider"), Set.of(officeCode), Set.of());
  }
}

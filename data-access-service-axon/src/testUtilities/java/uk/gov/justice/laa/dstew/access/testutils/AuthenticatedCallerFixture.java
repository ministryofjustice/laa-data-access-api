package uk.gov.justice.laa.dstew.access.testutils;

import java.util.Optional;
import java.util.Set;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;

/** Provides minimum caller facts for command tests that record Application evidence. */
public final class AuthenticatedCallerFixture {
  private AuthenticatedCallerFixture() {}

  public static AuthenticatedCaller providerForOffice(String officeCode) {
    return new AuthenticatedCaller(
        Optional.empty(), Set.of("access_as_provider"), Set.of(officeCode), Set.of());
  }
}

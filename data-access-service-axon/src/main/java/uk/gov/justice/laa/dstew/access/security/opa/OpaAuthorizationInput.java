package uk.gov.justice.laa.dstew.access.security.opa;

import java.util.List;
import java.util.Set;

/**
 * What OPA is asked to decide. Every value comes from the validated token or the handler, never
 * from a header the caller sets.
 *
 * @param operationId OpenAPI operation id of the endpoint being called
 * @param callingApp calling application name, for example {@code CIVIL_MANAGE}
 * @param scopes delegated scopes in the token
 * @param officeCodes office codes from the {@code LAA_ACCOUNTS} claim
 */
public record OpaAuthorizationInput(
    String operationId, String callingApp, Set<String> scopes, List<String> officeCodes) {}

package uk.gov.justice.laa.dstew.access.security;

import static uk.gov.justice.laa.dstew.access.security.SecurityHelper.ACCESS_AS_PROVIDER;
import static uk.gov.justice.laa.dstew.access.security.SecurityHelper.ACCESS_AS_USER;

import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/** Authorizes writes to resources owned by a provider office code. */
@Component
public class OfficeCodeWriteAccessPolicy {

  /** Requires the supplied caller to be able to write every protected resource. */
  public void requireWriteAccess(
      Collection<ProtectedResource> protectedResources, AuthenticatedCaller caller) {
    Objects.requireNonNull(protectedResources, "protectedResources must not be null");
    if (protectedResources.isEmpty()) {
      throw new IllegalStateException("Write access resolution must return at least one resource");
    }
    protectedResources.forEach(
        protectedResource -> {
          Objects.requireNonNull(protectedResource, "protectedResource must not be null");
          requireOfficeCodeWriteAccess(protectedResource.officeCode(), caller);
        });
  }

  /** Requires the supplied caller to be able to write a resource with the supplied office code. */
  public void requireOfficeCodeWriteAccess(String resourceOfficeCode, AuthenticatedCaller caller) {
    Objects.requireNonNull(caller, "caller must not be null");
    Set<String> scopes = caller.delegatedScopes();
    if (scopes.contains(ACCESS_AS_PROVIDER)) {
      requireProviderOfficeAccess(resourceOfficeCode, caller.providerOfficeCodes());
      return;
    }
    if (scopes.contains(ACCESS_AS_USER)) {
      return;
    }
    throw new AccessDeniedException("Token does not contain a supported write access scope");
  }

  /** Requires provider scope and entitlement to the resource's recorded office. */
  public void requireProviderOfficeCodeWriteAccess(
      String resourceOfficeCode, AuthenticatedCaller caller) {
    Objects.requireNonNull(caller, "caller must not be null");
    if (!caller.delegatedScopes().contains(ACCESS_AS_PROVIDER)) {
      throw new AccessDeniedException("Token does not contain provider scope");
    }
    requireProviderOfficeAccess(resourceOfficeCode, caller.providerOfficeCodes());
  }

  /** Requires provider scope without resolving or disclosing a resource's ownership. */
  public void requireProviderScope(AuthenticatedCaller caller) {
    Objects.requireNonNull(caller, "caller must not be null");
    if (!caller.delegatedScopes().contains(ACCESS_AS_PROVIDER)) {
      throw new AccessDeniedException("Token does not contain provider scope");
    }
  }

  private void requireProviderOfficeAccess(
      String resourceOfficeCode, Set<String> permittedOfficeCodes) {
    String normalisedResourceOfficeCode = normalise(resourceOfficeCode);

    if (normalisedResourceOfficeCode == null
        || !permittedOfficeCodes.contains(normalisedResourceOfficeCode)) {
      throw new AccessDeniedException("Caller is not authorised to write this resource");
    }
  }

  private String normalise(String officeCode) {
    if (officeCode == null) {
      return null;
    }
    String trimmedOfficeCode = officeCode.trim();
    return trimmedOfficeCode.isEmpty() ? null : trimmedOfficeCode;
  }
}

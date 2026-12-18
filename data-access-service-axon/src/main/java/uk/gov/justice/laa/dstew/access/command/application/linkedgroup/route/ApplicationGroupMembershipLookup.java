package uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route;

import java.util.Optional;
import java.util.UUID;

/** Non-locking view of committed group membership; exposes no command-side mutations. */
public interface ApplicationGroupMembershipLookup {
  Optional<ApplicationGroupRouteMembership> findMembershipByApplicationId(UUID applicationId);
}

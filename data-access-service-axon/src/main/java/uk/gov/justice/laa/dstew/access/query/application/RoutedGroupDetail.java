package uk.gov.justice.laa.dstew.access.query.application;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.modelling.StateManager;
import org.jspecify.annotations.Nullable;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupAggregate;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedGroupMembers;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupMembershipLookup;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupRouteKind;
import uk.gov.justice.laa.dstew.access.query.application.linkedgroup.LinkedApplicationGroupReadModel;
import uk.gov.justice.laa.dstew.access.query.utils.security.ReadAccessScope;

/** Group and member summaries for a single Application detail read. */
record RoutedGroupDetail(
    @Nullable LinkedApplicationGroupReadModel group,
    Map<UUID, LinkedApplicationMemberDetails> members) {
  static RoutedGroupDetail read(
      UUID applicationId,
      ReadAccessScope scope,
      ApplicationGroupMembershipLookup routes,
      StateManager states,
      ProcessingContext context) {
    for (int attempt = 0; attempt < 2; attempt++) {
      var route =
          routes
              .findMembershipByApplicationId(applicationId)
              .orElseThrow(
                  () ->
                      new IllegalStateException(
                          "Missing route for submitted application " + applicationId));
      if (route.getRouteKind() == ApplicationGroupRouteKind.STANDALONE) {
        return new RoutedGroupDetail(null, Map.of());
      }
      var aggregate =
          states
              .loadEntity(LinkedApplicationGroupAggregate.class, route.getGroupId(), context)
              .join();
      if (aggregate == null
          || aggregate.getState().isDissolved()
          || !aggregate.getState().memberIdsOrEmpty().contains(applicationId)) {
        // A concurrent unlink or move can commit between the route and group reads.
        continue;
      }
      var group = aggregate.getState();
      var members = List.copyOf(group.memberIdsOrEmpty());
      var summaries =
          LinkedGroupMembers.load(
                  states,
                  members.stream().filter(id -> !id.equals(applicationId)).toList(),
                  context)
              .entrySet()
              .stream()
              .collect(
                  Collectors.toMap(Map.Entry::getKey, entry -> summary(entry.getValue(), scope)));
      return new RoutedGroupDetail(
          LinkedApplicationGroupReadModel.builder()
              .groupId(group.getGroupId())
              .leadApplicationId(group.getLeadApplicationId())
              .memberIds(members)
              .version(group.getGroupVersion())
              .build(),
          summaries);
    }
    throw new IllegalStateException("Cannot resolve current group membership for " + applicationId);
  }

  private static LinkedApplicationMemberDetails summary(
      ApplicationState state, ReadAccessScope scope) {
    var data =
        state
            .content()
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "Missing linked application content for " + state.getApplicationId()));
    if (!scope.permitsOfficeCode(ApplicationReadModelAssembler.officeCode(data))
        || data.client() == null
        || data.client().getFirstName() == null
        || data.client().getLastName() == null
        || data.laaReference() == null) {
      throw new IllegalStateException(
          "Linked application summary unavailable for " + state.getApplicationId());
    }
    return new LinkedApplicationMemberDetails(
        data.laaReference(),
        state.getStatus(),
        data.client().getFirstName(),
        data.client().getLastName());
  }
}

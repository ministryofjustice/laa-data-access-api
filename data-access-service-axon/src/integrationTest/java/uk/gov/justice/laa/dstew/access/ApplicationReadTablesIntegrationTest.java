package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.messaging.eventhandling.processing.streaming.StreamingEventProcessor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.MemberAddedToGroupEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupRouteKind;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemAssigned;
import uk.gov.justice.laa.dstew.access.query.readmodel.ApplicationReadTable;
import uk.gov.justice.laa.dstew.access.query.readmodel.LinkedGroupReadTable;

/** Spike acceptance tests for the per-aggregate read tables in {@code data_access_read_model}. */
class ApplicationReadTablesIntegrationTest extends AbstractLinkedGroupIntegrationTest {

  @Autowired private AxonConfiguration axonConfiguration;

  @Test
  void givenConcurrentLinksAndAssignments_whenProcessed_thenTablesConvergeOnStreams()
      throws Exception {
    List<UUID> leads = new ArrayList<>();
    List<UUID> members = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      leads.add(createApplication("Concurrent" + i));
      members.add(createApplication("Concurrent" + i));
    }

    ExecutorService pool = Executors.newFixedThreadPool(16);
    try {
      List<CompletableFuture<?>> work = new ArrayList<>();
      for (int i = 0; i < leads.size(); i++) {
        UUID lead = leads.get(i);
        UUID member = members.get(i);
        work.add(CompletableFuture.runAsync(() -> link(member, lead, null), pool));
        work.add(CompletableFuture.runAsync(() -> assign(lead, UUID.randomUUID(), 0), pool));
        work.add(CompletableFuture.runAsync(() -> assign(member, UUID.randomUUID(), 0), pool));
      }
      CompletableFuture.allOf(work.toArray(CompletableFuture[]::new)).get(60, TimeUnit.SECONDS);
    } finally {
      pool.shutdown();
    }

    System.out.println(
        "read-model-application segments: "
            + processor(ApplicationReadTable.PROCESSING_GROUP).processingStatus().size()
            + ", read-model-linked-group segments: "
            + processor(LinkedGroupReadTable.PROCESSING_GROUP).processingStatus().size());

    List<UUID> all = new ArrayList<>(leads);
    all.addAll(members);
    await()
        .atMost(30, TimeUnit.SECONDS)
        .pollInterval(200, TimeUnit.MILLISECONDS)
        .untilAsserted(() -> assertTablesMatchStreams(all));
  }

  @Test
  void givenTablesReset_whenReplayed_thenRowsAreRebuiltIdentically() throws Exception {
    UUID lead = createApplication("Replay");
    UUID member = createApplication("Replay");
    UUID leaver = createApplication("Replay");
    UUID dissolvedLead = createApplication("Replay");
    UUID dissolvedMember = createApplication("Replay");
    assertThat(link(member, lead, null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    UUID group = awaitRoute(lead, ApplicationGroupRouteKind.LINKED_GROUP);
    assertThat(link(leaver, lead, groupToken(group, 0)).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(unlink(leaver, groupToken(group, 1)).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(link(dissolvedMember, dissolvedLead, null).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    UUID dissolved = awaitRoute(dissolvedLead, ApplicationGroupRouteKind.LINKED_GROUP);
    assertThat(unlink(dissolvedMember, groupToken(dissolved, 0)).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    assign(lead, UUID.randomUUID(), 0);
    List<UUID> ids = List.of(lead, member, leaver, dissolvedLead, dissolvedMember);
    List<UUID> groups = List.of(group, dissolved);
    await()
        .atMost(15, TimeUnit.SECONDS)
        .untilAsserted(
            () -> {
              assertTablesMatchStreams(ids);
              assertGroupsMatchStreams(groups);
            });
    assertThat(groupRow(dissolved)).containsEntry("dissolved", true);
    assertThat(members(dissolved)).isEmpty();
    assertThat(members(group)).containsExactly(lead, member);
    var before = snapshot(ids, groups);

    resetTokens(ApplicationReadTable.PROCESSING_GROUP);
    resetTokens(LinkedGroupReadTable.PROCESSING_GROUP);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM data_access_read_model.application", Long.class))
        .isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM data_access_read_model.linked_group", Long.class))
        .isZero();
    start(ApplicationReadTable.PROCESSING_GROUP);
    start(LinkedGroupReadTable.PROCESSING_GROUP);

    await()
        .atMost(30, TimeUnit.SECONDS)
        .untilAsserted(() -> assertThat(snapshot(ids, groups)).isEqualTo(before));
  }

  @Test
  void givenRowAheadOfEvent_whenOlderEventHandled_thenRowIsNotOverwritten() {
    UUID applicationId = createApplication("Guard");
    await()
        .atMost(15, TimeUnit.SECONDS)
        .untilAsserted(() -> assertTablesMatchStreams(List.of(applicationId)));
    // Pretend the row has already seen a much later event.
    jdbcTemplate.update(
        "UPDATE data_access_read_model.application SET status = 'GUARD', version = version + 1000"
            + " WHERE application_id = ?",
        applicationId);

    assign(applicationId, UUID.randomUUID(), 0);
    assertThat(countDomainEvents(applicationId, WorkItemAssigned.class)).isEqualTo(1);
    awaitProcessedTo(ApplicationReadTable.PROCESSING_GROUP, lastGlobalIndex(applicationId));

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM data_access_read_model.application WHERE application_id = ?",
                String.class,
                applicationId))
        .isEqualTo("GUARD");
  }

  @Test
  void givenGroupRowAheadOfEvent_whenOlderGroupEventHandled_thenRowsAreNotOverwritten() {
    UUID lead = createApplication("GroupGuard");
    UUID member = createApplication("GroupGuard");
    UUID joiner = createApplication("GroupGuard");
    assertThat(link(member, lead, null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    UUID group = awaitRoute(lead, ApplicationGroupRouteKind.LINKED_GROUP);
    await()
        .atMost(15, TimeUnit.SECONDS)
        .untilAsserted(() -> assertGroupsMatchStreams(List.of(group)));
    // Pretend the group row has already seen a much later event.
    jdbcTemplate.update(
        "UPDATE data_access_read_model.linked_group SET group_version = 999, version = version + 1000"
            + " WHERE group_id = ?",
        group);

    assertThat(link(joiner, lead, groupToken(group, 0)).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(countDomainEvents(group, MemberAddedToGroupEvent.class)).isEqualTo(1);
    awaitProcessedTo(LinkedGroupReadTable.PROCESSING_GROUP, lastGlobalIndex(group));

    assertThat(groupRow(group)).containsEntry("group_version", 999L);
    assertThat(members(group)).containsExactly(lead, member);
  }

  private void assertGroupsMatchStreams(List<UUID> groupIds) {
    for (UUID groupId : groupIds) {
      assertThat(groupRow(groupId).get("version"))
          .as("version of group %s", groupId)
          .isEqualTo(lastSequence(groupId));
    }
  }

  private Map<String, Object> groupRow(UUID groupId) {
    return jdbcTemplate.queryForMap(
        "SELECT * FROM data_access_read_model.linked_group WHERE group_id = ?", groupId);
  }

  private List<UUID> members(UUID groupId) {
    return jdbcTemplate.queryForList(
        "SELECT application_id FROM data_access_read_model.linked_group_member WHERE group_id = ?"
            + " ORDER BY position",
        UUID.class,
        groupId);
  }

  private void assertTablesMatchStreams(List<UUID> applicationIds) {
    for (UUID applicationId : applicationIds) {
      Long rowVersion =
          jdbcTemplate.queryForObject(
              "SELECT version FROM data_access_read_model.application WHERE application_id = ?",
              Long.class,
              applicationId);
      assertThat(rowVersion)
          .as("version of %s", applicationId)
          .isEqualTo(lastSequence(applicationId));

      UUID routedGroup = routeRepository.findById(applicationId).orElseThrow().getGroupId();
      List<UUID> currentGroups =
          jdbcTemplate.queryForList(
              "SELECT group_id FROM data_access_read_model.linked_group_member WHERE application_id = ?",
              UUID.class,
              applicationId);
      assertThat(currentGroups)
          .as("group of %s", applicationId)
          .isEqualTo(routedGroup == null ? List.of() : List.of(routedGroup));
      if (routedGroup != null) {
        Long groupVersion =
            jdbcTemplate.queryForObject(
                "SELECT version FROM data_access_read_model.linked_group WHERE group_id = ?",
                Long.class,
                routedGroup);
        assertThat(groupVersion)
            .as("version of group %s", routedGroup)
            .isEqualTo(lastSequence(routedGroup));
      }
    }
  }

  private List<Map<String, Object>> snapshot(List<UUID> applicationIds, List<UUID> groupIds) {
    var rows = new ArrayList<Map<String, Object>>();
    for (UUID applicationId : applicationIds) {
      rows.addAll(
          jdbcTemplate.queryForList(
              "SELECT * FROM data_access_read_model.application WHERE application_id = ?",
              applicationId));
    }
    for (UUID groupId : groupIds) {
      rows.addAll(
          jdbcTemplate.queryForList(
              "SELECT * FROM data_access_read_model.linked_group WHERE group_id = ?", groupId));
      rows.addAll(
          jdbcTemplate.queryForList(
              "SELECT * FROM data_access_read_model.linked_group_member WHERE group_id = ? ORDER BY position",
              groupId));
    }
    return rows;
  }

  private long lastSequence(UUID aggregateId) {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT max(sequence_number) FROM axon.domain_event_entry"
                + " WHERE aggregate_identifier = ?",
            Long.class,
            aggregateId.toString()));
  }

  private long lastGlobalIndex(UUID aggregateId) {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT max(global_index) FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
            Long.class,
            aggregateId.toString()));
  }

  /** Waits until every segment of the processor has moved past {@code globalIndex}. */
  private void awaitProcessedTo(String processingGroup, long globalIndex) {
    await()
        .atMost(15, TimeUnit.SECONDS)
        .until(
            () ->
                processor(processingGroup).processingStatus().values().stream()
                    .allMatch(status -> status.getCurrentPosition().orElse(-1) >= globalIndex));
  }

  private void resetTokens(String processingGroup) throws Exception {
    StreamingEventProcessor processor = processor(processingGroup);
    processor.shutdown().get(30, TimeUnit.SECONDS);
    processor.resetTokens().get(30, TimeUnit.SECONDS);
  }

  private void start(String processingGroup) throws Exception {
    processor(processingGroup).start().get(30, TimeUnit.SECONDS);
  }

  private StreamingEventProcessor processor(String processingGroup) {
    return axonConfiguration.getComponents(StreamingEventProcessor.class).get(processingGroup);
  }
}

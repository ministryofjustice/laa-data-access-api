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
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemAssigned;
import uk.gov.justice.laa.dstew.access.query.readmodel.ApplicationReadTable;
import uk.gov.justice.laa.dstew.access.query.readmodel.LinkedGroupReadTable;

/** Spike acceptance tests for the per-aggregate read tables in {@code read_model}. */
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
    link(member, lead, null);
    assign(lead, UUID.randomUUID(), 0);
    List<UUID> ids = List.of(lead, member);
    await().atMost(15, TimeUnit.SECONDS).untilAsserted(() -> assertTablesMatchStreams(ids));
    var before = snapshot(ids);

    resetTokens(ApplicationReadTable.PROCESSING_GROUP);
    resetTokens(LinkedGroupReadTable.PROCESSING_GROUP);
    assertThat(
            jdbcTemplate.queryForObject("SELECT count(*) FROM read_model.application", Long.class))
        .isZero();
    assertThat(
            jdbcTemplate.queryForObject("SELECT count(*) FROM read_model.linked_group", Long.class))
        .isZero();
    start(ApplicationReadTable.PROCESSING_GROUP);
    start(LinkedGroupReadTable.PROCESSING_GROUP);

    await()
        .atMost(30, TimeUnit.SECONDS)
        .untilAsserted(() -> assertThat(snapshot(ids)).isEqualTo(before));
  }

  @Test
  void givenRowAheadOfEvent_whenOlderEventHandled_thenRowIsNotOverwritten() {
    UUID applicationId = createApplication("Guard");
    await()
        .atMost(15, TimeUnit.SECONDS)
        .untilAsserted(() -> assertTablesMatchStreams(List.of(applicationId)));
    // Pretend the row has already seen a much later event.
    jdbcTemplate.update(
        "UPDATE read_model.application SET status = 'GUARD', version = version + 1000"
            + " WHERE application_id = ?",
        applicationId);

    assign(applicationId, UUID.randomUUID(), 0);
    assertThat(countDomainEvents(applicationId, WorkItemAssigned.class)).isEqualTo(1);
    awaitProcessedTo(ApplicationReadTable.PROCESSING_GROUP, lastGlobalIndex(applicationId));

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM read_model.application WHERE application_id = ?",
                String.class,
                applicationId))
        .isEqualTo("GUARD");
  }

  private void assertTablesMatchStreams(List<UUID> applicationIds) {
    for (UUID applicationId : applicationIds) {
      Long rowVersion =
          jdbcTemplate.queryForObject(
              "SELECT version FROM read_model.application WHERE application_id = ?",
              Long.class,
              applicationId);
      assertThat(rowVersion)
          .as("version of %s", applicationId)
          .isEqualTo(lastSequence(applicationId));

      UUID routedGroup = routeRepository.findById(applicationId).orElseThrow().getGroupId();
      List<UUID> currentGroups =
          jdbcTemplate.queryForList(
              "SELECT group_id FROM read_model.linked_group_member"
                  + " WHERE application_id = ? AND left_at IS NULL",
              UUID.class,
              applicationId);
      assertThat(currentGroups)
          .as("group of %s", applicationId)
          .isEqualTo(routedGroup == null ? List.of() : List.of(routedGroup));
      if (routedGroup != null) {
        Long groupVersion =
            jdbcTemplate.queryForObject(
                "SELECT version FROM read_model.linked_group WHERE group_id = ?",
                Long.class,
                routedGroup);
        assertThat(groupVersion)
            .as("version of group %s", routedGroup)
            .isEqualTo(lastSequence(routedGroup));
      }
    }
  }

  private List<Map<String, Object>> snapshot(List<UUID> applicationIds) {
    var rows =
        new ArrayList<>(
            jdbcTemplate.queryForList(
                "SELECT * FROM read_model.application WHERE application_id IN (?, ?)"
                    + " ORDER BY application_id",
                applicationIds.get(0),
                applicationIds.get(1)));
    rows.addAll(
        jdbcTemplate.queryForList(
            "SELECT g.*, m.application_id, m.joined_at, m.left_at, m.modified_at AS member_modified"
                + " FROM read_model.linked_group g"
                + " JOIN read_model.linked_group_member m ON m.group_id = g.group_id"
                + " WHERE m.application_id IN (?, ?) ORDER BY m.application_id",
            applicationIds.get(0),
            applicationIds.get(1)));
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

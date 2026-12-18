package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreateRequestFixture.validCreateApplicationRequest;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.axonframework.extension.spring.config.EventProcessorDefinition;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.LegacyResources;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.conversion.EventConverter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.EstablishLinkedApplicationGroupCommand;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.note.CreateNoteCommand;
import uk.gov.justice.laa.dstew.access.command.application.note.NoteCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ready.MarkApplicationReadyCommand;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemAssigned;
import uk.gov.justice.laa.dstew.access.command.worklist.assign.DirectWorkItemAssignmentCommand;
import uk.gov.justice.laa.dstew.access.eventcontent.EventContentSeparator;
import uk.gov.justice.laa.dstew.access.eventcontent.EventContentStore;
import uk.gov.justice.laa.dstew.access.eventcontent.ReadsEventContent;
import uk.gov.justice.laa.dstew.access.eventcontent.axon.ContentReadingEventSource;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;
import uk.gov.justice.laa.dstew.access.testutils.SubmittedApplicationFixture;

/**
 * SPIKE probe: do streaming handlers see each event's stream id and sequence number, with and
 * without the content-joining event source? Per-stream sequencing and the per-row version guard
 * both depend on it.
 */
@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"feature.enable-dev-token=true"})
@AutoConfigureTestRestTemplate
@Import({TestJwtDecoderConfig.class, StreamSequenceProbeIntegrationTest.ProbeConfig.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class StreamSequenceProbeIntegrationTest {

  @Container @ServiceConnection
  static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

  @Autowired private TestRestTemplate restTemplate;
  @Autowired private CommandGateway commands;
  @Autowired private PlainProbe plain;
  @Autowired private ContentProbe content;

  record Seen(String event, String streamId, String streamType, Long sequence) {}

  @Test
  void streamingHandlersSeeStreamIdAndSequenceNumber() {
    UUID lead = UUID.randomUUID();
    UUID member = UUID.randomUUID();
    UUID group = UUID.randomUUID();
    postApplication(lead);
    postApplication(member);
    commands.sendAndWait(new CreateNoteCommand(member, "probe", Instant.now()));
    commands.sendAndWait(new MarkApplicationReadyCommand(member, Instant.now()));
    commands.sendAndWait(
        new DirectWorkItemAssignmentCommand(member, UUID.randomUUID(), 0, "probe", Instant.now()));
    commands.sendAndWait(
        new EstablishLinkedApplicationGroupCommand(group, lead, member, Instant.now()));

    for (Probe probe : List.of(plain, content)) {
      await()
          .atMost(20, TimeUnit.SECONDS)
          .untilAsserted(
              () -> {
                List<Seen> forMember =
                    probe.seen.stream()
                        .filter(s -> member.toString().equals(s.streamId()))
                        .toList();
                List<Seen> forGroup =
                    probe.seen.stream().filter(s -> group.toString().equals(s.streamId())).toList();
                System.out.println(probe.getClass().getSimpleName() + " member: " + forMember);
                System.out.println(probe.getClass().getSimpleName() + " group: " + forGroup);
                assertThat(forMember)
                    .extracting(Seen::event)
                    .contains("ApplicationCreatedEvent", "NoteCreatedEvent", "WorkItemAssigned");
                assertThat(forMember).allSatisfy(s -> assertThat(s.sequence()).isNotNull());
                assertThat(forMember).extracting(Seen::sequence).doesNotHaveDuplicates();
                assertThat(forGroup)
                    .extracting(Seen::event)
                    .contains("LinkedApplicationGroupCreatedEvent");
                assertThat(forGroup).allSatisfy(s -> assertThat(s.sequence()).isNotNull());
              });
    }
  }

  private void postApplication(UUID applicationId) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.set("X-Schema-Version", "1");
    headers.setBearerAuth(TestJwtDecoderConfig.BEARER_TOKEN);
    SubmittedApplicationFixture.create(
        restTemplate, "", headers, validCreateApplicationRequest(applicationId, UUID.randomUUID()));
  }

  abstract static class Probe {
    final List<Seen> seen = new CopyOnWriteArrayList<>();

    void record(Object event, ProcessingContext context) {
      seen.add(
          new Seen(
              event.getClass().getSimpleName(),
              context.getResource(LegacyResources.AGGREGATE_IDENTIFIER_KEY),
              context.getResource(LegacyResources.AGGREGATE_TYPE_KEY),
              context.getResource(LegacyResources.AGGREGATE_SEQUENCE_NUMBER_KEY)));
    }

    @EventHandler
    void on(ApplicationCreatedEvent event, ProcessingContext context) {
      record(event, context);
    }

    @EventHandler
    void on(NoteCreatedEvent event, ProcessingContext context) {
      record(event, context);
    }

    @EventHandler
    void on(WorkItemAssigned event, ProcessingContext context) {
      record(event, context);
    }

    @EventHandler
    void on(LinkedApplicationGroupCreatedEvent event, ProcessingContext context) {
      record(event, context);
    }
  }

  @Namespace("probe-plain")
  static class PlainProbe extends Probe {}

  @Namespace("probe-content")
  @ReadsEventContent
  static class ContentProbe extends Probe {}

  @TestConfiguration
  static class ProbeConfig {
    @Bean
    PlainProbe plainProbe() {
      return new PlainProbe();
    }

    @Bean
    ContentProbe contentProbe() {
      return new ContentProbe();
    }

    @Bean
    EventProcessorDefinition plainProbeProcessor() {
      return EventProcessorDefinition.pooledStreamingMatching("probe-plain").customized(c -> c);
    }

    @Bean
    EventProcessorDefinition contentProbeProcessor(
        ObjectProvider<EventContentSeparator> separator,
        ObjectProvider<EventContentStore> store,
        ObjectProvider<EventConverter> converter) {
      return EventProcessorDefinition.pooledStreamingMatching("probe-content")
          .customized(
              c ->
                  c.eventSource(
                      ContentReadingEventSource.forHandler(
                          ContentProbe.class,
                          c.eventSource(),
                          separator::getObject,
                          store::getObject,
                          converter::getObject)));
    }
  }
}

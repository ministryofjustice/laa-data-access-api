package uk.gov.justice.laa.dstew.access.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.axonframework.messaging.eventhandling.annotation.Event;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.command.GenesisScoped;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDraftDocumentDeletedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDraftDocumentTypeUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupDissolvedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupLeadChangedEvent;
import uk.gov.justice.laa.dstew.access.query.lifecycle.LifecycleStreamProjection;

/** Every event names the root applications it relates to, so history can find it statelessly. */
class GenesisScopeArchitectureTest {

  private static final JavaClasses classes =
      new ClassFileImporter()
          .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
          .importPackages("uk.gov.justice.laa.dstew.access");

  @Test
  void everyEventIsGenesisScoped() {
    classes()
        .that()
        .areAnnotatedWith(Event.class)
        .should()
        .implement(GenesisScoped.class)
        .because("history finds an application's events by their genesis IDs")
        .check(classes);
  }

  /** Catches an event declared without {@code @Event}, which the rule above cannot see. */
  @Test
  void everyEventTypeInCommandPackagesIsAnnotatedAndGenesisScoped() {
    classes()
        .that()
        .resideInAPackage("..command..")
        .and()
        .haveSimpleNameEndingWith("Event")
        .and()
        .areNotInterfaces()
        .should()
        .beAnnotatedWith(Event.class)
        .andShould()
        .implement(GenesisScoped.class)
        .because(
            "history finds an application's events by their genesis IDs and resolves their"
                + " stored type names through @Event")
        .check(classes);
  }

  @Test
  void lifecycleStreamHandlesAllEventsExceptApplicationDraftDocumentCorrectionsAndRemovals() {
    Set<Class<?>> handled =
        Arrays.stream(LifecycleStreamProjection.class.getDeclaredMethods())
            .filter(method -> method.isAnnotationPresent(EventHandler.class))
            .map(method -> method.getParameterTypes()[0])
            .collect(Collectors.toSet());
    Set<Class<?>> events =
        classes.stream()
            .filter(javaClass -> javaClass.isAnnotatedWith(Event.class))
            .map(JavaClass::reflect)
            .collect(Collectors.toSet());

    assertThat(events.remove(ApplicationDraftDocumentDeletedEvent.class)).isTrue();
    assertThat(events.remove(ApplicationDraftDocumentTypeUpdatedEvent.class)).isTrue();
    assertThat(handled).containsExactlyInAnyOrderElementsOf(events);
  }

  @Test
  void givenDissolvedGroup_whenScoped_thenIncludesEveryAffectedApplicationOnce() {
    UUID lead = UUID.randomUUID();
    UUID removed = UUID.randomUUID();
    UUID remaining = UUID.randomUUID();

    LinkedApplicationGroupDissolvedEvent event =
        new LinkedApplicationGroupDissolvedEvent(
            UUID.randomUUID(), lead, removed, List.of(lead, remaining), 2L, Instant.now());

    assertThat(event.genesisIds()).containsExactlyInAnyOrder(lead, removed, remaining);
  }

  @Test
  void givenMissingApplicationId_whenScoped_thenFails() {
    LinkedApplicationGroupLeadChangedEvent event =
        new LinkedApplicationGroupLeadChangedEvent(
            UUID.randomUUID(), null, UUID.randomUUID(), 1L, Instant.now());

    assertThatNullPointerException().isThrownBy(event::genesisIds);
  }

  @Test
  void givenNoIds_whenCollected_thenFails() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> GenesisScoped.ids())
        .withMessage("At least one genesis ID is required");
  }

  @Test
  void givenEmptyCollectionWithoutFurtherIds_whenCollected_thenFails() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> GenesisScoped.ids(List.of()))
        .withMessage("At least one genesis ID is required");
  }

  @Test
  void givenEmptyCollectionWithFurtherId_whenCollected_thenIncludesThatId() {
    UUID applicationId = UUID.randomUUID();

    assertThat(GenesisScoped.ids(List.of(), applicationId)).containsExactly(applicationId);
  }
}

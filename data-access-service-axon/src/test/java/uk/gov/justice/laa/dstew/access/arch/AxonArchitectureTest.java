package uk.gov.justice.laa.dstew.access.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.properties.HasName;
import com.tngtech.archunit.core.domain.properties.HasOwner;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import io.micrometer.core.instrument.Metrics;
import java.time.Clock;
import java.util.List;
import org.axonframework.extension.spring.stereotype.EventSourced;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreationDetailsFactory;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.AddApplicationToLinkedGroupCommand;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.ChangeLinkedGroupLeadCommand;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.EstablishLinkedApplicationGroupCommand;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.RemoveApplicationFromLinkedGroupCommand;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupRouteProjection;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupRouteRepository;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.data.PriorAuthorityDataStore;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.document.DeletePriorAuthorityDocumentUseCase;
import uk.gov.justice.laa.dstew.access.command.application.ready.MarkApplicationReadyCommand;
import uk.gov.justice.laa.dstew.access.command.worklist.assign.AssignLinkedGroupWorkItemCommand;
import uk.gov.justice.laa.dstew.access.command.worklist.assign.DirectWorkItemAssignmentCommand;
import uk.gov.justice.laa.dstew.access.command.worklist.unassign.DirectWorkItemUnassignmentCommand;
import uk.gov.justice.laa.dstew.access.command.worklist.unassign.UnassignLinkedGroupWorkItemCommand;
import uk.gov.justice.laa.dstew.access.config.ClockConfig;
import uk.gov.justice.laa.dstew.access.config.SecondaryAuthorizationFilter;
import uk.gov.justice.laa.dstew.access.controller.application.LinkApplicationCommandMapper;
import uk.gov.justice.laa.dstew.access.controller.application.MakeApplicationLeadCommandMapper;
import uk.gov.justice.laa.dstew.access.controller.application.UnlinkApplicationCommandMapper;
import uk.gov.justice.laa.dstew.access.controller.application.UpdateApplicationCommandMapper;
import uk.gov.justice.laa.dstew.access.integrationevent.ApplicationSubmittedEventRouter;
import uk.gov.justice.laa.dstew.access.observability.AssessmentReconciliation;
import uk.gov.justice.laa.dstew.access.observability.ErrorReporter;
import uk.gov.justice.laa.dstew.access.observability.ReportingErrorHandler;

class AxonArchitectureTest {

  /** Commands whose handlers rely on the coordinator holding the relevant route locks. */
  private static final List<Class<?>> ROUTE_LOCKED_COMMANDS =
      List.of(
          EstablishLinkedApplicationGroupCommand.class,
          AddApplicationToLinkedGroupCommand.class,
          RemoveApplicationFromLinkedGroupCommand.class,
          ChangeLinkedGroupLeadCommand.class,
          AssignLinkedGroupWorkItemCommand.class,
          UnassignLinkedGroupWorkItemCommand.class,
          DirectWorkItemAssignmentCommand.class,
          DirectWorkItemUnassignmentCommand.class,
          MarkApplicationReadyCommand.class);

  private static final JavaClasses classes =
      new ClassFileImporter()
          .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
          .importPackages("uk.gov.justice.laa.dstew.access");

  @ParameterizedTest
  @ValueSource(
      classes = {
        ApplicationSubmittedEventRouter.class,
        AssessmentReconciliation.class,
        ReportingErrorHandler.class,
        SecondaryAuthorizationFilter.class,
        PriorAuthorityDataStore.class,
        DeletePriorAuthorityDocumentUseCase.class,
        ApplicationCreationDetailsFactory.class,
        LinkApplicationCommandMapper.class,
        UnlinkApplicationCommandMapper.class,
        MakeApplicationLeadCommandMapper.class,
        UpdateApplicationCommandMapper.class
      })
  void injectedComponentsMustHaveOneConstructor(Class<?> component) {
    assertThat(component.getDeclaredConstructors()).hasSize(1);
  }

  @Test
  void onlyClockConfigurationMayCreateTheSystemUtcClock() {
    noClasses()
        .that()
        .doNotHaveFullyQualifiedName(ClockConfig.class.getName())
        .should()
        .callMethod(Clock.class, "systemUTC")
        .check(classes);
  }

  @Test
  void componentsMustNotConstructErrorReporters() {
    noClasses().should().callConstructor(ErrorReporter.class).check(classes);
  }

  @Test
  void componentsMustNotUseTheGlobalMeterRegistry() {
    noClasses().should().accessField(Metrics.class, "globalRegistry").check(classes);
  }

  @Test
  void eventsMustNotDeclareEventTypedFields() {
    ArchCondition<JavaClass> declareEventTypedFields =
        new ArchCondition<>("declare fields whose type ends with Event") {
          @Override
          public void check(JavaClass javaClass, ConditionEvents events) {
            javaClass.getFields().stream()
                .filter(field -> field.getRawType().getSimpleName().endsWith("Event"))
                .forEach(
                    field ->
                        events.add(
                            SimpleConditionEvent.satisfied(
                                javaClass,
                                String.format(
                                    "Field <%s> has event type <%s>",
                                    field.getFullName(), field.getRawType().getName()))));
          }
        };

    ArchRule rule =
        noClasses()
            .that()
            .haveSimpleNameEndingWith("Event")
            .should(declareEventTypedFields)
            .allowEmptyShould(true);
    rule.check(classes);
  }

  @Test
  void queryClassesMustNotDependOnCommandGateway() {
    ArchRule rule =
        noClasses()
            .that()
            .resideInAPackage("..query..")
            .should()
            .dependOnClassesThat()
            .areAssignableTo(CommandGateway.class)
            .allowEmptyShould(true);
    rule.check(classes);
  }

  @Test
  void controllersMustNotDependOnCommandGateway() {
    ArchRule rule =
        noClasses()
            .that()
            .resideInAPackage("..controller..")
            .should()
            .dependOnClassesThat()
            .areAssignableTo(CommandGateway.class)
            .allowEmptyShould(true);
    rule.check(classes);
  }

  @Test
  void aggregatesMustNotDependOnQueryGateway() {
    ArchRule rule =
        noClasses()
            .that()
            .areAnnotatedWith(EventSourced.class)
            .should()
            .dependOnClassesThat()
            .areAssignableTo(QueryGateway.class)
            .allowEmptyShould(true);
    rule.check(classes);
  }

  @Test
  void documentApplicationCodeMustNotDependOnGeneratedApiModels() {
    noClasses()
        .that()
        .resideInAnyPackage(
            "uk.gov.justice.laa.dstew.access.document..",
            "..command.application.document..",
            "..command.application.priorauthority.document..")
        .or()
        .haveSimpleName("PriorAuthorityAggregate")
        .or()
        .haveSimpleName("PriorAuthorityDocumentUploadCommandHandler")
        .or()
        .haveSimpleName("PriorAuthorityDocumentDeleteCommandHandler")
        .or()
        .haveSimpleName("PriorAuthorityDocumentTypeUpdateCommandHandler")
        .or()
        .haveNameMatching(".*\\.(Application|PriorAuthority)Document.*(Command|Event)")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("uk.gov.justice.laa.dstew.access.model..")
        .check(classes);
  }

  @Test
  void sdsDocumentHandlingMustNotDependOnGeneratedDocumentModels() {
    DescribedPredicate<JavaClass> generatedDocumentModel =
        new DescribedPredicate<>("be a generated document API model") {
          @Override
          public boolean test(JavaClass javaClass) {
            return javaClass.getPackageName().equals("uk.gov.justice.laa.dstew.access.model")
                && javaClass.getSimpleName().startsWith("Document");
          }
        };
    noClasses()
        .that()
        .resideInAPackage("..service.sds..")
        .should()
        .dependOnClassesThat(generatedDocumentModel)
        .check(classes);
  }

  @Test
  void commandAndEventMessagesInCommandPackagesMustBeRecords() {
    DescribedPredicate<JavaClass> commandOrEvent =
        new DescribedPredicate<>("have a simple name ending with Command or Event") {
          @Override
          public boolean test(JavaClass javaClass) {
            return javaClass.getSimpleName().endsWith("Command")
                || javaClass.getSimpleName().endsWith("Event");
          }
        };

    ArchRule rule =
        classes()
            .that()
            .resideInAPackage("..command..")
            .and(commandOrEvent)
            .should()
            .beRecords()
            .allowEmptyShould(true);
    rule.check(classes);
  }

  @Test
  void decidersAndStateClassesMustNotDependOnAxon() {
    ArchRule rule =
        noClasses()
            .that()
            .haveSimpleNameEndingWith("Decider")
            .or()
            .haveSimpleNameEndingWith("State")
            .or()
            .haveSimpleNameEndingWith("Evolve")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("org.axonframework..")
            .allowEmptyShould(true);
    rule.check(classes);
  }

  @Test
  void givenStateManager_whenImported_thenOnlyLinkedGroupStateLoadersUseIt() {
    noClasses()
        .that()
        .doNotHaveSimpleName("LinkedGroupMembers")
        .and()
        .doNotHaveSimpleName("EstablishLinkedApplicationGroupCommandHandler")
        .and()
        .doNotHaveSimpleName("AddApplicationToLinkedGroupCommandHandler")
        .and()
        .doNotHaveSimpleName("LinkedGroupWorkItemAssignmentCommandHandler")
        .and()
        .doNotHaveSimpleName("MarkApplicationReadyCommandHandler")
        .and()
        .doNotHaveSimpleName("ApplicationReadTable")
        .and()
        .doNotHaveSimpleName("LinkedGroupReadTable")
        .and()
        .doNotHaveSimpleName("PriorAuthorityReadTable")
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName("org.axonframework.modelling.StateManager")
        .check(classes);
  }

  @Test
  void givenRouteLockQueries_whenImported_thenOnlyResolverAndRouteProjectionCallThem() {
    noClasses()
        .that()
        .doNotHaveSimpleName("ApplicationGroupRouteResolver")
        .and()
        .doNotHaveSimpleName("LinkedApplicationGroupWriteAccessResolver")
        .and()
        .doNotHaveSimpleName(ApplicationGroupRouteProjection.class.getSimpleName())
        .should()
        .callMethodWhere(
            JavaCall.Predicates.target(HasName.Predicates.nameEndingWith("ForUpdate"))
                .and(
                    JavaCall.Predicates.target(
                        HasOwner.Predicates.With.owner(
                            JavaClass.Predicates.assignableTo(
                                ApplicationGroupRouteRepository.class)))))
        .check(classes);
  }

  @Test
  void givenRouteLockedCommands_whenImported_thenOnlyCoordinatorsDispatchThem() {
    ArchCondition<JavaClass> dispatchRouteLockedCommands =
        new ArchCondition<>("dispatch commands that require linked-group route locks") {
          @Override
          public void check(JavaClass javaClass, ConditionEvents events) {
            var targets =
                javaClass.getDirectDependenciesFromSelf().stream()
                    .map(Dependency::getTargetClass)
                    .toList();
            var routeLockedCommands =
                targets.stream()
                    .filter(
                        target -> ROUTE_LOCKED_COMMANDS.stream().anyMatch(target::isEquivalentTo))
                    .map(JavaClass::getSimpleName)
                    .distinct()
                    .sorted()
                    .toList();
            var dispatchesCommands =
                targets.stream().anyMatch(target -> target.isAssignableTo(CommandGateway.class));
            if (dispatchesCommands && !routeLockedCommands.isEmpty()) {
              events.add(
                  SimpleConditionEvent.satisfied(
                      javaClass,
                      javaClass.getName()
                          + " dispatches "
                          + routeLockedCommands
                          + " without being a coordinator; lock routes through"
                          + " ApplicationGroupRouteResolver in a *Coordinator"));
            }
          }
        };

    noClasses()
        .that()
        .haveSimpleNameNotEndingWith("Coordinator")
        .should(dispatchRouteLockedCommands)
        .check(classes);
  }

  @Test
  void linkedApplicationRoutingClassesMustNotDependOnQueryPackages() {
    ArchRule rule =
        noClasses()
            .that()
            .haveSimpleName("LinkApplicationCoordinator")
            .or()
            .haveSimpleName("ApplicationGroupRouteResolver")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("..query..")
            .allowEmptyShould(true);
    rule.check(classes);
  }

  @Test
  void givenCommandHandlerClasses_whenImported_thenEachDeclaresAxonHandler() {
    ArchCondition<JavaClass> declareAxonCommandHandler =
        new ArchCondition<>("declare a method annotated with @CommandHandler") {
          @Override
          public void check(JavaClass javaClass, ConditionEvents events) {
            boolean declaresAxonHandler =
                javaClass.getMethods().stream()
                    .anyMatch(method -> method.isAnnotatedWith(CommandHandler.class));
            events.add(
                new SimpleConditionEvent(
                    javaClass,
                    declaresAxonHandler,
                    declaresAxonHandler
                        ? javaClass.getName() + " declares an Axon @CommandHandler"
                        : javaClass.getName()
                            + " does not declare a method annotated with @CommandHandler"));
          }
        };

    ArchRule rule =
        classes()
            .that()
            .haveSimpleNameEndingWith("CommandHandler")
            .should(declareAxonCommandHandler);
    rule.check(classes);
  }

  @Test
  void givenAxonCommandHandlerMethods_whenImported_thenDeclaredOnlyInCommandHandlerClasses() {
    methods()
        .that()
        .areAnnotatedWith(CommandHandler.class)
        .should()
        .beDeclaredInClassesThat()
        .haveSimpleNameEndingWith("CommandHandler")
        .check(classes);
  }

  @Test
  void onlyErrorReporterMayLogAtErrorLevel() {
    ArchCondition<JavaClass> callLoggerErrorMethod =
        new ArchCondition<>("call Logger.error(..)") {
          @Override
          public void check(JavaClass javaClass, ConditionEvents events) {
            javaClass.getMethodCallsFromSelf().stream()
                .filter(call -> call.getTarget().getName().equals("error"))
                .filter(call -> call.getTarget().getOwner().isAssignableTo(org.slf4j.Logger.class))
                .forEach(
                    call ->
                        events.add(
                            SimpleConditionEvent.satisfied(
                                javaClass,
                                String.format(
                                    "Method <%s> calls <%s>",
                                    call.getOriginOwner().getFullName() + "." + call.getName(),
                                    call.getTarget().getFullName()))));
          }
        };

    // All ERROR-level reporting must flow through ErrorReporter so that every failure is
    // routed to Sentry exactly once and in a consistent format. Two classes are deliberate,
    // documented exceptions:
    //  - Axon event-processing code: command-side subscribing processors still use
    //    PropagatingErrorHandler directly (see AxonEventProcessingConfig), so their failures
    //    propagate back through the HTTP call stack and are reported at the controller boundary;
    //    pooled-streaming (projection) processors instead go through ReportingErrorHandler, which
    //    itself calls ErrorReporter. Neither route calls Logger.error directly.
    //  - LoggingAspects: a generic cross-cutting AOP aspect around
    //    @LogMethodArguments/@LogMethodResponse-annotated methods. It classifies the thrown
    //    exception's severity (see isClientFacing) and only calls log.error for genuinely
    //    unexpected, non-client-facing failures; sentry-logback then turns that single,
    //    severity-filtered ERROR log into the Sentry event for exceptions that occur outside
    //    an ErrorReporter-aware call site.
    ArchRule rule =
        noClasses()
            .that()
            .doNotHaveFullyQualifiedName(
                "uk.gov.justice.laa.dstew.access.observability.ErrorReporter")
            .and()
            .doNotHaveFullyQualifiedName(
                "uk.gov.justice.laa.dstew.access.observability.logging.aspects.LoggingAspects")
            .should(callLoggerErrorMethod)
            .allowEmptyShould(true);
    rule.check(classes);
  }

  @Test
  void dataStoreClassesMustDependOnErrorReporter() {
    // *DataStore classes read JSON payload columns (e.g. @JdbcTypeCode(SqlTypes.JSON)) and must
    // report repository/deserialization failures via ErrorReporter so every DataStore reports
    // consistently to Sentry, rather than relying on individual authors to remember to wire it up
    // when adding a new sibling class (see PriorAuthorityDataStore, which was missed for this
    // reason until this rule was introduced).
    ArchRule rule =
        classes()
            .that()
            .resideInAPackage("..command..data..")
            .and()
            .haveSimpleNameEndingWith("DataStore")
            .should()
            .dependOnClassesThat()
            .areAssignableTo(uk.gov.justice.laa.dstew.access.observability.ErrorReporter.class)
            .allowEmptyShould(true);
    rule.check(classes);
  }

  @Test
  void securityAndObservabilityMustNotDependOnPersistence() {
    ArchRule rule =
        noClasses()
            .that()
            .resideInAnyPackage(
                "uk.gov.justice.laa.dstew.access.security..",
                "uk.gov.justice.laa.dstew.access.observability..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("org.springframework.data..", "jakarta.persistence..")
            .allowEmptyShould(true);
    rule.check(classes);
  }
}

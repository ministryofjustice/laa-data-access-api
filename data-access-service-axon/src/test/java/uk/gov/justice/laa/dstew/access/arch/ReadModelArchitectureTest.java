package uk.gov.justice.laa.dstew.access.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.query.readmodel.ApplicationListReadGateway;
import uk.gov.justice.laa.dstew.access.query.readmodel.ApplicationListReadTableRepository;

/** Commands decide from aggregates; read tables are for queries only. */
class ReadModelArchitectureTest {

  private static final JavaClasses classes =
      new ClassFileImporter()
          .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
          .importPackages("uk.gov.justice.laa.dstew.access");

  @Test
  void commandSideDoesNotReadTheReadTables() {
    noClasses()
        .that()
        .resideInAPackage("..command..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("..query.readmodel..")
        .because(
            "read tables can lag the event store, so deciding from them would reintroduce"
                + " stale-read conflicts; commands load aggregates instead")
        .check(classes);
  }

  @Test
  void applicationListRepositoryIsOnlyAccessedThroughItsGateway() {
    noClasses()
        .that()
        .doNotHaveFullyQualifiedName(ApplicationListReadGateway.class.getName())
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName(ApplicationListReadTableRepository.class.getName())
        .because("the gateway composes mandatory read access with every application-list query")
        .check(classes);
  }
}

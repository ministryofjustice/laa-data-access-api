package uk.gov.justice.laa.dstew.dataaccesstools.cli.applications;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import uk.gov.justice.laa.dstew.dataaccesstools.cli.applications.ApplicationCreationWorkflow.Outcome;

@CommandLine.Command(
    name = "create",
    mixinStandardHelpOptions = true,
    description = "Create and submit complete application drafts, optionally applying an outcome.")
public final class CreateApplicationsCommand implements Callable<Integer> {
  @CommandLine.ParentCommand private ApplicationsCommand applications;

  @CommandLine.Option(
      names = "--count",
      required = true,
      description = "Number of applications to create.")
  private int count;

  @CommandLine.Option(
      names = "--outcome",
      defaultValue = "submitted",
      converter = OutcomeConverter.class,
      description = "Outcome: submitted (default), manual, autogranted, granted, refused.")
  private Outcome outcome;

  @CommandLine.Option(
      names = "--office-code",
      required = true,
      split = ",",
      defaultValue = "${LAA_OFFICE_CODE}",
      converter = OfficeCodeConverter.class,
      description =
          "Provider office code(s) known to PDA; comma-separated or repeated codes are used in"
              + " rotation. Defaults to the LAA_OFFICE_CODE environment variable.")
  private List<String> officeCodes;

  @CommandLine.Mixin private OpponentOptions opponents;

  @Override
  public Integer call() {
    if (count < 1) {
      throw new CommandLine.ParameterException(new CommandLine(this), "--count must be positive");
    }
    return applications
        .root()
        .print(applications.creationWorkflow(officeCodes, opponents).create(count, outcome));
  }

  static final class OutcomeConverter implements CommandLine.ITypeConverter<Outcome> {
    @Override
    public Outcome convert(String value) {
      return Outcome.valueOf(value.toUpperCase(Locale.ROOT));
    }
  }
}

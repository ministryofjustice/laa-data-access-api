package uk.gov.justice.laa.dstew.dataaccesstools.cli.applications;

import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;

@CommandLine.Command(
    name = "create-draft",
    mixinStandardHelpOptions = true,
    description = "Create complete application drafts ready for evidence uploads or submission.")
public final class CreateApplicationDraftCommand implements Callable<Integer> {
  @CommandLine.ParentCommand private ApplicationsCommand applications;

  @CommandLine.Option(
      names = "--count",
      required = true,
      description = "Number of drafts to create.")
  private int count;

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
        .print(applications.creationWorkflow(officeCodes, opponents).createDrafts(count));
  }
}

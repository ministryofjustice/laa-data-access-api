package uk.gov.justice.laa.dstew.dataaccesstools.cli.priorauthorities;

import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import uk.gov.justice.laa.dstew.dataaccesstools.cli.applications.ApplicationRequestFactory;
import uk.gov.justice.laa.dstew.dataaccesstools.cli.applications.DecisionRequestFactory;
import uk.gov.justice.laa.dstew.dataaccesstools.cli.applications.OfficeCodeConverter;

@CommandLine.Command(
    name = "create-submitted",
    mixinStandardHelpOptions = true,
    description = "Create granted applications and submitted prior authorities.")
public final class CreateSubmittedPriorAuthoritiesCommand implements Callable<Integer> {
  @CommandLine.ParentCommand private PriorAuthoritiesCommand priorAuthorities;

  @CommandLine.Option(
      names = "--type",
      required = true,
      description = "EXPERT, DISBURSEMENT, COUNSEL, or ALL.")
  private PriorAuthorityTypeSelector type;

  @CommandLine.Option(
      names = "--count",
      required = true,
      description = "Number to create per selected type.")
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

  @Override
  public Integer call() {
    if (count < 1) {
      throw new CommandLine.ParameterException(new CommandLine(this), "--count must be positive");
    }
    var workflow =
        new PriorAuthorityCreationWorkflow(
            priorAuthorities.root().client(),
            new PriorAuthorityRequestFactory(),
            new ApplicationRequestFactory(priorAuthorities.root().seed(), officeCodes),
            new DecisionRequestFactory());
    return priorAuthorities.root().print(workflow.createSubmitted(count, type));
  }
}

package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadModel;
import uk.gov.justice.laa.dstew.access.query.application.FindAllApplicationsQuery;
import uk.gov.justice.laa.dstew.access.query.readmodel.ApplicationListReadQuery;
import uk.gov.justice.laa.dstew.access.query.utils.security.OfficeCodeReadAccessScope;
import uk.gov.justice.laa.dstew.access.query.utils.security.ReadAccessScope;
import uk.gov.justice.laa.dstew.access.query.utils.security.UnrestrictedReadAccessScope;

/** Fixed synthetic inputs and public-result assertions shared by baseline and candidate tests. */
final class ApplicationListBaseline {
  static final UUID OUTSIDE = id(1);
  static final UUID LEAD = id(2);
  static final UUID TIED = id(3);
  static final UUID MEMBER = id(4);
  static final UUID GROUP = id(101);
  static final UUID OLD_GROUP = id(102);

  private ApplicationListBaseline() {}

  static UUID id(int suffix) {
    return UUID.fromString("00000000-0000-0000-0000-%012d".formatted(suffix));
  }

  static void seed(NamedParameterJdbcTemplate jdbc) {
    jdbc.update(
        """
        INSERT INTO data_access_read_model.application
          (application_id, stage, status, office_code, laa_reference, client_first_name,
           client_last_name, assignment_version, application_version, application_data_version,
           schema_version, created_at, submitted_at, modified_at, version)
        VALUES
          (:outside, 'SUBMITTED', 'SUBMITTED', 'B', 'REF-1', 'Alice', 'Baseline',
           0, 1, 1, 1, '2026-01-01Z', '2026-01-05Z', '2026-01-05Z', 1),
          (:lead, 'SUBMITTED', 'SUBMITTED', 'A', 'REF-2', 'Alice', 'Baseline',
           0, 1, 1, 1, '2026-01-01Z', '2026-01-04Z', '2026-01-04Z', 1),
          (:tied, 'SUBMITTED', 'SUBMITTED', 'A', 'REF-3', 'ALAN', 'Baseline',
           0, 1, 1, 1, '2026-01-01Z', '2026-01-04Z', '2026-01-04Z', 1),
          (:member, 'SUBMITTED', 'SUBMITTED', 'B', 'REF-4', 'Bob', 'Baseline',
           0, 1, 1, 1, '2026-01-01Z', '2026-01-03Z', '2026-01-03Z', 1),
          (:draft, 'DRAFT', 'DRAFT', 'A', 'REF-5', 'Alice', 'Baseline',
           0, 1, 1, 1, '2026-01-01Z', NULL, '2026-01-06Z', 1)
        """,
        Map.of("outside", OUTSIDE, "lead", LEAD, "tied", TIED, "member", MEMBER, "draft", id(5)));
    jdbc.update(
        """
        INSERT INTO data_access_read_model.linked_group
          (group_id, lead_application_id, group_version, created_at, modified_at, version)
        VALUES (:group, :lead, 0, '2026-01-01Z', '2026-01-03Z', 0),
               (:oldGroup, :member, 0, '2026-01-01Z', '2026-01-02Z', 0)
        """,
        Map.of("group", GROUP, "oldGroup", OLD_GROUP, "lead", LEAD, "member", MEMBER));
    jdbc.update(
        """
        INSERT INTO data_access_read_model.linked_group_member (group_id, application_id, position)
        VALUES (:group, :lead, 0), (:group, :member, 1), (:oldGroup, :member, 0)
        """,
        Map.of("group", GROUP, "oldGroup", OLD_GROUP, "lead", LEAD, "member", MEMBER));
  }

  record Case(String name, FindAllApplicationsQuery query, long total, List<UUID> ids) {
    void assertResult(ApplicationListReadQuery.Page page) {
      assertThat(page.total()).as(name + " total").isEqualTo(total);
      if (ids != null) {
        assertThat(
                page.applications().stream().map(ApplicationReadModel::getApplicationId).toList())
            .as(name + " order")
            .containsExactlyElementsOf(ids);
      }
    }
  }

  static void seedPlanRows(NamedParameterJdbcTemplate jdbc) {
    var template = jdbc.getJdbcTemplate();
    template.execute(
        """
        INSERT INTO data_access_read_model.application
          (application_id, stage, status, office_code, laa_reference, client_first_name,
           client_last_name, assignment_version, application_version, application_data_version,
           schema_version, created_at, submitted_at, modified_at, version)
        SELECT md5('baseline-plan-' || n)::uuid,
               CASE WHEN n % 10 = 0 THEN 'DRAFT' ELSE 'SUBMITTED' END,
               'SUBMITTED', CASE WHEN n % 2 = 0 THEN 'A' ELSE 'B' END,
               'PLAN-' || n, CASE WHEN n % 100 = 1 THEN 'Rare' ELSE 'Common' END,
               'PlanFixture', 0, 1, 1, 1, '2026-01-01Z'::timestamptz,
               '2026-01-01Z'::timestamptz + n * interval '1 minute',
               '2026-01-01Z'::timestamptz + n * interval '1 minute', 1
        FROM generate_series(1, 50000) AS n
        """);
  }

  static List<Case> planCases() {
    return List.of(
        planCase("plan unrestricted", new UnrestrictedReadAccessScope(), null, 45000),
        planCase("plan office A", new OfficeCodeReadAccessScope(Set.of("A")), null, 20000),
        planCase("plan rare prefix", new UnrestrictedReadAccessScope(), "rAr", 500),
        planCase("plan empty office", new OfficeCodeReadAccessScope(Set.of()), null, 0));
  }

  private static Case planCase(String name, ReadAccessScope scope, String firstName, long total) {
    return new Case(
        name,
        new FindAllApplicationsQuery(
            null,
            null,
            null,
            firstName,
            "PlanFixture",
            null,
            null,
            "LAST_UPDATED_DATE",
            "DESC",
            1,
            10,
            scope),
        total,
        null);
  }

  static List<Case> cases() {
    var unrestricted = new UnrestrictedReadAccessScope();
    var officeA = new OfficeCodeReadAccessScope(Set.of("A"));
    var both = new OfficeCodeReadAccessScope(Set.of("A", "B"));
    var empty = new OfficeCodeReadAccessScope(Set.of());
    return List.of(
        testCase("unrestricted", unrestricted, null, 1, 10, 4, OUTSIDE, LEAD, TIED, MEMBER),
        testCase("office", officeA, null, 1, 1, 2, LEAD),
        testCase("office standalone", officeA, null, 2, 1, 2, TIED),
        testCase("both offices", both, null, 1, 10, 4, OUTSIDE, LEAD, TIED, MEMBER),
        testCase("empty office", empty, null, 1, 10, 0),
        testCase("case-insensitive prefix", unrestricted, "aL", 1, 10, 3, OUTSIDE, LEAD, TIED),
        testCase("no matches", unrestricted, "z", 1, 10, 0),
        testCase("wildcard prefix", unrestricted, "a%", 1, 10, 3, OUTSIDE, LEAD, TIED),
        sortedCase("submitted ascending", "SUBMITTED_DATE", "ASC", MEMBER, LEAD, TIED, OUTSIDE),
        sortedCase("submitted descending", "SUBMITTED_DATE", "DESC", OUTSIDE, LEAD, TIED, MEMBER),
        sortedCase("updated ascending", "LAST_UPDATED_DATE", "ASC", MEMBER, LEAD, TIED, OUTSIDE),
        testCase("partial final page", unrestricted, null, 2, 3, 4, MEMBER),
        testCase("exact final page", unrestricted, null, 2, 2, 4, TIED, MEMBER),
        testCase("beyond final page", unrestricted, null, 3, 2, 4));
  }

  private static Case sortedCase(String name, String sort, String direction, UUID... ids) {
    return new Case(
        name,
        new FindAllApplicationsQuery(
            null,
            null,
            null,
            null,
            "Baseline",
            null,
            null,
            sort,
            direction,
            1,
            10,
            new UnrestrictedReadAccessScope()),
        4,
        List.of(ids));
  }

  private static Case testCase(
      String name,
      ReadAccessScope scope,
      String firstName,
      int page,
      int size,
      long total,
      UUID... ids) {
    return new Case(
        name,
        new FindAllApplicationsQuery(
            null,
            null,
            null,
            firstName,
            "bAsElInE",
            null,
            null,
            "LAST_UPDATED_DATE",
            "DESC",
            page,
            size,
            scope),
        total,
        List.of(ids));
  }
}

package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import uk.gov.justice.laa.dstew.access.command.application.AutoGrantedState;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadModel;
import uk.gov.justice.laa.dstew.access.query.application.FindAllApplicationsQuery;
import uk.gov.justice.laa.dstew.access.query.application.LinkedApplicationMemberDetails;
import uk.gov.justice.laa.dstew.access.query.application.linkedgroup.LinkedApplicationGroupReadModel;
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
        UPDATE data_access_read_model.application SET client_date_of_birth = DATE '1990-05-17',
          matter_type_code = 'SE001', auto_granted = 'AUTOGRANTED', caseworker_id = :caseworker,
          assignment_version = 2, application_version = 3, application_data_version = 4,
          schema_version = 5 WHERE application_id = :outside
        """,
        Map.of("outside", OUTSIDE, "caseworker", id(200)));
    jdbc.update(
        """
        UPDATE data_access_read_model.application SET status = 'IN_PROGRESS', auto_granted = 'PENDING'
        WHERE application_id = :id
        """,
        Map.of("id", LEAD));
    jdbc.update(
        """
        UPDATE data_access_read_model.application SET auto_granted = 'MANUAL',
          matter_type_code = 'SE002' WHERE application_id = :id
        """,
        Map.of("id", MEMBER));
    jdbc.update(
        """
        INSERT INTO data_access_read_model.application
          (application_id, stage, status, office_code, laa_reference, client_first_name,
           client_last_name, assignment_version, application_version, application_data_version,
           schema_version, created_at, submitted_at, modified_at, version)
        VALUES
          (:nullDate, 'SUBMITTED', NULL, NULL, NULL, NULL, 'NullFixture', 0, 1, 1, 1,
           '2026-01-01Z', NULL, NULL, 1),
          (:dated, 'SUBMITTED', 'SUBMITTED', 'A', 'REF-7', 'Noah', 'NullFixture', 0, 1, 1, 1,
           '2026-01-01Z', '2026-01-02Z', '2026-01-02Z', 1),
          (:percent, 'SUBMITTED', 'SUBMITTED', 'A', 'REF-8', 'A%literal', 'PatternFixture', 0, 1, 1, 1,
           '2026-01-01Z', '2026-01-04Z', '2026-01-04Z', 1),
          (:underscore, 'SUBMITTED', 'SUBMITTED', 'A', 'REF-9', 'A_literal', 'PatternFixture', 0, 1, 1, 1,
           '2026-01-01Z', '2026-01-04Z', '2026-01-04Z', 1),
          (:backslash, 'SUBMITTED', 'SUBMITTED', 'A', 'REF-10', :slashName, 'PatternFixture', 0, 1, 1, 1,
           '2026-01-01Z', '2026-01-04Z', '2026-01-04Z', 1),
          (:plain, 'SUBMITTED', 'SUBMITTED', 'A', 'REF-11', 'AXliteral', 'PatternFixture', 0, 1, 1, 1,
           '2026-01-01Z', '2026-01-04Z', '2026-01-04Z', 1)
        """,
        Map.of(
            "nullDate",
            id(6),
            "dated",
            id(7),
            "percent",
            id(8),
            "underscore",
            id(9),
            "backslash",
            id(10),
            "slashName",
            "A\\literal",
            "plain",
            id(11)));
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
    seedFailures(jdbc);
  }

  private static void seedFailures(NamedParameterJdbcTemplate jdbc) {
    for (int n = 0; n < 4; n++) {
      UUID lead = id(20 + n);
      UUID member = id(30 + n);
      UUID group = id(120 + n);
      jdbc.update(
          """
          INSERT INTO data_access_read_model.application
            (application_id, stage, status, office_code, laa_reference, client_first_name,
             client_last_name, assignment_version, application_version, application_data_version,
             schema_version, created_at, submitted_at, modified_at, version)
          VALUES (:lead, 'SUBMITTED', 'SUBMITTED', 'A', 'LEAD-FAIL', 'Lead', :name, 0, 1, 1, 1,
                  '2026-01-01Z', '2026-01-04Z', '2026-01-04Z', 1)
          """,
          Map.of("lead", lead, "name", "MissingFixture" + n));
      if (n > 0) {
        jdbc.update(
            """
            INSERT INTO data_access_read_model.application
              (application_id, stage, status, office_code, laa_reference, client_first_name,
               client_last_name, assignment_version, application_version, application_data_version,
               schema_version, created_at, modified_at, version)
            VALUES (:member, 'DRAFT', 'DRAFT', 'A', CASE WHEN :n = 1 THEN NULL ELSE 'REF' END,
                    CASE WHEN :n = 2 THEN NULL ELSE 'Child' END,
                    CASE WHEN :n = 3 THEN NULL ELSE 'Synthetic' END, 0, 1, 1, 1,
                    '2026-01-01Z', '2026-01-04Z', 1)
            """,
            Map.of("member", member, "n", n));
      }
      jdbc.update(
          """
          INSERT INTO data_access_read_model.linked_group
            (group_id, lead_application_id, group_version, created_at, modified_at, version)
          VALUES (:group, :lead, 0, '2026-01-01Z', '2026-01-04Z', 0)
          """,
          Map.of("group", group, "lead", lead));
      jdbc.update(
          """
          INSERT INTO data_access_read_model.linked_group_member (group_id, application_id, position)
          VALUES (:group, :lead, 0), (:group, :member, 1)
          """,
          Map.of("group", group, "lead", lead, "member", member));
    }
  }

  record FailureCase(String name, FindAllApplicationsQuery query, UUID missingMember) {
    void assertResult(Throwable failure) {
      assertThat(failure)
          .as(name)
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining(missingMember.toString());
    }
  }

  static List<FailureCase> failureCases() {
    return java.util.stream.IntStream.range(0, 4)
        .mapToObj(
            n ->
                new FailureCase(
                    List.of(
                            "missing member",
                            "missing reference",
                            "missing first name",
                            "missing last name")
                        .get(n),
                    new FindAllApplicationsQuery(
                        null,
                        null,
                        null,
                        null,
                        "MissingFixture" + n,
                        null,
                        null,
                        "LAST_UPDATED_DATE",
                        "DESC",
                        1,
                        10,
                        new UnrestrictedReadAccessScope()),
                    id(30 + n)))
        .toList();
  }

  record Case(String name, FindAllApplicationsQuery query, long total, List<UUID> ids) {
    void assertResult(ApplicationListReadQuery.Page page) {
      assertThat(page.total()).as(name + " total").isEqualTo(total);
      if (ids != null) {
        assertThat(page.applications())
            .as(name + " order")
            .containsExactlyElementsOf(
                ids.stream().map(ApplicationListBaseline::expectedRow).toList());
        if (ids.contains(LEAD) || ids.contains(MEMBER)) {
          assertThat(page.groupsById())
              .containsOnly(
                  Map.entry(
                      GROUP,
                      LinkedApplicationGroupReadModel.builder()
                          .groupId(GROUP)
                          .leadApplicationId(LEAD)
                          .version(0)
                          .createdAt(Instant.parse("2026-01-01T00:00:00Z"))
                          .modifiedAt(Instant.parse("2026-01-03T00:00:00Z"))
                          .memberIds(List.of(LEAD, MEMBER))
                          .build()));
          assertThat(page.memberDetails())
              .containsOnly(
                  Map.entry(
                      LEAD,
                      new LinkedApplicationMemberDetails(
                          "REF-2", "IN_PROGRESS", "Alice", "Baseline")),
                  Map.entry(
                      MEMBER,
                      new LinkedApplicationMemberDetails("REF-4", "SUBMITTED", "Bob", "Baseline")));
        } else {
          assertThat(page.groupsById()).isEmpty();
          assertThat(page.memberDetails()).isEmpty();
        }
      }
    }
  }

  private static ApplicationReadModel expectedRow(UUID id) {
    boolean outside = id.equals(OUTSIDE);
    boolean lead = id.equals(LEAD);
    boolean member = id.equals(MEMBER);
    int day = outside ? 5 : member ? 3 : id.equals(id(6)) ? 0 : id.equals(id(7)) ? 2 : 4;
    Instant modified = day == 0 ? null : Instant.parse("2026-01-0" + day + "T00:00:00Z");
    return ApplicationReadModel.builder()
        .applicationId(id)
        .status(id.equals(id(6)) ? null : lead ? "IN_PROGRESS" : "SUBMITTED")
        .officeCode(id.equals(id(6)) ? null : outside || member ? "B" : "A")
        .caseworkerId(outside ? id(200) : null)
        .assignmentVersion(outside ? 2 : 0)
        .applicationVersion(outside ? 3 : 1)
        .applicationDataVersion(outside ? 4 : 1)
        .schemaVersion(outside ? 5 : 1)
        .createdAt(Instant.parse("2026-01-01T00:00:00Z"))
        .submittedAt(modified)
        .modifiedAt(modified)
        .linkedGroupId(lead || member ? GROUP : null)
        .leadApplicationId(member ? LEAD : null)
        .uploadedDocuments(List.of())
        .build();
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
        filteredCase("status", "IN_PROGRESS", null, null, null, null, null, null, LEAD),
        filteredCase("reference", null, "REF-1", null, null, null, null, null, OUTSIDE),
        filteredCase("matter", null, null, "SE001", null, null, null, null, OUTSIDE),
        filteredCase(
            "date of birth",
            null,
            null,
            null,
            null,
            null,
            LocalDate.of(1990, 5, 17),
            null,
            OUTSIDE),
        filteredCase(
            "auto grant",
            null,
            null,
            null,
            null,
            null,
            null,
            AutoGrantedState.AUTOGRANTED,
            OUTSIDE),
        filteredCase(
            "manual grant", null, null, null, null, null, null, AutoGrantedState.MANUAL, MEMBER),
        filteredCase(
            "pending grant", null, null, null, null, null, null, AutoGrantedState.PENDING, LEAD),
        new Case(
            "first name only",
            new FindAllApplicationsQuery(
                null,
                null,
                null,
                "aL",
                null,
                null,
                null,
                "LAST_UPDATED_DATE",
                "DESC",
                1,
                10,
                unrestricted),
            3,
            List.of(OUTSIDE, LEAD, TIED)),
        new Case(
            "last name only",
            new FindAllApplicationsQuery(
                null,
                null,
                null,
                null,
                "bAsE",
                null,
                null,
                "LAST_UPDATED_DATE",
                "DESC",
                1,
                10,
                unrestricted),
            4,
            List.of(OUTSIDE, LEAD, TIED, MEMBER)),
        filteredCase(
            "conjunction",
            "SUBMITTED",
            "REF-1",
            "SE001",
            "aL",
            "bAsE",
            LocalDate.of(1990, 5, 17),
            AutoGrantedState.AUTOGRANTED,
            OUTSIDE),
        filteredCase(
            "escaped percent", null, null, null, "a\\%", "PatternFixture", null, null, id(8)),
        filteredCase(
            "escaped underscore", null, null, null, "a\\_", "PatternFixture", null, null, id(9)),
        filteredCase(
            "escaped backslash", null, null, null, "a\\\\", "PatternFixture", null, null, id(10)),
        new Case(
            "underscore wildcard",
            new FindAllApplicationsQuery(
                null,
                null,
                null,
                "a_",
                "PatternFixture",
                null,
                null,
                "LAST_UPDATED_DATE",
                "DESC",
                1,
                10,
                unrestricted),
            4,
            List.of(id(8), id(9), id(10), id(11))),
        new Case(
            "null timestamps ascending",
            new FindAllApplicationsQuery(
                null,
                null,
                null,
                null,
                "NullFixture",
                null,
                null,
                "SUBMITTED_DATE",
                "ASC",
                1,
                10,
                unrestricted),
            2,
            List.of(id(7), id(6))),
        new Case(
            "null timestamps descending",
            new FindAllApplicationsQuery(
                null,
                null,
                null,
                null,
                "NullFixture",
                null,
                null,
                "LAST_UPDATED_DATE",
                "DESC",
                1,
                10,
                unrestricted),
            2,
            List.of(id(6), id(7))),
        new Case(
            "null submitted descending",
            new FindAllApplicationsQuery(
                null,
                null,
                null,
                null,
                "NullFixture",
                null,
                null,
                "SUBMITTED_DATE",
                "DESC",
                1,
                10,
                unrestricted),
            2,
            List.of(id(6), id(7))),
        new Case(
            "null updated ascending",
            new FindAllApplicationsQuery(
                null,
                null,
                null,
                null,
                "NullFixture",
                null,
                null,
                "LAST_UPDATED_DATE",
                "ASC",
                1,
                10,
                unrestricted),
            2,
            List.of(id(7), id(6))),
        new Case(
            "null office excluded",
            new FindAllApplicationsQuery(
                null,
                null,
                null,
                null,
                "NullFixture",
                null,
                null,
                "LAST_UPDATED_DATE",
                "DESC",
                1,
                10,
                officeA),
            1,
            List.of(id(7))),
        sortedCase("submitted ascending", "SUBMITTED_DATE", "ASC", MEMBER, LEAD, TIED, OUTSIDE),
        sortedCase("submitted descending", "SUBMITTED_DATE", "DESC", OUTSIDE, LEAD, TIED, MEMBER),
        sortedCase("updated ascending", "LAST_UPDATED_DATE", "ASC", MEMBER, LEAD, TIED, OUTSIDE),
        testCase("partial final page", unrestricted, null, 2, 3, 4, MEMBER),
        testCase("exact final page", unrestricted, null, 2, 2, 4, TIED, MEMBER),
        testCase("beyond final page", unrestricted, null, 3, 2, 4));
  }

  private static Case filteredCase(
      String name,
      String status,
      String reference,
      String matter,
      String firstName,
      String lastName,
      LocalDate dob,
      AutoGrantedState grant,
      UUID expected) {
    return new Case(
        name,
        new FindAllApplicationsQuery(
            status,
            reference,
            matter,
            firstName,
            lastName,
            dob,
            grant,
            "LAST_UPDATED_DATE",
            "DESC",
            1,
            10,
            new UnrestrictedReadAccessScope()),
        1,
        List.of(expected));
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

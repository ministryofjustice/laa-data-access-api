# Criteria application-list candidate: ticket 02

The candidate starts at shared test-support revision
`a355ff811f2501ab6ff7cefb7a4732dc62320ae6`. The JDBC implementation was
replayed before production edits. The same baseline fixtures, request cases and
assertions then passed unchanged against the Criteria-backed
`ApplicationListReadQuery.find` boundary.

## Reproduction

Java 25.0.1, Gradle 9.9.3 and Docker 29.9.3 were available. Integration tests
used disposable PostgreSQL 17 Testcontainers.

Before production changes:

```shell
./gradlew :data-access-service-axon:spotlessCheck \
  :data-access-service-axon:test --tests '*ReadModelArchitectureTest' \
  :data-access-service-axon:integrationTest \
  --tests '*ApplicationListBaselineIntegrationTest' \
  --tests '*PgWireObservationTest' \
  --tests '*ApplicationListReadQueryIntegrationTest' \
  --tests '*ApplicationReadTablesIntegrationTest' --offline --quiet
./gradlew :data-access-service-axon:captureApplicationListBaseline --offline --quiet
```

Both commands passed on unchanged JDBC production code.

After the Criteria switch:

```shell
./gradlew :data-access-service-axon:spotlessCheck \
  :data-access-service-axon:test \
  --tests '*ReadModelArchitectureTest' \
  --tests '*ApplicationListReadGatewayTest' \
  --tests '*ApplicationProjectionTest' \
  --tests '*ApplicationReadModelAssemblerTest' \
  :data-access-service-axon:integrationTest \
  --tests '*ApplicationListBaselineIntegrationTest' \
  --tests '*PgWireObservationTest' \
  --tests '*ApplicationListReadQueryIntegrationTest' \
  --tests '*ApplicationReadTablesIntegrationTest' --offline --quiet
./gradlew :data-access-service-axon:captureApplicationListBaseline --offline --quiet
```

Both commands passed. The shared baseline assertions were not changed. The
separate PostgreSQL read-after-update test also passed, confirming later reads
observe a changed projection row rather than a stale managed entity. Full
module `test`, `integrationTest`, `pactBootCheck`, `checkstyleMain`, and
`jacocoTestCoverageVerification` (90% line and branch coverage per class)
also passed. Pre-existing Checkstyle warnings remain in unrelated `test` and
`integrationTest` files (zero warnings in new or changed files).

Ticket 01's final JDBC captures and the Criteria candidate capture are
preserved outside Git in `.scratch/pr-686-read-tables-review/`:

- `.scratch/pr-686-read-tables-review/jdbc-baseline-final-run-{1,2,3}.txt`
- `.scratch/pr-686-read-tables-review/criteria-candidate-run-1.txt`

The captures contain 41 shared request/failure cases. Totals, ordered thin-row
observations, read models, linked groups, member summaries, and failure
responses compare identically across all 41 cases.

## SQL and plan observations

The candidate page query selects mapped columns from
`data_access_read_model.application`, filters on bound `stage`, optional
filters and office codes, then orders by the selected timestamp and
`application_id`. The Criteria LIKE expression renders an explicit
`ESCAPE '\'`; the unchanged tests for `%`, `_` and backslash patterns pass
against the JDBC expectations.

The page and count share the same Specification. Spring Data can infer totals
without executing a count on some first/short pages. Empty office scope returns
zero rows and zero total without a database statement. Linked-group
enrichment remains JDBC, and the link lookup receives only distinct IDs from
the authorized page. Group members remain in position order; the latest
modified group is selected without a new tie-break for equal modification
times.

On the deterministic 50,000-row plan fixture, Criteria's unrestricted and
office-scoped page queries used `idx_rm_application_modified` with an
incremental sort. Unrestricted and office-scoped counts used sequential scans.
The rare-first-name count used the existing
`idx_rm_application_client_first_name` bitmap index; its page used the
modified-time index and incremental sort, with the name predicate as a filter.
These operators match the JDBC baseline observations for the same fixture.
The estimated/actual page row width was 157 bytes for the mapped entity versus
127 bytes for the JDBC projection. This is a query-shape difference to assess
against representative workloads; small-fixture plan timings are diagnostic
only.

The candidate issues one additional JDBC statement for page-level
application-to-group links before the existing group and member-summary
queries. In the shared capture, selected statement counts were: unrestricted
4 (JDBC 4), office first page 5 (JDBC 4), office standalone page 3 (JDBC 2),
both offices 4 (JDBC 4), empty scope 0 (JDBC 0), case-insensitive prefix 4
(JDBC 4). Some candidate protocol exchange counts were not inferable from the
test-only observer; do not treat statement counts as network round-trip or
latency measurements.

The office-A lead still receives the linked office-B member's summary. This is
the pre-existing mixed-office visibility discrepancy recorded by ticket 01,
not an accepted access policy or a change introduced here.

## Compatibility and scope

`FindAllApplicationsQuery` retains its existing null-to-unrestricted
normalization for caller compatibility. The list query passes that resolved
scope to a gateway that rejects a missing scope and is the only production
class allowed to depend on the narrow paged repository.

No schema, index, API contract, detail/work-list query, projection upsert or
reset handler was changed. The `version` column is mapped as the stream
sequence number and is not a JPA `@Version`.

The plan observations are evidence for follow-on review, not a recommendation
to replace JDBC. The query-plan and operational decision remains for ticket 03.

# Application-list Criteria API spike: comparison and recommendation

> Reader-facing overview: [Criteria spike summary](criteria-spike-summary.md).

## Recommendation

**Adopt Spring Data JPA Criteria for the application-list query** (filtering,
sorting, counting, and paging over `data_access_read_model.application`), while
retaining JDBC for page-level linked-group enrichment.

This recommendation applies only to `ApplicationListReadQuery` on the
per-aggregate read tables. It does not authorise merging or deploying without
maintainer review, does not change schema or indexes, and does not approve the
pre-existing mixed-office linked-member visibility discrepancy documented below.

### Decision rationale

1. **Access boundary enforced:** `ApplicationListReadGateway` requires a
   non-null `ReadAccessScope`, short-circuits empty office scopes without
   querying PostgreSQL, and composes the office predicate before paging or
   counting. `ApplicationListReadTableRepository` exposes only paged
   Specification reads, and `ReadModelArchitectureTest` blocks any other
   production class from depending on it.
2. **Functional parity demonstrated:** All 41 shared request and failure cases
   returned identical totals, ordered application IDs, thin read-model fields,
   linked-group records, member ordering, member details, and missing-member
   exceptions across two sequential paired runs of JDBC and Criteria.
3. **No material query-plan regression:** On the 50,000-row fixture under
   PostgreSQL 17 defaults (`plan_cache_mode = auto`), Criteria uses the same
   indexes and scan operators as JDBC (`idx_rm_application_modified` for page
   queries, `idx_rm_application_client_first_name` for the selective name-prefix
   count). Three measurable database-cost trade-offs exist — one extra JDBC
   statement for page-level group links when a count also runs, wider entity
   column projection, and reliance on PostgreSQL custom plans for the
   parameterised `stage = ?` predicate — and none causes a material regression
   on the tested workloads.

## Revisions and identity verification

| Artefact | Git revision | Notes |
| --- | --- | --- |
| Production JDBC baseline | `70bfb1ec5126217321ef4d2d7b8f458fcf5f336e` | `spike/read-tables-per-aggregate` (PR #686) |
| Shared test-support baseline (Ticket 01) | `a355ff811f2501ab6ff7cefb7a4732dc62320ae6` | Unchanged JDBC production query + shared fixtures, assertions, and harness |
| Criteria candidate (Ticket 02) | `4f0f43798d472abda1ba672adc73ecf5067eacaa` | Criteria gateway, entity, repository, Specifications, ArchUnit rule, and read-after-update test |

Identity proof:

```shell
git diff --stat a355ff811f2501ab6ff7cefb7a4732dc62320ae6..4f0f43798d472abda1ba672adc73ecf5067eacaa -- \
  'data-access-service-axon/src/integrationTest/java/uk/gov/justice/laa/dstew/access/ApplicationListBaseline*' \
  'data-access-service-axon/src/integrationTest/java/uk/gov/justice/laa/dstew/access/PgWire*'
```

The command returned zero changed lines. Both reproductions used identical
fixtures, request manifests, assertions, and measurement instrumentation.

## Environment and reproduction

Paired runs executed sequentially on the same host (Java 25, Gradle 9.9.3,
Docker, disposable `postgres:17-alpine` Testcontainers) in separate worktrees
checked out at `a355ff811` (JDBC) and `4f0f43798` (Criteria). Run order was
Pair 1 (JDBC then Criteria) followed by Pair 2 (JDBC then Criteria), each in a
fresh container with `ANALYZE` run before capture.

PostgreSQL settings matched across all four runs:

- Server: `PostgreSQL 17.12 on aarch64-unknown-linux-musl`
- `TimeZone`: `Europe/London`
- `lc_collate`: `en_US.utf8`
- `work_mem`: `4MB`
- `random_page_cost`: `4`

Command run in each worktree:

```shell
./gradlew :data-access-service-axon:captureApplicationListBaseline --offline --quiet
```

Raw paired captures are preserved outside Git in
`.scratch/pr-686-read-tables-review/`:

- `jdbc-pair-run-1.txt` and `jdbc-pair-run-2.txt` (at `a355ff811`)
- `criteria-pair-run-1.txt` and `criteria-pair-run-2.txt` (at `4f0f43798`)
- Original Ticket 01 baseline captures remain untouched at
  `jdbc-baseline-final-run-{1,2,3}.txt`.

## Functional parity, access boundary, and write-path evidence

### Functional parity across all 41 cases

A deterministic comparison script checked every section of all four paired
captures (totals, ordered application IDs, all mapped thin fields, linked
groups, member order, member summaries, and missing-member exceptions) and
exited with status 0: **41/41 cases matched identically; 0 differences**.

Representative verified behaviours:

- **Scope enforcement:** Unrestricted (total 4), office A first page (total 2,
  excluding higher-sorting office B row), office A standalone page, both offices
  (total 4), and empty office scope (total 0, 0 rows, 0 SQL statements).
- **Filtering and sorting:** Draft exclusion, status, LAA reference, matter type,
  date of birth, auto-grant state, AND combinations, case-insensitive name
  prefixes (`aL`), LIKE wildcard and backslash patterns (`%`, `_`, `\`), null
  fields, both sort modes (`SUBMITTED_DATE` and `LAST_UPDATED_DATE`) in ascending
  and descending directions, tied timestamps with `application_id ASC`
  tie-breaker, exact final page, and beyond final page.
- **Linked-group enrichment:** Ungrouped applications, overlapping group
  memberships selecting the most recently modified group, member ordering by
  `position`, and the expected failure when a required member summary is missing
  or incomplete.

### Access boundary and write-path checks

Verification passed on `4f0f43798`:

- `:data-access-service-axon:spotlessCheck` and `:data-access-service-axon:checkstyleMain`
- Full `:data-access-service-axon:test` (including `ReadModelArchitectureTest`,
  `ApplicationListReadGatewayTest`, `ApplicationProjectionTest`,
  `ApplicationReadModelAssemblerTest`)
- Full `:data-access-service-axon:integrationTest` (including
  `ApplicationListBaselineIntegrationTest`, `ApplicationListReadQueryIntegrationTest`,
  `ApplicationReadTablesIntegrationTest`, and the new read-after-JDBC-update
  freshness test)
- `:data-access-service-axon:pactBootCheck`
- `:data-access-service-axon:jacocoTestCoverageVerification` (90% line and
  branch coverage per class)

Remaining boundaries to note explicitly:

- `FindAllApplicationsQuery` retains its pre-existing null-to-unrestricted
  constructor default for caller compatibility. The gateway enforces non-null
  scope once resolved; removing the legacy default is outside this spike.
- `ReadModelArchitectureTest` prevents bypassing `ApplicationListReadGateway`
  for `ApplicationListReadTableRepository`; it does not govern JDBC group
  enrichment or unrelated SQL queries.
- Schema (`V42`), indexes, projection upserts, reset handlers, API contracts,
  detail reads, work-list reads, and command-side behaviour are unchanged.

## Database work and query-plan comparison

### Representative statement counts

| Request case | JDBC stmts (Run 1/2) | Criteria stmts (Run 1/2) | Difference and cause |
| --- | :---: | :---: | --- |
| `unrestricted` (short page, 4/10) | 4 / 4 | 4 / 4 | Net 0: Spring Data skips count (-1); separate group-link query (+1) |
| `office` (page 1 of 2, size 1) | 4 / 4 | 5 / 5 | +1: count runs; separate page-level group-link query |
| `office standalone` (page 2 of 2, size 1) | 2 / 2 | 3 / 3 | +1: count runs; separate page-level group-link query (no groups found) |
| `both offices` (short page, 4/10) | 4 / 4 | 4 / 4 | Net 0: Spring Data skips count (-1); separate group-link query (+1) |
| `empty office` | 0 / 0 | 0 / 0 | Identical short-circuit before database |
| `case-insensitive prefix` (`aL`, 3/10) | 4 / 4 | 4 / 4 | Net 0: Spring Data skips count (-1); separate group-link query (+1) |
| `no matches` | 2 / 2 | 1 / 1 | -1: Spring Data skips count on empty first page; group lookup skipped |
| `beyond final page` | 2 / 2 | 2 / 2 | Identical: page + count; group lookup skipped on empty page |
| `plan unrestricted` (50k fixture, 10/45k) | 2 / 2 | 3 / 3 | +1: separate page-level group-link query (`DISTINCT ON`) |
| `plan office A` (50k fixture, 10/20k) | 2 / 2 | 3 / 3 | +1: separate page-level group-link query (`DISTINCT ON`) |
| `plan rare prefix` (50k fixture, 10/500) | 2 / 2 | 3 / 3 | +1: separate page-level group-link query (`DISTINCT ON`) |

Note on wire-level exchanges: JDBC recorded deterministic serialized exchanges
matching statement counts on these cases. For Criteria, the test-only wire
observer reported `not inferable` (`max-in-flight=2`) because Hibernate/pgjdbc
pipelined extended-protocol messages. Do not equate statement counts with
production network latency.

### 50,000-row plan fixture comparison

Fixture: 50,000 rows (45,000 submitted, 5,000 drafts; 20,000 office A, 25,000
office B; 500 `Rare` first-name prefix). Timings below are diagnostic only.

| Case & query | JDBC plan & buffers (Run 1/2) | Criteria plan & buffers (Run 1/2) | Assessment |
| --- | --- | --- | --- |
| `plan unrestricted` page | `Limit -> Incremental Sort -> Nested Loop [Index Scan(idx_rm_application_modified), Lateral Hash Join(linked_group, linked_group_member)]`, width 127, **17/17** hit blks | `Limit -> Incremental Sort -> Index Scan(idx_rm_application_modified)`, width 668, **5/5** hit blks | Same index and sort; Criteria touches fewer buffers in page query, transfers wider entity rows |
| `plan unrestricted` count | `Aggregate -> Seq Scan(application)`, **1065/1065** hit blks | `Aggregate -> Seq Scan(application)`, **1065/1065** hit blks | Identical plan and buffer work (90% table selectivity) |
| `plan office A` page | `Limit -> Incremental Sort -> Nested Loop [Index Scan(idx_rm_application_modified), Lateral ...]`, width 127, **17/17** hit blks | `Limit -> Incremental Sort -> Index Scan(idx_rm_application_modified)`, width 668, **5/5** hit blks | Same index and sort; fewer page-query buffers under Criteria |
| `plan office A` count | `Aggregate -> Seq Scan(application)`, **1065/1065** hit blks | `Aggregate -> Seq Scan(application)`, **1065/1065** hit blks | Identical plan and buffer work (40% table selectivity) |
| `plan rare prefix` page | `Limit -> Incremental Sort -> Nested Loop [Index Scan(idx_rm_application_modified), Lateral ...]`, width 127, **50/50** hit blks | `Limit -> Incremental Sort -> Index Scan(idx_rm_application_modified)`, width 668, **38/38** hit blks | Same index and sort; fewer page-query buffers under Criteria |
| `plan rare prefix` count | `Aggregate -> Bitmap Heap Scan -> Bitmap Index Scan(idx_rm_application_client_first_name)`, **502/502** hit blks | `Aggregate -> Bitmap Heap Scan -> Bitmap Index Scan(idx_rm_application_client_first_name)`, **502/502** hit blks | Expression index preserved despite `ESCAPE '\'` |
| Criteria group-link enrichment (`plan *`) | Embedded in page lateral join (0 extra statements) | `Unique -> Sort -> Hash Join(linked_group_member, linked_group)` via `SELECT DISTINCT ON`, **1/1** hit blk | Adds 1 JDBC statement per non-empty page; bounded to distinct page IDs |

### Parameterised `stage = ?` and PostgreSQL plan caching

JDBC emits a literal predicate (`a.stage = 'SUBMITTED'`), while Criteria binds
a parameter (`alrtr1_0.stage = ?`). Because `idx_rm_application_modified`,
`idx_rm_application_submitted`, and `idx_rm_application_office_submitted` are
partial indexes (`WHERE stage = 'SUBMITTED'`), a separate disposable
PostgreSQL 17 diagnostic tested prepared-statement behaviour on a 50,000-row
table:

- **Default `plan_cache_mode = auto` (executions 1 and 6+):** PostgreSQL
  compares the generic plan cost (`~3,872`) against the custom plan cost
  (`~1.77`) and stays on the custom plan. Both unrestricted and office-scoped
  Criteria queries continue to use `Index Scan Backward using idx_rm_application_modified`
  (4 shared hit blocks for unrestricted; planning time ~0.06–0.12 ms).
- **Diagnostic `plan_cache_mode = force_generic_plan`:** Criteria loses the
  partial index and falls back to `Parallel Seq Scan` + `top-N heapsort` (1,212
  shared hit blocks). JDBC's literal `stage = 'SUBMITTED'` keeps the partial
  index (4 shared hit blocks).

Operational constraint: keep PostgreSQL's default `plan_cache_mode = auto`. If
generic-plan caching is ever forced, or if high-offset pages make generic plan
cost competitive with custom plans, inline the constant stage predicate or
revisit partial-index alignment.

## Known issues, limitations, and follow-up proposals

### Pre-existing baseline concerns (unchanged by Criteria)

- **Mixed-office linked-member visibility discrepancy:** An office-A lead
  application still receives the summary of a linked office-B member in its
  list response. This matches the JDBC baseline and is recorded for separate
  access-policy review, not accepted as intended policy.
- **Pre-existing Checkstyle warnings:** `checkstyleTest` and
  `checkstyleIntegrationTest` fail on pre-existing warnings in unrelated files;
  all new and modified files have zero Checkstyle warnings.
- **Unspecified equal-timestamp group tie-break:** Overlapping linked groups
  with identical `modified_at` timestamps have no deterministic tie-breaker in
  either implementation.

### Candidate trade-offs (non-blocking)

- **One additional JDBC statement on non-empty pages when count executes** for
  the `DISTINCT ON` group-link lookup.
- **Wider row projection** (19 mapped entity columns vs 11 JDBC columns + 2
  lateral columns).
- **Custom-plan reliance** for `stage = ?` against partial indexes under
  `plan_cache_mode = auto`.

### Unverified assumptions

- Small-fixture and 50,000-row container timings are diagnostic only, not
  production latency benchmarks.
- Network round-trip impact of the extra group-link statement under production
  database RTT and connection-pool load was not measured.
- Full hydrated API responses (including `application_data` payload loading and
  prior authorities) were verified by existing unit/integration tests rather
  than the direct-row baseline harness.

### Bounded follow-up proposals (not implemented here)

1. Resolve the mixed-office linked-member visibility policy with product and
   security owners before changing linked-group enrichment queries.
2. If production telemetry shows the extra `DISTINCT ON` round trip or wide
   entity projection is measurable at scale, evaluate a narrow JPA tuple/DTO
   projection or an index on `linked_group_member (application_id, group_id)`
   separately.
3. Clean up the pre-existing `checkstyleTest` and `checkstyleIntegrationTest`
   warnings in a dedicated maintenance PR.

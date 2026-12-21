# Application-list query spike: summary

## Outcome

The spike found that Spring Data JPA Criteria can replace the JDBC query used
to filter, sort, count, and page the application list without changing the
results in the cases tested. The recommendation is to use Criteria for that
part of the query and keep JDBC for linked-group details.

This is a focused recommendation for the application-list read path. It is not
a general authorisation approval, a production performance guarantee, or a
decision to change other queries.

## What changed in the candidate

The candidate reads application rows from the existing
`data_access_read_model.application` table through a Criteria-based gateway.
The gateway requires an access scope and applies office restrictions before it
selects rows or calculates totals. An empty office scope returns no rows and a
total of zero. A narrow repository exposes only the paged read operation, and
an architecture test prevents other production classes from bypassing the
gateway.

The candidate leaves the database schema, indexes, API contract, projection
writes, detail reads, work-list reads, and command behaviour unchanged.
Linked-group information remains a JDBC lookup for the applications on the
authorised page.

## Evidence

The JDBC and Criteria implementations were exercised against the same
PostgreSQL 17 test setup, fixtures, requests, and assertions in two paired
runs. All 41 request and failure cases matched: returned rows and their order,
totals, mapped fields, linked-group details, member order, and expected
failures.

The cases included office-restricted and unrestricted results, an empty office
scope, drafts, filters, case-insensitive name prefixes, wildcard characters,
sort directions, tied timestamps, page boundaries, and incomplete group
summaries. The suite also checked that a later read sees a projection row
changed through JDBC.

A separate test fixture contained 50,000 application rows. Under the tested
PostgreSQL defaults, the Criteria and JDBC page and count queries used the same
important indexes and scan types. The name-prefix count retained its
case-insensitive name index. These fixture results are useful for comparing
query work; they are not a benchmark of production latency or load.

## Trade-offs and limits

- **Linked-group lookup:** Criteria can add a separate JDBC statement to find
  group links for a non-empty page. The number of queries does not grow once
  per application; the lookup receives the page's distinct application IDs.
  Depending on whether Spring Data can infer the total without a count query,
  this may or may not increase the total statement count for a request.
- **Selected columns:** The Criteria entity query reads more columns than the
  JDBC page query. The test plans did not show a material cost regression, but
  production workload impact was not measured.
- **PostgreSQL partial indexes:** The Criteria query binds the submitted-stage
  value as a parameter. PostgreSQL's normal plan selection retained the
  relevant partial index in the test. A diagnostic forced-generic-plan case
  did not. Keep PostgreSQL's default `plan_cache_mode = auto`; revisit the
  query if database plan-cache settings change.
- **Linked-member visibility:** The existing response for an office-A
  application can include summary details for a linked office-B application.
  Criteria reproduced the JDBC behaviour. This is a separate access-policy
  issue, not evidence that the behaviour is intended.
- **Compatibility default:** Existing callers that omit an access scope still
  receive the query's legacy unrestricted default. The new gateway requires a
  resolved scope, but this spike did not remove the legacy default.

## Verification

The candidate passed the module's formatting check, main-source Checkstyle,
unit tests, PostgreSQL integration tests, Pact boot check, and 90% per-class
line and branch coverage verification. Existing warnings in unrelated test
files still cause the test-source and integration-test Checkstyle tasks to
fail; no new or changed files produced those warnings.

## Detailed evidence

See [the full comparison and recommendation](criteria-comparison-03.md) for
the test scope, query-plan observations, statement counts, verification
commands, and remaining assumptions.

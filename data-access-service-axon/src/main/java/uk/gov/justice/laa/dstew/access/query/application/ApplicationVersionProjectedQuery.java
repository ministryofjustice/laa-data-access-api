package uk.gov.justice.laa.dstew.access.query.application;

import java.util.UUID;

/** Checks whether the Application projection has reached at least the given Application version. */
public record ApplicationVersionProjectedQuery(UUID applicationId, long applicationVersion) {}

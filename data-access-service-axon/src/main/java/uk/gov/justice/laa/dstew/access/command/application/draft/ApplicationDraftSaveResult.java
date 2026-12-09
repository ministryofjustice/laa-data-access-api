package uk.gov.justice.laa.dstew.access.command.application.draft;

/**
 * Result of a v1 create-draft write.
 *
 * @param projected {@code true} when the projection confirmed the draft is readable
 * @param version the application version after the write
 */
public record ApplicationDraftSaveResult(boolean projected, long version) {}

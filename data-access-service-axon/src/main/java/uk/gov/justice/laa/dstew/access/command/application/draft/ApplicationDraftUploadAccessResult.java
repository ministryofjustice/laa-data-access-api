package uk.gov.justice.laa.dstew.access.command.application.draft;

/** An open-draft check and its retained office owner, which may be absent on historical drafts. */
public record ApplicationDraftUploadAccessResult(boolean exists, String officeCode) {}

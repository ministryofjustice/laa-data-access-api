package uk.gov.justice.laa.dstew.access.command.application.draft;

import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;

/** Distinguishes an open draft with no matching document from a non-draft Application. */
public record DraftDocumentResult(boolean openDraft, EvidenceDocument document) {
  @Override
  public String toString() {
    return "DraftDocumentResult[openDraft=" + openDraft + "]";
  }
}

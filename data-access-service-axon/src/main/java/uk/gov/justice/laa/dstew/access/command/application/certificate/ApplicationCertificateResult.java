package uk.gov.justice.laa.dstew.access.command.application.certificate;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Certificate for an accessible Application, if one has been recorded. */
public record ApplicationCertificateResult(@Nullable Map<String, Object> certificate) {}

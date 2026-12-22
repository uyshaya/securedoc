package com.oppshan.securedoc.service;

/**
 * Vocabulary of substitution tokens supported by
 * {@link DocxMarkerSubstitutor}. Each constant carries its
 * {@code {{token}}} string -- that's the literal admins type into Word
 * when authoring a template ("place {@code {{residentName}}} where the
 * resident's name should appear"). New tokens require a matching entry
 * in {@link DocumentGenerationService#buildValueMap}.
 *
 * <p>{@link #RESIDENT_ADDRESS} is the street-level address the resident
 * typed on the request form (house no., building, street, sitio/purok) --
 * never the barangay or city, which templates print after the marker.
 * Requests submitted before the form collected an address fall back to
 * the per-organization resident masterlist, matched by name + date of
 * birth; with no match the marker is left unchanged, a deliberate signal
 * that the data is missing.
 *
 * <p>{@link #VERIFICATION_QR} is a position, not a value: it marks where
 * {@link VerificationStamp} draws the verification QR code and its text,
 * so it has no entry in {@code buildValueMap}. {@link DocxMarkerSubstitutor}
 * prints it in white, so it stays findable in the rendered PDF without
 * showing.
 */
public enum TemplatePlaceholder {
    RESIDENT_NAME("residentName"),
    RESIDENT_ADDRESS("residentAddress"),
    REQUEST_REASON("requestReason"),
    DATE_ISSUED("dateIssued"),
    REFERENCE_NUMBER("referenceNumber"),
    DOCUMENT_NAME("documentName"),
    ORGANIZATION_NAME("organizationName"),
    VERIFICATION_QR("verificationQr");

    private final String token;

    TemplatePlaceholder(String token) {
        this.token = token;
    }

    public String token() {
        return token;
    }

    /**
     * The marker as an author types it: {@code {{token}}}.
     */
    public String marker() {
        return "{{" + token + "}}";
    }

    /**
     * True if {@code tokenName} (the bare name, no braces) matches one of the
     * supported placeholders. Used by {@link TemplateManagementService} to
     * reject templates that reference a token this system can't fill.
     */
    public static boolean isKnownToken(String tokenName) {
        for (final var placeholder : values()) {
            if (placeholder.token.equals(tokenName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The full supported vocabulary rendered as {@code {{token}}, {{token}}}
     * for display in upload-error messages, so an author who used the wrong
     * (or no) marker sees exactly what they can type.
     */
    public static String tokenVocabulary() {
        final var builder = new StringBuilder();
        for (final var placeholder : values()) {
            if (!builder.isEmpty()) {
                builder.append(", ");
            }
            builder.append(placeholder.marker());
        }
        return builder.toString();
    }
}

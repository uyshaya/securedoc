package com.oppshan.securedoc.service;

import jakarta.enterprise.context.ApplicationScoped;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Calendar;
import java.util.TimeZone;

/**
 * Adds an invisible PAdES signature field to an issued PDF, so PDF readers
 * such as Acrobat show the document's signature. {@link #prepare} adds the
 * field and hashes the bytes it will cover; the pki module signs that hash;
 * {@link PreparedPdfSignature#complete} writes the signature into the field.
 *
 * <p>The field is an incremental update appended to the PDF, so the
 * original bytes stay as they are. Its byte range covers the whole file
 * except the signature itself.
 */
@ApplicationScoped
public class PdfSignatureField {

    /**
     * The zone of the signing time written in the signature dictionary,
     * which PDF readers display as the signing time.
     */
    static final ZoneId SIGNING_TIME_ZONE = ZoneId.of("Asia/Manila");

    /**
     * Adds the signature field to {@code pdfBytes}. Close the result once
     * done, completed or not.
     *
     * @param referenceNumber the document's reference number, in the
     *                        signature's reason
     * @param approverName    the approving official, the signer's name
     * @param signedAt        the signing time
     * @throws IllegalStateException when the bytes aren't a readable PDF
     */
    public PreparedPdfSignature prepare(byte[] pdfBytes, String referenceNumber, String approverName,
                                        Instant signedAt) {
        try {
            final var document = Loader.loadPDF(pdfBytes);
            try {
                document.addSignature(signatureDictionary(referenceNumber, approverName, signedAt));
                final var output = new ByteArrayOutputStream();
                final var externalSigning = document.saveIncrementalForExternalSigning(output);
                final var signedContent = externalSigning.getContent().readAllBytes();
                return new PreparedPdfSignature(document, externalSigning, output,
                        DocumentHash.sha256(signedContent));
            } catch (IOException | RuntimeException exception) {
                document.close();
                throw exception;
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Could not add a signature field to the document " + referenceNumber,
                    exception);
        }
    }

    /**
     * A PAdES baseline signature ({@code ETSI.CAdES.detached}); its signing
     * time is this dictionary's, not the CMS's.
     */
    private static PDSignature signatureDictionary(String referenceNumber, String approverName, Instant signedAt) {
        final var signature = new PDSignature();
        signature.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
        signature.setSubFilter(PDSignature.SUBFILTER_ETSI_CADES_DETACHED);
        signature.setName(approverName);
        signature.setReason(referenceNumber + " approved by " + approverName);
        signature.setSignDate(signingTime(signedAt));
        return signature;
    }

    private static Calendar signingTime(Instant signedAt) {
        final var calendar = Calendar.getInstance(TimeZone.getTimeZone(SIGNING_TIME_ZONE));
        calendar.setTimeInMillis(signedAt.toEpochMilli());
        return calendar;
    }
}

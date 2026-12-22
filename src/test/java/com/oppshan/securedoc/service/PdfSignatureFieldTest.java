package com.oppshan.securedoc.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdfwriter.compress.CompressParameters;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PdfSignatureFieldTest {

    private static final String REFERENCE = "REQ-2026-0001";
    private static final String APPROVER = "Maria Santos";
    private static final Instant SIGNED_AT = Instant.parse("2026-12-20T03:15:00Z");
    // Stands in for the pki module's CMS signature; the field holds whatever bytes it is given.
    private static final byte[] CMS_SIGNATURE = filled(3000, (byte) 0x30);

    private final PdfSignatureField pdfSignatureField = new PdfSignatureField();

    private byte[] stampedPdf;

    @BeforeEach
    void createPdf() throws IOException {
        stampedPdf = onePagePdf();
    }

    @Test
    void prepare_digestIsOfTheBytesTheFinishedSignatureCovers() throws IOException {
        final byte[] digest;
        final byte[] signedPdf;
        try (final var prepared = prepare()) {
            digest = prepared.signedContentDigest();
            signedPdf = prepared.complete(CMS_SIGNATURE);
        }

        assertArrayEquals(DocumentHash.sha256(onlySignature(signedPdf).getSignedContent(signedPdf)), digest);
    }

    @Test
    void complete_writesTheSignatureIntoTheField() throws IOException {
        final var signedPdf = signedPdf();

        final var contents = onlySignature(signedPdf).getContents(signedPdf);
        assertArrayEquals(CMS_SIGNATURE, Arrays.copyOf(contents, CMS_SIGNATURE.length));
        assertArrayEquals(new byte[contents.length - CMS_SIGNATURE.length],
                Arrays.copyOfRange(contents, CMS_SIGNATURE.length, contents.length));
    }

    @Test
    void complete_coversTheWholeFileExceptTheSignature() throws IOException {
        final var signedPdf = signedPdf();

        final var signature = onlySignature(signedPdf);
        final var byteRange = signature.getByteRange();
        final var hexDigits = signature.getContents(signedPdf).length * 2;
        assertThat(byteRange[0], is(0));
        assertThat(byteRange[2] - byteRange[1], is(hexDigits + 2));
        assertThat(byteRange[2] + byteRange[3], is(signedPdf.length));
    }

    @Test
    void complete_appendsToTheStampedPdfWithoutChangingIt() throws IOException {
        final var signedPdf = signedPdf();

        assertArrayEquals(stampedPdf, Arrays.copyOf(signedPdf, stampedPdf.length));
    }

    @Test
    void complete_writesAClassicCrossReferenceTableLikeTheStampedPdf() {
        final var signedPdf = signedPdf();

        assertThat(endsWithClassicCrossReferenceTable(signedPdf), is(true));
    }

    @Test
    void complete_makesAPadesSignatureNamingTheApprover() throws IOException {
        final var signature = onlySignature(signedPdf());

        assertThat(signature.getFilter(), is(PDSignature.FILTER_ADOBE_PPKLITE.getName()));
        assertThat(signature.getSubFilter(), is(PDSignature.SUBFILTER_ETSI_CADES_DETACHED.getName()));
        assertThat(signature.getName(), is(APPROVER));
        assertThat(signature.getReason(), is(REFERENCE + " approved by " + APPROVER));
    }

    @Test
    void complete_recordsTheSigningTimeInManilaTime() throws IOException {
        final var signDate = onlySignature(signedPdf()).getSignDate();

        assertThat(signDate.toInstant(), is(SIGNED_AT));
        assertThat(signDate.getTimeZone().getRawOffset(), is(8 * 60 * 60 * 1000));
    }

    @Test
    void complete_whenTheSignatureDoesNotFitTheField_fails() {
        try (final var prepared = prepare()) {
            final var oversized = filled(20_000, (byte) 0x30);

            assertThrows(IllegalStateException.class, () -> prepared.complete(oversized));
        }
    }

    @Test
    void prepare_whenTheBytesAreNotAPdf_fails() {
        final var notAPdf = "not a pdf".getBytes(StandardCharsets.UTF_8);

        assertThrows(IllegalStateException.class,
                () -> pdfSignatureField.prepare(notAPdf, REFERENCE, APPROVER, SIGNED_AT));
    }

    private PreparedPdfSignature prepare() {
        return pdfSignatureField.prepare(stampedPdf, REFERENCE, APPROVER, SIGNED_AT);
    }

    private byte[] signedPdf() {
        try (final var prepared = prepare()) {
            return prepared.complete(CMS_SIGNATURE);
        }
    }

    private static PDSignature onlySignature(byte[] signedPdf) throws IOException {
        try (final var document = Loader.loadPDF(signedPdf)) {
            final var signatures = document.getSignatureDictionaries();
            assertThat(signatures.size(), is(1));
            return signatures.getFirst();
        }
    }

    /**
     * Saved as {@link VerificationStamp} saves it.
     */
    private static byte[] onePagePdf() throws IOException {
        try (final var document = new PDDocument()) {
            document.addPage(new PDPage(PDRectangle.A4));
            final var output = new ByteArrayOutputStream();
            document.save(output, CompressParameters.NO_COMPRESSION);
            return output.toByteArray();
        }
    }

    /**
     * Whether the last {@code startxref} points at a classic {@code xref}
     * table rather than a cross-reference stream.
     */
    private static boolean endsWithClassicCrossReferenceTable(byte[] pdfBytes) {
        final var text = new String(pdfBytes, StandardCharsets.ISO_8859_1);
        final var keyword = "startxref";
        final var offsetStart = text.lastIndexOf(keyword) + keyword.length();
        final var offset = Integer.parseInt(text.substring(offsetStart, text.indexOf("%%EOF", offsetStart)).strip());
        return text.startsWith("xref", offset);
    }

    private static byte[] filled(int length, byte value) {
        final var bytes = new byte[length];
        Arrays.fill(bytes, value);
        return bytes;
    }
}

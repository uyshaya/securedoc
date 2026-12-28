package com.oppshan.securedoc.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdfwriter.compress.CompressParameters;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class PdfSignatureReaderTest {

    private static final Instant SIGNED_AT = Instant.parse("2026-12-20T03:15:00Z");
    // Stands in for the pki module's CMS signature; the field holds whatever bytes it is given.
    private static final byte[] CMS_SIGNATURE = filled(3000, (byte) 0x30);

    private final PdfSignatureField pdfSignatureField = new PdfSignatureField();
    private final PdfSignatureReader pdfSignatureReader = new PdfSignatureReader();

    @Test
    void read_returnsTheDigestTheSignatureWasMadeOver() throws IOException {
        final byte[] preparedDigest;
        final byte[] signedPdf;
        try (final var prepared = pdfSignatureField.prepare(onePagePdf(), "REQ-1", "Maria Santos", SIGNED_AT)) {
            preparedDigest = prepared.signedContentDigest();
            signedPdf = prepared.complete(CMS_SIGNATURE);
        }

        final var embedded = pdfSignatureReader.read(signedPdf).orElseThrow();

        assertArrayEquals(preparedDigest, embedded.signedContentDigest());
    }

    @Test
    void read_returnsTheSignatureFromTheField() throws IOException {
        final var embedded = pdfSignatureReader.read(signed(onePagePdf())).orElseThrow();

        assertArrayEquals(CMS_SIGNATURE, Arrays.copyOf(embedded.cmsSignature(), CMS_SIGNATURE.length));
    }

    @Test
    void read_isEmptyForAPdfWithoutSignature() throws IOException {
        assertThat(pdfSignatureReader.read(onePagePdf()).isEmpty(), is(true));
    }

    @Test
    void read_isEmptyWhenBytesFollowTheSignedRange() throws IOException {
        final var signedPdf = signed(onePagePdf());
        final var appended = Arrays.copyOf(signedPdf, signedPdf.length + 1);
        appended[signedPdf.length] = '\n';

        assertThat(pdfSignatureReader.read(appended).isEmpty(), is(true));
    }

    @Test
    void read_isEmptyForAPdfSignedTwice() throws IOException {
        final var signedTwice = signed(signed(onePagePdf()));

        assertThat(pdfSignatureReader.read(signedTwice).isEmpty(), is(true));
    }

    @Test
    void read_isEmptyForBytesThatAreNotAPdf() {
        final var notAPdf = "not a pdf".getBytes(StandardCharsets.UTF_8);

        assertThat(pdfSignatureReader.read(notAPdf).isEmpty(), is(true));
    }

    private byte[] signed(byte[] pdfBytes) {
        try (final var prepared = pdfSignatureField.prepare(pdfBytes, "REQ-1", "Maria Santos", SIGNED_AT)) {
            return prepared.complete(CMS_SIGNATURE);
        }
    }

    private static byte[] onePagePdf() throws IOException {
        try (final var document = new PDDocument()) {
            document.addPage(new PDPage(PDRectangle.A4));
            final var output = new ByteArrayOutputStream();
            document.save(output, CompressParameters.NO_COMPRESSION);
            return output.toByteArray();
        }
    }

    private static byte[] filled(int length, byte value) {
        final var bytes = new byte[length];
        Arrays.fill(bytes, value);
        return bytes;
    }
}

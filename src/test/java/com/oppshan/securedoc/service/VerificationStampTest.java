package com.oppshan.securedoc.service;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;

class VerificationStampTest {

    private static final String TOKEN = "3f2b6c1e-9a4d-4f7e-8b21-5c0d9e7a1f44";
    private static final String REFERENCE = "REQ-2026-0001";
    private static final int RENDER_DPI = 200;

    private final VerificationStamp verificationStamp = new VerificationStamp("https://securedoc.example/");

    @BeforeAll
    static void renderWithoutDisplay() {
        System.setProperty("java.awt.headless", "true");
    }

    @Test
    void verificationUrl_pointsAtTheVerifierWithTheToken() {
        assertThat(verificationStamp.verificationUrl(TOKEN),
                is("https://securedoc.example/verify.xhtml?token=" + TOKEN));
    }

    @Test
    void verificationUrl_encodesTheToken() {
        assertThat(verificationStamp.verificationUrl("a b&c"),
                is("https://securedoc.example/verify.xhtml?token=a+b%26c"));
    }

    @Test
    void verificationLine_namesHostWithoutSchemeAndTheReference() {
        assertThat(verificationStamp.verificationLine(REFERENCE),
                is("Verify at securedoc.example/verify.xhtml · Ref " + REFERENCE));
    }

    @Test
    void verificationLine_keepsPortAndPathOfAPlainHttpBase() {
        final var localStamp = new VerificationStamp(" http://localhost:8080/app// ");

        assertThat(localStamp.verificationLine(REFERENCE),
                is("Verify at localhost:8080/app/verify.xhtml · Ref " + REFERENCE));
    }

    @Test
    void stamp_putsQrCodeOfTheVerificationUrlOnThePage() throws Exception {
        final var stamped = verificationStamp.stamp(pdfWithPages(1), TOKEN, REFERENCE);

        assertThat(decodeQrCode(stamped), is(verificationStamp.verificationUrl(TOKEN)));
    }

    @Test
    void stamp_printsTheVerificationLineOnPageOne() throws Exception {
        final var stamped = verificationStamp.stamp(pdfWithPages(2), TOKEN, REFERENCE);

        assertThat(pageText(stamped, 1), containsString(verificationStamp.verificationLine(REFERENCE)));
        assertThat(pageText(stamped, 1), containsString("Original content on page 1"));
    }

    @Test
    void stamp_leavesOtherPagesAlone() throws Exception {
        final var stamped = verificationStamp.stamp(pdfWithPages(2), TOKEN, REFERENCE);

        try (final var document = Loader.loadPDF(stamped)) {
            assertThat(document.getNumberOfPages(), is(2));
        }
        assertThat(pageText(stamped, 2), not(containsString("Verify at")));
        assertThat(pageText(stamped, 2), containsString("Original content on page 2"));
    }

    @Test
    void stamp_writesAClassicCrossReferenceTable() throws Exception {
        final var stamped = verificationStamp.stamp(pdfWithPages(1), TOKEN, REFERENCE);

        assertThat(endsWithClassicCrossReferenceTable(stamped), is(true));
    }

    @Test
    void stamp_refusesBytesThatAreNotAPdf() {
        final var notPdf = "not a pdf".getBytes(StandardCharsets.UTF_8);

        assertThrows(IllegalStateException.class, () -> verificationStamp.stamp(notPdf, TOKEN, REFERENCE));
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

    private static byte[] pdfWithPages(int pageCount) throws IOException {
        try (final var document = new PDDocument()) {
            final var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int pageNumber = 1; pageNumber <= pageCount; pageNumber++) {
                final var page = new PDPage(PDRectangle.A4);
                document.addPage(page);
                try (final var content = new PDPageContentStream(document, page)) {
                    content.beginText();
                    content.setFont(font, 12);
                    content.newLineAtOffset(56, 780);
                    content.showText("Original content on page " + pageNumber);
                    content.endText();
                }
            }
            final var output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }

    private static String decodeQrCode(byte[] pdfBytes) throws Exception {
        try (final var document = Loader.loadPDF(pdfBytes)) {
            final var image = new PDFRenderer(document).renderImageWithDPI(0, RENDER_DPI);
            final var pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
            final var source = new RGBLuminanceSource(image.getWidth(), image.getHeight(), pixels);
            return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source)),
                    Map.of(DecodeHintType.TRY_HARDER, Boolean.TRUE)).getText();
        }
    }

    private static String pageText(byte[] pdfBytes, int pageNumber) throws IOException {
        try (final var document = Loader.loadPDF(pdfBytes)) {
            final var stripper = new PDFTextStripper();
            stripper.setStartPage(pageNumber);
            stripper.setEndPage(pageNumber);
            return stripper.getText(document);
        }
    }
}

package com.oppshan.securedoc.service;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.NotFoundException;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.oppshan.securedoc.common.I18n;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;

class VerificationStampTest {

    private static final String TOKEN = "3f2b6c1e-9a4d-4f7e-8b21-5c0d9e7a1f44";
    private static final String REFERENCE = "REQ-2026-0001";
    private static final String MARKER = "{{verificationQr}}";
    private static final float MARKER_FONT_SIZE = 11f;
    private static final int RENDER_DPI = 200;
    private static final float POINTS_PER_INCH = 72f;
    /**
     * Rendering and QR decoding place the code's centre to within a module
     * or so.
     */
    private static final double POSITION_TOLERANCE = 3.0;
    private static final float QR_CENTRE_OFFSET = VerificationStamp.PANEL_PADDING + VerificationStamp.QR_SIZE / 2f;

    private final VerificationStamp verificationStamp = new VerificationStamp("https://securedoc.example/", new I18n());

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
    void stampLines_fillsTheVerifierAddressWithoutSchemeAndTheReference() {
        assertThat(verificationStamp.stampLines(REFERENCE), contains(
                "Electronically issued. No dry seal required.",
                "Scan the QR or visit securedoc.example/verify.xhtml",
                "and enter Ref " + REFERENCE + " to view the record.",
                "Valid only if this copy matches the record shown.",
                "Any erasure or alteration voids this document."));
    }

    @Test
    void stampLines_keepsPortAndPathOfAPlainHttpBase() {
        final var localStamp = new VerificationStamp(" http://localhost:8080/app// ", new I18n());

        assertThat(localStamp.stampLines(REFERENCE).get(1),
                is("Scan the QR or visit localhost:8080/app/verify.xhtml"));
    }

    @Test
    void stamp_putsQrCodeOfTheVerificationUrlOnThePage() throws Exception {
        final var stamped = verificationStamp.stamp(pdfWith(1, List.of()), TOKEN, REFERENCE);

        assertThat(decodeQrCode(stamped, 0).getText(), is(verificationStamp.verificationUrl(TOKEN)));
    }

    @Test
    void stamp_printsTheFiveLinesBesideTheQrCode() throws Exception {
        final var stamped = verificationStamp.stamp(pdfWith(2, List.of()), TOKEN, REFERENCE);

        final var text = pageText(stamped, 1);
        for (final var line : verificationStamp.stampLines(REFERENCE)) {
            assertThat(text, containsString(line));
        }
        assertThat(text, containsString("Original content on page 1"));
    }

    @Test
    void stamp_withoutMarker_drawsInTheBottomRightCornerOfPageOne() throws Exception {
        final var stamped = verificationStamp.stamp(pdfWith(2, List.of()), TOKEN, REFERENCE);

        final var centre = qrCentre(decodeQrCode(stamped, 0));
        assertThat((double) centre.x(), greaterThan(PDRectangle.A4.getWidth() / 2.0));
        assertThat((double) centre.y(), is(closeTo(
                VerificationStamp.PAGE_MARGIN + QR_CENTRE_OFFSET, POSITION_TOLERANCE)));
    }

    @Test
    void stamp_withoutMarker_leavesOtherPagesAlone() throws Exception {
        final var stamped = verificationStamp.stamp(pdfWith(2, List.of()), TOKEN, REFERENCE);

        try (final var document = Loader.loadPDF(stamped)) {
            assertThat(document.getNumberOfPages(), is(2));
        }
        assertThat(pageText(stamped, 2), not(containsString("Electronically issued")));
        assertThat(pageText(stamped, 2), containsString("Original content on page 2"));
    }

    @Test
    void stamp_atMarker_drawsFromTheMarkersTopLeftCorner() throws Exception {
        final var pdf = pdfWith(1, List.of(new PlacedText(1, 100f, 400f, MARKER)));

        final var stamped = verificationStamp.stamp(pdf, TOKEN, REFERENCE);

        final var centre = qrCentre(decodeQrCode(stamped, 0));
        assertThat((double) centre.x(), is(closeTo(100f + QR_CENTRE_OFFSET, POSITION_TOLERANCE)));
        assertThat((double) centre.y(), is(closeTo(400f + MARKER_FONT_SIZE - QR_CENTRE_OFFSET, POSITION_TOLERANCE)));
    }

    @Test
    void stamp_atMarkerOnPageTwo_stampsPageTwoOnly() throws Exception {
        final var pdf = pdfWith(2, List.of(new PlacedText(2, 100f, 400f, MARKER)));

        final var stamped = verificationStamp.stamp(pdf, TOKEN, REFERENCE);

        assertThat(decodeQrCode(stamped, 1).getText(), is(verificationStamp.verificationUrl(TOKEN)));
        assertThrows(NotFoundException.class, () -> decodeQrCode(stamped, 0));
        assertThat(pageText(stamped, 1), not(containsString("Electronically issued")));
    }

    @Test
    void stamp_atMarkerRepeatedOnEveryPage_stampsOnlyTheFirst() throws Exception {
        final var pdf = pdfWith(2, List.of(
                new PlacedText(1, 100f, 120f, MARKER),
                new PlacedText(2, 100f, 120f, MARKER)));

        final var stamped = verificationStamp.stamp(pdf, TOKEN, REFERENCE);

        assertThat(decodeQrCode(stamped, 0).getText(), is(verificationStamp.verificationUrl(TOKEN)));
        assertThrows(NotFoundException.class, () -> decodeQrCode(stamped, 1));
    }

    @Test
    void stamp_findsAMarkerWithSpacesInsideTheBraces() throws Exception {
        final var pdf = pdfWith(1, List.of(new PlacedText(1, 100f, 400f, "{{ verificationQr }}")));

        final var stamped = verificationStamp.stamp(pdf, TOKEN, REFERENCE);

        assertThat((double) qrCentre(decodeQrCode(stamped, 0)).x(),
                is(closeTo(100f + QR_CENTRE_OFFSET, POSITION_TOLERANCE)));
    }

    @Test
    void stamp_findsAMarkerSplitAcrossTextOperations() throws Exception {
        final var firstPart = "{{verifi";
        final var pdf = pdfWith(1, List.of(
                new PlacedText(1, 100f, 400f, firstPart),
                new PlacedText(1, 100f + widthOf(firstPart), 400f, "cationQr}}")));

        final var stamped = verificationStamp.stamp(pdf, TOKEN, REFERENCE);

        assertThat((double) qrCentre(decodeQrCode(stamped, 0)).x(),
                is(closeTo(100f + QR_CENTRE_OFFSET, POSITION_TOLERANCE)));
    }

    @Test
    void stamp_ignoresTextThatIsNotTheMarker() throws Exception {
        final var pdf = pdfWith(1, List.of(new PlacedText(1, 100f, 400f, "{{verificationCode}}")));

        final var stamped = verificationStamp.stamp(pdf, TOKEN, REFERENCE);

        assertThat((double) qrCentre(decodeQrCode(stamped, 0)).y(), is(closeTo(
                VerificationStamp.PAGE_MARGIN + QR_CENTRE_OFFSET, POSITION_TOLERANCE)));
    }

    @Test
    void stamp_atMarkerNearTheRightEdge_keepsTheStampOnThePage() throws Exception {
        final var pageWidth = PDRectangle.A4.getWidth();
        final var pdf = pdfWith(1, List.of(new PlacedText(1, pageWidth - 120f, 400f, MARKER)));

        final var stamped = verificationStamp.stamp(pdf, TOKEN, REFERENCE);

        assertThat((double) rightmostTextEdge(stamped), is(lessThanOrEqualTo((double) pageWidth)));
        assertThat((double) qrCentre(decodeQrCode(stamped, 0)).x(), is(lessThan(pageWidth - 120.0)));
    }

    @Test
    void stamp_atMarkerNearTheBottomEdge_keepsTheStampOnThePage() throws Exception {
        final var pdf = pdfWith(1, List.of(new PlacedText(1, 100f, 20f, MARKER)));

        final var stamped = verificationStamp.stamp(pdf, TOKEN, REFERENCE);

        assertThat((double) qrCentre(decodeQrCode(stamped, 0)).y(),
                is(greaterThanOrEqualTo(QR_CENTRE_OFFSET - POSITION_TOLERANCE)));
    }

    @Test
    void stamp_writesAClassicCrossReferenceTable() throws Exception {
        final var stamped = verificationStamp.stamp(pdfWith(1, List.of()), TOKEN, REFERENCE);

        assertThat(endsWithClassicCrossReferenceTable(stamped), is(true));
    }

    @Test
    void stamp_refusesBytesThatAreNotAPdf() {
        final var notPdf = "not a pdf".getBytes(StandardCharsets.UTF_8);

        assertThrows(IllegalStateException.class, () -> verificationStamp.stamp(notPdf, TOKEN, REFERENCE));
    }

    /**
     * Text drawn at {@code (x, baseline)} on page {@code pageNumber}, in
     * Helvetica at {@link #MARKER_FONT_SIZE}.
     */
    private record PlacedText(int pageNumber, float x, float baseline, String content) {
    }

    /**
     * A point in the page's user space, y upwards.
     */
    private record Point(float x, float y) {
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

    /**
     * A4 pages, each with "Original content on page N" at the top, plus the
     * placed texts.
     */
    private static byte[] pdfWith(int pageCount, List<PlacedText> placedTexts) throws IOException {
        try (final var document = new PDDocument()) {
            final var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int pageNumber = 1; pageNumber <= pageCount; pageNumber++) {
                final var page = new PDPage(PDRectangle.A4);
                document.addPage(page);
                try (final var content = new PDPageContentStream(document, page)) {
                    showText(content, font, 12f, 56f, 780f, "Original content on page " + pageNumber);
                    for (final var placedText : placedTexts) {
                        if (placedText.pageNumber() == pageNumber) {
                            showText(content, font, MARKER_FONT_SIZE, placedText.x(), placedText.baseline(),
                                    placedText.content());
                        }
                    }
                }
            }
            final var output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }

    private static void showText(PDPageContentStream content, PDType1Font font, float fontSize, float x,
                                 float baseline, String text) throws IOException {
        content.beginText();
        content.setFont(font, fontSize);
        content.newLineAtOffset(x, baseline);
        content.showText(text);
        content.endText();
    }

    private static float widthOf(String text) throws IOException {
        final var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        return font.getStringWidth(text) / 1000f * MARKER_FONT_SIZE;
    }

    private static Result decodeQrCode(byte[] pdfBytes, int pageIndex) throws Exception {
        try (final var document = Loader.loadPDF(pdfBytes)) {
            final var image = new PDFRenderer(document).renderImageWithDPI(pageIndex, RENDER_DPI);
            final var pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
            final var source = new RGBLuminanceSource(image.getWidth(), image.getHeight(), pixels);
            return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source)),
                    Map.of(DecodeHintType.TRY_HARDER, Boolean.TRUE));
        }
    }

    /**
     * The QR code's centre on an A4 page: halfway between its bottom-left
     * and top-right finder patterns, converted from rendered pixels.
     */
    private static Point qrCentre(Result decoded) {
        final var finderPatterns = decoded.getResultPoints();
        final var bottomLeft = finderPatterns[0];
        final var topRight = finderPatterns[2];
        final var pixelX = (bottomLeft.getX() + topRight.getX()) / 2f;
        final var pixelY = (bottomLeft.getY() + topRight.getY()) / 2f;
        final var pointsPerPixel = POINTS_PER_INCH / RENDER_DPI;
        return new Point(pixelX * pointsPerPixel, PDRectangle.A4.getHeight() - pixelY * pointsPerPixel);
    }

    private static String pageText(byte[] pdfBytes, int pageNumber) throws IOException {
        try (final var document = Loader.loadPDF(pdfBytes)) {
            final var stripper = new PDFTextStripper();
            stripper.setStartPage(pageNumber);
            stripper.setEndPage(pageNumber);
            return stripper.getText(document);
        }
    }

    /**
     * The right edge of the rightmost character on page 1.
     */
    private static float rightmostTextEdge(byte[] pdfBytes) throws IOException {
        try (final var document = Loader.loadPDF(pdfBytes)) {
            final var stripper = new RightEdgeStripper();
            stripper.setStartPage(1);
            stripper.setEndPage(1);
            stripper.getText(document);
            return stripper.rightmostEdge;
        }
    }

    private static final class RightEdgeStripper extends PDFTextStripper {

        private float rightmostEdge;

        @Override
        protected void processTextPosition(TextPosition text) {
            rightmostEdge = Math.max(rightmostEdge, text.getXDirAdj() + text.getWidthDirAdj());
            super.processTextPosition(text);
        }
    }
}

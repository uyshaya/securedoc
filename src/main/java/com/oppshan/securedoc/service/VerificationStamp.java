package com.oppshan.securedoc.service;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.oppshan.securedoc.common.I18n;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdfwriter.compress.CompressParameters;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Stamps an issued document with a QR code of its verification address
 * and, to its right, the five lines of text {@code verification.stamp.line1..5}
 * from {@code messages.properties} (the first in bold): how the document
 * was issued, where and how to verify it, and what voids it. Both sit on a
 * white panel so they stay readable over the template's own content. The
 * QR modules are drawn as filled squares, so the stamp is vector and needs
 * no image.
 *
 * <p>The panel's top-left corner goes where the template placed its
 * {@code {{verificationQr}}} marker ({@link VerificationQrMarker}), on that
 * marker's page; template authors should reserve a borderless table cell of about
 * 3.4 in by 1.1 in for it. Without a marker, default is the bottom-right
 * corner of page 1.
 *
 * <p>The stamp goes on before the signature field is added, so it is
 * covered by the signature.
 */
@ApplicationScoped
public class VerificationStamp {

    static final String VERIFY_PATH = "/verify.xhtml";
    static final String TOKEN_PARAMETER = "token";

    static final List<String> STAMP_LINE_KEYS = List.of(
            "verification.stamp.line1",
            "verification.stamp.line2",
            "verification.stamp.line3",
            "verification.stamp.line4",
            "verification.stamp.line5");

    static final float QR_SIZE = 72f;
    static final float PAGE_MARGIN = 24f;
    static final float PANEL_PADDING = 4f;
    private static final float TEXT_SIZE = 7f;
    private static final float LINE_SPACING = 10f;
    private static final float QR_TEXT_GAP = 10f;
    /**
     * Helvetica's cap height, as a share of the font size; centres the
     * lines against the QR code.
     */
    private static final float CAP_HEIGHT_RATIO = 0.72f;
    private static final int QR_QUIET_ZONE_MODULES = 1;

    private final String publicBaseUrl;

    private final I18n i18n;

    @Inject
    public VerificationStamp(@ConfigProperty(name = "securedoc.public-base-url") String publicBaseUrl, I18n i18n) {
        this.publicBaseUrl = publicBaseUrl.strip().replaceAll("/+$", "");
        this.i18n = i18n;
    }

    /**
     * The address the QR code holds:
     * {@code <public-base-url>/verify.xhtml?token=<token>}.
     */
    public String verificationUrl(String verificationToken) {
        return publicBaseUrl + VERIFY_PATH + "?" + TOKEN_PARAMETER + "="
                + URLEncoder.encode(verificationToken, StandardCharsets.UTF_8);
    }

    /**
     * The printed lines, for readers without a QR scanner. Each message
     * gets the verifier's address without its scheme as {@code {0}} and the
     * reference number as {@code {1}}.
     */
    public List<String> stampLines(String referenceNumber) {
        final var verifyAddress = publicBaseUrl.replaceFirst("^https?://", "") + VERIFY_PATH;
        return STAMP_LINE_KEYS.stream()
                .map(key -> i18n.get(key, verifyAddress, referenceNumber))
                .toList();
    }

    /**
     * @return the PDF with the stamp drawn at the marker, or on page 1
     * @throws IllegalStateException when the bytes aren't a readable PDF
     */
    public byte[] stamp(byte[] pdfBytes, String verificationToken, String referenceNumber) {
        try (final var document = Loader.loadPDF(pdfBytes)) {
            final var fonts = new Fonts();
            final var lines = stampLines(referenceNumber);
            final var panel = placePanel(document, panelWidth(lines, fonts), QR_SIZE + 2 * PANEL_PADDING);
            final var qrCode = encodeQrCode(verificationUrl(verificationToken));
            drawStamp(document, panel, qrCode, lines, fonts);
            final var output = new ByteArrayOutputStream();
            // A classic cross-reference table, so the signature's incremental
            // update (PdfSignatureField) writes one too, which strict PDF
            // readers accept without repair.
            document.save(output, CompressParameters.NO_COMPRESSION);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not stamp the document " + referenceNumber, exception);
        }
    }

    private record Fonts(PDType1Font regular, PDType1Font bold) {

        Fonts() {
            this(new PDType1Font(Standard14Fonts.FontName.HELVETICA),
                    new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD));
        }

        /**
         * The first line is the heading, in bold.
         */
        PDType1Font forLine(int lineIndex) {
            if (lineIndex == 0) {
                return bold;
            }
            return regular;
        }
    }

    /**
     * Where the stamp goes, in the page's user space.
     */
    private record Panel(PDPage page, float left, float top, float width, float height) {
    }

    private static float panelWidth(List<String> lines, Fonts fonts) throws IOException {
        float widestLine = 0f;
        for (int lineIndex = 0; lineIndex < lines.size(); lineIndex++) {
            widestLine = Math.max(widestLine, textWidth(fonts.forLine(lineIndex), lines.get(lineIndex)));
        }
        return PANEL_PADDING + QR_SIZE + QR_TEXT_GAP + widestLine + PANEL_PADDING;
    }

    private static float textWidth(PDType1Font font, String text) throws IOException {
        return font.getStringWidth(text) / 1000f * TEXT_SIZE;
    }

    private static Panel placePanel(PDDocument document, float width, float height) throws IOException {
        final var marker = VerificationQrMarker.find(document);
        if (marker.isEmpty()) {
            final var firstPage = document.getPage(0);
            final var pageBox = firstPage.getCropBox();
            return withinPage(firstPage, pageBox.getUpperRightX() - PAGE_MARGIN - width,
                    pageBox.getLowerLeftY() + PAGE_MARGIN + height, width, height);
        }
        final var position = marker.get();
        return withinPage(document.getPage(position.pageIndex()), position.left(), position.top(), width, height);
    }

    /**
     * Moves the panel back onto the page where it would stick out past an
     * edge, e.g. a marker close to the right margin.
     */
    private static Panel withinPage(PDPage page, float left, float top, float width, float height) {
        final var pageBox = page.getCropBox();
        final var keptLeft = Math.max(pageBox.getLowerLeftX(), Math.min(left, pageBox.getUpperRightX() - width));
        final var keptTop = Math.min(pageBox.getUpperRightY(), Math.max(top, pageBox.getLowerLeftY() + height));
        return new Panel(page, keptLeft, keptTop, width, height);
    }

    private static BitMatrix encodeQrCode(String content) {
        try {
            return new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, Map.of(
                    EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M,
                    EncodeHintType.MARGIN, QR_QUIET_ZONE_MODULES,
                    EncodeHintType.CHARACTER_SET, StandardCharsets.UTF_8.name()));
        } catch (WriterException exception) {
            throw new IllegalStateException("Could not encode the verification QR code", exception);
        }
    }

    /**
     * The white panel, the QR code at its left, and the lines to the QR
     * code's right, centred against it.
     */
    private static void drawStamp(PDDocument document, Panel panel, BitMatrix qrCode, List<String> lines,
                                  Fonts fonts) throws IOException {
        final var qrLeft = panel.left() + PANEL_PADDING;
        final var qrTop = panel.top() - PANEL_PADDING;

        try (final var content = new PDPageContentStream(document, panel.page(),
                PDPageContentStream.AppendMode.APPEND, true, true)) {
            content.setNonStrokingColor(Color.WHITE);
            content.addRect(panel.left(), panel.top() - panel.height(), panel.width(), panel.height());
            content.fill();

            content.setNonStrokingColor(Color.BLACK);
            drawQrModules(content, qrCode, qrLeft, qrTop - QR_SIZE);
            drawLines(content, lines, fonts, qrLeft + QR_SIZE + QR_TEXT_GAP, qrTop);
        }
    }

    private static void drawLines(PDPageContentStream content, List<String> lines, Fonts fonts, float left,
                                  float qrTop) throws IOException {
        final var capHeight = TEXT_SIZE * CAP_HEIGHT_RATIO;
        final var blockHeight = (lines.size() - 1) * LINE_SPACING + capHeight;
        final var firstBaseline = qrTop - (QR_SIZE - blockHeight) / 2f - capHeight;
        for (int lineIndex = 0; lineIndex < lines.size(); lineIndex++) {
            content.beginText();
            content.setFont(fonts.forLine(lineIndex), TEXT_SIZE);
            content.newLineAtOffset(left, firstBaseline - lineIndex * LINE_SPACING);
            content.showText(lines.get(lineIndex));
            content.endText();
        }
    }

    /**
     * One rectangle per horizontal run of dark modules, so adjacent modules
     * don't show hairline gaps when rendered.
     */
    private static void drawQrModules(PDPageContentStream content, BitMatrix qrCode, float left, float bottom)
            throws IOException {
        final var moduleSize = QR_SIZE / qrCode.getWidth();
        for (int row = 0; row < qrCode.getHeight(); row++) {
            final var moduleBottom = bottom + (qrCode.getHeight() - 1 - row) * moduleSize;
            int column = 0;
            while (column < qrCode.getWidth()) {
                if (!qrCode.get(column, row)) {
                    column++;
                    continue;
                }
                final var runStart = column;
                while (column < qrCode.getWidth() && qrCode.get(column, row)) {
                    column++;
                }
                content.addRect(left + runStart * moduleSize, moduleBottom,
                        (column - runStart) * moduleSize, moduleSize);
            }
        }
        content.fill();
    }
}

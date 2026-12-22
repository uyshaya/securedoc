package com.oppshan.securedoc.service;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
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
import java.util.Map;

/**
 * Stamps an issued document's first page, bottom right, with a QR code of
 * its verification address and the line "Verify at
 * {@code <host>}/verify.xhtml · Ref {@code <reference>}", on a white panel
 * so both stay readable over the template's own content. The QR modules are
 * drawn as filled squares, so the stamp is vector and needs no image.
 *
 * <p>The stamp goes on before the signature field is added, so it is
 * covered by the signature.
 */
@ApplicationScoped
public class VerificationStamp {

    static final String VERIFY_PATH = "/verify.xhtml";
    static final String TOKEN_PARAMETER = "token";

    static final float QR_SIZE = 72f;
    static final float PAGE_MARGIN = 24f;
    private static final float TEXT_SIZE = 7f;
    private static final float TEXT_GAP = 4f;
    private static final float PANEL_PADDING = 4f;
    private static final int QR_QUIET_ZONE_MODULES = 1;

    private final String publicBaseUrl;

    @Inject
    public VerificationStamp(@ConfigProperty(name = "securedoc.public-base-url") String publicBaseUrl) {
        this.publicBaseUrl = publicBaseUrl.strip().replaceAll("/+$", "");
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
     * The printed line, for readers without a QR scanner.
     */
    public String verificationLine(String referenceNumber) {
        final var host = publicBaseUrl.replaceFirst("^https?://", "");
        return "Verify at " + host + VERIFY_PATH + " · Ref " + referenceNumber;
    }

    /**
     * @return the PDF with page 1 stamped
     * @throws IllegalStateException when the bytes aren't a readable PDF
     */
    public byte[] stamp(byte[] pdfBytes, String verificationToken, String referenceNumber) {
        try (final var document = Loader.loadPDF(pdfBytes)) {
            final var firstPage = document.getPage(0);
            final var qrCode = encodeQrCode(verificationUrl(verificationToken));
            drawStamp(document, firstPage, qrCode, verificationLine(referenceNumber));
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
     * QR code above the line of text, both right-aligned to the page
     * margin, on one white panel.
     */
    private static void drawStamp(PDDocument document, PDPage page, BitMatrix qrCode, String line)
            throws IOException {
        final var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        final var textWidth = font.getStringWidth(line) / 1000f * TEXT_SIZE;
        final var pageBox = page.getCropBox();
        final var right = pageBox.getUpperRightX() - PAGE_MARGIN;
        final var textBaseline = pageBox.getLowerLeftY() + PAGE_MARGIN;
        final var qrBottom = textBaseline + TEXT_SIZE + TEXT_GAP;
        final var qrLeft = right - QR_SIZE;
        final var panelLeft = Math.min(qrLeft, right - textWidth) - PANEL_PADDING;

        try (final var content = new PDPageContentStream(document, page,
                PDPageContentStream.AppendMode.APPEND, true, true)) {
            content.setNonStrokingColor(Color.WHITE);
            content.addRect(panelLeft, textBaseline - PANEL_PADDING,
                    right + PANEL_PADDING - panelLeft, qrBottom + QR_SIZE + PANEL_PADDING - textBaseline + PANEL_PADDING);
            content.fill();

            content.setNonStrokingColor(Color.BLACK);
            drawQrModules(content, qrCode, qrLeft, qrBottom);

            content.beginText();
            content.setFont(font, TEXT_SIZE);
            content.newLineAtOffset(right - textWidth, textBaseline);
            content.showText(line);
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

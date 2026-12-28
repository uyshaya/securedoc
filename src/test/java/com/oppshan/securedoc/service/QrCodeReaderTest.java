package com.oppshan.securedoc.service;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.qrcode.QRCodeWriter;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

class QrCodeReaderTest {

    private static final String LINK = "http://localhost:8081/verify.xhtml?token=3f1c9a52-6b7e-4d18-9a0f-2c5e8d7b1a46";

    private final QrCodeReader qrCodeReader = new QrCodeReader();

    @Test
    void read_findsTheLinkInAPng() throws Exception {
        assertThat(qrCodeReader.read(encode(qrImage(LINK, 300, 0), "png")), is(List.of(LINK)));
    }

    @Test
    void read_findsTheLinkInAJpeg() throws Exception {
        assertThat(qrCodeReader.read(encode(qrImage(LINK, 300, 0), "jpg")), is(List.of(LINK)));
    }

    @Test
    void read_findsTheLinkInAPhotoLargerThanTheDecodeLimit() throws Exception {
        final var largeSide = QrCodeReader.MAX_DECODED_SIDE * 2 + 100;
        final var photo = qrImage(LINK, largeSide, largeSide / 4);

        assertThat(qrCodeReader.read(encode(photo, "png")), is(List.of(LINK)));
    }

    @Test
    void read_findsEveryCodeInTheImage() throws Exception {
        final var otherCode = "https://example.com/menu";
        final var image = new BufferedImage(900, 400, BufferedImage.TYPE_INT_RGB);
        final var graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, 900, 400);
        graphics.drawImage(qrImage(LINK, 400, 0), 0, 0, null);
        graphics.drawImage(qrImage(otherCode, 400, 0), 500, 0, null);
        graphics.dispose();

        assertThat(qrCodeReader.read(encode(image, "png")), containsInAnyOrder(LINK, otherCode));
    }

    @Test
    void read_isEmptyForAnImageWithoutQrCode() throws Exception {
        final var blank = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
        final var graphics = blank.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, 200, 200);
        graphics.dispose();

        assertThat(qrCodeReader.read(encode(blank, "png")), is(empty()));
    }

    @Test
    void read_refusesBytesThatAreNotAnImage() {
        final var notAnImage = "%PDF-1.7 not an image".getBytes(StandardCharsets.US_ASCII);

        assertUnreadable(notAnImage);
    }

    @Test
    void read_refusesATruncatedImage() throws Exception {
        final var png = encode(qrImage(LINK, 300, 0), "png");
        final var truncated = Arrays.copyOf(png, png.length / 3);

        assertUnreadable(truncated);
    }

    @Test
    void read_refusesAnImageClaimingMoreThanThePixelLimit() throws Exception {
        // A tiny PNG whose header claims 9000 x 9000 pixels: refused before decoding.
        final var png = encode(new BufferedImage(9000, 9000, BufferedImage.TYPE_BYTE_BINARY), "png");

        assertUnreadable(png);
    }

    private void assertUnreadable(byte[] bytes) {
        final var refusal = assertThrows(BusinessException.class, () -> qrCodeReader.read(bytes));

        assertThat(refusal.getMessageCode(), is(MessageCode.VERIFICATION_QR_UNREADABLE));
    }

    /**
     * A white image {@code side} pixels square with the QR code drawn
     * {@code margin} pixels from its top-left corner.
     */
    private static BufferedImage qrImage(String text, int side, int margin) throws WriterException {
        final var codeSide = Math.min(side - margin, 600);
        final var matrix = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, codeSide, codeSide);
        final var image = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
        final var graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, side, side);
        graphics.dispose();
        for (int row = 0; row < matrix.getHeight(); row++) {
            for (int column = 0; column < matrix.getWidth(); column++) {
                if (matrix.get(column, row)) {
                    image.setRGB(margin + column, margin + row, Color.BLACK.getRGB());
                }
            }
        }
        return image;
    }

    private static byte[] encode(BufferedImage image, String format) throws IOException {
        final var output = new ByteArrayOutputStream();
        ImageIO.write(image, format, output);
        return output.toByteArray();
    }
}

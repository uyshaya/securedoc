package com.oppshan.securedoc.service;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.NotFoundException;
import com.google.zxing.Result;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.multi.qrcode.QRCodeMultiReader;
import com.oppshan.securedoc.exception.BusinessException;
import jakarta.enterprise.context.ApplicationScoped;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Reads the text of the QR codes in a photo or screenshot, for the verifier
 * portal's Quick Check. Runs on the server with ZXing, so the page needs no
 * camera script.
 *
 * <p>ZXing's multi-code detector does the work: on rendered stamp pages it
 * found every code where the single-code reader missed about one in 200,
 * and a photo may hold other codes besides the document's.
 *
 * <p>The image's size is read from its header before any pixel is decoded:
 * an image over {@link #MAX_PIXELS} is refused, and a large one is decoded
 * subsampled to at most {@link #MAX_DECODED_SIDE} pixels a side, so a small
 * file that claims a huge image can't exhaust memory.
 */
@ApplicationScoped
public class QrCodeReader {

    /**
     * About 64 megapixels: above any phone camera's default photo size.
     */
    static final long MAX_PIXELS = 64L * 1024 * 1024;

    /**
     * A page rendered or scanned at 200 dpi, or a screenshot, decodes at
     * full size; a 12-megapixel phone photo is halved, which still leaves a
     * code that fills part of the frame several pixels per module. Below
     * about 3 pixels per module ZXing starts to miss codes. At most about
     * 9.4 million pixels are held, roughly 75 MB while decoding.
     */
    static final int MAX_DECODED_SIDE = 3072;

    private static final Map<DecodeHintType, Object> HINTS = Map.of(DecodeHintType.TRY_HARDER, Boolean.TRUE);

    /**
     * @return the text of every readable QR code in the image, in the order
     * ZXing found them; empty when there is none
     * @throws BusinessException {@code verification.qr.unreadable} when the
     *                           bytes aren't a JPEG or PNG image, or the
     *                           image is too large
     */
    public List<String> read(byte[] imageBytes) {
        final var image = decode(imageBytes);
        final var pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
        final var source = new RGBLuminanceSource(image.getWidth(), image.getHeight(), pixels);
        try {
            return Arrays.stream(new QRCodeMultiReader().decodeMultiple(new BinaryBitmap(new HybridBinarizer(source)),
                            HINTS))
                    .map(Result::getText)
                    .toList();
        } catch (NotFoundException noCode) {
            return List.of();
        }
    }

    private static BufferedImage decode(byte[] imageBytes) {
        // In memory only: ImageIO's default stream may cache the image in a temporary file.
        try (final var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(imageBytes))) {
            final var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw BusinessException.qrImageUnreadable();
            }
            final var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                return decodeWithinLimits(reader);
            } finally {
                reader.dispose();
            }
        } catch (BusinessException refusal) {
            throw refusal;
        } catch (IOException | RuntimeException corrupt) {
            // ImageIO reports a corrupt image with IOException or with unchecked exceptions alike.
            throw BusinessException.qrImageUnreadable();
        }
    }

    private static BufferedImage decodeWithinLimits(ImageReader reader) throws IOException {
        final long width = reader.getWidth(0);
        final long height = reader.getHeight(0);
        if (width <= 0 || height <= 0 || width * height > MAX_PIXELS) {
            throw BusinessException.qrImageUnreadable();
        }
        final var parameters = reader.getDefaultReadParam();
        final var subsampling = (int) Math.ceilDiv(Math.max(width, height), MAX_DECODED_SIDE);
        if (subsampling > 1) {
            parameters.setSourceSubsampling(subsampling, subsampling, 0, 0);
        }
        return reader.read(0, parameters);
    }
}

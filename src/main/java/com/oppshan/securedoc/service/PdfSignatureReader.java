package com.oppshan.securedoc.service;

import jakarta.enterprise.context.ApplicationScoped;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;

import java.io.IOException;
import java.util.Optional;

/**
 * Reads the signature {@link PdfSignatureField} embedded in an issued PDF:
 * the CMS signature and the SHA-256 digest of the bytes it covers.
 */
@ApplicationScoped
public class PdfSignatureReader {

    /**
     * @return empty when the bytes aren't a readable PDF, hold no signature
     * or more than one, or the signature's byte range leaves part
     * of the file uncovered (other than the signature itself)
     */
    public Optional<EmbeddedSignature> read(byte[] pdfBytes) {
        try (final var document = Loader.loadPDF(pdfBytes)) {
            final var signatures = document.getSignatureDictionaries();
            if (signatures.size() != 1) {
                return Optional.empty();
            }
            final var signature = signatures.getFirst();
            if (!coversWholeFile(signature, pdfBytes.length)) {
                return Optional.empty();
            }
            return Optional.of(new EmbeddedSignature(DocumentHash.sha256(signature.getSignedContent(pdfBytes)),
                    signature.getContents(pdfBytes)));
        } catch (IOException unreadable) {
            return Optional.empty();
        }
    }

    /**
     * Two ranges, from the first byte to the signature and from after the
     * signature to the last byte, so nothing can be added outside them.
     */
    private static boolean coversWholeFile(PDSignature signature, int fileLength) {
        final var byteRange = signature.getByteRange();
        return byteRange.length == 4
                && byteRange[0] == 0
                && byteRange[1] > 0
                && byteRange[2] > byteRange[1]
                && byteRange[3] >= 0
                && (long) byteRange[2] + byteRange[3] == fileLength;
    }

    /**
     * A PDF's embedded signature.
     *
     * @param signedContentDigest SHA-256 of the bytes its byte range covers
     * @param cmsSignature        the CMS signature as stored in the field,
     *                            with its zero padding
     */
    public record EmbeddedSignature(byte[] signedContentDigest, byte[] cmsSignature) {
    }
}

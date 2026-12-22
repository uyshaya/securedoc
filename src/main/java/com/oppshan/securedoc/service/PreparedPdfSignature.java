package com.oppshan.securedoc.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.ExternalSigningSupport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * A PDF with an empty signature field, waiting for its signature. Made by
 * {@link PdfSignatureField#prepare}; holds the open document until
 * {@link #close}.
 */
public class PreparedPdfSignature implements AutoCloseable {

    private final PDDocument document;
    private final ExternalSigningSupport externalSigning;
    private final ByteArrayOutputStream output;
    private final byte[] signedContentDigest;

    PreparedPdfSignature(PDDocument document,
                         ExternalSigningSupport externalSigning,
                         ByteArrayOutputStream output,
                         byte[] signedContentDigest) {
        this.document = document;
        this.externalSigning = externalSigning;
        this.output = output;
        this.signedContentDigest = signedContentDigest.clone();
    }

    /**
     * The SHA-256 digest of the bytes the signature field covers: the
     * whole PDF except the signature itself. This is what gets signed.
     */
    public byte[] signedContentDigest() {
        return signedContentDigest.clone();
    }

    /**
     * Writes the signature into the field. Call once.
     *
     * @param cmsSignature the DER-encoded CMS signature over
     *                     {@link #signedContentDigest()}
     * @return the signed PDF
     * @throws IllegalStateException when the signature doesn't fit the
     *                               space reserved for it
     */
    public byte[] complete(byte[] cmsSignature) {
        try {
            externalSigning.setSignature(cmsSignature);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not write the signature into the document", exception);
        }
    }

    @Override
    public void close() {
        try {
            document.close();
        } catch (IOException exception) {
            throw new UncheckedIOException("Could not close the document", exception);
        }
    }
}

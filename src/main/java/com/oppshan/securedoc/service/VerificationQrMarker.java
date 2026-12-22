package com.oppshan.securedoc.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Finds where a rendered template placed its {@code {{verificationQr}}}
 * marker, so {@link VerificationStamp} can draw the stamp there. The marker
 * is printed in white ({@link DocxMarkerSubstitutor}), but it is still text
 * in the PDF. The first occurrence, in page order, wins: a marker in a Word
 * footer repeats on every page, and the stamp goes on the first.
 */
final class VerificationQrMarker {

    private static final Pattern MARKER = Pattern.compile(
            "\\{\\s*\\{\\s*" + Pattern.quote(TemplatePlaceholder.VERIFICATION_QR.token()) + "\\s*\\}\\s*\\}");

    /**
     * The marker's top-left corner in the page's user space: {@code left} at
     * its first character, {@code top} one font size above its baseline.
     *
     * @param pageIndex zero-based
     */
    record Position(int pageIndex, float left, float top) {
    }

    private VerificationQrMarker() {
    }

    static Optional<Position> find(PDDocument document) throws IOException {
        final var finder = new MarkerFinder();
        finder.getText(document);
        return Optional.ofNullable(finder.position);
    }

    /**
     * Reads each page's characters in content order instead of writing
     * them out, and keeps the first marker it meets.
     */
    private static final class MarkerFinder extends PDFTextStripper {

        private Position position;

        @Override
        protected void writePage() {
            if (position != null) {
                return;
            }
            for (final var article : getCharactersByArticle()) {
                final var firstCharacter = markerStart(article);
                if (firstCharacter != null) {
                    position = toUserSpace(getCurrentPageNo() - 1, firstCharacter);
                    return;
                }
            }
        }

        /**
         * The text position of the marker's opening brace in this run of
         * characters, or {@code null} without a marker. Each position may
         * carry several characters, so every character maps back to its
         * position.
         */
        private static TextPosition markerStart(List<TextPosition> characters) {
            final var text = new StringBuilder();
            final List<TextPosition> positionOfCharacter = new ArrayList<>();
            for (final var character : characters) {
                final var unicode = character.getUnicode();
                text.append(unicode);
                for (int index = 0; index < unicode.length(); index++) {
                    positionOfCharacter.add(character);
                }
            }
            final var matcher = MARKER.matcher(text);
            if (!matcher.find()) {
                return null;
            }
            return positionOfCharacter.get(matcher.start());
        }

        /**
         * Text positions measure from the crop box's top-left corner, y
         * downwards; the stamp draws in user space, y upwards.
         */
        private Position toUserSpace(int pageIndex, TextPosition firstCharacter) {
            final var cropBox = getCurrentPage().getCropBox();
            final var left = cropBox.getLowerLeftX() + firstCharacter.getXDirAdj();
            final var baseline = cropBox.getUpperRightY() - firstCharacter.getYDirAdj();
            return new Position(pageIndex, left, baseline + firstCharacter.getFontSizeInPt());
        }
    }
}

package com.oppshan.securedoc.service;

import jakarta.enterprise.context.ApplicationScoped;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Replaces {@code {{token}}} markers in a Word {@code .docx} template. A docx
 * is a ZIP of XML parts; the visible text lives in {@code word/document.xml}
 * and the header/footer parts. This walks the {@code <w:t>} text nodes of each
 * paragraph, so a token Word split across several runs (which it routinely
 * does) is still matched, and rewrites the value into the first run while
 * clearing the rest.
 *
 * <p>Filled values are written into their own bold run so issued data stands
 * out from the boilerplate. Templates typically draw a fill-in line with typed
 * underscores ({@code ___{{residentName}}___}); underscores directly touching a
 * filled marker are removed along with it, so the issued document has no blank
 * lines left around the value. A marker with no value keeps its underscores.
 *
 * <p>{@link TemplatePlaceholder#VERIFICATION_QR} marks a position, not a
 * value: it is rewritten as {@code {{verificationQr}}} in its own white run,
 * so {@link VerificationStamp} can find it in the rendered PDF while it
 * never shows on paper, even where a footer repeats it on later pages. Its
 * underscores, if any, stay.
 *
 * <p>Because the substitution happens in the flow-based Word document -- before
 * {@link LibreOfficeConverter} renders it to PDF -- the surrounding text
 * reflows around the value automatically.
 *
 * <p>Dependency-free: JDK ZIP + DOM only, so it adds nothing to the build and
 * stays native-image friendly.
 */
@ApplicationScoped
public class DocxMarkerSubstitutor {

    // Same permissive token syntax as the PDF renderer: optional whitespace
    // around the braces and token, underscores allowed in the name.
    private static final Pattern TOKEN_PATTERN =
            Pattern.compile("\\{\\s*\\{\\s*([a-zA-Z][a-zA-Z0-9_]*)\\s*\\}\\s*\\}");

    // The XML parts that carry visible, fillable text. Other parts (styles,
    // fonts, media, relationships) are copied through untouched.
    private static final String DOCUMENT_PART = "word/document.xml";

    private static final String HEADER_PART_PREFIX = "word/header";

    private static final String FOOTER_PART_PREFIX = "word/footer";

    private static final String POSITION_TOKEN = TemplatePlaceholder.VERIFICATION_QR.token();

    private static final String WHITE = "FFFFFF";

    /**
     * The {@code <w:rPr>} children a position marker's run keeps: its font
     * and size, which take up the same room as the author typed. Everything
     * else goes, since a character style, a Word 2010 text fill
     * ({@code w14:textFill}, which overrides {@code w:color}), a shadow or a
     * highlight would make the white text show.
     */
    private static final Set<String> POSITION_MARKER_PROPERTIES = Set.of("w:rFonts", "w:sz", "w:szCs");

    /**
     * Of {@link #POSITION_MARKER_PROPERTIES}, the ones the OOXML schema puts
     * before {@code <w:color>}.
     */
    private static final Set<String> PROPERTIES_BEFORE_COLOR = Set.of("w:rFonts");

    /**
     * The {@code <w:rPr>} children the OOXML schema puts before
     * {@code <w:b>}.
     */
    private static final Set<String> PROPERTIES_BEFORE_BOLD = Set.of("w:rStyle", "w:rFonts");

    /**
     * How a replacement run looks: a filled value in bold, a position
     * marker in white.
     */
    private enum RunStyle {
        BOLD,
        WHITE
    }

    /**
     * Returns the distinct token names present across the document, header, and
     * footer parts, in first-seen order. Used by upload validation to reject a
     * DOCX template with no usable markers.
     *
     * @throws IllegalArgumentException if the bytes are not a readable docx
     */
    public List<String> detectTokenNames(byte[] docxBytes) {
        final Set<String> tokenNames = new LinkedHashSet<>();
        forEachTextPart(docxBytes, (partName, xml) -> {
            final var matcher = TOKEN_PATTERN.matcher(textOf(parseXml(xml)));
            while (matcher.find()) {
                tokenNames.add(matcher.group(1));
            }
            return xml;
        });
        return List.copyOf(tokenNames);
    }

    /**
     * Fills every valued {@code {{token}}} in the docx, whitens the
     * position markers, and returns the new docx bytes. Unresolved tokens
     * are left untouched so authoring mistakes stay visible.
     *
     * @throws IllegalArgumentException if the bytes are not a readable docx
     */
    public byte[] substitute(byte[] docxBytes, Map<String, String> values) {
        return forEachTextPart(docxBytes, (partName, xml) -> substituteXml(xml, values));
    }

    /**
     * Replaces valued markers in one XML part's text and returns the serialized
     * XML. Package-private so it can be unit-tested without building a full
     * docx.
     */
    String substituteXml(String xml, Map<String, String> values) {
        final var document = parseXml(xml);
        boolean changed = false;
        final var paragraphs = document.getElementsByTagName("w:p");
        for (int paragraphIndex = 0; paragraphIndex < paragraphs.getLength(); paragraphIndex++) {
            changed |= substituteParagraph((Element) paragraphs.item(paragraphIndex), values);
        }
        if (!changed) {
            return xml;
        }
        return serialize(document);
    }

    /**
     * Substitutes tokens within a single paragraph by stitching its
     * {@code <w:t>} runs into one string, matching, and writing each valued
     * match back into the runs it spans.
     */
    private boolean substituteParagraph(Element paragraph, Map<String, String> values) {
        final List<Node> textNodes = new ArrayList<>();
        final var stitched = new StringBuilder();
        final List<int[]> runRanges = new ArrayList<>();
        final var textElements = paragraph.getElementsByTagName("w:t");
        for (int index = 0; index < textElements.getLength(); index++) {
            final var textElement = textElements.item(index);
            final var runText = textElement.getTextContent();
            textNodes.add(textElement);
            runRanges.add(new int[]{stitched.length(), stitched.length() + runText.length()});
            stitched.append(runText);
        }

        // Collect matches first, then apply them right-to-left so earlier
        // offsets stay valid as run text is rewritten.
        final var matches = findMatches(stitched, values);
        if (matches.isEmpty()) {
            return false;
        }

        for (int index = matches.size() - 1; index >= 0; index--) {
            final var match = matches.get(index);
            if (match.style() == RunStyle.WHITE) {
                applyReplacement(textNodes, runRanges, match.start(), match.end(), match.value(), match.style());
                continue;
            }
            final int lowerBound = index > 0 ? matches.get(index - 1).end() : 0;
            final int upperBound = index < matches.size() - 1 ? matches.get(index + 1).start() : stitched.length();
            final int start = blankLineStart(stitched, match.start(), lowerBound);
            final int end = blankLineEnd(stitched, match.end(), upperBound);
            applyReplacement(textNodes, runRanges, start, end, match.value(), match.style());
        }
        return true;
    }

    /**
     * The paragraph's valued markers, to be written in bold, and its
     * position markers, to be rewritten in white, in document order.
     */
    private static List<Match> findMatches(CharSequence stitched, Map<String, String> values) {
        final List<Match> matches = new ArrayList<>();
        final var matcher = TOKEN_PATTERN.matcher(stitched);
        while (matcher.find()) {
            final var tokenName = matcher.group(1);
            if (POSITION_TOKEN.equals(tokenName)) {
                matches.add(new Match(matcher.start(), matcher.end(),
                        TemplatePlaceholder.VERIFICATION_QR.marker(), RunStyle.WHITE));
                continue;
            }
            final var value = values.get(tokenName);
            if (value != null) {
                matches.add(new Match(matcher.start(), matcher.end(), value, RunStyle.BOLD));
            }
        }
        return matches;
    }

    private record Match(int start, int end, String value, RunStyle style) {
    }

    /**
     * Walks left from {@code start} over the underscores of a typed fill-in
     * line, stopping at {@code lowerBound} so a neighbouring marker's text is
     * never consumed.
     */
    private static int blankLineStart(CharSequence text, int start, int lowerBound) {
        int index = start;
        while (index > lowerBound && text.charAt(index - 1) == '_') {
            index--;
        }
        return index;
    }

    /**
     * Walks right from {@code end} over the underscores of a typed fill-in
     * line, stopping at {@code upperBound}.
     */
    private static int blankLineEnd(CharSequence text, int end, int upperBound) {
        int index = end;
        while (index < upperBound && text.charAt(index) == '_') {
            index++;
        }
        return index;
    }

    /**
     * Replaces the stitched range {@code [start, end)} with {@code value}: the
     * first spanned run keeps its text before the range, the value goes into a
     * new run of the given style right after it, the interior runs are
     * cleared, and the last spanned run keeps its text after the range.
     */
    private void applyReplacement(List<Node> textNodes, List<int[]> runRanges, int start, int end, String value,
                                  RunStyle style) {
        for (int runIndex = 0; runIndex < textNodes.size(); runIndex++) {
            final int runStart = runRanges.get(runIndex)[0];
            final int runEnd = runRanges.get(runIndex)[1];
            if (runEnd <= start || runStart >= end) {
                continue;
            }
            final var textElement = (Element) textNodes.get(runIndex);
            final var runText = textElement.getTextContent();
            final int localStart = Math.min(runText.length(), Math.max(0, start - runStart));
            final int localEnd = Math.min(runText.length(), end - runStart);
            final var prefix = runText.substring(0, localStart);
            final var suffix = runText.substring(localEnd);
            if (start >= runStart) {
                // The value is written once, after the first run the range touches.
                final var trailing = end <= runEnd ? suffix : "";
                setRunText(textElement, prefix);
                insertValueRun(textElement, value, trailing, style);
            } else {
                setRunText(textElement, suffix);
            }
        }
    }

    /**
     * Inserts a copy of {@code textElement}'s run carrying {@code value} in
     * the given style right after that run, followed by a plain copy carrying
     * {@code trailing} when the marker ended inside the same run. Each copy
     * inherits the run's formatting (font, size, underline) so the value
     * matches the template.
     */
    private static void insertValueRun(Element textElement, String value, String trailing, RunStyle style) {
        final var parent = textElement.getParentNode();
        if (!(parent instanceof Element run) || !"w:r".equals(run.getNodeName())) {
            setRunText(textElement, textElement.getTextContent() + value + trailing);
            return;
        }
        final var container = run.getParentNode();
        final var nextSibling = run.getNextSibling();
        final var valueRun = copyRunWithText(run, value);
        if (style == RunStyle.WHITE) {
            makeWhite(valueRun);
        } else {
            makeBold(valueRun);
        }
        container.insertBefore(valueRun, nextSibling);
        if (!trailing.isEmpty()) {
            container.insertBefore(copyRunWithText(run, trailing), nextSibling);
        }
    }

    /**
     * Builds a new {@code <w:r>} holding the source run's {@code <w:rPr>} and a
     * single {@code <w:t>} with {@code text}.
     */
    private static Element copyRunWithText(Element sourceRun, String text) {
        final var document = sourceRun.getOwnerDocument();
        final var copy = document.createElement("w:r");
        final var properties = childElement(sourceRun, "w:rPr");
        if (properties != null) {
            copy.appendChild(properties.cloneNode(true));
        }
        final var textElement = document.createElement("w:t");
        setRunText(textElement, text);
        copy.appendChild(textElement);
        return copy;
    }

    /**
     * Turns on bold (and its complex-script twin) in the run's properties,
     * placed after {@code w:rStyle}/{@code w:rFonts} as the OOXML schema orders
     * them.
     */
    private static void makeBold(Element run) {
        final var document = run.getOwnerDocument();
        final var properties = runProperties(run);
        removeChildren(properties, List.of("w:b", "w:bCs"));
        final var insertionPoint = firstChildNotIn(properties, PROPERTIES_BEFORE_BOLD);
        properties.insertBefore(document.createElement("w:b"), insertionPoint);
        properties.insertBefore(document.createElement("w:bCs"), insertionPoint);
    }

    /**
     * Strips the run down to its font and size and colours its text white,
     * so it doesn't show on a white page.
     */
    private static void makeWhite(Element run) {
        final var properties = runProperties(run);
        keepOnlyChildren(properties, POSITION_MARKER_PROPERTIES);
        final var color = run.getOwnerDocument().createElement("w:color");
        color.setAttribute("w:val", WHITE);
        properties.insertBefore(color, firstChildNotIn(properties, PROPERTIES_BEFORE_COLOR));
    }

    /**
     * The run's {@code <w:rPr>}, created as its first child if missing.
     */
    private static Element runProperties(Element run) {
        final var existing = childElement(run, "w:rPr");
        if (existing != null) {
            return existing;
        }
        final var properties = run.getOwnerDocument().createElement("w:rPr");
        run.insertBefore(properties, run.getFirstChild());
        return properties;
    }

    private static void keepOnlyChildren(Element parent, Set<String> keptNames) {
        Node child = parent.getFirstChild();
        while (child != null) {
            final var next = child.getNextSibling();
            if (!keptNames.contains(child.getNodeName())) {
                parent.removeChild(child);
            }
            child = next;
        }
    }

    private static void removeChildren(Element parent, List<String> names) {
        for (final var name : names) {
            final var existing = childElement(parent, name);
            if (existing != null) {
                parent.removeChild(existing);
            }
        }
    }

    /**
     * The first child whose name isn't in {@code precedingNames}, where a
     * new property goes to keep the schema's order; {@code null} appends.
     */
    private static Node firstChildNotIn(Element properties, Set<String> precedingNames) {
        Node insertionPoint = properties.getFirstChild();
        while (insertionPoint != null && precedingNames.contains(insertionPoint.getNodeName())) {
            insertionPoint = insertionPoint.getNextSibling();
        }
        return insertionPoint;
    }

    private static Element childElement(Element parent, String name) {
        final NodeList children = parent.getChildNodes();
        for (int index = 0; index < children.getLength(); index++) {
            final var child = children.item(index);
            if (child instanceof Element element && name.equals(element.getNodeName())) {
                return element;
            }
        }
        return null;
    }

    /**
     * Sets a {@code <w:t>}'s text with {@code xml:space="preserve"}, since Word
     * otherwise trims the leading/trailing spaces left beside a marker.
     */
    private static void setRunText(Element textElement, String text) {
        textElement.setAttribute("xml:space", "preserve");
        textElement.setTextContent(text);
    }

    /**
     * Streams the docx, applies {@code partTransform} to each text-bearing part,
     * copies everything else verbatim, and returns the rebuilt docx.
     */
    private byte[] forEachTextPart(byte[] docxBytes, PartTransform partTransform) {
        final var output = new ByteArrayOutputStream();
        try (final var zipIn = new ZipInputStream(new ByteArrayInputStream(docxBytes));
             final var zipOut = new ZipOutputStream(output)) {
            ZipEntry entry;
            boolean sawDocument = false;
            while ((entry = zipIn.getNextEntry()) != null) {
                final var bytes = zipIn.readAllBytes();
                zipOut.putNextEntry(new ZipEntry(entry.getName()));
                if (isTextPart(entry.getName())) {
                    sawDocument |= entry.getName().equals(DOCUMENT_PART);
                    final var xml = new String(bytes, StandardCharsets.UTF_8);
                    zipOut.write(partTransform.apply(entry.getName(), xml).getBytes(StandardCharsets.UTF_8));
                } else {
                    zipOut.write(bytes);
                }
                zipOut.closeEntry();
            }
            if (!sawDocument) {
                throw new IllegalArgumentException("Not a readable .docx -- missing " + DOCUMENT_PART);
            }
        } catch (IOException failure) {
            throw new IllegalArgumentException("Template is not a readable .docx", failure);
        }
        return output.toByteArray();
    }

    private static boolean isTextPart(String entryName) {
        return entryName.equals(DOCUMENT_PART)
                || (entryName.startsWith(HEADER_PART_PREFIX) && entryName.endsWith(".xml"))
                || (entryName.startsWith(FOOTER_PART_PREFIX) && entryName.endsWith(".xml"));
    }

    /**
     * Concatenates every {@code <w:t>} run's text in document order -- used by
     * token detection, where paragraph boundaries don't matter.
     */
    private static String textOf(Document document) {
        final var builder = new StringBuilder();
        final var textElements = document.getElementsByTagName("w:t");
        for (int index = 0; index < textElements.getLength(); index++) {
            builder.append(textElements.item(index).getTextContent());
        }
        return builder.toString();
    }

    private static Document parseXml(String xml) {
        try {
            final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // Match tags by their literal "w:t" name; a namespace-aware parser
            // would need namespace URIs to look them up.
            factory.setNamespaceAware(false);
            final DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalArgumentException("Could not parse docx XML part", failure);
        }
    }

    private static String serialize(Document document) {
        try {
            final var transformer = TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no");
            transformer.setOutputProperty(OutputKeys.INDENT, "no");
            final var writer = new StringWriter();
            transformer.transform(new DOMSource(document), new StreamResult(writer));
            return writer.toString();
        } catch (Exception failure) {
            throw new IllegalStateException("Could not serialize docx XML part", failure);
        }
    }

    @FunctionalInterface
    private interface PartTransform {
        String apply(String partName, String xml);
    }
}

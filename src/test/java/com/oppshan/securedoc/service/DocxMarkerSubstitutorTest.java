package com.oppshan.securedoc.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hermetic tests for {@link DocxMarkerSubstitutor}. Exercises the XML-level
 * substitution directly and the ZIP round-trip on minimal in-memory docx
 * files. No Quarkus / CDI and no LibreOffice -- pure JDK.
 */
class DocxMarkerSubstitutorTest {

    private DocxMarkerSubstitutor substitutor;

    @BeforeEach
    void setUp() {
        substitutor = new DocxMarkerSubstitutor();
    }

    @Test
    void substitutesMarkerInSingleRun() {
        final var xml = paragraph("<w:r><w:t>Name: {{residentName}}</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of("residentName", "Juan Dela Cruz"));

        assertEquals("Name: Juan Dela Cruz", visibleText(result));
    }

    @Test
    void substitutesMarkerSplitAcrossRuns() {
        // Word routinely splits a token across runs; the value lands in the
        // first run and the trailing run's text after the marker is kept.
        final var xml = paragraph(
                "<w:r><w:t>Name: {{res</w:t></w:r>"
                        + "<w:r><w:t>ident</w:t></w:r>"
                        + "<w:r><w:t>Name}} here</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of("residentName", "Juan Dela Cruz"));

        assertEquals("Name: Juan Dela Cruz here", visibleText(result));
    }

    @Test
    void leavesUnresolvedMarkerVisible() {
        final var xml = paragraph("<w:r><w:t>{{residentName}} / {{unknown}}</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of("residentName", "Juan"));

        assertEquals("Juan / {{unknown}}", visibleText(result));
    }

    @Test
    void removesUnderscoreLineAroundFilledMarker() {
        // Mirrors the real barangay template: the fill-in line is typed
        // underscores, split across runs together with the marker.
        final var xml = paragraph(
                "<w:r><w:t xml:space=\"preserve\">This is to certify that </w:t></w:r>"
                        + "<w:r><w:t>___{{</w:t></w:r>"
                        + "<w:r><w:t>residentName</w:t></w:r>"
                        + "<w:r><w:t>}}__________</w:t></w:r>"
                        + "<w:r><w:t>, a Filipino Citizen</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of("residentName", "Juan Dela Cruz"));

        assertEquals("This is to certify that Juan Dela Cruz, a Filipino Citizen", visibleText(result));
    }

    @Test
    void keepsUnderscoreLineAroundUnresolvedMarker() {
        final var xml = paragraph("<w:r><w:t>Address: ___{{residentAddress}}___</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of("residentName", "Juan"));

        assertEquals("Address: ___{{residentAddress}}___", visibleText(result));
    }

    @Test
    void writesValueInItsOwnBoldRun() {
        final var xml = paragraph("<w:r><w:t>Given on __{{dateIssued}}__, at Apas</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of("dateIssued", "07 Nov 2026"));

        assertEquals("Given on 07 Nov 2026, at Apas", visibleText(result));
        assertTrue(runContaining(result, "07 Nov 2026").contains("<w:b/>"), result);
        assertFalse(runContaining(result, "Given on").contains("<w:b/>"), result);
        assertFalse(runContaining(result, ", at Apas").contains("<w:b/>"), result);
    }

    @Test
    void valueRunInheritsTemplateFormatting() {
        final var xml = paragraph(
                "<w:r><w:rPr><w:rFonts w:ascii=\"Arial\"/><w:sz w:val=\"24\"/></w:rPr>"
                        + "<w:t>{{residentName}}</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of("residentName", "Juan"));

        final var valueRun = runContaining(result, "Juan");
        assertTrue(valueRun.contains("<w:rFonts w:ascii=\"Arial\"/><w:b/><w:bCs/><w:sz w:val=\"24\"/>"), valueRun);
    }

    @Test
    void keepsOrderOfSeveralMarkersInOneRun() {
        final var xml = paragraph("<w:r><w:t>{{residentName}}__ and __{{referenceNumber}} end</w:t></w:r>");

        final var result = substitutor.substituteXml(xml,
                Map.of("residentName", "Juan", "referenceNumber", "REF-1"));

        assertEquals("Juan and REF-1 end", visibleText(result));
    }

    @Test
    void rewritesVerificationQrMarkerInItsOwnWhiteRun() {
        final var xml = paragraph("<w:r><w:t>Seal: {{verificationQr}} end</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of());

        assertEquals("Seal: {{verificationQr}} end", visibleText(result));
        final var markerRun = runContaining(result, "{{verificationQr}}");
        assertTrue(markerRun.contains("<w:color w:val=\"FFFFFF\"/>"), markerRun);
        assertFalse(markerRun.contains("<w:b/>"), markerRun);
        assertFalse(runContaining(result, "Seal:").contains("FFFFFF"), result);
        assertFalse(runContaining(result, "end").contains("FFFFFF"), result);
    }

    @Test
    void normalisesSpacedVerificationQrMarker() {
        final var xml = paragraph("<w:r><w:t>{{ verificationQr }}</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of());

        assertEquals("{{verificationQr}}", visibleText(result));
    }

    @Test
    void rewritesVerificationQrMarkerSplitAcrossRuns() {
        final var xml = paragraph(
                "<w:r><w:t>{{verifi</w:t></w:r>"
                        + "<w:r><w:t>cationQr}}</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of());

        assertEquals("{{verificationQr}}", visibleText(result));
        assertTrue(runContaining(result, "{{verificationQr}}").contains("FFFFFF"), result);
    }

    @Test
    void verificationQrMarkerKeepsItsUnderscores() {
        final var xml = paragraph("<w:r><w:t>__{{verificationQr}}__</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of());

        assertEquals("__{{verificationQr}}__", visibleText(result));
    }

    @Test
    void verificationQrMarkerIgnoresAValueForIt() {
        final var xml = paragraph("<w:r><w:t>{{verificationQr}}</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of("verificationQr", "filled"));

        assertEquals("{{verificationQr}}", visibleText(result));
    }

    @Test
    void whiteMarkerRunKeepsOnlyFontAndSizeThenWhiteInSchemaOrder() {
        // Mirrors the sample barangay template: a character style, a colour,
        // and Word 2010 text effects whose textFill would override w:color.
        final var xml = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""
                + " xmlns:w14=\"http://schemas.microsoft.com/office/word/2010/wordml\">"
                + "<w:body><w:p><w:r><w:rPr><w:rStyle w:val=\"Strong\"/><w:rFonts w:ascii=\"Arial\"/><w:b/>"
                + "<w:shadow/><w:color w:val=\"FF0000\"/><w:sz w:val=\"24\"/><w:szCs w:val=\"24\"/>"
                + "<w:highlight w:val=\"yellow\"/><w:shd w:fill=\"CCCCCC\"/>"
                + "<w14:shadow w14:blurRad=\"38100\"/><w14:textFill><w14:solidFill/></w14:textFill></w:rPr>"
                + "<w:t>{{verificationQr}}</w:t></w:r></w:p></w:body></w:document>";

        final var result = substitutor.substituteXml(xml, Map.of());

        final var markerRun = runContaining(result, "{{verificationQr}}");
        assertTrue(markerRun.contains("<w:rPr><w:rFonts w:ascii=\"Arial\"/><w:color w:val=\"FFFFFF\"/>"
                + "<w:sz w:val=\"24\"/><w:szCs w:val=\"24\"/></w:rPr>"), markerRun);
    }

    @Test
    void whiteMarkerRunGetsPropertiesWhenTheRunHasNone() {
        final var xml = paragraph("<w:r><w:t>{{verificationQr}}</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of());

        assertTrue(runContaining(result, "{{verificationQr}}")
                .contains("<w:rPr><w:color w:val=\"FFFFFF\"/></w:rPr>"), result);
    }

    @Test
    void fillsValuesAndWhitensTheMarkerInOneParagraph() {
        final var xml = paragraph("<w:r><w:t>__{{residentName}}__ {{verificationQr}}</w:t></w:r>");

        final var result = substitutor.substituteXml(xml, Map.of("residentName", "Juan"));

        assertEquals("Juan {{verificationQr}}", visibleText(result));
        assertTrue(runContaining(result, "Juan").contains("<w:b/>"), result);
        assertTrue(runContaining(result, "{{verificationQr}}").contains("FFFFFF"), result);
    }

    @Test
    void detectTokenNamesReturnsDistinctTokensInOrder() {
        final var docx = buildDocx(paragraph(
                "<w:r><w:t>{{residentName}}, ref {{referenceNumber}}, again {{residentName}}</w:t></w:r>"));

        assertEquals(List.of("residentName", "referenceNumber"), substitutor.detectTokenNames(docx));
    }

    @Test
    void substituteRoundTripsAValidDocx() {
        final var docx = buildDocx(paragraph("<w:r><w:t>Certify: {{residentName}}.</w:t></w:r>"));

        final var filled = substitutor.substitute(docx, Map.of("residentName", "Maria Santos"));

        final var documentXml = readEntry(filled, "word/document.xml");
        assertTrue(documentXml.contains("Maria Santos"), documentXml);
        assertFalse(documentXml.contains("{{residentName}}"), documentXml);
    }

    @Test
    void throwsOnBytesThatAreNotADocx() {
        assertThrows(IllegalArgumentException.class,
                () -> substitutor.substitute("not a zip".getBytes(StandardCharsets.UTF_8), Map.of()));
    }

    private static String paragraph(String runsXml) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">"
                + "<w:body><w:p>" + runsXml + "</w:p></w:body></w:document>";
    }

    /**
     * Renders the {@code <w:t>} text of the (possibly re-serialized) XML back to
     * a plain string, so assertions don't depend on attribute quoting or
     * declaration details the XML transformer may vary.
     */
    private static String visibleText(String xml) {
        return xml.replaceAll("(?s).*?<w:body>", "")
                .replaceAll("<[^>]*>", "")
                .replaceAll("\\s+", " ")
                .trim();
    }

    /**
     * Returns the serialized {@code <w:r>} whose text contains {@code text}.
     */
    private static String runContaining(String xml, String text) {
        final var matcher = Pattern.compile("<w:r>(?:(?!</w:r>).)*</w:r>", Pattern.DOTALL)
                .matcher(xml);
        while (matcher.find()) {
            if (visibleText("<w:body>" + matcher.group()).contains(text)) {
                return matcher.group();
            }
        }
        throw new AssertionError("No run containing \"" + text + "\" in " + xml);
    }

    private static byte[] buildDocx(String documentXml) {
        try (final var output = new ByteArrayOutputStream();
             final var zip = new ZipOutputStream(output)) {
            writeEntry(zip, "[Content_Types].xml",
                    "<?xml version=\"1.0\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>");
            writeEntry(zip, "word/document.xml", documentXml);
            zip.finish();
            return output.toByteArray();
        } catch (Exception failure) {
            throw new IllegalStateException("Failed to build test docx", failure);
        }
    }

    private static void writeEntry(ZipOutputStream zip, String name, String content) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String readEntry(byte[] docx, String name) {
        try (final var zip = new ZipInputStream(new ByteArrayInputStream(docx))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.getName().equals(name)) {
                    return new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Failed to read " + name, failure);
        }
        return "";
    }
}

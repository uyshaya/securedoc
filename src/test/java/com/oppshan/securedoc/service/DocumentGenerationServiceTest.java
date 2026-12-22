package com.oppshan.securedoc.service;

import com.oppshan.securedoc.dto.RequestDetailView;
import com.oppshan.securedoc.exception.BusinessException;
import com.oppshan.securedoc.exception.MessageCode;
import com.oppshan.securedoc.model.DocumentTemplate;
import com.oppshan.securedoc.repository.DocumentTemplateRepository;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.arrayContaining;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DocumentGenerationServiceTest {

    private static final String REFERENCE = "REQ-2026-0001";
    // 17:30 UTC on 19 December is already 20 December in Manila.
    private static final Instant ISSUED_AT = Instant.parse("2026-12-19T17:30:00Z");
    private static final byte[] TEMPLATE_BYTES = {1, 2, 3};
    private static final byte[] FILLED_DOCX = {4, 5, 6};
    private static final byte[] RENDERED_PDF = {7, 8, 9};

    @Mock
    private DocumentTemplateRepository templateRepository;

    @Mock
    private DocxMarkerSubstitutor docxSubstitutor;

    @Mock
    private LibreOfficeConverter libreOfficeConverter;

    @Mock
    private ResidentDirectoryService residentDirectory;

    private DocumentGenerationService generationService;
    private RequestDetailView detail;
    private DocumentTemplate template;

    @BeforeEach
    void setUp() {
        generationService = new DocumentGenerationService(templateRepository, docxSubstitutor, libreOfficeConverter,
                residentDirectory, Logger.getLogger(DocumentGenerationServiceTest.class));
        final var templateId = UUID.randomUUID();
        detail = mock(RequestDetailView.class);
        given(detail.getTemplateId()).willReturn(templateId);
        given(detail.getReferenceNumber()).willReturn(REFERENCE);
        given(detail.getStreetAddress()).willReturn("12 Rizal Street");

        template = new DocumentTemplate()
                .setTemplateData(TEMPLATE_BYTES)
                .setMimeType(DocumentGenerationService.MIME_DOCX);
        given(templateRepository.findById(templateId)).willReturn(Optional.of(template));
        given(docxSubstitutor.substitute(any(), any())).willReturn(FILLED_DOCX);
        given(libreOfficeConverter.convertToPdf(FILLED_DOCX)).willReturn(RENDERED_PDF);
    }

    @Test
    void generate_returnsTheRenderedPdf() {
        assertThat(generationService.generate(detail, ISSUED_AT), is(RENDERED_PDF));
    }

    @Test
    void generate_printsTheIssueDateInManilaTime() {
        generationService.generate(detail, ISSUED_AT);

        @SuppressWarnings("unchecked")
        final ArgumentCaptor<Map<String, String>> values = ArgumentCaptor.forClass(Map.class);
        then(docxSubstitutor).should().substitute(any(), values.capture());
        assertThat(values.getValue().get(TemplatePlaceholder.DATE_ISSUED.token()), is("20 December 2026"));
        assertThat(values.getValue().get(TemplatePlaceholder.REFERENCE_NUMBER.token()), is(REFERENCE));
    }

    @Test
    void generate_withoutTemplate_refusesAndRendersNothing() {
        given(detail.getTemplateId()).willReturn(null);

        assertRenderFailed();
        then(libreOfficeConverter).should(never()).convertToPdf(any());
    }

    @Test
    void generate_whenTemplateNoLongerExists_refusesAndRendersNothing() {
        given(templateRepository.findById(any())).willReturn(Optional.empty());

        assertRenderFailed();
        then(libreOfficeConverter).should(never()).convertToPdf(any());
    }

    @Test
    void generate_withEmptyTemplate_refusesAndRendersNothing() {
        template.setTemplateData(new byte[0]);

        assertRenderFailed();
        then(libreOfficeConverter).should(never()).convertToPdf(any());
    }

    @Test
    void generate_withTemplateWithoutBytes_refusesAndRendersNothing() {
        template.setTemplateData(null);

        assertRenderFailed();
        then(libreOfficeConverter).should(never()).convertToPdf(any());
    }

    @Test
    void generate_withTemplateThatIsNotAWordDocument_refusesAndRendersNothing() {
        template.setMimeType("application/pdf");

        assertRenderFailed();
        then(docxSubstitutor).should(never()).substitute(any(), any());
    }

    @Test
    void generate_whenMarkersCannotBeFilled_refusesWithTheCause() {
        final var failure = new IllegalStateException("corrupt docx");
        given(docxSubstitutor.substitute(any(), any())).willThrow(failure);

        assertThat(assertRenderFailed().getCause(), is(sameInstance(failure)));
        then(libreOfficeConverter).should(never()).convertToPdf(any());
    }

    @Test
    void generate_whenLibreOfficeFails_refusesWithTheCause() {
        final var failure = new IllegalStateException("soffice not found");
        given(libreOfficeConverter.convertToPdf(FILLED_DOCX)).willThrow(failure);

        assertThat(assertRenderFailed().getCause(), is(sameInstance(failure)));
    }

    private BusinessException assertRenderFailed() {
        final var exception = assertThrows(BusinessException.class,
                () -> generationService.generate(detail, ISSUED_AT));
        assertThat(exception.getMessageCode(), is(MessageCode.DOCUMENT_RENDER_FAILED));
        assertThat(exception.getArguments(), arrayContaining((Object) REFERENCE));
        return exception;
    }
}

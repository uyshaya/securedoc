-- ------------------------------------------------------------
-- V7: widen document_template.mime_type for Word templates
-- ------------------------------------------------------------
-- Templates are Word (.docx) only. The .docx media type
-- (application/vnd.openxmlformats-officedocument.wordprocessingml.document)
-- is 71 characters, which overflows the original VARCHAR(50). The column
-- default moves to the .docx type to match.
-- ------------------------------------------------------------

ALTER TABLE document_template
    MODIFY COLUMN mime_type VARCHAR(100)
        DEFAULT 'application/vnd.openxmlformats-officedocument.wordprocessingml.document';

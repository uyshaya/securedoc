-- The verifier portal's full proof check finds an uploaded PDF's document by
-- its SHA-256 fingerprint. Not unique: uniqueness of documents is already
-- carried by uc_document_request and the verification token.
ALTER TABLE document
    ADD INDEX idx_document_file_hash (file_hash);

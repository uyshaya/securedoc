package com.oppshan.securedoc.pki.internal;

import com.google.common.base.MoreObjects;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.validation.constraints.NotNull;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The private key of one CA {@link Certificate} (the SecureDoc root or an
 * intermediate), keyed by the certificate's id and encrypted with its own
 * {@link SymmetricKey}, which encrypts nothing else. The public key is in the
 * certificate.
 *
 * <p>Leaves have no row: a leaf's private key signs one document and is
 * never stored. Keeping private keys apart from {@code certificate} means
 * the many readers of certificates (verification, revocation lists, the
 * certificates page) never load key material.
 *
 * @see KeyVault
 */
@Entity
@Table(name = "asymmetric_key",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uc_asymmetric_key_symmetric_key",
                        columnNames = {"symmetric_key_id"}
                )
        }
)
public class AsymmetricKey implements Serializable {

    @Serial
    private static final long serialVersionUID = 4471902583316620518L;

    @Id
    @Basic(optional = false)
    @Column(name = "certificate_id",
            nullable = false,
            updatable = false,
            columnDefinition = "CHAR(36) NOT NULL")
    @JdbcTypeCode(SqlTypes.CHAR)
    private UUID certificateId;

    /**
     * The {@link SymmetricKey} that encrypts {@link #encryptedPrivateKey} and
     * nothing else; {@code uc_asymmetric_key_symmetric_key} keeps it unshared.
     */
    @Basic(optional = false)
    @Column(name = "symmetric_key_id",
            nullable = false,
            columnDefinition = "CHAR(36) NOT NULL")
    @JdbcTypeCode(SqlTypes.CHAR)
    @NotNull
    private UUID symmetricKeyId;

    /**
     * The private key's PKCS#8 encoding as AES-GCM output (nonce, ciphertext,
     * tag), bound to {@link #certificateId}.
     */
    @Basic(optional = false)
    @Column(name = "encrypted_private_key",
            nullable = false,
            columnDefinition = "BLOB")
    @NotNull
    private byte[] encryptedPrivateKey;

    @Basic(optional = false)
    @Column(name = "created_at",
            nullable = false,
            updatable = false)
    @NotNull
    private Instant createdAt;

    public AsymmetricKey() {
    }

    public UUID getCertificateId() {
        return certificateId;
    }

    public AsymmetricKey setCertificateId(UUID certificateId) {
        this.certificateId = certificateId;
        return this;
    }

    public UUID getSymmetricKeyId() {
        return symmetricKeyId;
    }

    public AsymmetricKey setSymmetricKeyId(UUID symmetricKeyId) {
        this.symmetricKeyId = symmetricKeyId;
        return this;
    }

    public byte[] getEncryptedPrivateKey() {
        return encryptedPrivateKey;
    }

    public AsymmetricKey setEncryptedPrivateKey(byte[] encryptedPrivateKey) {
        this.encryptedPrivateKey = encryptedPrivateKey;
        return this;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public AsymmetricKey setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
        return this;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }

        if (!(other instanceof final AsymmetricKey that)) {
            return false;
        }

        return Objects.equals(certificateId, that.certificateId);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(certificateId);
    }

    // Never prints the key bytes.
    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("certificateId", certificateId)
                .add("symmetricKeyId", symmetricKeyId)
                .add("createdAt", createdAt)
                .toString();
    }
}

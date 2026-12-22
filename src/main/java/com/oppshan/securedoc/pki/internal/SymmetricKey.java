package com.oppshan.securedoc.pki.internal;

import com.google.common.base.MoreObjects;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * An AES-256 key that encrypts exactly one private key, the
 * {@link AsymmetricKey} that names it. Each private key has its own, so an
 * organization's successive intermediates never share one. It is stored
 * encrypted with the master key, so a copy of the database alone can't use
 * it. In envelope-encryption terms (AWS KMS and others) this is a data key,
 * and the master key is the key-encryption key.
 *
 * @see KeyVault
 * @see AsymmetricKey
 */
@Entity
@Table(name = "symmetric_key")
public class SymmetricKey implements Serializable {

    @Serial
    private static final long serialVersionUID = -2860447951263090218L;

    /**
     * Assigned before the key is encrypted, because the encryption is bound
     * to it.
     */
    @Id
    @Basic(optional = false)
    @Column(name = "id",
            nullable = false,
            updatable = false,
            columnDefinition = "CHAR(36) NOT NULL")
    @JdbcTypeCode(SqlTypes.CHAR)
    private UUID id;

    /**
     * The key's 32 bytes as AES-GCM output (nonce, ciphertext, tag) under
     * the master key.
     */
    @Basic(optional = false)
    @Column(name = "encrypted_key",
            nullable = false,
            columnDefinition = "BLOB")
    @NotNull
    private byte[] encryptedKey;

    /**
     * Which master key encrypted {@link #encryptedKey}, so a master key
     * rotation can tell rows it has re-encrypted from rows it hasn't.
     */
    @Basic(optional = false)
    @Column(name = "master_key_version",
            nullable = false)
    private int masterKeyVersion;

    @Basic(optional = false)
    @Column(name = "created_at",
            nullable = false,
            updatable = false)
    @NotNull
    private Instant createdAt;

    public SymmetricKey() {
    }

    public UUID getId() {
        return id;
    }

    public SymmetricKey setId(UUID id) {
        this.id = id;
        return this;
    }

    public byte[] getEncryptedKey() {
        return encryptedKey;
    }

    public SymmetricKey setEncryptedKey(byte[] encryptedKey) {
        this.encryptedKey = encryptedKey;
        return this;
    }

    public int getMasterKeyVersion() {
        return masterKeyVersion;
    }

    public SymmetricKey setMasterKeyVersion(int masterKeyVersion) {
        this.masterKeyVersion = masterKeyVersion;
        return this;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public SymmetricKey setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
        return this;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }

        if (!(other instanceof final SymmetricKey that)) {
            return false;
        }

        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id);
    }

    // Never prints the key bytes.
    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("id", id)
                .add("masterKeyVersion", masterKeyVersion)
                .add("createdAt", createdAt)
                .toString();
    }
}

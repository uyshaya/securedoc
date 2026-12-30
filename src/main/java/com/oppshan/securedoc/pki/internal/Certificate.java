package com.oppshan.securedoc.pki.internal;

import com.google.common.base.MoreObjects;
import com.oppshan.securedoc.pki.api.CertificateStatus;
import com.oppshan.securedoc.pki.api.CertificateSummary;
import com.oppshan.securedoc.pki.api.CertificateType;
import com.oppshan.securedoc.pki.api.Revocation;
import com.oppshan.securedoc.pki.api.RevocationReason;
import jakarta.annotation.Nullable;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.annotations.UuidGenerator.Style;
import org.hibernate.type.SqlTypes;

import java.io.Serial;
import java.io.Serializable;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One certificate of the chain: the SecureDoc ROOT (no organization), an
 * organization's INTERMEDIATE, or a per-document LEAF. Holds the certificate
 * and its public key as PEM, never a private key.
 *
 * <p>Owned by the pki module: {@code organizationId} and
 * {@code issuerCertificateId} are plain ids, not relationships, so nothing
 * here depends on the app's entities.
 */
@Entity
@Table(name = "certificate",
        indexes = {
                @Index(
                        name = "idx_certificate_organization_type_active",
                        columnList = "organization_id, cert_type, active"
                )
        }
)
public class Certificate implements Serializable {

    @Serial
    private static final long serialVersionUID = 2817364509123874650L;

    @Id
    @Basic(optional = false)
    @Column(name = "id",
            nullable = false,
            updatable = false,
            columnDefinition = "CHAR(36) NOT NULL")
    @JdbcTypeCode(SqlTypes.CHAR)
    @UuidGenerator(style = Style.VERSION_7)
    private UUID id;

    // Null for the SecureDoc root, which belongs to no organization.
    @Column(name = "organization_id",
            updatable = false,
            columnDefinition = "CHAR(36)")
    @JdbcTypeCode(SqlTypes.CHAR)
    @Nullable
    private UUID organizationId;

    @Basic(optional = false)
    @Enumerated(EnumType.STRING)
    @Column(name = "cert_type",
            nullable = false,
            updatable = false,
            columnDefinition = "ENUM('ROOT','INTERMEDIATE','LEAF','OCSP_RESPONDER') NOT NULL")
    @NotNull
    private CertificateType certificateType;

    @Basic(optional = false)
    @Column(name = "subject_dn",
            nullable = false,
            updatable = false,
            length = 1024)
    @NotEmpty
    private String subjectDn;

    // Null for a root, which issues itself.
    @Column(name = "issuer_certificate_id",
            updatable = false,
            columnDefinition = "CHAR(36)")
    @JdbcTypeCode(SqlTypes.CHAR)
    @Nullable
    private UUID issuerCertificateId;

    @Basic(optional = false)
    @Column(name = "issuer_name",
            nullable = false,
            updatable = false,
            length = 1024)
    @NotEmpty
    private String issuerName;

    // Lower-case hex.
    @Basic(optional = false)
    @Column(name = "serial_number",
            nullable = false,
            updatable = false)
    @NotEmpty
    private String serialNumber;

    @Basic(optional = false)
    @Column(name = "public_key",
            nullable = false,
            updatable = false,
            columnDefinition = "TEXT")
    @NotEmpty
    private String publicKeyPem;

    @Basic(optional = false)
    @Column(name = "certificate_pem",
            nullable = false,
            updatable = false,
            columnDefinition = "TEXT")
    @NotEmpty
    private String certificatePem;

    @Basic(optional = false)
    @Column(name = "not_before",
            nullable = false,
            updatable = false,
            columnDefinition = "DATETIME NOT NULL")
    @NotNull
    private Instant notBefore;

    @Basic(optional = false)
    @Column(name = "expiry_date",
            nullable = false,
            updatable = false,
            columnDefinition = "DATETIME NOT NULL")
    @NotNull
    private Instant notAfter;

    @Basic(optional = false)
    @Column(name = "active",
            nullable = false)
    private boolean active = true;

    // When it was retired by a renewal (active became false); null while it
    // is active, and for certificates that are never renewed.
    @Column(name = "retired_at",
            columnDefinition = "DATETIME")
    @Nullable
    private Instant retiredAt;

    @Column(name = "revoked_at")
    @Nullable
    private Instant revokedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "revocation_reason",
            columnDefinition = "ENUM('KEY_COMPROMISE','SUPERSEDED','CESSATION_OF_OPERATION','PRIVILEGE_WITHDRAWN')")
    @Nullable
    private RevocationReason revocationReason;

    // When the key is believed to have leaked; documents signed earlier
    // stay valid. Set only for a compromised intermediate.
    @Column(name = "compromised_at")
    @Nullable
    private Instant compromisedAt;

    @Column(name = "created_at",
            updatable = false)
    private Instant createdAt;

    public Certificate() {
    }

    /**
     * Row for a newly issued certificate, active and unrevoked.
     */
    public static Certificate issued(@Nullable UUID organizationId,
                                        CertificateType certificateType,
                                        X509Certificate certificate,
                                        @Nullable UUID issuerCertificateId,
                                        Instant createdAt) {
        return new Certificate()
                .setOrganizationId(organizationId)
                .setCertificateType(certificateType)
                .setSubjectDn(certificate.getSubjectX500Principal().getName())
                .setIssuerCertificateId(issuerCertificateId)
                .setIssuerName(certificate.getIssuerX500Principal().getName())
                .setSerialNumber(certificate.getSerialNumber().toString(16))
                .setPublicKeyPem(PemEncoding.encode(certificate.getPublicKey()))
                .setCertificatePem(PemEncoding.encode(certificate))
                .setNotBefore(certificate.getNotBefore().toInstant())
                .setNotAfter(certificate.getNotAfter().toInstant())
                .setActive(true)
                .setCreatedAt(createdAt);
    }

    /**
     * State at {@code moment}. Revocation wins, then retirement, then the
     * validity window.
     */
    public CertificateStatus statusAt(Instant moment) {
        if (revokedAt != null) {
            return CertificateStatus.REVOKED;
        }
        if (!active) {
            return CertificateStatus.RETIRED;
        }

        if (moment.isBefore(notBefore)) {
            return CertificateStatus.NOT_YET_VALID;
        }

        if (moment.isAfter(notAfter)) {
            return CertificateStatus.EXPIRED;
        }

        return CertificateStatus.VALID;
    }

    /**
     * Its summary at {@code moment}. A leaf's summary also names its
     * document's reference and approving official, read from the
     * certificate's subject.
     */
    public CertificateSummary toSummary(Instant moment) {
        final var leafCertificate = certificateType == CertificateType.LEAF
                ? PemEncoding.decodeCertificate(certificatePem)
                : null;
        final var documentReference = leafCertificate == null
                ? null
                : SubjectNames.commonNameOf(leafCertificate).orElse(null);
        final var approverName = leafCertificate == null
                ? null
                : SubjectNames.approverOf(leafCertificate).orElse(null);
        return new CertificateSummary(id, certificateType, subjectDn, serialNumber,
                notBefore, notAfter, statusAt(moment), documentReference, approverName, revocation(), retiredAt);
    }

    /**
     * True when it can sign at {@code moment}: active, unrevoked and within
     * its validity.
     */
    public boolean isUsableAt(Instant moment) {
        return statusAt(moment) == CertificateStatus.VALID;
    }

    @Nullable
    private Revocation revocation() {
        if (revokedAt == null) {
            return null;
        }
        // revoke() always writes a reason; a row revoked without one (only
        // by editing the table directly) counts as withdrawn.
        final var reason = revocationReason == null ? RevocationReason.PRIVILEGE_WITHDRAWN : revocationReason;
        return new Revocation(revokedAt, reason, compromisedAt);
    }

    public UUID getId() {
        return id;
    }

    public Certificate setId(UUID id) {
        this.id = id;
        return this;
    }

    @Nullable
    public UUID getOrganizationId() {
        return organizationId;
    }

    public Certificate setOrganizationId(@Nullable UUID organizationId) {
        this.organizationId = organizationId;
        return this;
    }

    public CertificateType getCertificateType() {
        return certificateType;
    }

    public Certificate setCertificateType(CertificateType certificateType) {
        this.certificateType = certificateType;
        return this;
    }

    public String getSubjectDn() {
        return subjectDn;
    }

    public Certificate setSubjectDn(String subjectDn) {
        this.subjectDn = subjectDn;
        return this;
    }

    @Nullable
    public UUID getIssuerCertificateId() {
        return issuerCertificateId;
    }

    public Certificate setIssuerCertificateId(@Nullable UUID issuerCertificateId) {
        this.issuerCertificateId = issuerCertificateId;
        return this;
    }

    public String getIssuerName() {
        return issuerName;
    }

    public Certificate setIssuerName(String issuerName) {
        this.issuerName = issuerName;
        return this;
    }

    public String getSerialNumber() {
        return serialNumber;
    }

    public Certificate setSerialNumber(String serialNumber) {
        this.serialNumber = serialNumber;
        return this;
    }

    public String getPublicKeyPem() {
        return publicKeyPem;
    }

    public Certificate setPublicKeyPem(String publicKeyPem) {
        this.publicKeyPem = publicKeyPem;
        return this;
    }

    public String getCertificatePem() {
        return certificatePem;
    }

    public Certificate setCertificatePem(String certificatePem) {
        this.certificatePem = certificatePem;
        return this;
    }

    public Instant getNotBefore() {
        return notBefore;
    }

    public Certificate setNotBefore(Instant notBefore) {
        this.notBefore = notBefore;
        return this;
    }

    public Instant getNotAfter() {
        return notAfter;
    }

    public Certificate setNotAfter(Instant notAfter) {
        this.notAfter = notAfter;
        return this;
    }

    public boolean isActive() {
        return active;
    }

    public Certificate setActive(boolean active) {
        this.active = active;
        return this;
    }

    @Nullable
    public Instant getRetiredAt() {
        return retiredAt;
    }

    public Certificate setRetiredAt(@Nullable Instant retiredAt) {
        this.retiredAt = retiredAt;
        return this;
    }

    @Nullable
    public Instant getRevokedAt() {
        return revokedAt;
    }

    public Certificate setRevokedAt(@Nullable Instant revokedAt) {
        this.revokedAt = revokedAt;
        return this;
    }

    @Nullable
    public RevocationReason getRevocationReason() {
        return revocationReason;
    }

    public Certificate setRevocationReason(@Nullable RevocationReason revocationReason) {
        this.revocationReason = revocationReason;
        return this;
    }

    @Nullable
    public Instant getCompromisedAt() {
        return compromisedAt;
    }

    public Certificate setCompromisedAt(@Nullable Instant compromisedAt) {
        this.compromisedAt = compromisedAt;
        return this;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Certificate setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
        return this;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }

        if (!(other instanceof final Certificate that)) {
            return false;
        }

        return Objects.equals(id, that.id)
                && Objects.equals(organizationId, that.organizationId)
                && certificateType == that.certificateType
                && Objects.equals(serialNumber, that.serialNumber);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, organizationId, certificateType, serialNumber);
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("id", id)
                .add("organizationId", organizationId)
                .add("certificateType", certificateType)
                .add("subjectDn", subjectDn)
                .add("serialNumber", serialNumber)
                .add("notBefore", notBefore)
                .add("notAfter", notAfter)
                .add("active", active)
                .add("retiredAt", retiredAt)
                .add("revokedAt", revokedAt)
                .add("revocationReason", revocationReason)
                .toString();
    }
}

package com.oppshan.securedoc.pki.internal;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/**
 * Stores and opens CA private keys by envelope encryption, in three layers:
 *
 * <ol>
 *   <li>the <b>master key</b>, {@code securedoc.pki.master-key}: 32 random
 *       bytes in Base64, from the environment (a secret store such as AWS
 *       Secrets Manager in production), never in the database;</li>
 *   <li>one {@link SymmetricKey} per private key, encrypted with the master
 *       key;</li>
 *   <li>each CA's private key, an {@link AsymmetricKey} row encrypted with
 *       its own symmetric key, so a leaked symmetric key opens that one
 *       private key and no other, even within one organization.</li>
 * </ol>
 *
 * <p>Every encryption is AES-256-GCM bound to its row's id, so ciphertext
 * moved to another row doesn't decrypt. Without a master key the server
 * runs, but can neither store nor open a private key.
 *
 * <p>Methods join the caller's transaction, so a key is saved or dropped
 * together with its certificate's row.
 */
@ApplicationScoped
public class KeyVault {

    private static final String SYMMETRIC_KEY_CONTEXT = "securedoc/symmetric_key/";
    private static final String ASYMMETRIC_KEY_CONTEXT = "securedoc/asymmetric_key/";
    private static final String PRIVATE_KEY_ALGORITHM = "EC";

    private final SymmetricKeyRepository symmetricKeyRepository;
    private final AsymmetricKeyRepository asymmetricKeyRepository;
    private final Optional<SecretKey> masterKey;
    private final int masterKeyVersion;

    /**
     * @param encodedMasterKey the master key in Base64; blank counts as none
     * @param masterKeyVersion recorded on each symmetric key it encrypts
     * @throws IllegalArgumentException when the master key isn't Base64 of
     *                                  32 bytes, so a malformed key stops
     *                                  the server at startup
     */
    @Inject
    public KeyVault(SymmetricKeyRepository symmetricKeyRepository,
                    AsymmetricKeyRepository asymmetricKeyRepository,
                    @ConfigProperty(name = "securedoc.pki.master-key") Optional<String> encodedMasterKey,
                    @ConfigProperty(name = "securedoc.pki.master-key-version", defaultValue = "1")
                    int masterKeyVersion) {
        this.symmetricKeyRepository = symmetricKeyRepository;
        this.asymmetricKeyRepository = asymmetricKeyRepository;
        this.masterKey = encodedMasterKey.filter(encoded -> !encoded.isBlank()).map(KeyVault::decodeMasterKey);
        this.masterKeyVersion = masterKeyVersion;
    }

    /**
     * Whether a master key is configured, so private keys can be stored and
     * opened.
     */
    public boolean isConfigured() {
        return masterKey.isPresent();
    }

    /**
     * Stores a CA's private key, encrypted with a new symmetric key of its
     * own.
     *
     * @param certificateId the CA certificate the key belongs to
     * @throws IllegalStateException without a master key
     */
    @Transactional
    public void storePrivateKey(UUID certificateId, PrivateKey privateKey, Instant now) {
        final var symmetricKey = AesGcm.generateKey();
        final var symmetricKeyId = insertSymmetricKey(symmetricKey, now);
        final var encodedPrivateKey = privateKey.getEncoded();
        try {
            asymmetricKeyRepository.insert(new AsymmetricKey()
                    .setCertificateId(certificateId)
                    .setSymmetricKeyId(symmetricKeyId)
                    .setEncryptedPrivateKey(AesGcm.encrypt(symmetricKey, encodedPrivateKey,
                            associatedData(ASYMMETRIC_KEY_CONTEXT, certificateId)))
                    .setCreatedAt(now));
        } finally {
            Arrays.fill(encodedPrivateKey, (byte) 0);
        }
    }

    /**
     * Opens a CA's private key.
     *
     * @throws IllegalStateException without a master key, when no private
     *                               key is stored for the certificate (a
     *                               leaf's never is), or when a layer
     *                               doesn't decrypt
     */
    @Transactional
    public PrivateKey loadPrivateKey(UUID certificateId) {
        final var asymmetricKey = asymmetricKeyRepository.findById(certificateId)
                .orElseThrow(() -> new IllegalStateException("No private key stored for certificate " + certificateId));
        final var symmetricKey = symmetricKeyRepository.findById(asymmetricKey.getSymmetricKeyId())
                .orElseThrow(() -> new IllegalStateException("Symmetric key " + asymmetricKey.getSymmetricKeyId()
                        + " of certificate " + certificateId + " is missing"));
        final var encodedPrivateKey = AesGcm.decrypt(openSymmetricKey(symmetricKey),
                asymmetricKey.getEncryptedPrivateKey(), associatedData(ASYMMETRIC_KEY_CONTEXT, certificateId));
        try {
            return decodePrivateKey(encodedPrivateKey);
        } finally {
            Arrays.fill(encodedPrivateKey, (byte) 0);
        }
    }

    /**
     * Whether a private key is stored for the certificate. Needs no master
     * key.
     */
    @Transactional
    public boolean hasPrivateKey(UUID certificateId) {
        return asymmetricKeyRepository.findById(certificateId).isPresent();
    }

    /**
     * Deletes a CA's stored private key: its {@code asymmetric_key} row,
     * then the symmetric key that encrypted it. Needs no master key.
     *
     * @return false when no private key is stored for the certificate
     */
    @Transactional
    public boolean destroyPrivateKey(UUID certificateId) {
        final var asymmetricKey = asymmetricKeyRepository.findById(certificateId);
        if (asymmetricKey.isEmpty()) {
            return false;
        }
        asymmetricKeyRepository.deleteByCertificateId(certificateId);
        symmetricKeyRepository.deleteKey(asymmetricKey.get().getSymmetricKeyId());
        return true;
    }

    /**
     * Saves {@code symmetricKey} encrypted with the master key.
     *
     * @return the new row's id
     */
    private UUID insertSymmetricKey(SecretKey symmetricKey, Instant now) {
        final var id = UUID.randomUUID();
        final var keyBytes = symmetricKey.getEncoded();
        try {
            symmetricKeyRepository.insert(new SymmetricKey()
                    .setId(id)
                    .setEncryptedKey(AesGcm.encrypt(requireMasterKey(), keyBytes,
                            associatedData(SYMMETRIC_KEY_CONTEXT, id)))
                    .setMasterKeyVersion(masterKeyVersion)
                    .setCreatedAt(now));
            return id;
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    private SecretKey openSymmetricKey(SymmetricKey symmetricKey) {
        if (symmetricKey.getMasterKeyVersion() != masterKeyVersion) {
            throw new IllegalStateException("Symmetric key " + symmetricKey.getId() + " is encrypted with master key"
                    + " version " + symmetricKey.getMasterKeyVersion() + ", this server has version " + masterKeyVersion);
        }
        final var keyBytes = AesGcm.decrypt(requireMasterKey(), symmetricKey.getEncryptedKey(),
                associatedData(SYMMETRIC_KEY_CONTEXT, symmetricKey.getId()));
        try {
            return AesGcm.key(keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    private SecretKey requireMasterKey() {
        return masterKey.orElseThrow(() -> new IllegalStateException(
                "No PKI master key configured (securedoc.pki.master-key)"));
    }

    private static PrivateKey decodePrivateKey(byte[] encodedPrivateKey) {
        try {
            return KeyFactory.getInstance(PRIVATE_KEY_ALGORITHM)
                    .generatePrivate(new PKCS8EncodedKeySpec(encodedPrivateKey));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Stored private key isn't a PKCS#8 EC key", exception);
        }
    }

    private static byte[] associatedData(String context, UUID rowId) {
        return (context + rowId).getBytes(StandardCharsets.US_ASCII);
    }

    // The message never includes the configured value.
    private static SecretKey decodeMasterKey(String encodedMasterKey) {
        final byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(encodedMasterKey.strip());
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("securedoc.pki.master-key is not Base64");
        }
        try {
            if (keyBytes.length != AesGcm.KEY_LENGTH) {
                throw new IllegalArgumentException("securedoc.pki.master-key must be " + AesGcm.KEY_LENGTH
                        + " bytes in Base64, not " + keyBytes.length);
            }
            return AesGcm.key(keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }
}

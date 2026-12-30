package com.oppshan.securedoc.pki.internal;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class KeyVaultTest {

    private static final Instant NOW = Instant.parse("2026-12-19T08:00:00Z");

    private final CertificateAuthority certificateAuthority = new CertificateAuthority();

    @Mock
    private SymmetricKeyRepository symmetricKeyRepository;

    @Mock
    private AsymmetricKeyRepository asymmetricKeyRepository;

    private String masterKey;
    private UUID certificateId;
    private KeyPair keyPair;

    @BeforeEach
    void setUp() {
        masterKey = randomMasterKey();
        certificateId = UUID.randomUUID();
        keyPair = certificateAuthority.generateKeyPair();
        given(symmetricKeyRepository.insert(any(SymmetricKey.class))).willAnswer(invocation -> invocation.getArgument(0));
        given(asymmetricKeyRepository.insert(any(AsymmetricKey.class))).willAnswer(invocation -> invocation.getArgument(0));
    }

    @Nested
    class Configuration {

        @Test
        void isConfigured_withMasterKey() {
            assertThat(vault(masterKey).isConfigured(), is(true));
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "   "})
        void isConfigured_notWithBlankMasterKey(String blank) {
            assertThat(vault(blank).isConfigured(), is(false));
        }

        @Test
        void isConfigured_notWithoutMasterKey() {
            assertThat(new KeyVault(symmetricKeyRepository, asymmetricKeyRepository, Optional.empty(), 1)
                    .isConfigured(), is(false));
        }

        @Test
        void constructor_acceptsMasterKeyWithSurroundingWhitespace() {
            assertThat(vault("  " + masterKey + "\n").isConfigured(), is(true));
        }

        @Test
        void constructor_refusesMasterKeyThatIsNotBase64() {
            final var exception = assertThrows(IllegalArgumentException.class, () -> vault("not base64!"));

            assertThat(exception.getMessage().contains("not base64!"), is(false));
        }

        @ParameterizedTest
        @ValueSource(ints = {16, 31, 33})
        void constructor_refusesMasterKeyOfWrongLength(int length) {
            final var encoded = Base64.getEncoder().encodeToString(new byte[length]);

            assertThrows(IllegalArgumentException.class, () -> vault(encoded));
        }
    }

    @Nested
    class StorePrivateKey {

        @Test
        void storePrivateKey_insertsNewSymmetricKeyAndThePrivateKeyUnderIt() {
            vault(masterKey).storePrivateKey(certificateId, keyPair.getPrivate(), NOW);

            final var symmetricKey = insertedSymmetricKey();
            assertThat(symmetricKey.getMasterKeyVersion(), is(1));
            assertThat(symmetricKey.getCreatedAt(), is(NOW));
            final var asymmetricKey = insertedAsymmetricKey();
            assertThat(asymmetricKey.getCertificateId(), is(certificateId));
            assertThat(asymmetricKey.getSymmetricKeyId(), is(symmetricKey.getId()));
            assertThat(asymmetricKey.getCreatedAt(), is(NOW));
        }

        @Test
        void storePrivateKey_givesEveryPrivateKeyItsOwnSymmetricKey() {
            final var vault = vault(masterKey);

            vault.storePrivateKey(certificateId, keyPair.getPrivate(), NOW);
            vault.storePrivateKey(UUID.randomUUID(), certificateAuthority.generateKeyPair().getPrivate(), NOW);

            final var symmetricKeys = insertedSymmetricKeys();
            final var asymmetricKeys = insertedAsymmetricKeys();
            assertThat(symmetricKeys.size(), is(2));
            assertThat(symmetricKeys.getFirst().getId(), is(not(symmetricKeys.getLast().getId())));
            assertThat(asymmetricKeys.getFirst().getSymmetricKeyId(), is(symmetricKeys.getFirst().getId()));
            assertThat(asymmetricKeys.getLast().getSymmetricKeyId(), is(symmetricKeys.getLast().getId()));
        }

        @Test
        void storePrivateKey_recordsConfiguredMasterKeyVersion() {
            new KeyVault(symmetricKeyRepository, asymmetricKeyRepository, Optional.of(masterKey), 3)
                    .storePrivateKey(certificateId, keyPair.getPrivate(), NOW);

            assertThat(insertedSymmetricKey().getMasterKeyVersion(), is(3));
        }

        @Test
        void storePrivateKey_neverStoresKeysInTheClear() {
            vault(masterKey).storePrivateKey(certificateId, keyPair.getPrivate(), NOW);

            final var encryptedPrivateKey = insertedAsymmetricKey().getEncryptedPrivateKey();
            assertThat(Collections.indexOfSubList(bytes(encryptedPrivateKey), bytes(keyPair.getPrivate().getEncoded())),
                    is(-1));
            assertThat(insertedSymmetricKey().getEncryptedKey().length, is(12 + 32 + 16));
        }

        @Test
        void storePrivateKey_failsWithoutMasterKeyAndWritesNothing() {
            final var vault = vault("");

            assertThrows(IllegalStateException.class,
                    () -> vault.storePrivateKey(certificateId, keyPair.getPrivate(), NOW));
            then(symmetricKeyRepository).should(never()).insert(any(SymmetricKey.class));
            then(asymmetricKeyRepository).should(never()).insert(any(AsymmetricKey.class));
        }
    }

    @Nested
    class LoadPrivateKey {

        @Test
        void loadPrivateKey_opensWhatWasStored() throws GeneralSecurityException {
            final var vault = vault(masterKey);
            givenStored(vault);

            final var loaded = vault.loadPrivateKey(certificateId);

            assertThat(keysMatch(loaded, keyPair.getPublic()), is(true));
        }

        @Test
        void loadPrivateKey_failsWithAnotherMasterKey() {
            givenStored(vault(randomMasterKey()));

            assertThrows(IllegalStateException.class, () -> vault(masterKey).loadPrivateKey(certificateId));
        }

        @Test
        void loadPrivateKey_failsWhenSymmetricKeyWasEncryptedWithAnotherMasterKeyVersion() {
            givenStored(vault(masterKey));
            final var vault = new KeyVault(symmetricKeyRepository, asymmetricKeyRepository, Optional.of(masterKey), 2);

            final var exception = assertThrows(IllegalStateException.class, () -> vault.loadPrivateKey(certificateId));

            assertThat(exception.getMessage().contains("version 1"), is(true));
        }

        @Test
        void loadPrivateKey_failsWithoutMasterKey() {
            givenStored(vault(masterKey));

            assertThrows(IllegalStateException.class, () -> vault("").loadPrivateKey(certificateId));
        }

        @Test
        void loadPrivateKey_failsWhenNothingIsStored() {
            given(asymmetricKeyRepository.findById(certificateId)).willReturn(Optional.empty());

            assertThrows(IllegalStateException.class, () -> vault(masterKey).loadPrivateKey(certificateId));
        }

        @Test
        void loadPrivateKey_failsWhenSymmetricKeyIsGone() {
            final var stored = givenStored(vault(masterKey));
            given(symmetricKeyRepository.findById(stored.getSymmetricKeyId())).willReturn(Optional.empty());

            assertThrows(IllegalStateException.class, () -> vault(masterKey).loadPrivateKey(certificateId));
        }

        @Test
        void loadPrivateKey_failsWhenPrivateKeyIsMovedToAnotherCertificate() {
            final var stored = givenStored(vault(masterKey));
            final var otherCertificateId = UUID.randomUUID();
            given(asymmetricKeyRepository.findById(otherCertificateId)).willReturn(Optional.of(new AsymmetricKey()
                    .setCertificateId(otherCertificateId)
                    .setSymmetricKeyId(stored.getSymmetricKeyId())
                    .setEncryptedPrivateKey(stored.getEncryptedPrivateKey())
                    .setCreatedAt(NOW)));

            assertThrows(IllegalStateException.class, () -> vault(masterKey).loadPrivateKey(otherCertificateId));
        }

        @Test
        void loadPrivateKey_failsWhenPointedAtAnotherPrivateKeysSymmetricKey() {
            final var vault = vault(masterKey);
            final var stored = givenStored(vault);
            vault.storePrivateKey(UUID.randomUUID(), keyPair.getPrivate(), NOW);
            final var otherSymmetricKey = insertedSymmetricKeys().getLast();
            given(symmetricKeyRepository.findById(otherSymmetricKey.getId())).willReturn(Optional.of(otherSymmetricKey));
            stored.setSymmetricKeyId(otherSymmetricKey.getId());

            assertThrows(IllegalStateException.class, () -> vault.loadPrivateKey(certificateId));
        }

        @Test
        void loadPrivateKey_failsWhenSymmetricKeyIsMovedToAnotherRow() {
            final var stored = givenStored(vault(masterKey));
            final var original = symmetricKeyRepository.findById(stored.getSymmetricKeyId()).orElseThrow();
            final var moved = new SymmetricKey()
                    .setId(UUID.randomUUID())
                    .setEncryptedKey(original.getEncryptedKey())
                    .setMasterKeyVersion(1)
                    .setCreatedAt(NOW);
            given(symmetricKeyRepository.findById(moved.getId())).willReturn(Optional.of(moved));
            stored.setSymmetricKeyId(moved.getId());

            assertThrows(IllegalStateException.class, () -> vault(masterKey).loadPrivateKey(certificateId));
        }

        /**
         * Stores the test key through {@code vault} and serves the rows it
         * wrote from the mocked repositories.
         */
        private AsymmetricKey givenStored(KeyVault vault) {
            vault.storePrivateKey(certificateId, keyPair.getPrivate(), NOW);
            final var symmetricKey = insertedSymmetricKey();
            final var asymmetricKey = insertedAsymmetricKey();
            given(symmetricKeyRepository.findById(symmetricKey.getId())).willReturn(Optional.of(symmetricKey));
            given(asymmetricKeyRepository.findById(certificateId)).willReturn(Optional.of(asymmetricKey));
            return asymmetricKey;
        }
    }

    @Nested
    class HasPrivateKey {

        @Test
        void hasPrivateKey_whenOneIsStored_isTrueWithoutAMasterKey() {
            given(asymmetricKeyRepository.findById(certificateId)).willReturn(Optional.of(new AsymmetricKey()
                    .setCertificateId(certificateId)
                    .setSymmetricKeyId(UUID.randomUUID())));
            final var vault = new KeyVault(symmetricKeyRepository, asymmetricKeyRepository, Optional.empty(), 1);

            assertThat(vault.hasPrivateKey(certificateId), is(true));
        }

        @Test
        void hasPrivateKey_whenNoneIsStored_isFalse() {
            given(asymmetricKeyRepository.findById(certificateId)).willReturn(Optional.empty());

            assertThat(vault(masterKey).hasPrivateKey(certificateId), is(false));
        }
    }

    @Nested
    class DestroyPrivateKey {

        @Test
        void destroyPrivateKey_deletesThePrivateKeyThenItsSymmetricKey() {
            final var symmetricKeyId = UUID.randomUUID();
            given(asymmetricKeyRepository.findById(certificateId)).willReturn(Optional.of(new AsymmetricKey()
                    .setCertificateId(certificateId)
                    .setSymmetricKeyId(symmetricKeyId)));

            final var destroyed = vault(masterKey).destroyPrivateKey(certificateId);

            assertThat(destroyed, is(true));
            final var order = inOrder(asymmetricKeyRepository, symmetricKeyRepository);
            order.verify(asymmetricKeyRepository).deleteByCertificateId(certificateId);
            order.verify(symmetricKeyRepository).deleteKey(symmetricKeyId);
        }

        @Test
        void destroyPrivateKey_needsNoMasterKey() {
            given(asymmetricKeyRepository.findById(certificateId)).willReturn(Optional.of(new AsymmetricKey()
                    .setCertificateId(certificateId)
                    .setSymmetricKeyId(UUID.randomUUID())));
            final var vault = new KeyVault(symmetricKeyRepository, asymmetricKeyRepository, Optional.empty(), 1);

            assertThat(vault.destroyPrivateKey(certificateId), is(true));
        }

        @Test
        void destroyPrivateKey_whenNoneIsStored_deletesNothing() {
            given(asymmetricKeyRepository.findById(certificateId)).willReturn(Optional.empty());

            final var destroyed = vault(masterKey).destroyPrivateKey(certificateId);

            assertThat(destroyed, is(false));
            then(asymmetricKeyRepository).should(never()).deleteByCertificateId(any());
            then(symmetricKeyRepository).should(never()).deleteKey(any());
        }
    }

    private KeyVault vault(String encodedMasterKey) {
        return new KeyVault(symmetricKeyRepository, asymmetricKeyRepository, Optional.of(encodedMasterKey), 1);
    }

    private SymmetricKey insertedSymmetricKey() {
        return insertedSymmetricKeys().getFirst();
    }

    private List<SymmetricKey> insertedSymmetricKeys() {
        final var captor = ArgumentCaptor.forClass(SymmetricKey.class);
        then(symmetricKeyRepository).should(atLeastOnce()).insert(captor.capture());
        return captor.getAllValues();
    }

    private AsymmetricKey insertedAsymmetricKey() {
        return insertedAsymmetricKeys().getFirst();
    }

    private List<AsymmetricKey> insertedAsymmetricKeys() {
        final var captor = ArgumentCaptor.forClass(AsymmetricKey.class);
        then(asymmetricKeyRepository).should(atLeastOnce()).insert(captor.capture());
        return captor.getAllValues();
    }

    private static String randomMasterKey() {
        return Base64.getEncoder().encodeToString(AesGcm.generateKey().getEncoded());
    }

    private static List<Byte> bytes(byte[] array) {
        final var list = new ArrayList<Byte>(array.length);
        for (final var value : array) {
            list.add(value);
        }
        return list;
    }

    private static boolean keysMatch(PrivateKey privateKey, PublicKey publicKey) throws GeneralSecurityException {
        final var data = "key check".getBytes(StandardCharsets.US_ASCII);
        final var signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(privateKey);
        signer.update(data);
        final var signature = signer.sign();
        final var verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(publicKey);
        verifier.update(data);
        return verifier.verify(signature);
    }
}

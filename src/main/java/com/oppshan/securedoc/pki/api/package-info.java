/**
 * Public interface of the pki module: the only part of
 * {@code com.oppshan.securedoc.pki} the rest of SecureDoc may use.
 *
 * <p>The chain has one trust anchor for the whole platform, the SecureDoc
 * root. Each organization (tenant) gets an intermediate CA signed by that
 * root, and the intermediate signs one leaf per document. The root's and
 * the intermediates' private keys are kept in the database by envelope
 * encryption: a master key from the environment encrypts one symmetric key
 * per private key, which encrypts that private key alone. Leaf keys are
 * never kept.
 *
 * <p>Calls carry only serializable data (UUIDs, strings, byte arrays,
 * {@code Instant}s and the records here), never entities, so the module can
 * later run as its own service behind the same interfaces.
 * {@code PkiModuleBoundaryTest} enforces the boundary.
 *
 * <p>Types here are immutable Java records rather than the app's mutable
 * {@code dto/} POJOs: they are never bound to JSF forms.
 */
package com.oppshan.securedoc.pki.api;

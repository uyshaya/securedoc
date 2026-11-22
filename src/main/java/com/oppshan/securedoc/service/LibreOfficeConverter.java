package com.oppshan.securedoc.service;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Renders a Word {@code .docx} to PDF by shelling out to a headless
 * LibreOffice. LibreOffice is the reference Word renderer, so fidelity on real
 * templates (fonts, images, headers/footers, tables) is high -- the trade-off
 * is an external binary that must be installed on every environment.
 *
 * <p>The binary path is configurable via {@code securedoc.libreoffice.path}
 * (default {@code soffice}, which must be on {@code PATH}). On macOS the cask
 * installs it at
 * {@code /Applications/LibreOffice.app/Contents/MacOS/soffice}; point the
 * property there. Each conversion runs in its own temp directory with a private
 * {@code UserInstallation} profile so concurrent issuances don't collide.
 */
@ApplicationScoped
public class LibreOfficeConverter {

    private final String sofficePath;

    private final int timeoutSeconds;

    private final Logger logger;

    @Inject
    public LibreOfficeConverter(
            @ConfigProperty(name = "securedoc.libreoffice.path", defaultValue = "soffice") String sofficePath,
            @ConfigProperty(name = "securedoc.libreoffice.timeout-seconds", defaultValue = "60") int timeoutSeconds,
            Logger logger) {
        this.sofficePath = sofficePath;
        this.timeoutSeconds = timeoutSeconds;
        this.logger = logger;
    }

    /**
     * Converts {@code docxBytes} to PDF bytes. Throws
     * {@link IllegalStateException} if LibreOffice is missing, times out, or
     * fails -- the caller decides how to surface that (e.g. fall back to the
     * draft PDF) rather than issuing a broken document.
     */
    public byte[] convertToPdf(byte[] docxBytes) {
        Path workDir = null;
        try {
            workDir = Files.createTempDirectory("securedoc-docx2pdf-");
            final var input = workDir.resolve("template.docx");
            Files.write(input, docxBytes);

            runSoffice(workDir, input);

            final var output = workDir.resolve("template.pdf");
            if (!Files.exists(output)) {
                throw new IllegalStateException("LibreOffice produced no PDF for the template");
            }
            return Files.readAllBytes(output);
        } catch (IOException failure) {
            throw new IllegalStateException("Failed to convert docx template to PDF", failure);
        } catch (InterruptedException interruption) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while converting docx template to PDF", interruption);
        } finally {
            deleteQuietly(workDir);
        }
    }

    private void runSoffice(Path workDir, Path input) throws IOException, InterruptedException {
        // A per-conversion profile dir lets several conversions run at once;
        // sharing the default profile makes LibreOffice refuse a second launch.
        final var profileUri = workDir.resolve("profile").toUri().toString();
        final var command = List.of(
                sofficePath,
                "-env:UserInstallation=" + profileUri,
                "--headless",
                "--norestore",
                "--convert-to", "pdf",
                "--outdir", workDir.toString(),
                input.toString());
        logger.debugf("Running LibreOffice: %s", command);

        final var process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .start();
        final var finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            throw new IllegalStateException("LibreOffice conversion timed out after " + timeoutSeconds + "s");
        }
        if (process.exitValue() != 0) {
            final var out = new String(process.getInputStream().readAllBytes());
            throw new IllegalStateException("LibreOffice exited with code " + process.exitValue() + ": " + out);
        }
    }

    private void deleteQuietly(Path directory) {
        if (directory == null) {
            return;
        }
        try (final var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    logger.debugf("Could not delete temp file %s", path);
                }
            });
        } catch (IOException ignored) {
            logger.debugf("Could not clean temp dir %s", directory);
        }
    }
}

package morsebook;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.NoSuchAlgorithmException;

import static java.nio.file.StandardCopyOption.*;
import static java.nio.file.StandardOpenOption.*;

public final class CatalogCache {
    private final Path cached;
    private final CatalogManifest pin;

    public CatalogCache(Path gradleHome, CatalogManifest pin) {
        this.pin = pin;
        cached = gradleHome.resolve("caches/morsebook/catalog").resolve(pin.sha256()).resolve("catalog.pb.gz");
    }

    public void seed(Path source) throws IOException, NoSuchAlgorithmException {
        install(source, cached);
    }

    public void stage(Path destination, boolean offline) throws IOException, NoSuchAlgorithmException {
        // Serialize writers across daemons. FileChannel.lock rejects overlapping locks in one JVM.
        synchronized (CatalogCache.class) {
            Files.createDirectories(cached.getParent());
            try (var channel = FileChannel.open(cached.resolveSibling("catalog.lock"), CREATE, WRITE);
                 var lock = channel.lock()) {
                try {
                    verify(cached);
                } catch (IOException invalid) {
                    if (offline) {
                        throw new IOException("Offline catalog missing or corrupt for " + pin.version()
                                + " (SHA-256 " + pin.sha256() + "). Run :catalog:resolveCatalog without --offline"
                                + " or :catalog:seedCatalogCache -PcatalogFile=/path/to/catalog.pb.gz", invalid);
                    }
                    download();
                }
            }
        }
        install(cached, destination);
    }

    private void download() throws IOException, NoSuchAlgorithmException {
        var connection = (HttpURLConnection) URI.create(pin.url()).toURL().openConnection();
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(60_000);
        try {
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("HTTP " + status);
            try (var input = connection.getInputStream()) {
                install(input, cached);
            }
        } catch (IOException failure) {
            throw new IOException("Could not download verified catalog from " + pin.url()
                    + " (SHA-256 " + pin.sha256() + "): " + failure.getMessage(), failure);
        } finally {
            connection.disconnect();
        }
    }

    private void verify(Path path) throws IOException, NoSuchAlgorithmException {
        try (var input = Files.newInputStream(path)) {
            pin.verify(input);
        }
    }

    private void install(Path source, Path target) throws IOException, NoSuchAlgorithmException {
        try (var input = Files.newInputStream(source)) {
            install(input, target);
        }
    }

    private void install(InputStream input, Path target) throws IOException, NoSuchAlgorithmException {
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), "catalog-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temp)) {
                input.transferTo(output);
            }
            verify(temp);
            Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}

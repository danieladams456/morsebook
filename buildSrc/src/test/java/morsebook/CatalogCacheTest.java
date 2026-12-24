package morsebook;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class CatalogCacheTest {
    @Rule public TemporaryFolder home = new TemporaryFolder();
    private final AtomicInteger requests = new AtomicInteger();
    private final byte[] bytes = {1, 2, 3};
    private volatile byte[] response = bytes;
    private volatile int status = 200;
    private HttpServer server;
    private Path root, staged, cached;
    private CatalogCache cache;
    private String digest;

    @Before public void setup() throws Exception {
        root = home.getRoot().toPath();
        staged = root.resolve("generated/catalog.pb.gz");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/catalog", exchange -> {
            requests.incrementAndGet();
            try (exchange) {
                exchange.sendResponseHeaders(status, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        cached = root.resolve("caches/morsebook/catalog").resolve(digest).resolve("catalog.pb.gz");
        // Only tests construct a pin directly. Repository manifests must use the exact GitHub URL.
        var pin = new CatalogManifest("2026.12.23.1", "http://127.0.0.1:" + server.getAddress().getPort()
                + "/catalog", digest, bytes.length, 1, 2, 1, 1);
        cache = new CatalogCache(root, pin);
    }

    @After public void stop() {
        server.stop(0);
    }

    @Test public void concurrentColdBuildsDownloadOnceAndRepairStagingOffline() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            Path other = root.resolve("other/catalog.pb.gz");
            var first = pool.submit(() -> { cache.stage(staged, false); return null; });
            var second = pool.submit(() -> { cache.stage(other, false); return null; });
            first.get();
            second.get();
            assertArrayEquals(bytes, Files.readAllBytes(other));
        }
        Files.writeString(staged, "tampered");
        cache.stage(staged, true);
        assertArrayEquals(bytes, Files.readAllBytes(staged));
        assertEquals(1, requests.get());
    }

    @Test public void offlineRequiresValidCacheEvenWithStagedFile() throws Exception {
        var missing = assertThrows(IOException.class, () -> cache.stage(staged, true));
        assertTrue(missing.getMessage().contains(digest));
        assertTrue(missing.getMessage().contains("2026.12.23.1"));
        assertTrue(missing.getMessage().contains("seedCatalogCache"));
        Path seed = Files.write(root.resolve("seed"), bytes);
        cache.seed(seed);
        cache.stage(staged, true);
        Files.writeString(cached, "bad");
        assertThrows(IOException.class, () -> cache.stage(staged, true));
        assertEquals(0, requests.get());
        cache.stage(staged, false);
        assertArrayEquals(bytes, Files.readAllBytes(cached));
        assertEquals(1, requests.get());
    }

    @Test public void failedDownloadsAndBadSeedCannotPoisonCache() throws Exception {
        status = 404;
        assertTrue(assertThrows(IOException.class, () -> cache.stage(staged, false)).getMessage().contains("404"));
        status = 200;
        for (byte[] bad : new byte[][] {{1}, {3, 2, 1}, {1, 2, 3, 4}}) {
            response = bad;
            assertThrows(IOException.class, () -> cache.stage(staged, false));
            assertFalse(Files.exists(staged));
            assertFalse(Files.exists(cached));
        }
        response = bytes;
        cache.stage(staged, false);
        Path wrong = Files.writeString(root.resolve("wrong"), "bad");
        assertThrows(IOException.class, () -> cache.seed(wrong));
        cache.stage(staged, true);
        assertArrayEquals(bytes, Files.readAllBytes(cached));
    }

    @Test public void changedPinSelectsOnlyMatchingBytes() throws Exception {
        cache.stage(staged, false);
        var next = new CatalogManifest("2026.12.24.1", "unused", "a".repeat(64), 3, 1, 2, 1, 1);
        var changed = new CatalogCache(root, next);
        assertThrows(IOException.class, () -> changed.stage(staged, true));
        assertThrows(IOException.class, () -> changed.seed(staged));
        assertArrayEquals(bytes, Files.readAllBytes(cached));
    }

    @Test public void manifestIntegerBoundsMatchPython() throws Exception {
        Path fixture = Path.of("../catalog/fixtures/manifest-max.json");
        var pin = CatalogManifest.read(fixture.toFile());
        assertEquals(Integer.MAX_VALUE, pin.compressedBytes());
        assertEquals(Integer.MAX_VALUE, pin.editions());
        Path file = root.resolve("manifest.json");
        for (String value : new String[] {"0", "-1", "true", "2147483648"}) {
            Files.writeString(file, Files.readString(fixture).replaceFirst("2147483647", value));
            assertThrows(IllegalArgumentException.class, () -> CatalogManifest.read(file.toFile()));
        }
    }

    @Test public void rejectsBadSchemaUrlDigestAndCountsBeforeResolution() throws Exception {
        Path file = root.resolve("manifest.json");
        String json = """
            {"schemaVersion":1,"version":"2026.12.23.1","sha256":"%s","compressedBytes":3,
            "url":"https://github.com/danieladams456/morsebook/releases/download/catalog-2026.12.23.1/catalog.pb.gz",
            "entries":1,"editions":2,"providers":{"gutenberg":1,"standardEbooks":1}}
            """.formatted(digest);
        assertEquals(digest, CatalogManifest.read(Files.writeString(file, json).toFile()).sha256());
        for (String invalid : new String[] {"{}", json.replace("Version\":1", "Version\":2"),
                json.replace("catalog-2026", "catalog-2025"), json.replace(digest, "bad"),
                json.replace("editions\":2", "editions\":3")}) {
            Files.writeString(file, invalid);
            assertThrows(IllegalArgumentException.class, () -> CatalogManifest.read(file.toFile()));
        }
    }
}

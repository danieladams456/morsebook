package morsebook;

import groovy.json.JsonSlurper;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

/** The shared Gradle contract for catalog validation, staging, and archive verification. */
public record CatalogManifest(String version, String url, String sha256, long compressedBytes,
                              int entries, int editions, int gutenberg, int standardEbooks) {
    public static CatalogManifest read(File file) {
        if (!(new JsonSlurper().parse(file) instanceof Map<?, ?> pin)
                || !Integer.valueOf(1).equals(pin.get("schemaVersion"))
                || !(pin.get("version") instanceof String version)
                || !version.matches("[0-9]{4}\\.[0-9]{2}\\.[0-9]{2}\\.[1-9][0-9]*")
                || !(pin.get("sha256") instanceof String digest) || !digest.matches("[a-f0-9]{64}")
                || !(pin.get("providers") instanceof Map<?, ?> providers)
                || !providers.keySet().equals(Set.of("gutenberg", "standardEbooks"))) {
            throw new IllegalArgumentException("Invalid or unsupported catalog manifest: " + file);
        }
        LocalDate.parse(version.substring(0, 10).replace('.', '-'));
        String url = "https://github.com/danieladams456/morsebook/releases/download/catalog-" + version + "/catalog.pb.gz";
        int entries = positive(pin, "entries");
        int editions = positive(pin, "editions");
        int pg = positive(providers, "gutenberg");
        int se = positive(providers, "standardEbooks");
        if (!url.equals(pin.get("url")) || entries > editions || (long) pg + se != editions) {
            throw new IllegalArgumentException("Inconsistent catalog URL or counts: " + file);
        }
        return new CatalogManifest(version, url, digest, positive(pin, "compressedBytes"), entries, editions, pg, se);
    }

    private static int positive(Map<?, ?> values, String key) {
        if (values.get(key) instanceof Integer n && n > 0) return n;
        throw new IllegalArgumentException("Expected positive integer for catalog " + key);
    }

    public void verify(InputStream input) throws IOException, NoSuchAlgorithmException {
        var hash = MessageDigest.getInstance("SHA-256");
        long bytes = new DigestInputStream(input, hash).transferTo(OutputStream.nullOutputStream());
        if (bytes != compressedBytes || !HexFormat.of().formatHex(hash.digest()).equals(sha256)) {
            throw new IOException("Catalog length or digest mismatch for " + version + ", expected SHA-256 " + sha256);
        }
    }
}

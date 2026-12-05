package dev.packupdater;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Checks whether modpack updates are available without downloading or modifying any pack files.
 *
 * <p>Reads the remote {@code pack.toml} (and {@code index.toml} only if needed) and compares it
 * against the local installer manifest ({@code packwiz.json} for the forked PackWiz installer, or
 * {@code packupdater-manifest.json} for the in-process engine) plus the presence of cached local
 * files on disk.
 */
public final class UpdateChecker {

    private UpdateChecker() {}

    /** Result of checking whether a modpack update or initial install is available. */
    public record CheckResult(
            boolean updateAvailable, boolean firstInstall, String packName, String packVersion, String reason) {
        public CheckResult(boolean updateAvailable, String packName, String packVersion, String reason) {
            this(updateAvailable, false, packName, packVersion, reason);
        }
    }

    @FunctionalInterface
    interface ResourceFetcher {
        byte[] fetch(String url) throws IOException;
    }

    static ResourceFetcher httpFetcher(HttpClient client) {
        return url -> {
            URI uri = URI.create(url);
            if ("file".equalsIgnoreCase(uri.getScheme())) {
                return Files.readAllBytes(Path.of(uri));
            }
            return OptionalModFilter.fetchBytes(client, url);
        };
    }

    public static CheckResult check(
            Path gameDir, UpdaterConfig config, String packUrl, String side, HttpClient client) throws IOException {
        return check(gameDir, config, packUrl, side, httpFetcher(client));
    }

    static CheckResult check(
            Path gameDir, UpdaterConfig config, String packUrl, String side, ResourceFetcher fetcher)
            throws IOException {
        Path normalizedGameDir = gameDir.toAbsolutePath().normalize();

        byte[] packTomlBytes = fetcher.fetch(packUrl);
        String remotePackSha256 = hashHex("sha256", packTomlBytes);
        String packToml = new String(packTomlBytes, StandardCharsets.UTF_8);

        String packName = topLevelString(packToml, "name", "");
        String packVersion = topLevelString(packToml, "version", "");
        String indexFile = OptionalModFilter.readIndexFile(packToml, "index.toml");
        String indexSection = OptionalModFilter.section(packToml, "index");
        String declaredIndexHash = indexSection != null ? OptionalModFilter.value(indexSection, "hash") : null;
        String declaredIndexFormat = indexSection != null ? OptionalModFilter.value(indexSection, "hash-format") : null;
        if (declaredIndexFormat == null || declaredIndexFormat.isBlank()) {
            declaredIndexFormat = "sha256";
        }

        if (config.engine == UpdaterConfig.Engine.DIRECT) {
            return checkDirectManifest(
                    normalizedGameDir,
                    packUrl,
                    side,
                    indexFile,
                    declaredIndexHash,
                    declaredIndexFormat,
                    fetcher,
                    packName,
                    packVersion);
        }

        return checkPackwizManifest(
                normalizedGameDir,
                config,
                packUrl,
                remotePackSha256,
                indexFile,
                declaredIndexHash,
                declaredIndexFormat,
                fetcher,
                packName,
                packVersion);
    }

    private static CheckResult checkPackwizManifest(
            Path gameDir,
            UpdaterConfig config,
            String packUrl,
            String remotePackSha256,
            String indexFile,
            String declaredIndexHash,
            String declaredIndexFormat,
            ResourceFetcher fetcher,
            String packName,
            String packVersion)
            throws IOException {
        Path manifestPath = gameDir.resolve("packwiz.json");
        if (!Files.isRegularFile(manifestPath)) {
            return new CheckResult(true, true, packName, packVersion, "local packwiz.json manifest is missing");
        }

        Map<String, Object> root;
        try {
            String raw = Files.readString(manifestPath, StandardCharsets.UTF_8);
            Object parsed = JsonParser.parse(raw);
            root = asObject(parsed);
            if (root == null) {
                return new CheckResult(true, packName, packVersion, "local packwiz.json manifest is invalid");
            }
        } catch (IOException | IllegalArgumentException e) {
            return new CheckResult(true, packName, packVersion, "local packwiz.json manifest could not be read");
        }

        String expectedSide = config.serverSide ? "SERVER" : "CLIENT";
        String cachedSide = asString(root.get("cachedSide"));
        if (cachedSide == null || cachedSide.isBlank()) {
            cachedSide = "CLIENT";
        }
        if (!expectedSide.equalsIgnoreCase(cachedSide)) {
            return new CheckResult(true, packName, packVersion, "pack side changed");
        }

        Map<String, Object> cachedFiles = asObject(root.get("cachedFiles"));
        if (cachedFiles != null) {
            for (Map.Entry<String, Object> entry : cachedFiles.entrySet()) {
                Map<String, Object> fileObj = asObject(entry.getValue());
                if (fileObj == null) {
                    continue;
                }
                boolean onlyOtherSide = asBoolean(fileObj.get("onlyOtherSide"), false);
                if (onlyOtherSide) {
                    continue;
                }
                boolean isOptional = asBoolean(fileObj.get("isOptional"), false);
                boolean optionValue = asBoolean(fileObj.get("optionValue"), true);
                if (!isOptional || optionValue) {
                    String cachedLocation = asString(fileObj.get("cachedLocation"));
                    if (cachedLocation == null || cachedLocation.isBlank()) {
                        return new CheckResult(
                                true, packName, packVersion, "missing cached file location for " + entry.getKey());
                    }
                    Path resolved = safe(gameDir, cachedLocation);
                    if (resolved == null || !Files.exists(resolved)) {
                        return new CheckResult(
                                true, packName, packVersion, "missing local file " + cachedLocation);
                    }
                }
            }
        }

        Map<String, Object> packFileHash = asObject(root.get("packFileHash"));
        if (hashMatches(packFileHash, "sha256", remotePackSha256)) {
            return new CheckResult(false, packName, packVersion, "pack.toml hash matches");
        }

        Map<String, Object> indexFileHash = asObject(root.get("indexFileHash"));
        if (indexFileHash != null) {
            String localType = asString(indexFileHash.get("type"));
            String localValue = asString(indexFileHash.get("value"));
            if (localType != null && !localType.isBlank() && localValue != null && !localValue.isBlank()) {
                if (declaredIndexHash != null
                        && !declaredIndexHash.isBlank()
                        && localType.equalsIgnoreCase(declaredIndexFormat)) {
                    if (localValue.trim().equalsIgnoreCase(declaredIndexHash.trim())) {
                        return new CheckResult(false, packName, packVersion, "index.toml hash matches");
                    }
                } else if (isSupportedDigest(localType)) {
                    String indexUrl = URI.create(packUrl).resolve(indexFile).toString();
                    byte[] indexBytes = fetcher.fetch(indexUrl);
                    String actualIndexHash = hashHex(localType, indexBytes);
                    if (localValue.trim().equalsIgnoreCase(actualIndexHash)) {
                        return new CheckResult(false, packName, packVersion, "fetched index.toml hash matches");
                    }
                }
            }
        }

        return new CheckResult(true, packName, packVersion, "remote pack or index hash changed");
    }

    private static CheckResult checkDirectManifest(
            Path gameDir,
            String packUrl,
            String side,
            String indexFile,
            String declaredIndexHash,
            String declaredIndexFormat,
            ResourceFetcher fetcher,
            String packName,
            String packVersion)
            throws IOException {
        Path manifestPath = gameDir.resolve("packupdater-manifest.json");
        if (!Files.isRegularFile(manifestPath)) {
            return new CheckResult(
                    true, true, packName, packVersion, "local packupdater-manifest.json is missing");
        }

        Map<String, Object> root;
        try {
            String raw = Files.readString(manifestPath, StandardCharsets.UTF_8);
            Object parsed = JsonParser.parse(raw);
            root = asObject(parsed);
            if (root == null) {
                return new CheckResult(true, packName, packVersion, "local packupdater-manifest.json is invalid");
            }
        } catch (IOException | IllegalArgumentException e) {
            return new CheckResult(true, packName, packVersion, "local packupdater-manifest.json could not be read");
        }

        String recordedUrl = asString(root.get("packUrl"));
        if (recordedUrl == null || !recordedUrl.equals(packUrl)) {
            return new CheckResult(true, packName, packVersion, "pack URL changed");
        }

        String recordedSide = asString(root.get("side"));
        String expectedSide = side == null || side.isBlank() ? "client" : side;
        if (recordedSide == null || !recordedSide.equalsIgnoreCase(expectedSide)) {
            return new CheckResult(true, packName, packVersion, "pack side changed");
        }

        String recordedIndexHash = asString(root.get("indexHash"));
        if (recordedIndexHash == null || recordedIndexHash.isBlank()) {
            return new CheckResult(true, packName, packVersion, "manifest indexHash is missing");
        }

        String remoteIndexSha256;
        if ("sha256".equalsIgnoreCase(declaredIndexFormat)
                && declaredIndexHash != null
                && !declaredIndexHash.isBlank()) {
            remoteIndexSha256 = declaredIndexHash.trim();
        } else {
            String indexUrl = URI.create(packUrl).resolve(indexFile).toString();
            remoteIndexSha256 = hashHex("sha256", fetcher.fetch(indexUrl));
        }

        if (!recordedIndexHash.trim().equalsIgnoreCase(remoteIndexSha256)) {
            return new CheckResult(true, packName, packVersion, "remote index hash changed");
        }

        List<Object> files = asArray(root.get("files"));
        if (files != null) {
            for (Object item : files) {
                String rel = asString(item);
                if (rel == null || rel.isBlank()) {
                    continue;
                }
                Path resolved = safe(gameDir, rel);
                if (resolved == null || !Files.isRegularFile(resolved)) {
                    return new CheckResult(true, packName, packVersion, "missing local file " + rel);
                }
            }
        }

        return new CheckResult(false, packName, packVersion, "in-process manifest is up to date");
    }

    private static boolean hashMatches(Map<String, Object> hashObj, String expectedFormat, String expectedHex) {
        if (hashObj == null || expectedHex == null || expectedHex.isBlank()) {
            return false;
        }
        String type = asString(hashObj.get("type"));
        String value = asString(hashObj.get("value"));
        if (type == null || value == null) {
            return false;
        }
        return type.equalsIgnoreCase(expectedFormat) && value.trim().equalsIgnoreCase(expectedHex.trim());
    }

    private static boolean isSupportedDigest(String format) {
        if (format == null) {
            return false;
        }
        return switch (format.toLowerCase(Locale.ROOT)) {
            case "sha256", "sha-256", "sha512", "sha-512", "sha1", "sha-1", "md5" -> true;
            default -> false;
        };
    }

    static String hashHex(String format, byte[] data) throws IOException {
        String algorithm = switch (format == null ? "" : format.toLowerCase(Locale.ROOT)) {
            case "sha1", "sha-1" -> "SHA-1";
            case "md5" -> "MD5";
            case "sha512", "sha-512" -> "SHA-512";
            default -> "SHA-256";
        };
        try {
            byte[] digest = MessageDigest.getInstance(algorithm).digest(data);
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                out.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("Hash algorithm unavailable: " + algorithm, e);
        }
    }

    private static Path safe(Path gameDir, String relative) {
        try {
            Path resolved = gameDir.resolve(relative).normalize();
            return resolved.startsWith(gameDir) ? resolved : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    static String topLevelString(String toml, String key, String fallback) {
        for (String raw : toml.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("[")) {
                break;
            }
            int eq = line.indexOf('=');
            if (eq > 0 && line.substring(0, eq).trim().equals(key)) {
                String parsed = parseTomlStringValue(line.substring(eq + 1));
                return parsed.isEmpty() ? fallback : parsed;
            }
        }
        return fallback;
    }

    private static String parseTomlStringValue(String rawValue) {
        String trimmed = rawValue.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        char quote = trimmed.charAt(0);
        if (quote == '"' || quote == '\'') {
            StringBuilder out = new StringBuilder();
            boolean escaping = false;
            for (int i = 1; i < trimmed.length(); i++) {
                char c = trimmed.charAt(i);
                if (quote == '"' && escaping) {
                    out.append(c);
                    escaping = false;
                } else if (quote == '"' && c == '\\') {
                    escaping = true;
                } else if (c == quote) {
                    return out.toString();
                } else {
                    out.append(c);
                }
            }
            return out.toString();
        }
        int comment = trimmed.indexOf('#');
        return (comment >= 0 ? trimmed.substring(0, comment) : trimmed).trim();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object value) {
        return value instanceof Map<?, ?> ? (Map<String, Object>) value : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asArray(Object value) {
        return value instanceof List<?> ? (List<Object>) value : null;
    }

    private static String asString(Object value) {
        return value instanceof String s ? s : null;
    }

    private static boolean asBoolean(Object value, boolean fallback) {
        return value instanceof Boolean b ? b : fallback;
    }

    /** Minimal dependency-free JSON parser supporting objects, arrays, strings, numbers, booleans, and null. */
    static final class JsonParser {
        private final String input;
        private int pos;

        private JsonParser(String input) {
            this.input = input;
        }

        static Object parse(String json) {
            if (json == null) {
                throw new IllegalArgumentException("null JSON");
            }
            JsonParser parser = new JsonParser(json);
            parser.skipWhitespace();
            Object value = parser.readValue();
            parser.skipWhitespace();
            if (parser.pos < parser.input.length()) {
                throw new IllegalArgumentException("Trailing content at index " + parser.pos);
            }
            return value;
        }

        private Object readValue() {
            skipWhitespace();
            if (pos >= input.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            char c = input.charAt(pos);
            return switch (c) {
                case '{' -> readObject();
                case '[' -> readArray();
                case '"' -> readString();
                case 't' -> readLiteral("true", Boolean.TRUE);
                case 'f' -> readLiteral("false", Boolean.FALSE);
                case 'n' -> readLiteral("null", null);
                default -> readNumber();
            };
        }

        private Map<String, Object> readObject() {
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = readString();
                skipWhitespace();
                expect(':');
                Object val = readValue();
                map.put(key, val);
                skipWhitespace();
                if (peek('}')) {
                    pos++;
                    return map;
                }
                expect(',');
            }
        }

        private List<Object> readArray() {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(readValue());
                skipWhitespace();
                if (peek(']')) {
                    pos++;
                    return list;
                }
                expect(',');
            }
        }

        private String readString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < input.length()) {
                char c = input.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= input.length()) {
                        throw new IllegalArgumentException("Unterminated escape");
                    }
                    char esc = input.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > input.length()) {
                                throw new IllegalArgumentException("Invalid unicode escape");
                            }
                            sb.append((char) Integer.parseInt(input.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("Invalid escape \\" + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private Object readLiteral(String literal, Object value) {
            if (!input.startsWith(literal, pos)) {
                throw new IllegalArgumentException("Expected " + literal + " at " + pos);
            }
            pos += literal.length();
            return value;
        }

        private Number readNumber() {
            int start = pos;
            if (peek('-')) {
                pos++;
            }
            while (pos < input.length()) {
                char c = input.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                    pos++;
                } else {
                    break;
                }
            }
            String token = input.substring(start, pos);
            if (token.isEmpty()) {
                throw new IllegalArgumentException("Invalid token at " + start);
            }
            return Double.valueOf(token);
        }

        private void skipWhitespace() {
            while (pos < input.length() && Character.isWhitespace(input.charAt(pos))) {
                pos++;
            }
        }

        private boolean peek(char expected) {
            return pos < input.length() && input.charAt(pos) == expected;
        }

        private void expect(char expected) {
            if (pos >= input.length() || input.charAt(pos) != expected) {
                throw new IllegalArgumentException("Expected '" + expected + "' at " + pos);
            }
            pos++;
        }
    }
}

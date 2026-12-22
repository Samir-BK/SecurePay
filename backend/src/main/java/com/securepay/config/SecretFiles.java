package com.securepay.config;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;

/** Read only explicitly configured secret files; never include contents/paths in diagnostics. */
public final class SecretFiles {
    private SecretFiles() {}
    public static String resolve(String key, Function<String,String> values) {
        String direct = values.apply(key), file = values.apply(key + "_FILE");
        if (file == null || file.isBlank()) {
            if (direct != null && (direct.isBlank() || example(direct)))
                throw new IllegalArgumentException("Invalid or example secret for " + key);
            return direct;
        }
        if (direct != null && !direct.isBlank()) throw new IllegalArgumentException("Choose one secret source for " + key);
        try {
            Path path = Path.of(file);
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 16384)
                throw new IllegalArgumentException();
            byte[] bytes;
            try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) { bytes = stream.readNBytes(16385); }
            if (bytes.length > 16384) throw new IllegalArgumentException();
            String result = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            if (result.endsWith("\r\n")) result = result.substring(0,result.length()-2);
            else if (result.endsWith("\n")) result = result.substring(0,result.length()-1);
            if (result.isBlank() || example(result) || result.contains("\n") || result.contains("\r")) throw new IllegalArgumentException();
            return result;
        } catch (Exception invalid) { throw new IllegalArgumentException("Invalid secret file for " + key); }
    }
    private static boolean example(String value) {
        return value.startsWith("replace_") || java.util.Set.of("changeme","change_me","change-me").contains(value.toLowerCase(java.util.Locale.ROOT));
    }
}

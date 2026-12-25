package com.securepay.dependency;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import net.jpountz.lz4.LZ4Factory;
import org.junit.jupiter.api.Test;
import org.xerial.snappy.Snappy;

class KafkaCompressionCompatibilityTest {
    private static final byte[] PAYLOAD = "{\"eventType\":\"PaymentRequested\",\"amount\":\"12.34\"}"
            .getBytes(StandardCharsets.UTF_8);

    @Test
    void patchedSnappyPreservesKafkaPayloadBytes() throws Exception {
        assertThat(Snappy.uncompress(Snappy.compress(PAYLOAD))).isEqualTo(PAYLOAD);
    }

    @Test
    void patchedLz4PreservesKafkaPayloadBytes() {
        var factory = LZ4Factory.fastestInstance();
        var compressed = factory.fastCompressor().compress(PAYLOAD);
        assertThat(factory.fastDecompressor().decompress(compressed, PAYLOAD.length)).isEqualTo(PAYLOAD);
    }
}

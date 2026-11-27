package io.github.amcp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TpsSamplerTest {
    @Test
    void reportsTwentyTpsForFiftyMillisecondTicks() {
        TpsSampler sampler = new TpsSampler();
        long nanos = 0;
        sampler.tick(nanos);
        for (int i = 0; i < 20; i++) {
            nanos += 50_000_000L;
            sampler.tick(nanos);
        }
        assertEquals(20.0, sampler.tps(), 0.001);
    }
}

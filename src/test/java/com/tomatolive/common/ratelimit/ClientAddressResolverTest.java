package com.tomatolive.common.ratelimit;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ClientAddressResolverTest {

    @Test
    void ignoresForwardedHeaderUnlessImmediatePeerIsTrusted() {
        ClientAddressResolver resolver = new ClientAddressResolver("");

        assertThat(resolver.resolve("203.0.113.8", "198.51.100.99"))
                .isEqualTo("203.0.113.8");
    }

    @Test
    void resolvesClientFromTrustedProxyChainWithoutAcceptingLeftmostSpoof() {
        ClientAddressResolver resolver = new ClientAddressResolver("10.0.0.0/8");

        assertThat(resolver.resolve("10.0.0.5", "198.51.100.99, 203.0.113.8"))
                .isEqualTo("203.0.113.8");
    }
}

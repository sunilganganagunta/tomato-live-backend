package com.tomatolive.common.ratelimit;

import org.springframework.security.web.util.matcher.IpAddressMatcher;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;

final class ClientAddressResolver {

    private final List<IpAddressMatcher> trustedProxies;

    ClientAddressResolver(String trustedProxyCidrs) {
        this.trustedProxies = Arrays.stream(trustedProxyCidrs.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .map(IpAddressMatcher::new)
                .toList();
    }

    String resolve(String remoteAddress, String forwardedFor) {
        if (remoteAddress == null || remoteAddress.isBlank() || !isTrusted(remoteAddress)
                || forwardedFor == null || forwardedFor.isBlank()) {
            return remoteAddress == null || remoteAddress.isBlank() ? "unknown" : remoteAddress;
        }

        String current = remoteAddress;
        String[] forwarded = forwardedFor.split(",");
        for (int i = forwarded.length - 1; i >= 0 && isTrusted(current); i--) {
            String candidate = forwarded[i].trim();
            if (!isIpLiteral(candidate)) {
                break;
            }
            current = candidate;
        }
        return current;
    }

    private boolean isTrusted(String address) {
        return trustedProxies.stream().anyMatch(matcher -> matcher.matches(address));
    }

    private boolean isIpLiteral(String value) {
        if (value.isEmpty() || value.indexOf('%') >= 0
                || !value.matches("[0-9a-fA-F:.]+")
                || (!value.contains(".") && !value.contains(":"))) {
            return false;
        }
        try {
            InetAddress.getByName(value);
            return true;
        } catch (UnknownHostException ex) {
            return false;
        }
    }
}

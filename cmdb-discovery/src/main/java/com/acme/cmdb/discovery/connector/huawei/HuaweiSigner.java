package com.acme.cmdb.discovery.connector.huawei;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Huawei Cloud AK/SK request signing ({@code SDK-HMAC-SHA256}).
 *
 * <p>Implements the documented canonical request:
 * {@code METHOD \n URI \n canonicalQuery \n canonicalHeaders \n signedHeaders \n
 * SHA256(body)}. Only the headers that are actually sent are signed
 * ({@code host;x-sdk-date}); the HTTP client sets {@code Host} automatically.</p>
 *
 * <p>The verb is fixed to {@code GET} on purpose: discovery is a read-only
 * consumer of the cloud API, so this adapter cannot sign a mutating request.</p>
 */
public final class HuaweiSigner {

    private static final DateTimeFormatter SDK_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final String EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private static final String READ_ONLY_METHOD = "GET";

    private HuaweiSigner() {
    }

    public static Map<String, String> headers(URI uri, String accessKey, String secretKey) {
        String date = SDK_DATE.format(ZonedDateTime.now(ZoneOffset.UTC));
        String signedHeaders = "host;x-sdk-date";
        String canonicalHeaders = "host:" + uri.getHost() + "\nx-sdk-date:" + date + "\n";
        String canonicalRequest = READ_ONLY_METHOD + "\n" + uri.getRawPath() + "\n"
                + canonicalQuery(uri.getRawQuery()) + "\n" + canonicalHeaders + "\n"
                + signedHeaders + "\n" + EMPTY_SHA256;
        String stringToSign = "SDK-HMAC-SHA256\n" + date + "\n"
                + sha256Hex(canonicalRequest);
        String signature = hmacSha256Hex(secretKey, stringToSign);
        String authorization = "SDK-HMAC-SHA256 Access=" + accessKey
                + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Sdk-Date", date);
        headers.put("Authorization", authorization);
        return headers;
    }

    private static String canonicalQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return "";
        }
        List<String[]> pairs = new ArrayList<>();
        for (String part : rawQuery.split("&")) {
            if (part.isBlank()) {
                continue;
            }
            int equals = part.indexOf('=');
            if (equals < 0) {
                pairs.add(new String[]{part, ""});
            } else {
                pairs.add(new String[]{part.substring(0, equals), part.substring(equals + 1)});
            }
        }
        pairs.sort((left, right) -> {
            int byKey = left[0].compareTo(right[0]);
            return byKey != 0 ? byKey : left[1].compareTo(right[1]);
        });
        StringBuilder builder = new StringBuilder();
        for (String[] pair : pairs) {
            if (builder.length() > 0) {
                builder.append('&');
            }
            builder.append(pair[0]).append('=').append(pair[1]);
        }
        return builder.toString();
    }

    private static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String hmacSha256Hex(String key, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(
                    mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }
}
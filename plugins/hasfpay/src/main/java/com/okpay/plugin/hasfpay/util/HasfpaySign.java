package com.okpay.plugin.hasfpay.util;

import com.okpay.plugin.sdk.PaymentUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * HA四方签名：参数名升序、空值跳过，拼 {@code k=v&...&key=商户密钥}，MD5 大写。
 *
 * <p>签名排除 {@code attach/param/sign}；JSON 数字按 PHP 字符串化规则参与签名（{@code 100.0 -> 100}）。</p>
 */
public final class HasfpaySign {

    private static final Set<String> EXCLUDED = Set.of("sign", "attach", "param");


    private HasfpaySign() {}

    public static String sign(Map<String, ?> params, String key) {
        var sorted = new TreeMap<String, String>();
        for (var entry : params.entrySet()) {
            if (EXCLUDED.contains(entry.getKey())) continue;
            var value = phpText(entry.getValue());
            if (value.isEmpty()) continue;
            sorted.put(entry.getKey(), value);
        }
        var content = new StringBuilder();
        for (var entry : sorted.entrySet()) {
            if (!content.isEmpty()) content.append('&');
            content.append(entry.getKey()).append('=').append(entry.getValue());
        }
        if (!content.isEmpty()) content.append('&');
        content.append("key=").append(key);
        return md5(content.toString()).toUpperCase(Locale.ROOT);
    }

    public static boolean verify(Map<String, String> params, String key) {
        var sig = params.get("sign");
        return sig != null && !sig.isBlank() && sig.equalsIgnoreCase(sign(params, key));
    }

    public static Map<String, Object> parseObject(String json) {
        return PaymentUtils.parseJsonObject(json);
    }

    public static Map<String, String> textMap(Map<String, Object> raw) {
        return PaymentUtils.phpTextMap(raw);
    }

    public static String phpText(Object value) {
        return PaymentUtils.phpText(value);
    }

    static String md5(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("MD5 计算失败", e);
        }
    }
}

package com.okpay.plugin.ezfpay1.util;

import com.okpay.plugin.sdk.PaymentUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * 易支付1 签名：去 sign、空值跳过、参数名升序拼 {@code k=v&...}，
 * 末尾直接拼 {@code &Secret}，MD5 小写。
 */
public final class Ezfpay1Sign {


    private Ezfpay1Sign() {}

    public static String sign(Map<String, String> params, String secret) {
        var sorted = new TreeMap<String, String>();
        for (var entry : params.entrySet()) {
            if ("sign".equals(entry.getKey())) continue;
            var value = entry.getValue();
            if (value == null || value.isEmpty()) continue;
            sorted.put(entry.getKey(), value);
        }
        var content = new StringBuilder();
        for (var entry : sorted.entrySet()) {
            if (!content.isEmpty()) content.append('&');
            content.append(entry.getKey()).append('=').append(entry.getValue());
        }
        content.append('&').append(secret);
        return md5(content.toString());
    }

    public static boolean verify(Map<String, String> params, String secret) {
        var sig = params.get("sign");
        return sig != null && !sig.isBlank() && sig.equalsIgnoreCase(sign(params, secret));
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

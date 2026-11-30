package com.okpay.plugin.ezfpay2.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * 易支付2 签名：排除 {@code sign/sign_type}、空值跳过、参数名升序拼
 * {@code k=v&...}，末尾直接拼商户密钥，MD5 小写。
 */
public final class Ezfpay2Sign {

    private Ezfpay2Sign() {}

    public static String sign(Map<String, String> params, String key) {
        var sorted = new TreeMap<String, String>();
        for (var entry : params.entrySet()) {
            if ("sign".equals(entry.getKey()) || "sign_type".equals(entry.getKey())) continue;
            var value = entry.getValue();
            if (value == null || value.isEmpty()) continue;
            sorted.put(entry.getKey(), value);
        }
        var content = new StringBuilder();
        for (var entry : sorted.entrySet()) {
            if (!content.isEmpty()) content.append('&');
            content.append(entry.getKey()).append('=').append(entry.getValue());
        }
        content.append(key);
        return md5(content.toString());
    }

    public static boolean verify(Map<String, String> params, String key) {
        var sig = params.get("sign");
        return sig != null && !sig.isBlank() && sig.equalsIgnoreCase(sign(params, key));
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

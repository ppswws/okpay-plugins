package com.okpay.plugin.xxsfpay.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

/**
 * XXPay MD5 签名：参数名升序、跳过空值，拼接 {@code k=v&...&key=密钥} 后取 MD5。
 *
 * <p>请求签名大写；通知/响应验签不区分大小写。</p>
 */
public final class XxsfpaySign {

    private XxsfpaySign() {}

    public static String sign(Map<String, String> params, String key) {
        var keys = new ArrayList<>(params.keySet());
        Collections.sort(keys);
        var sb = new StringBuilder();
        for (var k : keys) {
            if ("sign".equals(k)) continue;
            var v = params.get(k);
            if (v == null || v.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append('&');
            sb.append(k).append('=').append(v);
        }
        if (!sb.isEmpty()) sb.append('&');
        sb.append("key=").append(key);
        return md5(sb.toString());
    }

    public static String signUpper(Map<String, String> params, String key) {
        return sign(params, key).toUpperCase(Locale.ROOT);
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

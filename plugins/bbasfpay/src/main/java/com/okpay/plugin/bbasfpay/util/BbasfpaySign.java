package com.okpay.plugin.bbasfpay.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * BBA 四方 MD5 签名：参数名升序、空值跳过，拼接 {@code k=v&...&key=密钥} 后取 MD5 大写。
 *
 * <p>签名排除 {@code pay_md5sign/pay_productname/pay_ip/attach/sign}。</p>
 */
public final class BbasfpaySign {

    private static final Set<String> EXCLUDED =
            Set.of("pay_md5sign", "pay_productname", "pay_ip", "attach", "sign");

    private BbasfpaySign() {}

    public static String sign(Map<String, String> params, String key) {
        var keys = new ArrayList<>(params.keySet());
        Collections.sort(keys);
        var sb = new StringBuilder();
        for (var k : keys) {
            if (EXCLUDED.contains(k)) continue;
            var v = params.get(k);
            if (v == null || v.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append('&');
            sb.append(k).append('=').append(v);
        }
        if (!sb.isEmpty()) sb.append('&');
        sb.append("key=").append(key);
        return md5(sb.toString()).toUpperCase(Locale.ROOT);
    }

    /** 通知签名字段为 {@code sign}（以最新文档为准）。 */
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

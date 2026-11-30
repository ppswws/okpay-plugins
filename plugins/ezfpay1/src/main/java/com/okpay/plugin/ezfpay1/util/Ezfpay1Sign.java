package com.okpay.plugin.ezfpay1.util;

import com.okpay.plugin.sdk.ExpectedFailureException;
import com.okpay.plugin.sdk.HttpHelper;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 易支付1 签名：去 sign、空值跳过、参数名升序拼 {@code k=v&...}，
 * 末尾直接拼 {@code &Secret}，MD5 小写。
 */
public final class Ezfpay1Sign {

    private static final JsonMapper NUM_MAPPER = HttpHelper.MAPPER.rebuild()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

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

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String json) {
        if (json == null || json.isBlank()) throw new ExpectedFailureException("空 JSON");
        try {
            return (Map<String, Object>) NUM_MAPPER.readValue(json, Map.class);
        } catch (Exception e) {
            throw new ExpectedFailureException("JSON 解析失败", e);
        }
    }

    public static Map<String, String> textMap(Map<String, Object> raw) {
        var map = new LinkedHashMap<String, String>();
        if (raw != null) raw.forEach((k, v) -> map.put(k, phpText(v)));
        return map;
    }

    public static String phpText(Object value) {
        if (value == null) return "";
        if (value instanceof BigDecimal decimal) {
            return decimal.stripTrailingZeros().toPlainString();
        }
        if (value instanceof Double || value instanceof Float) {
            return BigDecimal.valueOf(((Number) value).doubleValue())
                    .stripTrailingZeros().toPlainString();
        }
        if (value instanceof Boolean bool) return bool ? "1" : "";
        return String.valueOf(value);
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

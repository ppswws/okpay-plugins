package com.okpay.plugin.okpay.util;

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
 * OK支付签名：参数名升序、空值跳过，拼 {@code k=v&...&key=商户密钥}，MD5 小写。
 *
 * <p>JSON 数字按 PHP 字符串化规则参与签名（{@code 100.0 -> 100}）。</p>
 */
public final class OkpaySign {

    private static final JsonMapper NUM_MAPPER = HttpHelper.MAPPER.rebuild()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private OkpaySign() {}

    public static String sign(Map<String, ?> params, String key) {
        var sorted = new TreeMap<String, String>();
        for (var entry : params.entrySet()) {
            if ("sign".equals(entry.getKey())) continue;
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
        return md5(content.toString());
    }

    public static boolean verify(Map<String, String> params, String key) {
        var sig = params.get("sign");
        return sig != null && !sig.isBlank() && sig.equalsIgnoreCase(sign(params, key));
    }

    public static boolean verifySignature(String signature, Map<String, String> params, String key) {
        return signature != null && !signature.isBlank()
                && signature.equalsIgnoreCase(sign(params, key));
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
        // OKPay 源客户端验签时布尔值按 'true'/'false' 字符串化（OkpayClient::verifyNotify）。
        if (value instanceof Boolean bool) return bool ? "true" : "false";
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

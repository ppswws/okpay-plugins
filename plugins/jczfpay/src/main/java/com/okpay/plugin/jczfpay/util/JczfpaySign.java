package com.okpay.plugin.jczfpay.util;

import com.okpay.plugin.sdk.ExpectedFailureException;
import com.okpay.plugin.sdk.HttpHelper;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * 金蟾签名：去 sign、过滤空值与 "0"、参数名升序、URL 编码拼接后整体 URL 解码，
 * 追加 {@code &key=密钥}，MD5 小写。
 *
 * <p>JSON 中的数字按 PHP 字符串化规则格式化（{@code 100.0 -> 100}），避免验签漂移。</p>
 */
public final class JczfpaySign {

    private static final JsonMapper NUM_MAPPER = HttpHelper.MAPPER.rebuild()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private JczfpaySign() {}

    public static String sign(Map<String, String> params, String key) {
        var sorted = new TreeMap<String, String>();
        for (var entry : params.entrySet()) {
            if ("sign".equals(entry.getKey())) continue;
            var value = entry.getValue();
            if (value == null || value.isEmpty() || "0".equals(value)) continue;
            sorted.put(entry.getKey(), value);
        }
        var encoded = new StringBuilder();
        for (var entry : sorted.entrySet()) {
            if (!encoded.isEmpty()) encoded.append('&');
            encoded.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        var raw = URLDecoder.decode(encoded + "&key=" + key, StandardCharsets.UTF_8);
        return md5(raw);
    }

    public static boolean verify(Map<String, String> params, String key) {
        var sig = params.get("sign");
        return sig != null && !sig.isBlank() && sig.equalsIgnoreCase(sign(params, key));
    }

    /** JSON → Map（数值按 PHP 字符串化规则转字符串）；解析失败抛异常。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String json) {
        if (json == null || json.isBlank()) throw new ExpectedFailureException("空 JSON");
        try {
            return (Map<String, Object>) NUM_MAPPER.readValue(json, Map.class);
        } catch (Exception e) {
            throw new ExpectedFailureException("JSON 解析失败", e);
        }
    }

    /** Map → Map&lt;String,String&gt;（PHP 字符串化）。 */
    public static Map<String, String> textMap(Map<String, Object> raw) {
        var map = new LinkedHashMap<String, String>();
        if (raw != null) raw.forEach((k, v) -> map.put(k, phpText(v)));
        return map;
    }

    /** PHP 风格字符串化：BigDecimal 去掉无意义尾零，布尔 true→"1"、false→""。 */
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

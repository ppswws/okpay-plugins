package com.okpay.plugin.okpay.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("OkpaySign 签名")
class OkpaySignTest {

    @Test
    @DisplayName("升序、空值跳过、追加 key，MD5 小写")
    void signMatchesFixedVector() {
        var params = new LinkedHashMap<String, Object>();
        params.put("merchantId", "M1");
        params.put("productId", "1");
        params.put("outTradeNo", "T1");
        params.put("amount", 100);
        params.put("empty", "");

        assertThat(OkpaySign.sign(params, "K"))
                .isEqualTo("d91ffb4d8675c8fb2bf30d794b59518e");
    }

    @Test
    @DisplayName("JSON 数字按 PHP 规则格式化：100.0 → 100")
    void jsonNumberUsesPhpString() {
        assertThat(OkpaySign.phpText(new java.math.BigDecimal("100.0"))).isEqualTo("100");
        assertThat(OkpaySign.phpText(100L)).isEqualTo("100");
        assertThat(OkpaySign.phpText("100.00")).isEqualTo("100.00");
    }

    @Test
    @DisplayName("布尔值按源客户端验签口径输出 true/false")
    void booleanUsesSourceVerifyString() {
        assertThat(OkpaySign.phpText(true)).isEqualTo("true");
        assertThat(OkpaySign.phpText(false)).isEqualTo("false");
    }
}

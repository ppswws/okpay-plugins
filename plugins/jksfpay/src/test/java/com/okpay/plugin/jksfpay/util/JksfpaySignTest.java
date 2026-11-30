package com.okpay.plugin.jksfpay.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("JksfpaySign 签名")
class JksfpaySignTest {

    @Test
    @DisplayName("升序、空值跳过、追加 key，MD5 小写")
    void signMatchesFixedVector() {
        var params = new LinkedHashMap<String, Object>();
        params.put("productId", "901");
        params.put("outTradeNo", "T1");
        params.put("mchId", "M1");
        params.put("amount", 100);

        assertThat(JksfpaySign.sign(params, "K"))
                .isEqualTo("c9f39ff049e09d5940917f38d0fd363a");
    }

    @Test
    @DisplayName("JSON 数字按 PHP 规则格式化：100.0 → 100")
    void jsonNumberUsesPhpString() {
        assertThat(JksfpaySign.phpText(new java.math.BigDecimal("100.0"))).isEqualTo("100");
        assertThat(JksfpaySign.phpText(100L)).isEqualTo("100");
        assertThat(JksfpaySign.phpText("100.00")).isEqualTo("100.00");
    }
}

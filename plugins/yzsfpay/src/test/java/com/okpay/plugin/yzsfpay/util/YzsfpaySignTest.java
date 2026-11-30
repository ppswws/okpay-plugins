package com.okpay.plugin.yzsfpay.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("YzsfpaySign 签名")
class YzsfpaySignTest {

    @Test
    @DisplayName("升序、空值跳过、追加 key，MD5 大写")
    void signMatchesFixedVector() {
        var params = new LinkedHashMap<String, Object>();
        params.put("mchNo", "M1");
        params.put("mchOrderNo", "T1");
        params.put("productId", "1000");
        params.put("amount", 100);

        assertThat(YzsfpaySign.sign(params, "K"))
                .isEqualTo("CD8E29AE9D7F1A0E6CC577791636E444");
    }

    @Test
    @DisplayName("JSON 数字按 PHP 规则格式化：100.0 → 100")
    void jsonNumberUsesPhpString() {
        assertThat(YzsfpaySign.phpText(new java.math.BigDecimal("100.0"))).isEqualTo("100");
        assertThat(YzsfpaySign.phpText(100L)).isEqualTo("100");
        assertThat(YzsfpaySign.phpText("100.00")).isEqualTo("100.00");
    }
}

package com.okpay.plugin.qtsfpay.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("QtsfpaySign 签名")
class QtsfpaySignTest {

    @Test
    @DisplayName("升序、空值跳过、追加 key，MD5 小写")
    void signMatchesFixedVector() {
        var params = new LinkedHashMap<String, Object>();
        params.put("wayCode", "901");
        params.put("outTradeNo", "T1");
        params.put("mchId", "M1");
        params.put("amount", 100);

        assertThat(QtsfpaySign.sign(params, "K"))
                .isEqualTo("a7f912ca8c779ac3cfb1de73da6c46e0");
    }

    @Test
    @DisplayName("JSON 数字按 PHP 规则格式化：100.0 → 100")
    void jsonNumberUsesPhpString() {
        assertThat(QtsfpaySign.phpText(new java.math.BigDecimal("100.0"))).isEqualTo("100");
        assertThat(QtsfpaySign.phpText(100L)).isEqualTo("100");
        assertThat(QtsfpaySign.phpText("100.00")).isEqualTo("100.00");
    }
}

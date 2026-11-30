package com.okpay.plugin.yyzfpay.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("YyzfpaySign 签名")
class YyzfpaySignTest {

    @Test
    @DisplayName("升序、空值跳过、追加 key，MD5 大写")
    void signMatchesFixedVector() {
        var params = new LinkedHashMap<String, Object>();
        params.put("mch_id", "M1");
        params.put("channel_code", "C1");
        params.put("out_no", "T1");
        params.put("amount", 100);

        assertThat(YyzfpaySign.sign(params, "K"))
                .isEqualTo("129BE8BD40D5E5A0A73BE89A6184A404");
    }

    @Test
    @DisplayName("JSON 数字按 PHP 规则格式化：100.0 → 100")
    void jsonNumberUsesPhpString() {
        assertThat(YyzfpaySign.phpText(new java.math.BigDecimal("100.0"))).isEqualTo("100");
        assertThat(YyzfpaySign.phpText(100L)).isEqualTo("100");
        assertThat(YyzfpaySign.phpText("100.00")).isEqualTo("100.00");
    }
}

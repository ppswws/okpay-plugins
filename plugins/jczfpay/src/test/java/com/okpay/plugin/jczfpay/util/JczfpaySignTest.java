package com.okpay.plugin.jczfpay.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("JczfpaySign 签名")
class JczfpaySignTest {

    @Test
    @DisplayName("升序、空值与 0 跳过、追加 key，MD5 小写")
    void signMatchesFixedVector() {
        var params = new LinkedHashMap<String, String>();
        params.put("orderno", "T1");
        params.put("mno", "M1");
        params.put("empty", "");
        params.put("zero", "0");

        assertThat(JczfpaySign.sign(params, "K"))
                .isEqualTo("24a968835e27318f7481b40f319892c0");
    }

    @Test
    @DisplayName("URL 值先编码后整体解码，签名串使用原始值")
    void signDecodesUrlEncodedValues() {
        var params = new LinkedHashMap<String, String>();
        params.put("mno", "M1");
        params.put("orderno", "T1");
        params.put("async_notify_url", "https://n.example.com/pay/notify/T1");

        assertThat(JczfpaySign.sign(params, "K"))
                .isEqualTo("46e398d21c1a7c3d553fa1ea81be2b1e");
    }

    @Test
    @DisplayName("JSON 数字按 PHP 规则格式化：100.0 → 100")
    void jsonNumberUsesPhpString() {
        assertThat(JczfpaySign.phpText(new java.math.BigDecimal("100.0"))).isEqualTo("100");
        assertThat(JczfpaySign.phpText("100.00")).isEqualTo("100.00");
        assertThat(JczfpaySign.phpText(1)).isEqualTo("1");
    }
}

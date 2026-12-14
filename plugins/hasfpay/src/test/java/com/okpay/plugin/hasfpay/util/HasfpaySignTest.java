package com.okpay.plugin.hasfpay.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("HasfpaySign 签名")
class HasfpaySignTest {

    @Test
    @DisplayName("升序、空值跳过、追加 key，MD5 大写")
    void signMatchesFixedVector() {
        var params = new LinkedHashMap<String, Object>();
        params.put("productCode", "P1");
        params.put("outTradeId", "T1");
        params.put("merchantId", "M1");
        params.put("amount", "100.00");

        assertThat(HasfpaySign.sign(params, "K"))
                .isEqualTo("8BD28DCB01AAF15E370F5A13D695C44E");
    }

    @Test
    @DisplayName("排除 attach/param/sign，空值跳过")
    void signExcludesAttachParamSignAndEmpty() {
        var params = new LinkedHashMap<String, Object>();
        params.put("productCode", "P1");
        params.put("outTradeId", "T1");
        params.put("merchantId", "M1");
        params.put("amount", "100.00");
        params.put("attach", "{\"rawurl\":\"0\"}");
        params.put("param", "extra");
        params.put("sign", "BAD");
        params.put("ip", "");

        assertThat(HasfpaySign.sign(params, "K"))
                .isEqualTo("8BD28DCB01AAF15E370F5A13D695C44E");
    }

    @Test
    @DisplayName("验签：大小写兼容，缺失/错误签名拒绝")
    void verifyChecksSignature() {
        var params = new LinkedHashMap<String, String>();
        params.put("orderId", "U1");
        params.put("orderStatus", "1");
        params.put("outTradeId", "T1");
        params.put("amount", "1.00");
        params.put("sign", HasfpaySign.sign(params, "K"));

        assertThat(HasfpaySign.verify(params, "K")).isTrue();
        assertThat(HasfpaySign.verify(params, "OTHER")).isFalse();
        params.remove("sign");
        assertThat(HasfpaySign.verify(params, "K")).isFalse();
    }

    @Test
    @DisplayName("JSON 数字按 PHP 规则格式化：100.0 → 100")
    void jsonNumberUsesPhpString() {
        assertThat(HasfpaySign.phpText(new java.math.BigDecimal("100.0"))).isEqualTo("100");
        assertThat(HasfpaySign.phpText(100L)).isEqualTo("100");
        assertThat(HasfpaySign.phpText("100.00")).isEqualTo("100.00");
    }
}

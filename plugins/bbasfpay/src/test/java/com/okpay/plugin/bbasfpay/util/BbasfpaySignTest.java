package com.okpay.plugin.bbasfpay.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("BbasfpaySign 签名")
class BbasfpaySignTest {

    @Test
    @DisplayName("升序拼接、排除商品名/IP/attach，MD5 大写")
    void signMatchesFixedVector() {
        var params = new LinkedHashMap<String, String>();
        params.put("pay_orderid", "T1");
        params.put("pay_memberid", "M1");
        params.put("pay_amount", "1.00");
        params.put("pay_productname", "商品");
        params.put("pay_ip", "1.2.3.4");

        assertThat(BbasfpaySign.sign(params, "K"))
                .isEqualTo("7B04EE038C943CE07F0CDF4EB5F26BC2");
    }

    @Test
    @DisplayName("验签兼容大小写，sign 不参与签名")
    void verifyIgnoresCase() {
        var params = new LinkedHashMap<String, String>();
        params.put("pay_orderid", "T1");
        params.put("pay_memberid", "M1");
        params.put("pay_amount", "1.00");
        params.put("sign", "7b04ee038c943ce07f0cdf4eb5f26bc2");

        assertThat(BbasfpaySign.verify(params, "K")).isTrue();
    }
}

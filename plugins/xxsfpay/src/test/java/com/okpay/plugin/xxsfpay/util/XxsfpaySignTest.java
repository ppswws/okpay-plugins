package com.okpay.plugin.xxsfpay.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("XxsfpaySign 签名")
class XxsfpaySignTest {

    @Test
    @DisplayName("参数升序、空值跳过、末尾拼 key，MD5 大写")
    void signMatchesFixedVector() {
        var params = new LinkedHashMap<String, String>();
        params.put("mchOrderNo", "T1");
        params.put("mchId", "M1");
        params.put("amount", "100");
        params.put("empty", "");

        assertThat(XxsfpaySign.signUpper(params, "K"))
                .isEqualTo("F56FC5F1292AA7320077BCAD497F36AC");
    }

    @Test
    @DisplayName("验签不区分大小写，sign 自身不参与签名")
    void verifyIgnoresCaseAndSelf() {
        var params = new LinkedHashMap<String, String>();
        params.put("mchId", "M1");
        params.put("mchOrderNo", "T1");
        params.put("amount", "100");
        params.put("sign", "f56fc5f1292aa7320077bcad497f36ac");

        assertThat(XxsfpaySign.verify(params, "K")).isTrue();
        params.put("sign", "bad");
        assertThat(XxsfpaySign.verify(params, "K")).isFalse();
    }
}

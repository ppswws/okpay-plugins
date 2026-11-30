package com.okpay.plugin.ezfpay2.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Ezfpay2Sign 签名")
class Ezfpay2SignTest {

    @Test
    @DisplayName("升序、排除 sign_type、末尾直接拼密钥，MD5 小写")
    void signMatchesFixedVector() {
        var params = new LinkedHashMap<String, String>();
        params.put("pid", "M1");
        params.put("type", "alipay");
        params.put("out_trade_no", "T1");
        params.put("money", "1.00");
        params.put("sign_type", "MD5");

        assertThat(Ezfpay2Sign.sign(params, "K"))
                .isEqualTo("4ee219d3234e43d1d5aaf3b7bae5d4ea");
    }

    @Test
    @DisplayName("验签不区分大小写")
    void verifyIgnoresCase() {
        var params = new LinkedHashMap<String, String>();
        params.put("pid", "M1");
        params.put("type", "alipay");
        params.put("out_trade_no", "T1");
        params.put("money", "1.00");
        params.put("sign_type", "MD5");
        params.put("sign", "4EE219D3234E43D1D5AAF3B7BAE5D4EA");

        assertThat(Ezfpay2Sign.verify(params, "K")).isTrue();
    }
}

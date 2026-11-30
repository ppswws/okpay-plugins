package com.okpay.plugin.ezfpay1.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Ezfpay1Sign 签名")
class Ezfpay1SignTest {

    @Test
    @DisplayName("文档示例签名向量：升序、末尾 &Secret、MD5 小写")
    void signMatchesDocVector() {
        var params = new LinkedHashMap<String, String>();
        params.put("mid", "M200002");
        params.put("merOrderTid", "2310140101445119");
        params.put("money", "100.00");
        params.put("channelCode", "3333");
        params.put("notifyUrl", "https://localhost:44311");

        assertThat(Ezfpay1Sign.sign(params, "ca06ddfb84a8676887510849c2b1e829"))
                .isEqualTo("57155bd85be1d83a082bb2cd1621cbf5");
    }

    @Test
    @DisplayName("验签不区分大小写，sign 不参与签名")
    void verifyIgnoresCase() {
        var params = new LinkedHashMap<String, String>();
        params.put("mid", "M200002");
        params.put("merOrderTid", "2310140101445119");
        params.put("money", "100.00");
        params.put("channelCode", "3333");
        params.put("notifyUrl", "https://localhost:44311");
        params.put("sign", "57155BD85BE1D83A082BB2CD1621CBF5");

        assertThat(Ezfpay1Sign.verify(params, "ca06ddfb84a8676887510849c2b1e829")).isTrue();
    }
}

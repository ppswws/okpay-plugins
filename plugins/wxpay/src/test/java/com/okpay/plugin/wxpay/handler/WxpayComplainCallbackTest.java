package com.okpay.plugin.wxpay.handler;

import com.okpay.plugin.model.ChannelConfig;
import com.okpay.plugin.sdk.RsaKeys;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 投诉回调失败应答必须带可区分的固定原因与状态：
 * verify_failed→403、decrypt_failed→400、config_error/callback_error→500。
 */
@DisplayName("微信投诉回调失败分类")
class WxpayComplainCallbackTest {

    private static final String MCH_ID = "1900006891";
    private static final String CERT_SERIAL = "5157F09EFDC096DE15EBE81A47057A7232F1B8E1";
    private static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";
    private static final String PUB_KEY_ID = "PUB_KEY_ID_001";

    private static KeyPair kp;

    @BeforeAll
    static void setUp() throws Exception {
        var kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        kp = kpg.generateKeyPair();
    }

    @Test
    @DisplayName("签名探测流量（WECHATPAY/SIGNTEST）→ 按普通验签失败拒绝，不做特殊处理")
    void signatureProbeRejectedAsNormalVerifyFailure() {
        var headers = new LinkedHashMap<String, String>();
        headers.put("Wechatpay-Timestamp", String.valueOf(System.currentTimeMillis() / 1000));
        headers.put("Wechatpay-Nonce", "nonce");
        headers.put("Wechatpay-Serial", PUB_KEY_ID);
        headers.put("Wechatpay-Signature", "WECHATPAY/SIGNTEST/abc");

        var result = new WxpayComplainCore().parseCallback(
                cfg(), headers, "{}".getBytes(StandardCharsets.UTF_8));

        assertThat(result.getAckStatus()).isEqualTo(403);
        assertThat(result.getAckContent()).contains("\"message\":\"verify_failed\"");
        assertThat(result.getSource()).isNull();
        assertThat(result.getComplaintId()).isNull();
    }

    @Test
    @DisplayName("真实回调验签失败 → 403 verify_failed")
    void verifyFailureGetsVerifyReason() {
        var headers = new LinkedHashMap<String, String>();
        headers.put("Wechatpay-Timestamp", String.valueOf(System.currentTimeMillis() / 1000));
        headers.put("Wechatpay-Nonce", "nonce");
        headers.put("Wechatpay-Serial", PUB_KEY_ID);
        headers.put("Wechatpay-Signature", "aW52YWxpZA==");

        var result = new WxpayComplainCore().parseCallback(
                cfg(), headers, "{}".getBytes(StandardCharsets.UTF_8));

        assertThat(result.getAckStatus()).isEqualTo(403);
        assertThat(result.getAckContent()).contains("\"message\":\"verify_failed\"");
        assertThat(result.getSource()).isNull();
    }

    @Test
    @DisplayName("验签通过但报文无法解密 → 400 decrypt_failed")
    void decryptFailureGetsDecryptReason() throws Exception {
        var body = "{\"resource\":{\"algorithm\":\"AEAD_AES_256_GCM\",\"nonce\":\"123456789012\","
                + "\"associated_data\":\"\",\"ciphertext\":\"not-a-valid-ciphertext\"}}";

        var result = new WxpayComplainCore().parseCallback(
                cfg(), signedHeaders(body), body.getBytes(StandardCharsets.UTF_8));

        assertThat(result.getAckStatus()).isEqualTo(400);
        assertThat(result.getAckContent()).contains("\"message\":\"decrypt_failed\"");
    }

    @Test
    @DisplayName("插件配置缺失 → 500 config_error（我方故障，不是上游签名问题）")
    void configFailureGetsServerReason() {
        var result = new WxpayComplainCore().parseCallback(
                ChannelConfig.builder().build(), Map.of(), new byte[0]);

        assertThat(result.getAckStatus()).isEqualTo(500);
        assertThat(result.getAckContent()).contains("\"message\":\"config_error\"");
    }

    private static ChannelConfig cfg() {
        var extras = new LinkedHashMap<String, String>();
        extras.put("privateKey", pem("PRIVATE KEY", kp.getPrivate().getEncoded()));
        extras.put("appkey", CERT_SERIAL);
        extras.put("appsecret", API_V3_KEY);
        extras.put("authMode", "public_key");
        extras.put("publickeyid", PUB_KEY_ID);
        extras.put("wxpay_public_key", pem("PUBLIC KEY", kp.getPublic().getEncoded()));
        return ChannelConfig.builder()
                .appMchId(MCH_ID).appKey(CERT_SERIAL).appSecret(API_V3_KEY)
                .extras(extras).build();
    }

    /** 用测试私钥按微信 v3 规则签名，让请求通过验签、进入后续解密/解析阶段。 */
    private static Map<String, String> signedHeaders(String body) throws Exception {
        var timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        var nonce = "nonce";
        var signature = RsaKeys.sign(timestamp + "\n" + nonce + "\n" + body + "\n", kp.getPrivate());
        return Map.of("Wechatpay-Timestamp", timestamp, "Wechatpay-Nonce", nonce,
                "Wechatpay-Serial", PUB_KEY_ID, "Wechatpay-Signature", signature);
    }

    private static String pem(String header, byte[] der) {
        var b64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8)).encodeToString(der);
        return "-----BEGIN " + header + "-----\n" + b64 + "\n-----END " + header + "-----";
    }
}

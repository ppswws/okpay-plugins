package com.okpay.plugin.bbasfpay.util;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.sdk.ChannelConfig;
import com.okpay.plugin.sdk.ChannelConfigSupport;
import lombok.Data;

/**
 * BBA 四方通道配置 — 字段名与渠道协议一致。
 */
@Data
public class BbasfpayConfig implements ChannelConfig {

    @JsonProperty("apiUrl") private String apiUrl;
    @JsonProperty("memberId") private String memberId;
    @JsonProperty("secretKey") private String secretKey;
    @JsonProperty("bankCode") private String bankCode;

    private transient String siteDomain;
    private transient String notifyDomain;
    private transient String goodsName;

    public static BbasfpayConfig from(InvokeContext ctx) {
        var cfg = ChannelConfigSupport.from(ctx, BbasfpayConfig.class,
                "通道配置不完整（缺少 apiUrl/memberId/secretKey/bankCode）",
                c -> blank(c.apiUrl) || blank(c.memberId) || blank(c.secretKey) || blank(c.bankCode));
        cfg.apiUrl = cfg.apiUrl.trim().replaceAll("/+$", "");
        cfg.memberId = cfg.memberId.trim();
        cfg.secretKey = cfg.secretKey.trim();
        cfg.bankCode = cfg.bankCode.trim();
        return cfg;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}

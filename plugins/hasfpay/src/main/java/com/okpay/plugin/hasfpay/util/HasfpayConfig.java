package com.okpay.plugin.hasfpay.util;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.sdk.ChannelConfig;
import com.okpay.plugin.sdk.ChannelConfigSupport;
import lombok.Data;

/**
 * HA四方通道配置 — 字段名与渠道协议一致。
 */
@Data
public class HasfpayConfig implements ChannelConfig {

    @JsonProperty("apiUrl") private String apiUrl;
    @JsonProperty("merchantId") private String merchantId;
    @JsonProperty("secretKey") private String secretKey;
    @JsonProperty("productCode") private String productCode;

    private transient String siteDomain;
    private transient String notifyDomain;
    private transient String goodsName;

    public static HasfpayConfig from(InvokeContext ctx) {
        var cfg = ChannelConfigSupport.from(ctx, HasfpayConfig.class,
                "通道配置不完整（缺少 apiUrl/merchantId/secretKey/productCode）",
                c -> blank(c.apiUrl) || blank(c.merchantId) || blank(c.secretKey) || blank(c.productCode));
        cfg.apiUrl = cfg.apiUrl.trim().replaceAll("/+$", "");
        cfg.merchantId = cfg.merchantId.trim();
        cfg.secretKey = cfg.secretKey.trim();
        cfg.productCode = cfg.productCode.trim();
        return cfg;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}

package com.okpay.plugin.yyzfpay.util;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.sdk.ChannelConfig;
import com.okpay.plugin.sdk.ChannelConfigSupport;
import lombok.Data;

/**
 * 雨燕支付通道配置 — 字段名与渠道协议一致。
 */
@Data
public class YyzfpayConfig implements ChannelConfig {

    @JsonProperty("apiUrl") private String apiUrl;
    @JsonProperty("mchId") private String mchId;
    @JsonProperty("secretKey") private String secretKey;
    @JsonProperty("channelCode") private String channelCode;

    private transient String siteDomain;
    private transient String notifyDomain;
    private transient String goodsName;

    public static YyzfpayConfig from(InvokeContext ctx) {
        var cfg = ChannelConfigSupport.from(ctx, YyzfpayConfig.class,
                "通道配置不完整（缺少 apiUrl/mchId/secretKey/channelCode）",
                c -> blank(c.apiUrl) || blank(c.mchId) || blank(c.secretKey) || blank(c.channelCode));
        cfg.apiUrl = cfg.apiUrl.trim().replaceAll("/+$", "");
        cfg.mchId = cfg.mchId.trim();
        cfg.secretKey = cfg.secretKey.trim();
        cfg.channelCode = cfg.channelCode.trim();
        return cfg;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}

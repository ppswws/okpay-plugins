package com.okpay.plugin.ezfpay1.util;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.sdk.ChannelConfig;
import com.okpay.plugin.sdk.ChannelConfigSupport;
import lombok.Data;

/**
 * 易支付1 通道配置 — 字段名与渠道协议一致。
 */
@Data
public class Ezfpay1Config implements ChannelConfig {

    @JsonProperty("apiUrl") private String apiUrl;
    @JsonProperty("mid") private String mid;
    @JsonProperty("secretKey") private String secretKey;
    @JsonProperty("channelCode") private String channelCode;

    private transient String siteDomain;
    private transient String notifyDomain;
    private transient String goodsName;

    public static Ezfpay1Config from(InvokeContext ctx) {
        var cfg = ChannelConfigSupport.from(ctx, Ezfpay1Config.class,
                "通道配置不完整（缺少 apiUrl/mid/secretKey/channelCode）",
                c -> blank(c.apiUrl) || blank(c.mid) || blank(c.secretKey) || blank(c.channelCode));
        cfg.apiUrl = cfg.apiUrl.trim().replaceAll("/+$", "");
        cfg.mid = cfg.mid.trim();
        cfg.secretKey = cfg.secretKey.trim();
        cfg.channelCode = cfg.channelCode.trim();
        return cfg;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}

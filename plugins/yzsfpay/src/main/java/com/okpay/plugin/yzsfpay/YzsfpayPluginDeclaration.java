package com.okpay.plugin.yzsfpay;

import com.okpay.plugin.model.InputField;
import com.okpay.plugin.model.PluginDeclaration;

import java.util.List;
import java.util.Map;

/**
 * 亚洲四方插件声明。
 */
final class YzsfpayPluginDeclaration {

    private YzsfpayPluginDeclaration() {}

    static PluginDeclaration declaration() {
        return PluginDeclaration.builder()
                .id("yzsfpay").name("亚洲四方").link("")
                .payinMethods(List.of("alipay", "wxpay", "bank"))
                .config(PluginDeclaration.Config.builder()
                        .fields(Map.ofEntries(
                                Map.entry("apiUrl", InputField.builder().name("接口地址").type("input")
                                        .note("接口根地址，必须以 http:// 或 https:// 开头").required(true).build()),
                                Map.entry("mchNo", InputField.builder().name("商户号").type("input").required(true).build()),
                                Map.entry("secretKey", InputField.builder().name("商户密钥").type("input").required(true).build()),
                                Map.entry("productId", InputField.builder().name("产品ID").type("input")
                                        .note("渠道提供的产品 ID").required(true).build())
                        ))
                        .note("支持支付宝、微信、云闪付。")
                        .build())
                .build();
    }
}

package com.okpay.plugin.xxsfpay;

import com.okpay.plugin.model.InputField;
import com.okpay.plugin.model.PluginDeclaration;

import java.util.List;
import java.util.Map;

/**
 * XXPay 插件声明。
 */
final class XxsfpayPluginDeclaration {

    private XxsfpayPluginDeclaration() {}

    static PluginDeclaration declaration() {
        return PluginDeclaration.builder()
                .id("xxsfpay").name("XXPay四方").link("")
                .payinMethods(List.of("alipay", "wxpay", "bank"))
                .config(PluginDeclaration.Config.builder()
                        .fields(Map.ofEntries(
                                Map.entry("apiUrl", InputField.builder().name("接口地址").type("input")
                                        .note("XXPay 接口根地址，必须以 http:// 或 https:// 开头").required(true).build()),
                                Map.entry("mchId", InputField.builder().name("商户号").type("input").required(true).build()),
                                Map.entry("secretKey", InputField.builder().name("商户密钥").type("input").required(true).build()),
                                Map.entry("productId", InputField.builder().name("支付产品ID").type("input")
                                        .note("用于指定支付渠道的产品编号").required(true).build()),
                                Map.entry("appId", InputField.builder().name("应用ID").type("input")
                                        .note("部分通道需要填写，留空则不下发").build())
                        ))
                        .note("支持支付宝、微信、云闪付。")
                        .build())
                .build();
    }
}

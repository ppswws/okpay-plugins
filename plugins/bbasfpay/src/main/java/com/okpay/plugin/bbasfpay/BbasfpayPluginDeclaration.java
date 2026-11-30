package com.okpay.plugin.bbasfpay;

import com.okpay.plugin.model.InputField;
import com.okpay.plugin.model.PluginDeclaration;

import java.util.List;
import java.util.Map;

/**
 * BBA 四方插件声明。
 */
final class BbasfpayPluginDeclaration {

    private BbasfpayPluginDeclaration() {}

    static PluginDeclaration declaration() {
        return PluginDeclaration.builder()
                .id("bbasfpay").name("BBA四方").link("")
                .payinMethods(List.of("alipay", "wxpay", "bank"))
                .config(PluginDeclaration.Config.builder()
                        .fields(Map.ofEntries(
                                Map.entry("apiUrl", InputField.builder().name("接口地址").type("input")
                                        .note("BBA 接口根地址，必须以 http:// 或 https:// 开头").required(true).build()),
                                Map.entry("memberId", InputField.builder().name("商户号").type("input").required(true).build()),
                                Map.entry("secretKey", InputField.builder().name("商户密钥").type("input").required(true).build()),
                                Map.entry("bankCode", InputField.builder().name("通道编码").type("input")
                                        .note("渠道提供的支付编码").required(true).build())
                        ))
                        .note("支持支付宝、微信、云闪付。")
                        .build())
                .build();
    }
}

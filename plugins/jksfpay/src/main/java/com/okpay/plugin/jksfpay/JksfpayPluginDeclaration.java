package com.okpay.plugin.jksfpay;

import com.okpay.plugin.model.InputField;
import com.okpay.plugin.model.PluginDeclaration;

import java.util.List;
import java.util.Map;

/**
 * 金科四方插件声明。
 */
final class JksfpayPluginDeclaration {

    private JksfpayPluginDeclaration() {}

    static PluginDeclaration declaration() {
        return PluginDeclaration.builder()
                .id("jksfpay").name("金科四方").link("")
                .payinMethods(List.of("alipay", "wxpay", "bank"))
                .config(PluginDeclaration.Config.builder()
                        .fields(Map.ofEntries(
                                Map.entry("apiUrl", InputField.builder().name("接口地址").type("input")
                                        .note("接口根地址，必须以 http:// 或 https:// 开头").required(true).build()),
                                Map.entry("mchId", InputField.builder().name("商户号").type("input").required(true).build()),
                                Map.entry("secretKey", InputField.builder().name("商户密钥").type("input").required(true).build()),
                                Map.entry("productId", InputField.builder().name("通道类型").type("input")
                                        .note("渠道提供的通道类型，填写数字，如 901").required(true).build())
                        ))
                        .note("支持支付宝、微信、云闪付。")
                        .build())
                .build();
    }
}

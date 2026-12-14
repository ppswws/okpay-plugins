package com.okpay.plugin.hasfpay;

import com.okpay.plugin.PluginDescriptorValidator;
import com.okpay.plugin.enums.BizType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("hasfpay 插件声明契约")
class HasfpayPluginDeclarationTest {

    @Test
    @DisplayName("descriptor 通过统一校验器，能力与声明一致")
    void metadataPassesValidator() {
        var plugin = new HasfpayPlugin();
        var descriptor = plugin.descriptor();

        assertThat(PluginDescriptorValidator.validate("hasfpay", descriptor)).isEmpty();
        assertThat(descriptor.getDeclaration().getName()).isEqualTo("HA四方");
        assertThat(descriptor.getCapabilities().getCreateMethods())
                .containsExactlyInAnyOrder("alipay", "wxpay", "bank");
        assertThat(descriptor.getCapabilities().getQueryBizTypes()).contains(BizType.T_PAY);
        assertThat(descriptor.getCapabilities().getNotifyFuncs()).contains("notify");
        assertThat(descriptor.getDeclaration().getConfig().getFields().keySet())
                .containsExactlyInAnyOrder("apiUrl", "merchantId", "secretKey", "productCode");
        assertThat(descriptor.getDeclaration().getConfig().getFields().get("productCode").isRequired())
                .isTrue();
    }
}

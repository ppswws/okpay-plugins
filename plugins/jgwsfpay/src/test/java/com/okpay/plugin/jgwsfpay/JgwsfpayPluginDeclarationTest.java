package com.okpay.plugin.jgwsfpay;

import com.okpay.plugin.PluginDescriptorValidator;
import com.okpay.plugin.enums.BizType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("jgwsfpay 插件声明契约")
class JgwsfpayPluginDeclarationTest {

    @Test
    @DisplayName("descriptor 通过统一校验器，能力与声明一致")
    void metadataPassesValidator() {
        var plugin = new JgwsfpayPlugin();
        var descriptor = plugin.descriptor();

        assertThat(PluginDescriptorValidator.validate("jgwsfpay", descriptor)).isEmpty();
        assertThat(descriptor.getCapabilities().getCreateMethods())
                .containsExactlyInAnyOrder("alipay", "wxpay", "bank");
        assertThat(descriptor.getCapabilities().getQueryBizTypes()).contains(BizType.T_PAY);
    }
}

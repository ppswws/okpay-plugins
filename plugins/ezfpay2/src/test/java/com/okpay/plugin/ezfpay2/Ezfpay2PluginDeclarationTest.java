package com.okpay.plugin.ezfpay2;

import com.okpay.plugin.PluginDescriptorValidator;
import com.okpay.plugin.enums.BizType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ezfpay2 插件声明契约")
class Ezfpay2PluginDeclarationTest {

    @Test
    @DisplayName("descriptor 通过统一校验器，只支持支付宝/微信")
    void metadataPassesValidator() {
        var plugin = new Ezfpay2Plugin();
        var descriptor = plugin.descriptor();

        assertThat(PluginDescriptorValidator.validate("ezfpay2", descriptor)).isEmpty();
        assertThat(descriptor.getCapabilities().getCreateMethods())
                .containsExactlyInAnyOrder("alipay", "wxpay");
        assertThat(descriptor.getCapabilities().getQueryBizTypes()).contains(BizType.T_PAY);
        assertThat(descriptor.getDeclaration().getPayinMethods()).doesNotContain("bank");
    }
}

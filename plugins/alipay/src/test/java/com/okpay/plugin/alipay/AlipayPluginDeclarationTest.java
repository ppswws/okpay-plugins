package com.okpay.plugin.alipay;

import com.okpay.plugin.PaymentChannel;
import com.okpay.plugin.PluginDescriptorValidator;
import com.okpay.plugin.enums.BizType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * alipay 插件声明契约测试 — payment 启动加载与 manager 上传共用同一校验器。
 */
@DisplayName("alipay 插件声明契约测试")
class AlipayPluginDeclarationTest {

    @Test
    @DisplayName("descriptor 通过统一校验器")
    void metadataPassesValidator() {
        assertThat(PluginDescriptorValidator.validate("alipay", new AlipayPlugin().descriptor())).isEmpty();
    }

    @Test
    @DisplayName("能力由注册表派生：支付宝下单、收银台/小程序入口、两个通知、退款/打款提交、四类查询")
    void capabilitiesDerivedFromHandlers() {
        var d = new AlipayPlugin().descriptor();

        assertThat(d.getDeclaration().getPayinMethods()).containsExactly("alipay");
        assertThat(d.getCapabilities().getCreateMethods()).containsExactly("alipay");
        assertThat(d.getCapabilities().getPageFuncs())
                .containsExactly(PaymentChannel.CASHIER_FUNC, PaymentChannel.MINI_PAY_FUNC);
        assertThat(d.getCapabilities().getNotifyFuncs()).containsExactlyInAnyOrder("notify", "refundnotify");
        assertThat(d.getCapabilities().getSubmitBizTypes())
                .containsExactlyInAnyOrder(BizType.T_REF, BizType.T_XFER);
        assertThat(d.getCapabilities().getQueryBizTypes())
                .containsExactlyInAnyOrder(BizType.T_PAY, BizType.T_REF, BizType.T_XFER, BizType.T_BAL);
    }

    @Test
    @DisplayName("强制获取用户标识开关：字段注册 + 三个支付模式窗口均可见")
    void forceIdentitySwitchDeclared() {
        var declaration = new AlipayPlugin().descriptor().getDeclaration();

        assertThat(declaration.getConfig().field("force_identity")).isNotNull();
        assertThat(declaration.getConfig().getModes().get("direct").getFields())
                .contains("force_identity");
        assertThat(declaration.getConfig().getModes().get("isv").getFields())
                .contains("force_identity");
        assertThat(declaration.getConfig().getModes().get("zhifutong").getFields())
                .contains("force_identity");
    }

    @Test
    @DisplayName("支付宝支付方式声明包含经营收款单(8)")
    void receiptOptionDeclared() {
        var field = new AlipayPlugin().descriptor().getDeclaration().getConfig().field("biztype_alipay");
        assertThat(field.getOptions()).containsEntry("8", "经营收款单");
    }

    @Test
    @DisplayName("指定收款账号 UID：字段注册 + 仅直连模式可见")
    void sellerIdFieldDeclaredForDirectOnly() {
        var config = new AlipayPlugin().descriptor().getDeclaration().getConfig();

        assertThat(config.field("seller_id")).isNotNull();
        assertThat(config.getModes().get("direct").getFields()).contains("seller_id");
        assertThat(config.getModes().get("isv").getFields()).doesNotContain("seller_id");
        assertThat(config.getModes().get("zhifutong").getFields()).doesNotContain("seller_id");
    }
}

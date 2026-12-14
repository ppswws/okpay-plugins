package com.okpay.plugin.hasfpay;

import com.okpay.plugin.AbstractPaymentChannel;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.hasfpay.handler.HasfpayHandler;
import org.pf4j.Extension;

/**
 * HA四方通道插件。
 */
@Extension
public class HasfpayPlugin extends AbstractPaymentChannel {

    private final HasfpayHandler handler = new HasfpayHandler();

    public HasfpayPlugin() {
        super(HasfpayPluginDeclaration.declaration());
        onCreate("alipay", handler::alipay);
        onCreate("wxpay", handler::wxpay);
        onCreate("bank", handler::bank);
        onNotify("notify", handler::notify);
        onQuery(BizType.T_PAY, handler::query);
    }
}

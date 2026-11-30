package com.okpay.plugin.qtsfpay;

import com.okpay.plugin.AbstractPaymentChannel;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.qtsfpay.handler.QtsfpayHandler;
import org.pf4j.Extension;

/**
 * 七天四方通道插件。
 */
@Extension
public class QtsfpayPlugin extends AbstractPaymentChannel {

    private final QtsfpayHandler handler = new QtsfpayHandler();

    public QtsfpayPlugin() {
        super(QtsfpayPluginDeclaration.declaration());
        onCreate("alipay", handler::alipay);
        onCreate("wxpay", handler::wxpay);
        onCreate("bank", handler::bank);
        onNotify("notify", handler::notify);
        onQuery(BizType.T_PAY, handler::query);
    }
}

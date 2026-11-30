package com.okpay.plugin.xxsfpay;

import com.okpay.plugin.AbstractPaymentChannel;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.xxsfpay.handler.XxsfpayHandler;
import org.pf4j.Extension;

/**
 * XXPay 四方通道插件。
 */
@Extension
public class XxsfpayPlugin extends AbstractPaymentChannel {

    private final XxsfpayHandler handler = new XxsfpayHandler();

    public XxsfpayPlugin() {
        super(XxsfpayPluginDeclaration.declaration());
        onCreate("alipay", handler::alipay);
        onCreate("wxpay", handler::wxpay);
        onCreate("bank", handler::bank);
        onNotify("notify", handler::notify);
        onQuery(BizType.T_PAY, handler::query);
    }
}

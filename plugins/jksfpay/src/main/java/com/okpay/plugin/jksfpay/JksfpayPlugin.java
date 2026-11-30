package com.okpay.plugin.jksfpay;

import com.okpay.plugin.AbstractPaymentChannel;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.jksfpay.handler.JksfpayHandler;
import org.pf4j.Extension;

/**
 * 金科四方通道插件。
 */
@Extension
public class JksfpayPlugin extends AbstractPaymentChannel {

    private final JksfpayHandler handler = new JksfpayHandler();

    public JksfpayPlugin() {
        super(JksfpayPluginDeclaration.declaration());
        onCreate("alipay", handler::alipay);
        onCreate("wxpay", handler::wxpay);
        onCreate("bank", handler::bank);
        onNotify("notify", handler::notify);
        onQuery(BizType.T_PAY, handler::query);
    }
}

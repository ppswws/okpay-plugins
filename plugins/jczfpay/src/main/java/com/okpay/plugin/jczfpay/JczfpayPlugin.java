package com.okpay.plugin.jczfpay;

import com.okpay.plugin.AbstractPaymentChannel;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.jczfpay.handler.JczfpayHandler;
import org.pf4j.Extension;

/**
 * 金蟾支付通道插件。
 */
@Extension
public class JczfpayPlugin extends AbstractPaymentChannel {

    private final JczfpayHandler handler = new JczfpayHandler();

    public JczfpayPlugin() {
        super(JczfpayPluginDeclaration.declaration());
        onCreate("alipay", handler::alipay);
        onCreate("wxpay", handler::wxpay);
        onNotify("notify", handler::notify);
        onQuery(BizType.T_PAY, handler::query);
    }
}

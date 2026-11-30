package com.okpay.plugin.ezfpay1;

import com.okpay.plugin.AbstractPaymentChannel;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.ezfpay1.handler.Ezfpay1Handler;
import org.pf4j.Extension;

/**
 * 易支付1 通道插件。
 */
@Extension
public class Ezfpay1Plugin extends AbstractPaymentChannel {

    private final Ezfpay1Handler handler = new Ezfpay1Handler();

    public Ezfpay1Plugin() {
        super(Ezfpay1PluginDeclaration.declaration());
        onCreate("alipay", handler::alipay);
        onCreate("wxpay", handler::wxpay);
        onNotify("notify", handler::notify);
        onQuery(BizType.T_PAY, handler::query);
    }
}

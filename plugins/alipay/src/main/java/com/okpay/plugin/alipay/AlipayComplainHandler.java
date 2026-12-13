package com.okpay.plugin.alipay;

import com.okpay.plugin.ComplaintHandler;
import com.okpay.plugin.ComplaintTimelineSupport;
import com.okpay.plugin.alipay.handler.AlipayComplainCore;
import com.okpay.plugin.model.ComplaintRecord;
import com.okpay.plugin.model.ComplaintRef;
import com.okpay.plugin.model.ComplaintSource;
import org.pf4j.Extension;

import java.util.List;

/**
 * 支付宝投诉处理扩展 — 与支付扩展（{@link AlipayPlugin}）同 jar。
 *
 * <p>一个插件 jar 同时提供 PaymentChannel + ComplaintHandler 两种扩展，
 * 宿主按扩展类型分别路由（支付通道 / 投诉应用）。投诉的 kind、配置模式与认证维度
 * 由支付插件 {@code descriptor()} 中的 {@code complaint} 声明，本类只提供操作实现。</p>
 */
@Extension
public class AlipayComplainHandler extends AlipayComplainCore
        implements ComplaintHandler, ComplaintTimelineSupport {

    /** 支付宝两套投诉体系的上游详情都没有退款事件；RiskGO 还缺回复历史。 */
    @Override
    public ComplaintRecord composeTimeline(ComplaintRecord record,
                                           List<ComplaintRecord.MessageRecord> localMessages,
                                           List<ComplaintRecord.MessageRecord> refundMessages) {
        return mergeLocalMessages(record, localMessages, refundMessages);
    }

    /** 商家回复：仅 RiskGO 上游不回显；交易投诉回复走 reply_detail_infos。 */
    @Override
    public boolean persistReplyLocally(ComplaintRef ref) {
        return ComplaintSource.ALIPAY_RISK.equals(ref.source());
    }

    /** 完成留言：两套体系的上游详情都不保证回显，统一本地留痕为商家回复。 */
    @Override
    public boolean persistFinishReplyLocally(ComplaintRef ref) {
        return ComplaintSource.ALIPAY_RISK.equals(ref.source())
                || ComplaintSource.ALIPAY_TRADE.equals(ref.source());
    }
}

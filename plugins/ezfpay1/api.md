# 易支付1 接口（源 ezhifu）

来源：`epay-fork/plugins/ezhifu`。

插件配置字段：`apiUrl`（接口根地址）、`mid`（商户号）、`secretKey`（商户密钥）、`channelCode`（通道编码）。

## 1. 协议

- 请求：`application/x-www-form-urlencoded`，POST
- 响应：JSON，UTF-8
- 签名：去 `sign`、空值跳过、参数名升序拼 `k=v&...`，末尾直接拼 `&Secret`（无 `key=`），MD5 小写
- 通知：JSON（兼容表单）

## 2. 下单

`POST {apiUrl}/api/services/app/Api_PayOrder/CreateOrderPay`

| 字段 | 必填 | 说明 |
|---|---|---|
| mid | 是 | 商户号 |
| merOrderTid | 是 | 平台订单号 |
| money | 是 | 金额，单位元，最多两位小数 |
| channelCode | 是 | 通道编码 |
| notifyUrl | 是 | 异步通知地址 |
| returnUrl | 否 | 同步跳转地址（源 PHP 遗漏，插件按文档下发并参与签名） |
| sign | 是 | 见 §1 |

响应：`status=0` 成功，`result.payUrl` 支付地址；`status=1` 失败，`errMsg` 为原因。

## 3. 查单

`POST {apiUrl}/api/services/app/Api_PayOrder/QueryPayOrder`

请求：`mid`、`merOrderTid`、`sign`。

响应：`status=0` 且 `result.payOrderStatus=1` 为支付成功；`result.merOrderTid` 商户单号、`result.money`（元）、`result.tid` 平台单号。`payOrderStatus`：0 待处理、1 成功、2 失败、3 异常、4 超时关闭。

## 4. 异步通知

JSON：`merOrderTid`、`tid`、`money`（元）、`status=1`、`sign`，可能带 `rate`/`ratecommion`。

处理：验签 → `status=1` → 单号匹配 → 金额（元）匹配 → 服务器二次查单 → 完成订单 → 应答 `success`。

## 5. 与源实现的差异

- 不启用 bank（仅 alipay/wxpay）。
- 强制二次查单。
- 业务成功但缺支付地址按结果未知（S_WAIT）处理。

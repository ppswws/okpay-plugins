# 雨燕支付接口（源 yyzfpay）

来源：`epay-fork/plugins/yuyanpay` 与渠道接口文档。

插件配置字段：`apiUrl`（接口根地址）、`mchId`（商户 ID）、`secretKey`（商户密钥）、`channelCode`（通道编码）。

## 1. 协议

- 下单/查单：POST JSON，`Content-Type: application/json`
- 通知：POST `application/x-www-form-urlencoded`
- 签名：参数名升序、空值跳过，拼 `k=v&...&key=商户密钥`，MD5 大写

## 2. 下单

`POST {apiUrl}/api/trade/create`

请求：`mch_id/channel_code/out_no/amount(分)/notify_url/return_url/subject/sign`。

响应：`code=200` 成功；`data.pay_url` 支付地址；失败看 `message`/`msg`。

## 3. 查单

`POST {apiUrl}/api/trade/query`

请求：`mch_id/out_no/sign`。

响应：`code=200` 且 `data.status=Paid` 为支付成功；`data.trade_no` 平台单号、`data.out_no` 商户单号、`data.amount`（分）。

> 本批新增插件统一策略：**响应一律不验签**（无论是否返回 `data.sign`）；异步通知必须验签。

## 4. 异步通知

POST 表单：`mch_id/trade_no/out_no/amount(分)/status=Paid/pay_time/sign`。

处理：验签 → `status=Paid` → 单号匹配 → 金额（分）匹配 → 服务器二次查单 → 完成订单 → 应答 `SUCCESS`。

## 5. 与源实现的差异

- 不启用 bank（仅 alipay/wxpay）。
- 强制二次查单。
- 本批新增插件统一策略：响应一律不验签；异步通知必须验签。
- JSON 数字按 PHP 规则参与通知验签（`100.0 → 100`）。
- 业务成功但缺支付地址按结果未知（S_WAIT）处理。

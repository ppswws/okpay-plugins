# BBA 四方接口（源 spkjpay）

来源：`epay-fork/plugins/spkjpay`。

插件配置字段：`apiUrl`（接口根地址）、`memberId`（商户号）、`secretKey`（商户密钥）、`bankCode`（通道编码）。

## 1. 协议

- 请求：`application/x-www-form-urlencoded`，POST
- 响应：JSON，UTF-8
- 签名：参数名 ASCII 升序，空值跳过，拼 `k=v&...&key=商户密钥`，MD5 大写
- 签名排除字段：`pay_md5sign`、`pay_productname`、`pay_ip`、`attach`、`sign`

## 2. 下单

`POST {appurl}/Pay_Index.html`

| 字段 | 必填 | 说明 |
|---|---|---|
| pay_memberid | 是 | 商户号 |
| pay_bankcode | 是 | 通道编码（源 `appmchid`） |
| pay_notifyurl | 是 | 异步通知地址 |
| pay_callbackurl | 是 | 同步跳转地址 |
| pay_orderid | 是 | 平台订单号 |
| pay_amount | 是 | 金额，单位元，两位小数 |
| pay_productname | 是 | 商品名（不参与签名） |
| pay_applydate | 是 | `yyyy-MM-dd HH:mm:ss` |
| pay_ip | 是 | 用户 IP（不参与签名） |
| pay_md5sign | 是 | 签名 |

响应：`status=1` 成功；优先 `h5_url`，其次 `pay_url`；失败看 `msg`。

## 3. 查单

`POST {appurl}/Pay_Trade_query.html`

请求：`pay_memberid`、`pay_orderid`、`pay_md5sign`。

响应：`returncode=00` 且 `trade_state=SUCCESS` 为支付成功；`orderid` 商户单号、`amount`（元）、`transaction_id` 渠道单号。

> 本批新增插件统一策略：**响应一律不验签**（无论是否返回 sign）；异步通知必须验签。

## 4. 异步通知

POST 表单：`memberid`、`orderid`、`amount`（元）、`transaction_id`、`datetime`、`returncode`、`attach`、`sign`。

处理：验签 → `returncode=00` → 单号匹配 → 金额（元）匹配 → 服务器二次查单 → 完成订单 → 应答 `OK`。

## 5. 与源实现的差异

- 业务成功但缺少支付地址按结果未知（S_WAIT）处理。
- 强制二次查单；文档未说明查单响应是否必有 `sign`，本插件响应不验签；异步通知必须验签，签名字段为 `sign`。
- 买家标识取通知的 `channelUser`（若有），不使用 `attach`（商户透传字段）。

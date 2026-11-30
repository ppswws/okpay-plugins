# 易支付2 接口（源 xepay）

来源：`epay-fork/plugins/xepay`。

插件配置字段：`apiUrl`（接口根地址）、`pid`（商户 ID）、`secretKey`（商户密钥）、`gatewayCode`（网关代码 type）。

## 1. 协议

- 请求：`application/x-www-form-urlencoded`，下单 POST、查单/通知 GET
- 响应：JSON，UTF-8
- 签名：排除 `sign`/`sign_type`、空值跳过、参数名升序拼 `k=v&...`，末尾直接拼 `KEY`（无分隔符），MD5 小写

## 2. 下单

`POST {apiUrl}/submit`

> 这是**服务器下单接口**（类似 epay 的 `mapi.php`），返回 JSON 中的收银台地址；不是 epay 的浏览器表单提交页 `submit.php`。插件在服务端调用后，将用户跳转到返回的地址。

| 字段 | 必填 | 说明 |
|---|---|---|
| pid | 是 | 商户 ID（Access ID） |
| type | 是 | 网关代码（源 `appmchid`） |
| out_trade_no | 是 | 平台订单号 |
| notify_url | 是 | 异步通知地址 |
| return_url | 是 | 同步跳转地址 |
| name | 是 | 商品名 |
| money | 是 | 金额，单位元，最多两位小数 |
| sign | 是 | 见 §1 |
| sign_type | 是 | 固定 `MD5` |

响应：`code=200` 成功；`data` 为收银台地址字符串，或对象 `{ "url": "..." }`（源码实际为对象，文档为字符串，插件两者都支持）；失败看 `message`。

## 3. 查单

`GET {apiUrl}/queryOrder?pid&key&out_trade_no`

> `key` 为商户密钥明文放在 URL 上（源协议如此），只能服务端调用，生产必须 HTTPS。

响应：`code=200` 且 `data.status=1` 为支付成功；`data.out_trade_no` 商户单号、`data.money`（元，只比该字段）、`data.trade_no` 平台单号。

## 4. 异步通知

GET 参数：`access_id`、`money`（元）、`real_money`、`order_number`、`out_trade_no`、`sign`。

处理：验签 → 单号匹配 → 金额（只比 `money`）匹配 → 服务器二次查单 → 完成订单（apiNo=`order_number`）→ 应答 `success`。

## 5. 与源实现的差异

- 不启用 bank（仅 alipay/wxpay）。
- 强制二次查单。
- 下单响应 `data` 字符串/对象双形态兼容。
- 业务成功但缺支付地址按结果未知（S_WAIT）处理。

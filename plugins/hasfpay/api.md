# 支付网关接口文档

插件配置字段：`apiUrl`（接口根地址）、`merchantId`（商户号）、`secretKey`（商户密钥）、`productCode`（产品编码）。

## 一、签名规则

- 字符集：UTF-8
- 请求方式：POST
- 签名字段：字典序排序，以 `k=v` 形式用 `&` 连接；**值为空不参与签名**
- 拼接密钥：`a=b&c=d&e=f.....&key=密钥`
- 对拼接后的字符串做 MD5，再转大写

示例：
```
待签字符串：a=b&c=d&e=f.....&key=密钥
MD5：506ca14f7c7ab48097b8b96d4c6e4ae1
签名：506CA14F7C7AB48097B8B96D4C6E4AE1
```

**通用注意**：请求数据为 `null` 或 `""` 时，不要上送该字段。

---

## 二、下单接口

- 网关：`/api/order/create`
- 方式：POST，`Content-Type: application/json`

### 请求字段

| 字段 | 说明 | 签名 | 必传 |
|---|---|---|---|
| outTradeId | 商户订单号 | true | true |
| amount | 订单金额（元） | true | true |
| productCode | 产品编码 | true | true |
| merchantId | 商户号 | true | true |
| ip | 用户 IP | true | true |
| notifyUrl | 回调地址 | true | true |
| attach | 附加参数，JSON 格式（如 `{"name":"zhangsan"}`），**不参与签名**。地区传入 `attach {rawurl:"0"}` 默认 0，返回兼容性好的收款链接 payurl；传 1 时返回二维码链接 qrcode | false | false |
| sign | 签名串（见签名规则） | false | true |

### 返回

- `code=200` 代表成功，其他失败

```json
{ "code":"200", "msg":"", "data":{ "payUrl":"下单地址" } }
```

---

## 三、查询接口

- 网关：`/api/order/search`
- 方式：POST，`Content-Type: application/json`

### 请求字段

| 字段 | 说明 | 签名 | 必传 |
|---|---|---|---|
| outTradeId | 商户订单号（与平台订单号二选一） | true | false |
| merchantId | 商户号 | true | true |
| orderId | 平台订单号（与商户订单号二选一） | true | false |
| sign | 签名串（见签名规则） | false | true |

### 返回

```json
{ "code":200, "data":{ "...": "...", "orderStatus":1 } }
```
- `orderStatus`：`1` 已支付，`0` 未支付

---

## 四、回调通知（商户接收）

- 方式：POST，`Content-Type: application/form`

### 字段

| 字段 | 说明 | 签名 |
|---|---|---|
| orderId | 平台订单号 | true |
| orderStatus | 订单状态：0 未支付 / 1 已支付 / 2 订单超时 / 3 下单异常 | true |
| outTradeId | 商户订单号 | true |
| amount | 订单金额（元） | true |
| sign | 签名串（见签名规则） | false |
| param | 额外参数 | false |

**务必返回 `success`**

---

## 五、关键要点汇总

1. 所有接口均为 POST；下单/查询用 JSON，回调用 form。
2. 签名：排序 → `k=v&...` → 拼 `&key=密钥` → MD5 → 大写；空值不参与签名；`attach`、`sign` 不参与签名。
3. 下单成功返回 `data.payUrl`。
4. 查询接口 `outTradeId` 与 `orderId` 二选一。
5. 回调必须响应 `success`。
6. 请求中 `null` 或 `""` 字段不上送。

---

## 六、插件实现说明

- 签名排除 `attach`、`param`、`sign`；空值字段不上送。
- 下单不传 `attach`（默认 rawurl=0，返回 `data.payUrl`）。
- 下单成功优先取 `data.payUrl` 直接跳转；无 `payUrl` 时取 `data.qrcodeUrl` 走对应支付方式的 `*_qrcode` 中转页（`alipay_qrcode`/`wxpay_qrcode`/`bank_qrcode`）。
- 下单金额上送元字符串（两位小数）；查单/通知金额（元）换算为分与订单实付比对。
- 下单/查单响应不验签（文档未要求响应签名）；异步通知必须验签。
- 通知验签通过、`orderStatus=1`、单号/金额匹配后强制二次查单确认，再完成订单并应答 `success`；非支付状态不推进订单。
- 支付查单仅 `orderStatus=1` 返回 `S_OK`，其余一律 `S_WAIT`。
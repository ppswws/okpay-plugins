# 彩虹易支付 v1（MD5）接口文档

> **资料优先级**：官方 V1 文档 `template/default/doc.inc.php`（由 `template/default/doc_old.php` 引入）为准；源码 `api.php` / `mapi.php` / `submit.php` / `includes/lib/api/Pay.php` / `includes/lib/Payment.php` / `includes/functions.php` 用于补全和核对。
>
> `template/default/doc/` 下是 **V2（RSA）** 文档，不在本文范围。官方 V2 升级说明明确：**V1 用 MD5、入口是 `submit.php` 和 `mapi.php`；V2 全面改用 RSA 和新接口地址**。
>
> 源码版本与实际部署版本可能有差异；字段和 `code` 语义以线上报文为准，本文标注了已知差异。

## 1. 协议与术语

- 请求：`application/x-www-form-urlencoded`
- 响应：`JSON`
- 编码：`UTF-8`
- V1 签名：`MD5`

| 字段 | 含义 |
|---|---|
| `pid` | 易支付商户 ID |
| `key` | 商户密钥（MD5 密钥；`keytype=1` 的商户只能 RSA，不适用本文） |
| `trade_no` | 易支付平台订单号 |
| `out_trade_no` | 商户订单号；okpay 传平台 `tradeNo` |
| `api_trade_no` | 上游渠道（微信/支付宝）交易号；**查单响应有，v1 异步通知没有** |
| `money` | 金额，单位**元**，字符串，最多两位小数 |
| `status` | 查单状态：官方文档 `1` 已支付、`0` 未支付；源码另有 `2` 已退款、`3` 已冻结、`4` 预授权 |

## 2. MD5 签名（官方规则）

官方 V1 文档原文：

1. 将发送或接收到的所有参数按参数名 **ASCII 码从小到大** 排序（a-z），`sign`、`sign_type` 和空值不参与签名。
2. 排序后拼成 URL 键值对格式，如 `a=b&c=d&e=f`；**参数值不要 URL 编码**。
3. 拼接字符串直接追加密钥 `KEY`，做 MD5：
   `sign = md5( a=b&c=d&e=f + KEY )`（`+` 是拼接，不是字符），**MD5 小写**。
4. 具体示例见官方 SDK。

对应实现：`includes/lib/Payment.php::getSignContent/makeSign/verifySign`；Java 插件为 `EpaySignUtil`。

注意：PHP 的 `isEmpty` 会 trim 空白；Java 实现只跳过 `null`/空串。若渠道回传纯空白字段，两边可能不一致（当前报文未出现）。

## 3. 下单

### 3.1 页面跳转支付：`submit.php`

官方文档：

- URL：`{appurl}/submit.php`
- 方式：`POST` 或 `GET`（推荐 POST，减少劫持/屏蔽）
- `type` 不传会跳转到收银台。

| 参数 | 必填 | 说明 |
|---|---|---|
| `pid` | 是 | 商户 ID |
| `type` | **否** | 支付方式；不传进收银台 |
| `out_trade_no` | 是 | 商户订单号 |
| `notify_url` | 是 | 服务器异步通知地址 |
| `return_url` | 是 | 页面跳转通知地址 |
| `name` | 是 | 商品名，超过 127 字节自动截取 |
| `money` | 是 | 金额（元） |
| `param` | 否 | 业务扩展参数，原样返回 |
| `sign` | 是 | 见 §2 |
| `sign_type` | 是 | `MD5`（默认） |

### 3.2 API 支付：`mapi.php`

官方文档：

- URL：`{appurl}/mapi.php`
- 方式：`POST`
- 返回支付二维码链接或支付跳转 URL。

| 参数 | 必填 | 说明 |
|---|---|---|
| `pid` | 是 | 商户 ID |
| `type` | 是 | 支付方式 |
| `out_trade_no` | 是 | 商户订单号 |
| `notify_url` | 是 | 异步通知地址 |
| `return_url` | **否** | 页面跳转地址 |
| `name` | 是 | 商品名 |
| `money` | 是 | 金额（元） |
| `clientip` | 是 | 用户发起支付的 IP |
| `device` | 否 | `pc`/`mobile`/`qq`/`wechat`/`alipay`/`jump`，默认 `pc` |
| `param` | 否 | 业务扩展参数 |
| `sign` | 是 | 见 §2 |
| `sign_type` | 是 | `MD5` |

响应（JSON）：

| 字段 | 说明 |
|---|---|
| `code` | `1` 成功，其它失败 |
| `msg` | 失败原因 |
| `trade_no` | 易支付订单号 |
| `payurl` | 支付跳转 URL；返回它就直接跳转 |
| `qrcode` | 二维码内容；返回它就生成二维码 |
| `urlscheme` | 小程序跳转 URL；返回它就用 JS 跳转 |

官方明确：`payurl`、`qrcode`、`urlscheme` **只会返回其中一个**。

okpay 插件（`EpayCreateHandler`）：

- 常规模式 `POST /mapi.php`，传 `clientip` + `device=jump`，识别 `payurl`/`urlscheme`/`qrcode`。
- Submit 模式改为 `GET /submit.php?...`，不请求渠道、不传 `clientip`/`device`。
- **源码差异**：参考源码 `mapi.php` 的 `device=jump`/`method=jump` 分支返回 `{"type":"jump","url":...}`，插件目前不识别 `url`；上线前需核对实际部署版本的响应字段（官方 v1 文档写的是 `payurl`/`qrcode`/`urlscheme`）。

## 4. 异步通知（支付成功）

官方文档：

- 通知类型：服务器异步通知（`notify_url`）、页面跳转通知（`return_url`）
- 请求方式：`GET`
- 两种通知参数相同。

| 参数 | 必填 | 说明 |
|---|---|---|
| `pid` | 是 | 商户 ID |
| `trade_no` | 是 | 易支付订单号；okpay 作为 `apiNo` 落库 |
| `out_trade_no` | 是 | 商户订单号；必须等于本地订单号 |
| `type` | 是 | 支付方式 |
| `name` | 是 | 商品名 |
| `money` | 是 | 金额（元）；必须等于本地订单金额 |
| `trade_status` | 是 | **只有 `TRADE_SUCCESS` 是成功** |
| `param` | 否 | 下单时传的 `param` |
| `sign` | 是 | 见 §2 |
| `sign_type` | 是 | `MD5` |

**重要**：v1 MD5 通知**不包含** `api_trade_no`、`buyer`（官方文档与源码 `functions.php::creat_callback` 的 `version!=1` 分支一致）；这两个字段出现在**查单响应**里。okpay 插件用通知里的 `trade_no` 作为 `apiNo`，`buyer` 取不到时为 null。

处理要求：

1. 先验签（商户密钥），再解析字段；验签失败返回非 `success` 让渠道重试。
2. 校验 `pid`、`out_trade_no`、`money`，且 `trade_status=TRADE_SUCCESS`。
3. 推进成功后应答纯文本 `success`（HTTP 200）；应答其他内容会触发重试。
4. 非成功状态不得推进订单；okpay 当前返回失败触发重试（官方未定义非成功支付通知的 ack 语义）。
5. 源码里开启 `notifyordername` 时 `name` 固定为 `product`。

## 5. 查单

官方文档：`api.php?act=order`

```
GET {appurl}/api.php?act=order&pid={pid}&key={key}&out_trade_no={商户订单号}
```

也可传 `trade_no={易支付订单号}`；两者都传时以 `trade_no` 为准。

| 参数 | 必填 | 说明 |
|---|---|---|
| `act` | 是 | 固定 `order` |
| `pid` | 是 | 商户 ID |
| `key` | 是 | 商户密钥明文（不是签名） |
| `trade_no` | 二选一 | 易支付订单号 |
| `out_trade_no` | 二选一 | 商户订单号 |

`keytype=1` 的商户会返回 `code=-3`（只能用 RSA）。另有系统级查询模式（okpay 未使用）：

```
GET api.php?act=order&trade_no={trade_no}&sign=md5(SYS_KEY + trade_no + SYS_KEY)
```

响应（官方文档）：

| 字段 | 说明 |
|---|---|
| `code` | `1` 查询成功，其它失败 |
| `msg` | 提示 |
| `trade_no` | 易支付订单号 |
| `out_trade_no` | 商户订单号 |
| `api_trade_no` | 第三方（微信/支付宝）订单号 |
| `type` | 支付方式 |
| `pid` | 商户 ID |
| `addtime` / `endtime` | 创建/完成时间 |
| `name` | 商品名 |
| `money` | 金额（元） |
| `status` | `1` 支付成功，`0` 未支付 |
| `param` | 业务扩展参数 |
| `buyer` | 支付者账号 |

**判定：**

- `code=1` 只代表查询成功，**不代表已支付**。
- `status=1` 才是支付成功；`0` 未支付。源码另有 `2` 已退款、`3` 已冻结、`4` 预授权（官方 v1 文档未列出，插件不得把 2/3/4 当支付成功）。
- 响应**没有签名**；只能依赖 HTTPS + `pid/key` 鉴权。建议核对 `out_trade_no`、`money` 与本地订单一致（加强项，官方响应本身无签名）。

## 6. 其他 v1 API（当前 okpay 未接入）

| 接口 | 地址/方式 | 说明 |
|---|---|---|
| 查询商户信息 | `GET api.php?act=query&pid&key` | 返回 `code/pid/key/active/money/type/account/username/orders/orders_today/orders_lastday` |
| 查询结算记录 | `GET api.php?act=settle&pid&key&limit&offset` | 返回 `code/msg/data`，`limit` 最大 50 |
| 批量查询订单 | `GET api.php?act=orders&pid&key&limit&page` | 官方写 `page`；源码用 `offset`（差异，按实际版本） |
| 提交退款 | `POST api.php?act=refund` | `pid/key` + `trade_no` 或 `out_trade_no` + `money`；**返回 `code=0` 才是成功**（与查询相反） |

退款前置：商户需在后台开启「订单退款 API」；`trade_no`/`out_trade_no` 不能同时为空，都传以 `trade_no` 为准。

## 7. 支付方式与设备

- 支付方式：后台 `pre_type` 动态配置，常见 `alipay`/`wxpay`/`qqpay`/`bank`；okpay 插件声明支持 `alipay`/`wxpay`/`bank`。
- 设备类型：`pc`（电脑）、`mobile`（手机浏览器）、`qq`（QQ 内）、`wechat`（微信内）、`alipay`（支付宝客户端）、`jump`（仅返回支付跳转 URL）。

## 8. 错误码（源码 `api.php`）

| code | 含义 |
|---|---|
| `1` | 查询/下单成功（注意：退款接口用 `0` 表示成功） |
| `-1` | 订单不存在 / 操作失败 |
| `-2` | 商户未开启退款 API |
| `-3` | 商户不存在、密钥错误、仅支持 RSA、验签失败 |
| `-4` | 参数缺失（如订单号为空） |
| `-5` | 未知 `act` |

## 9. 与 okpay 插件的对应关系

| 能力 | 插件实现 |
|---|---|
| 下单（mapi） | `EpayCreateHandler.handleCreate` → `POST /mapi.php` |
| 下单（submit） | `EpayCreateHandler` 的 `submit` 配置 → `GET /submit.php?...` |
| 异步通知 | `EpayNotifyHandler.handle` → MD5 验签、`out_trade_no`/`money` 校验、`api.php?act=order` 二次确认后 `completeOrderOk` |
| 查单 | `EpayQueryHandler.query` → `GET /api.php?act=order&pid&key&out_trade_no` |
| 签名 | `EpaySignUtil`（MD5，官方规则） |
| 成功判定 | `EpayRespUtil.isSuccess`（`code=1/200`）+ `isPaid`（`status=1`） |

## 10. 安全要点

1. **通知必须验签 + 校验订单号/金额**；只判断 `trade_status` 不够。
2. v1 查单响应**无签名**，`key` 在 query 中明文传输；只能服务端调用、必须 HTTPS，不得把 `key` 下发浏览器。
3. `code=1` ≠ 已支付；`status=1` 才是支付成功；`2/3/4` 不得当支付成功。
4. 查单建议与本地订单交叉核对（`out_trade_no`、`money`），不要只看 `status`（加强项；官方响应无签名）。
5. 通知成功应答纯文本 `success`；失败返回非 `success` 触发重试。
6. 退款接口成功码是 `code=0`，不要套用查询的 `code=1`。
7. `money` 单位为元；okpay 内部为分，转换保留两位小数。

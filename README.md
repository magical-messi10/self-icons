# 通知应用图标

用于 GotMsg / Bark 通知外观的通用应用图标归档。每个 PNG 按 Android 通知的来源包名命名；图标代表应用，不是联系人头像。

## Quiet Relay Android

通知转发应用：[下载 APK](https://github.com/magical-messi10/self-icons/releases) · [源码与构建说明](quiet-relay/)。

## 图标目录

| 分类 | 应用 | 图标文件 |
| --- | --- | --- |
| 通讯 | 微信 | [`com.tencent.mm.png`](icons/com.tencent.mm.png) |
| 办公 | 钉钉 | [`com.alibaba.android.rimet.png`](icons/com.alibaba.android.rimet.png) |
| 办公 | 腾讯文档 | [`com.tencent.docs.png`](icons/com.tencent.docs.png) |
| 通讯 | 短信 | [`com.android.mms.png`](icons/com.android.mms.png) |
| 通讯 | 电子邮件 | [`com.vivo.email.png`](icons/com.vivo.email.png) |
| 通讯 | 系统联系人 | [`com.android.contacts.png`](icons/com.android.contacts.png) |
| 提醒 | 日历 | [`com.bbk.calendar.png`](icons/com.bbk.calendar.png) |
| 生活 | 美团 | [`com.sankuai.meituan.png`](icons/com.sankuai.meituan.png) |
| 生活 | 拼多多 | [`com.xunmeng.pinduoduo.png`](icons/com.xunmeng.pinduoduo.png) |
| 社交 | 小红书 | [`com.xingin.xhs.png`](icons/com.xingin.xhs.png) |
| 社交 | 哔哩哔哩 | [`tv.danmaku.bili.png`](icons/tv.danmaku.bili.png) |

## GotMsg 配置

1. 在 GotMsg 打开「设置 → 应用图标」，填写接收设备无需登录就能读取的 HTTPS 图片**目录前缀**，末尾保留 `/`。
2. GotMsg 会按 `前缀 + Android 包名 + .png` 拼成图标地址。比如，若前缀是 `https://example.com/icons/`，微信图标地址就是 `https://example.com/icons/com.tencent.mm.png`。这个域名仅为示例。
3. 接收设备应能直接打开拼接后的 PNG，而不是仓库文件预览页；用一条无敏感信息的新通知确认外观。

若将仓库设为私有，GitHub 的 Raw 链接需要授权，不能直接作为 Bark / GotMsg 匿名加载的图片源。不要将 PAT 等访问凭据拼进 URL。若要让设备加载图标，可另外选择信任的 HTTPS 图片托管，仅提供需要的通用图标；无需将本仓库公开。

## 隐私与版权

- 只收录独立的通用应用图标。图像经重编码，移除了文本、EXIF 等附加数据。
- 不收录通知正文、联系人头像、截图、账号、设备标识、密钥或配置。新增图标前请核对图片内容并清理元数据。
- 应用标识与商标归各自权利人所有。

# Quiet Relay Android

Quiet Relay 把选定的 Android 通知加密转发到一台配置好的 Bark 接收设备（iPhone 或 Apple Watch）。它不是 Apple 或 Bark 的官方应用。

- [下载安装包](https://github.com/magical-messi10/self-icons/releases)
- 最低要求：Android 12（API 31）。初次用请从白名单和「仅提醒」开始。
- 设备实际收件由对应的 Bark 设备 Key 和接收端配置决定；Bark 受理不等于收件设备已显示。
- **预发布提醒：暂时关闭短信转发。** 验证码识别仍在测试，请勿用真实短信、验证码或工作消息做试发。

## 从源码构建

使用 JDK 17、Android SDK 35 和 Build Tools 35.0.0。通过 Android Studio 打开本目录，或设置 `JAVA_HOME` 和 `ANDROID_HOME` 后运行：

```shell
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Windows 使用 `gradlew.bat` 代替 `./gradlew`。调试包使用独立的 `.localtest` 包名，不覆盖正式安装。发布 APK 的签名材料不在仓库中。

开发测试使用合成数据。不要把 Bark 设备 Key、内容密钥、真实通知或本机配置加入任何问题反馈或提交。私有头像源、加密试验工具在 `tools/`，不是普通通知转发的安装必需项。

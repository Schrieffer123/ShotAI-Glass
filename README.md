# ShotAI Glass · 截图答题

Android 悬浮球工具。在其他应用中截取题目，调用你配置的视觉模型，在浮窗中按题号显示答案。支持系统长截图、查看上次答案、搜索和清空本地记录。

<img src="preview.png" width="260" alt="截图答题控制台，悬浮球已停止">

## 使用

1. 在「连接」填写可信的 HTTPS 接口、API Key 和支持图片输入的模型。接口需要兼容 OpenAI Chat Completions 的 image_url 格式。自测只访问 /models，无法验证识图能力。
2. 开启悬浮球，按系统提示授权悬浮窗和屏幕共享。点悬浮球选择「截屏」。
3. 长截屏需要相册权限。请核对预览，确认选中了正确的图片再发送。

**普通截屏会把整屏内容发送给配置的服务商。** 请先隐藏通知和敏感资料。服务商可能计费。密钥使用 Android Keystore 加密保存，答案历史保留在应用本地。请勿在 Issues 中提交密钥或私人截图。

## 从源码构建 4.3 测试版

需要 Windows、PowerShell 7.4+、JDK 17、Python 3、Android SDK Platform 34、Build Tools 34.0.0 和 Platform Tools。将 JAVA_HOME 和 ANDROID_HOME 分别指向 JDK 和 SDK 根目录，确保 python 和 adb 在 PATH 中。

~~~powershell
./build.ps1
adb install -r ./build/Glass-4.3-trial.apk
~~~

最低 Android 8.0。包名 com.local.shotai.glass.trial。首次构建自动生成本地测试签名 trial.keystore，请勿用于正式分发。不同签名无法直接覆盖安装。

连接已授权的测试手机后可运行 ./test.ps1。脚本会安装独立的离线测试包，使用合成图像和模拟响应检查图像处理、密钥存储和重试逻辑，结束时卸载测试包。真实录屏、悬浮窗和模型调用需另行验证。

原生 Java 代码在 src，WebView 界面在 assets/www。项目使用 Android SDK 命令行工具构建，无需 Gradle。

## 许可

[MIT](LICENSE)

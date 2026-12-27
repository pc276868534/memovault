# Android 客户端构建

完整说明见仓库根目录 [`README.md`](../README.md) 的「五、安卓客户端」。

快速上手：

```bash
cd android
gradle wrapper --gradle-version 8.2
gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

- 包名 `com.memovault.app`，minSdk 26，compileSdk 34
- 默认服务器地址在 `app/src/main/java/com/memovault/app/data/Prefs.kt`
- 发布：签名后拷到服务端 `memovault/static/app-release.apk`，并抬高 `memovault/app_version.json` 的 `version_code`
- 仓内**不含** keystore、`local.properties`、`build/` 产物：请本地自行生成

# 悬浮球

Android 悬浮窗里的本地 Web 应用宿主。构建由 GitHub Actions 完成，签名密钥是仓库里的 `debug.keystore`（密码见 `signing.properties`），这样每次安装都能覆盖同一份应用。

## 设置页

- 应用图标大小：列表够宽时按该尺寸横排换行
- 应用顺序：在悬浮球应用列表里长按拖动，或长按菜单里上移 / 下移
- 一键导出 / 导入：备份全部已安装应用及其数据

## 构建

推送到 `main` 或手动运行 **Build APK** workflow。产物在 Actions 的 `floating-button` artifact。

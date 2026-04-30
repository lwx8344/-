# 环中国自驾路线 App

将路线图 HTML 应用打包为 Android APK。

## 快速构建

### 前置要求

- **Node.js** 18+ ([下载](https://nodejs.org/))
- **Java JDK** 17+ ([下载](https://adoptium.net/))
- **Android SDK** (通过 Android Studio 安装，或单独安装 command-line tools)

### 一键构建

```bash
cd android-app
chmod +x build.sh
./build.sh
```

### 手动构建

```bash
cd android-app

# 1. 安装 npm 依赖
npm install

# 2. 同步 Web 资源到 Android 项目
npx cap sync android

# 3. 构建 APK
cd android
./gradlew assembleDebug
```

构建完成后，APK 位于：
```
android/app/build/outputs/apk/debug/app-debug.apk
```

### 安装到手机

```bash
adb install android/app/build/outputs/apk/debug/app-debug.apk
```

## 项目结构

```
android-app/
├── package.json              # Node.js 依赖配置
├── capacitor.config.json     # Capacitor 配置
├── build.sh                  # 一键构建脚本
├── www/                      # Web 资源目录
│   ├── index.html            # 主页面（路线图）
│   ├── manifest.json         # PWA 配置
│   ├── sw.js                 # Service Worker
│   ├── icon-192.png          # 图标
│   └── icon-512.png          # 图标
└── android/                  # Android 原生项目
    ├── build.gradle          # 根构建配置
    ├── settings.gradle       # 项目设置
    ├── gradle.properties     # Gradle 属性
    ├── gradlew               # Gradle Wrapper (Unix)
    ├── gradlew.bat           # Gradle Wrapper (Windows)
    ├── gradle/wrapper/       # Gradle Wrapper 文件
    └── app/
        ├── build.gradle      # App 构建配置
        ├── proguard-rules.pro
        └── src/main/
            ├── AndroidManifest.xml
            ├── res/          # Android 资源（图标、样式等）
            └── java/com/roadtrip/china/
                └── MainActivity.java
```

## 功能

- GPS 实时定位
- 全屏地图显示路线
- 下一站距离和预计到达时间
- 一键导航（调用系统地图）
- 行程进度条
- 旅行笔记（长按添加）
- PWA 离线缓存

## 常见问题

### JAVA_HOME 未设置

```bash
# macOS (Homebrew)
export JAVA_HOME=$(/usr/libexec/java_home -v 17)

# 或手动设置
export JAVA_HOME=/path/to/jdk-17
```

### Android SDK 未找到

```bash
# 设置 ANDROID_HOME
export ANDROID_HOME=$HOME/Library/Android/sdk
export PATH=$PATH:$ANDROID_HOME/tools:$ANDROID_HOME/platform-tools
```

### 构建签名版本

```bash
cd android
./gradlew assembleRelease
```

## 技术栈

- **前端**: HTML + Leaflet.js + Service Worker
- **打包**: Capacitor 6
- **Android**: Gradle 8.0 + AGP 8.1 + compileSdk 34
- **最低支持**: Android 7.0 (API 24)

#!/bin/bash
set -e

echo "=== 环中国自驾路线 App 构建脚本 ==="
echo ""

# 颜色定义
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m' # No Color

# 检查依赖
echo ">>> 检查依赖..."

if ! command -v java >/dev/null 2>&1; then
    echo -e "${RED}需要安装 Java JDK 17+${NC}"
    echo "  macOS: brew install openjdk@17"
    echo "  或从 https://adoptium.net/ 下载"
    exit 1
fi

if ! command -v npm >/dev/null 2>&1; then
    echo -e "${RED}需要安装 Node.js 18+${NC}"
    echo "  macOS: brew install node"
    echo "  或从 https://nodejs.org/ 下载"
    exit 1
fi

if ! command -v npx >/dev/null 2>&1; then
    echo -e "${RED}需要 npx（通常随 Node.js 一起安装）${NC}"
    exit 1
fi

JAVA_VERSION=$(java -version 2>&1 | head -1 | cut -d'"' -f2 | cut -d'.' -f1)
if [ "$JAVA_VERSION" -lt 17 ] 2>/dev/null; then
    echo -e "${YELLOW}警告: Java 版本可能过低，建议使用 JDK 17+${NC}"
fi

echo -e "${GREEN}Java: $(java -version 2>&1 | head -1)${NC}"
echo -e "${GREEN}Node: $(node -v)${NC}"
echo ""

# 获取脚本所在目录
SCRIPT_DIR="$( cd "$( dirname "${BASH_SOURCE[0]}" )" && pwd )"
cd "$SCRIPT_DIR"

# 安装 npm 依赖
echo ">>> 安装 npm 依赖..."
npm install
echo ""

# 同步到 Android
echo ">>> 同步 Web 资源到 Android..."
npx cap sync android 2>&1 || {
    echo -e "${YELLOW}cap sync 失败，尝试手动复制...${NC}"
    # 手动复制 www 到 android 的 assets
    mkdir -p android/app/src/main/assets/public
    cp -r www/* android/app/src/main/assets/public/
}
echo ""

# 构建 APK
echo ">>> 构建 Debug APK..."
cd android
./gradlew assembleDebug
cd ..

# 输出 APK 路径
APK_PATH="android/app/build/outputs/apk/debug/app-debug.apk"
if [ -f "$APK_PATH" ]; then
    echo ""
    echo -e "${GREEN}========================================${NC}"
    echo -e "${GREEN}  APK 构建成功！${NC}"
    echo -e "${GREEN}========================================${NC}"
    echo ""
    echo "文件位置: $(pwd)/$APK_PATH"
    echo "文件大小: $(du -h $APK_PATH | cut -f1)"
    echo ""
    echo "安装到手机:"
    echo "  adb install $APK_PATH"
    echo ""
else
    echo -e "${RED}APK 构建失败，请检查错误信息${NC}"
    exit 1
fi

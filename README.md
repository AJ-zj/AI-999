# 私有化 AI 聊天辅助输入法

安卓客户端已升级为**纯手机端离线记忆 + 4G/5G 直连大模型**模式，户外无需带电脑；`backend/` 仍保留为可选的电脑端 Python 后端。

## 1. 启动后端（可选）

```bash
cd backend
pip install -r requirements.txt
copy .env.example .env   # macOS/Linux 使用 cp .env.example .env
# 编辑 .env 填入 LLM_BASE_URL、LLM_API_KEY、LLM_MODEL
python main.py
```

## 2. 打包安装 APK

- **GitHub Actions（推荐）**：推送代码到 GitHub 后，在仓库 **Actions -> Build Android Debug APK** 下载 `private-ai-keyboard-debug-apk`，解压安装 `app-debug.apk`。
- **本地打包**：用 Android Studio 打开 `android-keyboard/` 目录构建 `app-debug.apk`。

## 3. 在手机上启用

1. 安装并打开 **AI 聊天嘴替** App，填入你的大模型 `Base URL`、`API Key` 和 `模型名`（兼容 DeepSeek / 硅基流动 / OpenRouter），点击 **保存并测试连接**。
2. 点击 **系统输入法设置**，启用 **AI 辅助键盘**。
3. 户外随时随地可用：复制对方消息 -> 切到 **AI 辅助键盘** -> 选联系人与意图 -> 点 **读取剪贴板并生成** -> 点击任意回复卡片直接上屏并自动记入手机本地 SQLite 数据库。

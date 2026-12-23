# 私有化 AI 聊天辅助输入法

## 1. 启动后端

```bash
cd backend
pip install -r requirements.txt
copy .env.example .env   # macOS/Linux 使用 cp .env.example .env
# 编辑 .env 填入 LLM_BASE_URL、LLM_API_KEY、LLM_MODEL
python main.py
```

服务默认监听本机 `8000` 端口（`0.0.0.0:8000`），首次启动会在 `backend/` 目录下自动初始化 `chat_memory.db` 并写入 2 条默认测试联系人（“默认通用”、“朋友”）。

## 2. 打包安装 APK

- **方式 A（推荐，免装本地 Android 环境）**：将本仓库推送到你的 GitHub（建议私有仓库），在仓库顶部 **Actions** -> **Build Android Debug APK** 中等待构建完成（或手动点击 `Run workflow`），在页面底部 **Artifacts** 下载 `private-ai-keyboard-debug-apk`，解压出 `app-debug.apk` 发到手机安装。
- **方式 B（本地打包）**：用 Android Studio 打开 `android-keyboard/` 目录并构建，APK 位于 `android-keyboard/app/build/outputs/apk/debug/app-debug.apk`。

## 3. 在手机上启用

1. 打开手机上的 **AI 聊天嘴替** App，在后端地址栏填写电脑的局域网 IP 与端口（例如 `192.168.1.100:8000`），点击「保存并同步联系人」确认连接正常。
2. 点击「系统输入法设置」，在系统列表中启用 **AI 辅助键盘**。
3. 日常继续使用系统默认输入法；需要 AI 辅助回复时，先复制对方消息，再切到 **AI 辅助键盘**，选择联系人与意图后点击「读取剪贴板并生成」，点击任意回复卡片即可直接上屏并自动记录到私有数据库。

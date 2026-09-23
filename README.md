# 小秘日历

一个原生 Android AI 私人秘书日历。把行程图片或 PDF 交给它，或者直接像聊天一样描述安排；小秘会整理时间、地点和备注，确认后保存，并在开始前 10 分钟提醒。

> 当前为可运行的早期版本，数据保存在设备本地。

## 实际界面

以下截图来自 Android 真机。

<p align="center">
  <img src="docs/screenshots/ai-schedule.png" width="23%" alt="图片 PDF 与对话文件两种 AI 排程方式" />
  <img src="docs/screenshots/chat-schedule.png" width="23%" alt="在对话中同时附加课表与校历 PDF" />
  <img src="docs/screenshots/semester-schedule.png" width="23%" alt="整学期 204 项课程的确认预览" />
  <img src="docs/screenshots/month-view.png" width="23%" alt="淡色日期月历" />
</p>

## 功能

- 默认进入当天日历，支持日、周、月、年视图
- 图片 / PDF 排程：识别截图、海报、邀请函，并在手机本地逐页渲染 PDF 后提取日程
- 带文字层的学校行事历优先在手机本地确定性解析；民国年与学年度会换算为正确公历年份
- 单个 PDF 最多 20 页，每页独立识别后统一去重预览，避免跨页内容混合
- 对话与文件：一次最多附加 4 个图片或 PDF，并可继续用文字要求说明、总结或排程
- 对话可读取已经保存在应用中的日程，直接回答查询并过滤重复事件
- 校历与课表可以同时上传或分开提供；先保存的校历记录也能供之后上传的课表使用
- 课表会确定性展开为整学期每个实际上课日，并排除校历中的停课、补假和节假日
- 对话排程：信息不足时继续追问，信息完整后生成结构化行程
- AI 结果先预览确认，再写入本地日历
- 支持删除单条日程或经二次确认删除全部日程，删除时同步取消对应提醒
- 行程开始前 10 分钟发送本地通知
- 4×2 桌面小部件，可切换今日行程和月历
- 小部件按当前时间过滤，隐藏已经结束的行程
- 月历使用淡灰、淡粉和珊瑚红区分普通日期、行程日期和今天
- 支持 Ollama 及 OpenAI 兼容接口

## 本地模型

默认配置面向 Ollama：

- 服务地址：`http://127.0.0.1:11434`
- 模型：`qwen2.5vl:3b`
- 模型加载或推理时，单次回应最长等待 10 分钟；连接等待 30 秒
- 请求结束后使用 `keep_alive: 0` 释放模型内存

```powershell
ollama pull qwen2.5vl:3b
$env:OLLAMA_HOST='0.0.0.0:11434'
ollama serve
```

USB 调试时，让真机访问电脑上的 Ollama：

```powershell
adb reverse tcp:11434 tcp:11434
```

脱离 USB 后，可在应用设置中改为电脑的局域网地址，例如 `http://192.168.1.20:11434`。也可以填写 OpenAI 兼容 `/v1/chat/completions` 服务和 Bearer API Key。

## 构建

环境要求：

- JDK 17
- Android SDK 36
- Android 8.0（API 26）或更高版本

```powershell
.\gradlew.bat :app:assembleDebug
adb install -r .\app\build\outputs\apk\debug\app-debug.apk
```

## 小部件

在系统的“卡片”或“小部件”中心找到“小秘日历”，添加 4×2 小部件。默认显示今天尚未结束的行程，点击右上角即可切换月历；点击主体打开应用。

## 隐私说明

- 日程保存在 Android 应用私有存储中
- PDF 的文字层在手机本地提取，页面也在手机本地渲染；图片和需要视觉读取的页面只发送到用户在设置中选择的模型服务
- 仓库不包含 API Key、个人日程或设备调试数据

# FunASR 实时字幕：实现与验收（2026-12-02）

状态：校园服务器已部署；不需要新 APK。旧的 `live-transcript-v2.md` 是 Whisper 提案，本轮没有采用。

## 采用的方案

- 实时字幕：FunASR 1.4.29 / SenseVoiceSmall，独立进程 GPU 1。
- 这是离线多语言模型的短窗口增量适配，不是原生逐帧流式模型。
- 每条录音独立保留未结束的音频；每次上传更新当前句，停顿后固定；最长 20 秒窗口。
- VAD 使用 Silero，保留预留音频避免截断起音。没有有效语音时不调用识别模型。
- 较长的有效语音得到语言标记后固定语言，避免短语和语气词使语言来回跳变。
- 原有 `/transcript` 的 `status/updatedAt/segments` 不变。旧 APK 能显示，修订会替换当前句，不重复追加。
- 时间戳为字幕音频区间估计，不是词级对齐。实时不做说话人识别。
- 正式稿继续使用 Whisper large-v3-turbo + sherpa-onnx 说话人区分，独立 GPU 0；原识别参数不变。
- 正式稿完成后清理临时稿；撤销、删除后的后台结果不能写回。
- 重启从原音频回放恢复；达到上次持久化进度前不覆盖旧结果。
- `--disable-live` 禁用原 Whisper 碎片识别，避免两个实时引擎重复处理。

手机仍约 3.8 秒产生上传分片，并约 2 秒读取结果；后台计算耗时不等于用户说话到手机显示的延迟。
要进一步降低传输等待，需要新 APK 使用短 PCM 包及结果推送。

## 选型结果

原生 `paraformer-zh-streaming` 官方支持中文/英文，但本次 VLDB 整段英文实测明显漏词、混入中文。
20 路真实节奏回放时，该初版逐会话串行调度的服务端完成延迟 P95 约 24.4 秒。
因此没有上线它；`StreamingSession` 和 replay 的 paraformer 模式仅保留作对照。

SenseVoice 的英文结果明显更完整，采用其滚动字幕适配。它与正式 ASR 的差异约 10%，
这只是两个模型的一致性指标，不是人工标注准确率。

## 验证结果

1. 本地服务端测试 74 项通过。
2. 清晰合成中文（22.9s）和英文（19.9s）：实时结束文本规范化 CER 均为 0%。
   规范化会忽略标点、空格和大小写，因此不代表这些格式全部正确。
3. 正式稿：同一中文样例 CER 约 1.05%（磁盘→词盘），英文 CER 0%。
4. 官方四人中文样例（56.9s）：正式稿识别出 4 个匿名说话人；不代表逐帧说话人错误率为零。
5. 60s 纯静音和 60s 低幅白噪声：实时输出为空；并非真实课堂噪声覆盖。
6. 20 路同一 VLDB 英文录音真实节奏回放（114.4s，每 3.8s 一包）：
   推理耗时 P95 0.174s，包含排队的服务端完成耗时 P95 3.114s，P99 3.793s。
   整体约 118.5s 完成，没有初版持续积压，但没有达到原提案 1s/update 的目标。
   尚未做 30 分钟稳定性与 20 个不同来源的现场测试。
7. 隔离实例使用真实 worker 和教师/学生 API，模拟持续上传→字幕修订→停止→正式稿替换→撤销，全部通过。
8. 线上临时账号/组 smoke：8s 测试音频上传后约 0.98s 读到 SenseVoice 字幕，随后约 1.13s 的正式识别成功，包含说话人。
   这是收到完整测试片后的时间，不包括真实录音、手机网络、UI 读取延迟。临时账号/组已清理。

收音较弱的 38s、55s 用户录音另行诊断：时长完整、可解码，但信号弱；38s 样本用户回放也听不清。
固定中文、增益和关闭 VAD 没有可靠恢复完整语句；关闭 VAD反而产生幻觉。未以这些失败结果替换已有正式稿。

## 部署环境

- 服务端：`/opt/autominutes/app/server`。
- 字幕环境：`/opt/autominutes/funasr-env`，system-site-packages 复用
  `<existing-pytorch-environment>` 的 PyTorch 2.9.0+cu128 / torchaudio 2.9.0+cu128。
  原 conda 环境和 API/正式稿的 Python 3.12 环境不变。独立字幕 worker 从源码运行于 Python 3.10；
  未在此环境安装完整服务包（项目包的 Python 要求仍是 >=3.11）。依赖该 conda 环境，请勿直接删除它。
- SenseVoice：ModelScope `iic/SenseVoiceSmall`，目录 `models/sensevoice-small-ms`。
- 对照 Paraformer：ModelScope `iic/speech_paraformer-large_asr_nat-zh-cn-16k-common-vocab8404-online`。
  model.pt SHA-256 `4fdfb48ed4471777c9a511e96a2acae17f77cac9d709cc756634622769192a64`。
- 下载元数据保留；依赖列表在 `experiments/funasr/requirements-overlay.txt`。
- 服务：`autominutes-funasr.service`、原 `autominutes-asr.service` 和 `autominutes.service`。
- 部署前备份：`backups/pre-funasr-20261202`。
- 回滚：停止/禁用 funasr 服务，恢复备份的三个 Python 文件和原 ASR unit，daemon-reload 后重启 API/ASR。
  新增数据库表可以保留，旧代码不会读取它。没有修改旧录音或已有正式稿。

## 可复现实验

`server/tools/funasr_replay.py --engine sensevoice --model <model-dir> --data-dir <data-dir>
--capture-id <id> --packet-ms 3800 --concurrency 20 --output <report.json>`。

该工具只读录音、不改线上文字稿。`--reference` 应使用人工核对文本；默认正式稿只是对照。
`--accelerated` 仅用于快速内容验证，不能用于端到端延迟结论。
实验脚本、原始结果在服务器 `experiments/funasr/`；本机 `outputs/funasr-evaluation/` 保存主要结果。

# 实时转写 v2 设计

状态：历史提案。最终采用 SenseVoice 滚动窗口方案，已实现行为和实测限制见 [funasr-live.md](funasr-live.md)。
范围：服务端 live 转写引擎 + 存储/接口；App 只改显示两处。正式稿（整段 large-v3-turbo + 说话人）不动。

## 1. 现状诊断（2026-12-02 在校园服务器上复现）

测试录音 `6143e2dd…`（54 s，15 片，每片 3.8 s）。现在的 live 输出逐片是：

```
zh '当你会曾经到司机说出'
en ''
zh '优优独播剧场——YoYo Television Series Exclusive'   ← 幻觉
zh '请不吝点赞 订阅 转发 打赏支持明镜与点点栏目'        ← 幻觉
ru 'Витя, витя, витя, витя'                          ← 语种乱跳
en 'Thank you.'                                       ← 幻觉
...
es '¡Gracias por ver el video!'                       ← 幻觉
```

原因，按影响排序：

1. **每片 3.8 s 独立识别**：`RecordingService` 在 liveTranscript 时 `setMaxFileSize(28000)`，服务端 `transcribe_live_part` 对每片单独调 Whisper。没有上下文，句子在片边界被切断。Whisper 是 30 s 窗口模型，几秒的碎片正是它最容易幻觉的输入。
2. **每片重新检测语种**：没传 `language`，4 s 片段语种检测极不稳定，于是出现 ru/es/en。
3. **没有幻觉过滤**：静音或背景音的片段产出字幕站水印（"请不吝点赞订阅"、"Thank you."、"优优独播剧场"），且没有任何过滤。
4. `beam_size=1`，没有 `initial_prompt`，也没有用上文。

延迟不能靠加长切片解决（用户已否决 10 s）。正确做法是**上传仍按短片，识别改成服务端按会话的滚动窗口**。

## 2. 目标

| 指标 | 目标 |
|---|---|
| 首字延迟（说话到 App 出现灰色暂定文字） | 切片时长 + ≤1.5 s（p95） |
| 定稿文字与正式稿的字错率 CER | ≤15%（测试集上，正式稿作参考） |
| 静音/环境音 60 s 的幻觉输出 | 0 条 |
| 20 路并发 live 会话 | 每次更新 p95 处理 ≤1.0 s，单卡 4090 |
| 语种 | 中文为主，夹英文术语；不再出现 ru/es 等 |

## 3. 方案

### 3.1 会话级滚动窗口 + LocalAgreement（参考 whisper_streaming, Macháček et al. 2023）

每个 live capture 在 worker 内维护一个状态：

```
LiveSession
  capture_id
  audio: float32 PCM 16 kHz      # 已解码的连续音频，从 committed_until 起保留
  committed_until: float          # 已定稿到的绝对秒数
  committed_text_tail: str        # 最近 ~200 字定稿文本，用作 initial_prompt
  last_hypothesis: [words]        # 上一轮未定稿部分的词序列（带绝对时间）
  next_part: int                  # 下一个待并入的片序号
  language: 'zh'|'en'|None
```

每当该 capture 有新片到达：

1. 解码新片、追加到 `audio`（按 parts 的 durationMs 累积 offset，和现有一致）。
2. 窗口 = `audio[committed_until : now]`，上限 30 s。超过 25 s 仍未定稿时，强制把最早一句定稿并前移。
3. `model.transcribe(window, language=lang, beam_size=5, vad_filter=True, word_timestamps=True, condition_on_previous_text=False, initial_prompt=PROMPT + committed_text_tail, no_speech_threshold=0.6, compression_ratio_threshold=2.4, log_prob_threshold=-1.0)`
4. **LocalAgreement-2**：本轮词序列与 `last_hypothesis` 的最长公共前缀为定稿，按句末标点或 >0.8 s 停顿切成 segment 写入 committed；其余作为 tentative。
5. `committed_until` 移到最后定稿词的 end；`audio` 丢弃之前部分。
6. 录音结束（status 变 received 或收到最后一片）时：把剩余 tentative 全部定稿一次。

`PROMPT = "以下是普通话课堂或组会讨论，可能夹杂英文术语。"`

### 3.2 语种

- capture 开始后的前 ≥6 s **有效语音**（VAD 后）做一次 `detect_language`，只在 {zh, en} 中取概率高者；概率 <0.5 时默认 zh。之后整场固定。
- 不做逐窗检测。

### 3.3 幻觉过滤（定稿前逐 segment 过滤，tentative 同样适用）

丢弃满足任一条件的 segment：

- `no_speech_prob > 0.6 且 avg_logprob < -0.8`
- `compression_ratio > 2.4`
- 与黑名单正则匹配（放在 `live_filters.py`，便于加）：`请不吝点赞|订阅|转发|打赏|明镜|点点栏目|独播剧场|字幕|Television Series|Thank you( for watching)?\.?$|Gracias por ver|ご視聴|Продолжение следует`
- 同一短语在一个 segment 内重复 ≥3 次（例如 "витя, витя, витя"）
- 窗口内 VAD 语音总长 <0.4 s：本轮直接跳过，不调用模型

### 3.4 调度与资源

- 新建独立进程 `autominutes.live_worker`（systemd：`autominutes-live.service`，`CUDA_VISIBLE_DEVICES=1`），只做 live；现有 `asr_worker` 去掉 live 分支，只做正式稿。这样正式稿不会挡住实时，反之亦然。服务器 GPU1–3 当前空闲。
- 模型：同一个 `models/whisper-turbo`（float16）。不另下模型。
- 调度：轮询所有 `status='uploading' AND liveTranscript=1` 且有新片的 capture，每个 capture 每轮只处理“到最新片为止”的窗口（中间片合并处理，不逐片排队）；按“等待最久”优先。会话状态放内存，进程重启时从 committed 记录恢复 `committed_until`，从磁盘重新解码之后的片。
- 会话 10 分钟无新片且非 uploading 时从内存释放。

### 3.5 存储与接口

表结构（替换 `capture_live_transcripts` 的用法，旧表保留只读兼容）：

```sql
CREATE TABLE capture_live_segments(
  capture_id TEXT, seq INTEGER, start REAL, end REAL, text TEXT,
  PRIMARY KEY(capture_id, seq));
CREATE TABLE capture_live_state(
  capture_id TEXT PRIMARY KEY, committed_until REAL, language TEXT,
  tentative TEXT, tentative_start REAL, tentative_end REAL, updated REAL);
```

`for_capture()` 的 live 返回：

```json
{"status":"live","updatedAt":<capture_live_state.updated>,
 "language":"zh",
 "segments":[{"start":..,"end":..,"text":"..","speaker":null}, ...],   // 仅定稿
 "tentative":{"start":..,"end":..,"text":".."}                          // 可为 null
}
```

- `since` 不变语义：`updatedAt` 相同返回 `unchanged`。
- 旧客户端只读 `segments`，兼容。
- 每次定稿新增时写一条 `transcript_live` 事件（MCP `get_changes` 依赖它）；只有 tentative 变化不写事件。
- 撤回/删除（`erase_capture`）同时清这两张表。正式稿 ready 时（`finish`）同时清这两张表。

### 3.6 App 侧（仅两处）

1. `RecordingService`：liveTranscript 时切片 `28000` 字节 → **`16000`**（约 2.7 s @48 kbps）。服务端窗口化后短片不再损害质量，只降低延迟。liveUpload 不转写时保持 60000。
2. `LiveTranscriptPanel`：定稿 `segments` 用正文色；`tentative` 作为最后一行、`Am.muted` 色显示（现在是把最后一条定稿染灰，改为只染 tentative）。轮询保持 2 s。
3. 录音页文案不变；不在 UI 暴露"暂定/定稿"字样，颜色区分即可。

### 3.7 验证（必须交付）

`server/tools/live_replay.py`：

- 输入：一个 capture id（或一组音频文件），按 `durationMs` 真实时间节奏回放片到 LiveSession（可加速），记录每次更新的延迟、定稿文本。
- 输出：定稿全文、与正式稿的 CER（去标点、繁简统一、去空格后按字计）、幻觉黑名单命中数、每次更新处理时长 p50/p95。
- `--concurrency 20`：同一音频复制 20 路并发回放，报告 p95。
- 静音测试：60 s 纯静音 + 60 s 环境噪声（可用 `ffmpeg anoisesrc`），定稿与 tentative 都应为空。

单元测试（`server/tests/test_live_transcript.py` 扩展，不需要 GPU，用假模型）：

- LocalAgreement：两轮假设公共前缀被定稿，非公共部分为 tentative。
- 黑名单与重复过滤。
- 语种锁定只发生一次。
- 撤回后两张表清空、正式稿 ready 后清空。
- 旧客户端字段兼容（`segments` 只含定稿）。

## 4. 不做

- 实时说话人区分（正式稿负责）。
- 换模型 / 引入新依赖。若 replay 指标达不到第 2 节目标，再单独评估 sherpa-onnx SenseVoice（已装 sherpa_onnx 2.0.3）作为 live 引擎，届时另开设计。
- App 侧本地离线识别。

## 5. 部署

1. 停 `autominutes-asr`，部署代码，新增 `autominutes-live.service`（环境变量照抄 asr，`CUDA_VISIBLE_DEVICES=1`），启动两个服务。
2. 在服务器上跑 `live_replay.py` 对 `6143e2dd…` 和一段 VLDB 录音，贴结果。
3. App 版本号由用户定。
